package cn.roadmeter

import java.util.concurrent.Executor

/** All submissions and completions run on the owner thread. The serial executor owns
 * database writes. A boundary follows every preceding sample without blocking the owner.
 * Do not accept another control or sample until that boundary has been acknowledged.
 */
internal class RecordingWriteQueue(private val serial: Executor, private val owner: Executor) {
    var pending = false
        private set

    fun execute(write: () -> Unit) = serial.execute(write)

    fun boundary(
        writes: RecordingWrites,
        persist: () -> Unit,
        complete: (RuntimeException?) -> Unit
    ) {
        check(!pending)
        pending = true
        serial.execute {
            // The first failed sample invalidates everything queued behind it.
            val failure = writes.takeFailure() ?: try {
                persist()
                writes.takeFailure()
            } catch (e: RuntimeException) {
                e
            }
            owner.execute {
                pending = false
                complete(failure)
            }
        }
    }
}

/**
 * The single writer owns this during sampling. The main thread may use it only after
 * the last queued operation has completed. A failed sample blocks later checkpoints until recovery, even
 * if a pause or save is already waiting on the main thread when the failure occurs.
 */
internal class RecordingWrites(initial:Checkpoint?) {
    var committed:Checkpoint?=initial
        private set
    @Volatile var failure:RuntimeException?=null
        private set

    fun save(next:Checkpoint, persist:()->Unit):Boolean {
        if(failure!=null) return false
        try {
            val current=committed
            check(current!=null && current.id==next.id && current.start==next.start && current.state!="saved") {
                "Checkpoint no longer belongs to the active ride"
            }
            persist()
        } catch(e:RuntimeException) {
            failure=e
            return false
        }
        committed=next
        return true
    }

    fun takeFailure():RuntimeException? = failure.also { failure=null }

    /** A failed recovery write leaves the original running checkpoint available for retry. */
    fun interrupt(persist:(Checkpoint,RideEvent)->Unit):Boolean {
        if(failure!=null) return false
        val c=committed ?: return true
        if(c.state!="recording") return true
        val recovery=c.copy(state="recovery")
        return save(recovery) { persist(recovery,RideEvent(c.last,false,"interrupted")) }
    }
}
