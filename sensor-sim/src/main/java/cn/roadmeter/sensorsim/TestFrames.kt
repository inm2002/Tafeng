package cn.roadmeter.sensorsim

/** One revolution per second; begin near wrap to exercise the receiver's 16-bit counters. */
internal class TestFrames {
    private var turns = 65532
    private var crankTime = 63488
    private var clock = crankTime
    private var ticks = 0
    fun step(coasting: Boolean): Pair<ByteArray, ByteArray> {
        ticks++
        clock = (clock + 1024) and 65535
        if (!coasting) {
            turns = (turns + 1) and 65535
            crankTime = clock
        }
        val watts = if (coasting) 0 else 175 + ticks % 26
        val power = byteArrayOf(32, 0, watts.toByte(), (watts ushr 8).toByte(), turns.toByte(),
            (turns ushr 8).toByte(), crankTime.toByte(), (crankTime ushr 8).toByte())
        return power to byteArrayOf(0, (136 + ticks % 12).toByte())
    }
}
