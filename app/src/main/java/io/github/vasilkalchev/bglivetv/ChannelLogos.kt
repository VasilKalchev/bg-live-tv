package io.github.vasilkalchev.bglivetv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** Channel logos for the app's own screens, kept in memory and in the cache folder. */
object ChannelLogos {
    private const val TAG = "ChannelLogos"
    private val memory = ConcurrentHashMap<String, Bitmap>() // by URL
    private val loader = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    /**
     * Calls [onLoaded] on the main thread with the logo of [channelName]: at once if it is in memory,
     * later if it has to be read or downloaded, never if there is none. Call from the main thread.
     */
    fun load(context: Context, channelName: String, onLoaded: (Bitmap) -> Unit) {
        val url = EpgSources.meta[channelName]?.logoUrl ?: return
        memory[url]?.let { return onLoaded(it) }
        val dir = File(context.applicationContext.cacheDir, "logos")
        loader.execute {
            try {
                val logo = memory[url] ?: read(url, dir).also { memory[url] = it }
                main.post { onLoaded(logo) }
            } catch (e: Exception) {
                Log.w(TAG, "logo for $channelName failed: $e")
            }
        }
    }

    /** The logo of [channelName], or null if there is none. Blocking; throws if it can't be downloaded. */
    fun get(context: Context, channelName: String): Bitmap? {
        val url = EpgSources.meta[channelName]?.logoUrl ?: return null
        return memory[url] ?: read(url, File(context.applicationContext.cacheDir, "logos")).also { memory[url] = it }
    }

    /** Loads the logos ahead, so they are there when a channel is opened. */
    fun preload(context: Context, channelNames: List<String>) = channelNames.forEach { load(context, it) {} }

    private fun read(url: String, dir: File): Bitmap {
        val file = File(dir, Integer.toHexString(url.hashCode()))
        BitmapFactory.decodeFile(file.path)?.let { return it }
        val bytes = EpgSources.open(url).use { it.readBytes() }
        val logo = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("not an image")
        // Only a saved copy: showing the logo doesn't depend on it.
        runCatching {
            dir.mkdirs()
            val part = File.createTempFile("logo", ".part", dir)
            part.writeBytes(bytes)
            part.renameTo(file)
        }
        return logo
    }
}
