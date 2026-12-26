package cn.roadmeter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RideFocusAppFilterTest {
    private val chat=FocusApp("消息","cn.chat.social")
    private val team=FocusApp("消息","cn.chat.team")
    private val maps=FocusApp("地图","cn.maps")
    private val apps=listOf(chat,team,maps)

    @Test fun searchAcceptsDisplayNamesOrPackageNamesAndKeepsDistinctApps() {
        assertEquals(listOf(chat,team),filterFocusApps(apps,emptySet(),false," 消息 "))
        assertEquals(listOf(team),filterFocusApps(apps,emptySet(),false," CHAT.TeAm "))
    }

    @Test fun searchWithinSelectionNeverAddsUnselectedMatches() {
        val chosen=setOf(team.packageName,maps.packageName)
        assertEquals(listOf(team),filterFocusApps(apps,chosen,true,"消息"))
        assertTrue(filterFocusApps(apps,chosen,true,"social").isEmpty())
        assertEquals(listOf(team,maps),filterFocusApps(apps,chosen,true,""))
        assertEquals(apps,filterFocusApps(apps,chosen,false,""))
    }

    @Test fun aPreviouslyAllowedPackageHiddenByAndroidCanOnlyBeRemoved() {
        val hidden=FocusApp(null,"cn.missing")
        val chosen=setOf(hidden.packageName,chat.packageName)
        assertEquals(listOf(chat,hidden),filterFocusApps(apps,chosen,true,""))
        assertEquals(listOf(hidden),filterFocusApps(emptyList(),chosen,true,"missing"))
        assertTrue(filterFocusApps(apps,chosen,false,"missing").isEmpty())
        assertTrue(filterFocusApps(apps,chosen-hidden.packageName,true,"missing").isEmpty())
    }
}
