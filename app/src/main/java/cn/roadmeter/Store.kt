package cn.roadmeter

import android.content.Context
import android.database.Cursor
import android.database.SQLException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class Ride(
    val id: Long, val startMs: Long, val endMs: Long?, val elapsedSec: Long,
    val movingSec: Long, val distanceM: Double, val ascentM: Double, val avgPower: Double?,
    val maxPower: Int?, val avgHr: Double?, val maxHr: Int?, val maxSpeedKmh: Double?, val status: String,
    val exactActiveMs: Long?=null, val isSimulated: Boolean=false, val title: String?=null,
    val ftpAtStart:Int?=null, val storedKcal:Double?=null, val hasClimbData:Boolean?=null
) {
    fun recordedAscent(hasHeightSamples: Boolean): Double? =
        ascentM.takeIf { it > 0.0 || (hasClimbData ?: hasHeightSamples) }

    val timerMs get()=exactActiveMs ?: movingSec*1000
    val avgSpeedKmh get()=rideAverageSpeed(distanceM,timerMs,maxSpeedKmh)
    val recordedDistanceKm get()=(distanceM / 1000.0).takeIf { distanceM > 0.0 || maxSpeedKmh != null }
}
data class Sample(
    val timeMs: Long, val elapsedSec: Long, val distanceM: Double, val speedKmh: Double?,
    val grade: Double?, val altitudeM: Double?, val power: Int?, val cadence: Int?, val hr: Int?,
    val lat: Double?, val lon: Double?, val segment: Int,
    val pressureHpa: Double?=null, val temperatureC: Double?=null, val weatherPressureHpa: Double?=null,
    val windSpeedMps: Double?=null, val windFromDegrees: Double?=null, val weatherCode: Int?=null,
    val weatherTimeMs: Long?=null, val headingDeg: Double?=null, val headwindMps: Double?=null,
    val estimatedPowerW: Double?=null, val weatherSource: String?=null, val weatherText: String?=null, val cyclingEstimateW:Double?=null, val cumulativeAscentM:Double?=null,
    val fixObservedMs:Long?=null,val cadenceReceivedMs:Long?=null,val powerReceivedMs:Long?=null,val horizontalAccuracyM:Double?=null
)
data class Lap(
    val number: Int, val startMs: Long, val endMs: Long, val distanceM: Double,
    val elapsedSec: Long, val movingSec: Long
)
data class RideEvent(val timeMs: Long, val running: Boolean, val reason:String?=null)
internal data class Checkpoint(
    val id: Long, val start: Long, val last: Long, val elapsedMs: Long, val activeMs: Long,
    val distance: Double, val ascent: Double, val segment: Int,
    val lapNumber: Int, val lapStart: Long, val lapElapsed: Long,
    val lapActive: Long, val lapDistance: Double, val state: String, val hasClimbData:Boolean=false
)
private fun Cursor.doubleOrNull(index: Int) = if (isNull(index)) null else getDouble(index)
private fun Cursor.intOrNull(index: Int) = if (isNull(index)) null else getInt(index)
private fun Cursor.longOrNull(index:Int) = if(isNull(index)) null else getLong(index)

/** Minimal projection shared by incremental maps and route thumbnails. */
internal const val routeSampleColumns =
    "time,segment,lat,lon,rowid,elapsed,distance,speed,pressure,fixObservedMs,horizontalAccuracy,heading"

internal fun Cursor.routeSample() = Sample(
    timeMs = getLong(0), elapsedSec = getLong(5), distanceM = getDouble(6), speedKmh = doubleOrNull(7),
    grade = null, altitudeM = null, power = null, cadence = null, hr = null,
    lat = doubleOrNull(2), lon = doubleOrNull(3), segment = getInt(1),
    pressureHpa = doubleOrNull(8), fixObservedMs = longOrNull(9),
    horizontalAccuracyM = doubleOrNull(10), headingDeg = doubleOrNull(11)
)

internal const val rideDatabaseVersion = 12
private const val sampleInsert = """INSERT INTO samples(ride,time,elapsed,distance,speed,grade,alt,power,cadence,hr,lat,lon,segment,
    pressure,temperature,weatherPressure,windSpeed,windFrom,weatherCode,weatherTime,heading,headwind,estimatedPower,weatherSource,weatherText,cyclingEstimate,cumulativeAscent,
    fixObservedMs,cadenceReceivedMs,powerReceivedMs,horizontalAccuracy)
    VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)"""

