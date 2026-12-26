package cn.roadmeter

import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LegacyManualCourseTest {
    @get:Rule val temp = TemporaryFolder()
    private val library by lazy { CourseLibrary(temp.root) }
    private val ride = Ride(1L, 0L, 23000L, 23, 6, 80.0, 0.0, null, null, null, null, null, "saved",
        title = "湖畔")
    private fun fix(ms: Long, segment: Int, x: Int) = Sample(
        ms, ms / 1000, 80.0, 0.0, null, null, null, null, null,
        0.0, x / 111195.0, segment, horizontalAccuracyM = 5.0, fixObservedMs = ms)
    private val samples = listOf(fix(1000, 1, -40), fix(3000, 1, 0), fix(21000, 2, 6), fix(23000, 2, 46))
    private val source = RecordedCourseSource(ride, recordedRuns(samples), listOf(ReplayPause(3200, 20000, "manual")))
    private val noMap: PauseRoadLookup = { _, _, _ -> PauseRoadMatch.Unavailable }
    private val raw = BikeCourse("湖畔", routeSegments(samples))
    private fun file(id: String) = File(temp.root, "course-library-v1/$id.course")
    private fun save111(course: BikeCourse): String {
        val id = library.save(course).id
        RandomAccessFile(file(id), "rw").use { it.writeInt(0x54464333) }
        return id
    }

    @Test fun editedTitleAndCategorySurviveReadOnlyRepairAndSourceChanges() {
        val id = save111(raw)
        library.updateDetails(id, "新名称", "城郊")
        val before = file(id).readBytes()
        assertEquals(0x54464333, file(id).inputStream().use { java.io.DataInputStream(it).readInt() })
        assertEquals("城郊", library.get(id)?.category)
        assertTrue(library.get(id)!!.mayUseRecordedSource)
        var candidates = listOf(source)
        fun resolve() = library.resolveForNavigation(id, false, 0L, { it }) { saved, original ->
            assertEquals(raw.name, original)
            recoverRecordedCourse(saved, original, candidates, noMap) { it } ?: saved
        }!!
        val merged = resolve()
        assertEquals("新名称", merged.name)
        assertEquals(1, merged.segments.size)
        assertEquals(raw.distanceM + 6.0, merged.distanceM, .01)
        assertTrue(merged.supportsScores())
        assertFalse(library.load(id)!!.supportsScores())
        assertEquals(2, library.resolveForNavigation(id, true, 0L, { it }) { _, _ ->
            error("A personal segment must not use the source ride")
        }!!.segments.size)
        candidates = emptyList()
        assertEquals(2, resolve().segments.size)
        candidates = listOf(source)
        assertTrue(resolve().supportsScores())
        candidates += source.copy(ride = ride.copy(id = 2L, title = "不同标题"))
        assertFalse(resolve().supportsScores())
        assertArrayEquals(before, file(id).readBytes())
    }

    @Test fun importedGpxAndExplicitTfc3JoinsRemainAuthoritative() {
        val current = library.save(raw)
        assertFalse(library.get(current.id)!!.mayUseRecordedSource)
        fun resolve(id: String) = library.resolveForNavigation(id, false, 0L, { it }) { _, _ ->
            error("Unexpected history lookup")
        }!!
        assertEquals(2, resolve(current.id).segments.size)
        val marked = raw.copy(pauseJoins = mapOf(1 to 16800L))
        assertEquals(marked.pauseJoins, resolve(save111(marked)).pauseJoins)
        val withCue = raw.copy(cues = listOf(CourseCue(raw.segments.first().first(), "入口")))
        assertEquals(withCue.cues, resolve(save111(withCue)).cues)
        val displaced = raw.copy(segments = listOf(raw.segments.first(),
            listOf(RoutePoint(0.0, 20 / 111195.0), raw.segments.last().last())))
        assertEquals(2, resolve(save111(displaced)).segments.size)
    }

    @Test fun verifiedManualStopCountsAsARoutePassWithTheEntirePauseTime() {
        fun sample(t: Long, x: Int, block: Int) = fix(t, block, x).copy(
            distanceM = x.toDouble(), speedKmh = if (x == 60) 0.0 else 30.0)
        val track = buildList {
            for (x in 0..60 step 10) add(sample(1000L + x * 100, x, 1))
            add(sample(27500L, 60, 2))
            for (x in 70..150 step 10) add(sample(28000L + (x - 70) * 100, x, 2))
        }
        val events = listOf(RideEvent(7200, false, "manual"), RideEvent(27200, true))
        val recording = RecordedCourseSource(ride, recordedRuns(track), replayPauses(ride, events))
        val id = save111(BikeCourse(raw.name, routeSegments(track)))
        val course = library.resolveForNavigation(id, false, 0L, { it }) { saved, name ->
            recoverRecordedCourse(saved, name, listOf(recording), noMap) { it } ?: saved
        }!!
        val matcher = SegmentMatcher(library.get(id)!!, course)
        val replay = RecordedSegmentReplay(listOf(matcher), events, allowStopCheck = true)
        track.forEach(replay::sample)
        val pass = replay.finish().single().single { it.eligible }
        assertEquals(20_000L, pass.end - pass.start - pass.ridingMs)
    }

    @Test fun mixedStopsRequireEveryExportedPointIncludingTheAutomaticRoadBridge() {
        // Binary-exact longitudes keep the expected GPX point independent of map projection rounding.
        fun point(t: Long, block: Int, x: Int) = fix(t, block, x).copy(lon = x / 131072.0)
        val track = listOf(point(1000, 1, -80), point(3000, 1, -40), point(21000, 2, -37),
            point(23000, 2, 0), point(41000, 3, 6), point(43000, 3, 46))
        val pauses = listOf(ReplayPause(3200, 20000, "auto"), ReplayPause(23200, 40000, "manual"))
        val mixed = RecordedCourseSource(ride, recordedRuns(track), pauses)
        val midpoint = RoutePoint(0.0, -39 / 131072.0)
        val roads: PauseRoadLookup = { left, right, _ ->
            if (left.last().lon < 0.0) PauseRoadMatch.Found(listOf(left.last(), midpoint, right.first()))
            else PauseRoadMatch.Unavailable
        }
        val lines = routeSegments(track)
        val saved = BikeCourse(raw.name, listOf(lines[0] + midpoint + lines[1], lines[2]))
        fun recover(item: RecordedCourseSource, lookup: PauseRoadLookup = roads) =
            recoverRecordedCourse(saved, saved.name, listOf(item), lookup) { it }
        val merged = recover(mixed)!!
        assertEquals(saved.segments.flatten(), merged.segments.single())
        assertTrue(merged.supportsScores())
        assertNull(recover(mixed, noMap))
        assertNull(recover(mixed.copy(pauses = pauses.take(1))))
        assertNull(recover(mixed.copy(pauses = pauses.drop(1))))
        assertNull(recoverRecordedCourse(saved, saved.name, listOf(mixed, mixed), roads) { it })
        assertNull(recover(mixed) { left, right, radius ->
            if (left.last().lon < 0.0) roads(left, right, radius) else PauseRoadMatch.Conflict
        })
    }

    @Test fun matchingTitleAndPositionsAloneCannotEstablishAManualStop() {
        fun match(item: RecordedCourseSource, name: String = raw.name) =
            recoverRecordedCourse(raw, name, listOf(item), noMap) { it }
        assertNull(match(source, "外部 GPX"))
        assertNull(match(source.copy(ride = ride.copy(isSimulated = true))))
        assertNull(match(source.copy(pauses = emptyList())))
        assertNull(match(source.copy(pauses = listOf(ReplayPause(3200, 20000, "auto")))))
        assertNull(match(source.copy(pauses = listOf(ReplayPause(3200, 20000, "interrupted")))))
        assertNull(match(source.copy(runs = recordedRuns(samples.map {
            if (it.timeMs == 3000L) it.copy(horizontalAccuracyM = 50.0) else it
        }))))
        assertNull(match(source.copy(runs = recordedRuns(samples.map {
            if (it.timeMs == 3000L) it.copy(lon = 1 / 111195.0) else it
        }))))
        assertNull(recoverRecordedCourse(raw, raw.name, listOf(source, null), noMap) { it })
        val unnamed = source.copy(ride = ride.copy(title = null))
        assertTrue(match(unnamed, dateText(ride.startMs, "yyyy-MM-dd HH-mm") + " 骑行")!!.supportsScores())
    }
}
