package cn.roadmeter

import android.Manifest.permission
import org.junit.Assert.*
import org.junit.Test

class RidePermissionsTest {
    private val location = listOf(permission.ACCESS_COARSE_LOCATION,permission.ACCESS_FINE_LOCATION)
    private val nearby = listOf(permission.BLUETOOTH_SCAN,permission.BLUETOOTH_CONNECT)

    @Test fun retryOnlyAsksForTheMissingNearbyPermissionsOnAndroid12AndLater() {
        for (sdk in listOf(31,32,33,35)) {
            assertEquals(nearby,ridePermissions("retrySensors",sdk) { false })
            assertEquals(listOf(permission.BLUETOOTH_CONNECT),
                ridePermissions("retrySensors",sdk) { it==permission.BLUETOOTH_SCAN })
            assertTrue(ridePermissions("retrySensors",sdk) { it in nearby }.isEmpty())
        }
    }

    @Test fun notificationAtStartNeverRequestsLocationOrNearby() {
        assertEquals(listOf(permission.POST_NOTIFICATIONS),ridePermissions("rideNotification",35){false})
        assertTrue(ridePermissions("rideNotification",35){true}.isEmpty())
        assertTrue(ridePermissions("rideNotification",30){false}.isEmpty())
    }

    @Test fun olderAndroidUsesLocationForBle() {
        for (sdk in listOf(26,29,30)) {
            assertEquals(location,ridePermissions("retrySensors",sdk) { false })
            assertTrue(ridePermissions("retrySensors",sdk) { it==permission.ACCESS_FINE_LOCATION }.isEmpty())
        }
    }

    @Test fun openingPreparationDoesNotAskAndGpsOnlyIncludesLocation() {
        for (sdk in listOf(26,30,31,33,35)) {
            assertTrue(ridePermissions("prepare",sdk) { false }.isEmpty())
            assertEquals(location,ridePermissions("gps",sdk) { false })
            assertTrue(ridePermissions("gps",sdk) { it==permission.ACCESS_FINE_LOCATION }.isEmpty())
        }
    }
}
