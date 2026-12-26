package cn.roadmeter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CourseLibraryFilterTest {
    @Test fun activeAndRecoveredRidesKeepTheirOwnTargetAfterPendingSelectionIsConsumed() {
        val preparation = CourseSelection(false, "route", "segment", null)
        assertEquals("segment", preparation.target)
        assertTrue(preparation.canRemove("segment", segment = true))
        for (pending in listOf(null, "old")) {
            val riding = CourseSelection(true, "route", pending, "segment")
            assertEquals("segment", riding.target)
            assertFalse(riding.canRemove("segment", segment = true))
            assertFalse(riding.canRemove("route", segment = false))
            assertTrue(riding.canRemove("segment", segment = false))
            assertTrue(riding.canRemove("route", segment = true))
        }
        assertNull(CourseSelection(true, null, "old", null).target)
        assertNull(CourseSelection(false, null, null, "old").target)
    }

    @Test fun searchAcceptsNamesAndGroupsAndKeepsUnclassifiedSeparate() {
        val city = CourseEntry("one", "滨河 Loop", 2500.0, "通勤")
        val hill = CourseEntry("two", "滨河山路", 1400.0, "爬坡")
        val plain = CourseEntry("three", "林道", 800.0)
        val entries = listOf(city, hill, plain)
        assertEquals(listOf(city), filterLibraryEntries(entries, "  loop  通勤 ", null))
        assertEquals(listOf(hill), filterLibraryEntries(entries, "滨河", "爬坡"))
        assertEquals(listOf(plain), filterLibraryEntries(entries, "", ""))
        assertEquals(entries, filterLibraryEntries(entries, "", null))
    }

    @Test fun selectedRouteMovesFirstWithoutMixingInHiddenRoutesOrMutatingTheSource() {
        val first = CourseEntry("a", "北环", 1800.0, "通勤")
        val second = CourseEntry("b", "河道 Loop", 3200.0, "通勤")
        val chosen = CourseEntry("c", "西山 Loop", 6100.0, "爬坡")
        val rows = listOf(first, second, chosen)
        assertEquals(listOf(chosen,first,second),filterLibraryEntries(rows,"",null,chosen.id))
        assertEquals(listOf(first,second),filterLibraryEntries(rows,"","通勤",chosen.id))
        assertEquals(listOf(second),filterLibraryEntries(rows," loop　通勤 ",null,chosen.id))
        assertTrue(filterLibraryEntries(rows,"西山","通勤",chosen.id).isEmpty())
        assertEquals(listOf(first,second,chosen),rows)
    }

    @Test fun selectedIdSurvivesRenamingRegroupingAndMissingEntries() {
        val first = CourseEntry("a", "南线", 1100.0)
        val renamed = first.copy(id = "b", name = "跨江大桥", category = "夜骑")
        val rows = listOf(first, renamed)
        assertEquals(listOf(renamed,first),filterLibraryEntries(rows,"",null,"b"))
        assertEquals(listOf(first),filterLibraryEntries(rows,"","","b"))
        assertEquals(listOf(renamed),filterLibraryEntries(rows,"夜骑 跨江","夜骑","b"))
        assertEquals(rows,filterLibraryEntries(rows,"",null,"removed"))
    }
}
