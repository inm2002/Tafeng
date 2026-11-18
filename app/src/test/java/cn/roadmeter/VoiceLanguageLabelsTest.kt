package cn.roadmeter

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceLanguageLabelsTest {
    @Test fun packageLanguageUsesOutputLocaleAndKeepsRegionalChineseDistinct() {
        assertEquals("中文（中国大陆）",voicePackLanguageName("zh-CN"))
        assertEquals("中文",voicePackLanguageName("zh-CN",includeRegion=false))
        assertEquals("中文（香港）",voicePackLanguageName("zh-HK"))
        assertEquals("粤语（香港）",voicePackLanguageName("yue-HK"))
        assertEquals("日语",voicePackLanguageName("ja"))
        assertEquals("英语",voicePackLanguageName("en"))
        assertEquals("西班牙语",voicePackLanguageName("es"))
        assertEquals("阿拉伯语",voicePackLanguageName("ar"))
    }
}
