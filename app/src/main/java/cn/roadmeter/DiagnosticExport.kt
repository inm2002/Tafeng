package cn.roadmeter

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.util.TimeZone
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal data class DiagnosticExportOptions(val rideIds:List<Long>,val includeLocation:Boolean=false,val note:String="",
    val includePreviousSessions:Boolean=false)
internal data class DiagnosticExportResult(val files:Int,val samples:Int,val logFiles:Int)

internal object DiagnosticExport {
    suspend fun write(context:Context,store:Store,live:Live,options:DiagnosticExportOptions,target:OutputStream):DiagnosticExportResult = withContext(Dispatchers.IO) {
        val log=Diagnostics.get(context)
        val ids = options.rideIds.distinct()
        log.event("diagnostics","export_start",mapOf("selectedRideIds" to ids,"includeLocation" to options.includeLocation))
        val temp=File(context.cacheDir,"diagnostic-export-${UUID.randomUUID()}")
        check(temp.mkdirs()) { "无法创建导出缓存，请检查存储空间" }
        try {
            val all=log.snapshot(File(temp,"logs"))
            val snapshot=if(options.includePreviousSessions) all else currentDiagnosticSession(all,File(temp,"current"))
            val performance=performanceJson(snapshot,context.packageName)
            val voicePerformance=voicePerformanceJson(snapshot)
            var sampleCount = 0
            var batteryCount = 0
            var count=0
            ZipOutputStream(target.buffered()).use { zip ->
                fun entry(name:String,content:String) {
                    zip.putNextEntry(ZipEntry(name));zip.write(content.toByteArray(Charsets.UTF_8));zip.closeEntry();count++
                }
                entry("environment.json",deviceEnvironment(context).toString(2))
                entry("live.json",redactDiagnosticJson(liveJson(live),options.includeLocation).toString(2))
                entry("performance.json",redactDiagnosticJson(performance,options.includeLocation).toString(2))
                entry("voice.json",voicePerformance.toString(2))
                val prefs=context.getSharedPreferences("settings",Context.MODE_PRIVATE)
                val keys=setOf("cadenceAlertEnabled","cadenceAlertLow","cadenceAlertHigh","peripheralBatteryLimit","ftp","keepScreen","autoPause","theme","dashboard.overview.fields","dashboard.start.page",
                    "voiceDistance","voiceDistanceMeters","voiceBackend","voiceEngine","voiceName","voiceRate","voicePitch","rideFocusEnabled",
                    "zipVoiceSteps","zipLastGenerationSteps","zipLastSynthesisMs","zipLastAudioMs","zipLastGeneratedAt",
                    "zipLastExecutionProvider","zipLastExecutionThreads","zipLastAccelerationDecision","zipLastNnapiKernelCount","zipLastCpuKernelCount",
                    "zipLastCpuBenchmarkMs","zipLastCpuSynthesisMs","zipLastCpu4BenchmarkMs","zipLastCpu4SynthesisMs","zipLastNnapiBenchmarkMs","zipLastHardwareAcceleratorCount","zipLastHardwareGpuCount","zipLastProfileValidationMs",
                    "rideMessagesEnabled","rideMessagePreview","rideFocusAllowCalls",
                    "riderMassKg","bikeMassKg","cdaM2","crr","driveEfficiency","offlineOnly","mapSource")
                val weatherSettings=WeatherProviderSettings(context)
                val config=weatherSettings.config()
                val usage=weatherSettings.usage()
                val safeSettings=prefs.all.filterKeys { it in keys }+mapOf("rideMessageAllowedAppCount" to
                    runCatching {prefs.getStringSet("rideMessageApps",emptySet())?.size ?: 0}.getOrDefault(0),
                    "weather" to mapOf("qWeatherConfigured" to config.configured,"rideIntervalMinutes" to if(config.configured) config.intervalMinutes else 15,
                        "localDailyLimit" to usage.dailyLimit,"localMonthlyLimit" to usage.monthlyLimit,
                        "localDayUsed" to usage.dayUsed,"localMonthUsed" to usage.monthUsed))
                entry("settings.json",jsonObject(safeSettings).toString(2))
                entry("README.txt",readme(options))
                for (id in ids) {
                    val captured = captureRide(store, id)
                    val ride = captured.ride
                    val prefix = if (ids.size == 1) "ride" else "rides/$id"
                    sampleCount += captured.samples.size
                    batteryCount += captured.battery.size
                    entry("$prefix/summary.json",jsonObject(mapOf("id" to ride.id,"title" to ride.title,"isSimulated" to ride.isSimulated,
                        "startMs" to ride.startMs,"endMs" to ride.endMs,"state" to ride.status,"elapsedSec" to ride.elapsedSec,
                        "activeMs" to ride.timerMs,"distanceM" to ride.distanceM,"ascentM" to ride.ascentM,
                        "avgPower" to ride.avgPower,"maxPower" to ride.maxPower,"avgHr" to ride.avgHr,"maxHr" to ride.maxHr,
                        "maxSpeedKmh" to ride.maxSpeedKmh,"sampleCount" to captured.samples.size)).toString(2))
                    entry("$prefix/physics.json",jsonObject(captured.profile?.let { mapOf("riderMassKg" to it.riderMassKg,"bikeMassKg" to it.bikeMassKg,
                        "cdaM2" to it.cdaM2,"rollingCoefficient" to it.rollingCoefficient,"driveEfficiency" to it.driveEfficiency) }.orEmpty()).toString(2))
                    zip.putNextEntry(ZipEntry("$prefix/samples.csv"))
                    zip.write((sampleHeader+"\n").toByteArray(Charsets.UTF_8))
                    captured.samples.forEach { s -> zip.write((sampleCsv(s,options.includeLocation)+"\n").toByteArray(Charsets.UTF_8)) }
                    zip.closeEntry();count++
                    entry("$prefix/laps.csv","number,start_ms,end_ms,distance_m,elapsed_s,moving_s\n"+captured.laps.joinToString("\n") {
                        csvRow(listOf(it.number,it.startMs,it.endMs,it.distanceM,it.elapsedSec,it.movingSec)) })
                    entry("$prefix/events.csv","wall_ms,running,reason\n"+captured.events.joinToString("\n") { csvRow(listOf(it.timeMs,it.running,it.reason)) })
                    entry("$prefix/battery.csv",batteryHeader+"\n"+captured.battery.joinToString("\n",transform=::batteryCsv))
                    entry("$prefix/battery-summary.json",jsonObject(batterySummaryFields(summarizeBattery(captured.battery))).toString(2))
                }
                val manifest=jsonObject(mapOf("format" to "roadmeter-diagnostics","schema" to if (ids.size > 1) 2 else 1,
                    "createdAtMs" to System.currentTimeMillis(),"createdElapsedMs" to SystemClock.elapsedRealtime(),
                    "locationIncluded" to options.includeLocation,"selectedRideId" to ids.singleOrNull(), "selectedRideIds" to ids,
                    "note" to options.note.take(2000),"sampleCount" to sampleCount,
                    "logInfo" to infoMap(snapshot.info),"performanceSchema" to 1,"batterySchema" to 1,"voiceSchema" to 1,
                    "batterySampleCount" to batteryCount,
                    "logScope" to if(options.includePreviousSessions) "rolling_sessions" else "current_session",
                    "exportScope" to if(options.includePreviousSessions) "本次及之前的使用记录" else "本次使用记录"))
                entry("manifest.json",manifest.toString(2))
                for(file in snapshot.files) {
                    zip.putNextEntry(ZipEntry("logs/"+file.name))
                    if(options.includeLocation) file.inputStream().use { it.copyTo(zip) }
                    else file.useLines { lines -> lines.forEach { line ->
                        // An incomplete line is explicitly omitted, never copied unredacted.
                        val safe=runCatching { redactDiagnosticJson(JSONObject(line),false).toString() }
                            .getOrElse { "{\"category\":\"diagnostics\",\"action\":\"unreadable_line_omitted\"}" }
                        zip.write((safe+"\n").toByteArray(Charsets.UTF_8))
                    } }
                    zip.closeEntry();count++
                }
            }
            log.event("diagnostics","export_complete",mapOf("files" to count,"samples" to sampleCount,"selectedRideIds" to ids))
            DiagnosticExportResult(count,sampleCount,snapshot.files.size)
        } finally { temp.deleteRecursively() }
    }

