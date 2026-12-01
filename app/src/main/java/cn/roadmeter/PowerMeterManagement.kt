package cn.roadmeter

import java.util.UUID

// The numeric-name 4iiii meter also advertises this 128-bit service alongside Cycling Power.
// Both UUIDs are used for identification only. Calibration uses the standard control point.
internal val fouriiiiServices = setOf(shortUuid("fddc"), UUID.fromString("5b774111-d526-7b9a-4ae7-e59d015d79ed"))
internal val powerControlPoint = shortUuid("2a66")

internal enum class MeterField(serviceId: String, characteristicId: String) {
    Maker("180a", "2a29"), VendorId("180a", "2a50"), Model("180a", "2a24"), Firmware("180a", "2a26"),
    Feature("1818", "2a65");

    val service = shortUuid(serviceId)
    val characteristic = shortUuid(characteristicId)

    companion object {
        fun match(service: UUID?, characteristic: UUID) =
            entries.find { it.service == service && it.characteristic == characteristic }
    }
}

internal data class MeterDetails(
    val maker: String? = null, val model: String? = null, val firmware: String? = null,
    val fouriiii: Boolean = false, val zeroSupported: Boolean = false,
    val reading: Boolean = true, val calibrating: Boolean = false, val result: String? = null,
    val needsReconnect: Boolean = false
)

/** Lives for one GATT connection. Standard reads finish before the battery poll starts. */
internal class PowerMeterManagement(
    private val gatt: GattConnection, private val radio: BlePlatform, fouriiii: Boolean,
    private val changed: () -> Unit, private val readyForBattery: () -> Unit
) {
    var details = MeterDetails(fouriiii = fouriiii)
        private set
    private var next = 0
    private var awaiting: MeterField? = null
    private var timer: Cancel? = null
    private enum class Zero { Idle, Subscribe, Command, Reconnect }
    private var zero = Zero.Idle

    fun readNext() {
        while (next < MeterField.entries.size) {
            val field = MeterField.entries[next++]
            if (runCatching { gatt.readMeterField(field) }.getOrDefault(false)) {
                awaiting = field
                timer = radio.later(5_000) { finishReading() }
                return
            }
        }
        finishReading()
    }

    private fun finishReading() {
        awaiting = null
        details = details.copy(reading = false)
        readyForBattery()
        changed()
    }

    fun fieldRead(field: MeterField, bytes: ByteArray?) {
        if (awaiting != field) return
        timer?.cancel()
        awaiting = null
        if (bytes != null) {
            fun deviceText() = bytes.decodeToString().trimEnd('\u0000').trim()
                .take(80).takeIf { it.isNotEmpty() && it.none(Char::isISOControl) }
            details = when (field) {
                MeterField.Maker -> deviceText().let { maker -> details.copy(maker = maker,
                    fouriiii = details.fouriiii || maker?.contains("4iiii", ignoreCase = true) == true) }
                // PnP ID uses the Bluetooth SIG company identifier only when source is 1.
                MeterField.VendorId -> details.copy(fouriiii = details.fouriiii || (bytes.size == 7 &&
                    bytes[0] == 1.toByte() && bytes[1] == 0x79.toByte() && bytes[2] == 0x06.toByte()))
                MeterField.Model -> details.copy(model = deviceText())
                MeterField.Firmware -> details.copy(firmware = deviceText())
                MeterField.Feature -> details.copy(zeroSupported = bytes.size == 4 &&
                    bytes[1].toInt() and 2 != 0 && runCatching { gatt.hasZeroControl() }.getOrDefault(false))
            }
        }
        readNext()
    }

    fun startZero() {
        if (details.reading || !details.zeroSupported || zero != Zero.Idle) return
        zero = Zero.Subscribe
        details = details.copy(calibrating = true, result = "正在校准，请保持曲柄静止")
        if (!runCatching { gatt.enableZeroIndications() }.getOrDefault(false)) {
            finishZero("未能连接校准服务，请重试")
            return
        }
        timer = radio.later(10_000) { timedOut() }
        changed()
    }

    fun indicationsEnabled(ok: Boolean) {
        if (zero != Zero.Subscribe) return
        timer?.cancel()
        if (!ok || !runCatching { gatt.writeZeroCommand() }.getOrDefault(false)) {
            finishZero("未能发送校准请求，请重试")
            return
        }
        zero = Zero.Command
        timer = radio.later(30_000) { timedOut() }
    }

    fun commandWritten(ok: Boolean) {
        if (zero == Zero.Command && !ok) finishZero("校准请求未送达")
    }

    fun indication(value: ByteArray) {
        if (zero != Zero.Command || value.size < 3 || value[0] != 0x20.toByte() || value[1] != 0x0c.toByte()) return
        finishZero(when (value[2].toInt()) {
            1 -> if (value.size == 5) "零点校准成功" else "设备回复不完整，请重新校准"
            2 -> "设备不支持此校准指令"
            else -> "功率计未完成校准，请卸下踏板负荷后重试"
        })
    }

    private fun timedOut() = finishZero("校准回复超时，请重新连接设备后再试", reconnect = true)

    private fun finishZero(message: String, reconnect: Boolean = false) {
        timer?.cancel()
        zero = if (reconnect) Zero.Reconnect else Zero.Idle
        details = details.copy(calibrating = false, result = message, zeroSupported = !reconnect && details.zeroSupported,
            needsReconnect = reconnect)
        changed()
    }

    fun close() { timer?.cancel() }
}
