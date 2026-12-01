@file:Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")

package cn.roadmeter

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.UUID

internal fun shortUuid(short: String): UUID = UUID.fromString("0000" + short + "-0000-1000-8000-00805f9b34fb")
internal data class SensorProfile(val role: String, val service: UUID, val measurement: UUID)
private val batteryService = shortUuid("180f")
private val batteryLevel = shortUuid("2a19")
internal val powerProfile = SensorProfile("power", shortUuid("1818"), shortUuid("2a63"))
internal val heartProfile = SensorProfile("hr", shortUuid("180d"), shortUuid("2a37"))

internal data class Advertisement(val name: String?, val address: String, val services: Set<UUID>, val rssi: Int? = null,
                                  val fouriiii: Boolean = false)
internal class BleIssue(val detail: String, val retryable: Boolean = true) : RuntimeException(detail)
internal fun interface Cancel { fun cancel() }

internal interface GattEvents {
    fun connected()
    fun disconnected()
    fun services(ok: Boolean)
    fun subscribed(ok: Boolean)
    fun battery(level: Int?) {}
    fun meterField(field: MeterField, bytes: ByteArray?) {}
    fun zeroSubscribed(ok: Boolean) {}
    fun zeroWritten(ok: Boolean) {}
    fun zeroIndication(bytes: ByteArray) {}
    fun notification(bytes: ByteArray)
    fun notificationAt(bytes: ByteArray, receivedAtMs: Long) { notification(bytes) }
    fun diagnostic(action: String, fields: Map<String, Any?>) {}
}

internal interface GattConnection {
    fun discover()
    fun enableNotifications()
    fun writeCccd(value: ByteArray)
    fun hasBatteryLevel(): Boolean = false
    fun readBattery(): Boolean = false
    fun hasFouriiiiService(): Boolean = false
    fun readMeterField(field: MeterField): Boolean = false
    fun hasZeroControl(): Boolean = false
    fun enableZeroIndications(): Boolean = false
    fun writeZeroCommand(): Boolean = false
    fun close()
}

/** Callbacks are asynchronous, serialized on the main thread. Each connection has its own sink. */
internal interface BlePlatform {
    fun now(): Long
    fun later(delayMs: Long, run: () -> Unit): Cancel
    fun remembered(role: String): BleDevice?
    fun remember(role: String, device: BleDevice?)
    fun scan(result: (Advertisement) -> Unit, failed: (Int) -> Unit): Cancel
    fun connect(profile: SensorProfile, address: String, events: GattEvents): GattConnection
}

@SuppressLint("MissingPermission")
internal class AndroidBlePlatform(context: Context) : BlePlatform {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val adapter get() = app.getSystemService(BluetoothManager::class.java)?.adapter
    private val prefs = app.getSharedPreferences("ride_ble", Context.MODE_PRIVATE)
    private val cccd = shortUuid("2902")

    override fun now() = SystemClock.elapsedRealtime()
    override fun later(delayMs: Long, run: () -> Unit): Cancel {
        val task = Runnable(run)
        main.postDelayed(task, delayMs)
        return Cancel { main.removeCallbacks(task) }
    }

    override fun remembered(role: String): BleDevice? {
        val address = prefs.getString(role, null) ?: return null
        return BleDevice(prefs.getString(role + "_name", null) ?: address, address, role,
            prefs.getBoolean(role + "_4iiii", false))
    }

    override fun remember(role: String, device: BleDevice?) {
        prefs.edit().putString(role, device?.address).putString(role + "_name", device?.name)
            .putBoolean(role + "_4iiii", device?.fouriiii == true).apply()
    }

    private fun granted(permission: String) = app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    private fun radio(): BluetoothAdapter {
        if (Build.VERSION.SDK_INT >= 31 && !granted(Manifest.permission.BLUETOOTH_CONNECT)) {
            throw BleIssue("需要附近设备权限", false)
        }
        val radio = adapter ?: throw BleIssue("此手机没有可用的蓝牙", false)
        if (!radio.isEnabled) throw BleIssue("蓝牙已关闭")
        return radio
    }

