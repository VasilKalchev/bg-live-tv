package io.github.vasilkalchev.bglivetv

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.Executors

/** The schedule of every channel that has one, by [Channel.name], oldest programme first. */
class Guide(val fetchedAtMs: Long, val programmes: Map<String, List<Programme>>) {

    /** What [channel] shows at [timeMs]. Where two overlap (sources joined together), the later start wins. */
    fun at(channel: String, timeMs: Long): Programme? =
        programmes[channel]?.lastOrNull { it.startMs <= timeMs && timeMs < it.endMs }

    fun next(channel: String, timeMs: Long): Programme? = programmes[channel]?.firstOrNull { it.startMs > timeMs }

    /** Programmes of [channel] that haven't ended at [timeMs]. */
    fun upcoming(channel: String, timeMs: Long): List<Programme> =
        programmes[channel].orEmpty().filter { it.endMs > timeMs }

    fun hasAnyAfter(timeMs: Long) = programmes.values.any { list -> list.any { it.endMs > timeMs } }

    companion object {
        val EMPTY = Guide(0, emptyMap())
    }
}

/**
 * The guide for the app's own screens: all channels, also bTV, which the TV's channel list lacks, and
 * on devices without a TV database. Kept in a file, so it is there at once and without a connection.
 */
object GuideStore {
    private const val TAG = "GuideStore"
    private const val FILE = "guide"
    private const val VERSION = 1
    private const val MAX_AGE_MS = 12 * 60 * 60 * 1000L
    /** When a channel is missing, a source probably failed: try again sooner. */
    private const val MAX_AGE_INCOMPLETE_MS = 60 * 60 * 1000L

    @Volatile private var guide: Guide? = null
    private val background = Executors.newSingleThreadExecutor()
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** The guide in memory, or null until something has read it. Doesn't block. */
    val loaded: Guide? get() = guide

    /** The saved guide. Blocking the first time. */
    fun get(context: Context): Guide = guide ?: synchronized(this) {
        guide ?: load(file(context)).also { guide = it }
    }

    /**
     * Downloads the guide if it is due. Blocking. A channel that no source has this time keeps what
     * it had. [force] downloads it even if it isn't due. Returns false if the guide was due and nothing could be downloaded.
     */
    @Synchronized
    fun refresh(context: Context, force: Boolean = false): Boolean {
        val old = get(context)
        val now = System.currentTimeMillis()
        val names = StreamResolver.channels.map { it.name }
        val complete = names.all { old.at(it, now) != null }
        if (!force && now - old.fetchedAtMs in 0 until if (complete) MAX_AGE_MS else MAX_AGE_INCOMPLETE_MS) return true
        val fetched = runCatching { EpgSources.fetchGuide(names) }
            .onFailure { Log.w(TAG, "download failed", it) }.getOrDefault(emptyMap())
        if (fetched.isEmpty()) {
            Log.w(TAG, "no guide data from any source; keeping the old guide")
            return false
        }
        val kept = (old.programmes + fetched).mapValues { (_, list) -> list.filter { it.endMs > now - MAX_AGE_MS } }
        val new = Guide(now, kept.filterValues { it.isNotEmpty() })
        guide = new
        Reminders.follow(context, new)
        runCatching {
            // Write next to it and rename, so a power cut can't leave half a file.
            val target = file(context)
            val temp = File(target.path + ".new")
            temp.outputStream().buffered().use { write(new, it) }
            check(temp.renameTo(target)) { "rename failed" }
        }.onFailure { Log.w(TAG, "could not save the guide", it) }
        Log.i(TAG, "guide for ${new.programmes.size}/${names.size} channels")
        return true
    }

    /**
     * Reads the saved guide and then refreshes it if due, both in the background. Calls [onGuide] on
     * the main thread after each step; the flag is true while the refresh is still to come.
     */
    fun open(context: Context, onGuide: (Guide, Boolean) -> Unit) {
        val app = context.applicationContext
        // Reading waits for a download in progress, so use what is in memory at once.
        guide?.let { onGuide(it, true) }
        background.execute {
            val saved = get(app)
            main.post { onGuide(saved, true) }
            refresh(app)
            val fresh = get(app)
            main.post { onGuide(fresh, false) }
        }
    }

    private fun file(context: Context) = File(context.applicationContext.noBackupFilesDir, FILE)

    private fun load(file: File): Guide {
        if (!file.exists()) return Guide.EMPTY
        return runCatching { file.inputStream().buffered().use(::read) }
            .onFailure { Log.w(TAG, "could not read the saved guide", it) }.getOrDefault(Guide.EMPTY)
    }

    internal fun write(guide: Guide, output: OutputStream) = DataOutputStream(output).run {
        fun text(s: String?) {
            val bytes = s?.toByteArray()
            writeInt(bytes?.size ?: -1)
            bytes?.let { write(it) }
        }
        writeInt(VERSION)
        writeLong(guide.fetchedAtMs)
        writeInt(guide.programmes.size)
        for ((name, list) in guide.programmes) {
            text(name)
            writeInt(list.size)
            for (p in list) {
                writeLong(p.startMs)
                writeLong(p.endMs)
                text(p.title)
                text(p.subTitle)
                text(p.description)
                writeInt(p.categories.size)
                p.categories.forEach(::text)
                text(p.episodeNs)
                text(p.posterUrl)
                writeFloat(p.rating ?: -1f)
            }
        }
        flush()
    }

    internal fun read(input: InputStream): Guide = DataInputStream(input).run {
        fun text(): String? {
            val size = readInt()
            if (size < 0) return null
            check(size < 1_000_000) { "broken file" }
            return String(ByteArray(size).also { readFully(it) })
        }
        if (readInt() != VERSION) return Guide.EMPTY
        val fetchedAt = readLong()
        val programmes = LinkedHashMap<String, List<Programme>>()
        repeat(readInt()) {
            val name = checkNotNull(text())
            programmes[name] = List(readInt()) {
                Programme(
                    readLong(), readLong(), checkNotNull(text()), text(), text(),
                    List(readInt()) { checkNotNull(text()) }, text(), text(), readFloat().takeIf { it >= 0 },
                )
            }
        }
        Guide(fetchedAt, programmes)
    }
}
