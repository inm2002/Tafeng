package cn.roadmeter

/** Small in-memory counters shared by main-thread commits and the performance worker's drain.
 * Elapsed composition-to-commit latency includes nested work/scheduling; it is not CPU time. */
internal class CompositionStats(private val capacity:Int=64) {
    init {require(capacity>=2)}
    private data class Key(val screen:String,val section:String)
    private class Bucket {
        var commits=0L;var totalNs=0.0;var maximumNs=0L
    }
    private val groups=LinkedHashMap<Key,Bucket>()
    @Synchronized fun record(screen:String,section:String,elapsedNs:Long) {
        if(elapsedNs<0)return
        var key=Key(screen,section)
        if(key !in groups && groups.size>=capacity-1)key=Key("other","other")
        val bucket=groups.getOrPut(key){Bucket()}
        bucket.commits++;bucket.totalNs+=elapsedNs;bucket.maximumNs=maxOf(bucket.maximumNs,elapsedNs)
    }
    @Synchronized fun drain():List<Map<String,Any>> {
        val result=groups.map {(key,bucket)->mapOf<String,Any>(
            "screen" to key.screen,"section" to key.section,"commits" to bucket.commits,
            "compositionToCommitTotalMs" to bucket.totalNs/1_000_000.0,
            "compositionToCommitMaxMs" to bucket.maximumNs/1_000_000.0,
            "notCpuTime" to true)}
        groups.clear()
        return result
    }
}
