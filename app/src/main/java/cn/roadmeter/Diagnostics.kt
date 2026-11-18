package cn.roadmeter

import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Local-only diagnostics. No upload or permission request; all ordinary writes run off main. */
internal class Diagnostics private constructor(context: Context) : DiagnosticSink {
    companion object {
        @Volatile private var instance: Diagnostics? = null
        fun get(context: Context): Diagnostics = instance ?: synchronized(this) {
            instance ?: Diagnostics(context.applicationContext).also { instance=it }
        }
    }
    private val prefs=context.getSharedPreferences("diagnostic_settings",Context.MODE_PRIVATE)
    private val recorder=DiagnosticRecorder(File(context.filesDir,"diagnostics"),System::currentTimeMillis,SystemClock::elapsedRealtime)
    val performance by lazy {PerformanceMonitor(context.applicationContext,this)}
    var enabled: Boolean
        get()=recorder.detailed
        set(value) { recorder.detailed=value;prefs.edit().putBoolean("detailed",value).apply();event("diagnostics","detail",mapOf("enabled" to value)) }
    override val captureRawPackets get() = recorder.detailed
    init {
        recorder.detailed=prefs.getBoolean("detailed",false)
        val previous=Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread,error ->
            try { recorder.crash(thread.name,error) } finally {
                if(previous!=null) previous.uncaughtException(thread,error)
                else { android.os.Process.killProcess(android.os.Process.myPid());kotlin.system.exitProcess(10) }
            }
        }
        // Read once per recorder session, so an exported rolling log can distinguish
        // sessions recorded before and after an APK upgrade (including showcase).
        @Suppress("DEPRECATION")
        val packageInfo=runCatching {context.packageManager.getPackageInfo(context.packageName,0)}.getOrNull()
        event("diagnostics","session_start",mapOf("detailed" to enabled,"schema" to 1,
            "packageName" to context.packageName,"versionName" to packageInfo?.versionName,
            "versionCode" to packageInfo?.let(PackageInfoCompat::getLongVersionCode),"sdk" to Build.VERSION.SDK_INT))
    }
    override fun event(category: String, action: String, fields: Map<String, Any?>) = recorder.event(category,action,fields)
    fun setRide(id: Long?) { recorder.setRide(id) }
    fun info(): DiagnosticInfo = recorder.info()
    suspend fun flush(): Boolean = withContext(Dispatchers.IO) { recorder.flush() }
    suspend fun snapshot(destination: File): DiagnosticSnapshot = withContext(Dispatchers.IO) {
        performance.flushForExport()
        recorder.snapshot(destination)
    }
    suspend fun clear() = withContext(Dispatchers.IO) {
        // End the in-memory performance interval before deleting its persisted events.
        performance.flushForExport()
        recorder.clear()
    }
}
