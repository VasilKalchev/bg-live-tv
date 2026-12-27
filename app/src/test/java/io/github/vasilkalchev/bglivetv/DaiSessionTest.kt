package io.github.vasilkalchev.bglivetv

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Test

class DaiSessionTest {
    // Two seconds pass while the oldest six seconds of video drop off.
    @Test fun keepsMovingForwardWhenOldVideoDropsOff() {
        val start = 1_800_000_000_000L
        assertEquals(
            2_000L,
            DaiSession.steadyPosition(1_766_000, start + 6_000, -6_000) - DaiSession.steadyPosition(1_770_000, start, 0),
        )
    }

    @Test fun worksWithoutClockTimes() = assertEquals(
        2_000L,
        DaiSession.steadyPosition(1_766_000, C.TIME_UNSET, -6_000) - DaiSession.steadyPosition(1_770_000, C.TIME_UNSET, 0),
    )
}
