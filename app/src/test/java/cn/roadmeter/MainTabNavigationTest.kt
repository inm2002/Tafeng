package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class MainTabNavigationTest {
    @Test fun selectingSettingsAlwaysOpensItsIndexIncludingAReselection() {
        val nav=MainTabNavigation()
        nav.select(3)
        for(area in SettingsArea.entries) {
            nav.settingsArea=area
            assertFalse(nav.showBar(null,null,false))
            nav.select(2)
            nav.select(3)
            assertNull(nav.settingsArea)
            assertTrue(nav.showBar(null,null,false))
        }
        nav.settingsArea=SettingsArea.Voice
        nav.select(3)
        assertNull(nav.settingsArea)
    }
    @Test fun barBelongsOnlyToTheFourPrimaryDestinations() {
        val nav=MainTabNavigation()
        for(tab in 0..3) {
            nav.select(tab)
            assertTrue(nav.showBar(null,null,false))
            assertFalse(nav.showBar(1,null,false))
            assertFalse(nav.showBar(null,"maps",false))
            assertFalse(nav.showBar(null,null,true))
        }
        nav.select(1)
        nav.devices.open(PairStep.Detail)
        assertFalse(nav.showBar(null,null,false))
        nav.select(0)
        nav.select(1)
        assertEquals(PairStep.Devices,nav.devices.current)
    }
    @Test fun preparingFromACourseReturnsToItsCallerWithoutStackingAnotherPreparation() {
        val pages=MainPanels()
        pages.open("courses")
        pages.open("prepare")
        pages.open("prepareCourses")
        pages.open("prepare")
        assertEquals(listOf("courses","prepare"),pages.path)
        pages.back()
        assertEquals("courses",pages.current)
        pages.back()
        assertNull(pages.current)
        pages.open("prepare")
        pages.open("prepareDevices")
        pages.back()
        assertEquals("prepare",pages.current)
        pages.clear()
        assertNull(pages.current)
    }

    @Test fun searchReturnsToTheActualScreenThatOpenedIt() {
        val paths=listOf(
            listOf(PairStep.Detail,PairStep.Search,PairStep.Test),
            listOf(PairStep.Phone,PairStep.Search),
            listOf(PairStep.Search),
            listOf(PairStep.Type,PairStep.Prepare,PairStep.Phone,PairStep.Search,PairStep.Test))
        for(visited in paths) {
            val nav=PairNavigation()
            visited.forEach(nav::open)
            (listOf(PairStep.Devices)+visited).reversed().forEach { expected ->
                assertEquals(expected,nav.current)
                nav.back()
            }
            assertEquals(listOf(PairStep.Devices),nav.path)
        }
    }
    @Test fun returningToAnExistingPairingStepDoesNotDuplicateItsRoot() {
        val nav=PairNavigation()
        nav.open(PairStep.Search)
        nav.open(PairStep.Test)
        nav.open(PairStep.Search)
        assertEquals(listOf(PairStep.Devices,PairStep.Search),nav.path)
        nav.reset()
        nav.open(PairStep.Devices)
        nav.back()
        assertEquals(listOf(PairStep.Devices),nav.path)
    }
    @Test fun homeDeepLinkRetainsRoleOnRecreationAndReadsOldSavedPaths() {
        val nav=PairNavigation()
        nav.openDevice("hr")
        val restored=PairNavigation.restore(nav.saved())
        assertEquals("hr",restored.role)
        assertEquals(PairStep.Detail,restored.current)
        restored.back()
        assertEquals(PairStep.Devices,restored.current)
        assertEquals(PairStep.Detail,PairNavigation.restore(listOf("Devices","Detail")).current)
    }
}
