@file:Suppress("DEPRECATION")

package cn.roadmeter.sensorsim

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import java.util.UUID

private fun uuid(id: String) = UUID.fromString("0000$id-0000-1000-8000-00805f9b34fb")
private val cccd = uuid("2902")
private val powerService = uuid("1818")
private val heartService = uuid("180d")
private val watts = uuid("2a63")
private val pulse = uuid("2a37")
private val readable = mapOf(uuid("2a65") to byteArrayOf(8,0,0,0), // crank revolution data supported
    uuid("2a5d") to byteArrayOf(5), // left crank
    uuid("2a38") to byteArrayOf(2)) // wrist

/** A single foreground GATT server. All session state and Android callbacks run on the main thread. */
@SuppressLint("MissingPermission")
internal class Peripheral(private val context: Context, private val report: (String) -> Unit) {
    private val handler = Handler(Looper.getMainLooper())
    private val manager = context.getSystemService(BluetoothManager::class.java)
    private var server: BluetoothGattServer? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var adCallback: AdvertiseCallback? = null
    private var session = 0L
    var coasting = false
    var silencePower = false
    val active get() = server != null
    private var frames = TestFrames()
    private val peers = mutableMapOf<BluetoothDevice, MutableSet<UUID>>()
    private data class Packet(val device: BluetoothDevice, val attribute: BluetoothGattCharacteristic, val bytes: ByteArray)
    private val queue = NotifyQueue<Packet, BluetoothDevice> { it.device }
    private var powerSent = 0
    private var heartSent = 0
    private var lastPower = 0
    private var lastHeart = 0
    private var advertising = false
    private var lastIssue: String? = null
    private val notifyTimeout = Runnable {
        queue.inFlight?.let { failPeer(it.device,"等待发送回执超时") }
    }
    private val startupTimeout = Runnable { stop("系统建立测试服务超时。请检查蓝牙并重试。") }

