package cn.roadmeter

/** Read-only snapshot shared by the dashboard, voice service and notification. */
data class Live(
    val state: String="idle",val rideId: Long?=null,val startMs: Long=0,
    val elapsedSec: Long=0,val movingSec: Long=0,val distanceM: Double=0.0,val ascentM: Double=0.0,
    val speedKmh: Double?=null,val grade: Double?=null,val altitudeM: Double?=null,
    val power: Int?=null,val power3s: Int?=null,val cadence: Int?=null,val hr: Int?=null,
    val lapNumber: Int=1,val gps: GpsSignal=GpsSignal.Waiting,val altitudeSource: String="无海拔数据",
    val lapMovingSec: Long=0,val lapDistanceM: Double=0.0,val lapAvgPower: Double?=null,
    val lapAvgHr: Double?=null,val recentAltitude: List<Double> = emptyList(),
    val rideAvgSpeedKmh: Double?=null,val rideAvgPower: Double?=null,val rideAvgHr: Double?=null,
    val powerMax: Int?=null,val speedMax: Double?=null,
    val recentPowerSeries: List<Int?> = emptyList(),val recentSpeedSeries: List<Double?> = emptyList(),
    val recentEstimateSeries: List<Double?> = emptyList(),
    val rideAvgEstimate:Double?=null,val ridePeakEstimate:Double?=null,
    val pressureHpa:Double?=null,val hasBarometer:Boolean=false,val headingDeg:Double?=null,
    val weather:WeatherSnapshot?=null,val weatherStatus:String="等待定位",val weatherRefreshing:Boolean=false,
    val headwindMps:Double?=null,val estimatedPowerW:Double?=null,val weatherApplicable:Boolean=false,
    val estimatedWithStandardDensity:Boolean=false,
    val battery:BatterySample?=null,val batteryUsage:BatterySummary?=null,val weatherQuotaNotice:String?=null,
    val weatherQuotaRideNotice:String?=null,
    val cadencePacketMs:Long?=null,val powerPacketMs:Long?=null,val fixMeasurementMs:Long=0L,
    val fixReceivedMs:Long=0L,val publishedMs:Long=0L,
    val fixPublishedMs:Long=0L,val cadencePublishedMs:Long=0L,val powerPublishedMs:Long=0L,
    val estimate3:Double?=null,val estimate30:Double?=null,val hasClimbData:Boolean=false,val personalFactor:Boolean=false,
    val powerBatteryPercent:Int?=null,val heartBatteryPercent:Int?=null, val preferPowerEstimate:Boolean=false,
    val recordedSpeedKmh:Double?=speedKmh,
    val speedObservedMs:Long=0L,val speedReceivedMs:Long=0L,val speedPublishedMs:Long=0L,
    val estimateGeneratedMs:Long?=null,val estimatePublishedMs:Long=0L,
    val estimateMissing:String?=null,val heightMissing:String?=null,
    val recordingError:String?=null,
    val operationPending: Boolean = false,
    val lapMovingMs:Long?=null,
    val pausedMotion:Boolean=false,
    val endurance:PhoneEndurance?=null
) {
    val gpsStatus get()=gps.label
}
