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
internal data class DiagnosticExportResult(val files:Int,val samples:Int,val logFiles:Int,val routes:Int,val segments:Int)

internal data class DiagnosticRidePeriod(val id:Long,val startMs:Long,val endMs:Long) {
    fun owns(id:Long?,start:Long?,wall:Long?):Boolean = this.id==id &&
        if(start!=null) start==startMs else wall!=null && wall in startMs..endMs
}

private class RetainedRide(private val period:DiagnosticRidePeriod) {
    var count=0
    var detailed=0
    var ordinary=0
    var postRide=0
    var firstDuringRide:Long?=null
    var lastDuringRide:Long?=null
    private val sessions=linkedSetOf<String>()
    private val files=linkedSetOf<String>()
    private var configurationCount=0
    private val configurations=mutableListOf<Map<String,Any?>>()
    fun add(event:JSONObject,file:String) {
        count++
        when(event.opt("detailed")) { true->detailed++;false->ordinary++ }
        val wall=(event.opt("wallMs") as? Number)?.toLong()
        if(event.optString("category")=="ride" && event.optString("action")=="debug_configuration") {
            configurationCount++
            if(configurations.size<64) configurations.add(mapOf("file" to "logs/$file","seq" to (event.opt("seq") as? Number)?.toLong(),
                "wallMs" to wall,"reason" to event.optJSONObject("fields")?.optString("reason")?.takeIf {
                    it in setOf("ride_started","engine_recovered","enabled_during_ride","settings_changed") }))
        }
        if(wall!=null && wall in period.startMs..period.endMs) {
            firstDuringRide=minOf(firstDuringRide ?: wall,wall)
            lastDuringRide=maxOf(lastDuringRide ?: wall,wall)
        } else if(wall!=null && wall>period.endMs)postRide++
        event.optString("session").takeIf {it.isNotBlank()}?.let(sessions::add)
        files.add("logs/$file")
    }
    fun fields()=mapOf("rideId" to period.id,"rideStartMs" to period.startMs,"rideEndOrSnapshotMs" to period.endMs,
        "retainedEvents" to count,"detailedEvents" to detailed,"ordinaryEvents" to ordinary,"modeUnknownEvents" to count-detailed-ordinary,
        "eventsAfterRide" to postRide,"firstInRideWallMs" to firstDuringRide,"lastInRideWallMs" to lastDuringRide,
        "sessions" to sessions.toList(),"files" to files.toList(),"configurationCount" to configurationCount,
        "firstConfigurationEntries" to configurations)
}

internal data class ScopedDiagnosticSnapshot(val snapshot:DiagnosticSnapshot,val coverage:List<Map<String,Any?>>,
    val sessions:List<Map<String,Any?>>,val files:List<Map<String,Any?>>,val unreadable:Int)

