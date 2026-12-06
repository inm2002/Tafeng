package cn.roadmeter

import android.content.SharedPreferences
import androidx.compose.runtime.*

internal enum class TurnPopup(val title: String) {
    STAGED("分段提醒"), NEAR("仅临近时"), OFF("关闭");

    fun shows(stage: TurnStage) = when (this) {
        STAGED -> true
        NEAR -> stage == TurnStage.APPROACH || stage == TurnStage.IMMINENT
        OFF -> false
    }
}

internal enum class DeviationPopup(val title: String) { PERSISTENT("持续显示"), BRIEF("显示 8 秒"), OFF("关闭") }

internal data class NavigationDisplay(val turns: TurnPopup, val deviation: DeviationPopup, val segment: Boolean) {
    companion object {
        const val turnKey = "navigation.popup.turn"
        const val deviationKey = "navigation.popup.deviation"
        const val segmentKey = "navigation.popup.segment"
        fun read(p: SharedPreferences) = NavigationDisplay(
            TurnPopup.entries.firstOrNull { it.name == p.getString(turnKey, null) } ?: TurnPopup.STAGED,
            DeviationPopup.entries.firstOrNull { it.name == p.getString(deviationKey, null) } ?: DeviationPopup.PERSISTENT,
            p.getBoolean(segmentKey, true))
    }
}

@Composable internal fun rememberNavigationDisplay(prefs: SharedPreferences): NavigationDisplay {
    var settings by remember(prefs) { mutableStateOf(NavigationDisplay.read(prefs)) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key.startsWith("navigation.popup.")) settings = NavigationDisplay.read(prefs)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return settings
}

@Composable internal fun NavigationDisplaySettings(prefs: SharedPreferences) {
    val settings = rememberNavigationDisplay(prefs)
    Panel {
        Section("转弯弹窗")
        Label("分段提醒在距路口约 100 米、50 米和转弯前显示。仅临近时从 50 米开始提醒。")
        Choices(TurnPopup.entries.map { it.title }, settings.turns.ordinal, {
            prefs.edit().putString(NavigationDisplay.turnKey, TurnPopup.entries[it].name).apply()
        })
    }
    Panel {
        Section("偏航弹窗")
        Label("持续显示会保留到重新接入路线。短暂提醒收起后，可在地图查看导航状态。")
        Choices(DeviationPopup.entries.map { it.title }, settings.deviation.ordinal, {
            prefs.edit().putString(NavigationDisplay.deviationKey, DeviationPopup.entries[it].name).apply()
        })
    }
    Panel {
        Toggle("赛段弹窗", "进入赛段和完成赛段时显示提示", settings.segment) {
            prefs.edit().putBoolean(NavigationDisplay.segmentKey, it).apply()
        }
    }
}