    override fun scan(result: (Advertisement) -> Unit, failed: (Int) -> Unit): Cancel {
        val perm = if (Build.VERSION.SDK_INT >= 31) Manifest.permission.BLUETOOTH_SCAN else Manifest.permission.ACCESS_FINE_LOCATION
        if (!granted(perm)) throw BleIssue("缺少扫描权限", false)
        val scanner = radio().bluetoothLeScanner ?: throw BleIssue("请打开手机蓝牙")
        val callback = object : ScanCallback() {
            override fun onScanResult(type: Int, report: ScanResult) {
                val rec = report.scanRecord ?: return
                val ad = try {
                    Advertisement(rec.deviceName ?: report.device.name, report.device.address,
                        (rec.serviceUuids.orEmpty().map { it.uuid } + rec.serviceData.orEmpty().keys.map { it.uuid }).toSet(),
                        report.rssi, rec.getManufacturerSpecificData(0x0679) != null)
                } catch (_: SecurityException) { return }
                main.post { result(ad) }
            }

            override fun onScanFailed(code: Int) { main.post { failed(code) } }
        }
        scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
        return Cancel { try { scanner.stopScan(callback) } catch (_: RuntimeException) { } }
    }

    override fun connect(profile: SensorProfile, address: String, events: GattEvents): GattConnection {
        val cb = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) {
                main.post {
                    events.diagnostic("android_connection",mapOf("statusCode" to status,"newState" to state))
                    if (status != BluetoothGatt.GATT_SUCCESS || state == BluetoothProfile.STATE_DISCONNECTED) events.disconnected()
                    else if (state == BluetoothProfile.STATE_CONNECTED) events.connected()
                }
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                main.post {
                    runCatching {
                        val service=g.getService(profile.service)
                        val measurement=service?.getCharacteristic(profile.measurement)
                        events.diagnostic("android_discovery",mapOf("statusCode" to status,"service" to profile.service.toString(),
                            "serviceFound" to (service!=null),"measurement" to profile.measurement.toString(),
                            "properties" to measurement?.properties,"cccdPresent" to (measurement?.getDescriptor(cccd)!=null),
                            "characteristics" to service?.characteristics?.map { it.uuid.toString() }))
                    }
                    events.services(status == BluetoothGatt.GATT_SUCCESS)
                }
            }

