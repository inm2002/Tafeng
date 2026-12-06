package cn.roadmeter

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.AtomicFile
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

internal data class VoicePackInfo(val id:String,val name:String,val description:String,val source:String,
    val coverage:String,val clipCount:Int,val audioBytes:Long,val createdAt:Long,val packageId:String,
    val locale:String,val numberScheme:String,val previewKind:String,val revisionFolder:String="",
    val updateFor:String?=null,val previousRevision:String="",val revision:Int=0)
internal enum class VoicePackImportPhase { Reading, Validating, Installing }
internal data class VoicePackImportProgress(val phase:VoicePackImportPhase,val bytesRead:Long,val totalBytes:Long?=null)
internal data class VoicePackRender(val packId:String,val frames:Long,val clipCount:Int,val packBytes:Long)

/** Metadata adapter only. Archive, waveform and composition rules stay JVM-testable. */
internal object VoicePackJson {
    private val clipId=Regex("[a-z][a-z0-9_.]{0,79}")
    private val packageId=Regex("[a-z0-9][a-z0-9._-]{0,79}")
    private val hash=Regex("[a-f0-9]{64}")
    fun sameRevision(previous:File,incoming:File):Boolean {
        val a=JSONObject(previous.readText(Charsets.UTF_8))
        val b=JSONObject(incoming.readText(Charsets.UTF_8))
        a.remove("createdAt");b.remove("createdAt")
        a.remove("revision");b.remove("revision")
        fun equivalent(left:Any,right:Any):Boolean=when {
            left is JSONObject && right is JSONObject -> left.length()==right.length() &&
                left.keys().asSequence().all {key ->right.has(key) && equivalent(left.get(key),right.get(key))}
            left is JSONArray && right is JSONArray -> left.length()==right.length() &&
                (0 until left.length()).all {equivalent(left.get(it),right.get(it))}
            else -> left==right
        }
        return equivalent(a,b)
    }
    fun parse(text:String):VoicePackManifest {
        try {
            val j=JSONObject(text)
            require(j.getString("format")=="tafeng.voicepack" && exactInt(j,"version")==1)
            val locale=j.getString("locale")
            require(locale.length<=48 && Regex("[A-Za-z]{2,8}(?:-[A-Za-z0-9]{1,8})*").matches(locale))
            val parsedLocale=java.util.Locale.Builder().setLanguageTag(locale).build()
            require(parsedLocale.language.isNotEmpty() && parsedLocale.language!="und")
            val scheme=j.optString("numberScheme",if(parsedLocale.language=="zh")"zh-hierarchical-v1" else "")
            require(scheme in setOf("zh-hierarchical-v1","whole-number-v1") &&
                (parsedLocale.language=="zh" || scheme=="whole-number-v1"))
            val previewKind=j.getString("previewKind")
            require(previewKind in setOf("composed","recorded") && (parsedLocale.language!="zh" || previewKind=="composed"))
            require(exactInt(j,"sampleRate")==VOICE_PACK_RATE &&
                exactInt(j,"channels")==1 && j.getString("encoding")=="pcm_s16le")
            val id=j.getString("id");require(packageId.matches(id))
            val coverage=j.getJSONObject("coverage")
            val max=exactInt(coverage,"numberMax");val decimals=exactInt(coverage,"decimalPlaces")
            require(max in 0..9999 && decimals in 0..1)
            fun strings(array:JSONArray,maxItems:Int):Set<String> = coverageKeys(array.length(),maxItems,array::getString)
            val metrics=strings(coverage.getJSONArray("metrics"),32)
            require(metrics.all {it in setOf("distance","speed","power","heart_rate","cadence","duration")})
            val events=strings(coverage.getJSONArray("events"),256)
            val array=j.getJSONArray("clips");require(array.length() in 1..6000)
            val clips=LinkedHashMap<String,VoicePackClip>();val paths=HashSet<String>();var frames=0L
            for(index in 0 until array.length()) {
                val item=array.getJSONObject(index)
                val key=item.getString("id");val path=item.getString("path");val sha=item.getString("sha256")
                val count=exactInt(item,"frames").toLong()
                require(clipId.matches(key) && key !in clips && VoicePackArchive.safePath(path) && path.startsWith("audio/") &&
                    paths.add(path.lowercase(java.util.Locale.ROOT)) && hash.matches(sha) && count in 1..VOICE_PACK_RATE*30L)
                frames+=count;require(frames*2<=VOICE_PACK_MAX_BYTES)
                clips[key]=VoicePackClip(key,path,count,sha)
            }
            val preview=j.getString("previewClipId");require(preview=="preview.summary" && preview in clips)
            val rhythm=if(j.has("rhythm"))j.getJSONObject("rhythm") else null
            val labelPause=rhythm?.let { exactInt(it,"labelPauseMs").also {n ->require(n in 0..300)} } ?: 30
            val clausePause=rhythm?.let { exactInt(it,"clausePauseMs").also {n ->require(n in 0..1200)} } ?: 200
            return VoicePackManifest(id,plain(j.getString("name"),40),plain(j.optString("description",""),240,true),
                plain(j.optString("author","本地制作"),80,true),max,decimals,metrics,events,clips,preview,
                parsedLocale.toLanguageTag(),scheme,previewKind,labelPause,clausePause,
                if(j.has("revision")) exactInt(j,"revision").also { require(it>0) } else 0)
        } catch(e:VoicePackException) {throw e}
        catch(e:Exception) {throw VoicePackException("pack_invalid","语音包清单不完整或版本不受支持，请重新制作")}
    }
    internal fun coverageKeys(count:Int,limit:Int,read:(Int)->String):Set<String> {
        require(count in 0..limit)
        return (0 until count).mapTo(mutableSetOf()) { read(it).also {key->require(clipId.matches(key))} }
    }
    private fun exactInt(j:JSONObject,key:String):Int {
        val value=j.get(key)
        require(value is Number && value.toDouble().isFinite() && value.toDouble()==value.toInt().toDouble())
        return value.toInt()
    }
    internal fun plain(value:String,max:Int,empty:Boolean=false):String {
        val result=value.trim()
        require((empty || result.isNotEmpty()) && result.length<=max && result.none {it.isISOControl()})
        return result
    }
}

