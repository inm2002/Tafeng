# Android 模拟器专项测试

只在空闲 Android 官方模拟器上使用。地图测试最低支持 Android 10，数据库测试最低支持 Android 8.0，两者的目标限定为调试签名与测试包一致的 `cn.roadmeter.preview`。独立 GPS 监听最低支持 Android 13，只对自身运行 Instrumentation。开始和结束 Instrumentation 均可能关闭目标进程，切勿在已有骑行中启动，也不要和其他用例共用同一模拟器。

## 构建与运行

在项目根目录使用 PowerShell。设置 ANDROID_HOME 和 JAVA_HOME，SDK 需有平台 35 和 build-tools 35.0.0，JDK 使用 17。构建脚本只读取现有调试签名，测试 APK 生成到 build/android-qa。替换序列号为本次专用模拟器，先核对名称和当前没有未完成的骑行。

```powershell
.\gradlew.bat :app:assemblePreview :app:testPreviewUnitTest
& '.\tools\android-qa\Build-Probes.ps1'
$serial = 'emulator-5554'
$adb = Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe'
& $adb -s $serial emu avd name
& $adb -s $serial install -r '.\app\build\outputs\apk\preview\app-preview.apk'
```

## 路书打开、分享与导航参数

在空闲的专用模拟器上执行，启动测试会重启内测应用进程。

```powershell
& $adb -s $serial install -r -t '.\build\android-qa\Tafeng-Preview-Intent.apk'
& $adb -s $serial shell am instrument -w -r cn.roadmeter.preview.intent/.IntentProbe
```

检查 `verdict=PASS`、`checks_passed` 和 `INSTRUMENTATION_CODE: -1`。探针使用合成 URI，核对系统匹配 GPX 类型与文件后缀的结果、单文件分享参数、导航经纬度顺序和品牌指引分支。探针不读取路书文件、不拉起外部地图、不访问网络。厂商后台限制、真实文件授权和地图端的路线结果另行验证。

## 长骑数据写入与恢复

```powershell
& $adb -s $serial install -r -t '.\build\android-qa\Tafeng-Preview-Soak.apk'
& $adb -s $serial shell am instrument -w -r cn.roadmeter.preview.soak/.LongRideProbe
```

测试使用带随机目录名的临时 SQLite 数据库，并在结束时清理。按 1 秒一条写入 32,400 个样本，覆盖暂停、恢复、分圈、历史读取、轨迹分页与 FIT 导出。检查 `verdict=PASS`、`scratch_db_removed=true` 和 `INSTRUMENTATION_CODE: -1`。`wall_ms` 是加速测试的实耗毫秒数。连续运行时的内存、后台存活和耗电需单独测试。

## 路口转向与读数核对

[HeadingLab 回放说明](headinglab/README.md) 提供独立的航向、速度、定位精度及停发回放工具，限定专用 Android 13 模拟器。它不打包到正式应用。预览版保存后，用 Python 3.10 以上版本核对已经完成 WAL 检查点的测试数据库副本。

```powershell
python -B .\tools\android-qa\accuracy_check.py .\saved.sqlite .\reference.csv --offset-ms 0
```

HeadingLab 的参考表已经使用设备时钟。若使用主机计时的外部注入脚本，传入设备与主机时钟的毫秒差。分别检查 `withheld_windows` 里的失联里程和 `distance` 中连续有效段的距离。主动注入的低精度漂移会污染参考折线的长度，不能把这条折线用作实际路程。标称匀速回放也可用 `--constant-kph 20` 代替参考文件。

## 独立 GPS 对照

仅用于没有私人数据的专用 Android Studio 测试机（`ranchu`）和合成轨迹。先在预览版开启详细诊断与定位。监听 APK 无网络权限，只将原始位置写入自己的私有文件，每次启动覆盖上次记录。两个被动监听分别请求 0 和 500 ms 最小间隔，实际间隔由系统决定。应用需自行请求 GPS。

