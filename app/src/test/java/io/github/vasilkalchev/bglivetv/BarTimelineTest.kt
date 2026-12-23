package io.github.vasilkalchev.bglivetv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BarTimelineTest {
    private val minute = 60_000L
    private val now = 1_000 * minute
    private val programme = Programme(now - 30 * minute, now + 30 * minute, "On air")

    @Test fun spansTheProgrammeAtLive() {
        val t = BarTimeline.of(now, programme, behindMs = 0, windowMs = 10 * minute, scrubbing = false)
        assertTrue(t.endsWithProgramme)
        assertEquals(programme.startMs, t.startMs)
        assertEquals(0.5f, t.played, 0.001f)
    }

    @Test fun spansTheRecordingBehindLive() {
        val t = BarTimeline.of(now, programme, behindMs = 5 * minute, windowMs = 20 * minute, scrubbing = false)
        assertFalse(t.endsWithProgramme)
        assertEquals(now - 20 * minute, t.startMs)
        assertEquals(0.75f, t.played, 0.001f)
        assertEquals(1f, t.aired, 0f)
    }

    @Test fun pausedAtLiveIsFullAlsoWithNothingRecorded() {
        assertEquals(1f, BarTimeline.of(now, programme, 0, 0, scrubbing = true).played, 0f)
        assertEquals(1f, BarTimeline.of(now, null, 1_000, 5_000, scrubbing = false).played, 0f)
    }

    @Test fun staysInsideTheBar() {
        assertEquals(0f, BarTimeline.of(now, null, 30 * minute, 20 * minute, scrubbing = false).played, 0f)
        assertEquals(1f, BarTimeline.fraction(now, now - 2 * minute, now - minute), 0f)
    }
}