internal object DiagnosticExport {
    suspend fun write(context:Context,store:Store,live:Live,options:DiagnosticExportOptions,target:OutputStream):DiagnosticExportResult = withContext(Dispatchers.IO) {
        val log=Diagnostics.get(context)
        val ids = options.rideIds.distinct()
        val selectedRides=ids.map { checkNotNull(store.ride(it)) { "骑行记录已删除，请重新选择" } }
        log.event("diagnostics","export_start",mapOf("selectedRideIds" to ids,"includeLocation" to options.includeLocation))
        val temp=File(context.cacheDir,"diagnostic-export-${UUID.randomUUID()}")
        check(temp.mkdirs()) { "无法创建导出缓存，请检查存储空间" }
        try {
            val all=log.snapshot(File(temp,"logs"))
            val exportedAt=System.currentTimeMillis()
            val periods=selectedRides.map { DiagnosticRidePeriod(it.id,it.startMs,it.endMs ?: exportedAt) }
            val selection=scopeLogs(all,File(temp,"selected"),periods,options.includePreviousSessions,options.includeLocation)
            val snapshot=selection.snapshot
            val performance=performanceJson(snapshot,context.packageName,ids.toSet()).put("recorderCounterScope","exporting_process_session")
            val voicePerformance=voicePerformanceJson(snapshot).put("recorderCounterScope","exporting_process_session")
            var sampleCount = 0
            var batteryCount = 0
            var count=0
            val files=mutableListOf<String>()
            val geometry=mutableListOf<Map<String,Any?>>()
            val geometryIssues=mutableListOf<Map<String,Any>>()
            val attachmentCounts=mutableListOf<Map<String,Any>>()
            ZipOutputStream(target.buffered()).use { zip ->
                fun open(name:String) { zip.putNextEntry(ZipEntry(name));files.add(name) }
                fun entry(name:String,content:String) {
                    open(name);zip.write(content.toByteArray(Charsets.UTF_8));zip.closeEntry();count++
                }
                entry("environment.json",deviceEnvironment(context).toString(2))
                val liveSelected=periods.isEmpty() || periods.any {it.id==live.rideId && it.startMs==live.startMs}
                entry("live.json",if(liveSelected) redactDiagnosticJson(liveJson(live),options.includeLocation).toString(2)
                    else jsonObject(mapOf("capturedAtMs" to exportedAt,"available" to false,"reason" to "outside_selected_rides")).toString(2))
                entry("performance.json",redactDiagnosticJson(performance,options.includeLocation).toString(2))
                entry("voice.json",voicePerformance.toString(2))
                val prefs=context.getSharedPreferences("settings",Context.MODE_PRIVATE)
                val keys=setOf("cadenceAlertEnabled","cadenceAlertLow","cadenceAlertHigh","peripheralBatteryLimit","ftp","keepScreen","autoPause","theme","dashboard.overview.fields","dashboard.start.page",
                    MILESTONE_CADENCE,MILESTONE_DURATION,RideVoiceEvent.Start.setting,RideVoiceEvent.PowerDisconnected.setting,
                    NavigationDisplay.turnKey,NavigationDisplay.deviationKey,NavigationDisplay.segmentKey,
                    "voiceDistance","voiceDistanceMeters","voiceBackend","voiceEngine","voiceName","voiceRate","voicePitch","rideFocusEnabled",
                    "zipVoiceSteps","zipLastGenerationSteps","zipLastSynthesisMs","zipLastAudioMs","zipLastGeneratedAt",
                    "zipLastExecutionProvider","zipLastExecutionThreads","zipLastAccelerationDecision","zipLastNnapiKernelCount","zipLastCpuKernelCount",
                    "zipLastCpuBenchmarkMs","zipLastCpuSynthesisMs","zipLastCpu4BenchmarkMs","zipLastCpu4SynthesisMs","zipLastNnapiBenchmarkMs","zipLastHardwareAcceleratorCount","zipLastHardwareGpuCount","zipLastProfileValidationMs",
                    "rideMessagesEnabled","rideMessagePreview","rideFocusAllowCalls",
                    "riderMassKg","bikeMassKg","cdaM2","crr","driveEfficiency")
                val weatherSettings=WeatherProviderSettings(context)
                val config=weatherSettings.config()
                val usage=weatherSettings.usage()
                val basemap=mapSources(prefs)
                val safeSettings=prefs.all.filterKeys { it in keys }+mapOf(PREFER_OFFLINE_MAP to basemap.preferOffline,
                    "mapSource" to basemap.online, "rideMessageAllowedAppCount" to
                    runCatching {prefs.getStringSet("rideMessageApps",emptySet())?.size ?: 0}.getOrDefault(0),
                    "weather" to mapOf("qWeatherConfigured" to config.configured,"rideIntervalMinutes" to if(config.configured) config.intervalMinutes else 15,
                        "localDailyLimit" to usage.dailyLimit,"localMonthlyLimit" to usage.monthlyLimit,
                        "localDayUsed" to usage.dayUsed,"localMonthUsed" to usage.monthUsed))
                entry("settings.json",jsonObject(safeSettings+mapOf("snapshotScope" to "at_export","snapshotWallMs" to System.currentTimeMillis(),
                    "debugEnabledAtExport" to snapshot.info.detailed)).toString(2))
                entry("README.txt",readme(options))
                for (period in periods) {
                    val id=period.id
                    val captured = captureRide(store, id)
                    val ride = captured.ride
                    check(ride.startMs==period.startMs) { "所选记录已更改，请重新选择" }
                    val prefix = if (ids.size == 1) "ride" else "rides/$id"
                    sampleCount += captured.samples.size
                    batteryCount += captured.battery.size
                    entry("$prefix/summary.json",jsonObject(mapOf("id" to ride.id,"title" to ride.title.takeIf {options.includeLocation},"isSimulated" to ride.isSimulated,
                        "startMs" to ride.startMs,"endMs" to ride.endMs,"state" to ride.status,"elapsedSec" to ride.elapsedSec,
                        "activeMs" to ride.timerMs,"distanceM" to ride.distanceM,"ascentM" to ride.recordedAscent(captured.samples.any { it.altitudeM!=null || it.grade!=null }),
                        "avgPower" to ride.avgPower,"maxPower" to ride.maxPower,"avgHr" to ride.avgHr,"maxHr" to ride.maxHr,
                        "maxSpeedKmh" to ride.maxSpeedKmh,"sampleCount" to captured.samples.size)).toString(2))
                    entry("$prefix/physics.json",jsonObject(captured.profile?.let { mapOf("riderMassKg" to it.riderMassKg,"bikeMassKg" to it.bikeMassKg,
                        "cdaM2" to it.cdaM2,"rollingCoefficient" to it.rollingCoefficient,"driveEfficiency" to it.driveEfficiency) }.orEmpty()).toString(2))
                    open("$prefix/samples.csv")
                    zip.write((sampleHeader+"\n").toByteArray(Charsets.UTF_8))
                    captured.samples.forEach { s -> zip.write((sampleCsv(s,options.includeLocation)+"\n").toByteArray(Charsets.UTF_8)) }
                    zip.closeEntry();count++
                    entry("$prefix/laps.csv","number,start_ms,end_ms,distance_m,elapsed_s,moving_s\n"+captured.laps.joinToString("\n") {
                        csvRow(listOf(it.number,it.startMs,it.endMs,it.distanceM,it.elapsedSec,it.movingSec)) })
                    entry("$prefix/events.csv","wall_ms,running,reason\n"+captured.events.joinToString("\n") { csvRow(listOf(it.timeMs,it.running,it.reason)) })
                    entry("$prefix/segments.json",captured.segments.toString(2))
                    entry("$prefix/battery.csv",batteryHeader+"\n"+captured.battery.joinToString("\n",transform=::batteryCsv))
                    entry("$prefix/battery-summary.json",jsonObject(batterySummaryFields(summarizeBattery(captured.battery))).toString(2))
                    val definitions=if(!options.includeLocation)emptyList() else try {
                        RouteDiagnosticGeometry.list(context.filesDir,id,ride.startMs,File(temp,"geometry-$id"))
                    } catch(e:java.util.concurrent.ExecutionException) {
                        if(e.cause !is java.io.IOException && e.cause !is SecurityException && e.cause !is IllegalStateException)throw e
                        geometryIssues.add(mapOf("rideId" to id,"reason" to "snapshot_unavailable"))
                        emptyList()
                    }
                    val attached=mutableListOf<DiagnosticRouteDefinition>()
                    for(def in definitions) {
                        val path="$prefix/definitions/"+def.file.name
                        val stream=try { def.file.inputStream() } catch (_:java.io.FileNotFoundException) {
                            geometryIssues.add(mapOf("rideId" to id,"reason" to "snapshot_removed","reference" to def.reference));continue
                        }
                        stream.use { input -> open(path);input.copyTo(zip);zip.closeEntry();count++ }
                        attached.add(def)
                        geometry.add(mapOf("rideId" to id,"role" to def.role,"reference" to def.reference,"revision" to def.revision,"path" to path))
                    }
                    if(options.includeLocation)attachmentCounts.add(mapOf("rideId" to id,
                        "routes" to attached.count {it.role=="route"},"segments" to attached.count {it.role=="segment"}))
                }
                for(file in snapshot.files) {
                    open("logs/"+file.name)
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry();count++
                }
                val manifest=jsonObject(mapOf("format" to "roadmeter-diagnostics","schema" to 3,
                    "createdAtMs" to System.currentTimeMillis(),"createdElapsedMs" to SystemClock.elapsedRealtime(),
                    "locationIncluded" to options.includeLocation,"selectedRideId" to ids.singleOrNull(), "selectedRideIds" to ids,
                    "note" to options.note.take(2000),"sampleCount" to sampleCount,
                    "logInfo" to (infoMap(all.info)+mapOf("scope" to "local_retention_at_export","counterSession" to all.info.session)),
                    "selectedLogEventsByRide" to selection.coverage,"logSessions" to selection.sessions,"logFiles" to selection.files,
                    "unreadableSourceLinesSkipped" to selection.unreadable,"routeDefinitions" to geometry,
                    "routeDefinitionsRequested" to (ids.isNotEmpty() && options.includeLocation),"routeDefinitionIssues" to geometryIssues,
                    "routeAttachmentCounts" to attachmentCounts,
                    "entries" to (files+"manifest.json"),
                    "performanceSchema" to 1,"batterySchema" to 1,"voiceSchema" to 1,
                    "batterySampleCount" to batteryCount,
                    "logScope" to when {ids.isNotEmpty()->"selected_rides";options.includePreviousSessions->"rolling_sessions";else->"current_session"},
                    "exportScope" to when {ids.isNotEmpty()->"所选骑行的留存日志";options.includePreviousSessions->"本次及之前的使用记录";else->"本次使用记录"}))
                entry("manifest.json",manifest.toString(2))
            }
            log.event("diagnostics","export_complete",mapOf("files" to count,"samples" to sampleCount,"selectedRideIds" to ids))
            DiagnosticExportResult(count,sampleCount,snapshot.files.size,
                geometry.count {it["role"]=="route"},geometry.count {it["role"]=="segment"})
        } finally { temp.deleteRecursively() }
    }

