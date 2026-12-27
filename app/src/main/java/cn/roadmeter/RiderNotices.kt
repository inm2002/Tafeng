package cn.roadmeter

internal enum class RiderNoticeType { Paused, Stop, Battery, Climb }
internal data class RiderNotice(
    val type:RiderNoticeType, val title:String, val detail:String, val notificationTitle:String = title
) {
    val direction get() = when (type) {
        RiderNoticeType.Paused -> RideDirection(RoadIcon.Pause,title,detail,warning=true)
        RiderNoticeType.Stop -> RideDirection(RoadIcon.Location,title,detail)
        RiderNoticeType.Climb -> RideDirection(RoadIcon.Mountain,title,detail)
        RiderNoticeType.Battery -> RideDirection(RoadIcon.Battery,title,detail,warning=true)
    }
}

internal val pauseMotionNotice = RiderNotice(RiderNoticeType.Paused,"仍在暂停","检测到移动，未记录这段骑行")
private val batteryNotice = RiderNotice(RiderNoticeType.Battery,"续航可能不足","建议降低亮度或连接电源")

/** Owned by the recording service so a locked phone and all dashboard pages share one decision. */
internal class RiderNotices {
    private val battery = EnduranceWarning()
    private val climb = ClimbApproach()
    private var spokeOnPause = false
    private var lastBatteryRide: Long? = null

    fun update(live: Live, courseKey: String?, progress: CourseProgress, stop: NextStopNotice?,
               now: Long, busy: Boolean, terrain: TerrainProfile? = null, matchedSegment: Int? = null): RiderNotice? {
        if (!live.pausedMotion || live.state != "paused") spokeOnPause = false
        val clear = !busy && live.recordingError == null && live.state == "recording" &&
            live.navigationFixReady && courseKey!=null && progress.state==CourseState.ON_ROUTE &&
            !progress.matchPending && !progress.rejoinApproach && !progress.confirmingRejoin &&
            progress.rejoinedUntilMs <= now && (progress.nextCueM ?: Double.MAX_VALUE) > navigationApproachMeters(live)
        val next = stop?.takeIf { clear && now < it.untilMs }
        val warn = battery.update(live,courseKey,progress,now,clear && next==null)
        val approaching = climb.update(live,courseKey,progress,terrain,matchedSegment,now,clear && next==null && !warn)
        return when {
            live.pausedMotion && live.state=="paused" && live.recordingError==null -> pauseMotionNotice
            next!=null -> RiderNotice(RiderNoticeType.Stop,next.distance,next.subtitle,next.title)
            warn -> batteryNotice
            else -> approaching
        }
    }

    fun takeVoice(active: RiderNotice?, rideId: Long?, eventVoice: Boolean, navVoice: Boolean,
                  nextStopVoice: () -> String?): String? {
        if (rideId == null) return null
        return when (active?.type) {
            RiderNoticeType.Paused -> if (eventVoice && !spokeOnPause) {
                spokeOnPause = true
                "骑行仍在暂停，请确认是否继续记录。"
            } else null
            RiderNoticeType.Battery -> if(eventVoice && lastBatteryRide!=rideId) {
                lastBatteryRide=rideId
                "手机电量可能不足以到达终点。"
            } else null
            RiderNoticeType.Stop -> if (navVoice) nextStopVoice() else null
            RiderNoticeType.Climb, null -> null
        }
    }
}
