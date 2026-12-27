<p align="center"><img src="docs/images/launcher.png" width="80" height="80" alt="踏风应用图标"></p>
<h1 align="center">踏风</h1>
<p align="center">Android 骑行码表 · 路书导航 · 骑后分析</p>
<p align="center">
  <a href="https://github.com/inm2002/Tafeng/releases/latest"><strong>下载正式版</strong></a> ·
  <a href="docs/riding.md">骑行手册</a> ·
  <a href="docs/ride-analysis.md">数据指南</a> ·
  <a href="https://github.com/inm2002/Tafeng/issues">问题反馈</a>
</p>

只带手机就能记录速度、里程和轨迹。导入骑友分享的 GPX，出发前看沿途爬坡、选好补给点，途中跟着转弯提示走。常骑同一条路？打开历史记录，看看两趟骑行从哪里开始拉开差距。

<p align="center">
  <a href="docs/images/ride-overview.png"><img src="docs/images/ride-overview.png" width="31%" alt="日间总览，当前速度、功率区间和四格读数"></a>
  <a href="docs/images/ride-turn.png"><img src="docs/images/ride-turn.png" width="31%" alt="沿划龙桥路骑行，前方 100 米右转进入东龙路"></a>
  <a href="docs/images/ride-training-night.png"><img src="docs/images/ride-training-night.png" width="31%" alt="夜间训练，3 秒功率、本圈平均功率和心率"></a>
</p>

## 安装与升级

