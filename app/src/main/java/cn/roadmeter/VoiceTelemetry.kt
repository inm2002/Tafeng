package cn.roadmeter

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Samples only request boundaries. No timers, wake locks, audio content or reference transcript. */
internal class VoiceTelemetry(context:Context) {
    private val app=context.applicationContext
    fun begin(backend:String,source:String,characterCount:Int,modelId:String?=null,voiceId:String?=null,parentRequestId:String?=null,
              sink:DiagnosticSink=Diagnostics.get(app).voiceRequestSink()):VoiceTrace =
        VoiceTrace(sink,SystemClock::elapsedRealtime,::resources,backend,source,characterCount,modelId,voiceId,parentRequestId)

    /** Expensive / Binder resource reads never run on a Compose or audio callback thread. */
    private fun resources():Map<String,Any?> = buildMap {
        val now=SystemClock.elapsedRealtime()
        val snapshot=latest
        if(snapshot!=null) {
            putAll(snapshot.second)
            put("resourceSampleElapsedMs",snapshot.first)
            put("resourceSampleAgeMs",(now-snapshot.first).coerceAtLeast(0))
        }
        if((snapshot==null || now-snapshot.first>=5000) && sampling.compareAndSet(false,true)) {
            worker.execute {
                try { latest=SystemClock.elapsedRealtime() to environment() }
                finally { sampling.set(false) }
            }
        }
        val runtime=Runtime.getRuntime()
        put("processCpuMs",Process.getElapsedCpuTime())
        put("javaHeapUsedBytes",runtime.totalMemory()-runtime.freeMemory())
        put("javaHeapMaxBytes",runtime.maxMemory())
        put("nativeHeapBytes",Debug.getNativeHeapAllocatedSize())
    }

    private fun environment():Map<String,Any?> = buildMap {
        runCatching { Debug.getPss() }.getOrNull()?.let { put("pssKb",it) }
        runCatching {
            val info=ActivityManager.MemoryInfo()
            app.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info)
            put("availableMemoryBytes",info.availMem);put("totalMemoryBytes",info.totalMem)
        }
        runCatching {
            val power=app.getSystemService(PowerManager::class.java)
            if(Build.VERSION.SDK_INT>=29) put("thermalStatus",power?.currentThermalStatus)
        }
        runCatching {
            val battery=app.registerReceiver(null,IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level=battery?.getIntExtra(BatteryManager.EXTRA_LEVEL,-1) ?: -1
            val scale=battery?.getIntExtra(BatteryManager.EXTRA_SCALE,-1) ?: -1
            if(level>=0 && scale>0)put("batteryPercent",100.0*level/scale)
            if(battery?.hasExtra(BatteryManager.EXTRA_TEMPERATURE)==true)
                put("batteryTemperatureC",battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,0)/10.0)
        }
    }

    companion object {
        @Volatile private var latest:Pair<Long,Map<String,Any?>>?=null
        private val sampling=AtomicBoolean(false)
        private val worker=Executors.newSingleThreadExecutor { task ->
            Thread(task,"Voice-resource-sample").apply { isDaemon=true;priority=Thread.MIN_PRIORITY }
        }
    }
}
