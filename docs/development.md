# 构建与测试

踏风由两个 Android 模块组成。骑行记录、码表和设置都在 `app`；`sensor-sim` 可以把另一台 Android 手机变成功率计和心率设备，供联调使用。

## 运行踏风

准备 JDK 17 和 Android SDK 35，在 Android Studio 打开仓库根目录，选择 `app` 并运行。也可以在 Windows PowerShell 中使用仓库自带的 Gradle Wrapper。

```powershell
.\gradlew.bat :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

macOS 或 Linux 将命令开头的 `.\gradlew.bat` 换成 `./gradlew`。手机最低支持 Android 8.0（API 26）。日常安装与升级使用维护者签名的版本。[下载发布版](https://github.com/inm2002/Tafeng/releases)

### 并行安装内测版

选用 Android Studio 的 `preview` 构建变体，或在 PowerShell 运行以下命令。连接多台设备时用 `adb -s 设备序列号` 指定测试设备。

```powershell
.\gradlew.bat :app:assemblePreview
adb install -r app/build/outputs/apk/preview/app-preview.apk
```

「踏风 · 内测」使用独立包名 `cn.roadmeter.preview` 和本机调试签名。它可以和正式版并存，数据库、设置和文件授权分别保存。内测版不自动检查正式版，手动检查时可以查看发布页。测试记录不会自动迁移到正式版。

[模拟器专项测试](../tools/android-qa/README.md) 可在内测包上重复验证长骑记录、FIT 导出和地图渲染进程退出后的恢复。

## 找到对应实现

| 需要查看 | 位置 |
| --- | --- |
| 骑行生命周期、实时读数 | `app/src/main/java/cn/roadmeter/Engine.kt`、同目录的 `Live.kt` |
| 电量采样会话、增量统计与续航 | `RideBattery.kt`、`BatteryUsage.kt` |
| 骑行天气刷新、来源切换和配额 | `RideWeather.kt`、`WeatherRepository.kt`、`WeatherProviderSettings.kt` |
| 免打扰规则、码表可见性与系统设置入口 | `RideFocus.kt`、`RideFocusSession.kt`、`MainActivity.kt`。旧版规则仍引用 `RideFocusConditionService.kt` |
| GPS 信号、运动观测与每秒采样 | `GpsSignal.kt`、`RideLocation.kt`、`RecordingTimeline.kt`、`RideSampling.kt` |
| 写入顺序、检查点和数据库事务 | `RecordingWrites.kt`、`Store.kt`、`RideSegments.kt` |
| 码表读数、导航提示和结束确认 | `DashboardLayout.kt`、`DashboardGuidance.kt`、`RideEndAction.kt`、`UiRide.kt` |
| 传感器配对、授权恢复与报文 | `MainTabNavigation.kt`、`UiSensorSetup.kt`、`Ble.kt`、`BleMeasurements.kt` |
| 轨迹回放、曲线与区间分析 | 同目录下的 `RouteReplay.kt`、`TrainingAnalysis.kt` 和 `UiComparison*.kt` |
| 一级导航、返回路径和底栏 | `MainTabNavigation.kt`、`Ui.kt` |
| 骑行路网规划、外部导航交接 | `BicycleRouting.kt`、`CourseNavigation.kt` |
| 路线几何、里程查找、沿途搜索 | `CourseGeometry.kt` |
| 跟骑进度、偏航、回线与到达 | `CourseNavigator.kt` |
| 路书提示定位、转向推断与指令识别 | `CourseCues.kt`、`CourseManeuver.kt` |
| 赛段匹配与计时门判定 | `SegmentMatcher.kt` |
| GPX 文件操作、分享预览和隐私裁切 | `CourseFileActions.kt`、`UiRouteShare.kt`、`SharedRoute.kt` |
| 离线高程、坡段和海拔剖面 | `TerrainElevationStore.kt`、`TerrainElevation.kt`、`UiCourseTerrain.kt` |
| 地图图层、手势与底图来源切换 | `UiMapLayers.kt`、`RideMap.kt`、`app/src/main/assets/map/map-policy.js` |
| 地图首次加载、前后台状态同步与资源请求 | `MapRenderBridge.kt`、`RideMapResources.kt`、`app/src/main/assets/map/ride.js` |
| 地区包下载、导入、覆盖范围与重叠区域用图 | `UiOfflineMaps.kt`、`OfflineMaps.kt`、`MbtilesArchive.kt` |
| 地图与地名库的暂存、容量与完整性检查 | `MapArchiveInstall.kt`、`RegionLandmarks.kt` |
| 模拟外设、电脑语音工具 | `sensor-sim/`、`tools/voicepack/` |

## 提交前检查

改动骑行写入时，检查三个约束。

1. 界面可以重复显示仍有效的读数，同一测量时间戳只能记录一次。卫星开关已开与已有可导航的位置是两种状态。
2. 暂停、计圈和结束与采样共用串行写入队列。当前操作提交前不接受第二个操作，失败后从最后一个已提交的检查点恢复。赛段结果与对应记录共用事务。
3. 在预览包跑一趟计圈、暂停、恢复、锁屏和保存。暂停期间活动时间与里程应保持不变。保存后检查分圈里程之和、开始与停止事件的时间差之和及历史详情。加速数据库测试只覆盖存储和回读。见[模拟器检查](../tools/android-qa/README.md)。

改动图层时，从路线详情切换一次在线样式，再到历史地图和码表核对当前选项。这些入口共用 `MapLayerPicker`。底图切换的浏览器回归在 `app/src/test/js/ride-map.cjs`。验收时可沿同一条路线跨出地图包边界，依次测试在线优先、离线优先、网络中断和恢复。在「沿途离线地图」下载高程后，切换底图仍应能查看同一份海拔剖面。

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :sensor-sim:testDebugUnitTest
```

Windows 也可以运行 `.\tools\build.ps1`，一次生成调试包并运行主应用单元测试、Lint。所有依赖都已缓存时可加 `-Offline`。蓝牙通知、滑行和断连重连适合用两台手机复测。[蓝牙联调步骤](../sensor-sim/README.md)

同时编译 Preview、Debug、Release 时，如果遇到 Gradle 提示垃圾回收过于频繁，可在内存充足的机器上限制为两个工作线程，并临时给这次构建分配 4 GB 堆上限。命令结束后会释放构建进程，不更改全局设置。

```powershell
.\tools\build.ps1 -Tasks '--no-daemon','--max-workers=2','-Dorg.gradle.jvmargs=-Xmx4096m -Dfile.encoding=UTF-8',':app:assemblePreview',':app:lintDebug',':app:testDebugUnitTest',':sensor-sim:testDebugUnitTest',':app:assembleRelease'
```

改动语音工作室后，从仓库根目录运行 Python 测试。制作模型与语音包的准备步骤在工作室指南中单独列出。

```powershell
py -3.11 -m unittest discover -s tools/voicepack -p "test_*.py"
```

## Release 构建

```powershell
.\gradlew.bat :app:assembleRelease
```

默认产物为 `app/build/outputs/apk/release/app-release-unsigned.apk`。自行分发需要签名。覆盖安装还需要与手机上已有版本的签名一致。

沿路绘制使用 FOSSGIS 的公共骑行路由服务。公开分发时，项目网站及应用商店条目需要给出可联系的维护邮箱。规模或用途改变时应重新核对服务条款。[路由服务使用条件](https://github.com/fossgis/fossgis-webseite/blob/master/content/arbeitsgruppen/osm-server/nutzungsbedingungen.md#general-rules)

[踏风首页](../README.md) · [骑行手册](riding.md) · [语音工作室](../tools/voicepack/README.md)
