package cn.roadmeter

import org.junit.Assert.assertEquals
import org.junit.Test

class CourseLibraryFilterTest {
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
}
