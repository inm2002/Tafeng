package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test
import java.util.PriorityQueue

/** Replays at the boundary of Android's asynchronous scan/GATT APIs with a virtual monotonic clock. */
class BleReplayTest {
    private val powerMac = "AA:BB:CC:00:00:01"
    private val heartMac = "AA:BB:CC:00:00:02"
    private val platform = VirtualRadio()
    private val ble = Ble(platform) {}

    private class VirtualRadio : BlePlatform {
        var time = 500L
        private var sequence = 0
        private data class Work(val at: Long, val seq: Int, val run: () -> Unit)
        private val queue = PriorityQueue(compareBy(Work::at, Work::seq))
        val saved = mutableMapOf<String, BleDevice>()
        var onAd: ((Advertisement) -> Unit)? = null
        val attempts = mutableListOf<Connection>()
        val denial = mutableMapOf<String, BleIssue>()

        override fun now() = time
        override fun later(delayMs: Long, run: () -> Unit): Cancel {
            val work = Work(time + delayMs, sequence++, run)
            queue.add(work)
            return Cancel { queue.remove(work) }
        }
        fun advance(ms: Long) {
            val end = time + ms
            while (queue.peek()?.at?.let { it <= end } == true) {
                val next = queue.remove()
                time = next.at
                next.run()
            }
            time = end
        }
        override fun remembered(role: String) = saved[role]
        override fun remember(role: String, device: BleDevice?) {
            if (device == null) saved.remove(role) else saved[role] = device
        }
        override fun scan(result: (Advertisement) -> Unit, failed: (Int) -> Unit): Cancel {
            onAd = result
            return Cancel { onAd = null }
        }
        override fun connect(profile: SensorProfile, address: String, events: GattEvents): Connection {
            denial[profile.role]?.let { throw it }
            return Connection(profile, address, events, time).also(attempts::add)
        }
        fun last(role: String) = attempts.last { it.profile.role == role }
    }

    private class Connection(
        val profile: SensorProfile, val address: String, val events: GattEvents, val at: Long
    ) : GattConnection {
        val commands = mutableListOf<String>()
        var cccd: ByteArray? = null
        var batterySupported = false
        var infoSupported = false
        override fun readMeterField(field: MeterField): Boolean {
            if (infoSupported) commands += field.name
            return infoSupported
        }
        override fun hasZeroControl() = infoSupported
        override fun enableZeroIndications(): Boolean { commands += "indicate"; return true }
        override fun writeZeroCommand(): Boolean { commands += "zero"; return true }
        override fun hasBatteryLevel() = batterySupported
        override fun readBattery(): Boolean { commands += "readBattery"; return true }
        var enableError: BleIssue? = null
        override fun discover() { commands += "discover" }
        override fun enableNotifications() {
            commands += "enable"
            enableError?.let { throw it }
        }
        override fun writeCccd(value: ByteArray) { commands += "cccd"; cccd = value.copyOf() }
        override fun close() { commands += "close" }
        fun ready() {
            events.connected()
            events.services(true)
            events.subscribed(true)
        }
    }

    private fun bytes(vararg values: Int) = values.map(Int::toByte).toByteArray()
    private fun crank(watts: Int, revs: Int, ticks: Int) =
        bytes(32, 0, watts, watts ushr 8, revs, revs ushr 8, ticks, ticks ushr 8)

    private fun connectedMeter(flags: Int = 2, battery: Boolean = false): Connection {
        ble.scan()
        platform.onAd!!(Advertisement("1234", powerMac, setOf(powerProfile.service)))
        ble.select("power", powerMac)
        val link = platform.last("power")
        link.infoSupported = true
        link.batterySupported = battery
        link.ready()
        assertEquals("Maker", link.commands.last())
        assertFalse(ble.fouriiiiMeter)
        link.events.meterField(MeterField.Maker, "4iiii Innovations Inc.".encodeToByteArray())
        link.events.meterField(MeterField.VendorId, null)
        link.events.meterField(MeterField.Model, null)
        link.events.meterField(MeterField.Firmware, "2.3.0".encodeToByteArray())
        link.events.meterField(MeterField.Feature, bytes(0, flags, 0, 0))
        return link
    }