    internal fun currentDiagnosticSession(snapshot:DiagnosticSnapshot,dir:File):DiagnosticSnapshot {
        check(dir.mkdirs()) { "无法准备本次使用记录" }
        val selected=snapshot.files.mapNotNull { source ->
            val target=File(dir,source.name)
            target.bufferedWriter().use { writer ->
                source.forEachLine { line ->
                    val session=runCatching { JSONObject(line).optString("session") }.getOrNull()
                    if(session==snapshot.info.session) { writer.write(line);writer.newLine() }
                }
            }
            target.takeIf { it.length()>0 }
        }
        return DiagnosticSnapshot(selected,snapshot.info)
    }

    // Release the read transaction before compression; keep only one activity in memory.
    private fun captureRide(store: Store, id: Long): ExportRide {
        val db = store.readableDatabase
        db.beginTransactionNonExclusive()
        return try {
            val ride = checkNotNull(store.ride(id)) { "骑行记录已删除，请重新选择" }
            ExportRide(ride, store.samples(id, raw=true), store.laps(id), store.events(id),
                store.physicsProfile(id), store.batterySamples(id))
        } finally { db.endTransaction() }
    }

    private data class ExportRide(val ride:Ride,val samples:List<Sample>,val laps:List<Lap>,val events:List<RideEvent>,val profile:RiderPhysicsProfile?,val battery:List<BatterySample>)
    private fun infoMap(i:DiagnosticInfo)=mapOf("session" to i.session,"queued" to i.queued,"written" to i.written,
        "dropped" to i.dropped,"writeErrors" to i.writeErrors,"bytes" to i.bytes,"files" to i.files,"detailed" to i.detailed)
    private fun readme(options:DiagnosticExportOptions)="""
        踏风诊断包（UTF-8）
        manifest.json：导出时间、备注、范围、日志丢弃/写入错误计数。
        environment.json：应用版本、Android/机型、电池、权限、定位与后台限制。
        settings.json：影响记录/估算的白名单设置；不含蓝牙地址或账户。
        live.json：导出时界面读数。与数据库读取时间略有差异，不是整段运动平均值。
        performance.json：从本包所选日志生成的性能汇总，按页面/窗口累计帧数、超预算和慢帧次数，保留最近最多50条慢帧/主线程延迟与卡顿事件。分位数不跨窗口求平均。
        voice.json：本包所选日志中的语音请求、加载、合成、首块音频、播放开始及终止结果；requestId关联同一次请求。保留最近200个事件及最近100次结果的分位数，完整事件见logs。
        语音不导出参考录音、参考文字、播报正文或自定义声线名称。Java/native内存为请求起止快照（非峰值）；PSS/电池/温度异步读取，resourceSampleAgeMs为样本年龄。appProcessCpuDeltaMs含地图等主进程工作；child前缀为推理进程返回的测量；单次电量差不能归因于语音。结合performance.json和骑行电池数据比较。
        性能采集覆盖前台宿主窗口（含路线回放），不是实际屏幕FPS或完整ANR报告；不覆盖WebView独立渲染进程的完整JS/GPU路径。首次绘制和无效帧单列，不计入耗时统计。
        slow_frame时间是回调收到时，不是帧开始；切换页面边界的前一帧可能标成新页面。主线程probeUptimeMs使用uptime，信封elapsedMs使用elapsedRealtime，不得混减。
        performance.json包含采集范围、回调/诊断丢弃数、保留上限与局限；原始performance事件仍在logs中，stack只有类/方法/源文件行号，不含变量或界面文本。
        logs/*.jsonl：按session + seq排序；wallMs是系统时间，elapsedMs是设备启动后的单调时钟。
        samples.csv的wall_ms与日志sampleTimeMs按开骑系统时间+单调计时生成；骑行中调系统时钟可能与日志wallMs不同，结合rideId/elapsedSec对齐。
        默认记录连接、重试、无效报文、定位异常；diagnostics/sample_summary 按约30秒统计蓝牙、定位、气压和骑行采样次数。
        开启详细传感器记录后，新增逐条的原始蓝牙HEX、解析结果、定位质量和气压。连接中的设备地址已匿名。
        日志按容量滚动，早期记录可能已淘汰，队列丢弃和写入异常见manifest。骑行历史的采样精度与诊断模式无关。
        ride/samples.csv：一秒采样槽，空字段表示缺测（不是0）；segment变化、暂停和GPS缺测不得跨段连线。
        power_w 为功率计读数，estimated_power_w 为模型估算。weather_source 对应该行天气值的来源（和风天气、Open-Meteo 或模拟天气），weather_time_ms 为该来源的数据时刻。weather_text 保留来源提供的天气现象原文，weather_code 为可映射的 WMO 天气代码。pressure_hpa 来自手机气压计，weather_pressure_hpa 表示天气数据中的地面气压。气温、风速和风向取自天气来源。
        events.csv 的 running=false/true 是停止/恢复计时，reason=auto 表示自动暂停。旧记录可能没有原因。laps.csv 是分圈。
        ride/battery.csv：本次骑行的整机电池观察（含暂停），不是踏风独立耗电。约60秒采样，并记录电量/充电/亮灭屏/省电状态变化；未额外启动采样唤醒锁。
        电池wall_ms是采集时系统时间；ride_elapsed_ms用于对应骑行图表，monotonic_ms仅可在相同battery_session内计算间隔。重启/恢复或超过125秒的采样空白不跨段积分。
        battery-summary.json：已观察时段、亮屏/插电时间与净放电百分点。温度是电池温度，不是气温。未支持字段为空；电流正值表示充入电池、负值表示放电。
        放电速度仅在有效未插电观察累计至少30分钟且下降至少3个百分点时提供；充电、缺测和异常跳变不计入速度。剩余时间仅参考最新连续放电段，不能保证实际续航。
        当前轨迹坐标导出：${options.includeLocation}。关闭时移除自动采集的坐标/地名及可能夹带位置的异常文本；异常类型和栈位置保留，用户填写的备注保留。
        选择记录：${options.rideIds.distinct().joinToString().ifEmpty { "无" }}。单条记录位于 ride/，多条记录位于各自的 rides/<id>/ 目录，模拟标识见各自的 summary.json。
        日志仅保存在本机，本功能不自动上传。复现问题后尽快导出本包，附发生时刻、操作和设备型号。
        模拟骑行只能用于界面/长记录处理验证，不能证明实际无线或户外定位性能。
    """.trimIndent()
}

