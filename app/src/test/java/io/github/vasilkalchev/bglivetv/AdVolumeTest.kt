package io.github.vasilkalchev.bglivetv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdVolumeTest {
    @Test fun tellsAdsFromTheProgramme() {
        assertTrue(AdVolume.isAd("https://dai.google.com/linear/pods/v1/seg/network/1/custom_asset/x/pod/2/profile/y/0.ts"))
        assertFalse(AdVolume.isAd("https://cdn.btv.bg/ssai/btv/stream1_514093.ts"))
    }

    @Test fun everyStepIsQuieterThanTheOneBefore() {
        val gains = AdVolume.OPTIONS.map(AdVolume::gain)
        assertEquals(gains.sortedDescending(), gains)
        assertEquals(gains.size, gains.distinct().size)
        assertEquals(1f, gains.first())
        assertEquals(0f, gains.last())
    }
}
