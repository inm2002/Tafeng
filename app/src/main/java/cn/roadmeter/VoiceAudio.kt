package cn.roadmeter

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

internal const val CUSTOM_VOICE_PROMPT = "今天阳光很好，我们一起出发。"
internal const val CUSTOM_VOICE_TRIAL = "已骑行五公里。平均时速二十六公里。功率一百八十五瓦。心率每分钟一百三十二次。"
internal const val VOICE_SAMPLE_RATE = 24000
internal const val VOICE_MAX_SECONDS = 15

internal data class ReferenceClip(val durationSec:Double,val peak:Float,val rms:Float,val warnings:List<String>)
internal data class VoicePcm(val samples:FloatArray,val sampleRate:Int=VOICE_SAMPLE_RATE)

/** Bounded input decoding. Never stores imported file names or content URIs in diagnostics. */
internal object VoiceAudio {
    fun decode(context:Context,uri:Uri,cancelled:()->Boolean={false}):VoicePcm {
        context.contentResolver.openAssetFileDescriptor(uri,"r")?.use {
            require(it.length < 0 || it.length <= 30L*1024*1024) { "音频不能超过 30 MB，请导入一段 1–15 秒的录音" }
        } ?: error("无法读取这段音频，请重新选择")
        val extractor=MediaExtractor()
        var codec:MediaCodec?=null
        try {
            extractor.setDataSource(context,uri,null)
            val track=(0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/")==true
            } ?: error("没有找到音轨，请选择 WAV、MP3 或 M4A 音频")
            val format=extractor.getTrackFormat(track)
            if(format.containsKey(MediaFormat.KEY_DURATION)) require(format.getLong(MediaFormat.KEY_DURATION)<=16_000_000) {
                "音频太长，请先截取 1–15 秒的单人说话片段"
            }
            extractor.selectTrack(track)
            var rate=format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels=format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            require(rate in 8000..192000 && channels in 1..8) { "暂不支持这段音频的格式" }
            val decoder=MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec=decoder;decoder.configure(format,null,null,0);decoder.start()
            var pcmEncoding=android.media.AudioFormat.ENCODING_PCM_16BIT
            var inputEnded=false;var outputEnded=false;var totalInput=0L
            var sampleCount=0
            var mono=FloatArray(rate*16)
            val info=MediaCodec.BufferInfo()
            val started=android.os.SystemClock.elapsedRealtime()
            while(!outputEnded) {
                check(!cancelled()) { "已取消" }
                check(android.os.SystemClock.elapsedRealtime()-started<30_000) { "音频读取超时，请换一段较短的录音" }
                if(!inputEnded) {
                    val index=decoder.dequeueInputBuffer(10_000)
                    if(index>=0) {
                        val buffer=decoder.getInputBuffer(index)!!
                        val size=extractor.readSampleData(buffer,0)
                        if(size<0) {
                            decoder.queueInputBuffer(index,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);inputEnded=true
                        } else {
                            totalInput+=size
                            require(totalInput<=30L*1024*1024) { "音频文件过大" }
                            decoder.queueInputBuffer(index,0,size,extractor.sampleTime,0);extractor.advance()
                        }
                    }
                }
                val index=decoder.dequeueOutputBuffer(info,10_000)
                if(index==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val actual=decoder.outputFormat
                    val actualRate=actual.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    require(sampleCount==0 || rate==actualRate) { "不支持采样率中途变化的音频" }
                    rate=actualRate;channels=actual.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    require(rate in 8000..192000 && channels in 1..8) { "音频格式不受支持" }
                    if(sampleCount==0 && mono.size!=rate*16)mono=FloatArray(rate*16)
                    pcmEncoding=if(actual.containsKey(MediaFormat.KEY_PCM_ENCODING)) actual.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        else android.media.AudioFormat.ENCODING_PCM_16BIT
                } else if(index>=0) {
                    val buffer=decoder.getOutputBuffer(index)!!
                    buffer.position(info.offset);buffer.limit(info.offset+info.size);buffer.order(ByteOrder.LITTLE_ENDIAN)
                    val bytes=when(pcmEncoding) {
                        android.media.AudioFormat.ENCODING_PCM_16BIT -> 2
                        android.media.AudioFormat.ENCODING_PCM_FLOAT -> 4
                        else -> error("暂不支持解码后的音频格式")
                    }
                    while(buffer.remaining()>=channels*bytes) {
                        var value=0f
                        repeat(channels) { value+=if(bytes==2) buffer.short/32768f else buffer.float }
                        require(sampleCount<mono.size) { "音频太长，请截取 1–15 秒的片段" }
                        mono[sampleCount++]=(value/channels).takeIf { it.isFinite() }?.coerceIn(-1f,1f) ?: 0f
                    }
                    outputEnded=info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0
                    decoder.releaseOutputBuffer(index,false)
                }
            }
            val source=mono.copyOf(sampleCount)
            require(source.size.toDouble()/rate in 1.0..15.0) { "请选择 1–15 秒的清晰说话录音" }
            return VoicePcm(resample(source,rate,VOICE_SAMPLE_RATE))
        } finally {
            runCatching { codec?.stop() };runCatching { codec?.release() };extractor.release()
        }
    }

