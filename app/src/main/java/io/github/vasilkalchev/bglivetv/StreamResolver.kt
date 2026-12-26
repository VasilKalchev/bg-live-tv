package io.github.vasilkalchev.bglivetv

import android.util.Base64
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/**
 * A channel served through the i.cdn.bg player. [subtitledPlayerId] is BNT's separate feed with
 * automatic subtitles, if the channel has one. [pageReferer] is the site that embeds the player:
 * the player page is empty for requests that don't come from it.
 */
data class Channel(
    val name: String,
    val playerId: String,
    val subtitledPlayerId: String? = null,
    val pageReferer: String = StreamResolver.REFERER,
    /** Set for channels whose stream comes from a Google ad-insertion session instead (bTV). */
    val dai: DaiConfig? = null,
    /** Set for channels with a fixed, untokenized HLS URL on their own site instead of the i.cdn.bg player. */
    val directUrl: String? = null,
    /** A smaller version of [directUrl] for the grid, for sites that don't list their variants in one playlist. */
    val lowQualityUrl: String? = null,
)

/** Resolved stream: the tokenized HLS URL and when its token expires (epoch ms, 0 if unknown). */
data class Stream(val url: String, val expiresAtMs: Long)

object StreamResolver {
    const val REFERER = "https://tv.bnt.bg/"
    const val ORIGIN = "https://tv.bnt.bg"
    /**
     * How far behind the live point to play BNT's subtitled feed. It gets nothing new for up to 22
     * seconds and then several segments at once, so the player's usual 24 seconds run out.
     */
    const val SUBTITLED_LIVE_OFFSET_MS = 40_000L

    /** Those segments also move its live point ahead by this much at most, away from a viewer who did nothing. */
    const val SUBTITLED_LIVE_JUMP_MS = 30_000L
    const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36"

    val channels = listOf(
        Channel("BNT 1", "4eViE8vGzI", subtitledPlayerId = "iSj2d0XAPa"), // tv.bnt.bg/bnt1subs
        Channel("BNT 2", "ZBPbdxDHm7"),
        Channel("BNT 3", "OQ70Ds9Lcp"),
        Channel("BNT 4", "ls4wHAbTmY"),
        Channel("Nova", "0OmMKJ4SgY", pageReferer = "https://nova.bg/"), // nova.bg/live
        Channel("Nova News", "gR2Z8WMYyc", pageReferer = "https://nova.bg/"), // nova.bg/live/news
        // btvplus.bg/live: same settings as the site's player.
        Channel(
            "bTV", "", pageReferer = "https://btvplus.bg/",
            dai = DaiConfig(
                tokenUrl = "https://dai-api.bweb.bg:3000/get-token",
                networkCode = "120344282",
                customAssetKey = "239117298520-europe-west1-btv-vbr",
                liveStreamEventId = "btv-vbr",
                region = "europe-west1",
                projectNumber = "239117298520",
            ),
        ),
        Channel("Bulgaria ON AIR", "DUH6Ngk5qd", pageReferer = "https://www.bgonair.bg/"), // bgonair.bg/tvonline
        Channel("Bloomberg TV", "dgKe3XWkDu", pageReferer = "https://www.bloombergtv.bg/"), // bloombergtv.bg/video
        Channel("Euronews BG", "TkICd5m1Dt", pageReferer = "https://euronews.bg/"), // euronews.bg/euronews-na-zhivo
        Channel(
            "TV1", "", pageReferer = "https://www.tv1.bg/",
            directUrl = "https://tv1.cloudcdn.bg/temp/livestream.m3u8", // tv1.bg home page player
        ),
        // Music channels with open streams on their sites.
        Channel(
            "The Voice", "", pageReferer = "https://thevoice.bg/",
            directUrl = "https://bss1.neterra.tv/thevoice/thevoice.m3u8", // thevoice.bg/stream
        ),
        Channel(
            "City TV", "", pageReferer = "https://www.city.bg/",
            // city.bg/live plays 3.m3u8 (720p); 1.m3u8 is the same feed in 1080p50, 2.m3u8 in 576p50.
            directUrl = "https://tv.city.bg/play/tshls/citytv/1.m3u8",
            lowQualityUrl = "https://tv.city.bg/play/tshls/citytv/2.m3u8",
        ),
        Channel(
            "DSTV", "", pageReferer = "https://dstv-bg.com/",
            directUrl = "https://dstv-bg.com/hls/data.m3u8", // dstv-bg.com player (1080p)
        ),
        // Added after the others so the TV's channel numbers for existing channels stay the same.
        Channel(
            "Kanal 3", "", pageReferer = "https://kanal3.org/",
            directUrl = "https://cdn2.invivo.bg/k3artfrwbsitfrnglpvlv/index.m3u8", // kanal3.org player (1080p)
        ),
        Channel(
            "Eurocom", "", pageReferer = "https://eurocom.bg/",
            directUrl = "https://ektzarevets.invivo.bg/EVROKOM_HD/video.m3u8", // eurocom.bg/live player (1080p)
        ),
        Channel(
            "DW", "", pageReferer = "https://www.dw.com/",
            // dw.com/en/live-tv/channel-english (DW English, up to 1080p)
            directUrl = "https://dwamdstream102.akamaized.net/hls/live/2015525/dwstream102/master.m3u8",
        ),
        // Both are 1080p, from cdn2.invivo.bg/<name>/embed.html.
        Channel(
            "Code Fashion", "", pageReferer = "https://codefashion.bg/",
            directUrl = "https://cdn2.invivo.bg/Codefashion_5500/index.m3u8",
        ),
        Channel(
            "Code Health", "", pageReferer = "https://codehealth.bg/",
            directUrl = "https://cdn2.invivo.bg/codehealth_test/index.m3u8",
        ),
        Channel(
            "France 24", "", pageReferer = "https://www.france24.com/",
            // France 24 English. master.m3u8 is blocked (403), so pick the variants here:
            // master_5000 is 1080p, master_2300 720p, master_900 576p, master_500 360p.
            directUrl = "https://live.france24.com/hls/live/2037218/F24_EN_HI_HLS/master_5000.m3u8",
            lowQualityUrl = "https://live.france24.com/hls/live/2037218/F24_EN_HI_HLS/master_500.m3u8",
        ),
    )

