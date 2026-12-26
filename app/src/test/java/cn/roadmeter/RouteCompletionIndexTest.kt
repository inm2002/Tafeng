package cn.roadmeter

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteCompletionIndexTest {
    private fun point(meters: Int) = RoutePoint(0.0, Math.toDegrees(meters / 6371000.0))
    private fun course(from: Int, to: Int) = BikeCourse("沿河", listOf(listOf(point(from), point(to))))
    private val route = course(0, 150)
    private val entry = CourseEntry("forward", route.name, route.distanceM)
    private fun ride(id: Long, start: Long = id * 100_000L) =
        Ride(id, start, start + 30_000, 30, 30, 300.0, 0.0, null, null, null, null, null, "saved")

    private fun completed(ride: Ride, matcher: SegmentMatcher) =
        listOf(SegmentResult(matcher.entry.id, matcher.entry.name, ride.startMs, ride.startMs + 15_000))

    @Test fun onlyCompleteForwardPassesCountAndImpossibleRidesAreSkipped() = runBlocking {
        val courses = mapOf(entry.id to route, "reverse" to course(150, 0), "partial" to course(30, 230))
        val entries = courses.map { (id, track) -> CourseEntry(id, track.name, track.distanceM) }
        val history = listOf(ride(3).copy(isSimulated = true), ride(2).copy(distanceM = 50.0), ride(1))
        val replayed = mutableListOf<Long>()
        val result = RouteCompletionIndex().find(entries, 0L, { history }, { courses[it.id] }, { ride, matchers ->
            replayed += ride.id
            val replay = RecordedSegmentReplay(matchers, emptyList(), allowStopCheck = true)
            for ((i, x) in (-10..160 step 10).withIndex()) {
                replay.sample(Sample(ride.startMs + i * 1000L, i.toLong(), i * 10.0, 36.0,
                    null, null, null, null, null, point(x).lat, point(x).lon, 1, horizontalAccuracyM = 6.0))
            }
            replay.finish()
        })
        assertEquals(listOf(1L), replayed)
        assertEquals(setOf(entry.id), result.ids)
        assertFalse(result.failed)
    }

    @Test fun missesOnlyCheckAddedRidesAndRevisionInvalidatesTheWholeCache() = runBlocking {
        val index = RouteCompletionIndex()
        val replayed = mutableListOf<Long>()
        var history = listOf(ride(2))
        suspend fun find(revision: Long) = index.find(listOf(entry), revision, { history }, { route }, { ride, matchers ->
            replayed += ride.id
            matchers.map { if (ride.id == 1L && revision == 0L) completed(ride, it) else emptyList() }
        }).ids
        assertTrue(find(0L).isEmpty())
        assertTrue(find(0L).isEmpty())
        history = history + ride(1)
        assertEquals(setOf(entry.id), find(0L))
        assertEquals(setOf(entry.id), find(0L))
        assertEquals(listOf(2L, 1L), replayed)
        replayed.clear()
        assertTrue(find(1L).isEmpty())
        assertEquals(listOf(1L, 2L), replayed.sorted())
    }

    @Test fun aLegacySourceCanDisappearWithoutDeletingTheMatchingRide() = runBlocking {
        val index = RouteCompletionIndex()
        val source = ride(1)
        val proof = ride(2)
        var history = listOf(proof, source)
        val legacy = entry.copy(mayUseRecordedSource = true)
        val split = route.copy(segments = listOf(listOf(point(0), point(70)), listOf(point(75), point(150))))
        suspend fun find(item: CourseEntry) = index.find(listOf(item), 0L, { history },
            { if (it.mayUseRecordedSource && source in history) route else split },
            { ride, matchers -> matchers.map { completed(ride, it) } }).ids
        assertEquals(setOf(entry.id), find(legacy))
        history = listOf(proof)
        assertTrue(find(legacy).isEmpty())
        history = listOf(proof, source)
        assertEquals(setOf(entry.id), find(legacy))
        assertTrue(find(entry).isEmpty()) // Same ID reimported with authoritative breaks.
    }

    @Test fun deletingTheMatchingRideOrReusingItsIdCannotKeepTheTrophy() = runBlocking {
        val index = RouteCompletionIndex()
        val original = ride(2)
        val other = ride(1)
        val replacement = ride(2, start = 900_000L)
        val replayed = mutableListOf<Ride>()
        suspend fun find(vararg rides: Ride) = index.find(listOf(entry), 0L, { rides.toList() }, { route }, { ride, matchers ->
            replayed += ride
            matchers.map { if (ride == original) completed(ride, it) else emptyList() }
        }).ids
        assertEquals(setOf(entry.id), find(original, other))
        assertTrue(find(replacement, other).isEmpty())
        assertTrue(replacement in replayed)
        assertEquals(setOf(entry.id), find(original, other))
        assertTrue(find(other).isEmpty())
    }

    @Test fun removingTheFirstMatchFallsBackToAnOlderUnexaminedRide() = runBlocking {
        val index = RouteCompletionIndex()
        val replayed = mutableListOf<Long>()
        var history = listOf(ride(2), ride(1))
        suspend fun find() = index.find(listOf(entry), 0L, { history }, { route }, { ride, matchers ->
            replayed += ride.id
            matchers.map { completed(ride, it) }
        }).ids
        assertEquals(setOf(entry.id), find())
        assertEquals(listOf(2L), replayed)
        history = history.drop(1)
        assertEquals(setOf(entry.id), find())
        assertEquals(listOf(2L, 1L), replayed)
    }

    @Test fun unreadableRoutesCanRetryWithoutSuppressingOtherMatches() = runBlocking {
        val index = RouteCompletionIndex()
        val entries = listOf(entry, entry.copy(id = "missing"), entry.copy(id = "broken"))
        var retry = false
        suspend fun find() = index.find(entries, 0L, { listOf(ride(1)) }, { item ->
            when {
                retry || item.id == entry.id -> route
                item.id == "missing" -> null
                else -> throw IOException("无法读取路书")
            }
        }, { ride, matchers -> matchers.map { completed(ride, it) } })
        val partial = find()
        assertTrue(partial.failed)
        assertEquals(setOf(entry.id), partial.ids)
        retry = true
        val recovered = find()
        assertFalse(recovered.failed)
        assertEquals(entries.map { it.id }.toSet(), recovered.ids)
    }
}
