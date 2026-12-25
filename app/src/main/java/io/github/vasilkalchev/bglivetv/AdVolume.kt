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
 * Turns the volume down during bTV's ad breaks and back up after them, for the app and the TV input.
 *
 * It looks at which segment of the playlist is playing. Google's ad events are no use here: they
 * can repeat within a break, and the "ad break" card that fills an unsold break may have none.
 *
 * Main thread only.
 */
@OptIn(UnstableApi::class)
class AdVolume(private val context: Context, private val player: () -> ExoPlayer?) {
    private val main = Handler(Looper.getMainLooper())
    private var inAd = false
    private val check = object : Runnable {
        override fun run() {
            val now = adIsPlaying()
            if (now != inAd) {
                inAd = now
                Log.i(TAG, if (now) "ads: volume ${setting(context)}%" else "ads over: normal volume")
            }
            apply()
            main.postDelayed(this, CHECK_MS)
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

    private fun adIsPlaying(): Boolean {
        val p = player() ?: return false
        val playlist = (p.currentManifest as? HlsManifest)?.mediaPlaylist ?: return false
        val positionUs = p.currentPosition * 1000
        return playlist.segments.lastOrNull { it.relativeStartTimeUs <= positionUs }?.let { isAd(it.url) } ?: false
    }

    companion object {
        private const val TAG = "AdVolume"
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

        /** Half as loud to the ear is about 10 dB less, which is 0.32 of the signal. */
        fun gain(percent: Int): Float = when (percent) {
            100 -> 1f
            50 -> 0.32f
            25 -> 0.1f
            else -> 0f
        }
    }
}
