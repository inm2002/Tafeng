package cn.roadmeter

/** Process-local ride ownership. A persisted ride is never proof that a recorder is still running. */
internal class RideFocusSession {
    var riding = false
        private set
    var overridden = false
        private set
    var meterVisible = false
        private set
    var reconciled = false
        private set

    fun beginReconcile(): Boolean {
        if (reconciled) return false
        reconciled = true
        return !riding
    }

    fun setRiding(value: Boolean): Boolean {
        if (riding == value) return false
        riding = value
        overridden = false
        return true
    }

    fun respectSystemOverride() { if (riding) overridden = true }
    fun setMeterVisible(value:Boolean):Boolean {
        if(meterVisible==value)return false
        meterVisible=value
        return true
    }
    fun retryReconcile() { if (!riding) reconciled = false }
    fun resetOverride() { overridden = false }
    fun wantsFocus(enabled: Boolean, supported: Boolean, access: Boolean): Boolean =
        riding && meterVisible && enabled && supported && access && !overridden
}

internal fun isFocusRideState(state: String): Boolean =
    state == "recording" || state == "paused" || state == "autoPaused"
