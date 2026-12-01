<p align="center"><img src="docs/images/launcher.png" width="96" height="96" alt="踏风应用图标"></p>
<h1 align="center"><strong>踏风</strong></h1>
<p align="center">Android 骑行码表 · 记录路线与训练数据</p>
<p align="center"><a href="https://github.com/inm2002/Tafeng/releases">下载 APK</a> · <a href="docs/riding.md">骑行手册</a> · <a href="tools/voicepack/README.md">语音工作室</a> · <a href="docs/development.md">开发指南</a></p>

踏风把 Android 手机用作骑行码表。只带手机就能记录速度、里程和路线；接上蓝牙功率计或心率设备，还能在骑行中查看功率、踏频和心率。活动保存在手机上，骑完可以回放轨迹、分析训练强度，或导出到其他训练工具。

<p align="center">
  <picture>
    <source media="(max-width: 600px)" srcset="docs/images/ride-mobile.webp" />
    <img src="docs/images/ride-screens.png" width="800" alt="踏风首页、骑行码表与活动日志">
  </picture>
</p>

支持 Android 8.0 及以上。当前文档对应 **1.0.8**。

## 骑行码表与设备

首页集中显示本周骑行、最近活动和传感器状态。出发前转动曲柄或戴好心率带，就能在设备卡上检查是否收到读数。支持电量上报的设备会显示电池图标和剩余电量。

| 功能 | 骑行时怎么用 |
| :--- | :--- |
| 自定义码表 | 选择大字四格或紧凑六格，把常看的指标放在顺手的位置，设置开骑默认页。支持横屏和夜间主题。 |
| 训练与爬坡 | 在训练页查看功率、心率和当前分圈；切到爬坡页，看坡度、海拔和累计爬升。支持气压计的手机可结合气压测高。 |
| 计时与记圈 | 等红灯时自动暂停，起步后恢复计时。也可以手动暂停、记圈，或锁定触控以免误碰。 |
| 语音提醒 | 按设定的里程间隔播报骑行数据。持续踩踏并偏离目标踏频区间时，或功率计、心率设备电量过低时，可听到对应提醒。 |

