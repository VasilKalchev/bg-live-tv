package io.github.vasilkalchev.bglivetv

import android.content.Context
import android.os.Handler
import androidx.media3.common.C
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import kotlin.math.abs

/**
 * Finds audio frames that have the same time as the one before them.
 *
 * BNT's subtitled feed has one such frame about every 20 seconds. Played, each one makes the sound
 * 21 ms later than the picture, until the player notices after about 200 seconds and corrects it
 * with a short freeze.
 */
class RepeatedFrames {
    private var lastTimeUs = C.TIME_UNSET

    /** Whether the frame at [timeUs] repeats the time of the last one that didn't. */
    fun isRepeated(timeUs: Long): Boolean {
        // Real frames are at least 10 ms apart, the times are rounded by much less.
        if (lastTimeUs != C.TIME_UNSET && abs(timeUs - lastTimeUs) < 2_000) return true
        lastTimeUs = timeUs
        return false
    }

    fun reset() {
        lastTimeUs = C.TIME_UNSET
    }
}

/** The normal renderers, but the audio one leaves out [RepeatedFrames] before they are decoded. */
class AppRenderersFactory(context: Context) : DefaultRenderersFactory(context) {
    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        out += object : MediaCodecAudioRenderer(
            context, codecAdapterFactory, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, audioSink,
        ) {
            private val repeated = RepeatedFrames()

            override fun onPositionReset(positionUs: Long, joining: Boolean, sampleStreamIsResetToKeyFrame: Boolean) {
                repeated.reset()
                super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame)
            }

            override fun shouldSkipDecoderInputBuffer(buffer: DecoderInputBuffer): Boolean =
                repeated.isRepeated(buffer.timeUs) || super.shouldSkipDecoderInputBuffer(buffer)
        }
    }
}