            override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
                if (d.uuid == cccd && isControl(d.characteristic)) main.post { events.zeroSubscribed(status == BluetoothGatt.GATT_SUCCESS) }
                if (d.uuid == cccd && isMeasurement(d.characteristic)) main.post {
                    events.diagnostic("android_cccd_ack",mapOf("statusCode" to status,"descriptor" to d.uuid.toString()))
                    events.subscribed(status == BluetoothGatt.GATT_SUCCESS)
                }
            }

            private fun isMeasurement(c: BluetoothGattCharacteristic) =
                c.uuid == profile.measurement && c.service?.uuid == profile.service

            private fun isControl(c: BluetoothGattCharacteristic) =
                c.uuid == powerControlPoint && c.service?.uuid == powerProfile.service

            override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
                if (isControl(c)) main.post { events.zeroWritten(status == BluetoothGatt.GATT_SUCCESS) }
            }

            private fun readResult(c: BluetoothGattCharacteristic, bytes: ByteArray?, status: Int) {
                MeterField.match(c.service?.uuid, c.uuid)?.let { field ->
                    val data = bytes?.takeIf { status == BluetoothGatt.GATT_SUCCESS }?.copyOf()
                    main.post { events.meterField(field, data) }
                    return
                }
                if (c.uuid != batteryLevel || c.service?.uuid != batteryService) return
                val level = bytes?.singleOrNull()?.toInt()?.and(0xff)?.takeIf { status == BluetoothGatt.GATT_SUCCESS && it <= 100 }
                main.post { events.battery(level) }
            }

            override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
                readResult(c, value, status)
            }

            override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
                if (Build.VERSION.SDK_INT < 33) readResult(c, c.value, status)
            }

            private fun valueChanged(c: BluetoothGattCharacteristic, value: ByteArray) {
                if (isMeasurement(c)) {
                    val at=now();val copy=value.copyOf()
                    main.post { events.notificationAt(copy,at) }
                } else if (isControl(c)) {
                    val data = value.copyOf()
                    main.post { events.zeroIndication(data) }
                }
            }

            override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) =
                valueChanged(c, value)

            override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
                if (Build.VERSION.SDK_INT < 33) c.value?.let { valueChanged(c, it) }
            }
        }
        val g = radio().getRemoteDevice(address).connectGatt(app, false, cb,
            BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, main) ?: throw BleIssue("未能建立连接")
        return object : GattConnection {
            override fun discover() { if (!g.discoverServices()) throw BleIssue("无法识别服务") }

            private lateinit var config: BluetoothGattDescriptor

            override fun enableNotifications() {
                val c = g.getService(profile.service)?.getCharacteristic(profile.measurement)
                val d = c?.getDescriptor(cccd)
                if (c == null || d == null || c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY == 0) {
                    val detail = if (profile.role == "hr") "无心率服务，请开启心率广播并重新选择" else "未发现功率服务，请重新选择"
                    throw BleIssue(detail, false)
                }
                if (!g.setCharacteristicNotification(c, true)) throw BleIssue("无法接收通知")
                config = d
            }

            override fun writeCccd(value: ByteArray) {
                val d = config
                val ok = if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, value) == BluetoothStatusCodes.SUCCESS
                else {
                    d.value = value
                    g.writeDescriptor(d)
                }
                if (!ok) throw BleIssue("订阅失败")
            }

            private fun batteryCharacteristic() = g.getService(batteryService)?.getCharacteristic(batteryLevel)
            override fun hasBatteryLevel() = batteryCharacteristic()?.let {
                it.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0
            } == true
            override fun readBattery() = batteryCharacteristic()?.let { g.readCharacteristic(it) } == true

            override fun hasFouriiiiService() = fouriiiiServices.any { g.getService(it) != null }
            override fun readMeterField(field: MeterField): Boolean {
                val c = g.getService(field.service)?.getCharacteristic(field.characteristic) ?: return false
                return c.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0 && g.readCharacteristic(c)
            }
            private fun control() = g.getService(powerProfile.service)?.getCharacteristic(powerControlPoint)
            override fun hasZeroControl(): Boolean {
                val c = control() ?: return false
                val required = BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_INDICATE
                return c.properties and required == required && c.getDescriptor(cccd) != null
            }
            override fun enableZeroIndications(): Boolean {
                val c = control() ?: return false
                val d = c.getDescriptor(cccd) ?: return false
                if (!g.setCharacteristicNotification(c, true)) return false
                val value = BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                if (Build.VERSION.SDK_INT >= 33) return g.writeDescriptor(d, value) == BluetoothStatusCodes.SUCCESS
                d.value = value
                return g.writeDescriptor(d)
            }
            override fun writeZeroCommand(): Boolean {
                val c = control() ?: return false
                val bytes = byteArrayOf(0x0c)
                val type = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                if (Build.VERSION.SDK_INT >= 33) return g.writeCharacteristic(c, bytes, type) == BluetoothStatusCodes.SUCCESS
                c.writeType = type
                c.value = bytes
                return g.writeCharacteristic(c)
            }

            override fun close() {
                try { g.disconnect() } catch (_: RuntimeException) { }
                try { g.close() } catch (_: RuntimeException) { }
            }
        }
    }
}
