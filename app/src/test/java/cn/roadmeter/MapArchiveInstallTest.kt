package cn.roadmeter

import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest

class MapArchiveInstallTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun restartReclaimsInterruptedTransfersWithoutTouchingPublishedRoadsOrPoi() {
        val installed = temp.newFolder("a".repeat(64))
        val stale = temp.newFolder(".import-abandoned")
        for (part in MapPart.entries) {
            part.fileIn(installed).writeText("installed")
            part.fileIn(stale).writeText("incomplete")
        }
        cleanMapStages(temp.root)
        assertFalse(stale.exists())
        assertEquals("installed", File(installed, "tiles.db").readText())
        assertEquals("installed", File(installed, "landmarks.poi").readText())
    }

    @Test fun unknownProviderSizeStillProducesExactContentIdAndFinalProgress() = runBlocking {
        val body = ByteArray(256 * 1024 + 13) { it.toByte() }
        val digest = MessageDigest.getInstance("SHA-256")
        val events = mutableListOf<Pair<Long, Long?>>()
        val destination = File(temp.root, "published")
        stageMapFile(temp.root, MapPart.ROADS, null, { body.inputStream() }, digest,
            { n, total -> events += n to total }) { stage, file ->
            assertEquals("tiles.db", file.name)
            assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(body), digest.digest())
            assertTrue(stage.renameTo(destination))
        }
        assertEquals(listOf(0L to null, body.size.toLong() to body.size.toLong()), events)
        assertArrayEquals(body, File(destination, "tiles.db").readBytes())
    }

    @Test fun roadAndPoiRejectOversizedInputOnTheFirstExcessBlock() = runBlocking {
        for (part in MapPart.entries) {
            val input = ByteArrayInputStream(ByteArray(512 * 1024))
            val failure = runCatching {
                stageMapFile(temp.root, part, 10, { input }) { _, _ -> fail("published a bad archive") }
            }.exceptionOrNull()
            assertTrue(failure is InvalidMapArchive)
            assertTrue(input.available() > 0)
            assertTrue(temp.root.listFiles()!!.isEmpty())
        }
    }

    @Test fun truncatedOrMissingSourceDoesNotOfferTheSameDamagedFileForRetry() = runBlocking {
        for (bytes in listOf(null, byteArrayOf(), byteArrayOf(1, 2))) {
            val failure = runCatching {
                stageMapFile(temp.root, MapPart.ROADS, 3, { bytes?.inputStream() }) { _, _ -> fail() }
            }.exceptionOrNull()
            if (bytes == null) assertTrue(failure is UnavailableMapDownload)
            else assertTrue(failure is InvalidMapArchive)
            assertFalse(keepMapTransferAfter(failure as Exception))
            assertTrue(temp.root.listFiles()!!.isEmpty())
        }
    }

    @Test fun cancellationAtFinalProgressCannotPublishOrTouchTheInstalledCopy() = runBlocking {
        val prior = File(temp.root, "installed").apply { writeText("old") }
        val task = launch {
            stageMapFile(temp.root, MapPart.ROADS, 3, { "new".byteInputStream() },
                progress = { n, total -> if (n == total) cancel() }) { _, _ -> fail("published after cancel") }
        }
        task.join()
        assertTrue(task.isCancelled)
        assertArrayEquals(arrayOf(prior), temp.root.listFiles())
        assertEquals("old", prior.readText())
    }

    @Test fun malformedMbtilesMetadataFallsBackWithoutShiftingCoordinates() {
        assertEquals(listOf(170.0, -12.0, -170.0, 15.0), mbtilesBounds(" 170,-12,-170,15 "))
        for (raw in listOf("120,30,,122,31", "120,30,bad,122,31", "120,30,122,31,", "NaN,30,122,31",
            "181,30,122,31", "120,32,122,31", "120,30,120,31")) {
            assertNull(raw, mbtilesBounds(raw))
        }
    }
}
