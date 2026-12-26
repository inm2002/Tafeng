package cn.roadmeter

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.listSaver

internal enum class PairStep { Devices, Detail, Type, Prepare, Phone, Search, Test }

internal sealed interface PairAction {
    data object Scan : PairAction
    data class Test(val address: String, val reconnect: Boolean) : PairAction
}

/** Pairing may be entered from setup, an existing sensor, or a direct search. Remember the actual path. */
internal class PairNavigation(restored: List<PairStep> = listOf(PairStep.Devices), initialRole:String="power") {
    var pending by mutableStateOf<PairAction?>(null)
        private set
    var role by mutableStateOf(initialRole)
    fun openDevice(kind:String) { role=kind;open(PairStep.Detail) }
    // Home shortcuts skip the device list, so Back at their first step returns to home.
    fun chooseTypeFromHome() {
        pending = null
        path = listOf(PairStep.Type)
    }
    fun openFromHome(kind: String, saved: Boolean) {
        pending = null
        role = kind
        path = listOf(if (saved) PairStep.Detail else PairStep.Prepare)
    }
    fun saved() = listOf(role) + path.map { it.name } + when (val action = pending) {
        null -> emptyList()
        PairAction.Scan -> listOf("scan")
        is PairAction.Test -> listOf(if (action.reconnect) "connect" else "check", action.address)
    }
    var path by mutableStateOf(restored)
        private set
    val current get()=path.last()
    val fromHome get() = path.first() != PairStep.Devices
    val searchAllRoles get() = !fromHome && when (path.getOrNull(1)) {
        PairStep.Phone, PairStep.Search -> true
        else -> false
    }
    fun open(step: PairStep) {
        pending = null
        val previous=path.indexOf(step)
        path=if(previous<0) path+step else path.take(previous+1)
    }
    fun request(action: PairAction, showPhone: Boolean = false) {
        if (showPhone) open(PairStep.Phone)
        pending = action
    }
    /** Permission and Bluetooth can become ready in separate resumes. Consume before calling BLE. */
    fun takeIfReady(ready: Boolean): PairAction? {
        if (!ready) return null
        val action = pending ?: return null
        if(current==PairStep.Phone && path.size>1) path=path.dropLast(1)
        open(if (action == PairAction.Scan) PairStep.Search else PairStep.Test)
        return action
    }
    fun back(): Boolean {
        pending = null
        if (path.size <= 1) return false
        path = path.dropLast(1)
        return true
    }
    fun reset() { pending = null; path=listOf(PairStep.Devices) }

    companion object {
        fun restore(values:List<String>):PairNavigation {
            val role=values.firstOrNull()?.takeIf { it=="power" || it=="hr" }
            val rest = if (role == null) values else values.drop(1)
            val steps = rest.takeWhile { value -> PairStep.entries.any { it.name == value } }
            val nav = PairNavigation(steps.map(PairStep::valueOf).ifEmpty { listOf(PairStep.Devices) }, role ?: "power")
            when (val action = rest.getOrNull(steps.size)) {
                "scan" -> nav.request(PairAction.Scan)
                "connect", "check" -> rest.getOrNull(steps.size + 1)?.let {
                    nav.request(PairAction.Test(it, action == "connect"))
                }
            }
            return nav
        }
        val Saver=listSaver<PairNavigation,String>(save={it.saved()},restore=::restore)
    }
}

/** Tab selection and the routes that share the bottom-bar host have one owner. */
internal class MainTabNavigation(tab:Int=0, area:SettingsArea?=null, pairing:PairNavigation=PairNavigation()) {
    var selected by mutableIntStateOf(tab)
        private set
    var settingsArea by mutableStateOf(area)
    val devices=pairing
    val atTabRoot get()=when(selected) {
        1 -> devices.current==PairStep.Devices
        3 -> settingsArea==null
        else -> true
    }
    fun showBar(rideDetail:Long?, panel:String?, profileOpen:Boolean)=atTabRoot && rideDetail==null && panel==null && !profileOpen
    fun select(tab:Int) {
        settingsArea=null
        devices.reset()
        selected=tab
    }
    fun openHomeSensor(kind: String, saved: Boolean) {
        select(1)
        devices.openFromHome(kind, saved)
    }
    fun openHomePairing() {
        select(1)
        devices.chooseTypeFromHome()
    }

    companion object {
        val Saver=listSaver<MainTabNavigation,String>(save={
            listOf(it.selected.toString(),it.settingsArea?.name.orEmpty()) + it.devices.saved()
        },restore={
            MainTabNavigation(it[0].toInt(),it[1].takeIf(String::isNotEmpty)?.let(SettingsArea::valueOf),
                PairNavigation.restore(it.drop(2)))
        })
    }
}

/** A prepared ride may be opened from home or from a course detail. Restore that actual caller. */
internal class MainPanels(saved: List<String> = emptyList()) {
    var path by mutableStateOf(saved)
        private set
    val current get()=path.lastOrNull()
    fun open(name:String) {
        val index=path.indexOf(name)
        path=if(index<0) path+name else path.take(index+1)
    }
    fun back() { path=path.dropLast(1) }
    fun clear() { path=emptyList() }
    companion object {
        // A rotation retains the engine's route. After process death an unstarted route is gone.
        // Return to the caller instead of silently offering to start without that route.
        fun restorePath(saved: List<String>, selectedId: String?): List<String> {
            val prepare = saved.indexOfFirst { it.startsWith("prepare:") }
            if (prepare < 0) return saved
            if (saved[prepare].substringAfter(':') != selectedId) return saved.take(prepare)
            return saved.toMutableList().apply { this[prepare] = "prepare" }
        }
        fun saver(selectedId: () -> String?) = listSaver<MainPanels, String>(
            save = { panels ->
                val id = selectedId()
                panels.path.map { if (it == "prepare" && id != null) "prepare:$id" else it }
            },
            restore = { MainPanels(restorePath(it, selectedId())) }
        )
    }
}
