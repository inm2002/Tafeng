package cn.roadmeter

import android.Manifest.permission
import org.junit.Assert.*
import org.junit.Test

class RidePermissionsTest {
    private val location = listOf(permission.ACCESS_COARSE_LOCATION,permission.ACCESS_FINE_LOCATION)
    private val nearby = listOf(permission.BLUETOOTH_SCAN,permission.BLUETOOTH_CONNECT)

    @Test fun retryOnlyAsksForTheMissingNearbyPermissionsOnAndroid12AndLater() {
        for (sdk in listOf(31,32,33,35)) {
            assertEquals(nearby,ridePermissions("retrySensors",sdk,true) { false })
            assertEquals(listOf(permission.BLUETOOTH_CONNECT),
                ridePermissions("retrySensors",sdk,true) { it==permission.BLUETOOTH_SCAN })
            assertTrue(ridePermissions("retrySensors",sdk,true) { it in nearby }.isEmpty())
        }
    }

    @Test fun olderAndroidUsesLocationForBle() {
        for (sdk in listOf(26,29,30)) {
            assertEquals(location,ridePermissions("retrySensors",sdk,true) { false })
            assertTrue(ridePermissions("retrySensors",sdk,true) { it==permission.ACCESS_FINE_LOCATION }.isEmpty())
        }
    }

    @Test fun preparationOnlyIncludesNearbyForSavedDevicesAndGpsNeverAsksForBle() {
        assertEquals(location,ridePermissions("gps",35,true) { false })
        assertEquals(location,ridePermissions("prepare",32,false) { false })
        assertEquals(location + permission.POST_NOTIFICATIONS,ridePermissions("prepare",35,false) { false })
        assertEquals(location + nearby + permission.POST_NOTIFICATIONS,ridePermissions("prepare",35,true) { false })
    }
}