    private fun service(id: UUID, measurement: UUID, vararg readIds: String): BluetoothGattService {
        val svc = BluetoothGattService(id,BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val value = BluetoothGattCharacteristic(measurement,BluetoothGattCharacteristic.PROPERTY_NOTIFY,0)
        value.addDescriptor(BluetoothGattDescriptor(cccd,BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE))
        svc.addCharacteristic(value)
        for (readId in readIds) svc.addCharacteristic(BluetoothGattCharacteristic(uuid(readId),
            BluetoothGattCharacteristic.PROPERTY_READ,BluetoothGattCharacteristic.PERMISSION_READ))
        return svc
    }
    private val tick = object : Runnable {
        override fun run() {
            val gatt = server ?: return
            val (power, heart) = frames.step(coasting)
            lastPower = power[2].toInt() and 255
            lastHeart = heart[1].toInt() and 255
            if (queue.idle) {
                val p = gatt.getService(powerService)?.getCharacteristic(watts)
                val h = gatt.getService(heartService)?.getCharacteristic(pulse)
                for ((peer, subscriptions) in peers) {
                    if (p != null && watts in subscriptions && !silencePower) queue.add(Packet(peer,p,power))
                    if (h != null && pulse in subscriptions) queue.add(Packet(peer,h,heart))
                }
                drain()
            }
            if (!active) return
            status()
            handler.postDelayed(this,1000)
        }
    }

    fun start() {
        if (active) return
        try {
            val bluetooth = manager ?: run { report("系统没有提供蓝牙服务。"); return }
            val adapter = bluetooth.adapter
            if (adapter == null || !adapter.isEnabled) { report("请先在系统设置打开蓝牙。"); return }
            advertiser = adapter.bluetoothLeAdvertiser
            if (advertiser == null) {
                report("这部手机未提供 BLE 外设广播能力，请换一台支持广播的 Android 手机。"); return
            }
            val id = ++session
            val gatt = bluetooth.openGattServer(context,callbacks(id)) ?: error("GATT 服务不可用")
            server = gatt
            frames = TestFrames()
            powerSent = 0
            heartSent = 0
            lastIssue = null
            if (!gatt.addService(service(powerService,watts,"2a65","2a5d"))) error("无法建立功率服务")
            handler.postDelayed(startupTimeout,12_000)
            report("正在注册功率与心率 GATT 服务…")
        } catch (e: RuntimeException) { stop("无法开始广播，请检查附近设备权限及手机蓝牙。") }
    }

    private fun beginAdvertising(id: Long) {
        val callback = object : AdvertiseCallback() {
            override fun onStartSuccess(settings: AdvertiseSettings) = onSession(id) {
                advertising = true
                handler.removeCallbacks(startupTimeout)
                tick.run()
            }
            override fun onStartFailure(errorCode: Int) = onSession(id) { stop("广播失败（$errorCode），请检查手机是否支持外设模式。") }
        }
        adCallback = callback
        val data = AdvertiseData.Builder().addServiceUuid(ParcelUuid(powerService)).addServiceUuid(ParcelUuid(heartService)).build()
        val settings = AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
            .setConnectable(true).setTimeout(0).build()
        advertiser?.startAdvertising(settings,data,callback)
    }

    private fun status() {
        val p = peers.count { watts in it.value }
        val h = peers.count { pulse in it.value }
        report("广播中 · 已连接 ${peers.size} 台\n功率订阅 $p   ·   心率订阅 $h\n" +
            (if (silencePower) "功率通知已暂停" else "$lastPower W") + "   ·   $lastHeart bpm\n系统已发送  功率 $powerSent 包   心率 $heartSent 包" +
            (lastIssue?.let { "\n上次连接异常  $it" } ?: ""))
    }

    private fun onSession(id: Long, action: () -> Unit) {
        handler.post {
            if (session == id && active) {
                try { action() } catch (_: RuntimeException) { stop("蓝牙操作中断。请检查权限和蓝牙后重新广播。") }
            }
        }
    }

    private fun callbacks(id: Long) = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, s: BluetoothGattService) = onSession(id) {
            if (status != BluetoothGatt.GATT_SUCCESS) stop("GATT 服务注册失败（$status）。")
            else if (s.uuid == powerService) {
                if (server?.addService(service(heartService,pulse,"2a38")) != true) stop("无法注册心率服务。")
            } else if (s.uuid == heartService) beginAdvertising(id)
        }
        override fun onConnectionStateChange(d: BluetoothDevice, code: Int, state: Int) = onSession(id) {
            if (code == BluetoothGatt.GATT_SUCCESS && state == BluetoothProfile.STATE_CONNECTED) peers.getOrPut(d) { mutableSetOf() }
            else if (state == BluetoothProfile.STATE_DISCONNECTED || code != BluetoothGatt.GATT_SUCCESS) {
                peers.remove(d)
                if (queue.discardPeer(d)) handler.removeCallbacks(notifyTimeout)
                drain()
            }
            if (advertising && active) status()
        }
        override fun onCharacteristicReadRequest(d: BluetoothDevice, request: Int, offset: Int, c: BluetoothGattCharacteristic) =
            onSession(id) { read(d,request,offset,readable[c.uuid]) }
        override fun onDescriptorReadRequest(d: BluetoothDevice, request: Int, offset: Int, desc: BluetoothGattDescriptor) =
            onSession(id) {
                val subscribed = peers[d]?.contains(desc.characteristic.uuid) == true
                read(d,request,offset, if (desc.uuid == cccd) byteArrayOf(if (subscribed) 1 else 0,0) else null)
            }
        override fun onDescriptorWriteRequest(d: BluetoothDevice, request: Int, desc: BluetoothGattDescriptor,
                                              prepared: Boolean, needResponse: Boolean, offset: Int, value: ByteArray) {
            val data = value.copyOf()
            onSession(id) {
                val field = desc.characteristic.uuid
                val result = when {
                    prepared || desc.uuid != cccd || (field != watts && field != pulse) -> BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED
                    offset != 0 -> BluetoothGatt.GATT_INVALID_OFFSET
                    data.size != 2 -> BluetoothGatt.GATT_INVALID_ATTRIBUTE_LENGTH
                    data.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) -> {
                        peers.getOrPut(d) { mutableSetOf() }.add(field)
                        BluetoothGatt.GATT_SUCCESS
                    }
                    data.contentEquals(BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE) -> {
                        peers[d]?.remove(field)
                        queue.discardQueued { it.device == d && it.attribute.uuid == field }
                        BluetoothGatt.GATT_SUCCESS
                    }
                    else -> BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED
                }
                if (needResponse) server?.sendResponse(d,request,result,0,null)
                if (advertising) status()
            }
        }
        override fun onExecuteWrite(d: BluetoothDevice, request: Int, execute: Boolean) = onSession(id) {
            server?.sendResponse(d,request,BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED,0,null)
            Unit
        }
        override fun onNotificationSent(d: BluetoothDevice, code: Int) = onSession(id) {
            val packet = queue.complete(d) ?: return@onSession
            handler.removeCallbacks(notifyTimeout)
            if (code != BluetoothGatt.GATT_SUCCESS) { failPeer(d,"通知发送失败（$code）"); return@onSession }
            if (packet.attribute.uuid == watts) powerSent++ else heartSent++
            drain()
            if (active) status()
        }
    }

    private fun read(d: BluetoothDevice, req: Int, offset: Int, value: ByteArray?) {
        val code = when {
            value == null -> BluetoothGatt.GATT_READ_NOT_PERMITTED
            offset !in 0..value.size -> BluetoothGatt.GATT_INVALID_OFFSET
            else -> BluetoothGatt.GATT_SUCCESS
        }
        server?.sendResponse(d,req,code,offset,if (code == BluetoothGatt.GATT_SUCCESS) value?.copyOfRange(offset,value.size) else null)
    }

    private fun failPeer(device: BluetoothDevice, reason: String) {
        peers.remove(device)
        if (queue.discardPeer(device)) handler.removeCallbacks(notifyTimeout)
        lastIssue = reason
        try {
            server?.cancelConnection(device)
        } catch (_: SecurityException) { stop("附近设备权限已撤销，请授权后重新广播。"); return }
          catch (_: RuntimeException) { /* A disconnected peer may already be absent from the stack. */ }
        if (advertising) status()
        drain()
    }
    private fun drain() {
        val gatt = server ?: return
        val packet = queue.next() ?: return
        val sent = try {
            if (Build.VERSION.SDK_INT >= 33) {
                val result = gatt.notifyCharacteristicChanged(packet.device,packet.attribute,false,packet.bytes)
                if (result == BluetoothStatusCodes.ERROR_MISSING_BLUETOOTH_CONNECT_PERMISSION ||
                    result == BluetoothStatusCodes.ERROR_BLUETOOTH_NOT_ENABLED) {
                    stop("系统蓝牙或附近设备权限不可用，请检查后重新广播。")
                    return
                }
                result == BluetoothStatusCodes.SUCCESS
            } else {
                packet.attribute.value = packet.bytes
                gatt.notifyCharacteristicChanged(packet.device,packet.attribute,false)
            }
        } catch (_: SecurityException) { stop("附近设备权限已撤销，请授权后重新广播。"); return }
          catch (_: RuntimeException) { false }
        if (!sent) failPeer(packet.device,"系统拒绝向该设备发送通知")
        else handler.postDelayed(notifyTimeout,6000)
    }

    fun stop(message: String = "已断开并停止广播。重新开始即可测试记忆设备重连。") {
        ++session
        handler.removeCallbacksAndMessages(null)
        val gatt = server
        server = null
        adCallback?.let { runCatching { advertiser?.stopAdvertising(it) } }
        for (d in peers.keys) runCatching { gatt?.cancelConnection(d) }
        runCatching { gatt?.close() }
        advertiser = null
        adCallback = null
        advertising = false
        queue.clear()
        peers.clear()
        report(message)
    }
}
