package cn.roadmeter

import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The preview, climb instrument and advance notice all choose the same local source. */
internal suspend fun TerrainElevationStore.localProfile(
    course: BikeCourse, inspected: TerrainPlan? = null, inspectIfNeeded: Boolean = true
): TerrainProfile? {
    val cached = try {
        val plan = inspected ?: if (inspectIfNeeded && withContext(Dispatchers.IO) { hasCachedTiles() })
            inspect(course) else null
        if (plan != null && plan.cachedBytes > 0) profile(plan) else null
    } catch (_: IOException) {
        null
    }
    return withContext(Dispatchers.Default) { courseElevationProfile(course, cached) }
}

/** A changed route can reach the service before the profile collector has run. */
internal class RideTerrain(private val key: Any, private val profile: TerrainProfile) {
    fun forCourse(course: BikeCourse?): TerrainProfile? = profile.takeIf { key === course?.profileKey }
}

/** Load once per selection, even if the rider never opens the climbing page. */
internal fun CoroutineScope.rideTerrain(
    selected: StateFlow<ChosenCourse?>, store: TerrainElevationStore
): StateFlow<RideTerrain?> {
    val active = MutableStateFlow<RideTerrain?>(null)
    launch {
        combine(selected, TerrainElevationStore.revision) { choice, _ -> choice?.course }
            .collectLatest { course ->
                active.value = null
                if (course != null) {
                    val profile = store.localProfile(course) ?: return@collectLatest
                    active.value = RideTerrain(course.profileKey, profile)
                }
            }
    }
    return active.asStateFlow()
}
