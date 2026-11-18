package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class VoicePackTest {
    private fun manifest(keys:Set<String>):VoicePackManifest = VoicePackManifest("test-pack","测试","","",9999,1,
        setOf("distance","speed","power","heart_rate","cadence","duration"),setOf("ride.started"),
        keys.associateWith {VoicePackClip(it,"audio/${it.replace('.','_')}.wav",2400,"0".repeat(64))})
    private fun allKeys()=buildSet {
        (0..99).forEach {add("n.$it")};(1..9).forEach {add("h.$it");add("k.$it")}
        (10..19).forEach {add("tail.$it")};(0..9).forEach {add("decimal.$it")}
        listOf("distance","speed","power","heart_rate","cadence","duration").forEach {add("label.$it")}
        listOf("km","kmh","watt","bpm","rpm","hour","minute","second").forEach {add("unit.$it")}
        add("event.ride.started");add("preview.summary")
    }
    private fun ids(parts:List<VoicePackPart>?)=parts?.filterIsInstance<VoicePackPart.Clip>()?.map {it.id}

    @Test fun fractionalMilestoneAndAllFieldsAreComposedInOrder() {
        val result=VoicePackComposer.plan(VOICE_PACK_PREVIEW,manifest(allKeys()))!!
        assertEquals(listOf("label.distance","n.12","decimal.5","unit.km","label.speed","n.28","unit.kmh",
            "label.power","h.2","tail.18","unit.watt","label.heart_rate","h.1","n.46","unit.bpm"),ids(result))
        assertEquals(listOf(30,200,30,200,30,200,30),
            result.filterIsInstance<VoicePackPart.Silence>().map {it.milliseconds})
    }
    @Test fun zeroAndThousandsNeedCorrectChineseBridging() {
        assertEquals(listOf("n.0"),VoicePackComposer.integerIds(0,emptySet()))
        assertEquals(listOf("k.1","n.0","n.5"),VoicePackComposer.integerIds(1005,emptySet()))
        assertEquals(listOf("k.1","n.0","tail.18"),VoicePackComposer.integerIds(1018,emptySet()))
        assertEquals(listOf("k.1","h.2","tail.18"),VoicePackComposer.integerIds(1218,emptySet()))
        assertEquals(listOf("h.2","n.0","n.8"),VoicePackComposer.integerIds(208,emptySet()))
        assertEquals(listOf("n.1218"),VoicePackComposer.integerIds(1218,setOf("n.1218")))
        assertEquals(listOf("k.1","n.118"),VoicePackComposer.integerIds(1118,setOf("n.118")))
        assertEquals(listOf("k.1","n.218"),VoicePackComposer.integerIds(1218,setOf("n.218")))
        assertEquals(listOf("k.1","n.0","tail.18"),VoicePackComposer.integerIds(1018,setOf("n.18")))
    }
    @Test fun wholeNumberWithUnitTakesPriorityAndNoPrecisionIsDiscarded() {
        val pack=manifest(allKeys()+setOf("value.power.218","n.218"))
        assertEquals(listOf("label.power","value.power.218"),ids(VoicePackComposer.plan("功率218瓦。",pack)))
        listOf("已骑行12.55公里。","已骑行12.50公里。","功率-1瓦。","功率10000瓦。","功率NaN瓦。",
            "已骑行9999.1公里。").forEach {assertNull(it,VoicePackComposer.plan(it,pack))}
        assertNotNull(VoicePackComposer.plan("功率0瓦。",pack))
        val phrases=manifest(allKeys()+setOf("phrase.power.200","phrase.power.300","value.power.200"))
        assertEquals(listOf("phrase.power.200"),ids(VoicePackComposer.plan("功率200瓦。",phrases)))
        assertFalse("phrase.power.200" in ids(VoicePackComposer.plan("功率201瓦。",phrases))!!)
        assertNull(VoicePackComposer.plan("功率300瓦。",phrases.copy(numberMax=250)))
    }
    @Test fun chinesePreviewAndDurationUseTheSameNumbers() {
        val pack=manifest(allKeys())
        assertEquals(ids(VoicePackComposer.plan(VOICE_PACK_PREVIEW,pack)),ids(VoicePackComposer.plan(
            "已骑行十二点五公里。均速二十八公里每小时。功率二百一十八瓦。心率一百四十六。",pack)))
        assertNotNull(VoicePackComposer.plan("骑行时间一小时二十八分钟六秒。",pack))
        listOf("一二","一百百","零一","一十零").forEach {assertNull(VoicePackComposer.decimal(it))}
    }
    @Test fun unsupportedClauseOrMissingClipRejectsEntireMessage() {
        val pack=manifest(allKeys())
        assertNull(VoicePackComposer.plan("已骑行12.5公里。天气晴。",pack))
        assertNull(VoicePackComposer.plan("已骑行12.5公里。请喝水",pack))
        assertNull(VoicePackComposer.plan(VOICE_PACK_PREVIEW,manifest(allKeys()-"unit.bpm")))
        assertNull(VoicePackComposer.plan("骑行播报试听。已骑行5公里。",pack))
        assertEquals(listOf("event.ride.started"),ids(VoicePackComposer.plan("开始骑行。",pack)))
    }
    @Test fun foreignCountersRhythmAndSystemFallbackUseTheWholeReading() {
        val pack=manifest(allKeys()+setOf("time.minute.8","phrase.speed.28","n.218")).copy(
            locale="ja-JP",numberScheme="whole-number-v1",labelPauseMs=15,clausePauseMs=270)
        val plan=VoicePackComposer.plan("均速28公里每小时。骑行时间8分钟",pack)!!
        assertEquals(listOf("phrase.speed.28","label.duration","time.minute.8"),ids(plan))
        assertEquals(listOf(270,15),plan.filterIsInstance<VoicePackPart.Silence>().map {it.milliseconds})
        assertEquals("平均速度は時速28キロメートル。走行時間は8分",VoicePackComposer.systemText("均速28公里每小时。骑行时间8分钟","ja-JP"))
        assertEquals("Heart rate, 341 beats per minute",VoicePackComposer.systemText("心率341","en-US"))
        assertNull(VoicePackComposer.systemText("心率341。路面湿滑","en-US"))
    }
    @Test fun foreignPackNeverUsesChineseNumberHierarchy() {
        val foreign=manifest(allKeys()).copy(locale="en-US",numberScheme="whole-number-v1")
        assertNull(VoicePackComposer.plan(VOICE_PACK_PREVIEW,foreign))
        val complete=manifest(allKeys()+setOf("n.12_5","n.218","n.146")).copy(locale="en-US",numberScheme="whole-number-v1")
        val result=ids(VoicePackComposer.plan(VOICE_PACK_PREVIEW,complete))!!
        assertTrue("n.12_5" in result && "n.218" in result)
        assertFalse(result.any {it.startsWith("h.") || it.startsWith("k.") || it.startsWith("decimal.")})
        assertNotNull(VoicePackComposer.plan("开始骑行。",foreign))
        assertEquals(listOf("label.distance","n.12","unit.km"),ids(VoicePackComposer.plan("已骑行12.0公里。",foreign)))
    }

    private fun wav(frames:Int=2400,rate:Int=24000):ByteArray=ByteBuffer.allocate(44+frames*2).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()).putInt(36+frames*2).put("WAVEfmt ".toByteArray()).putInt(16)
        putShort(1).putShort(1).putInt(rate).putInt(rate*2).putShort(2).putShort(16).put("data".toByteArray()).putInt(frames*2)
        repeat(frames) {putShort((if(it%2==0)1234 else -1234).toShort())}
    }.array()
    private fun sha(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {"%02x".format(it.toInt() and 255)}
    private fun zip(root:File,entries:List<Pair<String,ByteArray>>):File=File(root,"pack.tfvoice").apply {
        ZipOutputStream(outputStream()).use {zip ->entries.forEach {(path,data)->zip.putNextEntry(ZipEntry(path));zip.write(data);zip.closeEntry()}}
    }
    private fun temp(block:(File)->Unit) {val dir=Files.createTempDirectory("voice-pack-test").toFile();try {block(dir)}finally {dir.deleteRecursively()}}
    private fun fixture(bytes:ByteArray)=manifest(setOf("preview.summary")).copy(clips=mapOf(
        "preview.summary" to VoicePackClip("preview.summary","audio/preview.wav",2400,sha(bytes))))
    private fun extract(root:File,archive:File,pack:VoicePackManifest):VoicePackManifest {
        val destination=File(root,"install-${System.nanoTime()}").apply {mkdir()}
        return VoicePackArchive.extract(archive,destination,{pack})
    }
    @Test fun validArchiveVerifiesPayloadAndDoesNotWriteOutsideStaging()=temp {root ->
        val audio=wav();val pack=fixture(audio)
        val archive=zip(root,listOf("manifest.json" to "{}".toByteArray(),"audio/preview.wav" to audio))
        assertEquals(pack,extract(root,archive,pack))
        assertFalse(File(root,"preview.wav").exists())
    }
    @Test fun traversalCaseDuplicateAndUnindexedFilesAreRejected()=temp {root ->
        val audio=wav();val pack=fixture(audio)
        for(extra in listOf("../escape.wav","audio/../escape.wav","audio\\escape.wav","audio/PREVIEW.wav","audio/extra.wav")) {
            val archive=zip(root,listOf("manifest.json" to "{}".toByteArray(),"audio/preview.wav" to audio,extra to audio))
            assertThrows(extra,VoicePackException::class.java) {extract(root,archive,pack)}
        }
    }
    @Test fun symbolicLinksDeclaredInCentralDirectoryAreRejected()=temp {root ->
        val audio=wav();val pack=fixture(audio)
        val archive=zip(root,listOf("manifest.json" to "{}".toByteArray(),"audio/preview.wav" to audio))
        val bytes=archive.readBytes();val b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val central=(0..bytes.size-46).filter {b.getInt(it)==0x02014b50}.last()
        b.putInt(central+38,0xa1ff shl 16);archive.writeBytes(bytes)
        assertThrows(VoicePackException::class.java) {extract(root,archive,pack)}
    }
    @Test fun badHashFrameCountAndActualSampleRateAreRejected()=temp {root ->
        val audio=wav();val pack=fixture(audio)
        val archive=zip(root,listOf("manifest.json" to "{}".toByteArray(),"audio/preview.wav" to audio))
        val clip=pack.clips.getValue("preview.summary")
        assertThrows(VoicePackException::class.java) {extract(root,archive,pack.copy(clips=mapOf(clip.id to clip.copy(sha256="0".repeat(64)))))}
        assertThrows(VoicePackException::class.java) {extract(root,archive,pack.copy(clips=mapOf(clip.id to clip.copy(frames=2399))))}
        val bad=wav(rate=16000);val wrong=zip(root,listOf("manifest.json" to "{}".toByteArray(),"audio/preview.wav" to bad))
        assertThrows(VoicePackException::class.java) {extract(root,wrong,fixture(bad))}
    }
    @Test fun cancelStopsExtractionBeforeAdditionalAudioIsWritten()=temp {root ->
        val audio=wav();val archive=zip(root,listOf("manifest.json" to "{}".toByteArray(),"audio/preview.wav" to audio))
        val destination=File(root,"cancelled").apply {mkdir()}
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            VoicePackArchive.extract(archive,destination,{fixture(audio)},{throw java.util.concurrent.CancellationException()})
        }
        assertTrue(destination.listFiles().orEmpty().isEmpty())
    }
    @Test fun composeCreatesOneBoundedWavWithExactSilenceAndCleansFailedOutput()=temp {root ->
        val audio=wav();File(root,"audio").mkdir();File(root,"audio/preview.wav").writeBytes(audio)
        val pack=fixture(audio);val output=File(root,"out.wav")
        val frames=VoicePackWav.compose(root,pack,listOf(VoicePackPart.Clip("preview.summary"),VoicePackPart.Silence(100),
            VoicePackPart.Clip("preview.summary")),output)
        assertEquals(7200L,frames);assertEquals(frames,VoicePackWav.inspect(output).frames)
        var count=0;val cancelledOutput=File(root,"cancelled.wav")
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            VoicePackWav.compose(root,pack,List(2){VoicePackPart.Clip("preview.summary")},cancelledOutput) {
                if(++count>4)throw java.util.concurrent.CancellationException()
            }
        }
        assertFalse(cancelledOutput.exists())
    }
}