    /** Select individual JSONL records across rotations before any report or ZIP entry is generated. */
    internal fun scopeLogs(snapshot:DiagnosticSnapshot,dir:File,periods:List<DiagnosticRidePeriod>,
                           previous:Boolean,location:Boolean):ScopedDiagnosticSnapshot {
        check(dir.mkdirs()) { "无法整理所选日志" }
        val byId=periods.associateBy { it.id }
        val counts=byId.mapValues { RetainedRide(it.value) }
        val versions=mutableMapOf<String,Pair<String?,Long?>>()
        val headers=mutableMapOf<String,JSONObject>()
        val usedSessions=linkedSetOf<String>()
        val files=mutableListOf<Map<String,Any?>>()
        var unreadable=0
        val versionPattern=Regex("[a-zA-Z0-9.+_-]{1,64}")
        val selected=snapshot.files.mapNotNull { source ->
            val target=File(dir,source.name)
            var rows=0
            var first:Long?=null
            var last:Long?=null
            target.bufferedWriter().use { writer ->
                source.forEachLine line@{ line ->
                    if(line.isBlank())return@line
                    if(line.length>64*1024) { unreadable++;return@line }
                    val event=try {JSONObject(line)} catch(_:org.json.JSONException) { unreadable++;return@line }
                    val session=event.opt("session") as? String ?: return@line
                    val fields=event.optJSONObject("fields")
                    if(event.optString("category")=="diagnostics" && event.optString("action")=="session_start") {
                        val name=(fields?.opt("versionName") as? String)?.takeIf(versionPattern::matches)
                        versions[session]=name to (fields?.opt("versionCode") as? Number)?.toLong()
                        if(byId.isNotEmpty()) {
                            headers[session]=jsonObject(mapOf("session" to session,"category" to "diagnostics","action" to "session_start",
                                "wallMs" to (event.opt("wallMs") as? Number),"elapsedMs" to (event.opt("elapsedMs") as? Number),"seq" to (event.opt("seq") as? Number),
                                "fields" to mapOf("versionName" to name,"versionCode" to versions[session]?.second,"sdk" to (fields?.opt("sdk") as? Number))))
                            return@line
                        }
                    }
                    val id=(event.opt("rideId") as? Number)?.toLong()
                    val wall=(event.opt("wallMs") as? Number)?.toLong()
                    if(byId.isNotEmpty()) {
                        val period=byId[id] ?: return@line
                        if(!period.owns(id,(event.opt("rideStartMs") as? Number)?.toLong(),wall))return@line
                        // A UI/export event can refer to another ride while recording the selected ride.
                        if(fields!=null && mentionsOtherRides(fields,byId.keys))return@line
                    } else if(!previous && session!=snapshot.info.session)return@line
                    writer.write(redactDiagnosticJson(event,location).toString());writer.newLine()
                    if(versions[session]?.second==null || versions[session]?.first==null) {
                        val name=versions[session]?.first ?: (event.opt("appVersion") as? String)?.takeIf(versionPattern::matches)
                        val code=versions[session]?.second ?: (event.opt("build") as? Number)?.toLong()
                        versions[session]=name to code
                    }
                    usedSessions.add(session);counts[id]?.add(event,source.name);rows++
                    if(wall!=null) { first=minOf(first ?: wall,wall);last=maxOf(last ?: wall,wall) }
                }
            }
            if(rows==0)null else target.also {
                files.add(mapOf("path" to "logs/"+source.name,"events" to rows,"bytes" to it.length(),
                    "firstWallMs" to first,"lastWallMs" to last))
            }
        }
        val sessions=usedSessions.map { mapOf("session" to it,"versionName" to versions[it]?.first,"versionCode" to versions[it]?.second) }
        // Some analyses key measurements by app version. Include only retained, whitelisted session headers for
        // the selected rides; headers are metadata and do not count as ride measurements.
        val contextHeaders=usedSessions.mapNotNull(headers::get)
        val contextFile=if(contextHeaders.isEmpty())null else File(dir,"session-context.jsonl").also { out ->
            out.bufferedWriter().use { writer -> for(header in contextHeaders) {writer.write(header.toString());writer.newLine()} }
            files.add(0,mapOf("path" to "logs/"+out.name,"events" to contextHeaders.size,"bytes" to out.length(),"kind" to "session_metadata"))
        }
        return ScopedDiagnosticSnapshot(DiagnosticSnapshot(listOfNotNull(contextFile)+selected,snapshot.info),
            counts.values.map {it.fields()},sessions,files,unreadable)
    }

