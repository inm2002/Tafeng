package cn.roadmeter

import android.content.SharedPreferences

/** A selection starts on tap. File validation may finish after a newer tap on another sound. */
internal object RideVoiceSelection {
    private var latest=0L

    @Synchronized fun begin():Long=++latest
    @Synchronized fun current(request:Long):Boolean=request==latest

    @Synchronized fun useSystem(p:SharedPreferences) {
        commit(p,begin(),"system",null)
    }

    /** System timbre is remembered independently of the current riding sound. */
    fun setSystemVoice(p:SharedPreferences,engine:String?,name:String?) {
        p.edit().putString("voiceEngine",engine).putString("voiceName",name).apply()
    }

    @Synchronized fun commit(p:SharedPreferences,request:Long,backend:String,id:String?):Boolean {
        if(request!=latest)return false
        require(backend=="system" && id==null || backend in setOf("custom","pack") && id!=null)
        p.edit().putString("voiceBackend",backend)
            .putString("customVoiceId",id.takeIf {backend=="custom"})
            .putString("voicePackId",id.takeIf {backend=="pack"}).apply()
        return true
    }

    @Synchronized fun removed(p:SharedPreferences,backend:String,id:String) {
        val key=if(backend=="pack")"voicePackId" else "customVoiceId"
        if(p.getString(key,null)!=id)return
        val edit=p.edit().remove(key)
        if(p.getString("voiceBackend","system")==backend)edit.putString("voiceBackend","system")
        edit.apply()
    }

    @Synchronized fun active(p:SharedPreferences):Pair<String,String?> {
        return when(p.getString("voiceBackend","system")) {
            "custom" -> {
                // An upgrade must pick a playable voice even when the settings screen was never opened.
                p.edit().putString("voiceBackend","system").remove("customVoiceId")
                    .putString("voiceUpgradeNotice","recordings").apply()
                "system" to null
            }
            "pack" -> "pack" to p.getString("voicePackId",null)
            else -> "system" to null
        }
    }
}
