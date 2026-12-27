package cn.roadmeter

import android.database.SQLException
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Enrich an already visible ride. A slow or unavailable journal must never block the report. */
@Composable
internal fun rememberMatchedRideComparison(store: Store, review: TrainingReview): (() -> Unit)? {
    val ride = review.ride
    if (ride.isSimulated || ride.status != "saved" || review.route.isEmpty()) return null
    val standings = key(ride.id, ride.startMs) {
        produceState<CourseStandings?>(null, store, ride, review.samples) {
            value = try {
                withContext(Dispatchers.IO) {
                    val passes = store.matchedRidePasses(ride, review.samples) { ensureActive() }
                    CourseStandings(passes).takeIf { results ->
                        results.reference != null && results.ranked.any { it.ride == ride.id }
                    }
                }
            } catch (_: SQLException) {
                null
            }
        }.value
    }
    var comparing by rememberSaveable(ride.id, ride.startMs) { mutableStateOf(false) }
    if (standings == null) return null
    if (comparing) {
        ComparePasses(store, standings, initialRide = ride.id) { comparing = false }
    }
    return { comparing = true }
}
