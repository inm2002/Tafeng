package cn.roadmeter

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class ChosenCourse(val entry:CourseEntry,val course:BikeCourse,val navigator:CourseNavigator)

/** One selection for the current outing. Loading and spatial-index construction stay off the recorder thread. */
internal class RideCourse(context:Context, recoveredRideId:Long?) {
    val library=CourseLibrary(context.applicationContext)
    private val prefs=context.getSharedPreferences("course-navigation",Context.MODE_PRIVATE)
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var revision=0
    private var loader:Job?=null
    private val selectedValue=MutableStateFlow<ChosenCourse?>(null)
    private val progressValue=MutableStateFlow(CourseProgress())
    val selected=selectedValue.asStateFlow()
    val progress=progressValue.asStateFlow()
    val spoken=MutableStateFlow(prefs.getBoolean("spoken",true))
    val voiceStatus=MutableStateFlow("")
    var externalGuidance=false
    private var lastFixMs=0L
    init {
        val previous=prefs.getLong("rideId",-1)
        val id=prefs.getString("course",null)
        if(id!=null && (previous<0 || previous==recoveredRideId)) {
            val token=revision
            loader=scope.launch {
                val restored=withContext(Dispatchers.IO) { runCatching {
                    library.list().firstOrNull { it.id==id }?.let { entry->library.load(id)?.let { ChosenCourse(entry,it,CourseNavigator(it)) } }
                }.getOrNull() }
                if(token==revision) {if(restored==null)clear() else selectedValue.value=restored}
            }
        } else if(previous>=0 && previous!=recoveredRideId)finish()
    }
    suspend fun select(entry:CourseEntry,course:BikeCourse) {
        val token=++revision
        loader?.cancel()
        val navigator=withContext(Dispatchers.Default) { CourseNavigator(course) }
        if(token!=revision)return
        lastFixMs=0;progressValue.value=CourseProgress()
        selectedValue.value=ChosenCourse(entry,course,navigator)
        prefs.edit().putString("course",entry.id).apply()
    }
    fun bindRide(id:Long) {prefs.edit().putLong("rideId",id).apply(); resume()}
    fun resume() {
        lastFixMs=0
        val navigator=selectedValue.value?.navigator
        navigator?.resume()
        progressValue.value=navigator?.progress ?: CourseProgress()
    }
    fun clear() {
        revision++;loader?.cancel();lastFixMs=0
        voiceStatus.value=""
        externalGuidance=false
        selectedValue.value=null;progressValue.value=CourseProgress()
        prefs.edit().remove("course").apply()
    }
    fun finish() {clear();prefs.edit().remove("rideId").apply()}
    fun setSpoken(value:Boolean) {spoken.value=value;prefs.edit().putBoolean("spoken",value).apply()}
    fun tick(lat:Double?,lon:Double?,accuracy:Double?,fixMs:Long,now:Long) {
        val navigator=selectedValue.value?.navigator ?: return
        if(lat==null || lon==null || accuracy==null || now-fixMs !in 0..5_000L) {
            if(progressValue.value.state!=CourseState.ARRIVED && lastFixMs!=0L && now-lastFixMs>5_000L)resume()
        } else if(fixMs>lastFixMs) {
            lastFixMs=fixMs
            progressValue.value=navigator.update(lat,lon,accuracy,fixMs)
        }
    }
}

internal class CourseAnnouncements {
    private var key:String?=null
    private var previous=CourseState.WAITING
    private var offRoute=false
    private var cue:String?=null
    private var stage=0
    fun next(selection:String?,progress:CourseProgress,speedKmh:Double?,recording:Boolean,enabled:Boolean):String? {
        if(key!=selection) {
            key=selection;previous=CourseState.WAITING;offRoute=false;cue=null;stage=0
        }
        if(selection==null || !recording || !enabled)return null
        val state=progress.state
        val changed=state!=previous
        previous=state
        if(state==CourseState.WAITING)return null
        if(state==CourseState.ARRIVED)return if(changed)"已到达路书终点。" else null
        if(state==CourseState.OFF_ROUTE) {
            if(offRoute)return null
            offRoute=true
            return "已偏离路书，请查看路线。"
        }
        if(offRoute) { offRoute=false;return "已回到路线上。" }
        val name=progress.nextCueName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val distance=progress.nextCueM ?: return null
        val id=progress.nextCueId ?: return null
        if(id!=cue) {cue=id;stage=0}
        val metersPerSecond=(speedKmh?.takeIf {it.isFinite()} ?: 15.0).coerceIn(0.0,75.0)/3.6
        val near=(metersPerSecond*4).coerceIn(15.0,45.0)
        val ahead=(metersPerSecond*15).coerceIn(55.0,210.0)
        if(distance<=near && stage<2) {stage=2;return "前方，${name.take(40)}。"}
        if(distance<=ahead && stage==0) {
            stage=1
            val rounded=(kotlin.math.round(distance/10.0).toInt()*10).coerceAtLeast(10)
            return "前方${rounded}米，${name.take(40)}。"
        }
        return null
    }
}