/** All public operations move disk access off Main. Import only saves; selecting is explicit. */
internal class VoicePackStore(context:Context) {
    private val app=context.applicationContext
    private val directory=File(app.filesDir,"voice-packs")
    private val prefs=app.getSharedPreferences("settings",Context.MODE_PRIVATE)
    private val telemetry=VoiceTelemetry(app)
    companion object {
        private val lock=Mutex()
        private val importLock=Mutex()
        private val id=Regex("[a-f0-9-]{36}")
        private val pendingUpdates=mutableMapOf<String,VoicePackInfo>()
        private var recovered=false
    }

    suspend fun list():List<VoicePackInfo> = withContext(Dispatchers.IO) {lock.withLock {listLocked()}}
    suspend fun installedManifest(packId:String):VoicePackManifest = withContext(Dispatchers.IO) {lock.withLock {
        val pack=listLocked().firstOrNull {it.id==packId} ?: missing()
        readManifest(contentFolder(pack))
    }}
    suspend fun selected():VoicePackInfo? = withContext(Dispatchers.IO) {lock.withLock {
        val (backend,id)=RideVoiceSelection.active(prefs)
        if(backend=="pack")listLocked().firstOrNull {it.id==id} else null
    }}
    suspend fun rename(packId:String,name:String):Unit = withContext(Dispatchers.IO) {lock.withLock {
        val info=listLocked().firstOrNull {it.id==packId} ?: missing()
        val label=runCatching {VoicePackJson.plain(name,40)}.getOrElse {throw VoicePackException("pack_invalid","名称需为 1–40 个字")}
        writeInfo(folder(packId),info.copy(name=label))
    }}
    suspend fun select(packId:String?,request:Long=RideVoiceSelection.begin()):Boolean = withContext(Dispatchers.IO) {lock.withLock {
        if(packId!=null && listLocked().none {it.id==packId})missing()
        RideVoiceSelection.commit(prefs,request,if(packId==null)"system" else "pack",packId)
    }}
    suspend fun delete(packId:String):Unit = withContext(Dispatchers.IO) {lock.withLock {
        val target=folder(packId)
        // Metadata and audio share a private, checked UUID directory, never an imported path.
        if(target.exists() && !target.deleteRecursively())throw VoicePackException("pack_invalid","删除未完成，请稍后重试")
        RideVoiceSelection.removed(prefs,"pack",packId)
    }}

