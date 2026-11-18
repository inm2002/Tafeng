# 踏风语音包 v1（实现契约，2026-11-18）

文件扩展名 `.tfvoice`，实际为 UTF-8 ZIP。只含 manifest.json、audio/ 下已索引 WAV；不包含模型、脚本或参考录音。

`locale` 必填，使用输出语言 BCP-47 标签（zh-CN/en-US/ja-JP/es-ES/ar-SA等），不是参考录音语言。名称统一最多40字。
`numberScheme` 中文为`zh-hierarchical-v1`；其它语言为`whole-number-v1`，只用完整`n.218`、`n.12_5`或value.metric索引，不拼中文百千补零；不存在的值整句回退。
`previewKind` 为`composed`时是实际索引拼接样音；`recorded`是独立完整样音，UI必须区分。制作工具输出composed。

```json
{
  "format":"tafeng.voicepack", "version":1,
  "id":"cycling-zh-demo", "name":"中文骑行播报", "locale":"zh-CN",
  "description":"电脑制作的中文骑行语音包", "author":"本地制作",
  "createdAt":"2026-11-18T00:00:00Z",
  "generator":{"engine":"IndexTTS-2.5","revision":"...","referenceSha256":"..."},
  "sampleRate":24000, "channels":1, "encoding":"pcm_s16le",
  "coverage":{"numberMax":9999,"decimalPlaces":1,"metrics":["distance","speed","power","heart_rate","cadence","duration"],"events":["ride.started","ride.paused","ride.resumed","ride.finished"]},
  "previewClipId":"preview.summary",
  "clips":[{"id":"n.0","path":"audio/n_0.wav","text":"零","frames":24000,"sha256":"64 hex chars"}]
}
```

数值索引：`n.0` 到 `n.99` 为完整数值。可添加 `n.100`..`n.9999` 的整段录音，优先使用完整值。
通用补全：`h.1`..`h.9`=一百..九百，`k.1`..`k.9`=一千..九千；`tail.10`..`tail.19`=一十..一十九（百/千位后的十位），`n.0`用于补零。
小数：`decimal.0`..`decimal.9`=点零..点九，v1支持一位小数，不能截断、四舍五入来假装覆盖。
例如218: 优先n.218；否则h.2+tail.18。1005:k.1+n.0+n.5；1018:k.1+n.0+tail.18。
数值范围0..9999，负数和超范围整体回退。零整数可读“零”，小数按原值，尾零是否去掉由受控播报源决定。

指标前缀：`label.distance`=已骑行，`label.speed`=平均速度，`label.power`=当前功率，`label.heart_rate`=心率，`label.cadence`=踏频，`label.duration`=骑行时间。
单位：`unit.km`=公里，`unit.kmh`=公里每小时，`unit.watt`=瓦，`unit.bpm`=次每分钟，`unit.rpm`=转每分钟，`unit.hour`=小时，`unit.minute`=分钟，`unit.second`=秒。
可选完整数值单位：`value.power.218`=二百一十八瓦，`value.heart_rate.146`=一百四十六次每分钟等，优先级高于数值+单位。距离/速度小数ID将点替换为下划线，如value.distance.12_5。
可选整段指标句使用 `phrase.<metric>.<value>` 索引，小数点换成下划线。例如 `phrase.distance.12_5` 读作“已骑行十二点五公里”。整句优先于完整数值单位。每次按精确值及清单声明的范围匹配。
时长可选索引 `time.minute.8`、`time.hour.1`、`time.second.4` 将数词和量词一起读，按精确单位和值匹配。日语分钟、秒覆盖 0–59，小时覆盖 0–24。外语整段数值包还可用 `lead.<metric>` 录制自带单位的指标标题，然后直接读完整数值。手机优先命中整句，再匹配带单位标题或普通标签。

整句提示：`event.ride.started`=开始骑行，`event.ride.paused`=骑行已暂停，`event.ride.resumed`=继续骑行，`event.ride.finished`=骑行已结束；可选event.lap/event.power.disconnected/event.heart_rate.disconnected。

预览 `preview.summary` 必须由实际索引规划与同样拼接规则生成，不用独立整句合成冒充拼接效果。目标：已骑行12.5公里。均速28公里每小时。功率218瓦。心率146。
模型原始输出留在电脑工程；进入包前统一24kHz mono PCM16，去除过量首尾静音但保留音节，短淡化防爆音。旧包默认在指标名后预留 30 ms，在指标句间预留 200 ms。新包可声明 rhythm.labelPauseMs（0–300）与 rhythm.clausePauseMs（0–1200），制包试听与手机使用相同预算。数字与单位连读。拼接器会从目标停顿中扣除两侧录音实际已有的持续静音。不变调、不拉伸。电脑拼接试听与手机渲染均从同一批入包 PCM 取样：以 10ms 窗分析有声段，仅压缩首尾过量留白，至少保留可用的 15ms 字头和 20ms 字尾缓冲；按有声帧 RMS 向 -18dBFS 调整，每片使用固定增益，最多提高约 6dB，峰值不超过 -1dBFS。相邻无停顿片段最多 3ms 平滑交叠；有停顿的边界保留字头和字尾，停顿两侧最多 3ms 平滑淡化。低电平底噪不放大，句中原有节奏不裁剪。不改包内片段和校验值，对旧 v1 包同样适用。
读取方逐个片段拼PCM再一次播放，不为每片创建MediaPlayer。不执行包中任何内容。

导入限额：压缩包256MiB，展开PCM总量256MiB；最多6000条，单条30秒；manifest最多2MiB；只允许manifest.json及audio/安全文件名(.wav)，拒绝重复名、路径穿越、符号链接、哈希不符、错误WAV格式、声明帧数与实际不符、额外未索引文件。导入中取消/失败不能破坏已导入包，id冲突不得静默覆盖。
手机：voiceBackend=pack，voicePackId选择包；import只保存，用户点击使用后切换。所有缺失片段/不支持句型整条回退system并记录原因，不能只播可识别部分。源信息用于说明，不是信任凭据。
