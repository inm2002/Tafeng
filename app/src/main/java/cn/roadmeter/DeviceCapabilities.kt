package cn.roadmeter

import android.Manifest.permission
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import androidx.core.location.LocationManagerCompat

internal enum class CapabilityState { READY, UNSUPPORTED, UNAVAILABLE, MISSING_PERMISSION, DISABLED }

internal data class DeviceCapabilities(
    val gps: CapabilityState,
    val bluetooth: CapabilityState,
    val bluetoothEnabled: Boolean?,
    val legacyBluetoothLocationEnabled: Boolean?,
    val modernBluetoothPermissions: Boolean,
    val barometer: Boolean?,
    val ambientTemperatureSensor: Boolean?,
    val batteryLevelPercent: Int?,
    val batteryTemperatureC: Double?
)

/** A provider is stronger evidence than an incomplete OEM feature declaration. */
internal fun gpsCapabilityState(
    advertised: Boolean, providerAvailable: Boolean?, precisePermission: Boolean, enabled: Boolean?
): CapabilityState = when {
    !advertised && providerAvailable != true -> CapabilityState.UNSUPPORTED
    providerAvailable == false -> CapabilityState.UNAVAILABLE
    !precisePermission -> CapabilityState.MISSING_PERMISSION
    providerAvailable == null || enabled == null -> CapabilityState.UNAVAILABLE
    !enabled -> CapabilityState.DISABLED
    else -> CapabilityState.READY
}

internal fun bluetoothCapabilityState(
    hasBle: Boolean, adapterAvailable: Boolean?, permissionsGranted: Boolean,
    enabled: Boolean?, legacyLocationEnabled: Boolean?, requiresLocationSwitch: Boolean = false
): CapabilityState = when {
    !hasBle -> CapabilityState.UNSUPPORTED
    adapterAvailable == false -> CapabilityState.UNAVAILABLE
    !permissionsGranted -> CapabilityState.MISSING_PERMISSION
    adapterAvailable == null || enabled == null -> CapabilityState.UNAVAILABLE
    requiresLocationSwitch && legacyLocationEnabled == null -> CapabilityState.UNAVAILABLE
    !enabled || legacyLocationEnabled == false -> CapabilityState.DISABLED
    else -> CapabilityState.READY
}

internal fun capabilityBatteryLevel(level: Int, scale: Int): Int? =
    if (scale > 0 && level in 0..scale) (level * 100.0 / scale).toInt() else null

internal fun capabilityBatteryTemperature(tenths: Int): Double? =
    tenths.takeUnless { it == Int.MIN_VALUE }?.div(10.0)?.takeIf { it in -20.0..80.0 }

/** Android 8–11 still require the location switch to discover BLE devices. */
internal fun LocationManager?.legacyBleLocationEnabled(): Boolean? =
    this?.let { runCatching { LocationManagerCompat.isLocationEnabled(it) }.getOrNull() }

/** One system snapshot. Does not register listeners, acquire location, scan BLE, or contact a server. */
@SuppressLint("MissingPermission")
internal fun readDeviceCapabilities(context: Context): DeviceCapabilities {
    val app = context.applicationContext
    fun granted(name: String) = app.checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED
    fun feature(name: String) = app.packageManager.hasSystemFeature(name)
    val precise = granted(permission.ACCESS_FINE_LOCATION)
    val locations = app.getSystemService(LocationManager::class.java)
    val provider = runCatching { locations?.allProviders?.contains(LocationManager.GPS_PROVIDER) }.getOrNull()
    val gpsEnabled = runCatching { locations?.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrNull()
    val modern = Build.VERSION.SDK_INT >= 31
    val blePermissions = if (modern) granted(permission.BLUETOOTH_SCAN) && granted(permission.BLUETOOTH_CONNECT) else precise
    val adapter = runCatching { app.getSystemService(BluetoothManager::class.java)?.adapter }
    val adapterAvailable = if (adapter.isSuccess) adapter.getOrNull() != null else null
    val bluetoothEnabled = if (!modern || granted(permission.BLUETOOTH_CONNECT))
        runCatching { adapter.getOrNull()?.isEnabled }.getOrNull() else null
    val legacyLocationEnabled = if (modern) null else locations.legacyBleLocationEnabled()
    val sensors = app.getSystemService(SensorManager::class.java)
    fun sensorAvailable(type: Int): Boolean? = runCatching { sensors?.let { it.getDefaultSensor(type) != null } }.getOrNull()
    // Query the sticky system report once; a null receiver never subscribes to broadcasts.
    val battery = runCatching { app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull()
    return DeviceCapabilities(
        gps = gpsCapabilityState(feature(PackageManager.FEATURE_LOCATION_GPS), provider, precise, gpsEnabled),
        bluetooth = bluetoothCapabilityState(feature(PackageManager.FEATURE_BLUETOOTH_LE), adapterAvailable,
            blePermissions, bluetoothEnabled, legacyLocationEnabled, requiresLocationSwitch = !modern),
        bluetoothEnabled = bluetoothEnabled,
        legacyBluetoothLocationEnabled = legacyLocationEnabled,
        modernBluetoothPermissions = modern,
        barometer = sensorAvailable(Sensor.TYPE_PRESSURE),
        ambientTemperatureSensor = sensorAvailable(Sensor.TYPE_AMBIENT_TEMPERATURE),
        batteryLevelPercent = capabilityBatteryLevel(battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1,
            battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1),
        batteryTemperatureC = capabilityBatteryTemperature(battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE)
    )
}
