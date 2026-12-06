package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DiagnosticScopeTest {
    @Test fun lateVoiceCallbacksKeepTheOriginalRideInBothLoggingModes() {
        for (detailed in listOf(false,true)) {
            val root=Files.createTempDirectory("voice-ride").toFile()
            try {
                DiagnosticRecorder(File(root,"logs"),{9000L},{900L}).use { log ->
                    log.detailed=detailed
                    log.setRide(7,1000)
                    val ending=log.voiceRequestSink()
                    ending.event("voice","request")
                    log.setRide(null)
                    ending.event("voice","play_start")
                    log.setRide(8,8000)
                    ending.event("voice","result", mapOf("outcome" to "completed"))
                    log.voiceRequestSink().event("voice","new_request")
                    val lines=log.snapshot(File(root,"snapshot")).files.flatMap { it.readLines() }
                    for (action in listOf("request","play_start","result","new_request")) {
                        val row=lines.single { it.contains("\"action\":\"$action\"") }
                        val original=action!="new_request"
                        assertTrue(row,row.contains(if(original) "\"rideId\":7" else "\"rideId\":8"))
                        assertTrue(row,row.contains(if(original) "\"rideStartMs\":1000" else "\"rideStartMs\":8000"))
                    }
                }
            } finally { root.deleteRecursively() }
        }
    }

    @Test fun historicalReviewUsesOriginalRideStartWithoutChangingLiveOwnershipOrWritingInNormalMode() {
        val root=Files.createTempDirectory("ride-log-owner").toFile()
        try {
            DiagnosticRecorder(File(root,"logs"),{9000L},{900L}).use { log ->
                log.appVersionName="1.2";log.appVersionCode=22
                log.setRide(7,7000)
                log.eventForRide(4,"segment","off",emptyMap(),4000)
                log.detailed=true
                log.eventForRide(4,"segment","review_finished",mapOf("definitionCount" to 1,"routeName" to "PRIVATE"),4000)
                log.event("ride","live_marker",mapOf("value" to 1))
                val lines=log.snapshot(File(root,"copy")).files.flatMap {it.readLines()}
                val historical=lines.single {it.contains("review_finished")}
                assertTrue(historical.contains("\"rideId\":4") && historical.contains("\"rideStartMs\":4000"))
                assertTrue(historical.contains("\"build\":22") && historical.contains("\"appVersion\":\"1.2\""))
                assertFalse(historical.contains("PRIVATE"));assertTrue(historical.contains("definitionCount"))
                val live=lines.single {it.contains("live_marker")}
                assertTrue(live.contains("\"rideId\":7") && live.contains("\"rideStartMs\":7000"))
                assertFalse(lines.any { it.contains("\"action\":\"off\"") })
            }
        } finally {root.deleteRecursively()}
    }

    @Test fun anchoredEventsCanFollowTheRideAndLegacyRowsRequireMatchingIdentityAndTime() {
        val p=DiagnosticRidePeriod(7,1000,5000)
        assertTrue(p.owns(7,1000,80_000))
        assertFalse(p.owns(7,900,2000))
        assertTrue(p.owns(7,null,1000))
        assertTrue(p.owns(7,null,5000))
        assertFalse(p.owns(7,null,5001))
        assertFalse(p.owns(7,null,null))
        assertFalse(p.owns(8,1000,2000))
        assertFalse(p.owns(null,null,2000))
    }

    @Test fun traceAllowsMeasurementsAndStableReferencesAndExcludesUnreviewedPayloads() {
        val id="19b11ea4-53fc-46df-b1b2-bd985cad42be"
        val fields=mapOf("reference" to id,"revision" to "2:-12345","cueId" to "bend-42",
            "cueDistanceM" to 80.0,"confirmed" to true,"reason" to "手动暂停",
            "geometry" to listOf(1.2,3.4),"roadName" to "PRIVATE","source" to "PRIVATE/location",
            "remainingM" to "PRIVATE","coordinates" to mapOf("lat" to 1),"undocumented" to "PRIVATE")
        val clean=routeDiagnosticFields(fields)
        assertEquals(setOf("reference","revision","cueId","cueDistanceM","confirmed","reason"),clean.keys)
    }

    @Test fun coordinateAliasesAreRedactedWhileAccuracyAndTimingRemainAvailable() {
        for(key in listOf("gpsLatE7","destination_lng","centerLongitude","coordinates","requestedLat","bounds","tileY",
            "routePoints","placeLabel","landmark","nextCueName","error","causeMessage"))assertTrue(key,privateDiagnosticKey(key))
        for(key in listOf("horizontalAccuracyM","lateralM","latencyMs","headingDeg","pressureHpa","gateDistanceM",
            "screen","fixObservedMs","reference","revision","note"))assertFalse(key,privateDiagnosticKey(key))
    }
}
