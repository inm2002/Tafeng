package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class VoiceSettingsModelTest {
    private fun voice(name:String,locale:String="zh-CN",network:Boolean=false,installed:Boolean=true,
        quality:Int=300,latency:Int=300)=VoiceChoice(name,locale,network,installed,quality,latency)

    @Test fun automaticChoiceNeverSilentlyUsesNetworkOrUninstalledVoice() {
        val choices=listOf(voice("cloud",network=true,quality=500),voice("download",installed=false),voice("local",quality=100))
        assertEquals("local",chooseChineseVoice(choices,"engine",VoicePreferences())?.name)
        assertNull(chooseChineseVoice(choices.take(2),"engine",VoicePreferences()))
    }
    @Test fun explicitlyChosenNetworkVoiceIsAllowedForItsOwnEngine() {
        val choices=listOf(voice("cloud",network=true),voice("local"))
        assertEquals("cloud",chooseChineseVoice(choices,"engine",VoicePreferences("engine","cloud"))?.name)
        assertEquals("local",chooseChineseVoice(choices,"different",VoicePreferences("engine","cloud"))?.name)
    }
    @Test fun RemovedOrMissingVoiceFallsBackToInstalledOfflineChinese() {
        val choices=listOf(voice("deleted",installed=false),voice("offline"),voice("english","en-US",quality=9999))
        assertEquals("offline",chooseChineseVoice(choices,"engine",VoicePreferences("engine","deleted"))?.name)
        assertEquals("offline",chooseChineseVoice(choices,"engine",VoicePreferences("engine","absent"))?.name)
    }
    @Test fun automaticChoicePrefersMainlandAndThenQualityAndLatency() {
        val choices=listOf(voice("taiwan","zh-TW",quality=500),voice("slow",quality=300,latency=500),
            voice("fast",quality=300,latency=100),voice("low",quality=100))
        assertEquals("fast",chooseChineseVoice(choices,"engine",VoicePreferences())?.name)
    }
    @Test fun localeFilteringDoesNotMistakeCountryForLanguage() {
        val choices=listOf(voice("zh"),voice("mandarin","cmn-CN"),voice("cantonese","yue-HK"),
            voice("englishInChina","en-CN"),voice("japanese","ja-JP"))
        assertEquals(setOf("zh","mandarin","cantonese"),sortedChineseVoices(choices).map { it.name }.toSet())
    }
    @Test fun labelsRemainStableWhenEngineEnumerationChanges() {
        val a=voice("a");val b=voice("b")
        assertEquals(voiceDisplayName(a,listOf(a,b)),voiceDisplayName(a,listOf(b,a)))
        assertEquals("普通话 · 声线 1",voiceDisplayName(a,listOf(b,a)))
        assertEquals("粤语",voiceDisplayName(voice("hk","yue-HK"),listOf(voice("hk","yue-HK"))))
    }
    @Test fun invalidSettingsNeverReachSpeechEngine() {
        val invalid=VoicePreferences(rate=Float.NaN,pitch=Float.POSITIVE_INFINITY).bounded()
        assertEquals(1f,invalid.rate,0f);assertEquals(1f,invalid.pitch,0f)
        val extreme=VoicePreferences(rate=20f,pitch=-2f).bounded()
        assertEquals(1.2f,extreme.rate,0f);assertEquals(.85f,extreme.pitch,0f)
    }
    @Test fun cancelledAndSupersededRequestsCannotStartSpeakingLater() {
        val gate=VoiceRequestGate();val initial=gate.next()
        gate.cancel();assertFalse(gate.current(initial))
        val next=gate.next();assertTrue(gate.current(next));assertFalse(gate.current(initial))
        val final=gate.next();assertFalse(gate.current(next));assertTrue(gate.current(final))
    }
}
