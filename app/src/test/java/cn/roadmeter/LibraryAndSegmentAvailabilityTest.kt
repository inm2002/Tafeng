package cn.roadmeter

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryAndSegmentAvailabilityTest {
    @get:Rule val temp = TemporaryFolder()
    private val first = listOf(RoutePoint(0.0, 0.0), RoutePoint(0.0, 0.00035))
    private val second = listOf(RoutePoint(0.0, 0.00038), RoutePoint(0.0, 0.00073))
    private val lines = listOf(first, second)

    @Test fun shortRunsCannotBorrowDistanceAcrossGapsAndLongRunsNeedNoMapLookup() {
        fun unexpected(): BikeCourse = error("No pause to reconstruct")
        assertFalse(canExtractHistorySegment(listOf(first), emptyList(), ::unexpected))
        assertFalse(canExtractHistorySegment(lines, listOf(ReplayPause(0, 2000, null)), ::unexpected))
        assertTrue(canExtractHistorySegment(listOf(first + second), emptyList(), ::unexpected))
    }

    @Test fun onlyValidatedJoinsCanCombineTwoShortRuns() {
        for (reason in listOf("auto", "manual")) {
            val pauses = listOf(ReplayPause(0, 2000, reason))
            assertFalse(canExtractHistorySegment(lines, pauses) { BikeCourse("断开", lines) })
            assertTrue(canExtractHistorySegment(lines, pauses) { BikeCourse("已连接", listOf(first + second)) })
        }
    }

    @Test fun aMissingLibraryIsEmptyButAnUnreadableDirectoryIsNot() {
        val library = CourseLibrary(temp.root)
        assertEquals(CourseListing(emptyList(), false), library.listing())
        temp.newFile("course-library-v1")
        assertEquals(CourseListing(emptyList(), true), library.listing())
    }

    @Test fun aBrokenHeaderDoesNotHideReadableCoursesAndRetrySeesRepairs() {
        val library = CourseLibrary(temp.root)
        val saved = library.save(BikeCourse("试骑", listOf(first + second)))
        val another = library.save(BikeCourse("返程", listOf((first + second).reversed())))
        val file = temp.root.resolve("course-library-v1/${another.id}.course")
        val original = file.readBytes()
        file.writeBytes(byteArrayOf(0))
        assertEquals(CourseListing(listOf(saved), true), library.listing())
        assertEquals(listOf(saved), library.list())
        file.writeBytes(original)
        val repaired = library.listing()
        assertFalse(repaired.incomplete)
        assertEquals(setOf(saved, another), repaired.entries.toSet())
    }
}
