package cn.roadmeter

import android.Manifest.permission
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A short export can outlive an Activity rotation; only application context enters its job. */
private val exportScope by lazy { CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate) }
private var writingFit=false
private object DiagnosticExportWork {
    var busy by mutableStateOf(false)
    var status by mutableStateOf("")
}

/** GPS, sensors and recording notifications have separate entry points. */
// The caller passes SDK_INT. All newer permission strings are gated by sdk below,
// which also lets RidePermissionsTest exercise each supported Android version.
@android.annotation.SuppressLint("InlinedApi")
internal fun ridePermissions(action:String, sdk:Int, granted:(String)->Boolean):List<String> = buildList {
    val sensors = action in listOf("connect","sensors","retrySensors")
    when {
        action=="rideNotification" -> if(sdk>=33 && !granted(permission.POST_NOTIFICATIONS))
            add(permission.POST_NOTIFICATIONS)
        action=="gps" || sensors && sdk<31 -> if(!granted(permission.ACCESS_FINE_LOCATION)) {
            add(permission.ACCESS_COARSE_LOCATION)
            add(permission.ACCESS_FINE_LOCATION)
        }
        sensors && sdk>=31 -> {
            if (!granted(permission.BLUETOOTH_SCAN)) add(permission.BLUETOOTH_SCAN)
            if (!granted(permission.BLUETOOTH_CONNECT)) add(permission.BLUETOOTH_CONNECT)
        }
    }
}

