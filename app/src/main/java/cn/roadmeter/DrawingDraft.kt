package cn.roadmeter

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal data class DrawingLeg(val path: List<RoutePoint>, val routed: Boolean, val cues: List<CourseCue> = emptyList()) {
    val distance by lazy { BikeCourse("",listOf(path)).distanceM }
}
internal data class DrawingDraft(
    val first: RoutePoint? = null, val legs: List<DrawingLeg> = emptyList(),
    val pending: RoutePoint? = null, val manual: Boolean = false
) {
    val end get() = legs.lastOrNull()?.path?.last() ?: first
    val count get() = if (first == null) 0 else 1 + legs.size
    val geometry: List<RoutePoint> by lazy {
        if (legs.isEmpty()) listOfNotNull(first) else buildList {
            addAll(legs.first().path)
            for (i in 1..legs.lastIndex) addAll(legs[i].path.subList(1, legs[i].path.size))
        }
    }
    fun asCourse(name: String): BikeCourse {
        require(pending == null && legs.isNotEmpty()) { "请先完成或撤销当前路段。" }
        return BikeCourse(name,listOf(geometry),legs.flatMap { it.cues })
    }
    val endDirection:CourseManeuver? get() {
        val leg=legs.lastOrNull() ?: return null
        return leg.cues.firstNotNullOfOrNull { if(it.point==end)CourseManeuver.parse(it.name) else null }
    }
    /** The cue belongs to this visit to the endpoint, including on routes that return here later. */
    fun withEndDirection(turn:CourseTurn?):DrawingDraft {
        val leg=legs.lastOrNull() ?: return this
        if(pending!=null)return this
        val at=leg.path.last()
        val cues=leg.cues.filterNot {it.point==at && CourseManeuver.parse(it.name)!=null}
        val updated=if(turn==null)cues else cues+CourseCue(at,turn.spoken)
        return copy(legs=legs.dropLast(1),pending=at).finish(leg.path,leg.routed,updated)
    }

    fun undo() = when {
        pending != null -> copy(pending=null)
        legs.isNotEmpty() -> copy(legs=legs.dropLast(1))
        else -> copy(first=null)
    }
    fun finish(path: List<RoutePoint>, routed: Boolean, cues: List<CourseCue> = emptyList()): DrawingDraft {
        require(pending != null && path.size >= 2 && path.all { validWeatherCoordinates(it.lat,it.lon) }) { "此段缺少有效的路线。" }
        if (legs.isNotEmpty()) {
            val tail = checkNotNull(end)
            require(weatherDistanceKm(tail.lat,tail.lon,path.first().lat,path.first().lon) <= .002) {
                "这段路与上一段未能衔接，请撤销后重新选点。"
            }
        }
        val cueCount = legs.sumOf { it.cues.size } + cues.size
        val pointCount = if (legs.isEmpty()) path.size else geometry.size + path.size - 1
        require(pointCount + cueCount <= 100_000) { "路线过长，请撤销最后一点或分开保存。" }
        require(cueCount <= 2000) { "转向点过多，请分开保存路线。" }
        require(cues.all { it.name.length in 1..maxCourseNameLength && validWeatherCoordinates(it.point.lat,it.point.lon) }) { "转向信息无效，请重试。" }
        return copy(legs=legs + DrawingLeg(path,routed,cues), pending=null)
    }
}

/** Only an opaque draft ID enters saved-instance state. Route coordinates stay in app-private storage. */
internal class DrawingDraftFile(private val file: File) {
    fun read(id: String): DrawingDraft {
        if (!file.isFile) return DrawingDraft()
        DataInputStream(file.inputStream().buffered()).use { input ->
            if (input.readUTF() != id) return DrawingDraft()
            fun point() = RoutePoint(input.readDouble(),input.readDouble()).also {
                if (!validWeatherCoordinates(it.lat,it.lon)) throw IOException()
            }
            val manual = input.readBoolean()
            val first = if (input.readBoolean()) point() else null
            val pending = if (input.readBoolean()) point() else null
            val count = input.readInt()
            if (count !in 0..2000 || first == null && (count > 0 || pending != null)) throw IOException()
            var remaining = 100_000 + count
            var cuesLeft = 2000
            val legs = List(count) {
                val routed = input.readBoolean()
                val size = input.readInt()
                if (size !in 2..remaining) throw IOException()
                remaining -= size
                val path = List(size) { point() }
                val n = input.readInt()
                if (n !in 0..cuesLeft) throw IOException()
                cuesLeft -= n
                DrawingLeg(path, routed, List(n) { CourseCue(point(), input.readUTF()) })
            }
            return DrawingDraft(first,legs,pending,manual)
        }
    }
    fun clear(id: String) {
        if (file.isFile && DataInputStream(file.inputStream().buffered()).use { it.readUTF() == id }) {
            Files.deleteIfExists(file.toPath())
        }
    }
    fun write(id: String, draft: DrawingDraft) {
        val temp = File.createTempFile("drawing-", ".tmp", file.parentFile)
        try {
            FileOutputStream(temp).use { stream ->
                val out = DataOutputStream(stream.buffered())
                fun point(p: RoutePoint) { out.writeDouble(p.lat); out.writeDouble(p.lon) }
                fun optional(p: RoutePoint?) { out.writeBoolean(p!=null); if (p!=null) point(p) }
                out.writeUTF(id)
                out.writeBoolean(draft.manual)
                optional(draft.first)
                optional(draft.pending)
                out.writeInt(draft.legs.size)
                draft.legs.forEach { leg ->
                    out.writeBoolean(leg.routed)
                    out.writeInt(leg.path.size)
                    leg.path.forEach(::point)
                    out.writeInt(leg.cues.size)
                    leg.cues.forEach { point(it.point); out.writeUTF(it.name) }
                }
                out.flush()
                stream.fd.sync()
            }
            Files.move(temp.toPath(),file.toPath(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE)
        } finally { temp.delete() }
    }
}

internal data class DrawingState(val id: String?=null, val draft: DrawingDraft=DrawingDraft(),
    val writing: Boolean=false, val planning: Boolean=false, val message:String="")

internal class CourseDrawingModel(app: Application): AndroidViewModel(app) {
    private val file = DrawingDraftFile(File(app.noBackupFilesDir,"route-drawing-v1"))
    private val io = Mutex()
    private val mutable = MutableStateFlow(DrawingState())
    val state = mutable.asStateFlow()
    private var request: Job? = null

