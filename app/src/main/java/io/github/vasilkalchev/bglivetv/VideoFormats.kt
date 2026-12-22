package io.github.vasilkalchev.bglivetv

import android.content.Context
import android.media.tv.TvContract
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.inspector.MetadataRetriever
import java.util.concurrent.TimeUnit

/**
 * The picture format of each channel (1080p, 720p, ...), for HD badges in the TV's channel app.
 * Measured from the video itself, because several streams have no resolution in their playlist and
 * the channel names say "HD" for streams that aren't.
 */
@OptIn(UnstableApi::class)
object VideoFormats {
    private const val PREFS = "video_formats"
    private const val MAX_AGE_MS = 7 * 24 * 60 * 60 * 1000L
    private const val TIMEOUT_S = 30L

    /** The last measured format of a channel (a `TvContract.Channels.VIDEO_FORMAT_*` value), or null. */
    fun saved(context: Context, channelName: String): String? = entry(context, channelName)?.first

    /** True if the channel was never measured or not for a week. */
    fun isDue(context: Context, channelName: String): Boolean {
        val at = entry(context, channelName)?.second ?: return true
        return System.currentTimeMillis() - at !in 0 until MAX_AGE_MS
    }

    /** Loads the start of the best variant, the one the TV input plays, and saves its format. Blocking. */
    fun measure(context: Context, channel: Channel): String {
        val url = StreamCache.variant(StreamCache.resolve(channel), channel.pageReferer).url
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(StreamResolver.USER_AGENT)
            .setDefaultRequestProperties(
                mapOf("Referer" to channel.pageReferer, "Origin" to StreamResolver.originOf(channel.pageReferer))
            )
            .setAllowCrossProtocolRedirects(true)
        val item = MediaItem.Builder().setUri(url).setMimeType(MimeTypes.APPLICATION_M3U8).build()
        val tracks = MetadataRetriever.Builder(context, item)
            .setMediaSourceFactory(HlsMediaSource.Factory(http))
            .build()
            .use { it.retrieveTrackGroups().get(TIMEOUT_S, TimeUnit.SECONDS) }
        val video = (0 until tracks.length).map { tracks[it] }.firstOrNull { it.type == C.TRACK_TYPE_VIDEO }
            ?.getFormat(0) ?: error("no video track")
        val format = formatOf(video.width, video.height) ?: error("no picture size")
        prefs(context).edit().putString(channel.name, "$format|${System.currentTimeMillis()}").apply()
        return format
    }

    /**
     * The width counts too, so a wide film format such as 1920x800 is still 1080p.
     * Always progressive: that is what all our channels send (checked 2026-12-22).
     */
    fun formatOf(width: Int, height: Int): String? = when {
        width <= 0 || height <= 0 -> null
        width >= 7680 || height >= 4320 -> TvContract.Channels.VIDEO_FORMAT_4320P
        width >= 3840 || height >= 2160 -> TvContract.Channels.VIDEO_FORMAT_2160P
        width >= 1920 || height >= 1080 -> TvContract.Channels.VIDEO_FORMAT_1080P
        width >= 1280 || height >= 720 -> TvContract.Channels.VIDEO_FORMAT_720P
        height >= 576 -> TvContract.Channels.VIDEO_FORMAT_576P
        height >= 480 -> TvContract.Channels.VIDEO_FORMAT_480P
        height >= 360 -> TvContract.Channels.VIDEO_FORMAT_360P
        else -> TvContract.Channels.VIDEO_FORMAT_240P
    }

    private fun entry(context: Context, channelName: String): Pair<String, Long>? {
        val (format, at) = prefs(context).getString(channelName, null)?.split('|')?.takeIf { it.size == 2 } ?: return null
        return format to (at.toLongOrNull() ?: 0L)
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
