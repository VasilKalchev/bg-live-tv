package io.github.vasilkalchev.bglivetv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdWatcherTest {
    @Test fun tellsAdsFromTheProgramme() {
        assertTrue(AdWatcher.isAd("https://dai.google.com/linear/pods/v1/seg/network/1/custom_asset/x/pod/2/profile/y/0.ts"))
        assertFalse(AdWatcher.isAd("https://cdn.btv.bg/ssai/btv/stream1_514093.ts"))
    }

    @Test fun everyStepIsQuieterThanTheOneBefore() {
        val gains = AdWatcher.OPTIONS.map(AdWatcher::gain)
        assertEquals(gains.sortedDescending(), gains)
        assertEquals(gains.size, gains.distinct().size)
        assertEquals(1f, gains.first())
        assertEquals(0f, gains.last())
    }

    // Six-second pieces: P is the programme, A an ad.
    private fun breakAt(positionMs: Long, pieces: String) = AdWatcher.findBreak(
        pieces.mapIndexed { i, c -> AdWatcher.Piece(i * 6_000_000L, c == 'A') }, pieces.length * 6_000_000L, positionMs,
    )

    @Test fun findsTheWholeBreakFromAnywhereInIt() {
        val whole = AdWatcher.AdBreak(12_000, 30_000, complete = true)
        assertEquals(whole, breakAt(12_000, "PPAAAPP"))
        assertEquals(whole, breakAt(29_999, "PPAAAPP"))
    }

    @Test fun theEndOfABreakIsTheProgrammeAgain() {
        assertNull(breakAt(11_999, "PPAAAPP"))
        assertNull(breakAt(30_000, "PPAAAPP"))
        assertNull(breakAt(0, ""))
    }

    @Test fun aBreakAtTheEndOfThePlaylistIsStillOnAir() =
        assertEquals(AdWatcher.AdBreak(6_000, 18_000, complete = false), breakAt(7_000, "PAA"))

    @Test fun roundsTheEndUpSoASeekLeavesTheAds() {
        val pieces = listOf(AdWatcher.Piece(0, true), AdWatcher.Piece(6_000_400, false))
        val end = AdWatcher.findBreak(pieces, 12_000_000, 0)!!.endMs
        assertNull(AdWatcher.findBreak(pieces, 12_000_000, end))
    }
}
