package io.github.vasilkalchev.bglivetv

import org.junit.Assert.assertEquals
import org.junit.Test

class BarTimelineTest {
    private val minute = 60_000L
    private val now = 1_000 * minute
    private val programme = Programme(now - 30 * minute, now + 30 * minute, "On air")

    @Test fun spansTheProgrammeAtLive() {
        // 12 minutes saved, playback is 1 minute behind the newest video and half of that minute is loaded.
        val t = BarTimeline.of(now, programme, 11 * minute, 11 * minute + 30_000, 12 * minute, atLive = true)
        assertEquals(programme.startMs, t.startMs)
        assertEquals(programme.endMs, t.endMs)
        assertEquals(18 / 60f, t.savedFrom, 0.001f)
        assertEquals(29 / 60f, t.played, 0.001f)
        assertEquals(29.5f / 60f, t.savedTo, 0.001f)
        assertEquals(0.5f, t.live, 0.001f)
    }

    @Test fun spansTheRecordingBehindLive() {
        val t = BarTimeline.of(now, programme, 15 * minute, 20 * minute, 20 * minute, atLive = false)
        assertEquals(now - 20 * minute, t.startMs)
        assertEquals(now, t.endMs)
        assertEquals(0f, t.savedFrom, 0f)
        assertEquals(0.75f, t.played, 0.001f)
        assertEquals(1f, t.savedTo, 0f)
        assertEquals(1f, t.live, 0f)
    }

    @Test fun spansTheRecordingWhilePausedAtLive() {
        val t = BarTimeline.of(now, programme, 9 * minute, 10 * minute, 10 * minute, atLive = false)
        assertEquals(now - 10 * minute, t.startMs)
        assertEquals(0.9f, t.played, 0.001f)
    }

    @Test fun onlyTheProgrammeWhileNothingPlaysYet() {
        val t = BarTimeline.of(now, programme, 0, 0, 0, atLive = true)
        assertEquals(0.5f, t.played, 0.001f)
        assertEquals(t.savedFrom, t.savedTo, 0f)
        assertEquals(0.5f, t.live, 0.001f)
    }

    @Test fun behindOnlyWhenTheViewerLeftLiveOrFellFarBack() {
        // BNT 1's subtitled feed moves its live point by itself.
        assertEquals(false, BarTimeline.isBehind(12_000, left = false, jumpMs = 30_000))
        assertEquals(true, BarTimeline.isBehind(12_000, left = true, jumpMs = 30_000))
        assertEquals(true, BarTimeline.isBehind(31_000, left = false, jumpMs = 30_000))
        assertEquals(true, BarTimeline.isBehind(12_000, left = false, jumpMs = 0))
        assertEquals(true, BarTimeline.isBehind(4_000, left = true, jumpMs = 30_000)) // a rewind that ended near live
        assertEquals(false, BarTimeline.isBehind(5_000, left = false, jumpMs = 0))
    }

    @Test fun staysInsideTheBar() {
        // The window moved on while paused, and more is saved than the programme lasted.
        assertEquals(0f, BarTimeline.of(now, null, -minute, 0, 20 * minute, atLive = false).played, 0f)
        assertEquals(0f, BarTimeline.of(now, programme, 90 * minute, 90 * minute, 90 * minute, atLive = true).savedFrom, 0f)
        assertEquals(1f, BarTimeline.fraction(now, now - 2 * minute, now - minute), 0f)
    }
}
