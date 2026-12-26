package cn.roadmeter

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class RegionLandmarksTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun installsOnlyAnEntireValidatedIndex() = runBlocking {
        val root = folder.root
        val target = File(root, MapsforgePoi.FILE_NAME)
        target.writeText("old")
        val data = "new".toByteArray()
        for (size in listOf(1L,3L,4L)) {
            try {
                stageLandmarks(root, size, { data.inputStream() }, { false }, { fail() })
                fail("accepted a malformed or mismatched file")
            } catch (_: IOException) { }
            assertArrayEquals(arrayOf(target.name), root.list())
            assertEquals("old", target.readText())
        }
        stageLandmarks(root, null, { data.inputStream() }, { it.readText()=="new" },
            { it.copyTo(target, overwrite=true) })
        assertEquals("new",target.readText())
        assertArrayEquals(arrayOf(target.name), root.list())
    }

    @Test fun interruptionCleansOnlyTheStagingArea() = runBlocking {
        val root = folder.root
        val roads = File(root, "tiles.db").apply { writeText("roads") }
        try {
            stageLandmarks(root, 3, { "new".byteInputStream() },
                { throw CancellationException("interrupted") }, { fail() })
            fail()
        } catch (_: CancellationException) { }
        assertArrayEquals(arrayOf(roads.name), root.list())
        assertEquals("roads", roads.readText())
    }

    @Test fun stallLimitResetsWhileTheDownloadKeepsMoving() {
        var now = 0L
        val progress = LandmarkProgress { now }
        repeat(6) { now += 55_000L; progress.observe(it+1L) }
        now += 59_999L
        progress.observe(6L)
        now++
        assertThrows(IOException::class.java) { progress.observe(6L) }
    }
}
