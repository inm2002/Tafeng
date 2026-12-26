package cn.roadmeter

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TimeSelectionTest {
    @Test fun reopeningAFullRideCannotRestoreAnUnrelatedFixedSelection() {
        val recorded = 1L..3600L
        assertEquals(true, (1201L..2400L).isFtpWindowIn(recorded))
        assertEquals(false, (0L..3600L).isFtpWindowIn(recorded))
        assertEquals(false, (0L..1199L).isFtpWindowIn(recorded))
        assertEquals(false, (2402L..3601L).isFtpWindowIn(recorded))
    }

    @Test fun firstKeystrokeReplacesPrefilledDigitsEvenIfTheTapMovedTheCursor() {
        val initial = TextFieldValue("00", TextRange(1))
        val first = editTimePart(initial, TextFieldValue("030", TextRange(2)), 2, true)
        assertEquals(TextFieldValue("3", TextRange(1)), first)
        val result = TextFieldValue("30", TextRange(2))
        assertEquals(result, editTimePart(first, result, 2, false))
        assertEquals(result, editTimePart(initial, TextFieldValue("0030", TextRange(4)), 2, true))
        assertEquals(result, editTimePart(result, TextFieldValue("301", TextRange(3)), 2, false))
    }

    @Test fun recordedWindowUsesMeasuredSecondsAndExcludesTheTrailingPause() {
        val ride = Ride(1, 0, 1800_000, 1800, 1200, 2400.0, 0.0, null, null, null, null, null, "saved")
        val samples = (1L..1200L).map { second ->
            Sample(second * 1000, second, second * 2.0, null, null, null, 200, null, null, null, null, 1)
        }
        val review = trainingReview(ride, samples, emptyList(), 0)
        val window = ftpWindow(review.recordedSeconds, 0)
        assertEquals(1L..1200L, window)
        assertEquals(200.0, selectedFtpEffort(samples, window.first, window.last, false)!!.watts, 0.0)
        assertEquals(1L..1200L, ftpWindow(review.recordedSeconds, 1800))
        assertEquals(LongRange.EMPTY, review.copy(samples = emptyList()).recordedSeconds)
    }

    @Test fun segmentClockCanStartAtZeroAndFixedWindowMovesFromEitherEdge() {
        val bounds = 0L..1800L
        val first = ftpWindow(bounds, 0)
        assertEquals(0L..1199L, first)
        assertEquals(100L..1299L, TimeEdit.Fixed.move(bounds, first, false, 100))
        assertEquals(100L..1299L, TimeEdit.Fixed.move(bounds, first, true, 1299))
        assertEquals(601L..1800L, TimeEdit.Fixed.move(bounds, first, false, 1800))
        assertEquals(first, TimeEdit.Fixed.move(bounds, first, true, 400))
    }

    @Test fun freeAdjustmentNeverMovesTheOppositeEdge() {
        val bounds = 30L..800L
        val range = 45L..610L
        assertEquals(30L..610L, TimeEdit.Free.move(bounds, range, false, 0))
        assertEquals(45L..800L, TimeEdit.Free.move(bounds, range, true, 901))
        assertEquals(610L..610L, TimeEdit.Free.move(bounds, range, false, 621))
        assertEquals(45L..45L, TimeEdit.Free.move(bounds, range, true, 39))
        assertEquals(1L..99L, TimeEdit.EndOnly.move(1L..99L, 1L..88L, true, 100))
    }

    @Test fun manualInputChecksClockPartsAndAllowedTime() {
        val limits = 91L..100_000L
        assertEquals(91L, parseRideTime("00", "01", "31", limits))
        assertEquals(90_000L, parseRideTime("25", "00", "00", limits))
        assertNull(parseRideTime("00", "01", "30", limits))
        assertNull(parseRideTime("00", "60", "00", limits))
        assertNull(parseRideTime("00", "02", "60", limits))
        assertNull(parseRideTime("00", "02", "", limits))
        assertNull(parseRideTime("28", "00", "00", limits))
    }
}
