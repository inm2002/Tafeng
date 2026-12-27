package cn.roadmeter

import java.text.Normalizer
import java.util.Locale

internal enum class SettingsGroup(val label:String) {
    Rider("个人资料"), Ride("骑行与显示"), Sound("声音与提醒"), Routes("路线与环境"), App("应用与支持")
}

/** Search and the unfiltered list share a single ordered set of destinations. */
internal enum class SettingItem(val group:SettingsGroup, val label:String, val icon:RoadIcon, aliases:String) {
    Profile(SettingsGroup.Rider,"骑手与车辆",RoadIcon.Speed,"资料 体重 车重 装备 骑姿 风阻 滚阻 传动效率 功率估算 cda crr"),
    Layout(SettingsGroup.Ride,"码表布局",RoadIcon.Layers,"四格 六格 大字 紧凑 指标 开骑默认页 总览 训练 爬坡 地图"),
    Pause(SettingsGroup.Ride,"自动暂停",RoadIcon.Pause,"停车 停表 红灯 暂停 继续"),
    Screen(SettingsGroup.Ride,"屏幕常亮",RoadIcon.Sun,"亮屏 不熄屏 锁屏 保持亮屏"),
    Theme(SettingsGroup.Ride,"显示主题",RoadIcon.Settings,"外观 屏幕 跟随系统 日间 夜间 浅色 深色 暗色 黑暗模式"),
    Ftp(SettingsGroup.Ride,"功能阈值功率",RoadIcon.Power,"FTP 阈值功率 功率分区 功率区间 训练 20分钟 20 分钟测试 功率体重比 W/kg"),
    Voice(SettingsGroup.Sound,"语音播报",RoadIcon.Speaker,"里程 距离 播报间隔 骑行时长 踏频 提醒 目标区间 断开 赛段 导航 转弯 清单 试听 语速 音高"),
    Library(SettingsGroup.Sound,"声音库",RoadIcon.Microphone,"系统声音 语音包 导入 导出 录音 声线 语速 音高 试听 TTS tfvoice"),
    Focus(SettingsGroup.Sound,"骑行免打扰",RoadIcon.Lock,"勿扰 消息 通知 来电 应用 预览 摘要 专注"),
    Courses(SettingsGroup.Routes,"路线库",RoadIcon.Route,"路书 赛段 导入 导出 GPX 路线规划 地图绘制 分类 反向 返程 沿途补给 补给与途经点 下一站 个人最佳 历次成绩 对比"),
    Maps(SettingsGroup.Routes,"离线地图",RoadIcon.Download,"高程 海拔 地形 下载 城市 地区 区县 地名 底图 清晰度 在线优先 离线优先 地图使用方式"),
    Navigation(SettingsGroup.Routes,"导航与赛段弹窗",RoadIcon.TurnRight,"转弯 偏航 路口 提示 提醒"),
    Weather(SettingsGroup.Routes,"天气数据源",RoadIcon.Cloud,"骑行天气 风速 温度 和风天气 配额 刷新 Open-Meteo openmeteo"),
    Capabilities(SettingsGroup.App,"手机能力与权限",RoadIcon.Location,"蓝牙 BLE 设备 传感器 GPS 卫星 定位 气压计 处理器 CPU 锁屏骑行 熄屏骑行 后台运行 后台活动 省电模式 省电策略 电池优化 后台耗电管理 应用启动管理 锁屏后轨迹中断 锁屏断轨 熄屏断轨 骑行通知"),
    Battery(SettingsGroup.App,"电量分析",RoadIcon.Battery,"手机耗电 电池 续航 用电"),
    Backup(SettingsGroup.App,"备份与恢复",RoadIcon.Swap,"数据 换机 迁移 本机 还原 tfbackup"),
    Feedback(SettingsGroup.App,"问题与反馈",RoadIcon.Diagnostics,"调试 诊断 日志 导出 崩溃 示例活动"),
    About(SettingsGroup.App,"关于踏风",RoadIcon.Info,"版本 检查更新 开源 项目仓库 GitHub");

    private val index = normalizeSearchText("$label $aliases")
    fun matches(words:List<String>)=words.all {it in index}
}

private fun normalizeSearchText(text:String) =
    Normalizer.normalize(text,Normalizer.Form.NFKC).lowercase(Locale.ROOT).trim()

private val searchSpaces=Regex("\\s+")
internal fun matchingSettings(query:String):List<SettingItem> {
    val words=normalizeSearchText(query).split(searchSpaces).filter(String::isNotEmpty)
    return if(words.isEmpty()) SettingItem.entries else SettingItem.entries.filter {it.matches(words)}
}
