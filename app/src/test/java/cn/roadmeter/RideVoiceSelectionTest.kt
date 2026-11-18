package cn.roadmeter

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class RideVoiceSelectionTest {
    private val values=mutableMapOf<String,String>()
    private val prefs=Proxy.newProxyInstance(javaClass.classLoader,arrayOf(SharedPreferences::class.java)) {_,method,args ->
        when(method.name) {
            "getString" -> values[args!![0]] ?: args[1]
            "edit" -> {
                val edits=mutableMapOf<String,String?>()
                Proxy.newProxyInstance(javaClass.classLoader,arrayOf(SharedPreferences.Editor::class.java)) {editor,call,parameters ->
                    when(call.name) {
                        "putString" -> {edits[parameters!![0] as String]=parameters[1] as String?;editor}
                        "remove" -> {edits[parameters!![0] as String]=null;editor}
                        "apply" -> {edits.forEach {(k,v)->if(v==null)values.remove(k) else values[k]=v};null}
                        else -> error(call.name)
                    }
                }
            }
            else -> error(method.name)
        }
    } as SharedPreferences

    @Test fun oneSystemTapWinsOverPendingPackAndRecordingValidation() {
        values.putAll(mapOf("voiceBackend" to "pack","voicePackId" to "active","customVoiceId" to "old"))
        RideVoiceSelection.setSystemVoice(prefs,"engine","timbre")
        val pendingPack=RideVoiceSelection.begin()
        val pendingRecording=RideVoiceSelection.begin()
        RideVoiceSelection.useSystem(prefs)
        assertFalse(RideVoiceSelection.commit(prefs,pendingPack,"pack","other"))
        assertFalse(RideVoiceSelection.commit(prefs,pendingRecording,"custom","recording"))
        assertEquals("system" to null,RideVoiceSelection.active(prefs))
        assertEquals(mapOf("voiceBackend" to "system","voiceEngine" to "engine","voiceName" to "timbre"),values)
    }

    @Test fun finishingOlderPackLastCannotOverwriteNewSelection() {
        val first=RideVoiceSelection.begin()
        val second=RideVoiceSelection.begin()
        assertTrue(RideVoiceSelection.commit(prefs,second,"pack","second"))
        assertFalse(RideVoiceSelection.commit(prefs,first,"pack","first"))
        assertEquals("pack" to "second",RideVoiceSelection.active(prefs))
    }

    @Test fun upgradeSelectsSystemImmediatelyAndPreservesPreferredTimbre() {
        values.putAll(mapOf("voiceBackend" to "custom","customVoiceId" to "mine"))
        values["voicePackId"]="legacy"
        RideVoiceSelection.setSystemVoice(prefs,"engine","name")
        RideVoiceSelection.removed(prefs,"pack","legacy")
        assertEquals("system" to null,RideVoiceSelection.active(prefs))
        assertNull(values["customVoiceId"])
        assertEquals("recordings",values["voiceUpgradeNotice"])
        assertEquals("system" to null,RideVoiceSelection.active(prefs))
        assertEquals("name",values["voiceName"])
    }
}
