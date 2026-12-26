package cn.roadmeter

import android.os.PowerManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RideBackgroundPolicyTest {
    @Test fun brandGuidesMatchCommonSubBrandsAndSettingDestinations() {
        for (brand in listOf("Xiaomi", " REDMI ", "POCO")) {
            val guide = rideBackgroundGuide(brand, null)
            assertEquals(RideBackgroundGuide.Xiaomi, guide)
            assertFalse(guide.searchSettings)
        }
        for ((brand, expected) in listOf(
            "HUAWEI" to RideBackgroundGuide.HuaweiHonor,
            "HONOR" to RideBackgroundGuide.HuaweiHonor,
            "OPPO" to RideBackgroundGuide.Oppo,
            "OnePlus" to RideBackgroundGuide.Oppo,
            "realme" to RideBackgroundGuide.Oppo,
            "vivo" to RideBackgroundGuide.Vivo,
            "iQOO" to RideBackgroundGuide.Vivo
        )) {
            val guide = rideBackgroundGuide(brand, null)
            assertEquals(expected, guide)
            assertTrue(guide.searchSettings)
        }
    }

    @Test fun unknownDevicesGetGenericAppSettingsWithoutGuessingFromSubstrings() {
        assertEquals(RideBackgroundGuide.Vivo, rideBackgroundGuide("iQOO", "Xiaomi"))
        assertEquals(RideBackgroundGuide.Oppo, rideBackgroundGuide("unknown", "OPPO"))
        assertEquals(RideBackgroundGuide.General, rideBackgroundGuide(null, null))
        assertEquals(RideBackgroundGuide.General, rideBackgroundGuide("not-vivo", "generic"))
        assertFalse(rideBackgroundGuide("google", "Google").searchSettings)
    }

    @Test fun wholeAppNotificationBlockTakesPriorityOverTheRideChannel() {
        assertEquals(RideNotificationIssue.AppBlocked, rideNotificationIssue(false, false))
        assertEquals(RideNotificationIssue.AppBlocked, rideNotificationIssue(false, null))
        assertEquals(RideNotificationIssue.ChannelBlocked, rideNotificationIssue(true, false))
        assertEquals(RideNotificationIssue.ChannelBlocked, rideNotificationIssue(null, false))
    }

    @Test fun uncreatedChannelsAndUnavailableSystemServicesAreNotTreatedAsBlocked() {
        assertNull(rideNotificationIssue(true, null))
        assertNull(rideNotificationIssue(null, null))
        assertNull(rideNotificationIssue(true, true))
    }

    @Test fun riderCanFindTheGuideBySymptomOrSettingsName() {
        for (query in listOf("锁屏 断轨", "锁屏断轨", "熄屏断轨", "后台运行", "省电策略", "轨迹中断", "骑行通知", "电池优化")) {
            assertEquals(listOf(SettingItem.Capabilities), matchingSettings(query))
        }
    }

    @Test fun powerSaverOnlyWarnsAboutReportedScreenOffEffects() {
        assertNull(ridePowerSaveMessage(false, PowerManager.LOCATION_MODE_ALL_DISABLED_WHEN_SCREEN_OFF))
        assertNull(ridePowerSaveMessage(null, null))
        for (mode in listOf(null, PowerManager.LOCATION_MODE_NO_CHANGE, PowerManager.LOCATION_MODE_FOREGROUND_ONLY)) {
            assertEquals("省电模式已开启。", ridePowerSaveMessage(true, mode))
        }
        for (mode in listOf(PowerManager.LOCATION_MODE_GPS_DISABLED_WHEN_SCREEN_OFF,
            PowerManager.LOCATION_MODE_ALL_DISABLED_WHEN_SCREEN_OFF)) {
            assertTrue(ridePowerSaveMessage(true, mode)!!.contains("暂停 GPS"))
        }
        assertTrue(ridePowerSaveMessage(true, PowerManager.LOCATION_MODE_THROTTLE_REQUESTS_WHEN_SCREEN_OFF)!!
            .contains("降低定位频率"))
    }
}