/** Reads only the recorder's immutable export copy, never the live files or the main thread. */
private fun performanceJson(snapshot:DiagnosticSnapshot,packageName:String):JSONObject {
    val result=PerformanceExportAccumulator()
    snapshot.files.forEach { file -> file.useLines { lines -> lines.forEach line@{ line ->
        if(line.isBlank())return@line
        if(line.length>PerformanceExportAccumulator.MAX_LINE_CHARS) { result.oversizedLine();return@line }
        try {
            val event=JSONObject(line)
            if(event.optString("category")!="performance")return@line
            val fields=event.optJSONObject("fields") ?: JSONObject()
            val values=fields.keys().asSequence().associateWith { key ->
                when(val value=fields.opt(key)) {
                    null,JSONObject.NULL -> null
                    is Number,is Boolean,is String -> value
                    is JSONArray -> (0 until minOf(value.length(),PerformanceExportAccumulator.MAX_STACK)).map { value.opt(it) }
                    else -> null
                }
            }
            fun long(key:String)=(event.opt(key) as? Number)?.toLong()
            result.accept(PerformanceExportEvent(event.optString("session"),long("seq"),long("wallMs"),long("elapsedMs"),
                event.optString("action"),values))
        } catch(_:org.json.JSONException) { result.unreadableLine() }
    } } }
    return jsonObject(result.report(snapshot.files.size,snapshot.files.sumOf { it.length() },
        snapshot.info.dropped,snapshot.info.writeErrors,packageName))
}

