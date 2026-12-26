package cn.roadmeter

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

internal const val VOICE_PACK_RATE = 24_000
internal const val VOICE_PACK_MAX_BYTES = 256L * 1024 * 1024
internal const val VOICE_PACK_PREVIEW = "已骑行12.5公里。平均时速28公里。功率218瓦。心率每分钟146次。"

internal data class VoicePackClip(val id:String, val path:String, val frames:Long, val sha256:String)
internal data class VoicePackManifest(
    val packageId:String, val name:String, val description:String, val author:String,
    val numberMax:Int, val decimalPlaces:Int, val metrics:Set<String>, val events:Set<String>,
    val clips:Map<String,VoicePackClip>, val previewClipId:String="preview.summary",
    val locale:String="zh-CN",val numberScheme:String="zh-hierarchical-v1",val previewKind:String="composed",
    val labelPauseMs:Int=30,val clausePauseMs:Int=200,val revision:Int=0
)
internal class VoicePackException(val reason:String, message:String,val locale:String?=null):Exception(message)
internal sealed interface VoicePackPart {
    data class Clip(val id:String):VoicePackPart
    data class Silence(val milliseconds:Int):VoicePackPart
}

/** Exact, whole-message grammar. Unknown words or one missing clip reject the entire announcement. */
internal object VoicePackComposer {
    private val numberToken="([0-9]+(?:\\.[0-9]+)?|[零〇一二两三四五六七八九十百千]+(?:点[零〇一二两三四五六七八九]+)?)"
    private data class Metric(val key:String,val unit:String,val regex:Regex) {
        fun amount(phrase:String):String? = regex.matchEntire(phrase)?.groupValues?.drop(1)?.firstOrNull {it.isNotEmpty()}
    }
    private val patterns=listOf(
        Metric("distance","km",Regex("已骑行${numberToken}公里")),
        Metric("speed","kmh",Regex("平均时速${numberToken}公里|(?:均速|平均速度)${numberToken}公里每小时")),
        Metric("power","watt",Regex("(?:功率|当前功率)${numberToken}瓦")),
        Metric("heart_rate","bpm",Regex("心率每分钟${numberToken}次|心率${numberToken}(?:次每分钟)?")),
        Metric("cadence","rpm",Regex("踏频每分钟${numberToken}转|踏频${numberToken}(?:转每分钟)?"))
    )
    private val fixed=RideVoiceEvent.entries.associate { it.phrase to it.clip } +
        RideAlert.entries.associate { it.phrase to it.event }
    private val duration=Regex("骑行时间(?:(?:$numberToken)小时)?(?:(?:$numberToken)分钟)?(?:(?:$numberToken)秒)?")

    private fun clauses(text:String):List<String>? {
        if(text.isBlank() || text.length>240)return null
        val body=text.trim().trimEnd('。','，','.',',','！','!')
        return body.split(Regex("[。，,！!]|(?<![0-9])\\.|\\.(?![0-9])")).map(String::trim)
            .takeIf { it.size in 1..12 && it.none(String::isEmpty) }
    }

    /** Localized text for a missing clip. An unknown clause falls back as one whole message. */
    fun systemText(text:String,locale:String):String? {
        val language=locale.substringBefore('-').lowercase()
        val words=PackFallbackWords.byLanguage[language] ?: return null
        val key=text.trim().trimEnd('。')
        val cue=navCue.matchEntire(key)
        val action=navEvents[key] ?: SegmentEvent.entries.firstOrNull { it.phrase.trimEnd('。')==key }?.clip
            ?: CourseManeuver.parse(cue?.groupValues?.get(2) ?: key)?.clip
        if(action!=null) {
            val raw=cue?.groupValues?.get(1).orEmpty()
            val meters=if(raw.isEmpty())null else decimal(raw)?.toIntOrNull()?.takeIf {it in 1..9999}?.toString() ?: return null
            return NavigationFallbackWords.sentence(language,action,meters,cue!=null)
        }
        val sentences=mutableListOf<String>()
        for(clause in clauses(text) ?: return null) {
            val event=fixed[clause]
            if(event!=null) {
                sentences+=words.events[fixed.values.indexOf(event)]
                continue
            }
            val reading=patterns.withIndex().firstNotNullOfOrNull { (index,m)->m.amount(clause)?.let {index to it} }
            if(reading!=null) {
                val (index,raw)=reading
                val amount=decimal(raw) ?: return null
                sentences+=words.reading(index,amount)
                continue
            }
            val time=duration.matchEntire(clause) ?: return null
            val parts=mutableListOf<String>()
            time.groupValues.drop(1).forEachIndexed {unit,raw ->
                if(raw.isNotEmpty())parts+=words.reading(5+unit,decimal(raw) ?: return null)
            }
            if(parts.isEmpty())return null
            sentences+=words.durationLabel+parts.joinToString(words.separator)
        }
        return sentences.joinToString(if(language=="ja")"。" else ". ")
    }

