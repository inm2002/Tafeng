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
| 地图页和本地底图 | `app/src/main/assets/map/` |
| 模拟外设、电脑语音工具 | `sensor-sim/`、`tools/voicepack/` |

## 提交前检查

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

[踏风首页](../README.md) · [骑行手册](riding.md) · [语音工作室](../tools/voicepack/README.md)