    @Test fun onlyUnexpectedLossAfterSubscriptionDuringARideSignalsDisconnection() {
        val lost = mutableListOf<Pair<String, String>>()
        ble.unexpectedDisconnect = { role, address -> lost.add(role to address) }
        ble.select("power", powerMac)
        platform.last("power").apply { ready(); events.disconnected() }
        ble.start()
        ble.select("hr", heartMac)
        platform.last("hr").events.disconnected()
        platform.advance(1_100)
        val hr = platform.last("hr")
        hr.ready()
        hr.events.disconnected()
        hr.events.disconnected()
        assertTrue(ble.stillDisconnected("hr", heartMac))
        val power = platform.last("power")
        power.ready()
        ble.forget("power")
        power.events.disconnected()
        ble.select("power", powerMac)
        val last = platform.last("power")
        last.ready()
        ble.stop()
        last.events.disconnected()
        assertEquals(listOf("hr" to heartMac), lost)
    }

    @Test fun numericMeterIdentificationAndConfirmedCalibration() {
        val link = connectedMeter(battery = true)
        assertEquals(listOf("Maker","VendorId","Model","Firmware","Feature","readBattery"), link.commands.takeLast(6))
        assertEquals("2.3.0", ble.meterDetails?.firmware)
        assertTrue(platform.saved["power"]!!.fouriiii)
        ble.calibrateMeter()
        assertFalse("indicate" in link.commands)
        link.events.battery(90)
        ble.calibrateMeter()
        ble.calibrateMeter()
        assertEquals(1, link.commands.count { it == "indicate" })
        link.events.zeroSubscribed(true)
        assertEquals("zero", link.commands.last())
        link.events.zeroWritten(true)
        link.events.zeroIndication(bytes(0x20, 1, 1))
        assertTrue(ble.meterDetails!!.calibrating)
        link.events.notification(bytes(0,0,0,0))
        link.events.zeroIndication(bytes(0x20, 12, 1, 0, 0))
        assertEquals("零点校准成功", ble.meterDetails?.result)
        assertTrue(ble.canStartZero)
    }

    @Test fun featureIndicatorAloneDoesNotAllowCalibrationAndDisconnectRejectsLateDetails() {
        val link = connectedMeter(flags = 1)
        ble.select("hr", heartMac)
        val heart = platform.last("hr")
        heart.ready()
        assertFalse(ble.canStartZero)
        link.events.disconnected()
        assertTrue("close" in link.commands)
        assertFalse("close" in heart.commands)
        link.events.meterField(MeterField.Firmware, "stale".encodeToByteArray())
        assertNull(ble.meterDetails)
        assertTrue(ble.fouriiiiMeter)
        assertEquals(powerMac, ble.selectedAddress("power"))
    }

    @Test fun timeoutRequiresFreshConnectionAndRejectsLateSuccess() {
        val link = connectedMeter()
        ble.calibrateMeter()
        platform.advance(10_001)
        link.events.zeroSubscribed(true)
        assertFalse("zero" in link.commands)
        link.events.zeroIndication(bytes(0x20, 12, 1, 0, 0))
        assertTrue(ble.meterDetails!!.needsReconnect)
        assertFalse(ble.canStartZero)
    }

    @Test fun rideRejectsCalibration() {
        val link = connectedMeter()
        ble.start()
        ble.calibrateMeter()
        assertFalse("indicate" in link.commands)
        assertFalse("close" in link.commands)
    }

    @Test fun missingOptionalReadReplyLeavesPowerStreamingAndStartsBatteryPoll() {
        ble.select("power", powerMac)
        val link = platform.last("power")
        link.infoSupported = true
        link.batterySupported = true
        link.ready()
        link.events.meterField(MeterField.Maker, null)
        link.events.meterField(MeterField.VendorId, bytes(1, 0x79, 6, 0, 0, 0, 0))
        platform.advance(5_001)
        link.events.meterField(MeterField.Model, "late".encodeToByteArray())
        assertNull(ble.meterDetails?.model)
        assertTrue(ble.fouriiiiMeter)
        assertEquals("readBattery", link.commands.last())
        link.events.notification(bytes(0,0,145,0))
        assertEquals(145, ble.power)
    }