    // BNT: <source src="//lb-ts.cdn.bg/...m3u8">. Nova: stream = "\/\/lb-ts.cdn.bg\/...m3u8" (JSON escaped).
    private val srcRegex = Regex("""(?:\\?/){2}[a-z0-9.-]+\.cdn\.bg\\?/[^"'\s]*?\.m3u8""")
    private val tokenRegex = Regex("""/at=([^/]+)/""")
    private val expiryRegex = Regex("""(?:^|;)E=(\d+)""")

    /** Fetches the embedded player page and extracts a fresh tokenized stream URL. Blocking. */
    fun resolve(channel: Channel, subtitles: Boolean = false): Stream {
        channel.directUrl?.let { return Stream(it, 0L) }
        val id = if (subtitles) channel.subtitledPlayerId ?: channel.playerId else channel.playerId
        val conn = URL("https://i.cdn.bg/live/$id").openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 10_000
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.setRequestProperty("Referer", channel.pageReferer)
        try {
            if (conn.responseCode != 200) error("player page returned HTTP ${conn.responseCode}")
            val html = conn.inputStream.bufferedReader().use { it.readText() }
            val src = srcRegex.find(html)?.value ?: error("stream URL not found")
            val url = "https:" + src.replace("\\/", "/")
            return Stream(url, expiryOf(url))
        } finally {
            conn.disconnect()
        }
    }

    /** Thrown for HTTP errors so callers can react to 403 (expired token). */
    class HttpException(val code: Int, url: String) : IOException("HTTP $code for $url")

    /** "https://nova.bg/" -> "https://nova.bg" */
    fun originOf(referer: String) = referer.trimEnd('/')

    private fun open(url: String, referer: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 15_000
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.setRequestProperty("Referer", referer)
        conn.setRequestProperty("Origin", originOf(referer))
        val code = conn.responseCode
        if (code != 200) {
            conn.disconnect()
            throw HttpException(code, url)
        }
        return conn
    }

    /** Some CDN edges gzip playlists even when the client didn't ask for it. */
    private fun body(conn: HttpURLConnection): InputStream =
        if (conn.contentEncoding.equals("gzip", ignoreCase = true)) GZIPInputStream(conn.inputStream) else conn.inputStream

    /** GETs a text resource with the CDN headers. Returns the body and the final URL after redirects. */
    fun fetchText(url: String, referer: String = REFERER): Pair<String, String> {
        val conn = open(url, referer)
        try {
            return body(conn).bufferedReader().use { it.readText() } to conn.url.toString()
        } finally {
            conn.disconnect()
        }
    }

    /** Downloads a binary resource to [dest] atomically. Returns the number of bytes. */
    fun download(url: String, dest: File, referer: String = REFERER): Long {
        val conn = open(url, referer)
        val tmp = File(dest.path + ".part")
        try {
            val n = body(conn).use { input -> tmp.outputStream().use { input.copyTo(it, 64 * 1024) } }
            if (!tmp.renameTo(dest)) throw IOException("rename failed: $dest")
            return n
        } finally {
            conn.disconnect()
            tmp.delete()
        }
    }

    /** The CDN answers requests it rejects with a redirect to a "not available" slate. */
    fun isSlate(url: String) = "/nbg/" in url

    /** The token is base64 of ";C=<ip>;E=<unix expiry>;...". */
    private fun expiryOf(url: String): Long = try {
        val token = tokenRegex.find(url)?.groupValues?.get(1) ?: ""
        val decoded = String(Base64.decode(token, Base64.DEFAULT))
        (expiryRegex.find(decoded)?.groupValues?.get(1)?.toLong() ?: 0L) * 1000
    } catch (e: Exception) {
        0L
    }
}
