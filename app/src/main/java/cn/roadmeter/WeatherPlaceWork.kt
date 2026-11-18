package cn.roadmeter

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Serial, latest-only enrichment. Runs on the caller's dispatcher; the resolver performs its own IO. */
internal suspend fun drainLatestWeatherPlace(
    current:()->WeatherSnapshot?,
    allowed:()->Boolean,
    enrich:suspend (WeatherSnapshot)->WeatherSnapshot,
    apply:(WeatherSnapshot)->Unit,
    failure:(Exception)->Unit
) {
    val attempted=mutableSetOf<Triple<Double,Double,Long>>()
    while(true) {
        currentCoroutineContext().ensureActive()
        if(!allowed())return
        val target=current()?.takeIf { it.placeLabel.isNullOrBlank() } ?: return
        // Missing names and failed lookups are a terminal result for this forecast in this run.
        if(!attempted.add(Triple(target.lat,target.lon,target.fetchedAtMs)))return
        try {
            val result=enrich(target)
            currentCoroutineContext().ensureActive()
            if(!allowed())return
            if(sameWeatherForecast(current(),target) && sameWeatherForecast(result,target))apply(result)
        } catch(error:CancellationException) { throw error }
        catch(error:Exception) { failure(error) }
        // Re-read after the suspension and any publish listeners: a new forecast may now need a name.
    }
}