    @Test fun numericNameWithRecordedFouriiiiServiceIdentifiesBrandButDoesNotEnableCalibration() {
        val service = java.util.UUID.fromString("5b774111-d526-7b9a-4ae7-e59d015d79ed")
        ble.scan()
        platform.onAd!!(Advertisement("1234", powerMac, setOf(powerProfile.service, service)))
        ble.select("power", powerMac)
        platform.last("power").ready()
        assertTrue(ble.fouriiiiMeter)
        assertFalse(ble.canStartZero)
    }

    @Test fun malformedSuccessAndSensorErrorAreNotReportedAsCalibrated() {
        val link = connectedMeter()
        for (reply in listOf(bytes(0x20,12,1), bytes(0x20,12,4))) {
            ble.calibrateMeter()
            link.events.zeroSubscribed(true)
            link.events.zeroIndication(reply)
            assertFalse(ble.meterDetails!!.calibrating)
            assertNotEquals("零点校准成功", ble.meterDetails!!.result)
        }
    }

    @Test fun batteryReadWaitsForCccdAndNeverOverwritesNewConnection() {
        ble.select("power", powerMac)
        val first = platform.last("power")
        first.batterySupported = true
        first.events.connected()
        first.events.services(true)
        assertFalse("readBattery" in first.commands)
        first.events.subscribed(true)
        assertEquals("readBattery", first.commands.last())
        first.events.battery(0)
        assertEquals(0, ble.batteryPercent("power"))
        first.events.notification(bytes(0,0,123,0))
        assertEquals(123, ble.power)
        first.events.disconnected()
        assertNull(ble.batteryPercent("power"))
        platform.advance(1000)
        val second = platform.last("power")
        second.ready()
        first.events.battery(88)
        assertNull(ble.batteryPercent("power"))
        assertEquals("设备未提供", ble.batteryLabel("power"))
        assertFalse("readBattery" in second.commands)
    }

    @Test fun restoringASavedDeviceRequestDoesNotScanOrWakeTheOtherSensor() {
        for (reconnect in listOf(false, true)) {
            val radio = VirtualRadio()
            radio.saved["hr"] = BleDevice("COROS", heartMac, "hr")
            radio.saved["power"] = BleDevice("4iiii", powerMac, "power")
            val client = Ble(radio) {}
            val nav = PairNavigation()
            nav.openDevice("hr")
            nav.request(PairAction.Test(heartMac, reconnect), showPhone = true)
            val restored = PairNavigation.restore(nav.saved())
            for (ready in listOf(false, true, true)) {
                restored.takeIfReady(ready)?.executeOn(client, restored.role)
            }
            assertEquals(listOf(heartMac), radio.attempts.map { it.address })
            assertNull(radio.onAd)
            assertFalse(client.scanning)
        }
    }

    @Test fun reconnectIsOfferedOnlyWhenASavedLinkCanActuallyStart() {
        assertFalse(ble.hasReconnectableDevice)
        platform.saved["hr"]=BleDevice("COROS",heartMac,"hr")
        val changes=mutableListOf<Boolean>()
        lateinit var client:Ble
        client=Ble(platform) { changes+=client.hasReconnectableDevice }
        assertTrue(client.hasReconnectableDevice)
        val lease=client.prepareScoped()
        val heart=platform.last("hr")
        assertFalse(changes.last())
        heart.events.connected()
        heart.events.services(true)
        heart.events.subscribed(true)
        heart.events.notification(bytes(4,145)) // Worn incorrectly, but the link is up.
        assertNull(client.hr)
        assertEquals("已连接，等待有效心率",client.hrStatus)
        heart.events.notification(bytes(6,145))
        platform.advance(8_001)
        assertEquals("数据中断",client.hrStatus)
        assertTrue(changes.none {it})
        heart.events.disconnected()
        assertTrue(changes.last())
        lease.retry()
        assertFalse(changes.last())
        assertEquals(2,platform.attempts.size)
        lease.cancel()
        assertTrue(changes.last())
        client.forget("hr")
        assertFalse(changes.last())
    }