class MainActivity : ComponentActivity(), SharedPreferences.OnSharedPreferenceChangeListener {
    internal val dashboardOrientation = DashboardOrientation()
    private val engine by lazy { Engine.get(this) }
    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private val diagnosticLog by lazy { Diagnostics.get(this) }
    private var pendingAction: String? = null
    private var pendingFit: FitExportTarget? = null
    internal var incomingCourse by mutableStateOf<Uri?>(null)
        private set
    internal var focusSettingsRequested by mutableStateOf(false)
        private set
    private var diagnosticOptions: DiagnosticExportOptions? = null
    internal val diagnosticExportBusy get() = DiagnosticExportWork.busy
    internal val diagnosticExportStatus get() = DiagnosticExportWork.status
    private var pageVisible = false
    private var repairAtLaunch = false
    private var previewWanted = true
    private var previewFull = false
    private val liveChanged: () -> Unit = { updateWindow() }
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        val action = pendingAction
        pendingAction = null
        diagnosticLog.event("permission","result",mapOf("action" to action,"grants" to grants))
        if (pageVisible && previewWanted) engine.startPreview(previewFull)
        else if (pageVisible) engine.refreshActiveLocation()
        // On Android 8–11 granting precise location also unlocks BLE preparation.
        if(engine.preparingRide)engine.refreshRidePreparation()
        if (action == "rideNotification" && engine.preparingRide) {
            if (canStartRide()) engine.start()
            else permissionHelp("开始骑行需要定位或附近设备权限。")
        } else if (action == "gps" && !gpsGranted()) {
            permissionHelp("记录路线需要精确位置权限，请在位置权限中打开「使用精确位置」。")
        } else if (action == "connect" || action == "sensors" || (action == "retrySensors" && engine.preparingRide)) {
            if (!bleGranted()) {
                permissionHelp(if (Build.VERSION.SDK_INT >= 31) "请在应用设置中允许「附近设备」，以搜索并连接传感器。"
                    else "请在应用设置中允许精确位置，并打开手机定位，以搜索并连接传感器。")
            } else when(action) {
                "retrySensors" -> engine.retryRidePreparation()
                "connect" -> engine.ble.prepare()
            }
        }
    }
    private val saveFit = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val target = pendingFit
        pendingFit = null
        when {
            uri == null -> diagnosticLog.event("export","fit_cancelled",mapOf("selectedRideId" to target?.id))
            target == null -> Toast.makeText(this,"导出信息已丢失，请重新选择骑行记录。",Toast.LENGTH_LONG).show()
            writingFit -> Toast.makeText(this,"已有 FIT 文件正在导出，请稍后重试。",Toast.LENGTH_LONG).show()
            else -> writeFit(target, uri)
        }
    }
    private val saveDiagnosticZip = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val options=diagnosticOptions
        diagnosticOptions=null
        when {
            uri==null -> {
                DiagnosticExportWork.busy=false;DiagnosticExportWork.status="已取消导出"
                diagnosticLog.event("diagnostics","export_cancelled")
            }
            options==null -> {
                DiagnosticExportWork.busy=false;DiagnosticExportWork.status="导出参数已丢失，请重新导出"
                diagnosticLog.event("diagnostics","export_parameters_missing")
            }
            else -> writeDiagnosticZip(options,uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ComparisonOrientation.restore(savedInstanceState)
        dashboardOrientation.restore(savedInstanceState)
        enableEdgeToEdge()
        // Repair recreates this Activity. Keep the import request until the library is ready.
        incomingCourse = if (savedInstanceState == null) sharedCourseUri(intent)
            else savedInstanceState.getString("incomingCourse")?.let(Uri::parse)
        focusSettingsRequested = savedInstanceState?.getBoolean("focusSettingsRequested")
            ?: intent.opensFocusSettings()
        repairAtLaunch=BackupTransfers.needsRepair(this)
        if(repairAtLaunch) {
            setFullscreenReadyContent { BackupRepairScreen(this) }
            return
        }
        pendingAction = savedInstanceState?.getString("pendingAction")
        if (savedInstanceState?.containsKey("exportId") == true && savedInstanceState.containsKey("exportStartMs")) {
            pendingFit = FitExportTarget(savedInstanceState.getLong("exportId"), savedInstanceState.getLong("exportStartMs"))
        }
        if(savedInstanceState?.getBoolean("diagnosticPending")==true) {
            diagnosticOptions=DiagnosticExportOptions(
                savedInstanceState.getLongArray("diagnosticRideIds")?.toList()
                    ?: listOfNotNull(savedInstanceState.getLong("diagnosticRideId").takeIf { it>0 }),
                savedInstanceState.getBoolean("diagnosticLocation",false),savedInstanceState.getString("diagnosticNote").orEmpty(),
                savedInstanceState.getBoolean("diagnosticPreviousSessions",false))
            DiagnosticExportWork.busy=true;DiagnosticExportWork.status="请选择诊断包保存位置"
        } else if(savedInstanceState?.getBoolean("diagnosticWriting")==true && !DiagnosticExportWork.busy && DiagnosticExportWork.status.isBlank()) {
            DiagnosticExportWork.status="上次导出已中断，请重新导出"
        }
        diagnosticLog.event("lifecycle","activity_create",mapOf("restored" to (savedInstanceState!=null)))
        RideFocus.get(this).reconcile()
        setFullscreenReadyContent {
            if(BackupTransfers.repairRequired) BackupRepairScreen(this) else RoadApp(this)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        sharedCourseUri(intent)?.let { incomingCourse = it }
        if (intent.opensFocusSettings()) focusSettingsRequested = true
    }

    private fun Intent.opensFocusSettings() =
        Build.VERSION.SDK_INT >= 29 && action == NotificationManager.ACTION_AUTOMATIC_ZEN_RULE

    internal fun focusSettingsOpened() { focusSettingsRequested = false }
    internal fun closeIncomingCourse() { incomingCourse = null }

    override fun onStart() {
        super.onStart()
        if(repairAtLaunch)return
        pageVisible = true
        engine.setAppForeground(true)
        diagnosticLog.event("lifecycle","activity_start")
        prefs.registerOnSharedPreferenceChangeListener(this)
        engine.addListener(liveChanged)
        if (previewWanted) engine.startPreview(previewFull)
        else engine.refreshActiveLocation()
        engine.refreshRidePreparation()
        updateSystemBars()
        updateWindow()
    }

    override fun onStop() {
        if(repairAtLaunch) { super.onStop();return }
        diagnosticLog.event("lifecycle","activity_stop",mapOf("changingConfiguration" to isChangingConfigurations))
        pageVisible = false
        if(!isChangingConfigurations) engine.setAppForeground(false)
        engine.removeListener(liveChanged)
        prefs.unregisterOnSharedPreferenceChangeListener(this)
        engine.stopPreview()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onStop()
    }

    override fun onResume() { super.onResume();if(repairAtLaunch)return;engine.course.externalGuidance=false;diagnosticLog.event("lifecycle","activity_resume") }
    override fun onPause() { RideFocus.get(this).setMeterVisible(false);diagnosticLog.event("lifecycle","activity_pause");super.onPause() }
    override fun onDestroy() {
        diagnosticLog.event("lifecycle","activity_destroy",mapOf("changingConfiguration" to isChangingConfigurations))
        super.onDestroy()
    }


    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        ComparisonOrientation.save(outState)
        dashboardOrientation.save(outState)
        outState.putString("pendingAction", pendingAction)
        outState.putString("incomingCourse", incomingCourse?.toString())
        outState.putBoolean("focusSettingsRequested", focusSettingsRequested)
        pendingFit?.let {
            outState.putLong("exportId", it.id)
            outState.putLong("exportStartMs", it.startMs)
        }
        diagnosticOptions?.let {
            outState.putBoolean("diagnosticPending",true)
            outState.putLongArray("diagnosticRideIds", it.rideIds.toLongArray())
            outState.putBoolean("diagnosticLocation",it.includeLocation)
            outState.putBoolean("diagnosticPreviousSessions",it.includePreviousSessions)
            outState.putString("diagnosticNote",it.note.take(2000))
        }
        outState.putBoolean("diagnosticWriting",diagnosticExportBusy && diagnosticOptions==null)
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        val allowed=setOf("ftp","keepScreen","autoPause","theme","dashboard.overview.fields","dashboard.start.page",
            MILESTONE_CADENCE,MILESTONE_DURATION,RideVoiceEvent.Start.setting,RideVoiceEvent.PowerDisconnected.setting,
                    NavigationDisplay.turnKey,NavigationDisplay.deviationKey,NavigationDisplay.segmentKey,
                    "voiceDistance","voiceDistanceMeters","voiceBackend","voiceEngine","voiceName","voiceRate","voicePitch","rideFocusEnabled","zipVoiceSteps",
            "riderMassKg","bikeMassKg","cdaM2","crr","driveEfficiency",PREFER_OFFLINE_MAP,"mapSource")
        if(key in allowed) diagnosticLog.event("settings","changed",mapOf("key" to key,"value" to sharedPreferences?.all?.get(key)))
        if (key == "keepScreen") updateWindow()
        if (key == "theme") updateSystemBars()
    }

    fun setRidePreview(wanted: Boolean, full:Boolean=false) {
        if (previewWanted == wanted && previewFull==full) return
        previewWanted = wanted
        previewFull=full
        diagnosticLog.event("ui","preview",mapOf("wanted" to wanted,"full" to full))
        if (pageVisible) {
            if (wanted) engine.startPreview(full) else engine.stopPreview()
        }
    }

    private fun updateSystemBars() {
        val night = when (prefs.getString("theme", "system")) {
            "light" -> false
            "dark" -> true
            else -> resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !night
            isAppearanceLightNavigationBars = !night
        }
    }

    private fun updateWindow() {
        if (!pageVisible) return
        val riding = engine.live.state in setOf("recording", "paused", "autoPaused")
        val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        val keep = riding && prefs.getBoolean("keepScreen", true)
        if (keep != (window.attributes.flags and flag != 0)) {
            if (keep) window.addFlags(flag) else window.clearFlags(flag)
        }
        val orientation = ComparisonOrientation.requestedOrientation() ?: dashboardOrientation.requestedOrientation(riding)
        if (requestedOrientation != orientation) requestedOrientation = orientation
    }

    private fun granted(name: String) = checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED
    private fun gpsGranted() = granted(permission.ACCESS_FINE_LOCATION)
    private fun bleGranted() = if (Build.VERSION.SDK_INT >= 31) {
        granted(permission.BLUETOOTH_SCAN) && granted(permission.BLUETOOTH_CONNECT)
    } else gpsGranted()

    fun requestSensors() {
        diagnosticLog.event("operation","request_sensors",mapOf("alreadyGranted" to bleGranted()))
        // DeviceScreen owns the pending action. Permission alone must not start discovery.
        if (!bleGranted()) request("sensors")
    }
    fun requestPrecision() {
        if (!gpsGranted()) request("gps")
    }

    fun connectSavedSensors() {
        if(bleGranted()) engine.ble.prepare() else request("connect")
    }

    fun prepareRide() {
        // Let riders choose a course before any runtime permission prompts.
        if(!engine.beginRidePreparation()) engine.refreshRidePreparation()
    }

    fun cancelRidePreparation() {
        // Back returns to the same outing. Explicit cancellation and ending the ride clear it.
        if(pendingAction in listOf("rideNotification","retrySensors"))pendingAction=null
        engine.endRidePreparation()
    }

    fun retryPreparationSensors() {
        if(!engine.preparingRide)return
        if(bleGranted())engine.retryRidePreparation()
        else request("retrySensors")
    }

    fun openLocationSettings() {
        try {startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))}
        catch(_:RuntimeException) {permissionHelp("请在手机设置中打开定位服务。")}
    }

    internal fun canStartRide()=engine.canStartService()

    fun startRide() {
        if (engine.live.state != "idle" || !engine.preparingRide) return
        if(pendingAction!=null)return
        // Notification access is optional. Ask once at the first explicit start, never on page entry.
        val prompts=getSharedPreferences("localPrompts",MODE_PRIVATE)
        val canRecord = canStartRide()
        if(Build.VERSION.SDK_INT>=33 && canRecord && !granted(permission.POST_NOTIFICATIONS) &&
            !prompts.getBoolean("askedRideNotification",false)) {
            prompts.edit().putBoolean("askedRideNotification",true).apply()
            request("rideNotification")
        } else if(canRecord)engine.start()
        else if (gpsGranted()) openLocationSettings()
        else permissionHelp("开始记录需要精确定位或附近设备权限；可以只连接传感器进行室内骑行。")
    }

    private fun request(action: String) {
        if (pendingAction != null) return
        val wanted = ridePermissions(action,Build.VERSION.SDK_INT,::granted)
        if (wanted.isEmpty()) {
            diagnosticLog.event("permission","already_granted",mapOf("action" to action))
            when(action) {
                "rideNotification" -> if(engine.preparingRide)engine.start()
                "connect" -> engine.ble.prepare()
                "retrySensors" -> engine.retryRidePreparation()
            }
        } else {
            pendingAction = action
            diagnosticLog.event("permission","request",mapOf("action" to action,"permissions" to wanted))
            try { permissions.launch(wanted.toTypedArray()) }
            catch (_: RuntimeException) {
                pendingAction = null
                permissionHelp("无法打开权限窗口，请在应用设置中确认所需权限。")
            }
        }
    }

    private fun permissionHelp(message: String) {
        AlertDialog.Builder(this).setMessage(message)
            .setPositiveButton("打开应用设置") { _, _ ->
                diagnosticLog.event("permission","open_app_settings")
                try { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + packageName))) }
                catch (_: RuntimeException) { Toast.makeText(this,"请在手机设置中找到踏风，打开应用权限。",Toast.LENGTH_LONG).show() }
            }.setNegativeButton("返回", null).show()
    }

    fun exportFit(ride: Ride) {
        if (pendingFit != null || writingFit || diagnosticExportBusy) {
            Toast.makeText(this,"请先完成当前文件导出。",Toast.LENGTH_SHORT).show()
            return
        }
        if (ride.status != "saved") {
            Toast.makeText(this,"请先保存本次骑行。",Toast.LENGTH_SHORT).show()
            return
        }
        pendingFit = FitExportTarget(ride.id,ride.startMs)
        val date = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date(ride.startMs))
        diagnosticLog.event("export","fit_requested",mapOf("selectedRideId" to ride.id,"simulated" to ride.isSimulated))
        try { saveFit.launch((if(ride.isSimulated) "模拟骑行-" else "骑行-") + date + ".fit") }
        catch (error: RuntimeException) {
            pendingFit = null
            diagnosticLog.event("export","fit_picker_failed",mapOf("type" to error.javaClass.simpleName))
            Toast.makeText(this,"无法打开保存窗口，请确认系统文件管理器可用后重试。",Toast.LENGTH_LONG).show()
        }
    }

    internal fun exportDiagnostics(options: DiagnosticExportOptions) {
        if(diagnosticExportBusy)return
        if(pendingFit!=null || writingFit) { DiagnosticExportWork.status="请先完成当前 FIT 导出";return }
        diagnosticOptions=options.copy(note=options.note.take(2000))
        DiagnosticExportWork.busy=true;DiagnosticExportWork.status="请选择诊断包保存位置"
        diagnosticLog.event("diagnostics","export_requested",mapOf("selectedRideIds" to options.rideIds,"includeLocation" to options.includeLocation))
        val date=SimpleDateFormat("yyyyMMdd-HHmmss",Locale.ROOT).format(Date())
        try { saveDiagnosticZip.launch("踏风-诊断-"+date+".zip") }
        catch(error:RuntimeException) {
            diagnosticOptions=null;DiagnosticExportWork.busy=false
            DiagnosticExportWork.status="无法打开文件保存窗口，请稍后重试"
            diagnosticLog.event("diagnostics","export_picker_failed",mapOf("type" to error.javaClass.simpleName))
        }
    }

    private fun writeDiagnosticZip(options:DiagnosticExportOptions,uri:Uri) {
        val app=applicationContext
        val store=engine.store
        val captured=engine.live
        val log=diagnosticLog
        DiagnosticExportWork.busy=true;DiagnosticExportWork.status="正在整理诊断包…"
        exportScope.launch {
            try {
                val result=withContext(Dispatchers.IO) {
                    requireNotNull(app.contentResolver.openOutputStream(uri,"wt")) { "无法写入文件" }.use { output ->
                        DiagnosticExport.write(app,store,captured,options,output)
                    }
                }
                val attachments=if(options.includeLocation && options.rideIds.isNotEmpty())
                    " · 附路书 ${result.routes} 份、赛段 ${result.segments} 份" else ""
                DiagnosticExportWork.status="诊断包已保存 · ${result.logFiles} 份日志 · ${result.samples} 条样本$attachments"
                Toast.makeText(app,"诊断包已保存",Toast.LENGTH_LONG).show()
            } catch(error:Exception) {
                DiagnosticExportWork.status="导出失败，请检查保存位置和可用空间后重试"
                log.event("diagnostics","export_failed",mapOf("type" to error.javaClass.name))
                Toast.makeText(app,DiagnosticExportWork.status,Toast.LENGTH_LONG).show()
            } finally { DiagnosticExportWork.busy=false }
        }
    }

    private fun writeFit(target: FitExportTarget, uri: Uri) {
        val app = applicationContext
        val store = engine.store
        val log = diagnosticLog
        writingFit = true
        exportScope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    val bytes = target.encodeIfCurrent(store::ride) { ride ->
                        Fit.encode(ride, store.samples(ride.id), store.laps(ride.id), store.events(ride.id))
                    } ?: return@withContext false
                    requireNotNull(app.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                    true
                }
                log.event("export",if(saved) "fit_complete" else "fit_changed",mapOf("selectedRideId" to target.id))
                Toast.makeText(app,if(saved) "FIT 文件已保存" else "原骑行记录已变更或不存在，未导出数据。",Toast.LENGTH_LONG).show()
            } catch (error: Exception) {
                log.event("export","fit_failed",mapOf("selectedRideId" to target.id,"errorType" to error.javaClass.simpleName))
                Toast.makeText(app,"FIT 导出失败，请检查保存位置和剩余空间后重试。",Toast.LENGTH_LONG).show()
            } finally { writingFit = false }
        }
    }
}
