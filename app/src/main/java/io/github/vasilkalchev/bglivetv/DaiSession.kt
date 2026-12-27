package io.github.vasilkalchev.bglivetv

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Metadata
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import com.google.ads.interactivemedia.v3.api.AdEvent
import com.google.ads.interactivemedia.v3.api.AdsLoader
import com.google.ads.interactivemedia.v3.api.ImaSdkFactory
import com.google.ads.interactivemedia.v3.api.StreamManager
import com.google.ads.interactivemedia.v3.api.player.VideoProgressUpdate
import com.google.ads.interactivemedia.v3.api.player.VideoStreamPlayer
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Google Cloud Video Stitcher settings used by a channel's own web player (bTV). */
data class DaiConfig(
    val tokenUrl: String,
    val networkCode: String,
    val customAssetKey: String,
    val liveStreamEventId: String,
    val region: String,
    val projectNumber: String,
)

/**
 * Starts a live stream session the way the channel's website does: a Google IMA DAI
 * "video stitcher" stream request, which returns an HLS URL with the channel's ads stitched in.
 * The IMA SDK reports ad playback from the ID3 tags in the stream, which [onMetadata] forwards.
 *
 * [newSession] blocks, so call it from a background thread. Everything else runs on the main thread.
 */
@OptIn(UnstableApi::class)
class DaiSession(
    private val context: Context,
    private val adUi: ViewGroup,
    private val player: () -> ExoPlayer?,
) : VideoStreamPlayer {

    private val main = Handler(Looper.getMainLooper())
    private val sdk = ImaSdkFactory.getInstance()
    private val callbacks = CopyOnWriteArrayList<VideoStreamPlayer.VideoStreamPlayerCallback>()
    private var loader: AdsLoader? = null
    private var manager: StreamManager? = null

    @Volatile private var pendingUrl: String? = null
    @Volatile private var pendingError: String? = null
    @Volatile private var latch: CountDownLatch? = null

    /** Fetches a fresh token and starts a new session. Returns the stream URL. Blocking. */
    fun newSession(config: DaiConfig): Stream {
        val token = fetchToken(config.tokenUrl)
        val done = CountDownLatch(1)
        pendingUrl = null
        pendingError = null
        latch = done
        main.post { start(config, token) }
        if (!done.await(30, TimeUnit.SECONDS)) throw IOException("ad server did not answer")
        pendingError?.let { throw IOException(it) }
        return Stream(pendingUrl ?: throw IOException("no stream URL"), 0L)
    }

    private fun fetchToken(url: String): String {
        val (body, _) = StreamResolver.fetchText(url, referer = "https://btvplus.bg/")
        return JSONObject(body).getString("access_token")
    }

    private fun start(config: DaiConfig, token: String) {
        release()
        val settings = sdk.createImaSdkSettings().apply { language = "bg" }
        val container = ImaSdkFactory.createStreamDisplayContainer(adUi, this)
        val l = sdk.createAdsLoader(context, settings, container)
        loader = l
        l.addAdErrorListener { finish(error = "Ad server: ${it.error.message}") }
        l.addAdsLoadedListener { e ->
            val m = e.streamManager ?: return@addAdsLoadedListener finish(error = "no stream from ad server")
            manager = m
            m.addAdErrorListener { Log.w(TAG, "stream error: ${it.error.message}") }
            m.addAdEventListener { ev ->
                if (ev.type != AdEvent.AdEventType.AD_PROGRESS) {
                    val ad = ev.ad
                    val pod = ad?.adPodInfo
                    Log.i(
                        TAG, "${ev.type} pos=${player()?.currentPosition} clock=${player()?.let(::clockMs)} ad=${ad?.adId} dur=${ad?.duration} " +
                            "pod=${pod?.adPosition}/${pod?.totalAds} podMax=${pod?.maxDuration} offset=${pod?.timeOffset}"
                    )
                }
            }
            m.init()
        }
        l.requestStream(
            sdk.createVideoStitcherLiveStreamRequest(
                config.networkCode, config.customAssetKey, config.liveStreamEventId,
                config.region, config.projectNumber, token,
            )
        )
    }

    private fun finish(url: String? = null, error: String? = null) {
        pendingUrl = url
        pendingError = error
        latch?.countDown()
    }

    /** Forwards the stream's ID3 tags so the SDK can track the stitched ads. */
    fun onMetadata(metadata: Metadata) {
        for (i in 0 until metadata.length()) {
            val entry = metadata.get(i)
            if (entry is TextInformationFrame && entry.id == "TXXX") {
                entry.values.firstOrNull()?.let { text -> callbacks.forEach { it.onUserTextReceived(text) } }
            }
        }
    }

    fun onPlayingChanged(playing: Boolean) {
        callbacks.forEach { if (playing) it.onResume() else it.onPause() }
    }

    fun release() {
        manager?.destroy()
        manager = null
        loader?.release()
        loader = null
    }

    // ---- VideoStreamPlayer: the SDK drives our ExoPlayer through these ----

    override fun loadUrl(url: String, subtitles: MutableList<HashMap<String, String>>) = finish(url = url)
    override fun pause() { player()?.pause() }
    override fun resume() { player()?.play() }
    override fun seek(timeMs: Long) {} // live stream: nothing to seek to
    override fun addCallback(cb: VideoStreamPlayer.VideoStreamPlayerCallback) { callbacks.add(cb) }
    override fun removeCallback(cb: VideoStreamPlayer.VideoStreamPlayerCallback) { callbacks.remove(cb) }
    override fun onAdBreakStarted() {}
    override fun onAdBreakEnded() {}
    override fun onAdPeriodStarted() {}
    override fun onAdPeriodEnded() {}

    override fun getContentProgress(): VideoProgressUpdate {
        val p = player() ?: return VideoProgressUpdate.VIDEO_TIME_NOT_READY
        val duration = p.duration.takeIf { it != C.TIME_UNSET } ?: return VideoProgressUpdate.VIDEO_TIME_NOT_READY
        return VideoProgressUpdate(clockMs(p) ?: return VideoProgressUpdate.VIDEO_TIME_NOT_READY, duration)
    }

    /** The playback position for the SDK, or null while nothing is loaded. */
    private fun clockMs(p: ExoPlayer): Long? {
        val timeline = p.currentTimeline
        if (timeline.isEmpty) return null
        val window = timeline.getWindow(p.currentMediaItemIndex, Timeline.Window())
        val period = timeline.getPeriod(p.currentPeriodIndex, Timeline.Period())
        return steadyPosition(p.currentPosition, window.windowStartTimeMs, period.positionInWindowMs)
    }

    override fun getVolume(): Int = ((player()?.volume ?: 1f) * 100).toInt()

    companion object {
        private const val TAG = "DaiSession"

        /**
         * The player counts from the oldest video still available, so its position jumps back whenever
         * old video drops off. The SDK takes such a jump for the end of the ad break. This adds what
         * dropped off: the window's start as clock time, or relative to the period if that is unknown.
         */
        fun steadyPosition(positionMs: Long, windowStartMs: Long, periodInWindowMs: Long): Long =
            if (windowStartMs != C.TIME_UNSET) positionMs + windowStartMs else positionMs - periodInWindowMs
    }
}