    @Test fun permissionAndRadioFailuresLeaveAnActionAfterTheUserFixesThem() {
        platform.saved["power"]=BleDevice("4iiii",powerMac,"power")
        val client=Ble(platform) {}
        platform.denial["power"]=BleIssue("需要附近设备权限",false)
        client.prepare()
        assertTrue(client.hasReconnectableDevice)
        platform.denial["power"]=BleIssue("蓝牙已关闭")
        client.prepare()
        assertTrue(client.hasReconnectableDevice)
        platform.advance(60_000)
        assertTrue(client.hasReconnectableDevice)
        platform.denial.clear()
        client.prepare()
        assertFalse(client.hasReconnectableDevice)
        platform.last("power").ready()
        assertFalse(client.hasReconnectableDevice)
    }

    @Test fun preparationCancellationReleasesOnlyNewLinksAndKeepsSavedDevices() {
        platform.saved["power"]=BleDevice("4iiii",powerMac,"power")
        platform.saved["hr"]=BleDevice("COROS",heartMac,"hr")
        val client=Ble(platform) {}
        client.select("power",powerMac)
        val power=platform.last("power");power.ready();power.events.notification(bytes(0,0,0,0))
        val lease=client.prepareScoped()
        val heart=platform.last("hr")
        lease.cancel();lease.cancel()
        assertFalse(power.commands.contains("close"))
        assertEquals(0,client.power)
        assertEquals(1,heart.commands.count {it=="close"})
        val attempts=platform.attempts.size
        heart.events.connected();heart.events.services(true);heart.events.subscribed(true)
        heart.events.notification(bytes(0,90))
        // Keep the pre-existing power link genuinely healthy while waiting for any
        // leaked heart retries. Silence would correctly trigger its own 30 s timeout.
        repeat(120) {
            power.events.notification(bytes(0,0,0,0))
            platform.advance(1000)
        }
        assertEquals(attempts,platform.attempts.size)
        assertFalse(power.commands.contains("close"))
        assertEquals(0,client.power)
        assertNull(client.hr)
        assertEquals(heartMac,client.selectedAddress("hr"))
    }

    @Test fun preparationCancellationStopsTimeoutsAndRetriesWithoutARecording() {
        platform.saved["power"]=BleDevice("4iiii",powerMac,"power")
        val client=Ble(platform) {}
        val lease=client.prepareScoped()
        platform.last("power").events.disconnected()
        lease.cancel()
        platform.advance(180_000)
        assertEquals(1,platform.attempts.size)
        assertFalse(client.isActive)
        assertEquals("待连接",client.powerStatus)
        assertFalse(client.scanning)
    }

    @Test fun preparationHandoffToRideKeepsConnectionsAndRideRetryPolicy() {
        platform.saved["power"]=BleDevice("4iiii",powerMac,"power")
        val client=Ble(platform) {}
        val lease=client.prepareScoped()
        val connection=platform.last("power");connection.ready()
        connection.events.notification(bytes(0,0,150,0))
        client.start();lease.cancel()
        assertFalse(connection.commands.contains("close"))
        assertEquals(150,client.power)
        connection.events.disconnected()
        platform.advance(1000)
        assertEquals(2,platform.attempts.size)
    }

    @Test fun preparationScopeDoesNotRestartOrCancelAnExistingAttempt() {
        platform.saved["power"]=BleDevice("4iiii",powerMac,"power")
        val client=Ble(platform) {}
        client.prepare()
        val existing=platform.last("power")
        val lease=client.prepareScoped()
        assertEquals(1,platform.attempts.size)
        lease.cancel()
        assertFalse(existing.commands.contains("close"))
        existing.ready();existing.events.notification(bytes(0,0,220,0))
        assertEquals(220,client.power)
    }

