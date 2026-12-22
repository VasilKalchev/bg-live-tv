package io.github.vasilkalchev.bglivetv

import android.util.Log
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.zip.GZIPInputStream
import kotlin.math.abs

/** One guide entry, as read from an XMLTV file. */
data class Programme(
    val startMs: Long,
    val endMs: Long,
    val title: String,
    val subTitle: String? = null,
    val description: String? = null,
    val categories: List<String> = emptyList(),
    /** XMLTV "xmltv_ns" episode number: zero-based "season.episode.part", e.g. "6.42." */
    val episodeNs: String? = null,
    val posterUrl: String? = null,
    /** IMDb-style rating out of 10. */
    val rating: Float? = null,
)

/** Where a channel's guide and logo come from. A null source ID means that source lacks the channel. */
data class ChannelMeta(
    val openEpg: String?,
    val epgShare: String?,
    val iptvEpg: String?,
    val logoUrl: String?,
)

/**
 * Free hosted XMLTV guides for Bulgarian channels. They carry the same schedules but different details:
 *  - open-epg.com: all our channels, descriptions and episode numbers. The main source.
 *  - epgshare01.online: genres, posters and ratings for some programmes. Used to enrich the main source.
 *  - iptv-epg.org: sparse details but about 6 days ahead. Used to extend the guide past the others.
 * Each source is a fallback for the others: a channel takes its schedule from the first source that has it.
 */
object EpgSources {
    private const val TAG = "EpgSources"
    private const val OPEN_EPG = "https://www.open-epg.com/files/bulgaria2.xml.gz"
    private const val EPG_SHARE = "https://epgshare01.online/epgshare01/epg_ripper_BG1.xml.gz"
    private const val IPTV_EPG = "https://iptv-epg.org/files/epg-bg.xml.gz"
    private const val DIR_LOGOS = "https://static.dir.bg/images/tv/logos"

    /** Keyed by [Channel.name]. */
    val meta = mapOf(
        "BNT 1" to ChannelMeta("БНТ 1 HD.bg", "БНТ1.bg", "БНТ1.bg", "$DIR_LOGOS/BNT1.png"),
        "BNT 2" to ChannelMeta("БНТ 2 HD.bg", "БНТ2.bg", "БНТ2.bg", "$DIR_LOGOS/BNT2.png"),
        "BNT 3" to ChannelMeta("БНТ 3 HD.bg", "БНТ.HD.bg", "БНТ.bg", "$DIR_LOGOS/BNTH.png"),
        "BNT 4" to ChannelMeta("БНТ 4 HD.bg", "БНТ.Свят.bg", "БНТСвят.bg", "$DIR_LOGOS/BNTW.png"),
        "Nova" to ChannelMeta("NOVA HD.bg", "Нова.телевизия.bg", "Нователевизия.bg", "$DIR_LOGOS/BNTV.png"),
        "Nova News" to ChannelMeta("Nova News HD.bg", "NOVANEWS.bg", "NOVANEWS.bg", "$DIR_LOGOS/BKA3.png"),
        "bTV" to ChannelMeta("bTV HD.bg", "bTV.bg", "bTV.bg", "$DIR_LOGOS/BBTV.png"),
        "Bulgaria ON AIR" to ChannelMeta(
            "BulgariaOnAir HD.bg", "България.он.еър.bg", "Българияонеър.bg", "$DIR_LOGOS/BBOA.png",
        ),
        "Bloomberg TV" to ChannelMeta(
            "Bloomberg BG.bg", "Bloomberg.TV.Bulgaria.bg", "BloombergTVBulgaria.bg", "$DIR_LOGOS/BGBL.png",
        ),
        // iptv-epg's "Euronews.bg" is the international English channel, not Euronews Bulgaria.
        "Euronews BG" to ChannelMeta("Euronews BG HD.bg", null, null, "$DIR_LOGOS/BETV.png"),
        "TV1" to ChannelMeta("TV 1 HD.bg", "TV1.bg", "TV1.bg", "$DIR_LOGOS/TVBL.png"),
        "The Voice" to ChannelMeta("The Voice HD.bg", "The.Voice.bg", "TheVoice.bg", "$DIR_LOGOS/BTVO.png"),
        "City TV" to ChannelMeta("City TV HD.bg", null, null, "https://www.city.bg/theme_assets/city/images/logo.png"),
        // Not on tv.dir.bg, and dstv-bg.com only has a favicon.
        "DSTV" to ChannelMeta("DSTV HD.bg", null, null, null),
        "Kanal 3" to ChannelMeta("Kanal 3 HD.bg", null, "Kanal3.bg", "$DIR_LOGOS/KA3B.png"),
        "Eurocom" to ChannelMeta("Евроком HD.bg", "Евроком.НКТВ.bg", "Eurocom.bg", "$DIR_LOGOS/BEWR.png"),
        "DW" to ChannelMeta("DW.bg", null, "DWTV.bg", "$DIR_LOGOS/DWTE.png"),
    )

    /**
     * Downloads all sources and returns the merged guide per channel name. Channels no source has
     * are missing from the result. Sources that fail are skipped. Blocking.
     */
    fun fetchGuide(channelNames: Collection<String>): Map<String, List<Programme>> {
        val metas = channelNames.mapNotNull { name -> meta[name]?.let { name to it } }
        val openEpg = load(OPEN_EPG, metas.mapNotNull { it.second.openEpg })
        val epgShare = load(EPG_SHARE, metas.mapNotNull { it.second.epgShare })
        val iptvEpg = load(IPTV_EPG, metas.mapNotNull { it.second.iptvEpg })

        val result = mutableMapOf<String, List<Programme>>()
        for ((name, m) in metas) {
            // In priority order: the first non-empty one is the schedule, the rest enrich and extend it.
            val lists = listOf(
                m.openEpg?.let { openEpg[it] },
                m.epgShare?.let { epgShare[it] },
                m.iptvEpg?.let { iptvEpg[it] },
            ).map { it.orEmpty().sortedBy(Programme::startMs) }
            val merged = merge(lists)
            if (merged.isNotEmpty()) result[name] = merged
        }
        return result
    }

