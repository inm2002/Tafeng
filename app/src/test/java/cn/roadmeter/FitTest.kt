package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class FitTest {
    private val start = 1_700_000_000_000L
    private fun at(second: Int) = start + second * 1000L
    private val ride = Ride(123, start, at(120), 120, 90, 500.0, 3.0, 150.0, 220, 140.0, 156, 36.0, "saved")
    private val laps = listOf(
        Lap(1, start, at(75), 250.0, 75, 45),
        Lap(2, at(75), at(120), 250.0, 45, 45)
    )
    private val events = listOf(
        RideEvent(start, true), RideEvent(at(30), false), RideEvent(at(60), true), RideEvent(at(120), false)
    )

    // Independent wire reader for the normal little-endian, scalar activity messages we emit.
    private fun fields(bytes: ByteArray): Map<Int, List<Map<Int, Long>>> {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val header = buffer.get().toInt()
        val length = buffer.getInt(4)
        assertEquals(bytes.size, header + length + 2)
        assertEquals(".FIT", String(bytes, 8, 4, Charsets.US_ASCII))
        buffer.position(header)
        val definitions = mutableMapOf<Int, Pair<Int, List<Pair<Int, Int>>>>()
        val messages = mutableMapOf<Int, MutableList<Map<Int, Long>>>()
        fun u8() = buffer.get().toInt() and 255
        while (buffer.position() < header + length) {
            val id = u8()
            if (id and 0x40 != 0) {
                assertEquals(0, u8())
                assertEquals(0, u8())
                val global = buffer.short.toInt() and 0xffff
                val schema = List(u8()) {
                    val field = u8()
                    val width = u8()
                    u8() // raw FIT base-type identifier
                    field to width
                }
                definitions[id and 15] = global to schema
            } else {
                val (global, schema) = definitions.getValue(id)
                val values = schema.associate { (field, width) ->
                    var value = 0L
                    repeat(width) { value = value or (u8().toLong() shl (it * 8)) }
                    field to value
                }
                messages.getOrPut(global) { mutableListOf() }.add(values)
            }
        }
        assertEquals(header + length, buffer.position())
        return messages
    }

    @Test fun twoLapRideWithPauseAndSensorGaps() {
        val samples = listOf(
            Sample(at(5), 5, 30.0, 21.6, 1.25, 12.0, 180, 83, 130, 31.22, 121.50, 1),
            Sample(at(25), 25, 135.0, 18.0, -2.4, 10.8, 0, 0, 134, 31.2202, 121.501, 1),
            Sample(at(65), 65, 170.0, null, null, null, null, null, null, null, null, 2),
            Sample(at(75), 75, 250.0, 28.8, 5.0, 13.8, 200, 88, 140, 31.2203, 121.502, 2),
            Sample(at(115), 115, 500.0, 36.0, -3.6, 6.8, 220, 93, 156, 31.2204, 121.505, 2)
        )
        val bytes = Fit.encode(ride, samples, laps, events)
        val messages = fields(bytes)
        assertEquals(listOf(180L, 0L, 65535L, 200L, 220L), messages.getValue(20).map { it[7] })
        assertEquals(listOf(0L, 4L, 0L, 4L), messages.getValue(21).map { it[1] })
        assertEquals(listOf(45000L, 45000L), messages.getValue(19).map { it[8] })
        val session = messages.getValue(18).single()
        assertEquals(120000L, session[7])
        assertEquals(90000L, session[8])
        assertEquals(50000L, session[9])
        assertEquals(2L, session[26])
        assertEquals(1, messages.getValue(34).size)

        val file = File(System.getProperty("fit.sample.path") ?: "build/fit-test/two-laps.fit")
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
    }

    @Test fun immediatelyFinishedRideExportsItsRecordedDistance() {
        val empty = ride.copy(endMs = at(0), elapsedSec = 0, movingSec = 0, distanceM = 0.0)
        val zeroLap = listOf(Lap(1, start, start, 0.0, 0, 0))
        val msgs = fields(Fit.encode(empty, emptyList(), zeroLap, listOf(RideEvent(start, true), RideEvent(start, false))))
        val row = msgs.getValue(20).single()
        assertEquals(0L, row[5])
        assertEquals(65535L, row[7])
        assertEquals(0x7fffffffL, row[0])
    }

    @Test fun stopBetweenTicksExportsTheFinalPositionWithoutExtendingTimerOrRepeatingPower() {
        val end=at(10)+502
        val finalRide=ride.copy(endMs=end,elapsedSec=10,movingSec=10,exactActiveMs=10_502,distanceM=80.0)
        val tick=Sample(at(10)+50,10,72.0,28.8,null,null,240,84,148,0.0,0.0005,1,
            fixObservedMs=at(9)+500,horizontalAccuracyM=3.0)
        val tail=Sample(end,10,80.0,31.2,null,null,null,null,null,0.0,0.0006,1,
            fixObservedMs=at(10)+500,horizontalAccuracyM=3.0)
        val samples=recordedSlots(sequenceOf(tick,tail)).toList()
        val messages=fields(Fit.encode(finalRide,samples,listOf(Lap(1,start,end,80.0,10,10)),
            listOf(RideEvent(start,true),RideEvent(end,false,"finish"))))
        val record=messages.getValue(20).single()
        assertEquals(7158L,record[1])
        assertEquals(8000L,record[5])
        assertEquals(240L,record[7])
        assertEquals(84L,record[4])
        assertEquals(148L,record[3])
        assertEquals(10_502L,messages.getValue(19).single()[8])
        assertEquals(10_502L,messages.getValue(18).single()[8])
        assertEquals(listOf(0L,4L),messages.getValue(21).map { it[1] })
    }

    @Test fun twoBlocksSharingAFitSecondPreserveBothPositionsAndOnlyOneSensorReading() {
        val end=start+2560
        val quick=ride.copy(endMs=end,elapsedSec=2,movingSec=2,exactActiveMs=2330,distanceM=80.0)
        val first=Sample(at(2),2,80.0,28.8,null,null,240,84,148,0.0,0.0005,1,
            fixObservedMs=start+1500,horizontalAccuracyM=3.0)
        val next=Sample(end,2,80.0,15.0,null,null,null,null,null,0.0,0.0006,2,
            fixObservedMs=start+2460,horizontalAccuracyM=3.0)
        val positions=recordedSlots(sequenceOf(first,next)).toList()
        val messages=fields(Fit.encode(quick,positions,listOf(Lap(1,start,end,80.0,2,2)),
            listOf(RideEvent(start,true),RideEvent(start+2120,false,"manual"),
                RideEvent(start+2350,true),RideEvent(end,false,"finish"))))
        assertEquals(listOf(240L,65535L),messages.getValue(20).map { it[7] })
        assertEquals(listOf(5965L,7158L),messages.getValue(20).map { it[1] })
        assertEquals(listOf(0L,4L,0L,4L),messages.getValue(21).map { it[1] })
        assertEquals(2330L,messages.getValue(19).single()[8])
        assertEquals(2330L,messages.getValue(18).single()[8])
    }

    @Test fun manualTakeoverOfAnAutomaticPauseDoesNotExportAnExtraTimerStop() {
        val takeover=events.take(2)+RideEvent(at(50),false,"manual")+events.drop(2)
        assertArrayEquals(Fit.encode(ride,emptyList(),laps,events), Fit.encode(ride,emptyList(),laps,takeover))
    }

    @Test fun subsecondTimerAndLapBoundariesAreKeptAndMissingGpsDoesNotProduceZeroSpeed() {
        val end=start+1950
        val short=ride.copy(endMs=end,elapsedSec=1,movingSec=0,exactActiveMs=600,
            distanceM=0.0,ascentM=0.0,maxSpeedKmh=null)
        val rows=listOf(Sample(start+120,0,0.0,null,null,null,120,70,110,null,null,1))
        val changes=listOf(RideEvent(start,true),RideEvent(start+400,false),RideEvent(start+1750,true),RideEvent(end,false))
        val parts=listOf(Lap(1,start,start+300,0.0,0,0),Lap(2,start+300,end,0.0,1,0))
        val output=fields(Fit.encode(short,rows,parts,changes))
        val sessions=output.getValue(18).single()
        assertEquals(1950L,sessions[7]); assertEquals(600L,sessions[8])
        assertEquals(65535L,sessions[14]); assertEquals(65535L,sessions[22])
        assertEquals(listOf(300L,300L),output.getValue(19).map {it[8]})
        assertEquals(65535L,output.getValue(20).single()[2])
    }
    @Test fun sessionPreservesRelativeHeightAndLeavesUnknownAscentMissing() {
        fun field(gain: Double, known: Boolean): Long? {
            val flat = ride.copy(ascentM = gain, hasClimbData = known)
            return fields(Fit.encode(flat, emptyList(), laps, events)).getValue(18).single()[22]
        }
        assertEquals(65535L, field(0.0, false))
        assertEquals(0L, field(0.0, true))
        assertEquals(27L, field(27.0, true))
    }
    @Test fun dateLineLongitudeAndMeasuredAverageSpeedEncode() {
        val one=listOf(Sample(at(5),5,30.0,21.6,null,null,null,null,null,31.22,180.0,1))
        val out=fields(Fit.encode(ride,one,laps,events))
        assertEquals(0x80000000L,out.getValue(20).single()[1])
        assertEquals(5556L,out.getValue(18).single()[14])
    }
}