```powershell
$watch = 'cn.roadmeter.preview.gpswatch'
& $adb -s $serial install -r -t '.\build\android-qa\Tafeng-Preview-GpsWatch.apk'
foreach ($permission in 'COARSE_LOCATION','FINE_LOCATION','BACKGROUND_LOCATION') {
    & $adb -s $serial shell pm grant $watch "android.permission.ACCESS_$permission"
}
& $adb -s $serial shell am instrument -w -r -e seconds 240 "$watch/.Passive"
```

监听默认 180 秒，可设 10 至 8100 秒。看到 `start=true` 后，在另一终端沿用相同的 `$adb`、`$serial` 和 `$watch`。用 `& $adb -s $serial emu geo fix 120.118609 30.240612 35 11 0` 设置合成起点，在预览版新建骑行，再执行下方直行示例。每次用新目录，所有测试数据仅保留在本机。

<details>
<summary>以 2 Hz 匀速直行两分钟并记录参考坐标与校时信息</summary>

```powershell
$case = (New-Item -ItemType Directory -Path ".\build\gps-$([guid]::NewGuid())").FullName
function Write-GpsSync($label) {
    $before = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
    $device = (& $adb -s $serial shell date +%s%3N).Trim()
    "$label $before $device $([DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds())" | Add-Content "$case\clocks.txt" -Encoding ascii
}
'host_ms,lat,lon,kph,alt,sent' | Set-Content "$case\reference.csv" -Encoding ascii
Write-GpsSync clocks
$timer = [Diagnostics.Stopwatch]::StartNew()
foreach ($i in 0..240) {
    Start-Sleep -Milliseconds ([Math]::Max(0L, 500L * $i - $timer.ElapsedMilliseconds))
    $lat = (30.240612 + 2.5 * $i / 110852).ToString('F7',[Globalization.CultureInfo]::InvariantCulture)
    $ms = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
    $reply = & $adb -s $serial emu geo fix 120.118609 $lat 35 11 9.72
    if ($LASTEXITCODE -or !($reply -match '^OK')) { throw 'GPS injection failed' }
    "$ms,$lat,120.118609,18,35,1" | Add-Content "$case\reference.csv" -Encoding ascii
}
Write-GpsSync clocks_end
```

</details>

等待约 3 秒，暂停并保存。停止监听，待首个终端返回 `INSTRUMENTATION_CODE: -1` 后再读取。已自动超时可跳过停止命令。导出后卸载监听包，清除其定位授权和私有文件。

```powershell
& $adb -s $serial shell run-as $watch touch files/stop
# 等待首个终端完成
& $adb -s $serial exec-out run-as $watch cat files/trace.csv | Set-Content "$case\trace.csv" -Encoding ascii
& $adb -s $serial uninstall $watch
```

从测试机预览包导出对应的详细诊断 JSON 行（合并 `files/diagnostics/diagnostics-*.jsonl` 为 `events.jsonl`）和已合并 WAL 的 `databases/rides.sqlite` 副本（命名为 `saved.sqlite`）到同一目录。关掉详细诊断。禁止使用原库运行核验、上传坐标或提交采集目录。多条骑行用 `--ride` 指定 ID。

```powershell
python -B .\tools\android-qa\probecheck.py $case
# 可选，生成本机 probecheck.json 和逐秒 probecheck.csv，不覆盖已有报告
python -B .\tools\android-qa\probecheck.py --write $case
```

离线脚本只用 Python 3.10+ 标准库，默认仅输出统计。适用于 beta16/17 单段、匀速、不折返的直行对照，参考点间隔须大于 1 米。核对 `errors`、`active.passive_vs_app`、`phases.moving` 和 `saved_map`。完整运动窗口排除首尾跨界和校时误差，取样延迟表示测量到样本生成的时间。系统监听和应用回调按设备单调时钟精确配对，主机指令时延为估计值。零核验错误表示数据相互一致，仍需单独看运动期空窗。测试结束后移除本机测试副本或销毁专用 AVD。

