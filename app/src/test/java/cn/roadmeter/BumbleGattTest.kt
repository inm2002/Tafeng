package cn.roadmeter

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.Closeable
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Opt-in software HCI integration. Run tools/ble/run.ps1 after installing Google Bumble 0.0.226. */
class BumbleGattTest {
    private class Pipe(script: File) : Closeable, BleCommandPort {
        private val process = ProcessBuilder(System.getenv("ROAD_BLE_PYTHON") ?: "python", "-u", script.absolutePath)
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        private val input = process.outputStream.bufferedWriter()
        private val lines = LinkedBlockingQueue<String>()

        init {
            thread(isDaemon = true, name = "virtual-ble-output") {
                process.inputStream.bufferedReader().use { reader -> reader.forEachLine(lines::put) }
                lines.put("EOF")
            }
            try { check(read() == "READY") { "Virtual controllers failed to initialize" } }
            catch (failure: Throwable) { close(); throw failure }
        }

        private fun read() = checkNotNull(lines.poll(15, TimeUnit.SECONDS)) { "Virtual controller timed out" }
        override fun request(vararg args: String): String {
            input.write(args.joinToString(" "))
            input.newLine()
            input.flush()
            val line = read()
            check(line.startsWith("OK ")) { args.first() + " failed: " + line }
            return line.removePrefix("OK ")
        }
        override fun close() {
            runCatching { input.write("QUIT\n"); input.flush(); input.close() }
            if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly()
        }
    }

    @Test fun realAttWritesAndNotificationsAcrossThreeVirtualControllers() {
        assumeTrue("Opt-in HCI integration: tools/ble/run.ps1", System.getenv("ROAD_BLE_HCI") == "1")
        val script = File(System.getenv("ROAD_BLE_SCRIPT") ?: "../tools/ble/virtual_pair.py")
        Pipe(script).use { pipe ->
            println(BumbleScenario.run(pipe))
        }
    }
}
