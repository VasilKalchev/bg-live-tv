package io.github.vasilkalchev.bglivetv

import org.junit.Assert.assertEquals
import org.junit.Test

class TimeshiftRecorderTest {
    @Test
    fun startsWithTheLastThreeSegments() {
        assertEquals(0, TimeshiftRecorder.startIndex(listOf(10_000L, 10_000L, 10_000L), 0))
        assertEquals(7, TimeshiftRecorder.startIndex(List(10) { 6_000L }, 0))
        assertEquals(0, TimeshiftRecorder.startIndex(listOf(6_000L), 0))
    }

    @Test
    fun startsEarlierWhenThreeSegmentsAreTooShort() {
        assertEquals(3, TimeshiftRecorder.startIndex(List(10) { 6_000L }, 40_000)) // 7 segments, 42 s
        assertEquals(0, TimeshiftRecorder.startIndex(List(5) { 6_000L }, 40_000)) // all there is
    }

    @Test
    fun keepsAllOfFiveSegmentsThatCameAtOnce() {
        // The subtitled feed on 2026-12-27: 12519 was the newest, then 12524.
        val firstWanted = 12515 + TimeshiftRecorder.startIndex(List(10) { 6_000L }, 40_000)
        assertEquals(true, firstWanted <= 12520)
    }
}
