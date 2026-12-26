package io.github.vasilkalchev.bglivetv

import org.junit.Assert.assertEquals
import org.junit.Test

class RepeatedFramesTest {
    private val frames = RepeatedFrames()

    @Test
    fun findsOnlyTheRepeatedFrame() {
        val times = listOf(0L, 21_333, 42_666, 42_667, 64_000, 85_333)
        assertEquals(listOf(false, false, false, true, false, false), times.map(frames::isRepeated))
    }

    @Test
    fun acceptsJumpsBothWays() {
        assertEquals(listOf(false, false, false), listOf(1_000_000L, 5_000_000L, 500_000L).map(frames::isRepeated))
    }

    @Test
    fun startsOverAfterASeekToTheSamePlace() {
        frames.isRepeated(1_000_000)
        frames.reset()
        assertEquals(false, frames.isRepeated(1_000_000))
    }
}
