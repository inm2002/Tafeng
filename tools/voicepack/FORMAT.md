# .tfvoice 文件格式

踏风在手机上按读数选择已经录好的 WAV 片段。一份 `.tfvoice` 是 ZIP 文件，根目录包含 UTF-8 的 `manifest.json`，音频放在 `audio/`。参考录音、模型和制作项目单独保存在电脑上。[工作室指南](README.md)

## 清单

| 字段 | 读取方式 |
| --- | --- |
| `format`、`version` | 当前为 `tafeng.voicepack` 和整数 `1`。 |
| `id`、`name`、`locale` | 作品标识、显示名（最多 40 字）及输出语言，如 `zh-CN`、`en-US`、`ja-JP`、`es-ES`、`ar-SA`。修订同一作品时沿用标识。 |
| `revision` | 同一作品的文件修订号，从 1 递增。旧包可以省略此字段。有修订号的包可拒绝较早的更新文件。 |
| `sampleRate`、`channels`、`encoding` | 所有音频均为 24000 Hz、单声道、`pcm_s16le`。 |
| `numberScheme`、`coverage` | 数词规则、最大整数、小数位数和实际支持的指标与事件。 |
| `clips` | 每个片段记录 `id`、`path`、`text`、`frames` 和文件的 SHA-256。路径和索引必须唯一。 |
| `previewClipId`、`previewKind` | 试听片段及类型。工作室从入包片段拼出 `preview.summary`，标记为 `composed`。独立录制的样音标记为 `recorded`。 |
| `rhythm` | 可选。标签后停顿 `labelPauseMs` 为 0–300 ms，指标句间的 `clausePauseMs` 为 0–1200 ms。未声明时分别为 30 和 200 ms。 |
| `author`、`generator`、`licenseNotices` | 记录制作来源、引擎和许可说明，随成品分发。 |

## 从读数找到音频

以心率 146 为例，先查整句 `phrase.heart_rate.146`，然后查完整数值和单位 `value.heart_rate.146`。还可以用 `label.heart_rate`、数值片段及 `unit.bpm` 组合。小数索引把小数点写作下划线，例如 `phrase.distance.12_5`。手机只按精确数值和实际覆盖范围匹配，缺少组成部分时整条播报回退到系统声音。

- **中文**使用 `zh-hierarchical-v1`。`n.0` 至 `n.99` 是完整整数。218 优先使用 `n.218`，也可用 `h.2 + tail.18`；1005 用 `k.1 + n.0 + n.5`。百、千、十位补读分别使用 `h.1…9`、`k.1…9`、`tail.10…19`。小数位用 `decimal.0…9`。格式覆盖非负数、最多 9999 和一位小数。
- **其他语言**使用 `whole-number-v1`，按索引查完整读音，如 `n.218`、`n.12_5`。可用 `lead.<metric>` 录制自带单位的标题。时长可录成 `time.minute.8`、`time.hour.1`、`time.second.4`，保留各语言的数词与量词连读。
- **指标和单位**使用稳定名称。指标为 `distance`、`speed`、`power`、`heart_rate`、`cadence`、`duration`；单位包括 `km`、`kmh`、`watt`、`bpm`、`rpm`、`hour`、`minute`、`second`。

## 骑行事件

清单在 `coverage.events` 中登记事件名，片段索引在事件名前加 `event.`。只登记实际制作的事件。以下是**清单中的字段节选**。

```json
{
  "coverage": {
    "events": ["ride.started", "ride.paused", "ride.resumed", "ride.finished",
               "cadence.low", "cadence.high", "power.battery_low", "heart_rate.battery_low"]
  }
}
```

| 播报时机 | 事件名 |
| --- | --- |
| 开始、暂停、恢复、结束 | `ride.started`、`ride.paused`、`ride.resumed`、`ride.finished` |
| 记圈、传感器断连 | `lap`、`power.disconnected`、`heart_rate.disconnected` |
| 踏频持续低于或高于目标区间 | `cadence.low`、`cadence.high` |
| 功率计、心率设备低电量 | `power.battery_low`、`heart_rate.battery_low` |

### 路书和赛段

| 场景 | 事件名 |
| --- | --- |
| 直行、左转、右转 | `nav.straight`、`nav.left`、`nav.right` |
| 随道路转弯、急转 | `nav.bend_left`、`nav.bend_right`、`nav.sharp_left`、`nav.sharp_right` |
| 岔路靠左或靠右、掉头 | `nav.fork_left`、`nav.fork_right`、`nav.uturn` |
| 进入环岛、驶出环岛、指定出口 | `nav.roundabout`、`nav.exit_roundabout`、`nav.roundabout_1` 至 `nav.roundabout_30` |
| 首次进入路线、偏航、提醒返回、回到路线、到达终点 | `nav.joined`、`nav.offroute`、`nav.further`、`nav.rejoin`、`nav.arrived` |
| 赛段开始、完成、中断 | `segment.start`、`segment.finish`、`segment.interrupted` |

50 米和 100 米如有对应动作的整句（例如 `phrase.nav.right.100`），优先播放整句。其余提前提示可用 `phrase.nav.ahead.<米数>`（10 至 210，每隔 10 米一条），再接方向或出口。临近路口时可独立播放动作。旧包可使用 `event.nav.ahead`、数词和 `event.nav.meters` 拼出距离。包内无法录下任意道路名称，动态路名使用手机上的系统声音。

同一个提前提示按播报语言录制。例如，50 米后右转分别录作「前方五十米，右转」「五十メートル先、右へ」和“In fifty meters, turn right.”。带编号的环岛出口独立录音，以保留序数读音，如日语「二つ目」与英语“second”。

## 拼接与导入

电脑的拼接试听和手机播报读取同一批入包 PCM。渲染器以 10 ms 为窗分析音频，收紧过量首尾静音，保留可用的 15 ms 字头和 20 ms 字尾。按有声段 RMS 向 −18 dBFS 调整，最大增益约 6 dB，峰值限于 −1 dBFS。相邻片段最多 3 ms 平滑衔接，已有留白从停顿预算中扣除。播放过程中不拉伸录音。

导入上限为压缩包 256 MiB、展开内容 256 MiB、清单 2 MiB，最多 6000 条音频，单条最长 30 秒。手机核对条目路径、重复项、WAV 格式、帧数、哈希及清单与音频的一一对应关系。导入后由用户选择启用；同一作品的另一版本需要确认更新。

[工作室指南](README.md) · [运行器与模型](index-runtime/README.md)
