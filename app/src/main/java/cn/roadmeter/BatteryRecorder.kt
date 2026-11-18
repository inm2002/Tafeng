package cn.roadmeter

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import java.util.UUID

/** Exists only while recording (including pauses). Tick is borrowed from the existing ride engine. */
internal class BatteryRecorder(private val context: Context, private val output: (BatterySample) -> Unit) {
    private val power = context.getSystemService(PowerManager::class.java)
    private val manager = context.getSystemService(BatteryManager::class.java)
    private val gate = BatterySamplingGate()
    private var active = false
    private var registered = false
    private var session = ""
    private var rideClock: () -> Long = { 0L }
    private var batteryIntent: Intent? = null
    var latest: BatterySample? = null
        private set
    private var nextTickAt = 0L
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!active) return
            if (intent?.action == Intent.ACTION_BATTERY_CHANGED) batteryIntent = intent
            collect()
        }
    }
    fun start(clock: () -> Long) {
        if (active) return
        session = UUID.randomUUID().toString(); rideClock = clock; active = true
        gate.start(); latest = null; nextTickAt = 0L
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        // Only system broadcasts; no exported custom receiver and no extra permissions.
        @Suppress("UnspecifiedRegisterReceiverFlag")
        val sticky = context.registerReceiver(receiver, filter)
        registered = true
        batteryIntent = sticky ?: context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        collect(force = true)
    }
    fun tick(now: Long) {
        if (active && now >= nextTickAt) collect()
    }
    fun stop(capture: Boolean = true) {
        if (!active) return
        if (capture) collect(force = true)
        active = false; gate.stop()
        if (registered) { runCatching { context.unregisterReceiver(receiver) }; registered = false }
        batteryIntent = null
    }
    private fun collect(force: Boolean = false) {
        if (!active) return
        val now = SystemClock.elapsedRealtime()
        val intent = batteryIntent
        val rawLevel = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val level = if (scale > 0 && rawLevel in 0..scale) (rawLevel * 100.0 / scale).toInt() else null
        val rawPlug = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1) ?: -1
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val temperature = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            ?.takeIf { it != Int.MIN_VALUE }?.div(10.0)?.takeIf { it in -20.0..80.0 }
        val reading = BatterySample(System.currentTimeMillis(), rideClock(), now, session, level, temperature,
            rawPlug.takeIf { it >= 0 }?.let { it != 0 },
            status.takeIf { it in BatteryManager.BATTERY_STATUS_CHARGING..BatteryManager.BATTERY_STATUS_FULL }
                ?.let { it == BatteryManager.BATTERY_STATUS_CHARGING },
            power.isInteractive, power.isPowerSaveMode)
        if (gate.accept(reading, force)) {
            // Some devices broadcast battery temperature frequently; query optional fuel-gauge
            // properties only for an observation we will actually persist.
            val current = runCatching { manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) }
                .getOrNull()?.takeIf { it != Int.MIN_VALUE && it != Int.MAX_VALUE && it in -20_000_000..20_000_000 }
                ?.div(1000.0)
            val sampled = reading.copy(currentMa = current)
            latest = sampled; output(sampled)
        }
        nextTickAt = (latest?.monotonicMs ?: now) + BATTERY_SAMPLE_INTERVAL_MS
    }
}
