package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class MainTabNavigationTest {
    @Test fun preparationRequiresTheSameRouteWhenRestoringANestedPanel() {
        val path = listOf("homeCourses", "prepare:abc", "prepareDevices")
        assertEquals(listOf("homeCourses"), MainPanels.restorePath(path, null))
        assertEquals(listOf("homeCourses"), MainPanels.restorePath(path, "def"))
        assertEquals(listOf("homeCourses", "prepare", "prepareDevices"), MainPanels.restorePath(path, "abc"))
        assertEquals(listOf("prepare"), MainPanels.restorePath(listOf("prepare"), null))
    }

    @Test fun savedDeviceCheckSurvivesPermissionAndBluetoothSetupExactlyOnce() {
        for (reconnect in listOf(false, true)) {
            val nav = PairNavigation()
            nav.openFromHome("hr", saved = true)
            val requested = PairAction.Test("AA:BB:CC:DD:EE:FF", reconnect)
            nav.request(requested, showPhone = true)
            val restored = PairNavigation.restore(nav.saved())
            assertEquals("hr", restored.role)
            assertEquals(PairStep.Phone, restored.current)
            assertNull(restored.takeIfReady(false))
            assertEquals(requested, restored.takeIfReady(true))
            assertEquals(listOf(PairStep.Detail, PairStep.Test), restored.path)
            assertNull(restored.takeIfReady(true))
            assertNull(PairNavigation.restore(restored.saved()).takeIfReady(true))
        }
    }

    @Test fun permissionOnAnInlinePageReturnsToTheRightSearchScopeOnlyOnce() {
        val nav = PairNavigation()
        nav.request(PairAction.Scan)
        val restored = PairNavigation.restore(nav.saved())
        assertEquals(PairAction.Scan, restored.takeIfReady(true))
        assertTrue(restored.searchAllRoles)
        assertNull(restored.takeIfReady(true))
        restored.back()
        restored.openFromHome("hr", saved = false)
        restored.request(PairAction.Scan)
        assertEquals(PairAction.Scan, restored.takeIfReady(true))
        assertFalse(restored.searchAllRoles)
        assertEquals(listOf(PairStep.Prepare, PairStep.Search), restored.path)
    }

    @Test fun cancellingOrLeavingSetupDropsThePendingAction() {
        val nav = PairNavigation()
        nav.openDevice("power")
        nav.request(PairAction.Test("AA:BB:CC:DD:EE:FF", true), showPhone = true)
        assertTrue(nav.back())
        assertEquals(PairStep.Detail, nav.current)
        assertNull(nav.takeIfReady(true))
        nav.request(PairAction.Scan)
        nav.reset()
        assertNull(PairNavigation.restore(nav.saved()).takeIfReady(true))
    }

    @Test fun choosingADeviceSkipsSetupOnceThePhoneIsReady() {
        for(viaPermission in listOf(false,true)) {
            val nav=PairNavigation()
            nav.chooseTypeFromHome()
            nav.role="hr"
            nav.request(PairAction.Scan, showPhone = viaPermission)
            nav.takeIfReady(true)
            val restored=PairNavigation.restore(nav.saved())
            assertFalse(restored.searchAllRoles)
            assertEquals("hr",restored.role)
            assertTrue(restored.back())
            assertEquals(PairStep.Type,restored.current)
            assertFalse(restored.back())
        }
    }
    @Test fun permissionDoesNotChangeWhichDevicesCanBeDiscovered() {
        val nav=PairNavigation()
        nav.request(PairAction.Scan, showPhone = true)
        nav.takeIfReady(true)
        assertTrue(nav.searchAllRoles)
        nav.back()
        assertEquals(PairStep.Devices,nav.current)
        nav.openDevice("power")
        nav.request(PairAction.Scan, showPhone = true)
        nav.takeIfReady(true)
        assertFalse(nav.searchAllRoles)
        nav.back()
        assertEquals(PairStep.Detail,nav.current)
    }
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

    @Test fun satelliteDetailsReturnToPreparationEvenAfterOpeningFromACourse() {
        val pages = MainPanels()
        pages.open("courses")
        pages.open("prepare")
        pages.open("gnss")
        pages.open("gnss")
        val restored = MainPanels(pages.path)
        restored.back()
        assertEquals("prepare", restored.current)
        restored.back()
        assertEquals("courses", restored.current)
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

    @Test fun addDeviceFromHomeStartsAtTypeAndBackReturnsThroughTypeEvenAfterRestoration() {
        val tabs = MainTabNavigation()
        for (kind in listOf("power", "hr")) {
            tabs.openHomePairing()
            assertEquals(1, tabs.selected)
            assertFalse(tabs.showBar(null, null, false))
            assertEquals(listOf(PairStep.Type), tabs.devices.path)
            tabs.devices.role = kind
            tabs.devices.open(PairStep.Prepare)
            tabs.devices.open(PairStep.Search)
            val nav = PairNavigation.restore(tabs.devices.saved())
            assertTrue(nav.fromHome)
            assertFalse(nav.searchAllRoles)
            assertEquals(kind, nav.role)
            assertTrue(nav.back())
            assertEquals(PairStep.Prepare, nav.current)
            assertTrue(nav.back())
            assertEquals(PairStep.Type, nav.current)
            assertFalse(nav.back())
            assertTrue(nav.fromHome)
            tabs.select(0)
            assertEquals(PairStep.Devices, tabs.devices.current)
        }
    }

    @Test fun homeShortcutsOpenTheRightSensorWithoutStartingASearchOrInsertingTheDeviceList() {
        val tabs = MainTabNavigation()
        for (kind in listOf("power", "hr")) for (saved in listOf(false, true)) {
            tabs.openHomeSensor(kind, saved)
            assertEquals(1, tabs.selected)
            assertFalse(tabs.showBar(null, null, false))
            val expected = if (saved) PairStep.Detail else PairStep.Prepare
            val nav = PairNavigation.restore(tabs.devices.saved())
            assertEquals(kind, nav.role)
            assertEquals(listOf(expected), nav.path)
            assertTrue(nav.fromHome)
            assertFalse(nav.back())
            tabs.select(0)
            assertFalse(tabs.devices.fromHome)
            assertEquals(PairStep.Devices, tabs.devices.current)
        }
    }

    @Test fun searchFromHomeStaysFilteredAcrossPermissionChecksAndRestoration() {
        for (viaPhone in listOf(false, true)) {
            val tabs = MainTabNavigation()
            tabs.openHomeSensor("hr", saved = false)
            if (viaPhone) tabs.devices.open(PairStep.Phone)
            tabs.devices.open(PairStep.Search)
            val nav = PairNavigation.restore(tabs.devices.saved())
            assertFalse(nav.searchAllRoles)
            assertEquals("hr", nav.role)
            assertTrue(nav.back())
            if (viaPhone) assertTrue(nav.back())
            assertEquals(PairStep.Prepare, nav.current)
            assertFalse(nav.back())

            tabs.select(1)
            if (viaPhone) tabs.devices.open(PairStep.Phone)
            tabs.devices.open(PairStep.Search)
            assertTrue(tabs.devices.searchAllRoles)
            assertFalse(tabs.devices.fromHome)
        }
    }
}