internal const val sampleHeader="wall_ms,elapsed_s,distance_m,speed_kmh,grade_pct,altitude_m,power_w,cadence_rpm,heart_bpm,latitude,longitude,segment,pressure_hpa,temperature_c,weather_pressure_hpa,wind_mps,wind_from_deg,weather_time_ms,weather_code,heading_deg,headwind_mps,estimated_power_w,weather_source,weather_text"
internal fun sampleCsv(s:Sample,coordinates:Boolean)=csvRow(listOf(s.timeMs,s.elapsedSec,s.distanceM,s.speedKmh,s.grade,s.altitudeM,s.power,s.cadence,s.hr,
    s.lat.takeIf { coordinates },s.lon.takeIf { coordinates },s.segment,s.pressureHpa,s.temperatureC,s.weatherPressureHpa,s.windSpeedMps,
    s.windFromDegrees,s.weatherTimeMs,s.weatherCode,s.headingDeg,s.headwindMps,s.estimatedPowerW,s.weatherSource,s.weatherText))
internal const val batteryHeader="wall_ms,ride_elapsed_ms,monotonic_ms,battery_session,level_percent,battery_temperature_c,plugged,charging,screen_on,power_save,current_ma"
internal fun batteryCsv(s:BatterySample)=csvRow(listOf(s.timeMs,s.rideElapsedMs,s.monotonicMs,s.session,s.levelPercent,
    s.temperatureC,s.plugged,s.charging,s.screenOn,s.powerSave,s.currentMa))
