package io.github.vasilkalchev.bglivetv

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.hls.HlsManifest

/**
 * Keeps bTV's older segments playable. Each address carries a pass (`hdntl`) that lasts about a
 * minute and is never renewed in the playlist, but a pass covers the whole channel. So older
 * segments are requested with the newest pass in the playlist.
 *
 * While an ad break is on air no new passes arrive, so after about a minute rewinding fails again.
 */
@OptIn(UnstableApi::class)
class FreshPass {
    @Volatile private var newest: String? = null // written on the main thread, read by the loader

    /** Call on the main thread whenever the playlist changes. */
    fun update(manifest: Any?) {
        val playlist = (manifest as? HlsManifest)?.mediaPlaylist ?: return
        newest = newestPass(playlist.segments.map { it.url }) ?: return
    }

    fun wrap(upstream: DataSource.Factory): DataSource.Factory = ResolvingDataSource.Factory(upstream) { spec ->
        val url = spec.uri.toString()
        val renewed = renew(url, newest)
        if (renewed == url) spec else spec.withUri(Uri.parse(renewed))
    }

    companion object {
        private const val PROGRAMME = "https://cdn.btv.bg/"
        private val passRegex = Regex("""hdntl=[^/?&]+""")
        private val expiryRegex = Regex("""exp=(\d+)""")

        private fun passOf(url: String) = if (url.startsWith(PROGRAMME)) passRegex.find(url)?.value else null

        private fun expiryOf(pass: String) = expiryRegex.find(pass)?.groupValues?.get(1)?.toLongOrNull() ?: 0L

        /** The pass that expires last. */
        fun newestPass(urls: List<String>): String? = urls.mapNotNull(::passOf).maxByOrNull(::expiryOf)

        /** [url] with [pass] in place of its own, if that one expires sooner. */
        fun renew(url: String, pass: String?): String {
            val own = passOf(url) ?: return url
            return if (pass != null && expiryOf(pass) > expiryOf(own)) url.replace(own, pass) else url
        }
    }
}
