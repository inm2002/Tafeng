package cn.roadmeter

import android.content.pm.ActivityInfo
import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Owned by one Activity. Restore before onStart so location updates cannot undo a preview rotation. */
internal class DashboardOrientation {
    var wide by mutableStateOf<Boolean?>(null)
        private set
    // Only the outgoing Activity needs this request. A recreated Activity follows the system.
    private var returningTo: Int? = null

    fun requestedOrientation(riding: Boolean): Int = when {
        riding -> ActivityInfo.SCREEN_ORIENTATION_LOCKED
        wide == true -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        wide == false -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        else -> returningTo ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }

    fun select(landscape: Boolean, current: Int): Int {
        if (current == ActivityInfo.SCREEN_ORIENTATION_LOCKED) return current
        returningTo = null
        wide = landscape
        return requestedOrientation(riding = false)
    }

    fun leave(current: Int, previous: Int, entryWide: Boolean? = null): Int {
        val stillOurs = wide != null && current == requestedOrientation(riding = false)
        wide = null
        if (!stillOurs) return current
        // Releasing directly can leave the preview orientation in place until the next sensor event.
        if (previous == ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED && entryWide != null) {
            returningTo = if (entryWide) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        }
        return returningTo ?: previous
    }

    fun releaseReturn(current: Int): Int {
        val ours = returningTo == current
        returningTo = null
        return if (ours) ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED else current
    }

    fun save(outState: Bundle) {
        wide?.let { outState.putBoolean(OrientationKey, it) }
    }

    fun restore(state: Bundle?) {
        wide = state?.takeIf { it.containsKey(OrientationKey) }?.getBoolean(OrientationKey)
    }

    private companion object {
        const val OrientationKey = "dashboard.layout.landscape"
    }
}