支持 **Android 8.0 及以上**。从 [GitHub Releases](https://github.com/inm2002/Tafeng/releases/latest) 下载正式版，也可以在「设置 → 关于踏风」检查更新。

从官方 1.2.1 升级到 1.3.0 时，先结束并保存骑行，在原手机直接覆盖安装，即可沿用历史记录、路书、赛段和设置。**请勿先卸载或清除数据。** [更新日志](docs/changelog.md) · [升级与数据保留](docs/riding.md#升级与数据保留) · [换机备份与恢复](docs/riding.md#换机备份与恢复)

## 第一次骑行

1. **准备出发**　点首页「准备出发」，允许精确定位。保留「自由骑行」即可出发，也可以点它选择路书。定位就绪后可确认是否已在起点附近。功率计和心率设备按需连接。
2. **开始记录**　定位就绪后点「开始骑行」。如果选「先开始计时」，轨迹会从第一个有效定位点开始记录。
3. **途中操作**　轻点码表或地图空白处，底部会出现「暂停、计圈、锁定、更多」。约 5 秒后自动收起。想在等红灯时停表，可提前在「设置」开启「自动暂停」。
4. **结束保存**　点「暂停 → 保存 → 结束并保存」，直接进入本次骑行详情。以后从「历史」查看记录。

想再骑一次？打开有轨迹的历史记录，点「再骑一次」即可回到准备页，不必另存路书。[锁屏骑行](docs/riding.md#锁屏骑行) · [调整码表](docs/riding.md#调整车把上的码表)

## 路书与成绩

### 比较两趟骑行

**整趟骑行**　打开「历史」里的一趟骑行。踏风在本机找到起终点、方向和轨迹都相近的记录时，骑行概览会出现「同路线对比」。自由骑行也能比，无需提前建路书。

**路书或赛段**　在「历史 → 成绩」搜索名称，或点「设置 → 路线库」里已完成项目旁的图表图标。奖杯标记个人最佳。有两趟完整成绩后，点「对比成绩」即可查看。最近一趟刷新纪录时，会和此前最佳比较。

**读用时差**　按住「同里程用时差」曲线左右滑动，查看两趟首次骑到该里程各用了多久。曲线在中线上方时左侧更快，在下方时右侧更快。点「全程」回到总用时。[如何比较两趟骑行](docs/ride-analysis.md#同路线对比)

<p align="center">
  <a href="docs/images/ride-scores.png"><img src="docs/images/ride-scores.png" width="38%" alt="骑行成绩按已骑赛段和已骑路书分组，可按名称搜索"></a>
  &ensp;
  <a href="docs/images/ride-comparison.png"><img src="docs/images/ride-comparison.png" width="38%" alt="同路线对比，选中 7.90 公里处，本次用时 18 分 05 秒，比此前最佳快 20 秒"></a>
  <br><sub>左图按名称查路书和赛段成绩。右图比较两趟完整骑行，骑到 7.90 公里时，这次比此前最佳快了 20 秒。</sub>
</p>

**路书和赛段成绩怎么算？** 顺向通过起点、沿线骑到终点才算完整一趟。个人最佳按从起点到终点的**总用时**排名，等红灯的时间也算在内。骑行计时会扣除暂停。示例活动和未完成的尝试不参与排名。

<details>
<summary>为什么暂停后轨迹连上了，赛段却没有成绩？</summary>

路书至少要有 60 米连续轨迹才能匹配整条路线的成绩。暂停后在原地附近继续，定位和方向能对上时，生成的路书可以衔接前后轨迹。升级后，能从本机原始记录确认这类暂停的旧路书也会自动衔接。换了位置再出发或缺少足够的定位记录时，仍会保留断点。历史活动的里程和用时保持原值。

赛段计时另有规则。等灯触发自动暂停后，位置和里程连续时可接着完成这一趟。中途手动暂停、折返或离开赛段，已开始的尝试会标为「未完成」。[赛段创建与计时细则](docs/riding.md#在常骑的路上计赛段)

</details>

### 途中折返，或把返程留到下次

- **途中折返**　骑行中点「更多 → 原路返回」，沿本次已骑轨迹折返。确认后会替换当前导航，缺失的路段无法引导。
- **反向骑行**　在「路线库」点路书旁的「⋯ → 另存为反向路书」，为下次出行保存返程路线。原路书保留。
- **分段练习**　在骑行详情点「⋯ → 截取路线」，也可在路书详情点「截取路线」。在地图上选起终点，点「保存选段」，选择「赛段」。
- **约定下一站**　在路书详情点「补给与途经点」，把商店、饮水点或自选集合点设为下一站。跟骑时可从「更多」更换或取消。[设置下一站](docs/riding.md#设置下一站)

返程按已有轨迹引导，请留意单行道和禁行标志。补给点来自离线地名库或 Mapsforge 底图，搜索范围为距路线 250 米内，营业和供水情况以现场为准。

## 路书、地图与轨迹回放

**准备路线**　在文件管理器打开 GPX 或分享到踏风，选「仅保存」或「选为本次路书」。也可以在「路线库 → 新建 → 在地图上绘制」添加途经点，沿可骑行道路规划路线。

**准备离线地图**　打开路书的「沿途离线地图」检查道路和高程覆盖，点「准备离线资料」补齐缺少的地区。常骑一个城市，可以直接到「设置 → 离线地图」搜省份或城市。内置下载源有配套地名库时，会随地区地图一起安装。已有的 Mapsforge 和栅格 MBTiles 文件也可以导入。

**看地图**　在线标准地图和 Mapsforge 离线地图使用同一套地点图标。先看车站、公园等地标，放大后可以找便利店、卫生间和出入口。已下载当地 Mapsforge 地图时，踏风会自动用本机地名补充标准地图。

**跟随导航**　上方看下一步转向和距离，下方看当前路名。标准地图和 Mapsforge 离线地图会尽量让路名避开导航线。拖动或双指缩放可查看前方路线，点「回到当前位置」恢复跟随。偏航后回到原路线，导航会继续提示下一个路口。

**提前看坡**　路书有高程数据时，地图和海拔剖面用相同颜色标出各段爬坡。按住剖面左右滑动可查看预计坡度。接近坡底时，码表会在不影响转向提示的情况下短暂显示坡长和平均坡度。上坡后切到「爬坡」页，查看距坡顶的距离和预计剩余爬升。

<details>
<summary>查看路书的爬坡标记和海拔剖面</summary>

<p align="center">
  <img src="docs/images/course-climbs-overview.webp" width="44%" alt="路书地图和海拔剖面上的爬坡编号">
  <img src="docs/images/course-climb-selected.webp" width="44%" alt="选中剖面上的一点，查看距离、海拔和坡度">
</p>

</details>

<details>
<summary>查看轨迹回放动图</summary>

在骑行详情点「播放轨迹」，拖动时间轴可以同时查看位置和传感器读数。跨暂停段的虚线表示记录之间的衔接。

<p align="center">
  <img src="docs/images/ride-replay.gif" width="800" alt="拖动回放时间轴，地图位置与传感器读数同步变化">
</p>

</details>

[地图图层、离线下载与路书导航](docs/riding.md#地图和路书) · [沿历史轨迹再骑一次](docs/riding.md#沿历史轨迹再骑一次)

## 骑行码表与设备

- **布局和主题**　在「设置 → 码表布局」选择大字四格或紧凑六格，点格子替换指标。可预览横竖屏，把总览、训练、爬坡或地图设为开骑默认页。显示主题支持日间、夜间和跟随系统。
- **功率计和心率带**　在首页点「添加设备」配对。出发前转动曲柄或戴好心率带，在首页检查读数。支持上报电量的设备还会显示剩余电量。
- **语音提醒**　在「设置 → 语音播报」选择转弯、里程、踏频区间或设备提醒。在「声音库」可选系统声音、导入语音包并逐条试听。[语音与踏频设置](docs/riding.md#语音与踏频) · [Windows 语音工作室](tools/voicepack/README.md)

<details>
<summary>在电脑制作语音包，在手机管理和试听</summary>

Windows 语音工作室可以用参考录音制作语音包，试听不同距离、转向和环岛出口的提示。把 `.tfvoice` 文件导入手机的「声音库」，点「播报清单与试听」可逐条检查。已有语音包可从「⋯ → 从文件更新」替换，保留原来的名称和选择。

<p align="center">
  <img src="docs/images/voice-studio-library.webp" width="800" alt="Windows 语音工作室里的成品库、试听和导出选项">
</p>

[在手机上管理语音包](docs/riding.md#在手机上管理语音包)

</details>

### 没有功率计时怎么看输出

在「设置 → 骑手与车辆」填好体重、车重和装备重量。连续取得车速和坡度后，训练页会显示 3 秒和 30 秒功率估算。只靠手机很难分辨踩踏与滑行，估算值适合看趋势。FTP、功率区间和 FIT 文件的功率字段使用功率计实测值。

## 骑后分析

「历史」按月汇总里程、次数和用时。打开一条记录，可以查看全程、分圈和赛段，也可以选一个时段单独分析。想知道哪一段输出最高，可从「最佳持续功率」直接打开对应片段。

想再练今天骑过的坡？在骑行概览点「最长坡」或旁边的段数，回看地图、调整起终点，再存成个人赛段。若途中定位长时间中断，可点「轨迹缺失」回看片段。[查看坡段与轨迹缺口](docs/ride-analysis.md#找坡与检查轨迹)

### 曲线对比与训练强度

在「全程数据 → 曲线对比」里最多叠加四项指标。比如选中坡度、功率和心率，按住曲线拖过坡底和坡顶，就能看出从加力到心率上升隔了多久。暂停或传感器缺测的部分会留空。

<p align="center">
  <img src="docs/images/ride-curves.png" width="800" alt="在同一时间轴上对照多项骑行指标">
</p>

<details>
<summary>查看速度、功率、心率、踏频、海拔和坡度的单项曲线</summary>

<p align="center">
  <img src="docs/images/history-speed.webp" align="top" width="47%" alt="速度曲线">
  <img src="docs/images/history-power.webp" align="top" width="47%" alt="功率曲线">
  <img src="docs/images/history-heart.webp" align="top" width="47%" alt="心率曲线">
  <img src="docs/images/history-cadence.webp" align="top" width="47%" alt="踏频曲线">
  <img src="docs/images/history-altitude.webp" align="top" width="47%" alt="海拔曲线">
  <img src="docs/images/history-grade.webp" align="top" width="47%" alt="坡度曲线">
</p>

</details>

[骑后分析指南](docs/ride-analysis.md) 还介绍 FTP 功率区间、心率分布、机械做功、热量估算、沿途天气和手机耗电。

## 记录、分享与隐私

活动保存在手机上。骑行记录、蓝牙采集和已下载的地图可以断网使用。换手机前，在「设置 → 备份与恢复」创建 `.tfbackup`，再在新手机的空资料库中恢复。**备份未加密，包含精确轨迹和身体数据，请私密保存。** [换机步骤与备份范围](docs/riding.md#换机备份与恢复)

需要与骑友分享路线或导出单次活动时，打开骑行详情右上角的「⋯」。

- **分享路线**　「分享 GPX 路书」默认隐藏起点和终点各 500 米范围内的轨迹，可改为 200 米或 1 公里。发送前请核对预览。
- **导出活动**　「导出骑行 FIT」保留计时、路线和已采集的运动指标。
- **留作路书**　「存为我的路书」保存到路线库，也可以直接导出 GPX 文件。

**隐藏起终点只适用于从历史记录分享 GPX。** 直接导出 GPX、导出 FIT、存为路书或从路线库分享时，都不会自动隐藏这些位置。

<details>
<summary>哪些操作会联网或使用位置？</summary>

- 在线底图按当前显示范围请求图块。打开「优先使用离线地图」后，缺图区域仍会尝试联网。下载地图和高程也需要网络。
- 在线沿路规划会把当前路段的两个端点发给 FOSSGIS。选择用高德导航到起点等位置时，会传递目标点和通用名称。
- 天气查询会把经纬度保留两位小数后发给 Open-Meteo 或已配置的和风天气服务。需要用 Photon 补查地名时也使用近似位置。
- 正式版会联网检查更新。诊断包默认不包含坐标，排查偏航时可自行勾选「包含坐标与所用路线」。分享诊断包前请检查内容。

</details>

遇到问题时，可以在骑行中点「更多 → 标记问题」，骑完到「设置 → 问题与反馈」选择对应记录并导出诊断包。[导出与问题反馈](docs/riding.md#导出与问题反馈) · [提交 Issue](https://github.com/inm2002/Tafeng/issues)

## 开发与许可

踏风使用 Kotlin、Jetpack Compose 和 SQLite。开发环境需要 JDK 17 和 Android SDK 35。建议用 Android Studio 的 `preview` 变体进行调试，可与正式版并存，两者的记录、设置和文件授权相互独立。

[本地构建与测试](docs/development.md) · [Android 模拟器测试](tools/android-qa/README.md) · [蓝牙测试外设](sensor-sim/README.md) · [语音包制作](tools/voicepack/README.md)

维护者为 jin inm，项目由 jin inm 与 Codex 共同开发。官方 APK 供个人骑行使用，原创代码、文档和图形保留权利。第三方组件、字体与地图数据遵循各自许可。[项目许可](LICENSE) · [第三方声明](app/src/main/assets/licenses/NOTICE.txt)

地图服务联系与项目维护事宜可致信 [inm_jin@outlook.com](mailto:inm_jin@outlook.com)。