class Store(context: Context) : SQLiteOpenHelper(context.applicationContext, "rides.sqlite", null, rideDatabaseVersion) {
    private val filesDir=context.applicationContext.filesDir
    private val segmentLibrary=CourseLibrary(java.io.File(context.applicationContext.filesDir,"personal-segments"))
    private val environmentColumns=linkedMapOf("pressure" to "REAL","temperature" to "REAL","weatherPressure" to "REAL",
        "windSpeed" to "REAL","windFrom" to "REAL","weatherCode" to "INTEGER","weatherTime" to "INTEGER",
        "heading" to "REAL","headwind" to "REAL","estimatedPower" to "REAL")
    private fun addEnvironmentColumns(db:SQLiteDatabase) {
        environmentColumns.forEach { (name,type) -> db.execSQL("ALTER TABLE samples ADD COLUMN $name $type") }
        db.execSQL("CREATE TABLE ride_context(ride INTEGER PRIMARY KEY REFERENCES rides(id) ON DELETE CASCADE,physics TEXT)")
    }
    private fun addDemoColumns(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE rides ADD COLUMN isSimulated INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE rides ADD COLUMN title TEXT")
        db.execSQL("ALTER TABLE rides ADD COLUMN demoKey TEXT")
        db.execSQL("CREATE UNIQUE INDEX demoIdentity ON rides(demoKey) WHERE demoKey IS NOT NULL")
    }
    private fun addBatteryTable(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE ride_battery(
            ride INTEGER NOT NULL REFERENCES rides(id) ON DELETE CASCADE,
            time INTEGER NOT NULL,rideElapsed INTEGER NOT NULL,monotonic INTEGER NOT NULL,session TEXT NOT NULL,
            level INTEGER,temperature REAL,plugged INTEGER,charging INTEGER,screenOn INTEGER NOT NULL,
            powerSave INTEGER NOT NULL,currentMa REAL)""")
        db.execSQL("CREATE INDEX batteryOrder ON ride_battery(ride,rideElapsed)")
    }
    private fun addRideSummaryColumns(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE rides ADD COLUMN ftpAtStart INTEGER")
        db.execSQL("ALTER TABLE rides ADD COLUMN energyKcal REAL")
    }
    private fun addWeatherDetails(db: SQLiteDatabase) {
        // SQLite supplies the default for pre-v6 rows without rewriting years of per-second samples.
        // Both insertion paths explicitly bind the source, including SQL NULL when weather is absent.
        db.execSQL("ALTER TABLE samples ADD COLUMN weatherSource TEXT DEFAULT ''")
        db.execSQL("ALTER TABLE samples ADD COLUMN weatherText TEXT")
    }
    private fun addRecordingTimeline(db:SQLiteDatabase) {
        db.execSQL("ALTER TABLE events ADD COLUMN reason TEXT")
        db.execSQL("ALTER TABLE rides ADD COLUMN stableSlots INTEGER NOT NULL DEFAULT 0")
        db.execSQL("UPDATE rides SET energyKcal=NULL WHERE energyKcal IS NOT NULL AND isSimulated=0")
    }
    init { setWriteAheadLoggingEnabled(true) }
    override fun onConfigure(db: SQLiteDatabase) { db.setForeignKeyConstraintsEnabled(true) }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE rides(
            id INTEGER PRIMARY KEY, start INTEGER NOT NULL, last INTEGER NOT NULL, elapsed INTEGER NOT NULL DEFAULT 0,
            active INTEGER NOT NULL DEFAULT 0, distance REAL NOT NULL DEFAULT 0, ascent REAL NOT NULL DEFAULT 0,
            segment INTEGER NOT NULL DEFAULT 1, lap INTEGER NOT NULL DEFAULT 1, lapStart INTEGER NOT NULL,
            lapElapsed INTEGER NOT NULL DEFAULT 0, lapActive INTEGER NOT NULL DEFAULT 0, lapDistance REAL NOT NULL DEFAULT 0,
            state TEXT NOT NULL, powerSum INTEGER DEFAULT 0, powerN INTEGER DEFAULT 0, powerMax INTEGER,
            hrSum INTEGER DEFAULT 0, hrN INTEGER DEFAULT 0, hrMax INTEGER, speedMax REAL
        )""")
        db.execSQL("""CREATE TABLE samples(
            ride INTEGER NOT NULL REFERENCES rides(id) ON DELETE CASCADE,time INTEGER,elapsed INTEGER,distance REAL,
            speed REAL,grade REAL,alt REAL,power INTEGER,cadence INTEGER,hr INTEGER,lat REAL,lon REAL,segment INTEGER)""")
        db.execSQL("CREATE INDEX sampleOrder ON samples(ride,time)")
        db.execSQL("""CREATE TABLE laps(
            ride INTEGER NOT NULL REFERENCES rides(id) ON DELETE CASCADE,number INTEGER,start INTEGER,
            `end` INTEGER,distance REAL,elapsed INTEGER,active INTEGER,PRIMARY KEY(ride,number))""")
        db.execSQL("""CREATE TABLE events(ride INTEGER NOT NULL REFERENCES rides(id) ON DELETE CASCADE,time INTEGER,running INTEGER)""")
        db.execSQL("CREATE INDEX eventOrder ON events(ride,time)")
        addEnvironmentColumns(db)
        addDemoColumns(db)
        addBatteryTable(db)
        addRideSummaryColumns(db)
        addWeatherDetails(db)
        addRecordingTimeline(db)
        addSegmentRecords(db)
        addClimbFields(db)
        addWarmupSource(db)
        addSegmentTiming(db)
        addSegmentReviews(db)
    }
    private fun addSegmentReviews(db:SQLiteDatabase) {
        db.execSQL("""CREATE TABLE segment_reviews(ride INTEGER NOT NULL REFERENCES rides(id) ON DELETE CASCADE,
            course TEXT NOT NULL, revision TEXT NOT NULL, PRIMARY KEY(ride,course))""")
    }
    private fun addSegmentTiming(db:SQLiteDatabase) {
        db.execSQL("ALTER TABLE segment_results ADD COLUMN ridingMs INTEGER")
        db.execSQL("ALTER TABLE segment_results ADD COLUMN interruption TEXT")
        db.execSQL("UPDATE segment_results SET ridingMs=`end`-start")
        for(column in listOf("fixObservedMs INTEGER","cadenceReceivedMs INTEGER","powerReceivedMs INTEGER","horizontalAccuracy REAL"))
            db.execSQL("ALTER TABLE samples ADD COLUMN $column")
    }
    private fun addWarmupSource(db:SQLiteDatabase) {
        db.execSQL("ALTER TABLE rides ADD COLUMN warmupManual INTEGER")
        // Old automatic boundaries always used an actual sample's timestamp. The editor used
        // a whole elapsed second. Preserve identifiable edits; ambiguous legacy values stay intact.
        db.execSQL("""UPDATE rides SET warmupManual=1 WHERE warmupEnd IS NOT NULL AND
            (challenge IS NULL OR ((warmupEnd-start)%1000=0 AND NOT EXISTS
            (SELECT 1 FROM samples WHERE ride=rides.id AND time=rides.warmupEnd)))""")
    }
    private fun addClimbFields(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE rides ADD COLUMN hasClimbData INTEGER")
        db.execSQL("ALTER TABLE samples ADD COLUMN cumulativeAscent REAL")
    }
    private fun addSegmentRecords(db:SQLiteDatabase) {
        db.execSQL("ALTER TABLE samples ADD COLUMN cyclingEstimate REAL")
        db.execSQL("ALTER TABLE rides ADD COLUMN challenge TEXT")
        db.execSQL("ALTER TABLE rides ADD COLUMN warmupEnd INTEGER")
        db.execSQL("ALTER TABLE rides ADD COLUMN estimateFactor REAL")
        db.execSQL("CREATE TABLE segment_results(ride INTEGER REFERENCES rides(id) ON DELETE CASCADE, course TEXT, name TEXT, start INTEGER, `end` INTEGER, PRIMARY KEY(ride,course,start))")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if(oldVersion !in 1 until rideDatabaseVersion || newVersion!=rideDatabaseVersion) throw IllegalStateException("无法识别的记录库版本 $oldVersion → $newVersion")
        if(oldVersion<2) addEnvironmentColumns(db)
        if(oldVersion<3) addDemoColumns(db)
        if(oldVersion<4) addBatteryTable(db)
        if(oldVersion<5) addRideSummaryColumns(db)
        if(oldVersion<6) addWeatherDetails(db)
        if(oldVersion<7) addRecordingTimeline(db)
        if(oldVersion<8) addSegmentRecords(db)
        if(oldVersion<9) addClimbFields(db)
        if(oldVersion<10) addWarmupSource(db)
        if(oldVersion<11) addSegmentTiming(db)
        if(oldVersion<12) addSegmentReviews(db)
    }
    private inline fun <T> tx(block: (SQLiteDatabase) -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try { val value = block(db); db.setTransactionSuccessful(); return value }
        finally { db.endTransaction() }
    }
    internal fun create(start: Long, ftpAtStart:Int=0, replacing:Long?=null, challenge:String?=null,
                        estimateFactor:Double=RidePowerEstimate.defaultFactor, profile:RiderPhysicsProfile?=null): Long = tx { db ->
        val values = android.content.ContentValues().apply {
            put("stableSlots",1);put("hasClimbData",0);put("challenge",challenge);put("estimateFactor",estimateFactor)
            put("ftpAtStart",ftpAtStart.coerceAtLeast(0))
            put("start",start); put("last",start); put("lapStart",start); put("state","recording")
        }
        val id = db.insertOrThrow("rides", null, values)
        db.execSQL("INSERT INTO events(ride,time,running) VALUES(?,?,1)", arrayOf(id,start))
        savePhysicsProfile(db,id,profile)
        if (replacing!=null && db.delete("rides","id=? AND state='paused'",arrayOf(replacing.toString()))!=1)
            throw SQLException("Could not replace the paused ride")
        id
    }

    internal fun previousPowerFactor(profile:RiderPhysicsProfile):Double {
        val ids=readableDatabase.rawQuery("SELECT id FROM rides WHERE state='saved' AND isSimulated=0 AND powerN>=120 ORDER BY start DESC LIMIT 24",null).use { c ->
            buildList { while(c.moveToNext()) add(c.getLong(0)) }
        }.filter { physicsProfile(it)==profile }.take(6).reversed()
        return choosePowerFactor(ids.map { id -> readSamples(id,null) { powerCalibrationErrors(it,profile) } })
    }
    internal fun factor(id:Long) = readableDatabase.rawQuery("SELECT estimateFactor FROM rides WHERE id=?",arrayOf(id.toString())).use { c ->
        if(c.moveToFirst()) c.doubleOrNull(0) else null
    }
    private fun saveSegment(db:SQLiteDatabase,id:Long,result:SegmentResult) {
        // Importing the same segment again can produce slightly different interpolated boundaries.
        // Two genuine passes of one segment can touch at a lap line, but cannot overlap.
        if(result.eligible)db.execSQL("""DELETE FROM segment_results WHERE ride=? AND course=?
            AND interruption IS NOT NULL AND start<? AND `end`>?""",arrayOf(id,result.id,result.end,result.start))
        db.execSQL("""INSERT INTO segment_results(ride,course,name,start,`end`,ridingMs,interruption)
            SELECT ?,?,?,?,?,?,? WHERE NOT EXISTS (
                SELECT 1 FROM segment_results WHERE ride=? AND course=? AND start<? AND `end`>?)""",
            arrayOf(id,result.id,result.name,result.start,result.end,result.ridingMs,result.interruption,id,result.id,result.end,result.start))
        if(result.eligible) refreshTargetWarmup(db,id,result.id)
    }

    private fun refreshTargetWarmup(db:SQLiteDatabase, ride:Long, course:String) {
        db.execSQL("""UPDATE rides SET warmupEnd=(SELECT MIN(start) FROM segment_results
            WHERE ride=? AND course=? AND interruption IS NULL AND `end`>start),warmupManual=0
            WHERE id=? AND challenge=? AND (warmupManual=0 OR warmupEnd IS NULL)""",arrayOf(ride,course,ride,course))
    }

    internal fun ridesNeedingSegmentReview(course:String,revision:String,onlyRide:Long?=null):List<Long> {
        val filter=if(onlyRide==null) "" else " AND r.id=?"
        val args=listOfNotNull(course,course,course,revision,onlyRide?.toString()).toTypedArray()
        return readableDatabase.rawQuery("""SELECT r.id FROM rides r WHERE r.state='saved'
            AND (r.isSimulated=0 OR r.challenge=? OR EXISTS (SELECT 1 FROM segment_results old WHERE old.ride=r.id AND old.course=?))
            AND NOT EXISTS (SELECT 1 FROM segment_reviews v WHERE v.ride=r.id AND v.course=? AND v.revision=?)
            $filter ORDER BY r.start DESC,r.id DESC""",args).use { c -> buildList { while(c.moveToNext()) add(c.getLong(0)) } }
    }

    private fun savedStart(db:SQLiteDatabase,id:Long):Long? =
        db.rawQuery("SELECT start FROM rides WHERE id=? AND state='saved'",arrayOf(id.toString())).use {
            if(it.moveToFirst())it.getLong(0) else null
        }

    /** Read-only pass shared by the archive indexer and on-demand route history. */
    internal fun replaySavedRoute(ride:Long, matchers:List<SegmentMatcher>, checkActive:()->Unit,
                                  allowStopCheck:Boolean=false):RecordedSegmentReplay {
        val replay=RecordedSegmentReplay(matchers,events(ride),allowStopCheck)
        readableDatabase.rawQuery("""SELECT time,elapsed,distance,speed,grade,alt,lat,lon,segment,pressure,fixObservedMs,horizontalAccuracy
            FROM samples WHERE ride=? ORDER BY time,rowid""",arrayOf(ride.toString())).use { c ->
            var row=0
            while(c.moveToNext()) {
                if(row++%128==0)checkActive()
                replay.sample(Sample(c.getLong(0),c.getLong(1),c.getDouble(2),c.doubleOrNull(3),c.doubleOrNull(4),
                    c.doubleOrNull(5),null,null,null,c.doubleOrNull(6),c.doubleOrNull(7),c.getInt(8),
                    pressureHpa=c.doubleOrNull(9),fixObservedMs=c.longOrNull(10),horizontalAccuracyM=c.doubleOrNull(11)))
            }
        }
        return replay
    }

    internal fun reviewSavedSegments(ride:Long,tracks:List<ArchivedSegment>,checkActive:()->Unit):Boolean {
        if(tracks.isEmpty())return false
        val start=savedStart(readableDatabase,ride) ?: return false
        val replay=replaySavedRoute(ride,tracks.map { it.matcher },checkActive)
        val results=replay.finish()
        checkActive()
        return tx { db ->
            // The original may have been deleted while replaying. SQLite can assign
            // the same ID to another saved ride before the write transaction begins.
            if(savedStart(db,ride)!=start)return@tx false
            var changed=false
            for((index,track) in tracks.withIndex()) {
                val course=track.matcher.entry.id
                val args=arrayOf(ride.toString(),course)
                val alreadyCurrent=db.rawQuery("SELECT revision FROM segment_reviews WHERE ride=? AND course=?",args).use {
                    it.moveToFirst() && it.getString(0)==track.revision
                }
                if(alreadyCurrent)continue
                if(replay.hasLocations) {
                    val existing=db.rawQuery("""SELECT course,name,start,`end`,ridingMs,interruption FROM segment_results
                        WHERE ride=? AND course=? ORDER BY start""",args).use { c -> buildList {
                        while(c.moveToNext()) add(SegmentResult(c.getString(0),c.getString(1),c.getLong(2),c.getLong(3),c.getLong(4),c.getString(5)))
                    } }
                    val revised=results[index]
                    if(!sameSegmentTimes(existing,revised)) {
                        db.delete("segment_results","ride=? AND course=?",args)
                        for(result in revised) {
                            db.execSQL("""INSERT INTO segment_results(ride,course,name,start,`end`,ridingMs,interruption)
                                VALUES(?,?,?,?,?,?,?)""",arrayOf(ride,course,result.name,result.start,result.end,result.ridingMs,result.interruption))
                        }
                        changed=true
                    }
                    refreshTargetWarmup(db,ride,course)
                }
                db.execSQL("INSERT OR REPLACE INTO segment_reviews(ride,course,revision) VALUES(?,?,?)",arrayOf(ride,course,track.revision))
            }
            changed
        }
    }
    internal fun segmentResults(id:Long) = readableDatabase.rawQuery("SELECT course,name,start,`end`,ridingMs,interruption FROM segment_results WHERE ride=? ORDER BY start",arrayOf(id.toString())).use { c ->
        buildList { while(c.moveToNext()) add(SegmentResult(c.getString(0),c.getString(1),c.getLong(2),c.getLong(3),c.getLong(4),c.getString(5))) }
    }.let(segmentLibrary::withCurrentNames)
    internal fun challenge(id:Long) = readableDatabase.rawQuery("SELECT challenge FROM rides WHERE id=?",arrayOf(id.toString())).use { c -> if(c.moveToFirst()) c.getString(0) else null }
    internal fun warmupEnd(id:Long) = readableDatabase.rawQuery("SELECT warmupEnd FROM rides WHERE id=?",arrayOf(id.toString())).use { c -> if(c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }
    internal fun manualWarmupEnd(id:Long) = readableDatabase.rawQuery("""SELECT warmupEnd FROM rides WHERE id=?
        AND (warmupManual=1 OR (warmupManual IS NULL AND challenge IS NULL))""",arrayOf(id.toString())).use { c ->
        if(c.moveToFirst() && !c.isNull(0))c.getLong(0) else null
    }
    internal fun setWarmupEnd(id:Long,expectedStart:Long,time:Long) {
        val fields=android.content.ContentValues(2).apply {put("warmupEnd",time);put("warmupManual",1)}
        if(writableDatabase.update("rides",fields,"id=? AND start=? AND state='saved'",
                arrayOf(id.toString(),expectedStart.toString()))!=1)
            throw SQLException("Could not update the selected ride")
    }
    internal fun demoRideId(key: String): Long? = readableDatabase.rawQuery(
        "SELECT id FROM rides WHERE demoKey=? AND isSimulated=1 AND state='saved'", arrayOf(key)
    ).use { c -> if(c.moveToFirst()) c.getLong(0) else null }

    /** One transaction and one prepared sample statement; never enters the recorder's recovery flow. */
    internal fun importDemo(demo: DemoRideData): Long = tx { db ->
        db.rawQuery("SELECT id FROM rides WHERE demoKey=?",arrayOf(demo.key)).use { c ->
            if(c.moveToFirst()) return@tx c.getLong(0)
        }
        require(demo.samples.isNotEmpty() && demo.endMs>demo.startMs && demo.laps.isNotEmpty())
        val power=demo.samples.mapNotNull { it.power }
        val heart=demo.samples.mapNotNull { it.hr }
        val lastLap=demo.laps.last()
        val values=android.content.ContentValues().apply {
            put("start",demo.startMs);put("last",demo.endMs);put("elapsed",demo.endMs-demo.startMs)
            put("active",demo.activeSeconds*1000);put("distance",demo.distanceM);put("ascent",demo.ascentM)
            put("segment",demo.samples.last().segment);put("lap",lastLap.number);put("lapStart",lastLap.startMs)
            put("lapElapsed",lastLap.elapsedSec*1000);put("lapActive",lastLap.movingSec*1000);put("lapDistance",lastLap.distanceM)
            put("state","saved");put("powerSum",power.sumOf { it.toLong() });put("powerN",power.size)
            power.maxOrNull()?.let { put("powerMax",it) }
            put("hrSum",heart.sumOf { it.toLong() });put("hrN",heart.size);heart.maxOrNull()?.let { put("hrMax",it) }
            demo.samples.mapNotNull { it.speedKmh }.maxOrNull()?.let { put("speedMax",it) }
            put("isSimulated",1);put("title",demo.title);put("demoKey",demo.key)
        }
        val id=db.insertOrThrow("rides",null,values)
        db.compileStatement(sampleInsert).use { statement ->
            demo.samples.forEach { s ->
                statement.clearBindings()
                val row=arrayOf<Any?>(id,s.timeMs,s.elapsedSec,s.distanceM,s.speedKmh,s.grade,s.altitudeM,s.power,s.cadence,s.hr,
                    s.lat,s.lon,s.segment,s.pressureHpa,s.temperatureC,s.weatherPressureHpa,s.windSpeedMps,s.windFromDegrees,
                    s.weatherCode,s.weatherTimeMs,s.headingDeg,s.headwindMps,s.estimatedPowerW,s.weatherSource,s.weatherText,s.cyclingEstimateW,s.cumulativeAscentM,
                    s.fixObservedMs,s.cadenceReceivedMs,s.powerReceivedMs,s.horizontalAccuracyM)
                row.forEachIndexed { i,value -> when(value) {
                    null -> statement.bindNull(i+1)
                    is Double -> statement.bindDouble(i+1,value)
                    is Number -> statement.bindLong(i+1,value.toLong())
                    is String -> statement.bindString(i+1,value)
                    else -> error("Unsupported demo value")
                } }
                statement.executeInsert()
            }
        }
        demo.events.forEach { event -> db.execSQL("INSERT INTO events(ride,time,running) VALUES(?,?,?)",arrayOf(id,event.timeMs,if(event.running) 1 else 0)) }
        demo.laps.forEach { lap -> db.execSQL("INSERT INTO laps VALUES(?,?,?,?,?,?,?)",
            arrayOf(id,lap.number,lap.startMs,lap.endMs,lap.distanceM,lap.elapsedSec,lap.movingSec)) }
        val p=demo.profile
        val physics=org.json.JSONObject().put("rider",p.riderMassKg).put("bike",p.bikeMassKg).put("cda",p.cdaM2)
            .put("crr",p.rollingCoefficient).put("efficiency",p.driveEfficiency).toString()
        db.execSQL("INSERT INTO ride_context(ride,physics) VALUES(?,?)",arrayOf(id,physics))
        id
    }
    internal fun interrupted(): Checkpoint? {
        val sql = """SELECT id,start,last,elapsed,active,distance,ascent,segment,lap,lapStart,lapElapsed,lapActive,lapDistance,state,
            COALESCE(hasClimbData, ascent>0 OR EXISTS(SELECT 1 FROM samples WHERE ride=rides.id AND (alt IS NOT NULL OR grade IS NOT NULL)))
            FROM rides WHERE state <> 'saved' AND isSimulated=0 ORDER BY id DESC LIMIT 1"""
        return readableDatabase.rawQuery(sql,null).use { c ->
            if(!c.moveToFirst()) null else Checkpoint(c.getLong(0),c.getLong(1),c.getLong(2),c.getLong(3),
                c.getLong(4),c.getDouble(5),c.getDouble(6),c.getInt(7),c.getInt(8),c.getLong(9),
                c.getLong(10),c.getLong(11),c.getDouble(12),c.getString(13),c.getInt(14)!=0)
        }
    }
    /** Call after committing a finished ride, outside any transaction and off the UI thread.
     * PASSIVE may leave frames behind while another connection holds a read snapshot. */
    internal fun checkpointFinishedRide(): Boolean =
        writableDatabase.rawQuery("PRAGMA main.wal_checkpoint(PASSIVE)",null).use { result ->
            result.moveToFirst() && result.getInt(0)==0 && result.getLong(1)>=0 &&
                result.getLong(1)==result.getLong(2)
        }

    internal fun save(c: Checkpoint, sample: Sample? = null, event: RideEvent? = null, lap: Lap? = null) =
        save(c, sample, event, lap, emptyList())

    internal fun save(c: Checkpoint, sample: Sample?, event: RideEvent?, lap: Lap?, segments: List<SegmentResult>) {
        tx { db ->
            val values=android.content.ContentValues(13).apply {
                put("last",c.last); put("elapsed",c.elapsedMs); put("active",c.activeMs)
                put("distance",c.distance); put("ascent",c.ascent); put("segment",c.segment)
                put("lap",c.lapNumber); put("lapStart",c.lapStart); put("lapElapsed",c.lapElapsed)
                put("lapActive",c.lapActive); put("lapDistance",c.lapDistance); put("state",c.state)
                put("hasClimbData",if(c.hasClimbData) 1 else 0)
            }
            // A no-op update must not allow the sample, event or lap to commit by itself.
            if(db.update("rides",values,"id=? AND start=? AND state<>'saved' AND isSimulated=0",
                    arrayOf(c.id.toString(),c.start.toString()))!=1)
                throw SQLException("Could not update the active ride")
            if(sample != null) {
                val s=sample
                db.execSQL(sampleInsert,
                    arrayOf(c.id,s.timeMs,s.elapsedSec,s.distanceM,s.speedKmh,s.grade,s.altitudeM,s.power,s.cadence,s.hr,s.lat,s.lon,s.segment,
                        s.pressureHpa,s.temperatureC,s.weatherPressureHpa,s.windSpeedMps,s.windFromDegrees,s.weatherCode,
                        s.weatherTimeMs,s.headingDeg,s.headwindMps,s.estimatedPowerW,s.weatherSource,s.weatherText,s.cyclingEstimateW,s.cumulativeAscentM,
                        s.fixObservedMs,s.cadenceReceivedMs,s.powerReceivedMs,s.horizontalAccuracyM))
                db.execSQL("""UPDATE rides SET powerSum=powerSum+IFNULL(?1,0),powerN=powerN+(?1 IS NOT NULL),
                    powerMax=CASE WHEN ?1 IS NOT NULL AND (powerMax IS NULL OR ?1>powerMax) THEN ?1 ELSE powerMax END,
                    hrSum=hrSum+IFNULL(?2,0),hrN=hrN+(?2 IS NOT NULL),
                    hrMax=CASE WHEN ?2 IS NOT NULL AND (hrMax IS NULL OR ?2>hrMax) THEN ?2 ELSE hrMax END,
                    speedMax=CASE WHEN ?3 IS NOT NULL AND (speedMax IS NULL OR ?3>speedMax) THEN ?3 ELSE speedMax END
                    WHERE id=?4""", arrayOf(s.power,s.hr,s.speedKmh,c.id))
            }
            for (result in segments) saveSegment(db, c.id, result)
            if(event != null) db.execSQL("INSERT INTO events(ride,time,running,reason) VALUES(?,?,?,?)", arrayOf(c.id,event.timeMs,if(event.running) 1 else 0,event.reason))
            if(lap != null) db.execSQL("INSERT INTO laps VALUES(?,?,?,?,?,?,?)",
                arrayOf(c.id,lap.number,lap.startMs,lap.endMs,lap.distanceM,lap.elapsedSec,lap.movingSec))
        }
    }

    private val columns = """id,start,last,elapsed/1000,active/1000,distance,ascent,1.0*powerSum/NULLIF(powerN,0),
        powerMax,1.0*hrSum/NULLIF(hrN,0),hrMax,speedMax,state,active,isSimulated,title,ftpAtStart,energyKcal,hasClimbData"""
    private fun Cursor.rideRow() = Ride(getLong(0),getLong(1),if(getString(12)=="saved") getLong(2) else null,
        getLong(3),getLong(4),getDouble(5),getDouble(6),doubleOrNull(7),intOrNull(8),doubleOrNull(9),
        intOrNull(10),doubleOrNull(11),getString(12),getLong(13),getInt(14)!=0,getString(15),intOrNull(16),doubleOrNull(17),intOrNull(18)?.let { it != 0 })
    fun history(): List<Ride> = readableDatabase.rawQuery(
        "SELECT $columns FROM rides WHERE state='saved' ORDER BY start DESC,id DESC",null
    ).use { c -> buildList { while(c.moveToNext()) add(c.rideRow()) } }
    /** Saved rides are immutable. A negative cache entry records that the ride lacks adjacent power readings. */
    internal fun energyForSavedRide(id:Long):Double? {
        val db=readableDatabase
        val start=db.rawQuery("SELECT energyKcal,powerN,start FROM rides WHERE id=? AND state='saved' AND isSimulated=0",arrayOf(id.toString())).use { c ->
            if(!c.moveToFirst() || c.getLong(1)<2) return null
            c.doubleOrNull(0)?.let { return it.takeIf { value -> value>=0.0 } }
            c.getLong(2)
        }
        val legacyStart=legacySlotStart(id)
        val estimate=if(legacyStart!=null) readSamples(id,legacyStart) { rows ->
            energyFromObservations(rows.map {PowerObservation(it.timeMs,it.elapsedSec,it.segment,it.power)})?.kcal
        // A stop can append a GPS-only row to an existing slot. Missing seconds
        // still break integration through the elapsed-slot and segment checks.
        } else db.rawQuery("SELECT time,elapsed,segment,power FROM samples WHERE ride=? AND power IS NOT NULL ORDER BY time,rowid",arrayOf(id.toString())).use { c ->
            val readings=sequence {
                while(c.moveToNext()) yield(PowerObservation(c.getLong(0),c.getLong(1),c.getInt(2),c.intOrNull(3)))
            }
            energyFromObservations(readings)?.kcal
        }
        try {
            db.execSQL("UPDATE rides SET energyKcal=? WHERE id=? AND start=? AND state='saved' AND energyKcal IS NULL",
                arrayOf(estimate ?: -1.0,id,start))
        } catch (_:android.database.SQLException) {
            // Cache failure (e.g. a full disk) must not prevent viewing the saved ride.
        }
        return estimate
    }
    fun ride(id: Long): Ride? = readableDatabase.rawQuery("SELECT $columns FROM rides WHERE id=?", arrayOf(id.toString()))
        .use { c -> if(c.moveToFirst()) c.rideRow() else null }
    internal fun setRideTitle(id: Long, title: String?, expectedStart:Long):Boolean {
        val clean = title?.trim()?.take(60)?.takeIf { it.isNotEmpty() }
        val values = android.content.ContentValues().apply {
            if (clean == null) putNull("title") else put("title", clean)
        }
        return writableDatabase.update("rides",values,"id=? AND start=? AND state='saved'",
            arrayOf(id.toString(),expectedStart.toString()))==1
    }
    internal fun saveBattery(id: Long, sample: BatterySample) {
        val values = android.content.ContentValues().apply {
            put("ride", id); put("time", sample.timeMs); put("rideElapsed", sample.rideElapsedMs)
            put("monotonic", sample.monotonicMs); put("session", sample.session)
            put("level", sample.levelPercent); put("temperature", sample.temperatureC)
            put("plugged", sample.plugged?.let { if(it) 1 else 0 })
            put("charging", sample.charging?.let { if(it) 1 else 0 })
            put("screenOn", if(sample.screenOn) 1 else 0); put("powerSave", if(sample.powerSave) 1 else 0)
            put("currentMa", sample.currentMa)
        }
        writableDatabase.insertOrThrow("ride_battery", null, values)
    }
    fun batterySamples(id: Long): List<BatterySample> = readableDatabase.rawQuery(
        "SELECT time,rideElapsed,monotonic,session,level,temperature,plugged,charging,screenOn,powerSave,currentMa FROM ride_battery WHERE ride=? ORDER BY rideElapsed,rowid",
        arrayOf(id.toString())
    ).use { c -> buildList { while(c.moveToNext()) add(BatterySample(
        c.getLong(0), c.getLong(1), c.getLong(2), c.getString(3), c.intOrNull(4), c.doubleOrNull(5),
        c.intOrNull(6)?.let { it != 0 }, c.intOrNull(7)?.let { it != 0 }, c.getInt(8) != 0,
        c.getInt(9) != 0, c.doubleOrNull(10))) } }
    /** One ordered scan, keeping only one ride's minute-scale samples in memory. Run on IO. */
    internal fun savedBatterySummaries():Map<Long,BatterySummary> = readableDatabase.rawQuery(
        """SELECT b.ride,b.time,b.rideElapsed,b.monotonic,b.session,b.level,b.temperature,
            b.plugged,b.charging,b.screenOn,b.powerSave,b.currentMa
            FROM ride_battery b JOIN rides r ON b.ride=r.id
            WHERE r.state='saved' AND r.isSimulated=0 ORDER BY b.ride,b.rideElapsed,b.rowid""",null
    ).use { c ->
        val result=linkedMapOf<Long,BatterySummary>();val points=mutableListOf<BatterySample>();var id:Long?=null
        fun finish() {id?.let {result[it]=summarizeBattery(points)};points.clear()}
        while(c.moveToNext()) {
            val next=c.getLong(0)
            if(id!=next) {finish();id=next}
            points.add(BatterySample(c.getLong(1),c.getLong(2),c.getLong(3),c.getString(4),c.intOrNull(5),
                c.doubleOrNull(6),c.intOrNull(7)?.let {it!=0},c.intOrNull(8)?.let {it!=0},
                c.getInt(9)!=0,c.getInt(10)!=0,c.doubleOrNull(11)))
        }
        finish();result
    }
    /** Look behind the batch cursor, skipping empty slots but keeping invalid fixes as breaks. */
    private fun previousRouteFix(id: Long, time: Long, row: Long): Pair<Long, Sample>? {
        if (row <= 0L) return null
        val query = """SELECT $routeSampleColumns FROM samples
            WHERE ride=? AND time<=? AND rowid<=? AND (lat IS NOT NULL OR lon IS NOT NULL)
            ORDER BY time DESC,rowid DESC LIMIT 1"""
        return readableDatabase.rawQuery(query, arrayOf(id.toString(), time.toString(), row.toString())).use { c ->
            if (c.moveToFirst()) c.getLong(4) to c.routeSample() else null
        }
    }

    /** Incremental viewport feed. A sixth field authorizes a line to that exact previous row only. */
    internal fun routeUpdates(id: Long, time: Long, row: Long): String {
        val query = """SELECT $routeSampleColumns FROM samples
            WHERE ride=? AND time>=? AND rowid>? ORDER BY time,rowid LIMIT 1200"""
        return readableDatabase.rawQuery(query, arrayOf(id.toString(), time.toString(), row.toString())).use { c ->
            val batch = org.json.JSONArray()
            val links = LiveRouteLinks({ previousRouteFix(id, time, row) }) { replayPauses(0L, events(id)) }
            while (c.moveToNext()) {
                val sample = c.routeSample()
                val rowId = c.getLong(4)
                val link = links.append(rowId, sample)
                val fix = org.json.JSONArray().put(sample.timeMs).put(rowId).put(sample.segment)
                if (sample.hasRoutePosition()) {
                    fix.put(sample.lat).put(sample.lon)
                    if (link != null) fix.put(link)
                } else if (sample.lat != null || sample.lon != null) {
                    // An invalid fix breaks the route. A three-item row is only an empty recorder slot.
                    fix.put(org.json.JSONObject.NULL)
                }
                batch.put(fix)
            }
            batch.toString()
        }
    }
    private fun legacySlotStart(id:Long):Long? = readableDatabase.rawQuery(
        "SELECT start FROM rides WHERE id=? AND stableSlots=0 AND isSimulated=0",arrayOf(id.toString())
    ).use { if(it.moveToFirst()) it.getLong(0) else null }

    fun samples(id:Long,raw:Boolean=false):List<Sample> =
        readSamples(id,if(raw)null else legacySlotStart(id),raw) { it.toList() }

    private fun <T> readSamples(id:Long,legacyStart:Long?,raw:Boolean=false,consume:(Sequence<Sample>)->T):T = readableDatabase.rawQuery(
        """SELECT time,elapsed,distance,speed,grade,alt,power,cadence,hr,lat,lon,segment,pressure,temperature,weatherPressure,
            windSpeed,windFrom,weatherCode,weatherTime,heading,headwind,estimatedPower,
            CASE WHEN weatherSource='' THEN CASE WHEN weatherTime IS NULL THEN NULL
                WHEN (SELECT isSimulated FROM rides WHERE id=?1)=1 THEN '模拟天气' ELSE 'Open-Meteo' END
                ELSE weatherSource END,weatherText,cyclingEstimate,cumulativeAscent,fixObservedMs,cadenceReceivedMs,powerReceivedMs,horizontalAccuracy
            FROM samples WHERE ride=?1 ORDER BY time,rowid""", arrayOf(id.toString())
    ).use { c ->
        val rows=sequence {
            while(c.moveToNext()) yield(Sample(c.getLong(0),c.getLong(1),c.getDouble(2),c.doubleOrNull(3),c.doubleOrNull(4),
            c.doubleOrNull(5),c.intOrNull(6),c.intOrNull(7),c.intOrNull(8),c.doubleOrNull(9),c.doubleOrNull(10),c.getInt(11),
            c.doubleOrNull(12),c.doubleOrNull(13),c.doubleOrNull(14),c.doubleOrNull(15),c.doubleOrNull(16),c.intOrNull(17),
            if(c.isNull(18)) null else c.getLong(18),c.doubleOrNull(19),c.doubleOrNull(20),c.doubleOrNull(21),c.getString(22),c.getString(23),c.doubleOrNull(24),c.doubleOrNull(25),
            c.longOrNull(26),c.longOrNull(27),c.longOrNull(28),c.doubleOrNull(29)))
        }
        consume(when {
            raw -> rows
            legacyStart!=null -> legacyRecordingSlots(rows,legacyStart)
            else -> recordedSlots(rows)
        })
    }
    fun laps(id: Long): List<Lap> = readableDatabase.rawQuery(
        "SELECT number,start,`end`,distance,elapsed,active FROM laps WHERE ride=? ORDER BY number", arrayOf(id.toString())
    ).use { c -> buildList {
        while(c.moveToNext()) add(Lap(c.getInt(0),c.getLong(1),c.getLong(2),c.getDouble(3),c.getLong(4),c.getLong(5)))
    } }
    fun events(id: Long): List<RideEvent> = readableDatabase.rawQuery(
        "SELECT time,running,reason FROM events WHERE ride=? ORDER BY time,rowid", arrayOf(id.toString())
    ).use { c -> buildList { while(c.moveToNext()) add(RideEvent(c.getLong(0),c.getInt(1)!=0,c.getString(2))) } }
    private fun savePhysicsProfile(db:SQLiteDatabase,id:Long,profile:RiderPhysicsProfile?) {
        val values=android.content.ContentValues().apply {
            put("ride",id)
            if(profile==null) putNull("physics") else put("physics",org.json.JSONObject()
                .put("rider",profile.riderMassKg).put("bike",profile.bikeMassKg).put("cda",profile.cdaM2)
                .put("crr",profile.rollingCoefficient).put("efficiency",profile.driveEfficiency).toString())
        }
        db.insertOrThrow("ride_context",null,values)
    }
    internal fun physicsProfile(id:Long):RiderPhysicsProfile? = readableDatabase.rawQuery(
        "SELECT physics FROM ride_context WHERE ride=?",arrayOf(id.toString())).use { c ->
        if(!c.moveToFirst() || c.isNull(0)) null else runCatching {
            val p=org.json.JSONObject(c.getString(0))
            RiderPhysicsProfile(p.getDouble("rider"),p.getDouble("bike"),p.getDouble("cda"),p.getDouble("crr"),p.getDouble("efficiency"))
        }.getOrNull()
    }
    internal fun rideTotals(id: Long): RideTotals = readableDatabase.rawQuery(
        """SELECT powerSum,powerN,hrSum,hrN,powerMax,speedMax,s,c,m FROM rides
            CROSS JOIN (SELECT SUM(cyclingEstimate) s, COUNT(cyclingEstimate) c, MAX(cyclingEstimate) m
                        FROM samples WHERE ride=?1 AND cyclingEstimate>=0)
            WHERE id=?1""", arrayOf(id.toString())
    ).use { c ->
        if (c.moveToFirst()) RideTotals(c.getLong(0),c.getLong(1),c.getLong(2),c.getLong(3),c.intOrNull(4),c.doubleOrNull(5),
            c.getDouble(6),c.getLong(7),c.doubleOrNull(8))
        else RideTotals()
    }

    internal fun restoreTrends(c: Checkpoint): RideTrends {
        val trends = RideTrends()
        val endSecond = c.elapsedMs / 1000
        // A tick at 1999 ms belongs to slot 2. Include the leading partial second too.
        val fromMs = c.start + maxOf(0L,endSecond-60) * 1000
        val sql = """SELECT time,power,speed,0,cyclingEstimate,elapsed FROM samples WHERE ride=? AND time BETWEEN ? AND ?
            UNION ALL SELECT time,NULL,NULL,1,NULL,NULL FROM events WHERE ride=? AND time BETWEEN ? AND ? AND running=0
            ORDER BY 1,4"""
        val args = arrayOf(c.id.toString(),fromMs.toString(),c.last.toString())
        readableDatabase.rawQuery(sql,args + args).use { row ->
            while(row.moveToNext()) {
                if(row.getInt(3)==1) trends.pauseAt((row.getLong(0) - c.start) / 1000)
                else trends.record(row.getLong(5),row.intOrNull(1),row.doubleOrNull(2),row.doubleOrNull(4))
            }
        }
        trends.advance(endSecond)
        return trends
    }

    internal fun lapSums(c: Checkpoint): LongArray = readableDatabase.rawQuery(
        "SELECT sum(power),count(power),sum(hr),count(hr) FROM samples WHERE ride=? AND time>=?",
        arrayOf(c.id.toString(), (c.lapStart + if(c.lapNumber==1) 0L else 1L).toString())
    ).use { row -> row.moveToFirst(); LongArray(4){row.getLong(it)} }
    // SQLite can reuse a deleted rowid. Bind the action to the activity the user saw.
    fun delete(id:Long, expectedStart:Long):Boolean = deleteMatching(id,expectedStart,saved=true)
    internal fun discard(c:Checkpoint):Boolean = deleteMatching(c.id,c.start,saved=false)
    private fun deleteMatching(id:Long,start:Long,saved:Boolean):Boolean {
        val state=if(saved)"state='saved'" else "state<>'saved'"
        if(writableDatabase.delete("rides","id=? AND start=? AND $state",arrayOf(id.toString(),start.toString()))!=1)
            return false
        RouteDiagnosticGeometry.removeRide(filesDir,id,start)
        return true
    }
}