    @Test fun manualRetryOfOriginallyBorrowedLinkBecomesOwnedByPreparation() {
        platform.saved["power"]=BleDevice("4iiii",powerMac,"power")
        val client=Ble(platform) {}
        client.prepare()
        val original=platform.last("power")
        val lease=client.prepareScoped()
        original.events.disconnected() // Original attempt schedules its own retry.
        lease.retry() // Explicit action replaces that schedule with a page-owned attempt.
        val replacement=platform.last("power")
        assertNotSame(original,replacement)
        assertEquals(2,platform.attempts.size)
        lease.cancel()
        assertTrue(replacement.commands.contains("close"))
        replacement.events.connected();replacement.events.notification(bytes(0,0,255,0))
        lease.retry() // A closed page cannot revive its lease.
        platform.advance(180_000)
        assertEquals(2,platform.attempts.size)
        assertNull(client.power)
        assertEquals("待连接",client.powerStatus)
        assertEquals(powerMac,client.selectedAddress("power"))
    }

    @Test fun cancellingDiscoveryRejectsLateResultsWithoutDisconnectingPairedSensors() {
        ble.select("power",powerMac)
        val connection=platform.last("power")
        connection.ready()
        connection.events.notification(bytes(0,0,200,0))
        ble.scan()
        val stale=requireNotNull(platform.onAd)
        ble.cancelScan()
        assertFalse(ble.scanning)
        assertNull(platform.onAd)
        stale(Advertisement("late heart",heartMac,setOf(shortUuid("180d"))))
        assertTrue(ble.devices.isEmpty())
        platform.advance(15_000)
        assertFalse(ble.scanning)
        assertEquals(powerMac,ble.selectedAddress("power"))
        assertFalse(connection.commands.contains("close"))
        assertEquals(1,platform.attempts.size)
    }

    @Test fun discoverTwoRolesRememberDevicesAndRejectLateScanResults() {
        ble.scan()
        val oldScan = requireNotNull(platform.onAd)
        oldScan(Advertisement("附近音箱", "AA:BB:CC:00:00:03", emptySet()))
        oldScan(Advertisement("4iiii Left", powerMac, setOf(shortUuid("1818"))))
        oldScan(Advertisement("4iiii Left", powerMac, setOf(shortUuid("1818"))))
        oldScan(Advertisement(null, heartMac, setOf(shortUuid("180d"))))
        assertEquals(listOf("power", "hr"), ble.devices.map { it.role })
        ble.select("power", powerMac)
        ble.select("hr", heartMac)
        assertEquals(powerMac, platform.last("power").address)
        assertEquals(shortUuid("2a63"), platform.last("power").profile.measurement)
        assertEquals(shortUuid("2a37"), platform.last("hr").profile.measurement)
        assertEquals("4iiii Left", ble.powerName)
        assertEquals(heartMac, ble.selectedAddress("hr"))
        platform.advance(14_000)
        assertFalse(ble.scanning)
        ble.scan()
        oldScan(Advertisement("失效的扫描回调", powerMac, setOf(shortUuid("1818"))))
        assertTrue(ble.devices.isEmpty())
        val currentScan = requireNotNull(platform.onAd)
        currentScan(Advertisement("COROS PACE", heartMac, emptySet()))
        assertEquals("hr", ble.devices.single().role)
        ble.stop()
        val reopened = Ble(platform) {}
        reopened.start()
        assertEquals(4, platform.attempts.size)
        reopened.forget("power")
        reopened.stop()
        assertNull(platform.remembered("power"))
        assertEquals(heartMac, platform.remembered("hr")?.address)
    }

    @Test fun subscribeBothNotifyDropPacketsAndWrapCadenceCounters() {
        ble.select("power", powerMac)
        ble.select("hr", heartMac)
        val p = platform.last("power")
        val h = platform.last("hr")
        p.events.notification(crank(999, 1, 1))
        p.events.subscribed(true)
        assertNull(ble.power)
        p.events.connected()
        p.events.connected()
        p.events.services(true)
        p.events.services(true)
        h.ready()
        h.events.notification(bytes(1, 14, 1))  // uint16 heart rate
        // First notification may arrive before Android delivers its descriptor-write callback.
        p.events.notification(crank(200, 65535, 65024))
        assertNull(ble.power)
        p.events.subscribed(true)
        p.events.subscribed(true)
        for (c in listOf(p, h)) {
            assertEquals(listOf("discover", "enable", "cccd"), c.commands)
            assertArrayEquals(bytes(1, 0), c.cccd)
        }
        assertEquals(200, ble.power)
        assertNull(ble.cadence)
        assertEquals(270, ble.hr)
        platform.advance(2000)
        // One lost notification. Both uint16 counters wrapped; two turns took two seconds.
        p.events.notification(crank(234, 1, 1536))
        assertEquals(60, ble.cadence)
        assertEquals(234, ble.power)
        platform.advance(4000)
        p.events.notification(crank(0, 1, 1536))
        assertEquals(0, ble.power)
        assertEquals(0, ble.cadence)
        platform.advance(5001)
        assertNull(ble.power)
        assertNull(ble.cadence)
        assertNull(ble.hr)
        assertEquals("数据中断", ble.powerStatus)
    }

