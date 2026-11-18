package cn.roadmeter

import java.util.PriorityQueue

internal interface BleCommandPort {
    fun request(vararg args: String): String
}

/** Shared by JVM and the isolated handset probe; only the command transport differs. */
internal object BumbleScenario {
    private fun same(expected: Any?, actual: Any?) {
        check(expected == actual) { "Expected $expected, received $actual" }
    }
    private class VirtualPlatform(val pipe: BleCommandPort) : BlePlatform {
        private data class Work(val at: Long, val seq: Int, val run: () -> Unit)
        private val queue = PriorityQueue(compareBy(Work::at, Work::seq))
        private val sinks = mutableMapOf<String, GattEvents>()
        private var clock = 1L
        private var sequence = 0
        override fun now() = clock
        override fun later(delayMs: Long, run: () -> Unit): Cancel {
            val job = Work(clock + delayMs, sequence++, run)
            queue.add(job)
            return Cancel { queue.remove(job) }
        }
        fun advance(ms: Long = 0) {
            val end = clock + ms
            while (queue.peek()?.at?.let { it <= end } == true) {
                val task = queue.remove()
                clock = task.at
                task.run()
            }
            clock = end
        }
        override fun remembered(role: String): BleDevice? = null
        override fun remember(role: String, device: BleDevice?) = Unit

        override fun scan(result: (Advertisement) -> Unit, failed: (Int) -> Unit): Cancel {
            val ads = pipe.request("SCAN").split(';').map { line ->
                val (address, name, uuid) = line.split(',')
                later(0) { result(Advertisement(name, address, setOf(shortUuid(uuid)))) }
            }
            return Cancel { ads.forEach(Cancel::cancel) }
        }

        override fun connect(profile: SensorProfile, address: String, events: GattEvents): GattConnection {
            pipe.request("CONNECT", address)
            sinks[address] = events
            later(0) { events.connected() }
            return object : GattConnection {
                override fun discover() {
                    pipe.request("DISCOVER", address, profile.service.toString(), profile.measurement.toString())
                    later(0) { events.services(true) }
                }
                override fun enableNotifications() { pipe.request("ENABLE", address) }
                override fun writeCccd(value: ByteArray) {
                    val hex = value.joinToString("") { "%02x".format(it) }
                    val confirmed = pipe.request("CCCD", address, hex)
                    later(0) { events.subscribed(confirmed == hex) }
                }
                override fun close() { pipe.request("CLOSE", address); sinks.remove(address) }
            }
        }

        fun notifyFrom(address: String, peripheralPayload: String) {
            val received = pipe.request("EMIT", address, peripheralPayload)
            same(peripheralPayload, received)
            sinks.getValue(address).notification(received.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
        }

        fun disconnectFromPeripheral(address: String) {
            pipe.request("DROP", address)
            sinks.getValue(address).disconnected()
        }
    }

    fun run(pipe: BleCommandPort, extendedPairs: Int = 0, diagnostics: DiagnosticSink = NoopDiagnosticSink): String {
        val platform = VirtualPlatform(pipe)
        val ble = Ble(platform, {}, diagnostics)
        ble.scan()
        platform.advance()
        val p = ble.devices.single { it.role == "power" }.address
        val h = ble.devices.single { it.role == "hr" }.address
        ble.select("power", p)
        ble.select("hr", h)
        platform.advance()
        same("已连接，等待数据", ble.powerStatus)
        same("已连接，等待数据", ble.hrStatus)
        platform.notifyFrom(p, "2000c800ffff00fe")
        platform.notifyFrom(h, "0093")
        same(200, ble.power)
        same(147, ble.hr)
        platform.advance(2000)
        platform.notifyFrom(p, "2000e60001000006")
        same(230, ble.power)
        same(60, ble.cadence)
        platform.disconnectFromPeripheral(p)
        same(null, ble.power)
        platform.notifyFrom(h, "0098")
        same(152, ble.hr)
        platform.advance(1000) // Production retry reconnects, discovers and writes the CCCD again.
        platform.notifyFrom(p, "2000000001000006")
        same(0, ble.power)
        same(null, ble.cadence)
        same(152, ble.hr)
        repeat(extendedPairs) { index ->
            Thread.sleep(450)
            platform.advance(450)
            platform.notifyFrom(h, if (index % 2 == 0) "0092" else "0094")
            platform.notifyFrom(p, "0000dc00")
            same(220, ble.power)
            same(if (index % 2 == 0) 146 else 148, ble.hr)
        }
        ble.stop()
        val counts = pipe.request("COUNTS").split(',').associate {
            val (op, count) = it.split('=')
            op to count.toInt()
        }
        // ATT Write Request/Response and Handle Value Notification on the central HCI ACL path.
        same(3, counts["12"])
        same(3, counts["13"])
        same(5 + 2*extendedPairs, counts["1b"])
        return "200W/147bpm; 230W/60rpm; DROP power=null hr=152; reconnected=0W, ATT writes=${counts["12"]} acknowledgements=${counts["13"]} notifications=${counts["1b"]}"
    }
}
