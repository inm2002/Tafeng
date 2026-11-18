package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class DeviceCapabilitiesTest {
    @Test fun absentGpsDoesNotAskForPermissionsAndBarometerIsNotRequired() {
        assertEquals(CapabilityState.UNSUPPORTED, gpsCapabilityState(false, false, false, false))
        // No pressure input: GPS recording is usable independently of a barometer.
        assertEquals(CapabilityState.READY, gpsCapabilityState(true, true, true, true))
        assertEquals(CapabilityState.READY, gpsCapabilityState(false, true, true, true))
    }

    @Test fun gpsSeparatesPermissionSwitchAndUnavailableService() {
        assertEquals(CapabilityState.MISSING_PERMISSION, gpsCapabilityState(true, true, false, true))
        assertEquals(CapabilityState.DISABLED, gpsCapabilityState(true, true, true, false))
        assertEquals(CapabilityState.UNAVAILABLE, gpsCapabilityState(true, false, true, true))
        assertEquals(CapabilityState.UNAVAILABLE, gpsCapabilityState(true, true, true, null))
    }

    @Test fun classicBluetoothAloneCannotConnectBleSensors() {
        assertEquals(CapabilityState.UNSUPPORTED, bluetoothCapabilityState(false, true, true, true, null))
        assertEquals(CapabilityState.UNAVAILABLE, bluetoothCapabilityState(true, false, true, true, null))
    }

    @Test fun deniedNearbyDevicesDoesNotClaimBluetoothIsOff() {
        assertEquals(CapabilityState.MISSING_PERMISSION, bluetoothCapabilityState(true, true, false, null, null))
        assertEquals(CapabilityState.DISABLED, bluetoothCapabilityState(true, true, true, false, null))
        assertEquals(CapabilityState.READY, bluetoothCapabilityState(true, true, true, true, null))
    }

    @Test fun oldAndroidNeedsSystemLocationForBluetoothScan() {
        assertEquals(CapabilityState.DISABLED, bluetoothCapabilityState(true, true, true, true, false, true))
        assertEquals(CapabilityState.READY, bluetoothCapabilityState(true, true, true, true, true, true))
        assertEquals(CapabilityState.UNAVAILABLE, bluetoothCapabilityState(true, true, true, true, null, true))
    }

    @Test fun missingBatteryValuesStayMissingButRealZeroIsValid() {
        assertNull(capabilityBatteryLevel(-1, 100))
        assertNull(capabilityBatteryLevel(20, 0))
        assertNull(capabilityBatteryLevel(101, 100))
        assertEquals(0, capabilityBatteryLevel(0, 100))
        assertEquals(50, capabilityBatteryLevel(5, 10))
        assertNull(capabilityBatteryTemperature(Int.MIN_VALUE))
        assertNull(capabilityBatteryTemperature(900))
        assertEquals(0.0, capabilityBatteryTemperature(0)!!, 0.0)
        assertEquals(32.5, capabilityBatteryTemperature(325)!!, 0.0)
    }
}
