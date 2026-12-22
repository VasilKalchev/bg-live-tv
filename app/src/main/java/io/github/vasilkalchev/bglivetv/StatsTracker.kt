package io.github.vasilkalchev.bglivetv

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.BandwidthMeter
import java.util.Locale

/** Collects playback statistics and formats them for the on-screen overlay. */
@OptIn(UnstableApi::class)
class StatsTracker(
    private val player: ExoPlayer,
    private val bandwidthMeter: BandwidthMeter,
) : AnalyticsListener {

    private var videoDecoder = "-"
    private var audioDecoder = "-"
    private var droppedFrames = 0L
    private var segmentBitrate = 0L // measured from the last downloaded media segment
    private var segmentDownloadSpeed = 0L
    private var lastRendered = -1
    private var lastRenderedAt = 0L
    private var renderedFps = 0.0
    var variants: List<Format> = emptyList()
        private set

    fun reset() {
        droppedFrames = 0
        segmentBitrate = 0
        segmentDownloadSpeed = 0
        lastRendered = -1
        renderedFps = 0.0
        variants = emptyList()
    }

    override fun onVideoDecoderInitialized(
        eventTime: AnalyticsListener.EventTime, decoderName: String,
        initializedTimestampMs: Long, initializationDurationMs: Long,
    ) {
        videoDecoder = decoderName
    }

    override fun onAudioDecoderInitialized(
        eventTime: AnalyticsListener.EventTime, decoderName: String,
        initializedTimestampMs: Long, initializationDurationMs: Long,
    ) {
        audioDecoder = decoderName
    }

    override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
        this.droppedFrames += droppedFrames
    }

    override fun onLoadCompleted(
        eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData,
    ) {
        if (mediaLoadData.dataType != C.DATA_TYPE_MEDIA) return
        val mediaMs = mediaLoadData.mediaEndTimeMs - mediaLoadData.mediaStartTimeMs
        if (mediaMs > 0) segmentBitrate = loadEventInfo.bytesLoaded * 8_000 / mediaMs
        if (loadEventInfo.loadDurationMs > 0) {
            segmentDownloadSpeed = loadEventInfo.bytesLoaded * 8_000 / loadEventInfo.loadDurationMs
        }
    }

    override fun onTracksChanged(eventTime: AnalyticsListener.EventTime, tracks: androidx.media3.common.Tracks) {
        variants = tracks.groups
            .filter { it.type == C.TRACK_TYPE_VIDEO }
            .flatMap { g -> (0 until g.length).map { g.getTrackFormat(it) } }
            .sortedByDescending { it.height }
    }

    /** Call about once a second. */
    fun render(
        channel: String, tokenExpiresAtMs: Long, display: String,
        extra: List<Pair<String, String>> = emptyList(),
    ): String {
        updateRenderedFps()
        val v = player.videoFormat
        val a = player.audioFormat
        val size = player.videoSize
        val sb = StringBuilder()
        fun line(label: String, value: String) = sb.append(String.format(Locale.US, "%-10s %s\n", label, value))

        line("Channel", channel)
        line("State", stateName(player.playbackState) + if (player.isPlaying) " (playing)" else "")
        if (v != null) {
            val w = if (size.width > 0) size.width else v.width
            val h = if (size.height > 0) size.height else v.height
            line("Video", "${w}x$h  ${codecName(v)}")
            val declared = if (v.frameRate > 0) " (declared ${fmt(v.frameRate.toDouble())})" else ""
            line("Frame rate", "${fmt(renderedFps)} fps$declared")
            line("Variant", "${mbps(v.bitrate.toLong())} declared, ${mbps(segmentBitrate)} measured")
        } else {
            line("Video", "-")
        }
        if (variants.isNotEmpty()) {
            line("Available", variants.joinToString("  ") { "${it.height}p" })
        }
        line("V decoder", videoDecoder)
        if (a != null) {
            val ch = if (a.channelCount > 0) "${a.channelCount}ch" else ""
            val rate = if (a.sampleRate > 0) "${a.sampleRate / 1000.0} kHz" else ""
            line("Audio", listOf(codecName(a), rate, ch, mbps(a.bitrate.toLong())).filter { it.isNotEmpty() && it != "-" }.joinToString("  "))
        }
        line("A decoder", audioDecoder)
        line("Network", "${mbps(bandwidthMeter.bitrateEstimate)} est., last segment ${mbps(segmentDownloadSpeed)}")
        line("Buffer", "${fmt(player.totalBufferedDuration / 1000.0)} s")
        val offset = player.currentLiveOffset
        if (offset != C.TIME_UNSET) line("Behind live", "${fmt(offset / 1000.0)} s")
        val counters = player.videoDecoderCounters
        line("Frames", "dropped $droppedFrames, rendered ${counters?.renderedOutputBufferCount ?: 0}")
        line("Speed", String.format(Locale.US, "%.2fx", player.playbackParameters.speed))
        extra.forEach { (k, v) -> line(k, v) }
        line("Display", display)
        if (tokenExpiresAtMs > 0) {
            val min = (tokenExpiresAtMs - System.currentTimeMillis()) / 60_000
            line("Token", "expires in ${min / 60}h ${min % 60}m")
        }
        return sb.toString().trimEnd()
    }

    private fun updateRenderedFps() {
        val rendered = player.videoDecoderCounters?.renderedOutputBufferCount ?: return
        val now = SystemClock.elapsedRealtime()
        if (lastRendered >= 0 && now > lastRenderedAt && rendered >= lastRendered) {
            renderedFps = (rendered - lastRendered) * 1000.0 / (now - lastRenderedAt)
        }
        lastRendered = rendered
        lastRenderedAt = now
    }

    private fun codecName(f: Format): String {
        val codecs = f.codecs
        return when {
            codecs == null -> f.sampleMimeType?.substringAfter('/') ?: "-"
            codecs.startsWith("avc1") -> "H.264 ${avcProfile(codecs)}"
            codecs.startsWith("hvc1") || codecs.startsWith("hev1") -> "H.265"
            codecs.startsWith("mp4a.40.2") -> "AAC-LC"
            codecs.startsWith("mp4a") -> "AAC"
            else -> codecs
        }
    }

    /** avc1.PPCCLL: profile and level from the hex codec string. */
    private fun avcProfile(codecs: String): String = try {
        val hex = codecs.substringAfter('.')
        val profile = when (hex.substring(0, 2).toInt(16)) {
            66 -> "Baseline"; 77 -> "Main"; 100 -> "High"; else -> "profile ${hex.substring(0, 2).toInt(16)}"
        }
        val level = hex.substring(4, 6).toInt(16)
        "$profile L${level / 10}.${level % 10}"
    } catch (e: Exception) {
        ""
    }

    private fun stateName(s: Int) = when (s) {
        Player.STATE_IDLE -> "idle"
        Player.STATE_BUFFERING -> "buffering"
        Player.STATE_READY -> "ready"
        Player.STATE_ENDED -> "ended"
        else -> "?"
    }

    private fun mbps(bps: Long) = if (bps <= 0) "-" else String.format(Locale.US, "%.2f Mbps", bps / 1e6)
    private fun fmt(d: Double) = String.format(Locale.US, "%.1f", d)
}
