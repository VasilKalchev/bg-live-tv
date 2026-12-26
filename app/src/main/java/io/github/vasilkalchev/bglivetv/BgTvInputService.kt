package io.github.vasilkalchev.bglivetv

import android.content.Context
import android.media.tv.TvContract
import android.media.tv.TvInputManager
import android.media.tv.TvInputService
import android.media.tv.TvTrackInfo
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.text.CueGroup
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.SubtitleView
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
        private val adIo = Executors.newSingleThreadExecutor() // so a slow ad server (bTV) doesn't hold up the next channel
        private val http = DefaultHttpDataSource.Factory()
            .setUserAgent(StreamResolver.USER_AGENT)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(15_000)
        private val player: ExoPlayer = ExoPlayer.Builder(context, AppRenderersFactory(context))
            .setMediaSourceFactory(DefaultMediaSourceFactory(context).setDataSourceFactory(http))
            .setTrackSelector(
                DefaultTrackSelector(context).apply {
                    setParameters(
                        buildUponParameters()
                            .setForceHighestSupportedBitrate(true)
                            // The captions in BNT's subtitled feed carry no language tag.
                            .setPreferredTextLanguage(SUBTITLE_LANGUAGE)
                            .setSelectUndeterminedTextLanguage(true)
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    )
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
                        else giveUp(channel)
                    }

                    override fun onCues(cueGroup: CueGroup) {
                        subtitleView.setCues(cueGroup.cues)
                    }

                    override fun onMetadata(metadata: Metadata) = dai.onMetadata(metadata)

                    override fun onIsPlayingChanged(isPlaying: Boolean) = dai.onPlayingChanged(isPlaying)
                })
            }
        private var channel: Channel? = null
        private var request = 0
        private var retries = 0
        private var prefetchedFor = 0 // the [request] whose neighbours were prefetched
        /**
         * Starts as the app's Subtitles option, because TCL's TV app ignores the subtitles button for inputs
         * other than its own tuner. TV apps that do support it can still switch them.
         */
        private var subtitlesEnabled = MainActivity.subtitlesSetting(context)
        private val subtitleView = SubtitleView(context).apply {
            setUserDefaultStyle()
            setUserDefaultTextSize()
        }
        /** Google IMA draws its ad UI (if any) here during bTV ad breaks. */
        private val adUi = FrameLayout(context)
        /**
         * Made before the TV app asks for it, because an ad session can start earlier. If anything in it
         * could take the focus, Android would send it the arrows and OK instead of the TV app.
         */
        private val overlay = FrameLayout(context).apply {
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            addView(adUi)
            addView(subtitleView)
        }
        private val dai = DaiSession(context, adUi) { player }
        private val adWatcher = AdWatcher(context, { player })
        private val refreshToken = Runnable { channel?.let(::refresh) }

        init {
            setOverlayViewEnabled(true) // the TV app doesn't draw subtitles or the ad UI, the session has to
        }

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
            notifyTracksChanged(if (found.subtitledPlayerId != null) listOf(subtitleTrack) else emptyList())
            start(found)
            // Watching through the TV's app without opening ours: keep the guide fresh from here.
            TvChannelSync.syncInBackground(context, updateChannels = false)
            return true
        }

        private fun start(channel: Channel, fresh: Boolean = false) {
            val id = ++request
            val subtitles = subtitlesActive(channel)
            main.removeCallbacks(refreshToken)
            notifyVideoUnavailable(TvInputManager.VIDEO_UNAVAILABLE_REASON_TUNING)
            player.stop()
            adWatcher.watch(channel)
            if (channel.dai == null) dai.release()
            subtitleView.setCues(emptyList())
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !subtitles).build()
            if (channel.subtitledPlayerId != null) {
                notifyTrackSelected(TvTrackInfo.TYPE_SUBTITLE, if (subtitles) subtitleTrack.id else null)
            }
            http.setDefaultRequestProperties(
                mapOf("Referer" to channel.pageReferer, "Origin" to StreamResolver.originOf(channel.pageReferer))
            )
            worker(channel).execute {
                val result = runCatching {
                    when {
                        channel.dai != null -> dai.newSession(channel.dai)
                        fresh -> StreamCache.refresh(channel, subtitles)
                        else -> StreamCache.resolve(channel, subtitles)
                    }
                }
                main.post {
                    if (id != request) return@post releaseUnusedAds()
                    result.onSuccess { stream -> play(channel, stream) }.onFailure {
                        Log.w(TAG, "could not resolve ${channel.name}: ${it.message}")
                        giveUp(channel)
                    }
                }
            }
        }

        private fun worker(channel: Channel) = if (channel.dai != null) adIo else io

        /** Ends an ad session that only started after the viewer had already left the channel. */
        private fun releaseUnusedAds() {
            if (channel?.dai == null) dai.release()
        }

        /** Without a working subtitled feed, plays the normal one. Otherwise tells the TV app there is no picture. */
        private fun giveUp(channel: Channel) {
            if (subtitlesActive(channel)) {
                Log.w(TAG, "no subtitled feed for ${channel.name}, playing the normal one")
                subtitlesEnabled = false
                retries = 0
                start(channel)
            } else {
                notifyVideoUnavailable(TvInputManager.VIDEO_UNAVAILABLE_REASON_UNKNOWN)
            }
        }

        private fun play(channel: Channel, stream: Stream) {
            // A prefetched variant playlist saves loading the master playlist first.
            val url = StreamCache.cachedVariant(stream)?.takeIf { it.standalone }?.url ?: stream.url
            val item = MediaItem.Builder().setUri(url).setMimeType(MimeTypes.APPLICATION_M3U8)
            if (subtitlesActive(channel)) item.setLiveConfiguration(
                MediaItem.LiveConfiguration.Builder().setMinPlaybackSpeed(1f).setMaxPlaybackSpeed(1f)
                    .setTargetOffsetMs(StreamResolver.SUBTITLED_LIVE_OFFSET_MS).build()
            )
            player.setMediaItem(item.build())
            player.prepare()
            StreamCache.refreshDelayMs(channel, stream)?.let { main.postDelayed(refreshToken, it) }
        }

        /**
         * Swaps in a stream with a new token shortly before the current one expires. The old stream
         * plays on until the new one is resolved, and if that fails it is tried again a minute later.
         */
        private fun refresh(channel: Channel) {
            val id = request
            val subtitles = subtitlesActive(channel)
            worker(channel).execute {
                val result = runCatching {
                    if (channel.dai != null) dai.newSession(channel.dai)
                    else StreamCache.refresh(channel, subtitles).also { StreamCache.variant(it, channel.pageReferer) }
                }
                main.post {
                    if (id != request) return@post releaseUnusedAds()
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
            StreamCache.prefetch(neighbours.map { it to subtitlesEnabled })
        }

        override fun onSetSurface(surface: Surface?): Boolean {
            player.setVideoSurface(surface)
            return true
        }

        override fun onSetStreamVolume(volume: Float) {
            adWatcher.normal = volume
        }

        // TV apps switch subtitles with either of these two, or both.
        override fun onSetCaptionEnabled(enabled: Boolean) = setSubtitles(enabled)

        override fun onSelectTrack(type: Int, trackId: String?): Boolean {
            if (type != TvTrackInfo.TYPE_SUBTITLE || (trackId != null && trackId != subtitleTrack.id)) return false
            setSubtitles(trackId != null)
            return true
        }

        /** The subtitles are in a separate feed, so switching them on or off reloads the channel. */
        private fun setSubtitles(enabled: Boolean) {
            if (enabled == subtitlesEnabled) return
            subtitlesEnabled = enabled
            Log.i(TAG, "subtitles ${if (enabled) "on" else "off"}")
            val channel = channel ?: return
            if (channel.subtitledPlayerId == null) return
            retries = 0
            start(channel)
        }

        private fun subtitlesActive(channel: Channel) = subtitlesEnabled && channel.subtitledPlayerId != null

        override fun onCreateOverlayView(): View = overlay

        override fun onRelease() {
            request++
            channel = null
            main.removeCallbacksAndMessages(null)
            io.shutdownNow()
            adIo.shutdownNow()
            adWatcher.stop()
            dai.release()
            player.release()
        }
    }

    private companion object {
        const val TAG = "BgTvInputService"
        const val REFRESH_RETRY_MS = 60_000L
        const val SUBTITLE_LANGUAGE = "bg"
        val subtitleTrack: TvTrackInfo = TvTrackInfo.Builder(TvTrackInfo.TYPE_SUBTITLE, "subtitles-bg")
            .setLanguage(SUBTITLE_LANGUAGE)
            .build()
    }
}