    @Test fun backoffIsIndependentCappedAndStaleCallbacksCannotOverwriteNewLink() {
        ble.select("power", powerMac)
        ble.select("hr", heartMac)
        val h = platform.last("hr")
        h.ready()
        var p = platform.last("power")
        p.ready()
        p.events.notification(crank(210, 10, 500))
        val first = p
        for (seconds in listOf(1, 2, 4, 8, 16, 30, 60)) {
            p.events.disconnected()
            assertNull(ble.power)
            val failedAt = platform.now()
            ble.start() // A repeated riding start must not short-circuit the retry timer.
            repeat(seconds) {
                h.events.notification(bytes(0, 142))
                platform.advance(999)
                assertSame(p, platform.last("power"))
                platform.advance(1)
            }
            p = platform.last("power")
            assertEquals(failedAt + 1000L * seconds, p.at)
            assertEquals(142, ble.hr)
        }
        p.ready()
        p.events.notification(crank(160, 99, 10000))
        assertEquals(160, ble.power)
        assertNull(ble.cadence)
        first.events.notification(crank(999, 100, 11024))
        first.events.disconnected()
        first.events.subscribed(false)
        assertEquals(160, ble.power)
        assertEquals("接收中", ble.powerStatus)
        assertEquals(1, platform.attempts.count { it.profile.role == "hr" })
        p.events.disconnected()
        platform.advance(1000)
        assertNotSame(p, platform.last("power"))  // Good notifications reset backoff to 1 s.
        val attempts = platform.attempts.size
        ble.stop()
        p.events.connected()
        platform.advance(120000)
        assertEquals(attempts, platform.attempts.size)
    }

    @Test fun cccdFailureDropsEarlyDataAndStaleCachedPacketStaysMissing() {
        ble.select("power", powerMac)
        val first = platform.last("power")
        first.events.connected()
        first.events.services(true)
        first.events.notification(crank(220, 10, 1000))
        first.events.subscribed(false)
        assertNull(ble.power)
        assertTrue(ble.powerStatus.contains("订阅未成功"))
        platform.advance(1000)
        val next = platform.last("power")
        next.events.connected()
        next.events.services(true)
        next.events.notification(crank(200, 11, 2024))
        platform.advance(6000)
        next.events.subscribed(true)
        assertNull(ble.power)
        assertNull(ble.powerAtMs)
        assertEquals("已连接，等待数据", ble.powerStatus)
        next.events.notification(crank(201, 12, 3048))
        assertEquals(platform.now(), ble.powerAtMs)
        assertEquals(201, ble.power)
    }

    @Test fun malformedHeartFramesDoNotMaskTimeoutAndNoContactDoesNotMasqueradeAsZero() {
        ble.select("hr", heartMac)
        val h = platform.last("hr")
        h.ready()
        h.events.notification(bytes(6, 145))
        val measured = ble.hrAtMs
        h.events.notification(bytes(1, 88)) // uint16 truncated
        assertEquals(measured, ble.hrAtMs)
        assertEquals(145, ble.hr)
        platform.advance(1000)
        h.events.notification(bytes(4, 145)) // contact supported but not detected
        assertNull(ble.hr)
        assertEquals("已连接，等待有效心率", ble.hrStatus)
        repeat(29) {
            platform.advance(1000)
            h.events.notification(byteArrayOf())
        }
        assertEquals(1, platform.attempts.size)
        platform.advance(1000)
        assertTrue(ble.hrStatus.contains("重连"))
        platform.advance(1000)
        assertEquals(2, platform.attempts.size)
    }

