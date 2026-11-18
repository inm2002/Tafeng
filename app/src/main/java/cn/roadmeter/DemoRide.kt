package cn.roadmeter

import kotlin.math.*

/** Generated only by an explicit user action. Every sensor, terrain and weather value is synthetic. */
internal data class DemoRideData(
    val key: String, val title: String, val startMs: Long, val endMs: Long,
    val activeSeconds: Long, val distanceM: Double, val ascentM: Double,
    val samples: List<Sample>, val laps: List<Lap>, val events: List<RideEvent>,
    val profile: RiderPhysicsProfile
)

internal object DemoRides {
    const val KEY = "westlake-long-ride-v1"
    const val TITLE = "模拟 · 3小时长途"
    const val DURATION_SECONDS = 10_800
    private val pauses = listOf(2700 to 2880, 7200 to 7440)

    /** Blocking database work: caller dispatches onto IO. Existing demo is opened, never duplicated. */
    fun create(store: Store): Long = store.demoRideId(KEY) ?: store.importDemo(generate(
        System.currentTimeMillis() - DURATION_SECONDS * 1000L))

    /** Pure deterministic generator; no sleep, network, device state, random data or writes. */
    fun generate(startMs: Long): DemoRideData {
        val profile = RiderPhysicsProfile(68.0, 9.5, .31, .004, .97)
        val route = DemoRoute()
        val samples = ArrayList<Sample>(10_380)
        val events = buildList {
            add(RideEvent(startMs,true))
            pauses.forEach { (from,to) -> add(RideEvent(startMs+from*1000L,false));add(RideEvent(startMs+to*1000L,true)) }
            add(RideEvent(startMs+DURATION_SECONDS*1000L,false))
        }
        var physicalDistance = 0.0
        var recordedDistance = 0.0
        var ascent = 0.0
        var previous = route.at(0.0)
        var previousGrade = 0.0
        var previousSpeed = 0.0
        var previousGps = true
        var heart = 112.0
        var segment = 1
        for (second in 1..DURATION_SECONDS) {
            // A sample at the pause boundary represents the second that just finished.
            if (pauses.any { second > it.first && second <= it.second }) {
                heart += (102.0-heart)/35.0
                continue
            }
            if (pauses.any { second == it.second+1 }) { segment++;previousSpeed=0.0 }
            val ramp = pauses.minOf { (from,to) ->
                when { second<=from -> ((from-second+1)/16.0).coerceIn(.12,1.0)
                    second>to -> ((second-to)/18.0).coerceIn(.12,1.0)
                    else -> 1.0 }
            }.coerceAtMost((second/22.0).coerceAtLeast(.12))
            val sprint = second in 1200..1224 || second in 5200..5229 || second in 9600..9624
            val speed = ((28.9+3.2*sin(second/113.0)+1.4*sin(second/29.0)-previousGrade*1.1+
                if(sprint) 11.0 else 0.0).coerceIn(16.0,54.0)*ramp).coerceAtLeast(2.0)
            val travelled = speed/3.6
            physicalDistance += travelled
            val location = route.at(physicalDistance)
            val grade = (location.altitude-previous.altitude)/travelled*100
            ascent += (location.altitude-previous.altitude).coerceAtLeast(0.0)
            val heading = bearing(previous.lat,previous.lon,location.lat,location.lon)
            val gps = second !in 4800..4860
            // A GNSS outage does not create a straight bridge or backfill unobserved distance.
            if(gps && previousGps) recordedDistance += travelled
            val temperature = 19.2+3.1*sin(second*PI/DURATION_SECONDS)
            val pressure = 1015.2*exp(-location.altitude/8434.5)+.15*sin(second/57.0)
            val modelPressure = 1017.0*exp(-location.altitude/8434.5)+.6*sin(second/1800.0)
            val windSpeed = 2.1+1.7*sin(second/1500.0).pow(2)
            val windFrom = (350.0+second/25.0)%360
            val estimate = estimateResistancePower(speed,grade,heading,windSpeed,windFrom,profile,temperature,pressure)
            val acceleration = (speed-previousSpeed)/3.6
            val accelerationWatts = (profile.riderMassKg+profile.bikeMassKg)*speed/3.6*acceleration/profile.driveEfficiency
            val effort = ((estimate?.steadyPowerWatts ?: 180.0)+accelerationWatts+11*sin(second/7.0)+
                if(sprint) 190.0 else 0.0).roundToInt().coerceIn(0,980)
            val coast = grade < -2.7 && !sprint
            val watts = if(coast) 0 else effort
            heart += ((107.0+watts*.17).coerceIn(107.0,183.0)-heart)/35.0
            val powerConnected = second !in 3600..3659 && second !in 9200..9239
            val heartConnected = second !in 6100..6160
            samples.add(Sample(
                timeMs=startMs+second*1000L,elapsedSec=second.toLong(),distanceM=recordedDistance,
                speedKmh=speed.takeIf { gps },grade=grade.takeIf { gps },altitudeM=location.altitude,
                power=watts.takeIf { powerConnected },
                cadence=(if(coast) 0 else (84+7*sin(second/23.0)+if(sprint) 18 else 0).roundToInt()).takeIf { powerConnected },
                hr=(heart+1.4*sin(second/19.0)).roundToInt().takeIf { heartConnected },
                lat=location.lat.takeIf { gps },lon=location.lon.takeIf { gps },segment=segment,
                pressureHpa=pressure,temperatureC=temperature,weatherPressureHpa=modelPressure,
                windSpeedMps=windSpeed,windFromDegrees=windFrom,weatherCode=if(second<5400) 2 else 3,
                weatherTimeMs=startMs+(second/900)*900_000L,weatherSource="模拟天气",headingDeg=heading.takeIf { gps },
                headwindMps=estimate?.headwindMps?.takeIf { gps },estimatedPowerW=estimate?.steadyPowerWatts?.takeIf { gps }
            ))
            previous=location;previousGrade=grade;previousSpeed=speed;previousGps=gps
        }
        val laps = (1..4).map { number ->
            val from=(number-1)*2700;val to=number*2700
            val before=samples.lastOrNull { it.elapsedSec<=from }?.distanceM ?: 0.0
            val after=samples.lastOrNull { it.elapsedSec<=to }?.distanceM ?: before
            Lap(number,startMs+from*1000L,startMs+to*1000L,after-before,(to-from).toLong(),
                samples.count { it.elapsedSec>from && it.elapsedSec<=to }.toLong())
        }
        return DemoRideData(KEY,TITLE,startMs,startMs+DURATION_SECONDS*1000L,samples.size.toLong(),
            recordedDistance,ascent,samples,laps,events,profile)
    }