    private val navEvents = mapOf(
        "已进入路线" to "joined",
        "已偏离路书，请查看路线" to "offroute", "仍在偏离路书，请查看地图" to "further",
        "已回到路线上" to "rejoin", "已到达路书终点" to "arrived",
        "已偏离路线" to "offroute", "请返回原路线" to "further", "已回到原路线" to "rejoin", "已到达终点" to "arrived"
    )
    private val navCue = Regex("前方(?:${numberToken}米)?[，,](.+)")

    /** Log the instruction sent to the speaker without retaining street names or free-form GPX text. */
    fun navigationAction(text:String):String {
        val key=text.trim().trimEnd('。').substringBefore("，随后")
        return navEvents[key] ?: CourseManeuver.parse(navCue.matchEntire(key)?.groupValues?.get(2) ?: key)?.turn?.clip ?: "waypoint"
    }

    /** Named roads and free-form GPX cues need text-to-speech even with a complete pack. */
    fun supportsNavigationText(text: String): Boolean {
        val key = text.trim().trimEnd('。')
        if (key in navEvents || SegmentEvent.entries.any { it.phrase.trimEnd('。') == key }) return true
        return CourseManeuver.parse(navCue.matchEntire(key)?.groupValues?.get(2) ?: key)?.clip != null
    }

    fun namedTurnWithoutRoad(text:String):String? {
        val key=text.trim().trimEnd('。')
        val cue=navCue.matchEntire(key)
        val action=cue?.groups?.get(2)
        val maneuver=CourseManeuver.parse(action?.value ?: key) ?: return null
        val road=maneuver.detail ?: return null
        if(maneuver.clip!=null)return null
        if(road.any {it in "，,。；;！？!?"})return null
        val prefix=action?.let {key.substring(0,it.range.first)}.orEmpty()
        return prefix+maneuver.turn.spoken+"。"
    }

    private fun navigation(text: String, manifest: VoicePackManifest): List<VoicePackPart>? {
        val key = text.trim().trimEnd('。')
        fun event(name: String): VoicePackPart.Clip? {
            val id = "event.nav.$name"
            return VoicePackPart.Clip(id).takeIf { "nav.$name" in manifest.events && id in manifest.clips }
        }
        SegmentEvent.entries.firstOrNull { it.phrase.trimEnd('。')==key }?.let {
            val clip="event.${it.clip}"
            return if(it.clip in manifest.events && clip in manifest.clips) listOf(VoicePackPart.Clip(clip)) else null
        }
        val fixed = navEvents[key]
        if (fixed != null) return listOf(event(fixed) ?: return null)
        val cue = navCue.matchEntire(key)
        val actionKey = CourseManeuver.parse(cue?.groupValues?.get(2) ?: key)?.clip ?: return null
        val action = event(actionKey) ?: return null
        if (cue == null) return listOf(action)
        val raw = cue.groupValues[1]
        if (raw.isEmpty()) return listOf(event("ahead") ?: return null, action)
        val meters = decimal(raw)?.toIntOrNull()?.takeIf { it in 1..manifest.numberMax } ?: return null
        val sentence = "phrase.nav.$actionKey.$meters"
        if (sentence in manifest.clips) return listOf(VoicePackPart.Clip(sentence))
        val lead = "phrase.nav.ahead.$meters"
        val result = mutableListOf<VoicePackPart>()
        if (lead in manifest.clips) {
            result += VoicePackPart.Clip(lead)
        } else {
            result += event("ahead") ?: return null
            val numbers = if (manifest.numberScheme == "whole-number-v1") listOf("n.$meters") else integerIds(meters, manifest.clips.keys)
            if (!numbers.all { it in manifest.clips }) return null
            result += numbers.map { VoicePackPart.Clip(it) }
            result += event("meters") ?: return null
        }
        return result + VoicePackPart.Silence(140) + action
    }

