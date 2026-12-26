package cn.roadmeter

import androidx.compose.runtime.Composable

internal enum class RideEndAction {
    Save, Discard, Restart;

    fun allowed(state:String)=when(state) {
        "paused" -> true
        "recovery" -> this!=Restart
        "autoPaused" -> this==Save
        else -> false
    }

    // A notification or automatic resume can change the engine before Compose redraws.
    fun canCommit(shown: Live, current: Live) =
        !shown.operationPending && !current.operationPending &&
            shown.rideId != null && shown.rideId == current.rideId && shown.startMs == current.startMs &&
            shown.state == current.state && allowed(current.state)
}

internal class RecordingActions(
    val pause: () -> Unit,
    val resume: () -> Unit,
    val lap: () -> Unit,
    val restart: () -> Unit,
    val finish: () -> Unit,
    val discard: (() -> Unit)?,
    val latestLive: () -> Live
) {
    fun confirm(action: RideEndAction, shown: Live) {
        // RoadConfirmation calls this after the dismissal animation.
        if (!action.canCommit(shown, latestLive())) return
        when (action) {
            RideEndAction.Restart -> restart()
            RideEndAction.Discard -> discard?.invoke()
            RideEndAction.Save -> finish()
        }
    }
}

@Composable
internal fun RideEndConfirmation(
    action: RideEndAction,
    live: Live,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val distance=live.recordedDistanceKm?.let { decimal(it,2)+" km" } ?: "距离未记录"
    val summary="$distance   ·   骑行计时 ${clockText(live.movingSec)}"
    when(action) {
        RideEndAction.Restart -> RoadConfirmation("丢弃本次并重新开始？",
            "$summary\n本次记录会被永久删除，无法恢复。","重新开始","保留记录",true,onDismiss,onConfirm)
        RideEndAction.Discard -> RoadConfirmation("丢弃本次骑行？",
            "$summary\n记录会被永久删除，无法恢复。","确认丢弃","保留记录",true,onDismiss,onConfirm)
        RideEndAction.Save -> {
            val noReadings=live.recordedDistanceKm==null && live.rideAvgHr==null && live.rideAvgPower==null
            RoadConfirmation("结束并保存骑行？",
                if(noReadings) "$summary\n还没有速度、心率或功率读数，保存后将计入骑行次数。" else summary,
                if(noReadings)"仍然保存" else "结束并保存", "返回码表",
                onDismiss=onDismiss,onConfirm=onConfirm)
        }
    }
}