### 长途折返与信号中断

长途对照可关闭预览版的详细诊断，仍在专用测试机上使用上述独立监听包。保留单次连续录制、结束才暂停的测试样本。选择同一骑行的 `saved.sqlite` 副本、`trace.csv`、`reference.csv` 和由 `accuracy_check.py` 生成的 UTF-8 `accuracy.json`，放进同一个采集目录。参考表应含停发时段的行和实际发送标志，时间需经主机与设备校准。也支持用测试数据包内的相对时间 `samples.csv` 复验，此时不能独立检查原数据库。

```powershell
python -B .\tools\android-qa\watchlong.py $case
# 在新目录生成 watchwindows.csv 和 watchaudit.json，已有同名报告时停止
python -B .\tools\android-qa\watchlong.py --write $case
```

脚本按相同位置的原始时间戳对齐单调时钟，再检查已存点是否唯一匹配。连续运动窗口要求该秒及前后 50 毫秒内都持续发送且速度高于 3.6 km/h。应同时检查 `sources`、`phases.moving.missing_breakdown` 和 `withheld`。这 50 毫秒仅用于区分靠近边界的情况。旁路先收到的点也可能在应用下一次计时后才送达。脚本无法判定应用回调的真实顺序，具体筛选仍需用短测核对诊断事件。

## 骑行中地图渲染进程退出

```powershell
& $adb -s $serial install -r -t '.\build\android-qa\Tafeng-Preview-Renderer.apk'
& $adb -s $serial shell am instrument -w -r -e holdSec 180 cn.roadmeter.preview.renderer/.RendererProbe
```

最后一条命令会等待测试完成，请在模拟器界面或另一个控制台中完成骑行操作。测试程序自行启动 MainActivity，不需要再次启动应用。另一个终端可按 `TafengRendererQA` 过滤 logcat 查看事件。

### 操作与验收

1. 在 `ACTIVITY_READY` 后 180 秒内启动一次新骑行，持续模拟 GPS 移动并切至地图。保持主窗口焦点，避免旋转和打开其他窗口。检测只接受当前 Activity 中唯一可见、已加载的实时地图 WebView。
2. `MAP_READY` 后等待 5 秒。第一次应出现 `TERMINATED_1 accepted=true` 和 `DETACHED_1`。若系统将退出标为回收，应自动出现 `FRESH_MAP_1`，如果判为崩溃，记录手动重载界面并点击「重新加载地图」。记录是否曾点击。
3. 新地图稳定 5 秒后，观察 `TERMINATED_2 accepted=true` 和 `DETACHED_2`。保留重载按钮截图，确认不会自动重复重建，点击「重新加载地图」。每次退出后最多等待 120 秒。
4. 观察 `FRESH_MAP_2` 和 `RELOADED`。核对同一应用进程、同一 rideId、计时连续、路线与定位可见，确认有后续数据。看到 `SAVE_WINDOW` 后再暂停并完成保存。默认保留 180 秒，检测到本次骑行回到 idle 后提前等待 10 秒结束。
5. 最终输出应包含 `PASS emitted=2 detached=2 reloaded=true` 和 `INSTRUMENTATION_CODE: -1`。重新打开历史页核验保存条目、轨迹及采样数据，排查日志里的宿主进程崩溃或 ANR。

测试程序只调用指定窗口实时地图的 `WebViewRenderProcess.terminate()`。Android 可能让多个同应用 WebView 共用渲染进程，因此只使用空闲测试环境。程序通过标准只读接口观察 Engine 的骑行状态。PASS 只表示两次退出均被接受、两次视图解绑及新地图页面加载、记录身份和计时检查通过。地图内容是否正确、第二次是否按要求等待操作、保存后数据是否完整需要通过截图与历史数据独立确认。主动退出渲染进程不能覆盖真实系统低内存行为或整机压力。
