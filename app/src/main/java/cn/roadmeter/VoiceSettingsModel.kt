package cn.roadmeter

import java.util.Locale

/** Engine names are stable identifiers; the platform does not expose a reliable gender label. */
internal data class VoiceChoice(
    val name:String,
    val localeTag:String,
    val networkRequired:Boolean,
    val installed:Boolean,
    val quality:Int,
    val latency:Int
) {
    val locale:Locale get()=Locale.forLanguageTag(localeTag)
    val isChinese:Boolean get()=locale.language in setOf("zh","cmn","yue")
    val availability:String get()=when {
        !installed -> "需下载语音包"
        networkRequired -> "需联网"
        else -> "离线可用"
    }
}

internal data class VoicePreferences(
    val engine:String?=null,
    val name:String?=null,
    val rate:Float=1f,
    val pitch:Float=1f
) {
    fun bounded()=copy(rate=rate.takeIf { it.isFinite() }?.coerceIn(.8f,1.2f) ?: 1f,
        pitch=pitch.takeIf { it.isFinite() }?.coerceIn(.85f,1.15f) ?: 1f)
}

internal data class VoiceCatalog(
    val engine:String="",
    val engineLabel:String="系统语音引擎",
    val voices:List<VoiceChoice> = emptyList(),
    val error:String?=null,
    val localLanguages:Set<String> = emptySet()
) {
    fun selected(preferences:VoicePreferences):VoiceChoice? = chooseChineseVoice(voices,engine,preferences)
}

internal fun sortedChineseVoices(voices:List<VoiceChoice>):List<VoiceChoice> = voices
    .filter { it.isChinese }.distinctBy { it.name }
    .sortedWith(compareBy<VoiceChoice> { !it.installed }.thenBy { it.networkRequired }
        .thenBy { if(it.locale.country=="CN") 0 else 1 }.thenByDescending { it.quality }
        .thenBy { it.latency }.thenBy { it.localeTag }.thenBy { it.name })

/** Network voices are used only after an explicit choice; auto selection stays offline. */
internal fun chooseChineseVoice(voices:List<VoiceChoice>,engine:String,preferences:VoicePreferences):VoiceChoice? {
    val choices=sortedChineseVoices(voices)
    if(preferences.engine==engine && preferences.name!=null) {
        choices.firstOrNull { it.name==preferences.name && it.installed }?.let { return it }
    }
    return choices.firstOrNull { it.installed && !it.networkRequired }
}

internal fun voiceDisplayName(choice:VoiceChoice,choices:List<VoiceChoice>):String {
    val region=when {
        choice.locale.language=="yue" -> "粤语"
        choice.locale.country=="CN" || choice.locale.language=="cmn" -> "普通话"
        choice.locale.country=="TW" -> "中文（台湾）"
        choice.locale.country=="HK" -> "中文（香港）"
        else -> "中文"
    }
    val sameLocale=choices.filter { it.localeTag==choice.localeTag }.sortedBy { it.name }
    val index=sameLocale.indexOfFirst { it.name==choice.name }.coerceAtLeast(0)+1
    return if(sameLocale.size>1) "$region · 声线 $index" else region
}

internal enum class VoicePlayback { Idle, Preparing, Speaking, Finished, Stopped, Failed }

/** Guards queued initialization, progress callbacks and cancelled previews against stale utterances. */
internal class VoiceRequestGate {
    private var generation=0L
    fun next():Long=++generation
    fun cancel() { generation++ }
    fun current(token:Long)=token==generation
}