    /** Progress is conflated and delivered on Main; cancellation propagates into every copy loop. */
    suspend fun importPack(uri:Uri,expectedId:String?=null,onProgress:(VoicePackImportProgress)->Unit={}):VoicePackInfo = coroutineScope {
        if(!importLock.tryLock())throw VoicePackException("pack_busy","已有语音包正在导入，请稍候")
        val updates=Channel<VoicePackImportProgress>(Channel.CONFLATED)
        val observer=launch(Dispatchers.Main.immediate) {for(update in updates)onProgress(update)}
        val owner=currentCoroutineContext()
        var committedId:String?=null
        var completed=false
        try {
            val imported=withContext(Dispatchers.IO) {
                val task=currentCoroutineContext()
                val started=SystemClock.elapsedRealtime()
                val check:()->Unit={task.ensureActive();if(SystemClock.elapsedRealtime()-started>120_000)
                    throw VoicePackException("timeout","导入等待超时，请将文件保存到手机后重试")}
                val trace=telemetry.begin("pack","import",0)
                trace.stage("load_start")
                directory.mkdirs()
                val staging=File(directory,".import-${UUID.randomUUID()}").apply {mkdirs()}
                val archive=File(staging,"source.tfvoice")
                val payload=File(staging,"payload").apply {mkdirs()}
                try {
                    require(uri.scheme in setOf("content","file")) {"请选择本地语音包文件"}
                    if(directory.usableSpace<32L*1024*1024)throw VoicePackException("pack_space","存储空间不足，请先释放空间")
                    app.contentResolver.openAssetFileDescriptor(uri,"r")?.use { descriptor ->
                        val total=descriptor.length.takeIf {it>=0}
                        if(total!=null && total>VOICE_PACK_MAX_BYTES)throw VoicePackException("pack_invalid","语音包不能超过 256 MB")
                        if(total!=null && directory.usableSpace<total+16L*1024*1024)throw VoicePackException("pack_space","存储空间不足，请先释放空间")
                        updates.trySend(VoicePackImportProgress(VoicePackImportPhase.Reading,0,total))
                        descriptor.createInputStream().use {input ->VoicePackArchive.copy(input,archive,check) {bytes ->
                            updates.trySend(VoicePackImportProgress(VoicePackImportPhase.Reading,bytes,total))
                        }}
                    } ?: throw VoicePackException("pack_invalid","无法打开语音包，请重新选择文件")
                    updates.trySend(VoicePackImportProgress(VoicePackImportPhase.Validating,0))
                    val manifest=VoicePackArchive.extract(archive,payload,VoicePackJson::parse,check) {bytes ->
                        updates.trySend(VoicePackImportProgress(VoicePackImportPhase.Validating,bytes))
                    }
                    check()
                    updates.trySend(VoicePackImportProgress(VoicePackImportPhase.Installing,archive.length()))
                    val info=lock.withLock {
                        val existing=listLocked()
                        val previous=existing.firstOrNull {it.packageId==manifest.packageId}
                        if(expectedId!=null && previous?.id!=expectedId)
                            throw VoicePackException("pack_mismatch","请选择同一个声音的更新包。")
                        if(previous!=null && manifest.revision<previous.revision)
                            throw VoicePackException("pack_older","所选文件比已安装的语音包更早。")
                        if(previous==null && existing.size>=10)throw VoicePackException("pack_invalid","最多保存 10 个语音包，请先删除不再使用的语音包")
                        if(previous!=null && VoicePackJson.sameRevision(File(contentFolder(previous),"manifest.json"),File(payload,"manifest.json")))
                            throw VoicePackException("pack_duplicate","这个版本已在声音库中")
                        if(previous!=null && previous.revision>0 && previous.revision==manifest.revision)
                            throw VoicePackException("pack_conflict","两个不同的包使用了相同修订号，请在工作室制作新版。")
                        val labels=mapOf("distance" to "距离","speed" to "平均时速","power" to "功率","heart_rate" to "心率","cadence" to "踏频","duration" to "时间")
                        val coverage=manifest.metrics.mapNotNull {labels[it]}.joinToString("、").ifBlank {"固定提示"}+
                            (if(manifest.events.isNotEmpty())" · 骑行提示" else "")+
                            (if(manifest.events.contains("nav.offroute"))" · 路书导航" else "")+
                            (if(manifest.numberScheme=="whole-number-v1" && manifest.metrics.isNotEmpty())" · 整段数值" else "")
                        val info=VoicePackInfo(UUID.randomUUID().toString(),manifest.name,manifest.description,
                            manifest.author.ifBlank {"本地制作"},coverage,manifest.clips.size,
                            manifest.clips.values.sumOf {File(payload,it.path).length()},System.currentTimeMillis(),manifest.packageId,
                            manifest.locale,manifest.numberScheme,manifest.previewKind,
                            updateFor=previous?.id,previousRevision=previous?.revisionFolder.orEmpty(),revision=manifest.revision)
                        writeInfo(payload,info);check()
                        val destination=if(previous!=null)pendingFolder(info.id) else folder(info.id)
                        if(!payload.renameTo(destination))throw VoicePackException("pack_invalid","保存语音包失败，请重试")
                        if(previous!=null)pendingUpdates[info.id]=info
                        committedId=info.id
                        info
                    }
                    trace.stage("load_end",mapOf("packBytes" to info.audioBytes,"clipCount" to info.clipCount))
                    trace.finish("completed")
                    info
                } catch(e:CancellationException) {trace.finish("cancelled","user_stop");throw e}
                catch(e:Exception) {
                    val error=e as? VoicePackException ?: VoicePackException("pack_invalid",when(e) {
                        is SecurityException -> "没有读取这个文件的权限，请重新选择语音包"
                        is java.io.IOException -> "无法读取或保存语音包，请将文件保存到手机后重试"
                        else -> "语音包无法导入，请检查文件是否完整"
                    })
                    trace.finish("failed",error.reason);throw error
                }
                finally {staging.deleteRecursively()}
            }
            completed=true
            imported
        } finally {
            updates.close()
            try {
                withContext(NonCancellable) {
                    observer.join()
                    // Cancellation can win the IO-to-Main handoff immediately after the rename.
                    if(!completed || !owner.isActive)committedId?.let {if(!discardUpdate(it))delete(it)}
                }
            } finally {importLock.unlock()}
        }
    }

