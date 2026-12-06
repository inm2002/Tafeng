package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class DiagnosticsTest {
    private fun withRoot(run: (File) -> Unit) {
        val root=Files.createTempDirectory("roadmeter-diagnostic-test-").toFile()
        try { run(root) } finally { root.deleteRecursively() }
    }
    private fun recorder(root:File,config:DiagnosticConfig=DiagnosticConfig(),before:(()->Unit)?=null):DiagnosticRecorder {
        val time=AtomicLong(1000)
        return DiagnosticRecorder(File(root,"logs"),{1_700_000_000_000L+time.get()},{time.incrementAndGet()},config,before)
    }
    private fun text(snapshot: DiagnosticSnapshot) = snapshot.files.joinToString("") { it.readText() }

    @Test fun ordinaryVoiceRequestsKeepOutcomesWithoutCollectingPerformance() = withRoot { root ->
        recorder(root).use { log ->
            val sink=log.voiceRequestSink()
            var resourceReads=0
            fun play() {
                val trace=VoiceTrace(sink,{100L},{resourceReads++; emptyMap()},"system","ride",8,null,null)
                trace.stage("first_audio")
                trace.finish("completed")
            }
            play()
            assertEquals(0,resourceReads)
            log.detailed=true
            play()
            assertEquals(2,resourceReads)
            log.detailed=false
            play()
            assertEquals(2,resourceReads)
            val rows=log.snapshot(File(root,"snapshot")).files.flatMap { it.readLines() }
            assertEquals(3,rows.count { it.contains("\"action\":\"result\"") })
            assertEquals(1,rows.count { it.contains("\"action\":\"first_audio\"") })
        }
    }

    @Test fun voiceComparisonAndPlaybackSurviveTheExportFieldLimit() = withRoot { root ->
        recorder(root).use { log ->
            log.detailed=true
            val trace=VoiceTrace(log,{100L},{emptyMap()},"custom","preview",28,"zipvoice",null)
            val metrics=voiceNumberKeys.associateWith { 12L } + mapOf(
                "executionProvider" to "cpu","accelerationDecision" to "cpu4_enabled","threads" to 4L,
                "cpuBenchmarkMs" to 1000L,"cpu4BenchmarkMs" to 680L,"privateText" to "never saved")
            trace.stage("first_audio",metrics)
            trace.stage("play_start")
            trace.finish("completed")
            val events=text(log.snapshot(File(root,"export"))).lineSequence()
            for(action in listOf("first_audio","result")) {
                val row=events.first { it.contains("\"action\":\"$action\"") }
                for(field in listOf("\"executionProvider\":\"cpu\"","\"threads\":4",
                    "\"cpuBenchmarkMs\":1000","\"cpu4BenchmarkMs\":680")) assertTrue(field,row.contains(field))
                assertFalse(row.contains("privateText"))
                if(action=="result") for(field in listOf("\"outcome\":\"completed\"","\"loadMs\":",
                    "\"synthesisMs\":","\"firstAudioMs\":","\"playbackMs\":")) assertTrue(field,row.contains(field))
            }
        }
    }

    @Test fun localDeviceIdsStayStableThroughClearAndRestartWithoutExportingKey() = withRoot { root ->
        val raw="AA:BB:CC:DD:EE:01"
        val first=recorder(root)
        first.event("ble","select",mapOf("address" to raw,"name" to "4iiii $raw","deviceName" to "AABBCCDDEE01",
            "nested" to mapOf(raw to raw.lowercase())))
        val one=text(first.snapshot(File(root,"export1")))
        assertFalse(one.contains(raw,true));assertFalse(one.contains("AABBCCDDEE01",true));assertTrue(one.contains("4iiii device-"))
        val device=Regex("device-[a-f0-9]{16}").find(one)!!.value
        first.clear();first.close()
        recorder(root).use { next ->
            next.event("ble","select",mapOf("address" to raw.lowercase()))
            val snapshot=next.snapshot(File(root,"export2"))
            assertTrue(text(snapshot).contains(device))
            assertTrue(snapshot.files.all { it.extension=="jsonl" })
            assertFalse(snapshot.files.any { it.name.contains("key") })
        }
    }

    @Test fun rotationKeepsOnlyBoundedLatestCompleteJsonLinesAndSnapshotIsIndependent() = withRoot { root ->
        recorder(root,DiagnosticConfig(fileBytes=1024,fileCount=3)).use { log ->
            repeat(80) { log.event("ride","tick",mapOf("marker" to "record-$it","payload" to "a".repeat(120))) }
            val snapshot=log.snapshot(File(root,"export"))
            assertTrue(snapshot.files.size<=3)
            assertTrue(snapshot.files.all { it.length()<=1024 && it.readText().endsWith("\n") })
            assertTrue(text(snapshot).contains("record-79"));assertFalse(text(snapshot).contains("record-0\""))
            val frozen=text(snapshot)
            log.clear()
            assertEquals(frozen,text(snapshot));assertEquals(0,log.info().files)
        }
    }

    @Test fun blockedStorageDropsBoundedQueueWithoutBlockingProducerAndAccountsLoss() = withRoot { root ->
        val entered=CountDownLatch(1);val release=CountDownLatch(1)
        val log=recorder(root,DiagnosticConfig(queueCapacity=2)) { entered.countDown();release.await(5,TimeUnit.SECONDS) }
        try {
            log.event("test","first")
            assertTrue(entered.await(2,TimeUnit.SECONDS))
            val began=System.nanoTime()
            repeat(100) { log.event("test","overflow",mapOf("value" to it)) }
            assertTrue("Producer waited for storage",TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-began)<1000)
            assertTrue(log.info().queued<=2);assertTrue(log.info().dropped>=98)
            release.countDown()
            val snapshot=log.snapshot(File(root,"export"))
            assertTrue(text(snapshot).contains("diagnosticDroppedTotal"))
            assertTrue(snapshot.info.dropped>=98)
        } finally { release.countDown();log.close() }
    }

    @Test fun anomalyFieldsAreFrozenAndEscapedWithRawRemovedInNormalMode() = withRoot { root ->
        val entered=CountDownLatch(1);val release=CountDownLatch(1)
        val log=recorder(root,before={entered.countDown();release.await(5,TimeUnit.SECONDS)})
        try {
            log.detailed=false
            val fields=mutableMapOf<String,Any?>("rawHex" to "SECRET_PACKET","powerW" to 237,"label" to "a\n\"b\\c")
            log.event("ble","invalid_packet",fields)
            assertTrue(entered.await(2,TimeUnit.SECONDS));fields["powerW"]=999
            release.countDown()
            val output=text(log.snapshot(File(root,"export")))
            assertFalse(output.contains("SECRET_PACKET"));assertFalse(output.contains("rawHex"))
            assertTrue(output.contains("\"powerW\":237"));assertFalse(output.contains("\"powerW\":999"))
            assertEquals(1,output.lineSequence().filter { it.isNotBlank() }.count())
            assertTrue(output.contains("a\\n\\\"b\\\\c"))
        } finally { release.countDown();log.close() }
    }

    @Test fun normalModeSummarizesRoutineReadingsByRideAndKeepsAnomaliesAndDetailedPackets() = withRoot { root ->
        val now = AtomicLong(0L)
        DiagnosticRecorder(File(root, "logs"), now::get, now::get).use { log ->
            assertFalse(log.captureDetails)
            log.setRide(40L)
            repeat(32) {
                now.set(it * 1000L)
                log.event("ble", "notification", mapOf("role" to "power", "rawHex" to "OMIT"))
                log.event("ride", "sample")
            }
            log.event("location", "fix_rejected", mapOf("reason" to "accuracy"))
            log.setRide(41L)
            log.event("sensor", "pressure")
            log.detailed = true
            log.event("ble", "notification", mapOf("role" to "power", "rawHex" to "CAFE"))
            val rows = text(log.snapshot(File(root, "export"))).lines().filter(String::isNotBlank)
            assertEquals(5, rows.size)
            val summaries = rows.filter { it.contains("\"action\":\"sample_summary\"") }
            assertEquals(3, summaries.size)
            for (count in listOf(30, 2)) assertTrue(summaries.any {
                it.contains("\"rideId\":40") && it.contains("\"power.notification\":$count,") && it.contains("\"ride.sample\":$count}")
            })
            assertTrue(summaries.any { it.contains("\"rideId\":41") && it.contains("\"sensor.pressure\":1") })
            assertTrue(rows.any { it.contains("fix_rejected") && it.contains("accuracy") })
            assertTrue(rows.none { it.contains("OMIT") })
            assertTrue(rows.any { it.contains("CAFE") })
        }
    }

    @Test fun exportFlushesPartialSummaryAndClearForgetsPendingCounts() = withRoot { root ->
        recorder(root).use { log ->
            log.event("ride", "live")
            log.clear()
            log.event("location", "fix_received")
            val snapshot=log.snapshot(File(root, "export"))
            assertFalse(text(snapshot).contains("ride.live"))
            assertTrue(text(snapshot).contains("\"location.fix_received\":1"))
            assertEquals(snapshot.files.sumOf { it.length() }, snapshot.info.bytes)
            assertEquals(text(snapshot),text(log.snapshot(File(root, "again"))))
        }
    }

    @Test fun storageFailureNeverEscapesEventOrKillsMaintenanceWorker() = withRoot { root ->
        File(root,"logs").writeText("directory is unavailable")
        recorder(root).use { log ->
            log.event("ride","tick",mapOf("power" to 123))
            assertTrue(log.flush())
            assertTrue(log.info().writeErrors>0)
        }
    }

    @Test fun crashIsBoundedRedactedAndAvailableToTheNextProcessSession() = withRoot { root ->
        recorder(root).use { log ->
            log.setRide(42)
            val failure=IllegalStateException("device AA:BB:CC:DD:EE:01 failed\n"+"x".repeat(10_000))
            log.crash("main",failure)
        }
        recorder(root).use { restored ->
            val snapshot=restored.snapshot(File(root,"export"))
            val output=text(snapshot)
            assertTrue(snapshot.files.any { it.name=="crash-last.jsonl" })
            assertTrue(output.contains("\"rideId\":42"));assertTrue(output.contains("IllegalStateException"))
            assertFalse(output.contains("AA:BB:CC:DD:EE:01"));assertTrue(output.length<12_000)
        }
    }

    @Test fun concurrentProducersRetainStrictSequenceAndPacketHexHasHardCap() = withRoot { root ->
        recorder(root).use { log ->
            val workers=List(4) { thread -> Thread { repeat(100) { log.event("concurrent","record",mapOf("thread" to thread)) } }.also { it.start() } }
            workers.forEach { it.join() }
            val output=text(log.snapshot(File(root,"export")))
            val sequence=Regex("\"seq\":(\\d+)").findAll(output).map { it.groupValues[1].toLong() }.toList()
            assertEquals(400,sequence.size);assertTrue(sequence.zipWithNext().all { (a,b) -> b>a })
            assertEquals("0001FEFF",diagnosticHex(byteArrayOf(0,1,-2,-1)))
            assertEquals(1024,diagnosticHex(ByteArray(10_000)).length)
        }
    }
}
