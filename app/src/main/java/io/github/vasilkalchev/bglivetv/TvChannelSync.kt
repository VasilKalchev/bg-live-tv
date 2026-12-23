package io.github.vasilkalchev.bglivetv

import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.media.tv.TvContract
import android.os.Build
import android.util.Base64
import android.util.Log
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

/**
 * Publishes the app's channels, logos and guide to the system TV database, so the TV's own channel
 * app can list them, show their schedule, and tune to them through [BgTvInputService].
 */
object TvChannelSync {
    private const val TAG = "TvChannelSync"
    private const val PREFS = "tv_sync"
    private const val PREF_GUIDE_AT = "guide_synced_at"
    private const val PREF_GUIDE_CHANNELS = "guide_channels"
    /** Refresh the guide when it is older than this. The sources cover 3 to 6 days ahead. */
    private const val GUIDE_MAX_AGE_MS = 12 * 60 * 60 * 1000L
    private const val SHORT_DESCRIPTION_MAX = 256
    /** TCL's own value for internet channels; see [writeChannels]. */
    private const val TCL_IP_SERVICE_TYPE = "EN_TCL_IP"
    private const val APP_LINK_COLOR = 0xFFE53935.toInt() // the menu's highlight red
    /** Hidden channels column that holds the logo; TCL reads it as text. See [writeLogos]. */
    private const val TCL_LOGO_COLUMN = "logo"

    /** TCL's TV app needs non-standard channel data to show logos; see [writeChannels] and [writeLogos]. */
    val isTcl = Build.MANUFACTURER.equals("TCL", ignoreCase = true)

    private val background = Executors.newSingleThreadExecutor()

    fun inputId(context: Context): String =
        TvContract.buildInputId(ComponentName(context, BgTvInputService::class.java))

    /**
     * Channels the TV input can play, in the user's order ([ChannelOrder]). bTV needs the IMA ad SDK
     * and an on-screen view, so it is left out.
     */
    fun tvChannels(context: Context) = ChannelOrder.channels(context).filter { it.dai == null }

    /**
     * [sync] on a background thread. Calls queue up, and a queued call finds the guide fresh and skips it.
     * [onDone] runs on that thread afterwards, whether the sync worked or not. The video formats are
     * measured last, because that loads a bit of every channel.
     */
    fun syncInBackground(context: Context, updateChannels: Boolean, onDone: (() -> Unit)? = null) {
        val app = context.applicationContext
        background.execute {
            runCatching { sync(app, updateChannels) }.onFailure { Log.w(TAG, "sync failed", it) }
            onDone?.invoke()
            runCatching { updateVideoFormats(app) }.onFailure { Log.w(TAG, "video formats failed", it) }
        }
    }

    /**
     * Our channels the TV's channel app hides. TCL's app only shows channels that its source setup
     * marked browsable, so channels added by a later app update stay hidden until the setup runs again.
     */
    private fun partlyHidden(context: Context): Boolean {
        val hidden = hiddenChannels(context).size
        return hidden > 0 && hidden < channelIds(context).size
    }

    fun hiddenChannels(context: Context): List<String> = runCatching {
        val hidden = mutableListOf<String>()
        context.contentResolver.query(
            TvContract.buildChannelsUriForInput(inputId(context)),
            arrayOf(TvContract.Channels.COLUMN_DISPLAY_NAME, TvContract.Channels.COLUMN_BROWSABLE),
            null, null, null,
        )?.use { c -> while (c.moveToNext()) if (c.getInt(1) == 0) hidden += c.getString(0) }
        hidden
    }.getOrDefault(emptyList())

    /**
     * Blocking: run off the main thread. Writes the channel rows if [updateChannels] (or if there are
     * none yet), any missing logos, and the guide if it is older than [GUIDE_MAX_AGE_MS] or [forceGuide].
     * Returns false if the guide was due but no source could be downloaded.
     */
    @Synchronized
    fun sync(context: Context, updateChannels: Boolean, forceGuide: Boolean = false): Boolean {
        var ids = channelIds(context)
        if (updateChannels || ids.size != tvChannels(context).size) ids = writeChannels(context, ids)
        var newGuide = forceGuide
        if (isTcl && partlyHidden(context)) {
            // TCL's channel app runs a source's setup (which makes its channels visible) only when
            // none of them are visible. Recreate all rows so OK on the source runs the setup again.
            context.contentResolver.delete(TvContract.buildChannelsUriForInput(inputId(context)), null, null)
            ids = writeChannels(context, emptyMap())
            newGuide = true
            Log.i(TAG, "recreated channels so TCL's setup can make them all visible")
        }
        writeLogos(context, ids)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val age = System.currentTimeMillis() - prefs.getLong(PREF_GUIDE_AT, 0)
        // A channel list change (an app update that adds channels) needs a guide for the new ones now.
        val channelSet = ids.keys.sorted().joinToString("|")
        val sameChannels = prefs.getString(PREF_GUIDE_CHANNELS, null) == channelSet
        if (!newGuide && sameChannels && age in 0 until GUIDE_MAX_AGE_MS) return true
        if (!writeGuide(context, ids)) return false
        prefs.edit()
            .putLong(PREF_GUIDE_AT, System.currentTimeMillis())
            .putString(PREF_GUIDE_CHANNELS, channelSet)
            .apply()
        return true
    }