    private fun mentionsOtherRides(fields:JSONObject,allowed:Set<Long>):Boolean {
        for(key in listOf("ride","rideId","selectedRideId","viewedRideId","detailRideId","sourceRideId","demoRideId","recoveredId"))
            (fields.opt(key) as? Number)?.let { if(it.toLong() !in allowed)return true }
        val ids=fields.optJSONArray("selectedRideIds") ?: return false
        return (0 until ids.length()).any { (ids.opt(it) as? Number)?.toLong() !in allowed }
    }

    // Release the read transaction before compression; keep only one activity in memory.
    private fun captureRide(store: Store, id: Long): ExportRide {
        val db = store.readableDatabase
        db.beginTransactionNonExclusive()
        return try {
            val ride = checkNotNull(store.ride(id)) { "骑行记录已删除，请重新选择" }
            val attempts=store.segmentResults(id)
            val target=store.challenge(id)
            val manual=store.manualWarmupEnd(id)
            val targetStart=attempts.filter { it.id==target && it.eligible }.minOfOrNull {it.start}
            val segments=jsonObject(mapOf("targetReference" to target,"storedWarmupEndMs" to store.warmupEnd(id),
                "manualWarmupEndMs" to manual,"displayWarmupEndMs" to (manual ?: targetStart),
                "attempts" to attempts.map { row -> mapOf("reference" to row.id,"startMs" to row.start,"endMs" to row.end,
                    "elapsedMs" to row.end-row.start,"ridingMs" to row.ridingMs,"eligible" to row.eligible,"interruption" to row.interruption) }))
            ExportRide(ride, store.samples(id, raw=true), store.laps(id), store.events(id),
                store.physicsProfile(id), store.batterySamples(id),segments)
        } finally { db.endTransaction() }
    }