internal fun batterySummaryFields(s:BatterySummary):Map<String,Any?> = mapOf(
    "schema" to 1,"scope" to "whole_phone","sampleCount" to s.sampleCount,
    "startPercent" to s.startPercent,"endPercent" to s.endPercent,"dischargePercentagePoints" to s.dischargePercent,
    "observedMs" to s.observedMs,"dischargingMs" to s.dischargingMs,"pluggedMs" to s.pluggedMs,
    "chargingMs" to s.chargingMs,"screenOnMs" to s.screenOnMs,"peakBatteryTemperatureC" to s.peakTemperatureC,
    "dropPercentagePointsPerHour" to s.dropPerHour,"estimatedRemainingMinutes" to s.estimatedRemainingMinutes,"gapCount" to s.gapCount,
    "rateObservationMs" to s.rateObservationMs)
internal fun csvRow(values:List<Any?>)=values.joinToString(",") { value ->
    val raw=value?.toString().orEmpty()
    if(raw.any { it==',' || it=='"' || it=='\r' || it=='\n' }) "\""+raw.replace("\"","\"\"")+"\"" else raw
}
internal fun jsonObject(values:Map<String,Any?>)=JSONObject().apply { values.forEach { (k,v) -> put(k,jsonValue(v)) } }
private fun jsonValue(value:Any?):Any=when(value) {
    null -> JSONObject.NULL
    is Double -> if(value.isFinite())value else JSONObject.NULL
    is Float -> if(value.isFinite())value else JSONObject.NULL
    is Map<*,*> -> jsonObject(value.entries.associate { it.key.toString() to it.value })
    is Iterable<*> -> JSONArray().apply { value.forEach { put(jsonValue(it)) } }
    else -> value
}
private val coordinateKeys=setOf("lat","lon","latitude","longitude","coordinates","place","placelabel","requestedlat","requestedlon",
    "error","message","causemessage","url")