    @Test fun handshakeTimeoutsCancelCorrectGenerationAndUnsupportedServiceWaitsForUser() {
        ble.start()
        ble.select("hr", heartMac)
        platform.advance(16000)
        assertTrue(ble.hrStatus.contains("设备无响应"))
        platform.advance(1000)
        platform.last("hr").events.connected()
        platform.advance(12000)
        assertTrue(ble.hrStatus.contains("服务识别超时"))
        platform.advance(2000)
        platform.last("hr").events.connected()
        platform.last("hr").events.services(true)
        platform.advance(10000)
        assertTrue(ble.hrStatus.contains("订阅超时"))
        platform.advance(4000)
        val other = platform.last("hr")
        other.enableError = BleIssue("无心率服务", false)
        other.events.connected()
        other.events.services(true)
        assertEquals(listOf("discover", "enable", "close"), other.commands)
        assertEquals("无心率服务", ble.hrStatus)
        platform.advance(60000)
        assertEquals(4, platform.attempts.size)
        ble.forget("hr")
        other.events.notification(bytes(0, 199))
        assertNull(ble.hr)
        assertEquals("未选择", ble.hrStatus)
    }

    @Test fun idleConstructionDoesNotConnectAndPreparationStopsAfterThreeFailures() {
        platform.saved["power"]=BleDevice("4iiii",powerMac,"power")
        val ready=Ble(platform) {}
        assertTrue(platform.attempts.isEmpty())
        ready.prepare()
        platform.advance(60_000)
        assertEquals(3,platform.attempts.size)
        assertEquals("暂未连接 · 点按重试",ready.powerStatus)
        platform.advance(24*60*60_000L)
        assertEquals(3,platform.attempts.size)
        assertEquals(powerMac,ready.selectedAddress("power"))
        ready.prepare()
        assertEquals(4,platform.attempts.size)
        platform.last("power").ready()
        platform.last("power").events.notification(crank(0,0,0))
        assertEquals(0,ready.power)
    }

    @Test fun startingRideReactivatesSuspendedDeviceAndStoppingCancelsEveryRetry() {
        ble.select("power",powerMac)
        platform.advance(60_000)
        assertEquals(3,platform.attempts.size)
        ble.start()
        assertEquals(4,platform.attempts.size)
        platform.advance(10*60_000)
        assertTrue(platform.attempts.size>6)
        val old=platform.last("power")
        ble.stop()
        val count=platform.attempts.size
        old.events.connected();old.events.notification(crank(999,2,1000))
        platform.advance(24*60*60_000L)
        assertEquals(count,platform.attempts.size)
        assertEquals("待连接",ble.powerStatus)
        assertNull(ble.power)
        assertEquals(powerMac,ble.selectedAddress("power"))
        ble.start()
        assertEquals(count+1,platform.attempts.size)
    }

    @Test fun preparationFailureOfOneRoleDoesNotReleaseHealthyOtherRole() {
        ble.select("power",powerMac);ble.select("hr",heartMac)
        val heart=platform.last("hr");heart.ready()
        repeat(120) {heart.events.notification(bytes(6,145));platform.advance(1000)}
        assertEquals(3,platform.attempts.count {it.profile.role=="power"})
        assertEquals(1,platform.attempts.count {it.profile.role=="hr"})
        assertEquals(145,ble.hr)
        assertFalse(heart.commands.contains("close"))
        assertTrue(ble.hasReconnectableDevice)
        ble.prepareSensor("hr")
        assertEquals(3,platform.attempts.count {it.profile.role=="power"})
        assertEquals(1,platform.attempts.count {it.profile.role=="hr"})
        assertTrue(ble.hasReconnectableDevice)
        ble.prepare() // User retries only the unavailable role; the good GATT link is kept.
        assertFalse(ble.hasReconnectableDevice)
        assertEquals(1,platform.attempts.count {it.profile.role=="hr"})
    }
}
