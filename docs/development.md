# 构建与测试

踏风由两个 Android 模块组成。骑行记录、码表和设置都在 `app`；`sensor-sim` 可以把另一台 Android 手机变成功率计和心率设备，供联调使用。

## 运行踏风

准备 JDK 17 和 Android SDK 35，在 Android Studio 打开仓库根目录，选择 `app` 并运行。也可以在 Windows PowerShell 中使用仓库自带的 Gradle Wrapper。

```powershell
.\gradlew.bat :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

macOS 或 Linux 将命令开头的 `.\gradlew.bat` 换成 `./gradlew`。手机最低支持 Android 8.0（API 26）。日常安装与升级使用维护者签名的版本。[下载发布版](https://github.com/inm2002/Tafeng/releases)

## 找到对应实现

| 需要查看 | 位置 |
| --- | --- |
| 轨迹、采样、分圈、活动存储 | `app/src/main/java/cn/roadmeter/Store.kt` |
| 功率和心率报文、曲柄事件 | `Ble.kt`、`BleMeasurements.kt`，与 `Store.kt` 同目录 |
| 轨迹回放、曲线与区间分析 | 同目录下的 `RouteReplay.kt`、`TrainingAnalysis.kt` 和 `UiComparison*.kt` |
| 一级导航、返回路径和底栏 | `MainTabNavigation.kt`、`Ui.kt` |
| 骑行路网规划与共用导航提示 | `BicycleRouting.kt`、`CourseNavigator.kt`、`UiCourses.kt` |
| 离线高程、坡段和海拔剖面 | `TerrainElevationStore.kt`、`TerrainElevation.kt`、`UiCourseTerrain.kt` |
| 地图图层、手势与底图来源切换 | `UiMapLayers.kt`、`RideMap.kt`、`app/src/main/assets/map/map-policy.js` |
| 地区包下载、导入、覆盖范围与重叠区域用图 | `UiOfflineMaps.kt`、`OfflineMaps.kt` |
| 模拟外设、电脑语音工具 | `sensor-sim/`、`tools/voicepack/` |

## 提交前检查

改动图层时，从路线详情切换一次在线样式，再到历史地图和码表核对当前选项。这些入口共用 `MapLayerPicker`。底图切换的浏览器回归在 `app/src/test/js/ride-map.cjs`。验收时可沿同一条路线跨出地图包边界，依次测试在线优先、离线优先、网络中断和恢复。在「沿途离线地图」下载高程后，切换底图仍应能查看同一份海拔剖面。

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :sensor-sim:testDebugUnitTest
```

Windows 也可以运行 `.\tools\build.ps1`，一次生成调试包并运行主应用单元测试、Lint。所有依赖都已缓存时可加 `-Offline`。蓝牙通知、滑行和断连重连适合用两台手机复测。[蓝牙联调步骤](../sensor-sim/README.md)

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