internal fun redactDiagnosticJson(input:JSONObject,includeLocation:Boolean):JSONObject {
    if(includeLocation)return input
    fun clean(value:Any?):Any?=when(value) {
        is JSONObject -> redactDiagnosticJson(value,false)
        is JSONArray -> JSONArray().apply { for(i in 0 until value.length())put(clean(value.opt(i))) }
        else -> value
    }
    return JSONObject().apply { input.keys().forEach { key -> if(key.lowercase(java.util.Locale.ROOT) !in coordinateKeys)put(key,clean(input.opt(key))) } }
}
private fun liveJson(l:Live)=jsonObject(mapOf("capturedAtMs" to System.currentTimeMillis(),"state" to l.state,"rideId" to l.rideId,
    "elapsedSec" to l.elapsedSec,"movingSec" to l.movingSec,"distanceM" to l.distanceM,"speedKmh" to l.speedKmh,
    "power" to l.power,"power3s" to l.power3s,"hr" to l.hr,"cadence" to l.cadence,"grade" to l.grade,
    "altitudeM" to l.altitudeM,"altitudeSource" to l.altitudeSource,"gpsStatus" to l.gpsStatus,"pressureHpa" to l.pressureHpa,
    "hasBarometer" to l.hasBarometer,"headingDeg" to l.headingDeg,"headwindMps" to l.headwindMps,"estimatedPowerW" to l.estimatedPowerW,
    "weatherStatus" to l.weatherStatus,"weatherApplicable" to l.weatherApplicable,
    "battery" to l.battery?.let { mapOf("sampleTimeMs" to it.timeMs,"rideElapsedMs" to it.rideElapsedMs,
        "levelPercent" to it.levelPercent,"temperatureC" to it.temperatureC,"plugged" to it.plugged,
        "charging" to it.charging,"screenOn" to it.screenOn,"powerSave" to it.powerSave,"scope" to "whole_phone") },
    "batteryUsage" to l.batteryUsage?.let(::batterySummaryFields),
    "weather" to l.weather?.let { mapOf("lat" to it.lat,"lon" to it.lon,"placeLabel" to it.placeLabel,
        "source" to it.source,"fetchedAtMs" to it.fetchedAtMs,"forecastTimeMs" to it.current.timeMs,"temperatureC" to it.current.temperatureC,
        "pressureHpa" to it.current.pressureHpa,"seaLevelPressureHpa" to it.current.seaLevelPressureHpa,
        "windSpeedMps" to it.current.windSpeedMps,"windFromDegrees" to it.current.windFromDegrees,"weatherCode" to it.current.weatherCode,"weatherText" to it.current.weatherText,
        "apparentTemperatureC" to it.current.apparentTemperatureC,"relativeHumidityPercent" to it.current.relativeHumidityPercent,
        "visibilityKm" to it.current.visibilityKm,"precipitationMm" to it.current.precipitationMm,"dewPointC" to it.current.dewPointC) }))

internal fun deviceEnvironment(context:Context):JSONObject {
    val p=context.packageManager.getPackageInfo(context.packageName,0)
    val battery=context.registerReceiver(null,IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    val power=context.getSystemService(PowerManager::class.java)
    val lm=context.getSystemService(LocationManager::class.java)
    val permissionNames=buildList {
        add(Manifest.permission.ACCESS_FINE_LOCATION);add(Manifest.permission.ACCESS_COARSE_LOCATION)
        if(Build.VERSION.SDK_INT>=31) {add(Manifest.permission.BLUETOOTH_SCAN);add(Manifest.permission.BLUETOOTH_CONNECT)}
        if(Build.VERSION.SDK_INT>=33)add(Manifest.permission.POST_NOTIFICATIONS)
    }
    val pressure=context.getSystemService(SensorManager::class.java).getDefaultSensor(Sensor.TYPE_PRESSURE)
    return jsonObject(mapOf("package" to context.packageName,"versionName" to p.versionName,
        "debuggable" to (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0),
        "versionCode" to (if(Build.VERSION.SDK_INT>=28)p.longVersionCode else @Suppress("DEPRECATION") p.versionCode.toLong()),
        "sdk" to Build.VERSION.SDK_INT,"android" to Build.VERSION.RELEASE,"manufacturer" to Build.MANUFACTURER,
        "model" to Build.MODEL,"brand" to Build.BRAND,"timeZone" to TimeZone.getDefault().id,
        "powerSaveMode" to power.isPowerSaveMode,"screenInteractive" to power.isInteractive,
        "ignoresBatteryOptimizations" to power.isIgnoringBatteryOptimizations(context.packageName),
        "batteryLevel" to battery?.getIntExtra(BatteryManager.EXTRA_LEVEL,-1),"batteryScale" to battery?.getIntExtra(BatteryManager.EXTRA_SCALE,-1),
        "batteryTemperatureC" to battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,-1000)?.takeIf { it> -1000 }?.div(10.0),
        "chargingPlug" to battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED,-1),"freeBytes" to StatFs(context.filesDir.path).availableBytes,
        "gpsEnabled" to runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrNull(),
        "bluetoothEnabled" to runCatching { context.getSystemService(android.bluetooth.BluetoothManager::class.java).adapter?.isEnabled }.getOrNull(),
        "permissions" to permissionNames.associateWith { context.checkSelfPermission(it)==PackageManager.PERMISSION_GRANTED },
        "barometer" to pressure?.let { mapOf("name" to it.name,"vendor" to it.vendor,"version" to it.version,"resolution" to it.resolution) }))
}
