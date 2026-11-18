package cn.roadmeter

/** Deduplicate repeated updates while retaining a strictly bounded, transient history. */
internal class RideMessageWindow {
    private val seen=LinkedHashMap<String,Long>()
    fun accept(key:String,now:Long):Boolean {
        seen.entries.removeAll {now-it.value>30_000 || now<it.value}
        val previous=seen[key]
        if(previous!=null && now-previous<30_000)return false
        seen[key]=now
        while(seen.size>64)seen.remove(seen.keys.first())
        return true
    }
}
