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

    @Test fun segmentAuditionsRequireTheSameClipsAsLiveAnnouncements() {
        for(event in SegmentEvent.entries) {
            val sample=spokenExamples.single {it.text==event.phrase}
            assertTrue(sample.navigation)
            val key="event.${event.clip}"
            val pack=manifest(setOf(key)).copy(events=setOf(event.clip))
            assertEquals(listOf(key),ids(VoicePackComposer.plan(sample.text,pack)))
            assertNull(VoicePackComposer.plan(sample.text,pack.copy(events=emptySet())))
            assertNull(VoicePackComposer.plan(sample.text,pack.copy(clips=emptyMap())))
        }
    }

    @Test fun namedRoadsUseTheSystemAndDoNotAppearAmongRecordableGaps() {
        val named = spokenExamples.single { it.title=="带路名的转向" }
        assertTrue(named.text.contains("滨河路"))
        val landmark=spokenExamples.single {it.title=="途经地标"}
        assertTrue(landmark.needsSystem)
        assertFalse(landmark.needsRecording(SampleSource.NO_SYSTEM))
        for (source in SampleSource.entries) assertFalse(named.needsRecording(source))
        val turn = spokenExamples.single { it.title == "提前右转" }
        assertTrue(turn.needsRecording(SampleSource.ABSENT))
        assertTrue(turn.needsRecording(SampleSource.FALLBACK))
        assertFalse(turn.needsRecording(SampleSource.UNREADABLE))
        assertFalse(turn.needsRecording(SampleSource.PACK))
    }

    @Test fun navigationUsesExactCuesAndFallsBackForIncompleteOrNamedTurns() {
        val events=setOf("nav.ahead","nav.meters","nav.right","nav.rejoin")
        val keys=events.map { "event.$it" }.toSet()+"n.80"
        val p=manifest(keys).copy(events=events)
        assertEquals(listOf("event.nav.ahead","n.80","event.nav.meters","event.nav.right"),
            ids(VoicePackComposer.plan("前方八十米，右转。",p)))
        assertEquals(listOf("event.nav.ahead","event.nav.right"),ids(VoicePackComposer.plan("前方，右转。",p)))
        assertEquals(listOf("event.nav.rejoin"),ids(VoicePackComposer.plan("已回到路线上。",p)))
        val whole=manifest(keys+"phrase.nav.right.100").copy(events=events)
        assertEquals(listOf("phrase.nav.right.100"),ids(VoicePackComposer.plan("前方100米，右转。",whole)))
        val current=manifest(keys+"phrase.nav.ahead.80").copy(events=events)
        assertEquals(listOf(VoicePackPart.Clip("phrase.nav.ahead.80"), VoicePackPart.Silence(140), VoicePackPart.Clip("event.nav.right")),
            VoicePackComposer.plan("前方80米，右转。",current))
        assertEquals(listOf("event.nav.right"),ids(VoicePackComposer.plan("右转。",p)))
        assertNull(VoicePackComposer.plan("前方80米，右转进入解放路。",p))
        assertNull(VoicePackComposer.plan("前方80米，右转。",p.copy(events=events-"nav.meters")))
    }

    @Test fun junctionClipsKeepTheExitNumberAndOnlyNamedTurnsCanDropTheirRoad() {
        val actions=mapOf("掉头" to "uturn","在岔路口靠右行驶" to "fork_right","进入环岛" to "roundabout",
            "进入环岛，从第3个出口驶出" to "roundabout_3","驶出环岛" to "exit_roundabout")
        for((words,id) in actions) {
            val event="nav.$id"
            val pack=manifest(setOf("phrase.nav.ahead.50","event.$event")).copy(events=setOf(event))
            assertTrue(VoicePackComposer.supportsNavigationText("前方50米，$words。"))
            assertEquals(listOf("phrase.nav.ahead.50","event.$event"),
                ids(VoicePackComposer.plan("前方50米，$words。",pack)))
            assertNull(VoicePackComposer.plan("前方50米，$words。",pack.copy(events=emptySet())))
            assertNull(VoicePackComposer.namedTurnWithoutRoad("前方50米，$words。"))
        }
        assertEquals("前方80米，右转。",VoicePackComposer.namedTurnWithoutRoad("前方80米，右转进入人民路。"))
        assertEquals("左转。",VoicePackComposer.namedTurnWithoutRoad("左转进入河滨路。"))
        assertNull(VoicePackComposer.namedTurnWithoutRoad("前方80米，右岸公园。"))
        assertNull(VoicePackComposer.namedTurnWithoutRoad("前方80米，右转进入人民路，再过桥。"))
    }

    @Test fun addedPromptsUseDeclaredClipsAndLeaveAnOlderPackPlayable() {
        val fixed=mapOf("已进入路线。" to "nav.joined", "赛段计时已中断。" to "segment.interrupted",
            "直行。" to "nav.straight", "向左急转。" to "nav.sharp_left", "向右急转。" to "nav.sharp_right")
        val old=manifest(setOf("event.nav.right")).copy(events=setOf("nav.right"))
        val updated=manifest(old.clips.keys+fixed.values.map {"event.$it"}).copy(events=old.events+fixed.values)
        for((words,event) in fixed) {
            assertTrue(words,VoicePackComposer.supportsNavigationText(words))
            assertNull(words,VoicePackComposer.plan(words,old))
            assertEquals(listOf("event.$event"),ids(VoicePackComposer.plan(words,updated)))
        }
        assertEquals(listOf("event.nav.right"),ids(VoicePackComposer.plan("右转。",old)))
        assertEquals("向右急转。",VoicePackComposer.namedTurnWithoutRoad("向右急转进入人民路。"))
    }

    @Test fun fullNavigationEventListFitsTheImporterAlongsideRideAndSegmentPrompts() {
        val events=(1..30).map {"nav.roundabout_$it"} + CourseTurn.entries.map {"nav.${it.clip}"} +
            SegmentEvent.entries.map {it.clip} + RideVoiceEvent.entries.map {it.clip} + "nav.joined"
        assertTrue(events.size>32)
        assertEquals(events.toSet(),VoicePackJson.coverageKeys(events.size,256,events::get))
        assertThrows(IllegalArgumentException::class.java){VoicePackJson.coverageKeys(257,256){"x"}}
        assertThrows(IllegalArgumentException::class.java){VoicePackJson.coverageKeys(1,256){"invalid field"}}
    }
    @Test fun missingClipsHaveCompleteLocalizableDirectionsButNeverTranslateAnUnknownRoadOrLandmark() {
        assertEquals("50メートル先、大きく右折します。",VoicePackComposer.systemText("前方50米，向右急转。","ja-JP"))
        assertEquals("In 100 meters, at the roundabout, take exit 4.",
            VoicePackComposer.systemText("前方一百米，进入环岛，从第4个出口驶出。","en-US"))
        assertEquals("Segment timing interrupted.",VoicePackComposer.systemText(SegmentEvent.INTERRUPTED.phrase,"en-US"))
        for(ex in spokenExamples.filter {it.navigation})for(lang in listOf("en-US","ja-JP","es-ES","ar-SA")) {
            assertEquals("${ex.title}:$lang",!ex.needsSystem,VoicePackComposer.systemText(ex.text,lang)!=null)
        }
        assertNull(VoicePackComposer.systemText("前方，桥头公园。","en-US"))
        assertNull(VoicePackComposer.systemText("前方50米，向左急转进入G104。","ja-JP"))
    }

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
    @Test fun previousAndCurrentMilestoneReadingsChooseIdenticalAudioAndFallbackText() {
        val legacy="均速28公里每小时，心率140，踏频80转每分钟。"
        val current="平均时速28公里，心率每分钟140次，踏频每分钟80转。"
        val pack=manifest(allKeys())
        val original=requireNotNull(VoicePackComposer.plan(legacy,pack))
        assertEquals(original,VoicePackComposer.plan(current,pack))
        assertEquals(original,VoicePackComposer.plan("平均速度二十八公里每小时。心率一百四十次每分钟。踏频八十。",pack))
        for(locale in listOf("ja-JP","en-US","es-ES","ar-SA"))
            assertEquals(requireNotNull(VoicePackComposer.systemText(legacy,locale)),VoicePackComposer.systemText(current,locale))
        for(missingUnit in listOf("平均时速28","心率每分钟140","踏频每分钟80"))
            assertNull(VoicePackComposer.plan(missingUnit,pack))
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
