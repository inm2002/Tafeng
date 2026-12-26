# HeadingLab 专用模拟器定位回放

独立包 `cn.roadmeter.preview.headinglab` 的 Instrumentation 仅针对自身。它通过 Android 的 GPS 测试接口发送定位，预览版按正常定位回调接收。整个 AVD 的 GPS 会在回放期间改用测试源，因此只在独占的 `Tafeng_API33` 模拟器上用。避免同时运行其他定位测试或真实行程。不要关闭系统定位。

## 离线构建

在项目根目录打开 PowerShell。将 ANDROID_HOME 和 JAVA_HOME 指向本机 SDK 和 JDK，确保 Python 3.10 以上版本及 adb 在当前终端可用。只用已安装的 JDK 17、Android SDK 35、build-tools 35.0.0 和本机调试签名。

```powershell
Set-Location -LiteralPath '.\tools\android-qa\headinglab'
& '.\Build-Heading.ps1'
$python = 'python'
```

脚本生成 `HeadingLab.apk`，无需构建预览版。若 SDK、JDK 或调试密钥迁移，请给构建脚本指定 `-AndroidSdk`、`-Jdk` 和 `-KeyStore`。

## 运行

先在模拟器上把内测版停在准备出发页。设置足够的静止预热和末尾停留时间。在独立终端中执行以下两条命令中的一条。

```powershell
& $python -B .\run_heading.py demo --lead-sec 25 --tail-sec 15
& $python -B .\run_heading.py run '.\route.csv' --lead-sec 25 --tail-sec 15
```

默认 ADB 为 `adb`，序列号为 `emulator-5584`。如模拟器端口改变，在子命令前加 `--serial emulator-xxxx`，ADB 路径可用 `--adb` 调整。启动器会核验 AVD 名、API 和当前用户，安装测试包并在启动回放前写入其私有 `files/route.csv`，逐字节回读核对。它只修改测试包的 `MOCK_LOCATION` app-op，退出时恢复原模式，不碰骑行应用的权限和数据。

回放进程保持在前台终端，屏幕操作由另一个终端或人工完成。看到预览版定位到起始点后，在预热期间开始骑行。末尾静止期间暂停或结束骑行，避免切回系统原位置后多出一段。可在另一个终端用 `& 'adb' -s emulator-5584 logcat -s TafengHeading:I` 查看 READY、route、tail 及进度。输出目录下的 `instrument.log` 也可查看。

内置示例共 171 行，0 至 85 秒，启动后加速到 18 km/h，20 至 30 秒从北向东转弯，45 至 55 秒从东向北转弯，75 秒停稳。位置按方向及速度积分。只需输出示例 CSV 时运行 `& $python -B .\run_heading.py example`，此命令不访问设备。若需保存 CSV，PowerShell 5.1 请使用 `| Set-Content -Encoding Ascii -LiteralPath .\route.csv`。

## 输入契约

UTF-8 或 ASCII，逗号分隔，第一行名称及顺序固定，数值使用小数点，不带引号或空列。

```csv
sec,lat,lon,kph,bearing,alt,hacc,vacc,sacc,bacc,sent
0,30.240612,120.118609,0,0,43,3,4,0.25,2,1
0.5,30.24061313,120.118609,1.8,0,43,3,4,0.25,2,1
1,30.24061651,120.118609,3.6,0,43,3,4,0.25,2,1
```

|字段|含义|
|---|---|
|sec|从 0 起严格每 0.5 秒一行，至少 2 行，最长 24 小时|
|lat、lon|WGS84 十进制度，纬度在 −90 至 90，经度在 −180 至 180|
|kph|0 至 144 km/h，直接除以 3.6 作为米每秒|
|bearing|真北为 0，顺时针，范围 [0,360)，向东为 90|
|alt|椭球高，米，有限数值|
|hacc、vacc|水平和垂直精度，米，取值大于 0 且不超过 1000|
|sacc、bacc|速度精度 0 至 100 m/s，方向精度 0 至 180 度|
|sent|1 发出，0 保持时隙但不发送。0 行仍需填完所有字段|

前后静止各可配置 0 到 600 整秒，使用首末坐标、方向、高度和精度，速度强制为 0。对应首末行须为 `sent=1`。停发期间保留已启用的 GPS 测试源，可用于观察无新定位时的超时。系统定位开关关闭须另测。

## 中止和恢复

在另一个位于此目录的终端中执行。`stop` 只请求回放正常终止，由原启动器完成恢复。若上一次启动器已异常退出，在同一 AVD 上运行 `cleanup`，恢复未清理的测试源和原始 app-op。不要同时运行多个启动器或手动删除 `pending-appop.json`。

```powershell
& 'python' -B '.\run_heading.py' stop
& 'python' -B '.\run_heading.py' cleanup
```

Instrumentation 的 finally 会移除 GPS 测试源。系统断电或进程强杀可能跳过 finally，助手用私有文件 `files/own-provider.pending` 标识待恢复会话。先恢复再卸载测试包。不要在此期间切换 AVD。

## 验收和边界

每次回放有独立的 `runs/<时间及随机编号>/` 输出目录。

* `route.csv` 保存输入，`instrument.log` 包含指令结果、计数、异常和清理状态。完整运行要求 `verdict=PASS`、`provider_removed=true`、`errors=0`、`dropped_late=0`、`INSTRUMENTATION_CODE: -1`。`sent + withheld = planned`，预热及末尾另计 `hold_sent`。
* `injected.csv` 是每时隙的实际调用记录。`wall_ms` 为设备 UTC 毫秒，`elapsed_ns` 为设备单调时钟，`requested` 和 `sent` 分别表示计划发送和已调用成功。`late_us` 是相对单调时钟计划的迟到微秒，`call_us` 是系统调用用时。迟到至少 250 ms 的发送时隙会被跳过并判失败，避免密集补发。正常回放不依赖宿主机每帧 ADB 命令。
* `reference.csv` 在成功后生成，供相邻目录的 `accuracy_check.py` 使用。兼容字段 `host_ms` 在此代表设备 UTC，使用 `--offset-ms 0`。本测试没有十进制节转换，忽略 `rounded_input_error_kph`。参考工具中整数海拔只是近似，精确高程应取 `injected.csv`。不要把带宿主机时间戳的 UI 抽样与此设备时标直接对齐。
* 发送成功只证明系统调用完成，定位可能被接收端限频或过滤。方向、速度、新鲜度、里程和丢点仍需对照预览版诊断、SQLite 与界面。模拟方向不会让手机实体磁力计旋转。
