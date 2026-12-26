package cn.roadmeter

import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class RouteCompletions(val ids: Set<String>, val failed: Boolean = false)

/** Only retain proof of one completion or the immutable rides already ruled out.
 * A deleted proof forces a new search, since older rides may never have been examined. */
internal class RouteCompletionIndex {
    private data class RideKey(val id: Long, val start: Long)
    private data class Checked(val sourceDependent: Boolean, val proof: RideKey?, val misses: Set<RideKey> = emptySet())
    private val lock = Mutex()
    private var mapRevision: Long? = null
    private var sources = emptyMap<RideKey, String?>()
    private val checked = object : LinkedHashMap<String, Checked>(128, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Checked>?) = size > 256
    }

    suspend fun find(
        entries: List<CourseEntry>, revision: Long, history: () -> List<Ride>,
        load: (CourseEntry) -> BikeCourse?,
        replay: (Ride, List<SegmentMatcher>) -> List<List<SegmentResult>>,
        onFound: (Set<String>) -> Unit = {}
    ): RouteCompletions = lock.withLock {
        if (mapRevision != revision) {
            checked.clear()
            mapRevision = revision
        }
        val saved = history().filter { it.status == "saved" }
        if (entries.any { it.mayUseRecordedSource }) {
            // A removed or duplicate source can change a legacy route even if its fastest ride remains.
            val snapshot = saved.associate { RideKey(it.id, it.startMs) to it.title }
            if (sources != snapshot) checked.values.removeAll { it.sourceDependent }
            sources = snapshot
        }
        val rides = saved.filterNot { it.isSimulated }
            .associateBy { RideKey(it.id, it.startMs) }
        if (rides.isEmpty()) return@withLock RouteCompletions(emptySet())
        val keys = rides.keys.toSet()
        val found = mutableSetOf<String>()
        val pending = entries.filter { entry ->
            // Reimporting identical GPX can reuse the old ID with authoritative TFC4 breaks.
            if (checked[entry.id]?.sourceDependent != entry.mayUseRecordedSource) checked.remove(entry.id)
            val prior = checked[entry.id]
            when {
                prior?.proof != null && prior.proof in keys -> { found.add(entry.id); false }
                prior != null && prior.misses.containsAll(keys) -> false
                else -> true
            }
        }
        if (found.isNotEmpty()) onFound(found.toSet())
        val context = currentCoroutineContext()
        var failed = false
        val batch = mutableListOf<SegmentMatcher>()
        var points = 0

        // Share each SQLite cursor across the batch. Stop replaying a route after its first finish.
        fun scan() {
            if (batch.isEmpty()) return
            for ((key, ride) in rides) {
                context.ensureActive()
                val candidates = batch.filter { match ->
                    ride.canCoverRoute(match.course) && checked[match.entry.id]?.misses?.contains(key) != true
                }
                if (candidates.isEmpty()) continue
                val passes = replay(ride, candidates)
                val before = found.size
                for ((i, matcher) in candidates.withIndex()) {
                    if (passes[i].none { it.eligible }) continue
                    checked[matcher.entry.id] = Checked(matcher.entry.mayUseRecordedSource, key)
                    found.add(matcher.entry.id)
                    batch.remove(matcher)
                }
                if (found.size > before) onFound(found.toSet())
                if (batch.isEmpty()) break
            }
            context.ensureActive()
            for (matcher in batch) checked[matcher.entry.id] = Checked(matcher.entry.mayUseRecordedSource, null, keys)
            batch.clear()
            points = 0
        }

        for (entry in pending) {
            context.ensureActive()
            val course = try { load(entry) } catch (_: IOException) { null } catch (_: SecurityException) { null }
            if (course == null) {
                failed = true
                continue
            }
            if (!course.supportsScores() || rides.values.none { it.canCoverRoute(course) }) {
                checked[entry.id] = Checked(entry.mayUseRecordedSource, null, keys)
                continue
            }
            val size = course.segments.sumOf { it.size }
            if (points + size > 40_000 || batch.size >= 8) scan()
            batch.add(SegmentMatcher(entry, course))
            points += size
        }
        scan()
        RouteCompletions(found, failed)
    }
}
