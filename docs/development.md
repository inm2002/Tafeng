# 本地构建与测试

[返回踏风首页](../README.md)

## 安装调试版

准备 JDK 17 和 Android SDK 35，用 Android Studio 打开仓库根目录，或在根目录用 Gradle Wrapper 构建。

Windows PowerShell

```powershell
.\gradlew.bat :app:assembleDebug
```

macOS 和 Linux

```sh
./gradlew :app:assembleDebug
```

调试包生成在 `app/build/outputs/apk/debug/app-debug.apk`。手机开启 USB 调试后，可以用 `adb install -r app/build/outputs/apk/debug/app-debug.apk` 安装。日常骑行请从[版本发布页](https://github.com/inm2002/Tafeng/releases)获取官方签名 APK。

## 运行检查

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug
```

Windows 上也可以运行 `.\tools\build.ps1`，脚本会查找 JDK 17，依次构建调试包、运行单元测试和 Lint。依赖已缓存时可加 `-Offline`。

蓝牙联调用第二台支持 BLE 广播的 Android 手机。仓库里的 `sensor-sim` 会发送合成功率和心率，便于复现连接、滑行和断连。[双手机测试步骤](../sensor-sim/README.md)

## 构建 release 包

```powershell
.\gradlew.bat :app:assembleRelease
```

默认产物为 `app/build/outputs/apk/release/app-release-unsigned.apk`。本地安装前需自行签名。手机已安装官方版本时，可用发布页提供的签名 APK 直接升级。

## 制作语音包

在 Windows 上从 `tools/voicepack/start-voice-studio.cmd` 启动语音工作室。整理好语句、试听并导出 `.tfvoice` 文件后，在手机的「设置 → 骑行 → 语音播报 → 声音库」导入。[工作室使用说明](../tools/voicepack/使用说明.txt) · [语音包格式](../tools/voicepack/FORMAT.md) · [本地语音引擎配置](../tools/voicepack/index-runtime/README.md)