    private fun merge(lists: List<List<Programme>>): List<Programme> {
        val primaryIndex = lists.indexOfFirst { it.isNotEmpty() }
        if (primaryIndex < 0) return emptyList()
        val others = lists.filterIndexed { i, l -> i != primaryIndex && l.isNotEmpty() }
        val out = lists[primaryIndex].map { p -> others.fold(p) { acc, l -> enrich(acc, l) } }.toMutableList()
        // Extend past the end of the main schedule with whatever the other sources have.
        for (l in others) {
            var end = out.last().endMs
            for (p in l) if (p.startMs >= end) {
                out += p
                end = p.endMs
            }
        }
        return out
    }

    /** Fills in details [p] lacks from the same programme in [other], if there is one. */
    private fun enrich(p: Programme, other: List<Programme>): Programme {
        val key = titleKey(p.title)
        val match = other.firstOrNull { abs(it.startMs - p.startMs) <= 10 * 60_000L && titleKey(it.title) == key }
            ?: return p
        return p.copy(
            subTitle = p.subTitle ?: match.subTitle,
            description = p.description ?: match.description,
            categories = p.categories.ifEmpty { match.categories },
            episodeNs = p.episodeNs ?: match.episodeNs,
            posterUrl = p.posterUrl ?: match.posterUrl,
            rating = p.rating ?: match.rating,
        )
    }

    /** Sources spell titles slightly differently ("Проект Живот", "Проект: Живот - ..."). */
    private fun titleKey(title: String) = title.lowercase().filter { it.isLetterOrDigit() }.take(8)

    private fun load(url: String, ids: List<String>): Map<String, List<Programme>> {
        if (ids.isEmpty()) return emptyMap()
        val started = System.currentTimeMillis()
        return try {
            open(url).use { parse(it, ids.toSet()) }.also { found ->
                Log.i(TAG, "$url: ${found.values.sumOf { it.size }} programmes for ${found.size}/${ids.size} " +
                    "channels in ${System.currentTimeMillis() - started} ms")
            }
        } catch (e: Exception) {
            Log.w(TAG, "$url failed: $e")
            emptyMap()
        }
    }

    /** GETs [url] and returns its body, unzipped if it is gzip data. */
    fun open(url: String): InputStream {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.setRequestProperty("User-Agent", StreamResolver.USER_AGENT)
        if (conn.responseCode != 200) {
            conn.disconnect()
            throw StreamResolver.HttpException(conn.responseCode, url)
        }
        val body = BufferedInputStream(conn.inputStream, 64 * 1024)
        body.mark(2)
        val gzip = body.read() == 0x1f && body.read() == 0x8b
        body.reset()
        return if (gzip) GZIPInputStream(body, 64 * 1024) else body
    }

    private fun parse(input: InputStream, ids: Set<String>): Map<String, List<Programme>> {
        val time = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US)
        val out = mutableMapOf<String, MutableList<Programme>>()
        val parser = Xml.newPullParser()
        parser.setInput(input, null)
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG || parser.name != "programme") continue
            val channel = parser.getAttributeValue(null, "channel")
            if (channel !in ids) continue
            val start = time.parse(parser.getAttributeValue(null, "start") ?: continue)?.time ?: continue
            val stop = time.parse(parser.getAttributeValue(null, "stop") ?: continue)?.time ?: continue
            readProgramme(parser, start, stop)?.let { out.getOrPut(channel) { mutableListOf() } += it }
        }
        return out
    }

    /** Reads the children of the current <programme> element. */
    private fun readProgramme(parser: XmlPullParser, start: Long, stop: Long): Programme? {
        var title: String? = null
        var subTitle: String? = null
        var desc: String? = null
        val categories = mutableListOf<String>()
        var episodeNs: String? = null
        var poster: String? = null
        var rating: Float? = null
        val depth = parser.depth
        while (!(parser.next() == XmlPullParser.END_TAG && parser.depth == depth)) {
            if (parser.eventType == XmlPullParser.END_DOCUMENT) break
            if (parser.eventType != XmlPullParser.START_TAG) continue
            when (parser.name) {
                "title" -> title = title ?: parser.nextText().trim()
                "sub-title" -> subTitle = subTitle ?: parser.nextText().trim()
                "desc" -> desc = desc ?: parser.nextText().trim()
                // epgshare01 packs several into one: "Детско,Филм".
                "category" -> parser.nextText().split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    .forEach { categories += it }
                "episode-num" -> if (parser.getAttributeValue(null, "system") == "xmltv_ns") {
                    episodeNs = parser.nextText().trim()
                }
                "icon" -> poster = poster ?: parser.getAttributeValue(null, "src")?.takeIf { it.startsWith("http") }
                "value" -> rating = rating ?: parser.nextText().trim().substringBefore('/').toFloatOrNull()
            }
        }
        if (title.isNullOrEmpty() || stop <= start) return null
        return Programme(
            start, stop, title,
            subTitle?.ifEmpty { null },
            // epgshare01 marks reruns as "/п/." with nothing else.
            desc?.takeIf { it.isNotEmpty() && it != "/п/." },
            categories.distinct(), episodeNs?.ifEmpty { null }, poster, rating,
        )
    }
}