    private data class ExportRide(val ride:Ride,val samples:List<Sample>,val laps:List<Lap>,val events:List<RideEvent>,
        val profile:RiderPhysicsProfile?,val battery:List<BatterySample>,val segments:JSONObject)
    private fun infoMap(i:DiagnosticInfo)=mapOf("session" to i.session,"queued" to i.queued,"written" to i.written,
        "dropped" to i.dropped,"writeErrors" to i.writeErrors,"bytes" to i.bytes,"files" to i.files,"detailed" to i.detailed,
        "rotationFiles" to i.rotationFiles,"rotationFileBytes" to i.rotationFileBytes)
    private fun readme(options:DiagnosticExportOptions)="""
        踏风诊断包（UTF-8）
        manifest.json：文件清单、活动范围、所含进程与版本、逐活动日志数量与时间、调试配置快照索引。logInfo 是导出时本地日志库的状态，丢弃和错误计数只对应 counterSession。
        environment.json：应用版本、Android/机型、电池、权限、定位与后台限制。
        settings.json：导出时的设置。骑行当时的设置见已留存的 ride/debug_configuration 事件，reason 标注开始、恢复、中途开启和设置变更。旧活动和普通模式可能没有这类快照。
        live.json：导出时的界面读数。选择历史记录时，仅在当前界面属于所选骑行时写入读数。
        performance.json：从本包所选日志生成的性能汇总，按页面/窗口累计帧数、超预算和慢帧次数，保留最近最多50条慢帧/主线程延迟与卡顿事件。分位数不跨窗口求平均。
        voice.json：本包所选日志中的语音请求、加载、合成、首块音频、播放开始及终止结果；requestId关联同一次请求。保留最近200个事件及最近100次结果的分位数，完整事件见logs。
        语音不导出参考录音、参考文字、播报正文或自定义声线名称。Java/native内存为请求起止快照（非峰值）；PSS/电池/温度异步读取，resourceSampleAgeMs为样本年龄。appProcessCpuDeltaMs含地图等主进程工作；child前缀为推理进程返回的测量；单次电量差不能归因于语音。结合performance.json和骑行电池数据比较。
        性能采集覆盖前台宿主窗口（含路线回放），不是实际屏幕FPS或完整ANR报告；不覆盖WebView独立渲染进程的完整JS/GPU路径。首次绘制和无效帧单列，不计入耗时统计。
        slow_frame时间是回调收到时，不是帧开始；切换页面边界的前一帧可能标成新页面。主线程probeUptimeMs使用uptime，信封elapsedMs使用elapsedRealtime，不得混减。
        performance.json包含采集范围、回调/诊断丢弃数、保留上限与局限；原始performance事件仍在logs中，stack只有类/方法/源文件行号，不含变量或界面文本。
        logs/*.jsonl：按session + seq排序；wallMs是系统时间，elapsedMs是设备启动后的单调时钟。
        samples.csv的wall_ms与日志sampleTimeMs按开骑系统时间+单调计时生成；骑行中调系统时钟可能与日志wallMs不同，结合rideId/elapsedSec对齐。
        fix_observed_ms 是该槽所用定位的观测时间，cadence_received_ms、power_received_ms 是手机收到对应蓝牙包的时间，三者使用同一骑行时钟。旧记录保留空值。
        从 1.0.9-beta23 起，仅调试模式采集界面性能、读数首次绘制和语音资源采样。日常日志保留语音请求与结果，导出可包含此前已留存的详细事件。performance.json 的 readouts 汇总所选活动留存的首次绘制事件。p50UpperMs、p95UpperMs 是分组上界。蓝牙计时始于手机收到通知，屏幕计时止于 Compose 绘制。开启详细诊断后，missingSamples 另列各读数的采空原因和次数。
        estimate3s、estimate30s 的 generateToDraw 从模型算出新均值开始计时。等待足够速度和坡度样本的时间单独反映在 estimate3sMissing 中。
        详细诊断的 location/fix_received 记录定位请求间隔、实际回调间隔、原始卫星高度与垂直精度。Android 14 起，设备提供平均海平面高度时也记录该高度和精度。fix_accepted 记录实际采用的高度来源、拒绝原因和本次新增爬升。
        默认记录连接、重试、无效报文和定位异常。diagnostics/sample_summary 按约30秒统计蓝牙、定位、气压和骑行采样次数。
        调试模式下，location/speed_compare 对照每个通过显示侧过滤的定位点的码表车速和记录车速。observedMs 类时间使用系统单调时钟。两路车速各有观测时间，空值表示当前缺少有效读数。
        开启详细传感器记录后，新增逐条的原始蓝牙HEX、解析结果、定位质量和气压。连接中的设备地址已匿名。
        日志按容量滚动，早期记录可能已淘汰，队列丢弃和写入异常见manifest。骑行历史的采样精度与诊断模式无关。
        选择骑行后，跨启动和轮转文件查找属于所选骑行的日志。新记录同时核对活动编号和开始时间；旧记录只有编号时还要落在活动时间内。未选择骑行时按当前或之前的使用记录导出。
        selectedLogEventsByRide 给出留存条数、骑行期间首末事件时间以及骑后补算条数。零条表示本机没有找到可关联记录。首末时间不保证区间内连续，无法从旧记录确认调试状态时计入 modeUnknownEvents。
        选择活动时，logs/session-context.jsonl 仅含关联进程仍留存的版本头。未找到历史版本时保持空值，environment.json 始终描述导出时的设备与应用。
        ride/segments.json 是导出时已存的赛段成绩、目标与热身边界。elapsedMs 含经过的暂停时间，ridingMs 是赛段骑行用时，eligible 标明是否可参与成绩排名。
        同时选择骑行和轨迹坐标后，ride/definitions/ 附上该次骑行实际使用且仍保存在本机的路书及赛段 GPX。manifest 的 routeAttachmentCounts 列出每条活动实际附上的路书和赛段数，0 表示没有可附的副本。使用 role、reference、revision 与日志对应。多选时相同文件位于 rides/<id>/ 下。
        ride/samples.csv：一秒采样槽，空字段表示缺测（不是0）；segment变化、暂停和GPS缺测不得跨段连线。
        power_w 为功率计读数，estimated_power_w 为稳态阻力估算，cycling_estimate_w 为本次骑行的动态估算功率（较早版本没有该字段）。weather_source 对应该行天气值的来源（和风天气、Open-Meteo 或模拟天气），weather_time_ms 为该来源的数据时刻。weather_text 保留来源提供的天气现象原文，weather_code 为可映射的 WMO 天气代码。pressure_hpa 来自手机气压计，weather_pressure_hpa 表示天气数据中的地面气压。气温、风速和风向取自天气来源。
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
private fun performanceJson(snapshot:DiagnosticSnapshot,packageName:String,rideIds:Set<Long>):JSONObject {
    val result=PerformanceExportAccumulator()
    val readouts=ReadoutTimingStats()
    snapshot.files.forEach { file -> file.useLines { lines -> lines.forEach line@{ line ->
        if(line.isBlank())return@line
        if(line.length>PerformanceExportAccumulator.MAX_LINE_CHARS) { result.oversizedLine();return@line }
        try {
            val event=JSONObject(line)
            if(rideIds.isEmpty() || event.optLong("rideId") in rideIds) {
                val category=event.optString("category")
                val action=event.optString("action")
                if(category=="ui" && action=="readout_draw") {
                    val f=event.optJSONObject("fields") ?: return@line
                    fun stamp(key:String)=(f.opt(key) as? Number)?.toLong()
                    readouts.draw(f.optString("metric"),stamp("receivedMs"),stamp("publishedMs"),stamp("drawMs"),stamp("measuredMs"),
                        event.optString("session")+"/"+event.optLong("rideId"),stamp("generatedMs"))
                } else if(category=="ride" && action=="sample_sources") {
                    val f=event.optJSONObject("fields") ?: return@line
                    for(metric in listOf("speed","cadence","grade","estimate3s","heart","power"))readouts.missing(metric,f.optString(metric+"Missing"))
                }
            }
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
        snapshot.info.dropped,snapshot.info.writeErrors,packageName)).put("readouts",jsonObject(readouts.summary()))
}

internal const val sampleHeader="wall_ms,elapsed_s,distance_m,speed_kmh,grade_pct,altitude_m,power_w,cadence_rpm,heart_bpm,latitude,longitude,segment,pressure_hpa,temperature_c,weather_pressure_hpa,wind_mps,wind_from_deg,weather_time_ms,weather_code,heading_deg,headwind_mps,estimated_power_w,weather_source,weather_text,cycling_estimate_w,cumulative_ascent_m,fix_observed_ms,cadence_received_ms,power_received_ms,horizontal_accuracy_m"
internal fun sampleCsv(s:Sample,coordinates:Boolean)=csvRow(listOf(s.timeMs,s.elapsedSec,s.distanceM,s.speedKmh,s.grade,s.altitudeM,s.power,s.cadence,s.hr,
    s.lat.takeIf { coordinates },s.lon.takeIf { coordinates },s.segment,s.pressureHpa,s.temperatureC,s.weatherPressureHpa,s.windSpeedMps,
    s.windFromDegrees,s.weatherTimeMs,s.weatherCode,s.headingDeg,s.headwindMps,s.estimatedPowerW,s.weatherSource,s.weatherText,s.cyclingEstimateW,s.cumulativeAscentM,
    s.fixObservedMs,s.cadenceReceivedMs,s.powerReceivedMs,s.horizontalAccuracyM))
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
private val coordinateKeys=setOf("lat","lon","lng","place","placelabel","placename","locality","addresslabel","formattedaddress",
    "position","location","point","points","center","bounds","bbox","boundingbox","geometry","geom","geojson","gpx","wkt",
    "polyline","encodedpolyline","path","routepoints","trackpoints","waypoints","rejoinpoint","cuepoint","locationname",
    "city","district","landmark","roadname","streetname","routename","coursename","segmentname","nextcuename","cuename","title",
    "tilex","tiley","tileid","tilekey","tileurl","geohash","nmea","error","message","causemessage","url","uri")
private val geographicCoordinate=Regex("(?:lat|lon|lng)(?:(?:deg|e[67]|degrees))?(?:[0-9]*)$")
internal fun privateDiagnosticKey(key:String):Boolean {
    val n=key.lowercase(java.util.Locale.ROOT).replace("_","").replace("-","")
    return n in coordinateKeys || n.contains("latitude") || n.contains("longitude") || n.contains("coordinate") ||
        geographicCoordinate.containsMatchIn(n)
}
private val coordinatePair=Regex("""(?<![\d.])[+-]?\d{1,3}\.\d{4,}\s*[,，/]\s*[+-]?\d{1,3}\.\d{4,}(?![\d.])""")
internal fun redactDiagnosticJson(input:JSONObject,includeLocation:Boolean):JSONObject {
    if(includeLocation)return input
    fun clean(value:Any?,key:String):Any?=when(value) {
        is JSONObject -> redactDiagnosticJson(value,false)
        is JSONArray -> JSONArray().apply { for(i in 0 until value.length())put(clean(value.opt(i),key)) }
        is String -> if(key!="note" && (coordinatePair.containsMatchIn(value) || value.startsWith("geo:",true) ||
            value.startsWith("https://",true) || value.startsWith("http://",true))) JSONObject.NULL else value
        else -> value
    }
    return JSONObject().apply { input.keys().forEach { key -> if(!privateDiagnosticKey(key))put(key,clean(input.opt(key),key)) } }
}
private fun liveJson(l:Live)=jsonObject(mapOf("capturedAtMs" to System.currentTimeMillis(),"state" to l.state,"rideId" to l.rideId,
    "elapsedSec" to l.elapsedSec,"movingSec" to l.movingSec,"distanceM" to l.distanceM,"speedKmh" to l.speedKmh,
    "power" to l.power,"power3s" to l.power3s,"estimate3" to l.estimate3,"estimate30" to l.estimate30,
    "estimateMissing" to l.estimateMissing,"heightMissing" to l.heightMissing,"hr" to l.hr,"cadence" to l.cadence,"grade" to l.grade,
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
