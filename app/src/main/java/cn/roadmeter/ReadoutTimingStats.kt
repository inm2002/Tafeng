package cn.roadmeter

/** Fixed-size counters for retained diagnostic events. Percentiles are upper bounds in milliseconds. */
internal class ReadoutTimingStats {
    private companion object {
        val metrics=setOf("speed","cadence","grade","heart","power","power3s","estimate3s","estimate30s")
        val reasons=setOf("no_new_fix","speed_unavailable","no_fresh_fix","no_reliable_height",
            "too_slow","height_baseline","awaiting_crank_interval","no_fresh_power_packet","no_crank_data","no_new_crank_packet",
            "no_packet","before_recording_block","no_fresh_value","no_new_packet",
            "estimate_window","profile_missing","model_input_range","gps_permission","gps_disabled","gps_unavailable",
            "vertical_accuracy_poor","vertical_accuracy_invalid","vertical_accuracy_missing","height_outlier","selected_datum_unavailable","altitude_missing","altitude_invalid")
    }
    private class Timing {
        private val limits=longArrayOf(0,5,10,16,33,50,80,100,150,250,500,750,1000,1500,2000,3000,5000,10000,30000)
        private val counts=IntArray(limits.size+1)
        var n=0;var sum=0L;var max=0L
        fun add(value:Long) {
            if(value !in 0..600_000)return
            val index=limits.binarySearch(value).let {if(it<0)-it-1 else it}
            counts[index]++;n++;sum+=value;max=maxOf(max,value)
        }
        private fun percentile(p:Int):Long? {
            var remaining=(n*p+99)/100
            if(remaining==0)return null
            for(i in counts.indices) {remaining-=counts[i];if(remaining<=0)return limits.getOrElse(i){max}}
            return null
        }
        fun summary()=mapOf("count" to n,"meanMs" to (if(n==0)null else sum.toDouble()/n),
            "p50UpperMs" to percentile(50),"p95UpperMs" to percentile(95),"maxMs" to max.takeIf {n>0})
    }
    private val timings=linkedMapOf<String,MutableMap<String,Timing>>()
    private val missing=linkedMapOf<String,MutableMap<String,Int>>()
    private var session:String?=null
    private val lastSeen=mutableMapOf<String,Long>()
    fun draw(metric:String,received:Long?,published:Long?,drawn:Long?,measured:Long?,source:String="",generated:Long?=null) {
        val model=metric=="estimate3s" || metric=="estimate30s"
        val origin=(if(model)generated else received) ?: return
        if(metric !in metrics || drawn==null)return
        // Snapshot files are chronological. A dial and a data cell may draw the same observation.
        if(source!=session) {lastSeen.clear();session=source}
        if(origin<=(lastSeen[metric] ?: -1))return
        lastSeen[metric]=origin
        val streams=timings.getOrPut(metric){linkedMapOf()}
        fun interval(key:String,start:Long?,end:Long?) {
            if(start!=null && end!=null && end>=start)streams.getOrPut(key){Timing()}.add(end-start)
        }
        interval(if(model)"generateToDraw" else "receiveToDraw",origin,drawn)
        interval(if(model)"generateToPublish" else "receiveToPublish",origin,published)
        interval("publishToDraw",published,drawn)
        if(metric=="speed" || metric=="grade")interval("fixToReceive",measured,received)
    }
    fun missing(field:String,reason:String?) {
        if(reason==null || reason !in reasons)return
        val counts=missing.getOrPut(field){linkedMapOf()}
        counts[reason]=(counts[reason] ?: 0)+1
    }
    fun summary():Map<String,Any?> = mapOf("drawTimings" to timings.mapValues {(_,group)->group.mapValues {it.value.summary()}},
        "missingSamples" to missing)
}