    fun plan(text:String, manifest:VoicePackManifest):List<VoicePackPart>? {
        navigation(text, manifest)?.let { return it }
        val clauses=clauses(text) ?: return null
        val result=mutableListOf<VoicePackPart>()
        clauses.forEachIndexed { index,clause ->
            if(index>0)result+=VoicePackPart.Silence(manifest.clausePauseMs)
            val phrase=clause.trim()
            val event=fixed[phrase]
            if(event!=null) {
                if(event !in manifest.events)return null
                result+=VoicePackPart.Clip("event.$event")
            } else if(phrase=="骑行播报试听") {
                // This is an explicit spoken phrase, never silently discard it.
                result+=VoicePackPart.Clip("event.preview")
            } else {
                val match=patterns.firstNotNullOfOrNull { m -> m.amount(phrase)?.let {m to it} }
                if(match!=null) {
                    val (metric,value)=match
                    if(metric.key !in manifest.metrics)return null
                    val numeric=decimal(value) ?: return null
                    val pieces=valueParts(metric.key,metric.unit,numeric,manifest) ?: return null
                    result+=pieces
                } else {
                    val time=duration.matchEntire(phrase) ?: return null
                    if("duration" !in manifest.metrics)return null
                    val groups=time.groupValues.drop(1)
                    if(groups.all {it.isEmpty()})return null
                    result+=VoicePackPart.Clip("label.duration");result+=VoicePackPart.Silence(manifest.labelPauseMs)
                    groups.zip(listOf("hour","minute","second")).forEach { (raw,unit) ->
                        if(raw.isNotEmpty()) {
                            val n=decimal(raw)?.takeIf {'.' !in it} ?: return null
                            result+=valueParts("duration",unit,n,manifest,useWholeValue=false) ?: return null
                        }
                    }
                }
            }
        }
        return result.takeIf { it.size<=180 && it.filterIsInstance<VoicePackPart.Clip>().all {p -> p.id in manifest.clips} }
    }

    private fun valueParts(metric:String,unit:String,value:String,manifest:VoicePackManifest,useWholeValue:Boolean=true):List<VoicePackPart>? {
        val pieces=value.split('.')
        val integer=pieces[0].toIntOrNull()?.takeIf {it in 0..minOf(9999,manifest.numberMax)} ?: return null
        if(pieces.size>1 && (manifest.decimalPlaces<1 || pieces[1].length!=1 || integer==9999 && pieces[1]!="0"))return null
        val suffix=value.replace('.','_')
        val phrase="phrase.$metric.$suffix"
        if(useWholeValue && phrase in manifest.clips)return listOf(VoicePackPart.Clip(phrase))
        if(!useWholeValue && "time.$unit.$suffix" in manifest.clips)
            return listOf(VoicePackPart.Clip("time.$unit.$suffix"))
        val lead=useWholeValue && "lead.$metric" in manifest.clips
        val label=if(lead) "lead.$metric" else "label.$metric"
        val prefix=if(useWholeValue) listOf(VoicePackPart.Clip(label),VoicePackPart.Silence(manifest.labelPauseMs)) else emptyList()
        val full="value.$metric.$suffix"
        if(useWholeValue && !lead && full in manifest.clips)return prefix+VoicePackPart.Clip(full)
        if(manifest.numberScheme=="whole-number-v1" || !manifest.locale.substringBefore('-').equals("zh",true)) {
            val whole="n.${value.removeSuffix(".0").replace('.','_')}"
            if(whole !in manifest.clips)return null
            return if(lead)prefix+VoicePackPart.Clip(whole)
                else prefix+listOf(VoicePackPart.Clip(whole),VoicePackPart.Clip("unit.$unit"))
        }
        val ids=integerIds(integer,manifest.clips.keys)
        if(pieces.size>1)ids+="decimal.${pieces[1]}"
        return prefix+ids.map {VoicePackPart.Clip(it)}+VoicePackPart.Clip("unit.$unit")
    }