    fun open(id: String) {
        if (mutable.value.id == id) return
        request?.cancel()
        mutable.value = DrawingState(id=id,writing=true)
        viewModelScope.launch {
            var message = ""
            val draft = try { io.withLock { withContext(Dispatchers.IO) { file.read(id) } } }
                catch (e:IOException) { message="无法读取上次的绘制草稿。"; DrawingDraft() }
            if (mutable.value.id==id) mutable.value=DrawingState(id,draft,message=message.ifEmpty {
                if (draft.pending!=null) "上次规划尚未完成，可重试或撤销。" else ""
            })
        }
    }
    fun message(text: String) { mutable.value=mutable.value.copy(message=text) }

    /** Publish a changed line only after its complete snapshot has been atomically saved. */
    private fun commit(next: DrawingDraft, after: (() -> Unit)?=null) {
        val current=mutable.value
        val id=current.id ?: return
        if(current.writing)return
        mutable.value=current.copy(writing=true,planning=false,message="")
        viewModelScope.launch {
            try {
                io.withLock { withContext(Dispatchers.IO) { file.write(id,next) } }
                if(mutable.value.id==id) {
                    mutable.value=DrawingState(id,next)
                    after?.invoke()
                }
            } catch(e:IOException) {
                if(mutable.value.id==id) mutable.value=current.copy(writing=false,planning=false,message="草稿未能保存，请检查可用空间后重试。")
            }
        }
    }
    fun setManual(manual: Boolean) {
        val s=mutable.value
        if(!s.writing && s.draft.pending==null) commit(s.draft.copy(manual=manual))
    }
    fun setEndDirection(turn:CourseTurn?) {
        val s=mutable.value
        if(s.writing || s.planning || s.draft.pending!=null)return
        try { commit(s.draft.withEndDirection(turn)) }
        catch(e:IllegalArgumentException) {message(e.message ?: "此点暂时无法添加路口提示。")}
    }
    fun add(point: RoutePoint) {
        val s=mutable.value
        val draft=s.draft
        if (s.writing || s.planning || draft.pending!=null) return
        val last=draft.end
        val issue=drawingPointIssue(draft.count,last,point)
        if(issue!=null){message(issue);return}
        when {
            last==null -> commit(draft.copy(first=point))
            draft.manual -> {
                try { commit(draft.copy(pending=point).finish(listOf(last,point),false)) }
                catch(e:IllegalArgumentException) { message(e.message ?: "无法添加此段") }
            }
            else -> commit(draft.copy(pending=point), ::retry)
        }
    }
    fun retry() {
        val s=mutable.value
        val a=s.draft.end ?: return
        val b=s.draft.pending ?: return
        if(s.writing || s.planning)return
        mutable.value=s.copy(planning=true,message="")
        request=viewModelScope.launch {
            try {
                val leg=planBicycleLeg(a,b)
                ensureActive()
                val next=withContext(Dispatchers.Default) { s.draft.finish(leg.path,true,leg.cues) }
                ensureActive()
                if(mutable.value.id==s.id)commit(next)
            } catch(e:CancellationException) { throw e }
              catch(e:Exception) {
                if(mutable.value.id==s.id) mutable.value=s.copy(message=e.message?.takeIf { text -> text.any { it.code in 0x4e00..0x9fff } } ?: "此段规划失败，请重试。")
            }
        }
    }
    fun straightOnce() {
        val s=mutable.value
        val a=s.draft.end ?: return
        val b=s.draft.pending ?: return
        if(s.writing || s.planning)return
        try { commit(s.draft.finish(listOf(a,b),false)) }
        catch(e:IllegalArgumentException) {message(e.message ?: "不能添加此段")}
    }
    fun undo() {
        val s=mutable.value
        if(s.writing)return
        request?.cancel()
        commit(s.draft.undo())
    }
    fun close() {
        request?.cancel()
        val id=mutable.value.id ?: return
        mutable.value=DrawingState()
        viewModelScope.launch {
            // The file holds a single draft. Keep a newer editor's snapshot if it already started.
            io.withLock { withContext(Dispatchers.IO) {
                try { file.clear(id) } catch (_:IOException) { }
            } }
        }
    }
}