[码表布局与设备设置](docs/riding.md#调整车把上的码表) · [语音与踏频设置](docs/riding.md#语音与踏频)

## 路书、地图与轨迹回放

出发前可以导入 GPX 路书，在「离线地图」里下载沿途省份。进入山区或隧道后，已下载的底图仍可缩放查看。手机上已有的 Mapsforge 或栅格 MBTiles 地图包也能直接导入。骑行时可查看路书进度，按需开启转弯、偏航和到达提醒。想重骑一条线路，可以从骑行详情存为路书，或导出 GPX 分享。

骑完点「播放轨迹」，地图位置、传感器读数和时间轴会同步变化。拖动时间轴能直接跳到感兴趣的路段，也可以加速浏览全程。遇到暂停，位置点停在最后一次定位处；恢复后，相邻记录段有定位的端点用虚线衔接。

<p align="center">
  <img src="docs/images/ride-replay.gif" width="800" alt="轨迹回放中的地图位置、传感器读数和播放控制">
</p>

[路书导航、地图图层与离线地图](docs/riding.md#地图和路书)

## 骑后分析

骑行日志按月整理活动。点右上角切换月份，可以查看当月总里程、骑行次数和用时，以及每天的里程分布。

<p align="center">
  <img src="docs/images/history-month.webp" width="520" alt="骑行日志的月份选择、月度里程分布和活动列表">
</p>

点选列表中的一条记录，「概览」把路线、骑行计时、速度、爬升和传感器摘要放在一起。总用时包含停车，有效骑行计时扣除暂停，方便区分在外时间和实际骑行时间。

<p align="center">
  <img src="docs/images/history-overview.webp" width="520" alt="活动概览中的里程、计时、速度、功率、心率、踏频与爬升">
</p>

### 六项骑行数据

展开「数据」可分别查看速度、功率、心率、踏频、海拔和坡度。点选曲线能读出当时的数值与里程。滑行时的零读数照常绘制，暂停或传感器缺测则在曲线上留空。

<details>
<summary>查看六种单项曲线</summary>

<p align="center">
  <img src="docs/images/history-speed.webp" align="top" width="392" alt="速度随时间变化的曲线">
  &ensp;
  <img src="docs/images/history-power.webp" align="top" width="392" alt="功率随时间变化的曲线">
</p>

<p align="center">
  <img src="docs/images/history-heart.webp" align="top" width="392" alt="心率曲线与采样均值">
  &ensp;
  <img src="docs/images/history-cadence.webp" align="top" width="392" alt="踏频曲线中的踩踏与滑行">
</p>

<p align="center">
  <img src="docs/images/history-altitude.webp" align="top" width="392" alt="海拔随时间变化的曲线">
  &ensp;
  <img src="docs/images/history-grade.webp" align="top" width="392" alt="坡度随时间变化的曲线">
</p>

</details>

### 曲线对比与训练强度

想看一段上坡如何影响输出，可以在全屏「曲线对比」中叠加坡度、功率和心率。各项指标共用时间轴，移动游标时同步显示读数。放大后可回看起坡时的加力和随后出现的心率变化。

<p align="center">
  <img src="docs/images/ride-curves.png" width="800" alt="全屏曲线对比，同一游标对应不同指标的读数">
</p>

「最佳持续功率」可以按时长找到平均输出最高的连续片段，并直接打开对应路段。也可以按分圈或自选时段分析，查看 FTP 功率区间、心率分布、机械做功与踩踏热量估算。详情还提供沿途天气和手机电量趋势。[骑后分析功能指南](docs/ride-analysis.md)

## 语音包管理

手机声音库可以导入离线语音包、按语言筛选和试听，并选择骑行时使用的声音。打开包的详情可以查看支持的读数和提醒，在「⋯」菜单中可以重命名或删除。图中的「俊达萌」为中文语音包，「yanami」为日语语音包。

<p align="center">
  <img src="docs/images/voice-management.webp" width="800" alt="手机声音库中的「俊达萌」和「yanami」，以及语音包管理菜单">
</p>

Windows 语音工作室可以从参考录音制作语音包，也能直接管理成品。在「我的语音包」里试听实际拼接的骑行播报、按名称或语言查找版本，或将成品导出到手机。旧版本可移入归档。[语音工作室指南](tools/voicepack/README.md)

<p align="center">
  <img src="docs/images/voice-studio-library.webp" width="800" alt="语音工作室成品库，可筛选、试听、整理和导出语音包">
</p>

## 记录与文件

| 功能 | 用途 |
| :--- | :--- |
| FIT 活动导出 | 保存计时、路线和已采集的传感器数据，供其他训练工具读取。 |
| GPX 路书导入与导出 | 跟骑已有路线，或把自己骑过的路线分享给骑友。 |
| 骑手与车辆 | 填写体重、车辆与装备重量，用于估算风阻与坡度功率。 |
| 卫星与天气 | 查看定位精度、卫星方位和信号，出发前查看风向与分时预报。 |
| 手机电量分析 | 对照历次骑行的电量变化、亮屏时间、充电情况和电池温度。 |
| 骑行显示与免打扰 | 设置屏幕常亮、明暗主题、允许来电，以及骑行时要显示的应用消息。 |
| 诊断导出 | 标记问题发生的时刻，选择一条或多条相关活动导出诊断包。需要排查定位时，可主动附带轨迹坐标。 |

GPS 记录、蓝牙采集和已安装的离线地图支持断网使用。天气查询和在线底图需要联网。[导出与问题反馈](docs/riding.md#导出与问题反馈)

## 开发与许可

应用使用 Kotlin、Jetpack Compose 和 SQLite。仓库还包含用于双手机联调的 BLE 测试外设，以及 Windows 本地语音工作室。[本地构建](docs/development.md) · [测试外设](sensor-sim/README.md) · [反馈问题](https://github.com/inm2002/Tafeng/issues)

维护者为 jin inm，项目由 jin inm 与 Codex 共同开发。官方 APK 供个人骑行使用，原创代码、文档和图形保留权利。第三方组件、字体与地图数据遵循各自许可。[项目许可](LICENSE) · [第三方声明](app/src/main/assets/licenses/NOTICE.txt)
