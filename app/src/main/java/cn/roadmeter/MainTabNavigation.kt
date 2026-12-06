package cn.roadmeter

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.listSaver

internal enum class PairStep { Devices, Detail, Type, Prepare, Phone, Search, Test }

/** Pairing may be entered from setup, an existing sensor, or a direct search. Remember the actual path. */
internal class PairNavigation(restored: List<PairStep> = listOf(PairStep.Devices), initialRole:String="power") {
    var role by mutableStateOf(initialRole)
    var scanRequested by mutableStateOf(false)
        private set
    fun requestScan() { scanRequested=true }
    fun consumeScanRequest() { scanRequested=false }
    fun openDevice(kind:String) { role=kind;open(PairStep.Detail) }
    fun saved()=listOf(role)+path.map { it.name }
    var path by mutableStateOf(restored)
        private set
    val current get()=path.last()
    fun open(step: PairStep) {
        val previous=path.indexOf(step)
        path=if(previous<0) path+step else path.take(previous+1)
    }
    fun back() {
        if(path.size>1)path=path.dropLast(1)
    }
    fun reset() { path=listOf(PairStep.Devices);scanRequested=false }

    companion object {
        fun restore(values:List<String>):PairNavigation {
            val role=values.firstOrNull()?.takeIf { it=="power" || it=="hr" }
            val steps=if(role==null) values else values.drop(1)
            return PairNavigation(steps.map(PairStep::valueOf).ifEmpty { listOf(PairStep.Devices) },role ?: "power")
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
        val Saver=listSaver<MainPanels,String>(save={it.path},restore={MainPanels(it)})
    }
}
