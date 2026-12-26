package cn.roadmeter

/** An SQLite row ID may be reused after deletion while the system picker is open. */
internal data class FitExportTarget(val id: Long, val startMs: Long) {
    private fun matches(ride: Ride?) =
        ride != null && ride.id == id && ride.startMs == startMs && ride.status == "saved"

    /** Saved samples are immutable. Check again after reading, before opening the output stream. */
    fun encodeIfCurrent(lookup: (Long) -> Ride?, encode: (Ride) -> ByteArray): ByteArray? {
        val ride = lookup(id)?.takeIf(::matches) ?: return null
        val bytes = encode(ride)
        return bytes.takeIf { matches(lookup(id)) }
    }
}