    fun inspect(samples:FloatArray):ReferenceClip {
        require(samples.isNotEmpty()) { "没有录到声音" }
        require(samples.all {it.isFinite()}) {"音频数据损坏，请重新导入"}
        val peak=samples.maxOf { abs(it) }
        val rms=sqrt(samples.sumOf { it.toDouble()*it }/samples.size).toFloat()
        require(rms>.001f && peak>.004f) { "声音太轻或没有录到声音，请靠近麦克风重新录制" }
        val clipped=samples.count { abs(it)>.985f }.toDouble()/samples.size
        val warnings=buildList {
            if(rms<.015f) add("声音偏轻，建议靠近麦克风重新录制。")
            if(clipped>.005) add("部分声音过大，可能有破音；建议降低音量重新录制。")
            if(samples.size>VOICE_SAMPLE_RATE*8) add("参考片段较长，生成可能较慢；建议使用更短的完整句子。")
            if(samples.size<VOICE_SAMPLE_RATE*2) add("参考片段较短，音色可能不够稳定。")
        }
        return ReferenceClip(samples.size.toDouble()/VOICE_SAMPLE_RATE,peak,rms,warnings)
    }

    fun resample(samples:FloatArray,from:Int,to:Int):FloatArray {
        require(from>0 && to>0)
        if(from==to)return samples
        val length=(samples.size.toLong()*to/from).toInt()
        // Linear resampling is bounded; imported reference audio is the only use of this path.
        return FloatArray(length) { i ->
            val pos=i.toDouble()*from/to;val a=pos.toInt().coerceAtMost(samples.lastIndex)
            val b=(a+1).coerceAtMost(samples.lastIndex);val fraction=(pos-a).toFloat()
            samples[a]*(1-fraction)+samples[b]*fraction
        }
    }

    fun writeWav(file:File,pcm:VoicePcm) {
        require(pcm.sampleRate in 8000..192000 && pcm.samples.isNotEmpty()) {"音频格式无效"}
        require(pcm.samples.all {it.isFinite()}) {"音频数据无效"}
        require(pcm.samples.size<=pcm.sampleRate*90) { "音频输出过长" }
        file.parentFile?.mkdirs()
        RandomAccessFile(file,"rw").use { out ->
            out.setLength(0)
            val bytes=pcm.samples.size*2
            val header=ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            header.put("RIFF".toByteArray()).putInt(36+bytes).put("WAVEfmt ".toByteArray()).putInt(16)
                .putShort(1).putShort(1).putInt(pcm.sampleRate).putInt(pcm.sampleRate*2).putShort(2).putShort(16)
                .put("data".toByteArray()).putInt(bytes)
            out.write(header.array())
            val block=ByteBuffer.allocate(8192).order(ByteOrder.LITTLE_ENDIAN)
            pcm.samples.forEach { sample ->
                if(block.remaining()<2) {out.write(block.array(),0,block.position());block.clear()}
                block.putShort((sample.coerceIn(-1f,1f)*32767).roundToInt().toShort())
            }
            if(block.position()>0)out.write(block.array(),0,block.position())
        }
    }

    fun readWav(file:File):VoicePcm {
        require(file.length() in 44..(44L+VOICE_SAMPLE_RATE*2*16)) { "参考录音损坏，请重新创建声音" }
        RandomAccessFile(file,"r").use { input ->
            val header=ByteArray(44);input.readFully(header)
            val h=ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            require(String(header,0,4)=="RIFF" && String(header,8,4)=="WAVE" && String(header,12,4)=="fmt " &&
                h.getInt(16)==16 && h.getShort(20).toInt()==1 && h.getShort(22).toInt()==1 &&
                h.getInt(24)==VOICE_SAMPLE_RATE && h.getInt(28)==VOICE_SAMPLE_RATE*2 && h.getShort(32).toInt()==2 &&
                h.getShort(34).toInt()==16 && String(header,36,4)=="data") {"参考录音格式异常"}
            val bytes=h.getInt(40);require(bytes>0 && bytes.toLong()==file.length()-44 && bytes%2==0 && h.getInt(4)==36+bytes) {"参考录音不完整"}
            val raw=ByteArray(bytes);input.readFully(raw)
            val b=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
            return VoicePcm(FloatArray(bytes/2) {b.short/32768f})
        }
    }
}
