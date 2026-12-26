package io.github.vasilkalchev.bglivetv

import android.os.SystemClock
import android.util.Log
import java.io.File
import java.net.URL
import java.util.Locale
import kotlin.math.ceil

/**
 * Records a channel to local storage so it can be paused and rewound.
 *
 * The CDN only keeps the last ~30 seconds of each channel, so this polls the live
 * chunklist, downloads every new segment into [dir], and keeps a local HLS playlist
 * ([playlist]) with the last [maxDurationMs] of video. The player plays that local
 * playlist as an ordinary live stream with a long window.
 *
 * Callbacks run on the recorder thread.
 */
class TimeshiftRecorder(
    name: String,
    /** Blocking: returns a fresh stream URL (called again when the token or session needs renewing). */
    private val resolve: () -> Stream,
    private val referer: String,
    private val dir: File,
    maxDurationMs: Long,
    /** How much of the video that is already in the playlist to start with, at least [START_SEGMENTS]. */
    private val startMs: Long,
    private val onReady: (File) -> Unit,
    /** The error after repeated failures, null once it records again. */
    private val onStatus: (Exception?) -> Unit,
) {
    private class Segment(val index: Long, val durationMs: Long, val file: File, val bytes: Long, val discontinuity: Boolean)

    @Volatile var maxDurationMs = maxDurationMs
    @Volatile var tokenExpiresAtMs = 0L; private set
    @Volatile var bufferedMs = 0L; private set
    @Volatile var bufferedBytes = 0L; private set
    @Volatile var variant = "-"; private set
    @Volatile var lastDownloadBps = 0L; private set
    @Volatile var lastSegmentBitrate = 0L; private set

    val playlist = File(dir, "live.m3u8")

    private val thread = Thread(::run, "timeshift-$name")
    @Volatile private var running = true

    private val segments = ArrayDeque<Segment>()
    private val pendingDelete = ArrayDeque<Pair<Long, File>>() // (delete after, file)
    private var nextIndex = 0L
    private var discontinuitySequence = 0L
    private var targetDurationS = 10

    fun start() = thread.start()

    /** Stops recording; the thread deletes the recorded files on its way out. */
    fun stop() {
        running = false
        thread.interrupt()
    }

    private fun run() {
        dir.deleteRecursively()
        dir.mkdirs()
        var stream: Stream? = null
        var chunklist: String? = null
        var lastSeq = -1L // server media sequence of the last downloaded segment
        var gap = false
        var failures = 0
        var ready = false
        try {
            while (running) {
                try {
                    val s = stream?.takeIf {
                        it.expiresAtMs == 0L || System.currentTimeMillis() < it.expiresAtMs - 5 * 60_000
                    } ?: resolve().also {
                        stream = it
                        tokenExpiresAtMs = it.expiresAtMs
                        chunklist = null
                    }
                    val listUrl = chunklist ?: StreamCache.variant(s, referer).also { variant = it.description }.url
                    val (text, finalUrl) = StreamResolver.fetchText(listUrl, referer)
                    if (StreamResolver.isSlate(finalUrl)) {
                        stream = null // token no longer accepted
                        throw IllegalStateException("stream not available")
                    }
                    chunklist = finalUrl // stay on the same edge server
                    val list = parse(text, finalUrl)
                    targetDurationS = maxOf(targetDurationS, list.targetDurationS)

                    val newest = list.mediaSequence + list.entries.size - 1
                    if (lastSeq >= 0 && newest < lastSeq - 3) {
                        // The origin restarted its numbering.
                        lastSeq = -1
                        gap = true
                    }
                    // Some playlists (bTV) list minutes or hours of video: start near the live point,
                    // and skip ahead instead of falling further behind.
                    val firstWanted = list.mediaSequence + startIndex(list.entries.map { it.first }, startMs)
                    if (lastSeq < firstWanted - 1) {
                        if (lastSeq >= 0) gap = true
                        lastSeq = firstWanted - 1
                    }
                    list.entries.forEachIndexed { i, (durationMs, uri) ->
                        val seq = list.mediaSequence + i
                        if (seq <= lastSeq || !running) return@forEachIndexed
                        if (lastSeq >= 0 && seq != lastSeq + 1) gap = true
                        val file = File(dir, "s$nextIndex.ts")
                        val started = SystemClock.elapsedRealtime()
                        val bytes = StreamResolver.download(uri, file, referer)
                        val took = SystemClock.elapsedRealtime() - started
                        if (took > 0) lastDownloadBps = bytes * 8_000 / took
                        if (durationMs > 0) lastSegmentBitrate = bytes * 8_000 / durationMs
                        segments.addLast(Segment(nextIndex++, durationMs, file, bytes, gap && segments.isNotEmpty()))
                        gap = false
                        lastSeq = seq
                        // The first segments are enough to start with, the rest can follow while they play.
                        if (segments.size >= 2) {
                            writePlaylist()
                            if (!ready) {
                                ready = true
                                onReady(playlist)
                            }
                        }
                    }
                    prune()
                    writePlaylist()
                    if (failures > 0) onStatus(null)
                    failures = 0
                    Thread.sleep(targetDurationS * 1000L / 3)
                } catch (e: InterruptedException) {
                    throw e
                } catch (e: Exception) {
                    if (!running) break
                    failures++
                    Log.w("TimeshiftRecorder", "attempt failed ($failures)", e)
                    if (e is StreamResolver.HttpException && e.code == 403) stream = null
                    if (failures >= 2) {
                        chunklist = null // go back through the load balancer
                        stream?.let(StreamCache::forgetVariant)
                    }
                    if (failures >= 3) stream = null
                    if (failures >= 2) onStatus(e)
                    Thread.sleep((failures * 2_000L).coerceAtMost(15_000L))
                }
            }
        } catch (_: InterruptedException) {
        } finally {
            dir.deleteRecursively()
        }
    }

    private class MediaList(val targetDurationS: Int, val mediaSequence: Long, val entries: List<Pair<Long, String>>)

    private fun parse(text: String, baseUrl: String): MediaList {
        var target = 10
        var seq = 0L
        var duration = -1L
        val entries = ArrayList<Pair<Long, String>>()
        val base = URL(baseUrl)
        for (line in text.lineSequence().map { it.trim() }) {
            when {
                line.startsWith("#EXT-X-TARGETDURATION:") -> target = line.substringAfter(':').toIntOrNull() ?: 10
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> seq = line.substringAfter(':').toLongOrNull() ?: 0
                line.startsWith("#EXTINF:") ->
                    duration = ((line.substringAfter(':').substringBefore(',').toDoubleOrNull() ?: 0.0) * 1000).toLong()
                line.isNotEmpty() && !line.startsWith("#") && duration >= 0 -> {
                    entries.add(duration to URL(base, line).toString())
                    duration = -1
                }
            }
        }
        return MediaList(target, seq, entries)
    }

    /** Drops the oldest segments beyond the configured length or when storage runs low. */
    private fun prune() {
        val now = SystemClock.elapsedRealtime()
        var total = segments.sumOf { it.durationMs }
        while (segments.size > MIN_SEGMENTS &&
            (total > maxDurationMs || dir.usableSpace < MIN_FREE_BYTES)
        ) {
            val s = segments.removeFirst()
            total -= s.durationMs
            if (s.discontinuity) discontinuitySequence++
            // The player may still be reading it; delete a bit later.
            pendingDelete.addLast(now + 60_000 to s.file)
        }
        while (pendingDelete.isNotEmpty() && pendingDelete.first().first <= now) {
            pendingDelete.removeFirst().second.delete()
        }
        bufferedMs = total
        bufferedBytes = segments.sumOf { it.bytes }
    }

    private fun writePlaylist() {
        val first = segments.firstOrNull() ?: return
        val maxSeg = segments.maxOf { it.durationMs }
        val sb = StringBuilder()
        sb.append("#EXTM3U\n#EXT-X-VERSION:3\n")
        sb.append("#EXT-X-TARGETDURATION:").append(maxOf(targetDurationS, ceil(maxSeg / 1000.0).toInt())).append('\n')
        sb.append("#EXT-X-MEDIA-SEQUENCE:").append(first.index).append('\n')
        sb.append("#EXT-X-DISCONTINUITY-SEQUENCE:").append(discontinuitySequence).append('\n')
        for (s in segments) {
            if (s.discontinuity) sb.append("#EXT-X-DISCONTINUITY\n")
            sb.append(String.format(Locale.US, "#EXTINF:%.3f,\n", s.durationMs / 1000.0))
            sb.append(s.file.name).append('\n')
        }
        val tmp = File(dir, "live.m3u8.tmp")
        tmp.writeText(sb.toString())
        tmp.renameTo(playlist)
    }

    companion object {
        private const val MIN_SEGMENTS = 3
        private const val START_SEGMENTS = 3
        private const val MIN_FREE_BYTES = 300L * 1024 * 1024

        /** The first segment to record: the last [START_SEGMENTS], or more if those are shorter than [startMs]. */
        internal fun startIndex(durationsMs: List<Long>, startMs: Long): Int {
            var first = durationsMs.size
            var total = 0L
            while (first > 0 && (durationsMs.size - first < START_SEGMENTS || total < startMs)) total += durationsMs[--first]
            return first
        }
    }
}
