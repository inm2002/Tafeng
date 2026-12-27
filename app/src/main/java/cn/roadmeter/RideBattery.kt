package cn.roadmeter

import android.content.Context
import android.database.SQLException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The phone battery is observed across pauses. Each new recording or recovery
 * gets a fresh monotonic session. All writes share the recording queue. */
internal class RideBattery(
    context: Context,
    private val scope: CoroutineScope,
    private val store: Store,
    private val writer: RecordingWriteQueue,
    private val diagnostics: Diagnostics,
    private val publish: () -> Unit
) {
    private val recorder = BatteryRecorder(context, ::record)
    private var rideId: Long? = null
    private var readings = BatteryAccumulator()
    private var history: List<BatterySummary> = emptyList()
    private var historyJob: Job? = null
    private var forecast: PhoneEndurance? = null
    var usage: BatterySummary? = null
        private set
    val latest get() = recorder.latest.takeIf { rideId != null }

    fun endurance(now: Long): PhoneEndurance? {
        val sample = latest ?: return null
        return forecast.takeIf { now - sample.monotonicMs in 0..BATTERY_MAX_GAP_MS }
    }

    private fun record(sample: BatterySample) {
        val id = rideId ?: return
        readings.add(sample)
        usage = readings.summary()
        forecast = phoneEndurance(sample, usage, history)
        writer.execute {
            try { store.saveBattery(id, sample) }
            catch (e: RuntimeException) {
                diagnostics.event("battery", "write_failed", mapOf("rideId" to id, "type" to e.javaClass.simpleName))
            }
        }
        diagnostics.event("battery","sample",mapOf("rideId" to id,"rideElapsedMs" to sample.rideElapsedMs,
            "sampleMonotonicMs" to sample.monotonicMs,"batterySession" to sample.session,
            "levelPercent" to sample.levelPercent,"temperatureC" to sample.temperatureC,
            "plugged" to sample.plugged,"charging" to sample.charging,"screenOn" to sample.screenOn,
            "powerSave" to sample.powerSave,"currentMa" to sample.currentMa,"scope" to "whole_phone"))
        publish()
    }

    fun start(id: Long, historyAfterMs: Long, clock: () -> Long) {
        if (rideId == id) return // A manual resume reuses the existing sampling session.
        check(rideId == null)
        rideId = id
        try {
            recorder.start(clock)
        } catch (e: RuntimeException) {
            stop(capture = false)
            diagnostics.event("battery", "unavailable", mapOf("type" to e.javaClass.simpleName))
            return
        }
        val after = maxOf(historyAfterMs, System.currentTimeMillis() - 90L * 86_400_000)
        historyJob = scope.launch {
            history = withContext(Dispatchers.IO) {
                try { store.recentBatteryHistory(after) } catch (_: SQLException) { emptyList() }
            }
            forecast = phoneEndurance(latest, usage, history)
            publish()
        }
    }

    fun tick(now: Long) = recorder.tick(now)

    fun stop(capture: Boolean = true) {
        // A final reading still belongs to this ride and must precede the save boundary.
        recorder.stop(capture)
        rideId = null
        historyJob?.cancel()
        historyJob = null
        history = emptyList()
        forecast = null
    }

    fun reset(previous: List<BatterySample> = emptyList()) {
        stop(capture = false)
        readings = BatteryAccumulator(previous)
        usage = if (previous.isEmpty()) null else readings.summary()
    }
}
