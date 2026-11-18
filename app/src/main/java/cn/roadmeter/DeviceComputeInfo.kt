package cn.roadmeter

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.Build
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

internal data class DeviceComputeInfo(
    val deviceName: String,
    val soc: String,
    val cpuArchitecture: String,
    val cpuCores: Int,
    val gpuRenderer: String,
    val vulkan: String,
    val neuralDevices: String,
    val npuEvidence: String
)

private fun publicName(value: String?): String? =
    value?.trim()?.takeIf { it.isNotEmpty() && !it.equals("unknown", ignoreCase = true) }

internal fun computeSocLabel(manufacturer: String?, model: String?, platform: String?): String {
    val make = publicName(manufacturer)
    val chip = publicName(model)
    if (chip != null) return if (make != null && !chip.startsWith(make, true)) "$make $chip" else chip
    val board = publicName(platform)
    return listOfNotNull(make, board?.let { "硬件平台 $it" }).joinToString(" · ").ifBlank { "系统未公开型号" }
}

/** Build and Java runtime values only. Safe before navigation without touching drivers, files or Binder. */
internal fun readDeviceComputeBasics(): DeviceComputeInfo {
    val name = publicName(Build.MODEL)
    val maker = publicName(Build.MANUFACTURER)
    val soc = if (Build.VERSION.SDK_INT >= 31) computeSocLabel(Build.SOC_MANUFACTURER, Build.SOC_MODEL, Build.HARDWARE)
        else computeSocLabel(null, null, Build.HARDWARE)
    return DeviceComputeInfo(
        deviceName = if (name != null && maker != null && !name.startsWith(maker, true)) "$maker $name"
            else name ?: maker ?: "系统未公开设备名",
        soc = soc,
        cpuArchitecture = Build.SUPPORTED_ABIS.mapNotNull(::publicName).distinct().joinToString(" / ").ifBlank { "系统未公开指令集" },
        cpuCores = Runtime.getRuntime().availableProcessors(),
        gpuRenderer = "系统未公开图形芯片型号",
        vulkan = "正在读取系统图形信息",
        neuralDevices = "系统未公开 NPU 型号",
        npuEvidence = if (Build.VERSION.SDK_INT >= 29) "神经网络驱动可能以 DSP 或其他专用加速器出现。"
            else "此 Android 版本没有公开的 NNAPI 设备枚举接口。"
    )
}

internal fun computeVulkanLabel(version: Int?): String {
    if (version == null) return "系统未声明 Vulkan 版本"
    val major = (version ushr 22) and 0x7f
    val minor = (version ushr 12) and 0x3ff
    return if (major == 0) "系统未声明 Vulkan 版本" else "Vulkan $major.$minor"
}

/** Older ROMs may expose a more specific SoC/board identifier in the kernel hardware row. */
internal fun kernelHardwareLabel(rows: Sequence<String>): String? =
    rows.take(768).firstOrNull { it.substringBefore(':').trim().equals("Hardware", ignoreCase = true) }
        ?.substringAfter(':', "")?.take(160)?.let(::publicName)

private data class SystemCompute(val soc: String, val rendererFallback: String, val vulkan: String, val neuralDevices: String)
private val systemLock = Mutex()
@Volatile private var systemMemory: SystemCompute? = null

/** Use system declarations and any driver inventory already recorded for this OS build. */
internal suspend fun readDeviceComputeInfo(context: Context, forceRefresh: Boolean = false): DeviceComputeInfo {
    val app = context.applicationContext
    val start = SystemClock.elapsedRealtime()
    val basic = readDeviceComputeBasics()
    var source = "memory"
    val system = systemLock.withLock {
        if (!forceRefresh) systemMemory?.let { return@withLock it }
        withContext(Dispatchers.IO) {
            val prefs = app.getSharedPreferences("system-compute-info", Context.MODE_PRIVATE)
            val identity = "3|${Build.FINGERPRINT}"
            val soc = prefs.getString("soc", null)
            val renderer = prefs.getString("rendererFallback", null)
            val vulkan = prefs.getString("vulkan", null)
            if (!forceRefresh && identity == prefs.getString("identity", null) && soc != null && renderer != null && vulkan != null) {
                source = "disk"
                return@withContext SystemCompute(soc, renderer, vulkan, prefs.getString("neuralDevices",null) ?: basic.neuralDevices)
            }
            source = "system"
            val version = runCatching {
                app.packageManager.systemAvailableFeatures.firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_VERSION }?.version
            }.getOrNull()
            val gl = runCatching {
                app.getSystemService(ActivityManager::class.java)?.deviceConfigurationInfo?.takeIf { it.reqGlEsVersion > 0 }?.glEsVersion
            }.getOrNull()
            val kernel = if (Build.VERSION.SDK_INT >= 31 && publicName(Build.SOC_MODEL) != null) null else try {
                File("/proc/cpuinfo").useLines(block = ::kernelHardwareLabel)
            } catch (_: IOException) { null } catch (_: SecurityException) { null }
            val inventory=app.getSharedPreferences("voice-device-inventory",Context.MODE_PRIVATE)
                .takeIf { it.getString("identity",null)?.substringBefore('|')==Build.FINGERPRINT }
            val knownRenderer=publicName(inventory?.getString("renderer",null))
            val accelerators=inventory?.getStringSet("acceleratorNames",null).orEmpty().sorted().joinToString("、")
            val report = SystemCompute(kernel?.let { "硬件平台 $it" } ?: basic.soc,
                knownRenderer ?: gl?.let { "型号未公开 · OpenGL ES $it" } ?: basic.gpuRenderer, computeVulkanLabel(version),
                accelerators.ifBlank { basic.neuralDevices })
            prefs.edit().putString("identity", identity).putString("soc", report.soc).putString("rendererFallback", report.rendererFallback)
                .putString("vulkan", report.vulkan).putString("neuralDevices",report.neuralDevices).apply()
            report
        }.also { systemMemory = it }
    }
    Log.i("DeviceCompute", "system source=$source elapsedMs=${SystemClock.elapsedRealtime() - start}")
    return basic.copy(soc = system.soc, gpuRenderer = system.rendererFallback, vulkan = system.vulkan, neuralDevices = system.neuralDevices)
}

/** Called exclusively on the inventory process's dedicated worker with its own EGL context. */
internal fun readIsolatedGpuRenderer(): String? {
    val start = SystemClock.elapsedRealtime()
    try {
        if (EGL14.eglGetCurrentContext() != EGL14.EGL_NO_CONTEXT) return null
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display == EGL14.EGL_NO_DISPLAY || !EGL14.eglInitialize(display, IntArray(1), 0, IntArray(1), 0)) return null
        var surface = EGL14.EGL_NO_SURFACE
        var context = EGL14.EGL_NO_CONTEXT
        var current = false
        try {
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            val attributes = intArrayOf(EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_NONE)
            if (!EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) || count[0] == 0) return null
            val config = configs[0] ?: return null
            context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            if (context == EGL14.EGL_NO_CONTEXT) return null
            surface = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1,
                EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
            if (surface == EGL14.EGL_NO_SURFACE) return null
            current = EGL14.eglMakeCurrent(display, surface, surface, context)
            return if (current) publicName(GLES20.glGetString(GLES20.GL_RENDERER))?.take(200) else null
        } finally {
            if (current) EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
            if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
            EGL14.eglTerminate(display)
            EGL14.eglReleaseThread()
        }
    } catch (_: RuntimeException) {
        return null
    } catch (_: LinkageError) {
        return null
    } finally {
        Log.i("DeviceCompute", "egl elapsedMs=${SystemClock.elapsedRealtime() - start}")
    }
}
