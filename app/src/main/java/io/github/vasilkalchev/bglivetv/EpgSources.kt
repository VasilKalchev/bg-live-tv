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
    /** ID in open-epg's Dutch file, for a channel that its Bulgarian file has in another language. */
    val openEpgNl: String? = null,
)

/**
 * Free hosted XMLTV guides for Bulgarian channels. They carry the same schedules but different details:
 *  - open-epg.com: all our channels, descriptions and episode numbers, a bit over a day ahead. The main
 *    source. It renamed its file and all channel IDs in 2026; its list is at open-epg.com/app/guides.php.
 *  - epgshare01.online: genres, posters and ratings for some programmes. Used to enrich the main source.
 *  - iptv-epg.org: sparse details but about 6 days ahead. Used to extend the guide past the others.
 *  - open-epg.com's Dutch file: only for France 24, whose guide in all the Bulgarian files is the French channel's.
 * Each source is a fallback for the others: a channel takes its schedule from the first source that has it.
 */
object EpgSources {
    private const val TAG = "EpgSources"
    private const val OPEN_EPG = "https://www.open-epg.com/files/bulgaria.xml.gz"
    private const val OPEN_EPG_NL = "https://www.open-epg.com/files/netherlands.xml.gz"
    private const val EPG_SHARE = "https://epgshare01.online/epgshare01/epg_ripper_BG1.xml.gz"
    private const val IPTV_EPG = "https://iptv-epg.org/files/epg-bg.xml.gz"
    // 512 px wide logos drawn for dark backgrounds, from one commit so they can't change or go.
    private const val LOGOS = "https://raw.githubusercontent.com/tv-logo/tv-logos/56fabf1138bf822a6357c8389d273f57e46ddf51/countries"

    /** Keyed by [Channel.name]. */
    val meta = mapOf(
        "BNT 1" to ChannelMeta("BNT1.bg", "БНТ1.bg", "БНТ1.bg", "$LOGOS/bulgaria/bnt-1-bg.png"),
        "BNT 2" to ChannelMeta("BNT2.bg", "БНТ2.bg", "БНТ2.bg", "$LOGOS/bulgaria/bnt-2-bg.png"),
        "BNT 3" to ChannelMeta("BNT3.bg", "БНТ.HD.bg", "БНТ.bg", "$LOGOS/bulgaria/bnt-3-bg.png"),
        "BNT 4" to ChannelMeta("BNT4.bg", "БНТ.Свят.bg", "БНТСвят.bg", "$LOGOS/bulgaria/bnt-4-bg.png"),
        "Nova" to ChannelMeta("NOVA.bg", "Нова.телевизия.bg", "Нователевизия.bg", "$LOGOS/bulgaria/nova-bg.png"),
        "Nova News" to ChannelMeta("NovaNews.bg", "NOVANEWS.bg", "NOVANEWS.bg", "$LOGOS/bulgaria/nova-news-bg.png"),
        "bTV" to ChannelMeta("bTV.bg", "bTV.bg", "bTV.bg", "$LOGOS/bulgaria/btv-bg.png"),
        "Bulgaria ON AIR" to ChannelMeta(
            "BulgariaOnAir.bg", "България.он.еър.bg", "Българияонеър.bg", "$LOGOS/bulgaria/bulgaria-on-air-bg.png",
        ),
        "Bloomberg TV" to ChannelMeta(
            "BloombergTVBulgaria.bg", "Bloomberg.TV.Bulgaria.bg", "BloombergTVBulgaria.bg", "$LOGOS/bulgaria/bloomberg-tv-bulgaria-bg.png",
        ),
        // open-epg's "Ru" is only part of the ID: the guide is Euronews Bulgaria's, in Bulgarian.
        // iptv-epg's "Euronews.bg" is the international English channel, not Euronews Bulgaria.
        "Euronews BG" to ChannelMeta("EuronewsBGRu.bg", null, null, "https://euronews.bg/wp-content/uploads/2024/10/logo-small-1024x1024.png"),
        "TV1" to ChannelMeta("TV1.bg", "TV1.bg", "TV1.bg", "https://upload.wikimedia.org/wikipedia/commons/6/64/Tv1-new.png"),
        "The Voice" to ChannelMeta("TheVoice.bg", "The.Voice.bg", "TheVoice.bg", "$LOGOS/bulgaria/the-voice-bg.png"),
        "City TV" to ChannelMeta("CityTV.bg", null, null, "$LOGOS/bulgaria/city-tv-bg.png"),
        "DSTV" to ChannelMeta("DSTV.bg", null, null, "$LOGOS/bulgaria/dstv-bg.png"),
        "Kanal 3" to ChannelMeta("Kanal3.bg", null, "Kanal3.bg", "https://kanal3.org/wp-content/uploads/2022/12/cropped-K3-Logo-100x100-1-270x270.png"),
        "Eurocom" to ChannelMeta("Evrokom.bg", "Евроком.НКТВ.bg", "Eurocom.bg", "$LOGOS/bulgaria/evrokom-bg.png"),
        "DW" to ChannelMeta("DW.bg", null, "DWTV.bg", "$LOGOS/international/dw-int.png"),
        "Code Fashion" to ChannelMeta("CodeFashionTV.bg", null, "CodeFashionTV.bg", "$LOGOS/bulgaria/code-fashion-bg.png"),
        "Code Health" to ChannelMeta("CodeHealthTV.bg", null, "CodeHealthTV.bg", "$LOGOS/bulgaria/code-health-bg.png"),
        "France 24" to ChannelMeta(null, null, null, "$LOGOS/international/france-24-english-int.png", openEpgNl = "France24.nl"),
    )

