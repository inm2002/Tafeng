package cn.roadmeter

import android.content.SharedPreferences
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException

/** Explicit opt-in. Never export BLE addresses, API credentials, app lists, URIs or a device's battery baseline. */
internal object BackupSettings {
    private val flags=setOf("autoPause","keepScreen","ftpPromptDismissed","cadenceAlertEnabled",
        "segmentVoiceEnabled",rideEventVoiceKey,disconnectVoiceKey,MILESTONE_CADENCE,MILESTONE_DURATION,
        NavigationDisplay.segmentKey)
    private val integers=mapOf("ftp" to 0..2500,"dashboard.start.page" to 0..3,"dashboard.overview.count" to 0..6,
        "cadenceAlertLow" to 1..299,"cadenceAlertHigh" to 2..300,"peripheralBatteryLimit" to 0..100,
        "voiceDistance" to 0..100, VOICE_DISTANCE_KEY to 0..100000)
    private val floats=mapOf("riderMassKg" to 25f..250f,"bikeMassKg" to 3f..80f,
        "cdaM2" to .1f..1f, "crr" to .001f.. .03f,"driveEfficiency" to .8f..1f,
        "voiceRate" to .8f..1.2f,"voicePitch" to .85f..1.15f)
    private val strings=setOf("theme","ftpSource","dashboard.overview.fields","dashboard.overview.secondary",
        NavigationDisplay.turnKey,NavigationDisplay.deviationKey)
    private val allowedKeys=flags + integers.keys + floats.keys + strings
    const val batteryCutoff="batteryHistoryAfterMs"

    fun write(out:DataOutputStream,all:Map<String,*>) {
        val selected=all.filterKeys { it in allowedKeys }
        out.writeInt(selected.size)
        for((key,value) in selected) {
            out.writeUTF(key)
            when {
                key in flags && value is Boolean -> out.writeBoolean(value)
                key in integers && value is Int && value in integers.getValue(key) -> out.writeInt(value)
                key in floats && value is Float && value in floats.getValue(key) -> out.writeFloat(value)
                key in strings && value is String && validText(value) -> out.writeUTF(value)
                else -> throw IOException("设置数据异常。")
            }
        }
    }

    private fun validText(value:String)=value.length<=1024 && value.none { it.isISOControl() }
    fun read(input:DataInputStream):Map<String,Any> = buildMap {
        repeat(input.readInt().also { checkBackup(it in 0..allowedKeys.size) }) {
            val key=input.readUTF()
            checkBackup(!containsKey(key))
            val value:Any=when (key) {
                in flags -> input.readUnsignedByte().also {checkBackup(it in 0..1)}==1
                in integers -> input.readInt().also {checkBackup(it in integers.getValue(key))}
                in floats -> input.readFloat().also {checkBackup(it in floats.getValue(key))}
                in strings -> input.readUTF().also {checkBackup(validText(it))}
                else -> throw IOException("未知设置。")
            }
            put(key,value)
        }
    }

    fun apply(prefs:SharedPreferences,values:Map<String,Any>,cutoff:Long?) {
        val update=prefs.edit()
        for(key in allowedKeys)when(val value=values[key]) {
            is String -> update.putString(key,value)
            is Int -> update.putInt(key,value)
            is Float -> update.putFloat(key,value)
            is Boolean -> update.putBoolean(key,value)
            null -> update.remove(key)
        }
        if(cutoff==null)update.remove(batteryCutoff) else update.putLong(batteryCutoff,cutoff)
        if(!update.commit())throw IOException("无法保存设置，请检查剩余空间。")
    }
}

internal class BackupLibrary(private val base:File) {
    val dir=File(base,"course-library-v1")
    private val library=CourseLibrary(base)

    fun entries():List<File> {
        val files=dir.listFiles()?.filter { it.extension=="course" }
            ?: if(dir.exists())throw IOException("无法读取路线库。") else emptyList()
        return files.sortedBy { it.name }
    }

    fun requireEmpty() {
        if(!library.prepareEmptyForRestore())throw BackupUnavailable(occupiedLibrary)
    }

    fun write(out:DataOutputStream,files:List<File>) {
        for(file in files) {
            val id=file.nameWithoutExtension
            checkBackup(file.length() in 1..maxBytes && library.load(id)!=null)
            out.writeUTF(id)
            out.writeInt(file.length().toInt())
            file.inputStream().use { checkBackup(it.copyTo(out)==file.length()) }
        }
    }

    fun stage(input:DataInputStream,count:Int,segment:Boolean) {
        checkBackup(dir.mkdirs())
        val buffer=ByteArray(65536)
        repeat(count) {
            val id=input.readUTF()
            checkBackup(idPattern.matches(id))
            val target=File(dir,"$id.course")
            var left=input.readInt()
            checkBackup(left.toLong() in 1..maxBytes && target.createNewFile())
            target.outputStream().use { out ->
                while(left>0) {
                    val n=minOf(left,buffer.size)
                    input.readFully(buffer,0,n)
                    out.write(buffer,0,n)
                    left-=n
                }
                out.fd.sync()
            }
            val course=library.load(id) ?: throw IOException("无法读取路书。")
            if(segment)checkBackup(reachesMinimumSegmentDistance(course.distanceM) &&
                (1 until course.segments.size).all {course.validPauseJoin(it)!=null})
        }
    }

    companion object {
        private const val maxBytes=17L*1024*1024
        private val idPattern=Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")
    }
}
