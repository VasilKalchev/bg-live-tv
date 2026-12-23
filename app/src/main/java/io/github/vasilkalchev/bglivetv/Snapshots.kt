package io.github.vasilkalchev.bglivetv

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.TextureView
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Recent pictures of the channels that aren't playing. A second, silent player visits them one at a
 * time and copies a frame. It only runs between [start] and [stop], so it costs nothing while watching.
 *
 * [texture] has to be on screen to get frames; it sits behind the video, where nobody sees it.
 */
@OptIn(UnstableApi::class)
class Snapshots(private val context: Context, private val texture: TextureView, private val adUi: ViewGroup) {

    /** Called on the main thread with the name of a channel that has a new picture. */
    var onPicture: (String) -> Unit = {}

    private class Picture(val bitmap: Bitmap, val at: Long)

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newFixedThreadPool(2) // so a slow ad server (bTV) doesn't hold up the others
    private val pictures = HashMap<String, Picture>()
    private val retryAt = HashMap<String, Long>()
    private val streams = ConcurrentHashMap<String, Pair<Stream, Long>>()
    private val http = DefaultHttpDataSource.Factory()
        .setUserAgent(StreamResolver.USER_AGENT)
        .setAllowCrossProtocolRedirects(true)
        .setConnectTimeoutMs(10_000)
        .setReadTimeoutMs(10_000)

    private var player: ExoPlayer? = null
    private var dai: DaiSession? = null
    private var wanted: List<Channel> = emptyList()
    private var visiting: Channel? = null
    private var visit = 0 // stale results are dropped
    private var visitedAt = 0L
    private var firstFrameAt = 0L

    private val tick = object : Runnable {
        override fun run() {
            step()
            main.postDelayed(this, 250)
        }
    }

    /** The channel's last picture, unless it is too old to say what is on. */
    fun picture(channel: String): Bitmap? =
        pictures[channel]?.takeIf { SystemClock.elapsedRealtime() - it.at < MAX_AGE_MS }?.bitmap

    /** Starts taking pictures of [channels], the first ones first. Call again to change them. */
    fun start(channels: List<Channel>) {
        wanted = channels
        if (visiting != null && visiting !in channels) leave()
        main.removeCallbacks(tick)
        // Opening and closing the controls for a pause shouldn't load anything.
        main.postDelayed(tick, if (player == null) START_DELAY_MS else 0)
    }

    fun stop() {
        main.removeCallbacks(tick)
        leave()
        player?.release()
        player = null
        dai?.release()
        dai = null
    }

    fun release() {
        stop()
        main.removeCallbacksAndMessages(null)
        io.shutdownNow()
    }

    private fun step() {
        val now = SystemClock.elapsedRealtime()
        visiting?.let { channel ->
            if (firstFrameAt > 0 && now - firstFrameAt >= SETTLE_MS) {
                // Half a second of video later, so it isn't a half-decoded picture.
                texture.bitmap?.let {
                    pictures[channel.name] = Picture(it, now)
                    onPicture(channel.name)
                }
                leave()
            } else if (firstFrameAt == 0L && now - visitedAt > LOAD_TIMEOUT_MS) {
                fail(channel, "timed out")
            }
        }
        if (visiting != null) return
        val due = wanted.filter { (retryAt[it.name] ?: 0) <= now }
        val next = due.firstOrNull { picture(it.name) == null }
            ?: due.filter { now - (pictures[it.name]?.at ?: 0) > REFRESH_MS }.minByOrNull { pictures[it.name]?.at ?: 0 }
            ?: return
        go(next)
    }

    private fun go(channel: Channel) {
        val p = player ?: createPlayer().also { player = it }
        val id = ++visit
        visiting = channel
        visitedAt = SystemClock.elapsedRealtime()
        firstFrameAt = 0
        val session = if (channel.dai == null) null else dai ?: DaiSession(context, adUi, { null }, {}).also { dai = it }
        io.execute {
            val result = runCatching { resolve(channel, session) }
            main.post {
                if (id != visit || visiting !== channel) return@post
                result.onSuccess {
                    http.setDefaultRequestProperties(
                        mapOf("Referer" to channel.pageReferer, "Origin" to StreamResolver.originOf(channel.pageReferer))
                    )
                    p.setMediaItem(
                        MediaItem.Builder().setUri(Uri.parse(it.url)).setMimeType(MimeTypes.APPLICATION_M3U8).build()
                    )
                    p.prepare()
                    p.play()
                }.onFailure { fail(channel, it.message ?: "could not load") }
            }
        }
    }

    private fun leave() {
        visit++
        visiting = null
        firstFrameAt = 0
        player?.stop()
        player?.clearMediaItems()
    }

    private fun fail(channel: Channel, message: String) {
        Log.w(TAG, "${channel.name}: $message") // the channel's logo stays in place of the picture
        streams.remove(channel.name) // most errors are an expired token or session
        retryAt[channel.name] = SystemClock.elapsedRealtime() + RETRY_MS
        leave()
    }

    /** Off the main thread. Reuses an address while it is good. */
    private fun resolve(channel: Channel, session: DaiSession?): Stream {
        val now = System.currentTimeMillis()
        streams[channel.name]?.let { (stream, at) ->
            val fresh = if (stream.expiresAtMs > 0) stream.expiresAtMs - now > 60_000L else now - at < MAX_URL_AGE_MS
            if (fresh) return stream
        }
        val config = channel.dai
        val stream = when {
            config != null -> checkNotNull(session).newSession(config)
            channel.lowQualityUrl != null -> Stream(channel.lowQualityUrl, 0L)
            else -> StreamResolver.resolve(channel)
        }
        streams[channel.name] = stream to now
        return stream
    }

    private fun createPlayer(): ExoPlayer {
        // The pictures are small: the lowest variant is enough and saves bandwidth and decoder time.
        val tracks = DefaultTrackSelector(context).apply {
            setParameters(
                buildUponParameters()
                    .setForceLowestBitrate(true)
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            )
        }
        return ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(http))
            .setTrackSelector(tracks)
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(3_000, 6_000, 500, 1_000).build())
            .build()
            .apply {
                setVideoTextureView(texture)
                addListener(object : Player.Listener {
                    override fun onRenderedFirstFrame() {
                        if (visiting != null) firstFrameAt = SystemClock.elapsedRealtime()
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        visiting?.let { fail(it, error.errorCodeName) }
                    }
                })
            }
    }

    private companion object {
        const val TAG = "Snapshots"
        const val START_DELAY_MS = 700L
        const val SETTLE_MS = 500L
        const val LOAD_TIMEOUT_MS = 15_000L
        const val RETRY_MS = 60_000L
        const val REFRESH_MS = 60_000L
        const val MAX_AGE_MS = 10 * 60_000L
        const val MAX_URL_AGE_MS = 30 * 60_000L
    }
}