    /**
     * Downloads all sources and returns the merged guide per channel name. Channels no source has
     * are missing from the result. Sources that fail are skipped. Blocking.
     */
    fun fetchGuide(channelNames: Collection<String>): Map<String, List<Programme>> {
        val metas = channelNames.mapNotNull { name -> meta[name]?.let { name to it } }
        val openEpg = load(OPEN_EPG, metas.mapNotNull { it.second.openEpg })
        val openEpgNl = load(OPEN_EPG_NL, metas.mapNotNull { it.second.openEpgNl })
        val epgShare = load(EPG_SHARE, metas.mapNotNull { it.second.epgShare })
        val iptvEpg = load(IPTV_EPG, metas.mapNotNull { it.second.iptvEpg })

        val result = mutableMapOf<String, List<Programme>>()
        for ((name, m) in metas) {
            // In priority order: the first non-empty one is the schedule, the rest enrich and extend it.
            val lists = listOf(
                m.openEpg?.let { openEpg[it] },
                m.openEpgNl?.let { openEpgNl[it] },
                m.epgShare?.let { epgShare[it] },
                m.iptvEpg?.let { iptvEpg[it] },
            ).map { it.orEmpty().sortedBy(Programme::startMs) }
            val merged = merge(lists)
            if (merged.isNotEmpty()) result[name] = merged
        }
        return result
    }

    internal fun merge(lists: List<List<Programme>>): List<Programme> {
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
    internal fun titleKey(title: String) = title.lowercase().filter { it.isLetterOrDigit() }.take(8)

    private val dash = Regex(" [-–] ")
    private val matchDetails = Regex("кръг|финал|футбол|баскетбол|волейбол|хандбал|тенис", RegexOption.IGNORE_CASE)

    /**
     * iptv-epg.org puts the description in the title: "Анфас - авторско предаване за култура на ТВ1".
     * Returns the title and the description, or null if the dash belongs to the title, as in a
     * match: "Бохум - Магдебург. 16 кръг, Футбол: Втора Бундеслига".
     */
    internal fun splitTitle(title: String): Pair<String, String>? {
        for (m in dash.findAll(title)) {
            val name = title.substring(0, m.range.first)
            val rest = title.substring(m.range.last + 1)
            if (name.length < 3 || rest.isEmpty() || name.endsWith("1/8") || name.endsWith("1/4")) continue
            val describes = rest[0].isLowerCase() || rest[0] == '/' ||
                (rest.length >= 40 && !matchDetails.containsMatchIn(rest))
            if (describes) return name.trim() to rest.trim()
        }
        return null
    }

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
        // epgshare01 marks reruns as "/п/." with nothing else.
        val description = desc?.takeIf { it.isNotEmpty() && it != "/п/." }
        val split = splitTitle(title)
        return Programme(
            start, stop, split?.first ?: title,
            subTitle?.ifEmpty { null },
            description ?: split?.second,
            categories.distinct(), episodeNs?.ifEmpty { null }, poster, rating,
        )
    }
}
