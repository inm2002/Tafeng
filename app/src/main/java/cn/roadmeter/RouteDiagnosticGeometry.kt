package cn.roadmeter

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.Executors

internal data class DiagnosticRouteDefinition(val role:String,val reference:String,val revision:String,val file:File)

/** Copies the geometry actually fed to the navigator, including derived legacy pause joins.
 * The export reader identifies the activity by both row ID and original start time. */
internal object RouteDiagnosticGeometry {
    private val id=Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")
    private val version=Regex("[0-9]{1,5}(:-?[0-9]{1,20})?")
    private val name=Regex("(route|segment)_("+id.pattern+")_([0-9]{1,5}(?:~-?[0-9]{1,20})?)\\.gpx")
    private val writer=Executors.newSingleThreadExecutor { Thread(it,"Ride-route-diagnostics").apply { isDaemon=true } }
    private val pending=mutableSetOf<File>()
    private const val maxBytes=64L*1024*1024

    fun capture(filesDir:File,rideId:Long,startMs:Long,role:String,reference:String,revision:String,course:BikeCourse,
                onFailure:(String)->Unit) {
        if(rideId<1 || startMs<1 || role !in setOf("route","segment") || !id.matches(reference) || !version.matches(revision))return
        val base=File(filesDir,"diagnostic-routes")
        val folder=File(base,"$rideId-$startMs")
        val target=File(folder,"${role}_${reference}_${revision.replace(':','~')}.gpx")
        synchronized(pending) {
            if(target in pending)return
            if(pending.size>=24) { onFailure("queue_full");return }
            pending.add(target)
            writer.execute {
                try {
                    if(!target.isFile) {
                        check(folder.isDirectory || folder.mkdirs())
                        val temp=File.createTempFile("capture-",".tmp",folder)
                        try {
                            // Preserve maneuver classes and waypoint locations without free-text names.
                            val cues=course.cues.map { cue ->
                                val maneuver=CourseManeuver.parse(cue.name)
                                val label=when {
                                    maneuver?.turn==CourseTurn.ROUNDABOUT -> maneuver.spoken
                                    maneuver?.detail!=null && maneuver.clip==null -> maneuver.turn.spoken+"进入道路"
                                    maneuver!=null -> maneuver.turn.spoken
                                    else -> "途经点"
                                }
                                CourseCue(cue.point,label)
                            }
                            temp.outputStream().buffered().use { CourseGpx.write(course.copy(name=role,cues=cues),it) }
                            Files.move(temp.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE)
                        } finally { temp.delete() }
                        val files=base.walkTopDown().onEach { if(it.isFile && it.extension=="tmp")it.delete() }
                            .filter { it.isFile && it.extension=="gpx" }.sortedBy { it.lastModified() }.toList()
                        var bytes=files.sumOf { it.length() }
                        for((i,file) in files.withIndex()) {
                            if(bytes<=maxBytes && files.size-i<=192)break
                            val size=file.length()
                            if(file.delete()) { bytes-=size;file.parentFile?.delete() }
                        }
                    }
                } catch(e:Exception) { onFailure(e.javaClass.simpleName) }
                finally { synchronized(pending) { pending.remove(target) } }
            }
        }
    }

    /** Called on the export worker. All captures enqueued before export finish first. */
    fun list(filesDir:File,rideId:Long,rideStartMs:Long,copyTo:File?=null):List<DiagnosticRouteDefinition> = writer.submit<List<DiagnosticRouteDefinition>> {
        File(File(filesDir,"diagnostic-routes"),"$rideId-$rideStartMs").listFiles().orEmpty().mapNotNull { f ->
            val groups=name.matchEntire(f.name)?.groupValues ?: return@mapNotNull null
            if(!f.isFile)return@mapNotNull null
            val captured=if(copyTo==null)f else {
                check(copyTo.isDirectory || copyTo.mkdirs())
                f.copyTo(File(copyTo,f.name),overwrite=true)
            }
            DiagnosticRouteDefinition(groups[1],groups[2],groups[3].replace('~',':'),captured)
        }.sortedBy { it.file.name }
    }.get()

    fun removeRide(filesDir:File,rideId:Long,startMs:Long) {
        if(rideId>0 && startMs>0)writer.execute {
            File(File(filesDir,"diagnostic-routes"),"$rideId-$startMs").deleteRecursively()
        }
    }

    fun clear(filesDir:File) {
        writer.submit { val root=File(filesDir,"diagnostic-routes");check(!root.exists() || root.deleteRecursively()) }.get()
    }
}
