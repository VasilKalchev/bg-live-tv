package io.github.vasilkalchev.bglivetv

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsManifest

/**
 * Finds bTV's ad breaks, for the app and the TV input. Turns the volume down during them and back up
 * after them, and tells [onCheck] about the break that is playing, so the app can skip it.
 *
 * It looks at which segment of the playlist is playing. Google's ad events are no use here: they
 * can repeat within a break, and the "ad break" card that fills an unsold break may have none.
 *
 * Main thread only.
 */
@OptIn(UnstableApi::class)
class AdWatcher(
    private val context: Context,
    private val player: () -> ExoPlayer?,
    /** Called several times a second with the ad break that is playing, or null. */
    private val onCheck: (AdBreak?) -> Unit = {},
) {
    private val main = Handler(Looper.getMainLooper())
    private var inAd = false
    private val check = object : Runnable {
        override fun run() {
            val ad = player()?.let { breakAt(it.currentPosition) }
            val now = ad != null
            if (now != inAd) {
                inAd = now
                Log.i(TAG, if (now) "ads: volume ${setting(context)}%" else "ads over: normal volume")
            }
            apply()
            main.postDelayed(this, CHECK_MS)
            onCheck(ad)
        }
    }

    /** The volume outside ad breaks, 0 to 1. */
    var normal = 1f
        set(value) {
            field = value
            apply()
        }

    /** Starts for a channel with stitched ads and stops for any other. */
    fun watch(channel: Channel) {
        stop()
        if (channel.dai != null) main.post(check)
    }

    fun stop() {
        main.removeCallbacks(check)
        inAd = false
        apply()
    }

    private fun apply() {
        val p = player() ?: return
        val volume = if (inAd) normal * gain(setting(context)) else normal
        if (p.volume != volume) p.volume = volume
    }

    /** The ad break at a player position, or null if the programme is there. */
    fun breakAt(positionMs: Long): AdBreak? {
        val playlist = (player()?.currentManifest as? HlsManifest)?.mediaPlaylist ?: return null
        return findBreak(playlist.segments.map { Piece(it.relativeStartTimeUs, isAd(it.url)) }, playlist.durationUs, positionMs)
    }

    /** From the first ad to the programme after the last one, in player position. */
    data class AdBreak(
        val startMs: Long,
        val endMs: Long,
        /** False while the break is still on air, so [endMs] is only where the playlist ends for now. */
        val complete: Boolean,
    )

    /** One segment of the playlist. */
    class Piece(val startUs: Long, val ad: Boolean)

    companion object {
        private const val TAG = "AdWatcher"
        private const val PREF = "ad_volume"
        private const val DEFAULT = 25
        private const val CHECK_MS = 200L

        /** Loudness in percent: normal, quieter steps, silent. */
        val OPTIONS = listOf(100, 50, 25, 0)

        // The file name is the one MainActivity's getPreferences uses.
        private fun prefs(context: Context) = context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)

        fun setting(context: Context): Int = prefs(context).getInt(PREF, DEFAULT)

        fun set(context: Context, percent: Int) = prefs(context).edit().putInt(PREF, percent).apply()

        /** Segments that Google's ad server stitched in. The programme comes from cdn.btv.bg. */
        fun isAd(segmentUrl: String) = segmentUrl.startsWith("https://dai.google.com/")

        fun findBreak(pieces: List<Piece>, durationUs: Long, positionMs: Long): AdBreak? {
            val at = pieces.indexOfLast { it.startUs <= positionMs * 1000 }
            if (at < 0 || !pieces[at].ad) return null
            var first = at
            while (first > 0 && pieces[first - 1].ad) first--
            var next = at + 1
            while (next < pieces.size && pieces[next].ad) next++
            val endUs = pieces.getOrNull(next)?.startUs ?: durationUs
            // Rounded up, so that a seek to the end can't land on the last ad again.
            return AdBreak(pieces[first].startUs / 1000, (endUs + 999) / 1000, complete = next < pieces.size)
        }

        /** Half as loud to the ear is about 10 dB less, which is 0.32 of the signal. */
        fun gain(percent: Int): Float = when (percent) {
            100 -> 1f
            50 -> 0.32f
            25 -> 0.1f
            else -> 0f
        }
    }
}