    /** Title and end time of the programme on air now for [channelName], from the TV database. Blocking. */
    fun nowPlaying(context: Context, channelName: String): Pair<String, Long>? = runCatching {
        val id = channelIds(context)[channelName] ?: return null
        val now = System.currentTimeMillis()
        context.contentResolver.query(
            TvContract.buildProgramsUriForChannel(id, now, now),
            arrayOf(TvContract.Programs.COLUMN_TITLE, TvContract.Programs.COLUMN_END_TIME_UTC_MILLIS),
            null, null, null,
        )?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() }?.let { it to c.getLong(1) } else null
        }
    }.getOrNull()

    /** Our existing rows: channel name (kept in INTERNAL_PROVIDER_DATA) to row id. */
    private fun channelIds(context: Context): Map<String, Long> {
        val ids = mutableMapOf<String, Long>()
        context.contentResolver.query(
            TvContract.buildChannelsUriForInput(inputId(context)),
            arrayOf(TvContract.Channels._ID, TvContract.Channels.COLUMN_INTERNAL_PROVIDER_DATA),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val name = c.getBlob(1)?.let { String(it) } ?: continue
                ids[name] = c.getLong(0)
            }
        }
        return ids
    }

    /** Updates rows in place, so their ids (and the TV's favourites and last channel) stay stable. */
    private fun writeChannels(context: Context, existing: Map<String, Long>): Map<String, Long> {
        val resolver = context.contentResolver
        val inputId = inputId(context)
        val leftover = existing.toMutableMap()
        val ids = mutableMapOf<String, Long>()
        tvChannels(context).forEachIndexed { i, channel ->
            val values = ContentValues().apply {
                put(TvContract.Channels.COLUMN_INPUT_ID, inputId)
                put(TvContract.Channels.COLUMN_DISPLAY_NUMBER, (i + 1).toString())
                put(TvContract.Channels.COLUMN_DISPLAY_NAME, channel.name)
                put(TvContract.Channels.COLUMN_TYPE, TvContract.Channels.TYPE_OTHER)
                // TCL's TV app copies this column into its own channel type, and its channel list,
                // guide and info bar only load logos for its internet type. Elsewhere use the standard value.
                put(TvContract.Channels.COLUMN_SERVICE_TYPE, if (isTcl) TCL_IP_SERVICE_TYPE else TvContract.Channels.SERVICE_TYPE_AUDIO_VIDEO)
                put(TvContract.Channels.COLUMN_INTERNAL_PROVIDER_DATA, channel.name.toByteArray())
                // TV apps that support it show this as a button that opens the channel in our app.
                put(TvContract.Channels.COLUMN_APP_LINK_TEXT, context.getString(R.string.open_in_app))
                put(TvContract.Channels.COLUMN_APP_LINK_COLOR, APP_LINK_COLOR)
                put(TvContract.Channels.COLUMN_APP_LINK_INTENT_URI, MainActivity.tuneIntent(context, channel.name).toUri(Intent.URI_INTENT_SCHEME))
                VideoFormats.saved(context, channel.name)?.let { put(TvContract.Channels.COLUMN_VIDEO_FORMAT, it) }
            }
            val id = leftover.remove(channel.name)?.also {
                resolver.update(TvContract.buildChannelUri(it), values, null, null)
            } ?: resolver.insert(TvContract.Channels.CONTENT_URI, values)?.lastPathSegment?.toLongOrNull()
            if (id != null) ids[channel.name] = id else Log.w(TAG, "could not insert ${channel.name}")
        }
        // Channels that no longer exist in the app.
        leftover.values.forEach { resolver.delete(TvContract.buildChannelUri(it), null, null) }
        Log.i(TAG, "wrote ${ids.size} channels for $inputId")
        return ids
    }

    /** Measures the channels whose format is missing or old, and writes it to their rows. Blocking. */
    private fun updateVideoFormats(context: Context) {
        if (channelIds(context).isEmpty()) return // no TV database
        for (channel in tvChannels(context)) {
            if (!VideoFormats.isDue(context, channel.name)) continue
            try {
                val format = VideoFormats.measure(context, channel)
                val id = channelIds(context)[channel.name] ?: continue
                val values = ContentValues().apply { put(TvContract.Channels.COLUMN_VIDEO_FORMAT, format) }
                context.contentResolver.update(TvContract.buildChannelUri(id), values, null, null)
                Log.i(TAG, "${channel.name}: $format")
            } catch (e: Exception) {
                Log.w(TAG, "video format of ${channel.name} failed: $e")
            }
        }
    }

    /**
     * Downloads each channel's logo once. Remembered per row id, so a re-created row gets it again.
     *
     * TCL's TV app reads the channel's "logo" column as text and hands it to its image loader (Glide)
     * as an address. Writing through the standard logo URI doesn't work there: the TV database
     * re-encodes whatever is written as PNG bytes. So on TCL TVs the column is set directly to a
     * data: URI that holds the image. Elsewhere the image goes through the standard logo URI.
     */
    private fun writeLogos(context: Context, ids: Map<String, Long>) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val format = if (isTcl) "tcl-datauri-384x216" else "bytes"
        for ((name, id) in ids) {
            val url = EpgSources.meta[name]?.logoUrl ?: continue
            val key = "logo_$id"
            val stamp = "$format|$url"
            if (prefs.getString(key, null) == stamp) continue
            try {
                val bytes = EpgSources.open(url).use { it.readBytes() }
                if (isTcl) {
                    val png = fitLogo(bytes) ?: continue
                    val dataUri = "data:image/png;base64," + Base64.encodeToString(png, Base64.NO_WRAP)
                    val values = ContentValues().apply { put(TCL_LOGO_COLUMN, dataUri.toByteArray()) }
                    if (context.contentResolver.update(TvContract.buildChannelUri(id), values, null, null) != 1) continue
                } else {
                    context.contentResolver.openOutputStream(TvContract.buildChannelLogoUri(id))
                        ?.use { it.write(bytes) } ?: continue
                }
                prefs.edit().putString(key, stamp).apply()
            } catch (e: Exception) {
                Log.w(TAG, "logo for $name failed: $e")
            }
        }
    }

    /**
     * TCL's channel list stretches logos to fill a 16:9 box (fitXY). Trims the transparent margin
     * and centres the logo on a transparent 16:9 canvas, so it keeps its proportions there.
     */
    private fun fitLogo(bytes: ByteArray): ByteArray? {
        val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val content = opaqueBounds(src)
        val canvasW = 384
        val canvasH = 216
        val margin = 16
        val scale = minOf((canvasW - 2 * margin).toFloat() / content.width(), (canvasH - 2 * margin).toFloat() / content.height())
        val w = content.width() * scale
        val h = content.height() * scale
        val out = Bitmap.createBitmap(canvasW, canvasH, Bitmap.Config.ARGB_8888)
        val dst = RectF((canvasW - w) / 2, (canvasH - h) / 2, (canvasW + w) / 2, (canvasH + h) / 2)
        Canvas(out).drawBitmap(src, content, dst, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        src.recycle()
        return ByteArrayOutputStream().use { stream ->
            out.compress(Bitmap.CompressFormat.PNG, 100, stream)
            out.recycle()
            stream.toByteArray()
        }
    }

    /** Smallest rectangle holding all pixels that aren't fully transparent (the whole image if none are). */
    private fun opaqueBounds(bitmap: Bitmap): Rect {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        var left = w
        var top = h
        var right = -1
        var bottom = -1
        for (y in 0 until h) for (x in 0 until w) {
            if (pixels[y * w + x] ushr 24 == 0) continue
            if (x < left) left = x
            if (x > right) right = x
            if (y < top) top = y
            if (y > bottom) bottom = y
        }
        return if (right < 0) Rect(0, 0, w, h) else Rect(left, top, right + 1, bottom + 1)
    }

    private fun writeGuide(context: Context, ids: Map<String, Long>): Boolean {
        val guide = EpgSources.fetchGuide(ids.keys)
        if (guide.isEmpty()) {
            Log.w(TAG, "no guide data from any source; keeping the old guide")
            return false
        }
        val resolver = context.contentResolver
        val now = System.currentTimeMillis()
        for ((name, id) in ids) {
            // A channel no source has this time keeps its previous guide.
            val programmes = guide[name]?.filter { it.endMs > now - 60 * 60 * 1000L } ?: continue
            resolver.delete(TvContract.buildProgramsUriForChannel(id), null, null)
            resolver.bulkInsert(TvContract.Programs.CONTENT_URI, programmes.map { values(id, it) }.toTypedArray())
        }
        Log.i(TAG, "wrote guide for ${guide.keys.intersect(ids.keys).size}/${ids.size} channels")
        return true
    }

    private fun values(channelId: Long, p: Programme) = ContentValues().apply {
        put(TvContract.Programs.COLUMN_CHANNEL_ID, channelId)
        put(TvContract.Programs.COLUMN_TITLE, p.title)
        put(TvContract.Programs.COLUMN_START_TIME_UTC_MILLIS, p.startMs)
        put(TvContract.Programs.COLUMN_END_TIME_UTC_MILLIS, p.endMs)
        p.subTitle?.let { put(TvContract.Programs.COLUMN_EPISODE_TITLE, it) }
        p.description?.let {
            put(TvContract.Programs.COLUMN_SHORT_DESCRIPTION, shorten(it))
            put(TvContract.Programs.COLUMN_LONG_DESCRIPTION, it)
        }
        episode(p.episodeNs)?.let { (season, episode) ->
            season?.let { put(TvContract.Programs.COLUMN_SEASON_DISPLAY_NUMBER, it.toString()) }
            episode?.let { put(TvContract.Programs.COLUMN_EPISODE_DISPLAY_NUMBER, it.toString()) }
        }
        if (p.categories.isNotEmpty()) {
            put(TvContract.Programs.COLUMN_BROADCAST_GENRE, TvContract.Programs.Genres.encode(*p.categories.toTypedArray()))
            val canonical = p.categories.mapNotNull(::canonicalGenre).distinct()
            if (canonical.isNotEmpty()) {
                put(TvContract.Programs.COLUMN_CANONICAL_GENRE, TvContract.Programs.Genres.encode(*canonical.toTypedArray()))
            }
        }
        p.posterUrl?.let { put(TvContract.Programs.COLUMN_POSTER_ART_URI, it) }
        if (p.rating != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            put(TvContract.Programs.COLUMN_REVIEW_RATING_STYLE, TvContract.Programs.REVIEW_RATING_STYLE_PERCENTAGE)
            put(TvContract.Programs.COLUMN_REVIEW_RATING, Math.round(p.rating * 10).coerceIn(0, 100).toString())
        }
    }

    /** At most [SHORT_DESCRIPTION_MAX] characters, cut at a word boundary. */
    private fun shorten(text: String): String {
        if (text.length <= SHORT_DESCRIPTION_MAX) return text
        val cut = text.lastIndexOf(' ', SHORT_DESCRIPTION_MAX - 1).takeIf { it > SHORT_DESCRIPTION_MAX / 2 }
            ?: (SHORT_DESCRIPTION_MAX - 1)
        return text.substring(0, cut).trimEnd(' ', ',', '.', ';') + "…"
    }

    /** XMLTV "xmltv_ns" is zero-based "season.episode.part", each optionally "n/total": "6.42." is S7 E43. */
    private fun episode(ns: String?): Pair<Int?, Int?>? {
        val parts = ns?.split('.') ?: return null
        fun num(i: Int) = parts.getOrNull(i)?.substringBefore('/')?.trim()?.toIntOrNull()?.plus(1)
        val season = num(0)
        val episode = num(1)
        return if (season == null && episode == null) null else season to episode
    }

    /** Bulgarian broadcast categories (epgshare01) to Android's canonical genres. */
    private fun canonicalGenre(category: String): String? {
        val c = category.lowercase()
        return when {
            "филм" in c -> TvContract.Programs.Genres.MOVIES
            "сериал" in c -> TvContract.Programs.Genres.DRAMA
            "новини" in c -> TvContract.Programs.Genres.NEWS
            "спорт" in c -> TvContract.Programs.Genres.SPORTS
            "музик" in c -> TvContract.Programs.Genres.MUSIC
            "детск" in c || "анимац" in c -> TvContract.Programs.Genres.FAMILY_KIDS
            "научн" in c || "документ" in c -> TvContract.Programs.Genres.EDUCATION
            "комедия" in c -> TvContract.Programs.Genres.COMEDY
            "пътешеств" in c -> TvContract.Programs.Genres.TRAVEL
            else -> null
        }
    }
}
