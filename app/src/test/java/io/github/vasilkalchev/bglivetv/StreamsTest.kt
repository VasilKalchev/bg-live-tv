package io.github.vasilkalchev.bglivetv

import android.media.tv.TvContract.Channels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StreamsTest {
    private val now = 1_800_000_000_000L
    private val minute = 60_000L
    private val tokenized = StreamResolver.channels.first { it.name == "BNT 1" }
    private val fixed = StreamResolver.channels.first { it.name == "City TV" }

    private fun delay(channel: Channel, expiresAtMs: Long) =
        StreamCache.refreshDelayMs(channel, Stream("https://example/a.m3u8", expiresAtMs), now)

    @Test fun refreshesTenMinutesBeforeTheTokenExpires() =
        assertEquals(350 * minute, delay(tokenized, now + 360 * minute))

    @Test fun waitsAtLeastAMinute() = assertEquals(minute, delay(tokenized, now + 3 * minute))

    @Test fun refreshesNowAndThenWhenTheExpiryIsUnknown() = assertEquals(240 * minute, delay(tokenized, 0))

    @Test fun neverRefreshesAFixedAddress() = assertNull(delay(fixed, 0))

    @Test fun formatComesFromThePictureSize() {
        assertEquals(Channels.VIDEO_FORMAT_1080P, VideoFormats.formatOf(1920, 1080))
        assertEquals(Channels.VIDEO_FORMAT_1080P, VideoFormats.formatOf(1920, 800))
        assertEquals(Channels.VIDEO_FORMAT_1080P, VideoFormats.formatOf(1440, 1080))
        assertEquals(Channels.VIDEO_FORMAT_720P, VideoFormats.formatOf(1280, 720))
        assertEquals(Channels.VIDEO_FORMAT_576P, VideoFormats.formatOf(1024, 576))
        assertEquals(Channels.VIDEO_FORMAT_480P, VideoFormats.formatOf(854, 480))
        assertEquals(Channels.VIDEO_FORMAT_360P, VideoFormats.formatOf(640, 360))
        assertNull(VideoFormats.formatOf(-1, -1))
    }
}