    internal fun integerIds(value:Int, available:Set<String>):MutableList<String> {
        require(value in 0..9999)
        fun integer(n:Int,leading:Boolean):MutableList<String> {
            val direct="n.$n"
            if(direct in available && (leading || n !in 10..19))return mutableListOf(direct)
            if(n<100)return mutableListOf(if(!leading && n in 10..19)"tail.$n" else direct)
            val unit=if(n>=1000)1000 else 100
            val prefix=if(unit==1000)"k" else "h"
            val remainder=n%unit
            return mutableListOf("$prefix.${n/unit}").apply {
                if(remainder>0) {
                    if(remainder<unit/10)add("n.0")
                    addAll(integer(remainder,false))
                }
            }
        }
        return integer(value,true)
    }

    /** Strict canonical Chinese forms prevent a malformed numeral from silently changing value. */
    internal fun decimal(raw:String):String? {
        if(Regex("(?:0|[1-9][0-9]{0,3})(?:\\.[0-9])?").matches(raw))return raw
        if(raw.length>20)return null
        val normalized=raw.replace('〇','零').replace('两','二')
        val p=normalized.split('点')
        if(p.size>2 || p[0].isEmpty() || p.size==2 && p[1].length!=1)return null
        val digits="零一二三四五六七八九"
        var total=0;var current=0
        for(c in p[0]) {
            val d=digits.indexOf(c)
            if(d>=0)current=d else {
                val unit=when(c) {'十'->10;'百'->100;'千'->1000;else->return null}
                total+=(if(current==0)1 else current)*unit;current=0
            }
        }
        total+=current
        if(total !in 0..9999 || ChineseVoiceText.normalize(total.toString())!=p[0])return null
        val fraction=if(p.size==2)digits.indexOf(p[1][0]).takeIf {it>=0}?.toString() ?: return null else null
        return total.toString()+if(fraction!=null) ".$fraction" else ""
    }
}

internal data class VoicePackWavInfo(val dataOffset:Long,val dataBytes:Long) {val frames:Long get()=dataBytes/2}

/** RIFF chunks are inspected without decoding or trusting manifest duration. */
internal object VoicePackWav {
    fun inspect(file:File):VoicePackWavInfo = RandomAccessFile(file,"r").use { input ->
        fun fail():Nothing=throw VoicePackException("pack_invalid","语音片段格式不正确，请重新制作语音包")
        val size=input.length()
        if(size<44 || size>VOICE_PACK_RATE*2L*30+65536)fail()
        fun u32():Long=java.lang.Integer.reverseBytes(input.readInt()).toLong() and 0xffffffffL
        fun tag():String {val b=ByteArray(4);input.readFully(b);return String(b,Charsets.US_ASCII)}
        if(tag()!="RIFF" || u32()!=size-8 || tag()!="WAVE")fail()
        var format=false;var data:VoicePackWavInfo?=null;var chunks=0
        while(input.filePointer<size) {
            if(size-input.filePointer<8 || ++chunks>32)fail()
            val id=tag();val count=u32();val offset=input.filePointer
            if(count>size-offset || count+(count%2)>size-offset)fail()
            when(id) {
                "fmt " -> {
                    if(format || count !in listOf(16L,18L))fail()
                    val b=ByteArray(count.toInt());input.readFully(b)
                    val h=ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
                    if(h.short.toInt()!=1 || h.short.toInt()!=1 || h.int!=VOICE_PACK_RATE ||
                        h.int!=VOICE_PACK_RATE*2 || h.short.toInt()!=2 || h.short.toInt()!=16 || count==18L && h.short.toInt()!=0)fail()
                    format=true
                }
                "data" -> {
                    if(data!=null || !format || count<2 || count%2!=0L || count>VOICE_PACK_RATE*2L*30)fail()
                    data=VoicePackWavInfo(offset,count)
                }
            }
            input.seek(offset+count+(count%2))
        }
        if(!format || data==null)fail()
        data
    }

