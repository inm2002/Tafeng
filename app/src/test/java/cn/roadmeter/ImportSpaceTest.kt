package cn.roadmeter

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ImportSpaceTest {
    private fun budget(free: () -> Long) = ImportSpace(free) { throw IOException("full") }

    @Test fun unknownLengthStillLeavesRoomForRideCheckpoints() {
        val space = budget { importReserveBytes + 1024 }
        space.beforeWrite(800)
        space.beforeWrite(224)
        assertThrows(IOException::class.java) { space.beforeWrite(1) }
    }

    @Test fun rejectsInvalidSizesAndOverflowBeforeStartingACopy() {
        val space = budget { importReserveBytes + 1024 }
        space.checkSize(1024)
        for (bytes in listOf(-1L,1025L,Long.MAX_VALUE)) {
            assertThrows(IOException::class.java) { space.checkSize(bytes) }
        }
        assertThrows(IOException::class.java) { budget { 0 }.beforeWrite(1) }
    }

    @Test fun periodicallyRechecksLargeImportsWhenOtherWritersUseTheVolume() {
        var queries=0
        val space = budget { if(++queries==1) importReserveBytes + 8L*1024*1024 else importReserveBytes }
        space.checkSize(8L*1024*1024)
        repeat(32) { space.beforeWrite(128*1024) }
        assertEquals(1,queries)
        assertThrows(IOException::class.java) { space.beforeWrite(128*1024) }
        assertEquals(2,queries)
    }
}
