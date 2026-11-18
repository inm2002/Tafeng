package cn.roadmeter

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

internal data class CustomVoiceProfile(val id:String,val name:String,val transcript:String,
    val durationSec:Double,val createdAt:Long)

/** References remain in private app storage and are never included in diagnostic exports. */
internal class CustomVoiceStore(context:Context) {
    private val app=context.applicationContext
    private val directory=File(app.filesDir,"custom-voices")
    private val metadata=AtomicFile(File(directory,"profiles.json"))
    private val prefs=app.getSharedPreferences("settings",Context.MODE_PRIVATE)
    companion object { private val lock=Any();private val idPattern=Regex("[a-f0-9-]{36}") }

    fun list():List<CustomVoiceProfile> = synchronized(lock) {
        if(!metadata.baseFile.exists())return@synchronized emptyList()
        try {
            require(metadata.baseFile.length()<=128*1024)
            val json=JSONArray(String(metadata.readFully(),Charsets.UTF_8))
            (0 until minOf(json.length(),10)).mapNotNull { index ->
                val o=json.getJSONObject(index);val id=o.getString("id")
                if(!idPattern.matches(id) || !audioFile(id).isFile)return@mapNotNull null
                CustomVoiceProfile(id,o.getString("name").take(24),o.getString("transcript").take(240),
                    o.getDouble("durationSec"),o.getLong("createdAt"))
            }
        } catch(_:Exception) { emptyList() }
    }
    fun selected():CustomVoiceProfile? {
        val id=prefs.getString("customVoiceId",null)
        return if(prefs.getString("voiceBackend","system")=="custom")list().firstOrNull {it.id==id} else null
    }
    fun audioFile(id:String):File { require(idPattern.matches(id));return File(directory,"$id.wav") }
    fun save(name:String,transcript:String,draft:File,duration:Double,useForRides:Boolean=true,
        selectionRequest:Long?=if(useForRides)RideVoiceSelection.begin() else null):CustomVoiceProfile = synchronized(lock) {
        val current=list();require(current.size<10) { "最多保存 10 个声音，请先删除不再使用的声音" }
        val title=name.trim();val text=validateVoiceTranscript(transcript)
        val audioDuration=VoiceAudio.readWav(draft).samples.size.toDouble()/VOICE_SAMPLE_RATE
        require(duration.isFinite() && duration in 1.0..15.0 && kotlin.math.abs(audioDuration-duration)<.01) {"参考录音不完整，请重新创建"}
        require(title.isNotEmpty() && title.length<=24) { "请填写 1–24 个字的声音名称" }
        directory.mkdirs()
        val profile=CustomVoiceProfile(UUID.randomUUID().toString(),title,text,duration,System.currentTimeMillis())
        val audio=audioFile(profile.id)
        try { draft.copyTo(audio,overwrite=false);write(current+profile) }
        catch(e:Exception) {audio.delete();throw e}
        if(useForRides && selectionRequest!=null) RideVoiceSelection.commit(prefs,selectionRequest,"custom",profile.id)
        profile
    }
    fun select(id:String?,request:Long=RideVoiceSelection.begin()):Boolean = synchronized(lock) {
        if(id!=null)require(list().any {it.id==id}) { "这个声音已不存在，请重新选择" }
        RideVoiceSelection.commit(prefs,request,if(id==null)"system" else "custom",id)
    }
    fun delete(id:String) = synchronized(lock) {
        val remaining=list().filterNot {it.id==id};write(remaining)
        audioFile(id).delete()
        RideVoiceSelection.removed(prefs,"custom",id)
    }
    fun rename(id:String,name:String) = synchronized(lock) {
        val title=name.trim()
        require(title.isNotEmpty() && title.length<=24) {"请填写 1–24 个字的声音名称"}
        val profiles=list()
        require(profiles.any {it.id==id}) {"这个声音已不存在"}
        write(profiles.map {if(it.id==id)it.copy(name=title) else it})
    }
    private fun write(profiles:List<CustomVoiceProfile>) {
        directory.mkdirs()
        val data=JSONArray().apply {profiles.forEach {p -> put(JSONObject().apply {
            put("id",p.id);put("name",p.name);put("transcript",p.transcript)
            put("durationSec",p.durationSec);put("createdAt",p.createdAt)
        })}}.toString().toByteArray(Charsets.UTF_8)
        val stream=metadata.startWrite()
        try {stream.write(data);metadata.finishWrite(stream)} catch(e:Exception) {metadata.failWrite(stream);throw e}
    }
}

internal fun validateVoiceTranscript(value:String):String {
    val text=value.trim().replace("\r\n","\n").replace('\r','\n')
    require(text.length in 2..160) { "请填写录音中的原文，长度为 2–160 个字" }
    require(text.any {it.isLetterOrDigit()}) {"请填写录音中说出的文字"}
    require(text.none {it=='<' || it=='>' || it=='[' || it==']' || it.isISOControl() && it!='\n'}) {
        "原文只需填写说出的文字，请去掉控制字符和特殊标记"
    }
    return text.replace('\n',' ')
}