    private fun bearing(lat1: Double,lon1: Double,lat2: Double,lon2: Double): Double {
        val a=Math.toRadians(lat1);val b=Math.toRadians(lat2);val delta=Math.toRadians(lon2-lon1)
        return (Math.toDegrees(atan2(sin(delta)*cos(b),cos(a)*sin(b)-sin(a)*cos(b)*cos(delta)))+360)%360
    }
}

private data class DemoLocation(val lat: Double,val lon: Double,val altitude: Double)

/** Approximate West Lake / Longjing illustration, NOT road routing or actual elevation data. */
private class DemoRoute {
    private val nodes=listOf(
        DemoLocation(30.230894,120.139693,14.0),DemoLocation(30.2305,120.1325,18.0),
        DemoLocation(30.2268,120.1258,38.0),DemoLocation(30.2247,120.1183,90.0),
        DemoLocation(30.2258,120.1115,150.0),DemoLocation(30.2324,120.1087,220.0),
        DemoLocation(30.2390,120.1135,145.0),DemoLocation(30.2440,120.1198,60.0),
        DemoLocation(30.249142,120.131966,18.0),DemoLocation(30.253233,120.130764,12.0),
        DemoLocation(30.2580,120.1378,15.0),DemoLocation(30.2590,120.1448,17.0),
        DemoLocation(30.2538,120.1550,18.0),DemoLocation(30.2441,120.1589,16.0),
        DemoLocation(30.2358,120.1533,14.0),DemoLocation(30.2308,120.1451,12.0),
        DemoLocation(30.230894,120.139693,14.0)
    )
    private val lengths=nodes.zipWithNext { a,b ->
        val x=Math.toRadians(b.lon-a.lon)*cos(Math.toRadians((a.lat+b.lat)/2))
        val y=Math.toRadians(b.lat-a.lat)
        hypot(x,y)*6_371_000
    }
    private val cumulative=lengths.runningFold(0.0) { sum,n -> sum+n }
    fun at(distance: Double): DemoLocation {
        val offset=distance%cumulative.last()
        val index=(cumulative.binarySearch(offset).let { if(it>=0) it else -it-2 }).coerceIn(0,lengths.lastIndex)
        val share=(offset-cumulative[index])/lengths[index]
        val a=nodes[index];val b=nodes[index+1]
        val smooth=(1-cos(share*PI))/2
        return DemoLocation(a.lat+(b.lat-a.lat)*share,a.lon+(b.lon-a.lon)*share,a.altitude+(b.altitude-a.altitude)*smooth)
    }
}