    fun compose(directory:File,manifest:VoicePackManifest,plan:List<VoicePackPart>,output:File,cancelled:()->Unit={}):Long {
        val clips=plan.filterIsInstance<VoicePackPart.Clip>().map {it.id}.distinct().associateWith { id ->
            cancelled()
            val clip=manifest.clips[id] ?: throw VoicePackException("pack_unsupported","语音包未覆盖这条播报")
            val file=File(directory,clip.path)
            val info=inspect(file)
            if(info.frames!=clip.frames || sha256(file,cancelled)!=clip.sha256)
                throw VoicePackException("pack_invalid","语音片段已损坏，请重新导入")
            file to info
        }
        val maxFrames=plan.sumOf { part ->when(part) {
            is VoicePackPart.Clip->clips.getValue(part.id).second.frames
            is VoicePackPart.Silence->{require(part.milliseconds>=0); part.milliseconds.toLong()*VOICE_PACK_RATE/1000}
        }}
        if(maxFrames !in 1..VOICE_PACK_RATE*90L)throw VoicePackException("pack_unsupported","这条播报过长")
        // Both mix and cache are bounded by the validated raw plan (<=4.32 MB PCM each).
        val mix=ByteBuffer.allocate(maxFrames.toInt()*2).order(ByteOrder.LITTLE_ENDIAN)
        val samples=mix.asShortBuffer()
        val joiner=VoicePackDsp.Joiner(samples)
        val cache=HashMap<String,ShortArray>()
        val block=ByteArray(16*1024)
        try {
            for(part in plan) {
                cancelled()
                when(part) {
                    is VoicePackPart.Clip->joiner.append(cache.getOrPut(part.id) {
                        val (file,info)=clips.getValue(part.id)
                        val pcm=ShortArray(info.frames.toInt())
                        RandomAccessFile(file,"r").use {input ->
                            input.seek(info.dataOffset)
                            val view=ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            var i=0
                            while(i<pcm.size) {
                                cancelled(); val n=minOf(view.capacity(),pcm.size-i)
                                input.readFully(block,0,n*2);view.position(0);view.get(pcm,i,n);i+=n
                            }
                        }
                        VoicePackDsp.prepare(pcm,cancelled)
                    })
                    is VoicePackPart.Silence->joiner.pause((part.milliseconds.toLong()*VOICE_PACK_RATE/1000).toInt())
                }
            }
            joiner.finishPhrase()
            val frames=samples.position().toLong()
            RandomAccessFile(output,"rw").use {out ->
                out.setLength(0);out.write(header(frames))
                val bytes=frames.toInt()*2
                var i=0
                while(i<bytes) {cancelled();val n=minOf(block.size,bytes-i);out.write(mix.array(),i,n);i+=n}
            }
            return frames
        } catch(e:Exception) {output.delete();throw e}
    }

    private fun header(frames:Long):ByteArray=ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        val bytes=(frames*2).toInt()
        put("RIFF".toByteArray()).putInt(bytes+36).put("WAVEfmt ".toByteArray()).putInt(16)
        putShort(1).putShort(1).putInt(VOICE_PACK_RATE).putInt(VOICE_PACK_RATE*2).putShort(2).putShort(16)
        put("data".toByteArray()).putInt(bytes)
    }.array()

    internal fun sha256(file:File,cancelled:()->Unit={}):String {
        val digest=MessageDigest.getInstance("SHA-256");val buffer=ByteArray(32768)
        file.inputStream().use { input ->while(true) {cancelled();val n=input.read(buffer);if(n<0)break;digest.update(buffer,0,n)} }
        return digest.digest().joinToString("") {"%02x".format(it.toInt() and 255)}
    }
}
