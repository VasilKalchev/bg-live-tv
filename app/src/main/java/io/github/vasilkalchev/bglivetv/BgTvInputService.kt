package io.github.vasilkalchev.bglivetv

import android.content.Context
import android.media.tv.TvContract
import android.media.tv.TvInputManager
import android.media.tv.TvInputService
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import java.util.concurrent.Executors

/**
 * Lets the TV's own channel app play our channels. The TV app owns the channel list, guide and
 * remote; when it tunes to one of our channels, it opens a [Session] here and hands it a surface
 * to draw on. The session resolves a fresh stream URL and plays it with ExoPlayer, as the app does.
 */
class BgTvInputService : TvInputService() {
    override fun onCreateSession(inputId: String): Session = PlayerSession(this)

    private class PlayerSession(private val context: Context) : Session(context) {
        private val main = Handler(Looper.getMainLooper())
        private val io = Executors.newSingleThreadExecutor()
        private val http = DefaultHttpDataSource.Factory()
            .setUserAgent(StreamResolver.USER_AGENT)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(15_000)
        private val player: ExoPlayer = ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(context).setDataSourceFactory(http))
            .setTrackSelector(
                DefaultTrackSelector(context).apply {
                    setParameters(buildUponParameters().setForceHighestSupportedBitrate(true))
                }
            )
            .build()
            .apply {
                playWhenReady = true
                addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == Player.STATE_READY) {
                            retries = 0
                            notifyVideoAvailable()
                            if (prefetchedFor != request) {
                                prefetchedFor = request
                                prefetchNeighbours()
                            }
                        } else if (state == Player.STATE_BUFFERING) {
                            notifyVideoUnavailable(TvInputManager.VIDEO_UNAVAILABLE_REASON_BUFFERING)
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        Log.w(TAG, "playback error: ${error.errorCodeName}")
                        // Usually an expired token or a live-window slip: resolve again.
                        val channel = channel ?: return
                        val id = request
                        if (retries++ < 3) main.postDelayed(
                            { if (id == request) start(channel, fresh = true) }, 2_000L * retries,
                        )
                        else notifyVideoUnavailable(TvInputManager.VIDEO_UNAVAILABLE_REASON_UNKNOWN)
                    }
                })
            }
        private var channel: Channel? = null
        private var request = 0
        private var retries = 0
        private var prefetchedFor = 0 // the [request] whose neighbours were prefetched
        private val refreshToken = Runnable { channel?.let(::refresh) }

        override fun onTune(channelUri: Uri): Boolean {
            val name = context.contentResolver.query(
                channelUri, arrayOf(TvContract.Channels.COLUMN_INTERNAL_PROVIDER_DATA), null, null, null,
            )?.use { c -> if (c.moveToFirst()) c.getBlob(0)?.let { String(it) } else null }
            val found = TvChannelSync.tvChannels(context).firstOrNull { it.name == name }
            if (found == null) {
                Log.w(TAG, "unknown channel $channelUri ($name)")
                return false
            }
            channel = found
            retries = 0
            start(found)
            // Watching through the TV's app without opening ours: keep the guide fresh from here.
            TvChannelSync.syncInBackground(context, updateChannels = false)
            return true
        }

        private fun start(channel: Channel, fresh: Boolean = false) {
            val id = ++request
            main.removeCallbacks(refreshToken)
            notifyVideoUnavailable(TvInputManager.VIDEO_UNAVAILABLE_REASON_TUNING)
            player.stop()
            http.setDefaultRequestProperties(
                mapOf("Referer" to channel.pageReferer, "Origin" to StreamResolver.originOf(channel.pageReferer))
            )
            io.execute {
                val result = runCatching {
                    if (fresh) StreamCache.refresh(channel) else StreamCache.resolve(channel)
                }
                main.post {
                    if (id != request) return@post
                    result.onSuccess { stream -> play(channel, stream) }.onFailure {
                        Log.w(TAG, "could not resolve ${channel.name}: ${it.message}")
                        notifyVideoUnavailable(TvInputManager.VIDEO_UNAVAILABLE_REASON_UNKNOWN)
                    }
                }
            }
        }

        private fun play(channel: Channel, stream: Stream) {
            // A prefetched variant playlist saves loading the master playlist first.
            val url = StreamCache.cachedVariant(stream)?.takeIf { it.standalone }?.url ?: stream.url
            player.setMediaItem(MediaItem.Builder().setUri(url).setMimeType(MimeTypes.APPLICATION_M3U8).build())
            player.prepare()
            StreamCache.refreshDelayMs(channel, stream)?.let { main.postDelayed(refreshToken, it) }
        }

        /**
         * Swaps in a stream with a new token shortly before the current one expires. The old stream
         * plays on until the new one is resolved, and if that fails it is tried again a minute later.
         */
        private fun refresh(channel: Channel) {
            val id = request
            io.execute {
                val result = runCatching {
                    StreamCache.refresh(channel).also { StreamCache.variant(it, channel.pageReferer) }
                }
                main.post {
                    if (id != request) return@post
                    result.onSuccess { stream ->
                        Log.i(TAG, "new token for ${channel.name}")
                        play(channel, stream)
                    }.onFailure {
                        Log.w(TAG, "token refresh for ${channel.name} failed: ${it.message}")
                        main.postDelayed(refreshToken, REFRESH_RETRY_MS)
                    }
                }
            }
        }

        /** Resolves the channels next to this one in the TV's numbering, for P+ and P-. */
        private fun prefetchNeighbours() {
            val list = TvChannelSync.tvChannels(context)
            val i = list.indexOfFirst { it.name == channel?.name }
            if (i < 0 || list.size < 2) return
            val neighbours = listOf(1, -1).map { list[(i + it + list.size) % list.size] }.distinct()
            StreamCache.prefetch(neighbours.map { it to false })
        }

        override fun onSetSurface(surface: Surface?): Boolean {
            player.setVideoSurface(surface)
            return true
        }

        override fun onSetStreamVolume(volume: Float) {
            player.volume = volume
        }

        override fun onSetCaptionEnabled(enabled: Boolean) = Unit

        override fun onRelease() {
            request++
            main.removeCallbacksAndMessages(null)
            io.shutdownNow()
            player.release()
        }
    }

    private companion object {
        const val TAG = "BgTvInputService"
        const val REFRESH_RETRY_MS = 60_000L
    }
}
