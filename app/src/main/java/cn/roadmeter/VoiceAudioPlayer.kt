package cn.roadmeter

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import java.io.File

/** One transient playback, always returning media focus on finish/cancel/error. Main-thread API. */
internal class VoiceAudioPlayer(context:Context) {
    private val audio=context.applicationContext.getSystemService(AudioManager::class.java)
    private val handler=Handler(Looper.getMainLooper())
    private val attrs=AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private var player:MediaPlayer?=null
    private var complete:((String)->Unit)?=null
    private var held=false
    private var generation=0L
    private var timeout:Runnable?=null
    private val focus=AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attrs).setOnAudioFocusChangeListener({value ->
            if(value==AudioManager.AUDIOFOCUS_LOSS || value==AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) stop()
        },handler).build()

    fun play(file:File,onStart:()->Unit={},onEnd:(String)->Unit) {
        stop()
        val token=++generation
        complete=onEnd
        if(audio.requestAudioFocus(focus)!=AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {finish("audio_focus_denied");return}
        held=true
        try {
            player=MediaPlayer().also {media ->
                media.setAudioAttributes(attrs)
                media.setDataSource(file.absolutePath)
                media.setOnPreparedListener {if(generation==token) {it.start();onStart()}}
                media.setOnCompletionListener {if(generation==token)finish("completed")}
                media.setOnErrorListener {_,_,_ -> if(generation==token)finish("playback_error");true}
                media.prepareAsync()
            }
            timeout=Runnable {if(generation==token)finish("playback_timeout")}.also {handler.postDelayed(it,90_000)}
        } catch(_:Exception) {finish("playback_error")}
    }
    fun stop() {generation++;finish("cancelled")}
    private fun finish(result:String) {
        timeout?.let(handler::removeCallbacks);timeout=null
        player?.let {runCatching {it.stop()};it.release()};player=null
        if(held) {held=false;audio.abandonAudioFocusRequest(focus)}
        val callback=complete;complete=null;callback?.invoke(result)
    }
}