    suspend fun render(packId:String?,text:String,output:File,preview:Boolean=false):VoicePackRender = withContext(Dispatchers.IO) {lock.withLock {
        val task=currentCoroutineContext()
        val chosen=packId ?: prefs.getString("voicePackId",null) ?: missing()
        val candidate=if(preview)pendingUpdates[chosen] else null
        val info=candidate ?: listLocked().firstOrNull {it.id==chosen} ?: missing()
        val root=if(candidate!=null)pendingFolder(chosen) else contentFolder(info)
        val manifest=readManifest(root)
        val plan=if(preview && manifest.previewKind=="recorded")listOf(VoicePackPart.Clip(manifest.previewClipId))
            else VoicePackComposer.plan(text,manifest)
            ?: throw VoicePackException("pack_unsupported","语音包未覆盖这条播报",manifest.locale)
        output.parentFile?.mkdirs()
        val frames=VoicePackWav.compose(root,manifest,plan,output) {task.ensureActive()}
        VoicePackRender(chosen,frames,plan.count {it is VoicePackPart.Clip},info.audioBytes)
    }}

    private fun pendingFolder(token:String):File {
        require(id.matches(token))
        return File(directory,".pending-$token")
    }
    suspend fun discardUpdate(token:String):Boolean = withContext(Dispatchers.IO) {lock.withLock {
        if(pendingUpdates.remove(token)==null)return@withLock false
        pendingFolder(token).deleteRecursively()
        true
    }}
    suspend fun acceptUpdate(token:String):VoicePackInfo = withContext(Dispatchers.IO) {lock.withLock {
        val next=pendingUpdates[token] ?: missing()
        val old=listLocked().firstOrNull {it.id==next.updateFor && it.packageId==next.packageId} ?: missing()
        if(old.revisionFolder!=next.previousRevision)throw VoicePackException("pack_invalid","声音库已更新，请重新导入并试听")
        val root=folder(old.id)
        val oldAudio=contentFolder(old)
        val incoming=pendingFolder(token)
        val name=if(old.name==readManifest(oldAudio).name)next.name else old.name
        val installed=next.copy(id=old.id,name=name,revisionFolder=token,updateFor=null,previousRevision="")
        val revision=contentFolder(installed)
        if(!incoming.renameTo(revision))throw VoicePackException("pack_invalid","保存更新失败，原来的声音仍可使用")
        try {
            // The installed metadata is the atomic pointer to the validated audio revision.
            writeInfo(root,installed)
        } catch(e:Exception) {
            revision.renameTo(incoming)
            throw e
        }
        pendingUpdates.remove(token)
        if(old.revisionFolder.isNotEmpty())oldAudio.deleteRecursively()
        else {
            File(root,"audio").deleteRecursively()
            File(root,"manifest.json").delete()
        }
        installed
    }}
    private fun contentFolder(info:VoicePackInfo):File {
        val root=folder(info.id)
        if(info.revisionFolder.isEmpty())return root
        require(id.matches(info.revisionFolder))
        return File(root,".revision-"+info.revisionFolder)
    }
    private fun folder(packId:String):File {
        require(id.matches(packId)) {"语音包标识不正确"}
        val target=File(directory,packId).canonicalFile
        check(target.parentFile==directory.canonicalFile)
        return target
    }
    private fun readManifest(root:File):VoicePackManifest {
        val file=File(root,"manifest.json")
        if(file.length() !in 1..2L*1024*1024)throw VoicePackException("pack_invalid","语音包清单已损坏，请重新导入")
        return VoicePackJson.parse(file.readText(Charsets.UTF_8))
    }
    private fun listLocked():List<VoicePackInfo> {
        val folders=directory.listFiles().orEmpty()
        val items=folders.filter {it.isDirectory && id.matches(it.name)}.mapNotNull {root ->runCatching {
            val meta=AtomicFile(File(root,"installed.json"))
            val j=JSONObject(String(meta.readFully(),Charsets.UTF_8))
            require(j.getString("id")==root.name)
            VoicePackInfo(root.name,j.getString("name"),j.getString("description"),j.getString("source"),
                j.getString("coverage"),j.getInt("clipCount"),j.getLong("audioBytes"),j.getLong("createdAt"),j.getString("packageId"),
                j.getString("locale"),j.getString("numberScheme"),j.getString("previewKind"),j.optString("revisionFolder"),revision=j.optInt("revision",0)).also {
                require(File(contentFolder(it),"manifest.json").isFile)
            }
        }.getOrNull()}.sortedByDescending {it.createdAt}
        if(!recovered && directory.isDirectory) {
            recovered=true
            folders.filter {it.name.startsWith(".pending-") && it.name.removePrefix(".pending-") !in pendingUpdates}.forEach {it.deleteRecursively()}
            items.forEach {info ->
                val base=folder(info.id)
                val live=contentFolder(info)
                base.listFiles().orEmpty().filter {it.name.startsWith(".revision-") && it!=live}.forEach {it.deleteRecursively()}
                if(info.revisionFolder.isNotEmpty()){File(base,"audio").deleteRecursively();File(base,"manifest.json").delete()}
            }
        }
        return items
    }
    private fun writeInfo(root:File,info:VoicePackInfo) {
        val j=JSONObject().apply {
            put("id",info.id);put("name",info.name);put("description",info.description);put("source",info.source)
            put("coverage",info.coverage);put("clipCount",info.clipCount);put("audioBytes",info.audioBytes)
            put("createdAt",info.createdAt);put("packageId",info.packageId)
            put("locale",info.locale);put("numberScheme",info.numberScheme)
            put("previewKind",info.previewKind)
            put("revisionFolder",info.revisionFolder);put("revision",info.revision)
        }
        val atomic=AtomicFile(File(root,"installed.json"));val out=atomic.startWrite()
        try {out.write(j.toString().toByteArray(Charsets.UTF_8));atomic.finishWrite(out)}
        catch(e:Exception) {atomic.failWrite(out);throw e}
    }
    private fun missing():Nothing=throw VoicePackException("pack_missing","语音包已不存在，请重新选择")
}
