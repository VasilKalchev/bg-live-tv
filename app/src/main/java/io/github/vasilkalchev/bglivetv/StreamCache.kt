package io.github.vasilkalchev.bglivetv

import android.util.Log
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Keeps resolved stream URLs and the variant playlist picked from each master playlist, so that
 * switching to a channel that was prefetched (the neighbours of the one playing) skips the player
 * page and master playlist requests. Only the URLs are kept: the variant playlist itself changes
 * every few seconds and is always fetched fresh.
 *
 * Not used for bTV: its stream comes from an ad-insertion session that is created per viewing.
 */
object StreamCache {
    /**
     * A media playlist from a master playlist. [standalone] is false when the master lists
     * separate audio or subtitle renditions, which a player given only the variant would miss.
     */
    data class Variant(val url: String, val description: String, val standalone: Boolean)

    private data class Key(val name: String, val subtitles: Boolean)
    private class Entry(val stream: Stream, val resolvedAtMs: Long)
    private class CachedVariant(val variant: Variant, val fetchedAtMs: Long)

    private val streams = ConcurrentHashMap<Key, Entry>()
    private val variants = ConcurrentHashMap<String, CachedVariant>() // by master URL
    private val locks = ConcurrentHashMap<Key, Any>()
    private val prefetcher = Executors.newSingleThreadExecutor()

    /** A cached stream URL if it is still good for a while, otherwise a fresh one. Blocking. */
    fun resolve(channel: Channel, subtitles: Boolean = false): Stream {
        val key = key(channel, subtitles)
        // A prefetch of the same channel may be running: wait for it instead of resolving twice.
        synchronized(locks.getOrPut(key) { Any() }) {
            streams[key]?.takeIf { usable(it) }?.let { return it.stream }
            return fetch(channel, subtitles, key)
        }
    }

    /** Always resolves a new stream URL (after an error or an expired token) and caches it. Blocking. */
    fun refresh(channel: Channel, subtitles: Boolean = false): Stream {
        val key = key(channel, subtitles)
        synchronized(locks.getOrPut(key) { Any() }) { return fetch(channel, subtitles, key) }
    }

    /** Drops a channel's cached URLs, so the next [resolve] fetches new ones. */
    fun invalidate(channel: Channel) {
        for (subtitles in listOf(false, true)) {
            streams.remove(key(channel, subtitles))?.let { variants.remove(it.stream.url) }
        }
    }

    /** The cached variant for [stream], if there is one and it is recent. */
    fun cachedVariant(stream: Stream): Variant? =
        variants[stream.url]?.takeIf { System.currentTimeMillis() - it.fetchedAtMs < MAX_VARIANT_AGE_MS }?.variant

    /** The variant to play from [stream]'s master playlist, from the cache or fetched. Blocking. */
    fun variant(stream: Stream, referer: String): Variant =
        cachedVariant(stream) ?: pickVariant(stream.url, referer).also {
            variants[stream.url] = CachedVariant(it, System.currentTimeMillis())
        }

    /** Forgets [stream]'s variant, for when its playlist stopped loading. */
    fun forgetVariant(stream: Stream) {
        variants.remove(stream.url)
    }

    /** Resolves [channels] and their variants in the background, one at a time. */
    fun prefetch(channels: List<Pair<Channel, Boolean>>) {
        for ((channel, subtitles) in channels) {
            if (channel.dai != null) continue
            prefetcher.execute {
                try {
                    variant(resolve(channel, subtitles), channel.pageReferer)
                } catch (e: Exception) {
                    Log.w(TAG, "prefetch of ${channel.name} failed: ${e.message}")
                }
            }
        }
    }

    /**
     * How long to play [stream] before swapping in a fresh one: until shortly before its token
     * expires. Null for channels with a fixed URL, which has no token.
     */
    fun refreshDelayMs(channel: Channel, stream: Stream, now: Long = System.currentTimeMillis()): Long? = when {
        channel.directUrl != null -> null
        stream.expiresAtMs > now -> (stream.expiresAtMs - now - REFRESH_BEFORE_EXPIRY_MS).coerceAtLeast(60_000L)
        else -> UNKNOWN_EXPIRY_REFRESH_MS
    }

    private fun key(channel: Channel, subtitles: Boolean) =
        Key(channel.name, subtitles && channel.subtitledPlayerId != null)

    private fun usable(entry: Entry): Boolean {
        val now = System.currentTimeMillis()
        // Leave enough time that the refresh before expiry ([refreshDelayMs]) still happens.
        return if (entry.stream.expiresAtMs > 0) entry.stream.expiresAtMs - now > MIN_TOKEN_LEFT_MS
        else now - entry.resolvedAtMs < MAX_UNKNOWN_AGE_MS
    }

    private fun fetch(channel: Channel, subtitles: Boolean, key: Key): Stream {
        val stream = StreamResolver.resolve(channel, subtitles)
        streams.put(key, Entry(stream, System.currentTimeMillis()))
            ?.takeIf { it.stream.url != stream.url }
            ?.let { variants.remove(it.stream.url) }
        return stream
    }

    /** Picks the highest bandwidth variant from a master playlist (or returns a media playlist as is). */
    private fun pickVariant(masterUrl: String, referer: String): Variant {
        val (text, finalUrl) = StreamResolver.fetchText(masterUrl, referer)
        if (StreamResolver.isSlate(finalUrl)) throw IllegalStateException("stream not available")
        if ("#EXTINF" in text) return Variant(finalUrl, "single stream", standalone = true)
        val standalone = text.lineSequence().none { it.startsWith("#EXT-X-MEDIA:") && "URI=" in it }
        var best: Variant? = null
        var bestBandwidth = -1L
        var pending: Pair<Long, String>? = null // bandwidth, resolution
        for (line in text.lineSequence().map { it.trim() }) {
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                val bw = Regex("""BANDWIDTH=(\d+)""").find(line)?.groupValues?.get(1)?.toLong() ?: 0
                val res = Regex("""RESOLUTION=(\d+x\d+)""").find(line)?.groupValues?.get(1) ?: ""
                pending = bw to res
            } else if (line.isNotEmpty() && !line.startsWith("#") && pending != null) {
                if (pending.first > bestBandwidth) {
                    bestBandwidth = pending.first
                    best = Variant(
                        URL(URL(finalUrl), line).toString(),
                        String.format(Locale.US, "%s %.2f Mbps", pending.second, pending.first / 1e6).trim(),
                        standalone,
                    )
                }
                pending = null
            }
        }
        return best ?: throw IllegalStateException("no variants in master playlist")
    }

    private const val TAG = "StreamCache"
    private const val REFRESH_BEFORE_EXPIRY_MS = 10 * 60_000L
    private const val UNKNOWN_EXPIRY_REFRESH_MS = 4 * 60 * 60_000L
    private const val MIN_TOKEN_LEFT_MS = 15 * 60_000L
    private const val MAX_UNKNOWN_AGE_MS = 30 * 60_000L
    /** Variant URLs point at one edge server; go back through the load balancer now and then. */
    private const val MAX_VARIANT_AGE_MS = 30 * 60_000L
}
