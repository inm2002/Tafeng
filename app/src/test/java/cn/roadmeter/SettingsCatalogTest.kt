package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class SettingsCatalogTest {
    @Test fun allEntriesCanBeFoundByTheirTitleAndAreNotDuplicated() {
        assertEquals(SettingItem.entries,matchingSettings("　 "))
        assertEquals(SettingItem.entries.size,SettingItem.entries.map { it.label }.distinct().size)
        for (item in SettingItem.entries) assertTrue(item in matchingSettings(item.label))
    }

    @Test fun riderWordsLeadToTheControlsRatherThanOnlyToAParentCategory() {
        assertEquals(listOf(SettingItem.Ftp),matchingSettings("　ＦｔＰ "))
        assertEquals(listOf(SettingItem.Screen),matchingSettings("常亮"))
        assertEquals(listOf(SettingItem.Focus),matchingSettings("消息　通知"))
        assertEquals(listOf(SettingItem.Library),matchingSettings("语音包"))
        assertEquals(listOf(SettingItem.Courses),matchingSettings("导入 GPX"))
        assertEquals(listOf(SettingItem.Weather),matchingSettings("open-METEO"))
        assertEquals(listOf(SettingItem.Maps),matchingSettings("离线 优先"))
        assertEquals(listOf(SettingItem.Voice),matchingSettings("踏频"))
        assertEquals(listOf(SettingItem.Capabilities),matchingSettings("gps"))
    }

    @Test fun noAccidentalSubstringAcrossAliasesOrDifferentDestinations() {
        assertTrue(matchingSettings("FTP 语音包").isEmpty())
        assertTrue(matchingSettings("不存在的功能").isEmpty())
        assertTrue(matchingSettings("风阻").contains(SettingItem.Profile))
    }
}
