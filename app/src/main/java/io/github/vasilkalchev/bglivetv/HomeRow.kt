package io.github.vasilkalchev.bglivetv

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.AdaptiveIconDrawable
import android.media.tv.TvContract
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.text.format.DateFormat
import android.util.Log
import androidx.annotation.RequiresApi
import java.io.File
import java.io.FileNotFoundException
import java.util.Date

/**
 * The app's row on the TV's home screen: what every channel shows now, in the viewer's order. A card
 * opens the app on its channel. The first row an app publishes shows without asking the viewer, who
 * can hide it from the home screen. Whether rows show at all is up to the home screen app.
 */
object HomeRow {
    private const val TAG = "HomeRow"
    private const val PREFS = "home_row"
    private const val PREF_LOGO = "logo_for"
    private const val LOGO_SIZE = 160

    /** Blocking. Writes only what changed, and plans the next update for when a programme ends. */
    @Synchronized
    fun update(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        runCatching {
            val row = row(context)
            writeCards(context, row)
        }.onFailure { Log.w(TAG, "update failed: $it") } // no TV database on this device
            .onSuccess { HomeRowJob.schedule(context, nextChange(context)) }
    }

    /** The first end of a programme that is on now, or null if there is no guide. */
    private fun nextChange(context: Context): Long? {
        val now = System.currentTimeMillis()
        val guide = GuideStore.get(context)
        return StreamResolver.channels.mapNotNull { guide.at(it.name, now)?.endMs ?: guide.next(it.name, now)?.startMs }.minOrNull()
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun row(context: Context): Long {
        val resolver = context.contentResolver
        val name = AppLanguage.wrap(context).getString(R.string.home_row)
        val values = ContentValues().apply {
            put(TvContract.Channels.COLUMN_TYPE, TvContract.Channels.TYPE_PREVIEW)
            put(TvContract.Channels.COLUMN_DISPLAY_NAME, name)
            val open = Intent(Intent.ACTION_MAIN).setClass(context, MainActivity::class.java)
            put(TvContract.Channels.COLUMN_APP_LINK_INTENT_URI, open.toUri(Intent.URI_INTENT_SCHEME))
        }
        var id: Long? = null
        var oldName: String? = null
        // The provider doesn't allow a selection. The other rows are the TV's channel list.
        resolver.query(
            TvContract.Channels.CONTENT_URI,
            arrayOf(TvContract.Channels._ID, TvContract.Channels.COLUMN_TYPE, TvContract.Channels.COLUMN_DISPLAY_NAME),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) if (c.getString(1) == TvContract.Channels.TYPE_PREVIEW) {
                id = c.getLong(0)
                oldName = c.getString(2)
            }
        }
        val row = id ?: ContentUris.parseId(checkNotNull(resolver.insert(TvContract.Channels.CONTENT_URI, values)))
        if (id != null && oldName != name) resolver.update(TvContract.buildChannelUri(row), values, null, null)
        writeLogo(context, row)
        if (id == null) TvContract.requestChannelBrowsable(context, row)
        return row
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun writeLogo(context: Context, row: Long) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getLong(PREF_LOGO, -1) == row) return
        val icon = context.getDrawable(R.mipmap.ic_launcher) as? AdaptiveIconDrawable ?: return
        val bitmap = Bitmap.createBitmap(LOGO_SIZE, LOGO_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        // Without the icon's own mask: the home screen cuts the circle.
        val edge = (LOGO_SIZE * AdaptiveIconDrawable.getExtraInsetFraction()).toInt()
        for (layer in listOf(icon.background, icon.foreground)) {
            layer?.setBounds(-edge, -edge, LOGO_SIZE + edge, LOGO_SIZE + edge)
            layer?.draw(canvas)
        }
        context.contentResolver.openOutputStream(TvContract.buildChannelLogoUri(row))
            ?.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } ?: return
        prefs.edit().putLong(PREF_LOGO, row).apply()
    }

    private class Card(val id: Long, val shown: List<String?>)

    @RequiresApi(Build.VERSION_CODES.O)
    private fun writeCards(context: Context, row: Long) {
        val resolver = context.contentResolver
        val old = HashMap<String, Card>()
        resolver.query(
            TvContract.PreviewPrograms.CONTENT_URI,
            arrayOf(
                TvContract.PreviewPrograms._ID, TvContract.PreviewPrograms.COLUMN_INTERNAL_PROVIDER_ID,
                TvContract.PreviewPrograms.COLUMN_TITLE, TvContract.PreviewPrograms.COLUMN_SHORT_DESCRIPTION,
                TvContract.PreviewPrograms.COLUMN_WEIGHT, TvContract.PreviewPrograms.COLUMN_POSTER_ART_URI,
            ),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) old[c.getString(1) ?: ""] = Card(c.getLong(0), (2..5).map(c::getString))
        }
        val texts = AppLanguage.wrap(context)
        val guide = GuideStore.get(context)
        val now = System.currentTimeMillis()
        val channels = ChannelOrder.channels(context)
        channels.forEachIndexed { i, channel ->
            val on = guide.at(channel.name, now)
            val title = on?.title ?: channel.name
            val until = on?.let { texts.getString(R.string.until, DateFormat.getTimeFormat(context).format(Date(it.endMs))) }
            val description = listOfNotNull(channel.name, until).joinToString(" \u00B7 ")
            val weight = channels.size - i // the highest is first
            val picture = CardPictures.uri(context, channel).toString()
            val card = old.remove(channel.name)
            if (card?.shown == listOf(title, description, weight.toString(), picture)) return@forEachIndexed
            val values = ContentValues().apply {
                put(TvContract.PreviewPrograms.COLUMN_CHANNEL_ID, row)
                put(TvContract.PreviewPrograms.COLUMN_TYPE, TvContract.PreviewPrograms.TYPE_CHANNEL)
                put(TvContract.PreviewPrograms.COLUMN_LIVE, 1)
                put(TvContract.PreviewPrograms.COLUMN_INTERNAL_PROVIDER_ID, channel.name)
                put(TvContract.PreviewPrograms.COLUMN_TITLE, title)
                put(TvContract.PreviewPrograms.COLUMN_SHORT_DESCRIPTION, description)
                put(TvContract.PreviewPrograms.COLUMN_WEIGHT, weight)
                put(TvContract.PreviewPrograms.COLUMN_POSTER_ART_URI, picture)
                put(TvContract.PreviewPrograms.COLUMN_POSTER_ART_ASPECT_RATIO, TvContract.PreviewPrograms.ASPECT_RATIO_16_9)
                put(
                    TvContract.PreviewPrograms.COLUMN_INTENT_URI,
                    MainActivity.tuneIntent(context, channel.name).toUri(Intent.URI_INTENT_SCHEME),
                )
            }
            // In place, so a card that the viewer removed stays removed.
            if (card == null) resolver.insert(TvContract.PreviewPrograms.CONTENT_URI, values)
            else resolver.update(TvContract.buildPreviewProgramUri(card.id), values, null, null)
        }
        old.values.forEach { resolver.delete(TvContract.buildPreviewProgramUri(it.id), null, null) }
        Log.i(TAG, "row $row has ${channels.size} cards")
    }
}

/** Updates the row when a programme ends, also while the app is closed. */
class HomeRowJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Thread {
            HomeRow.update(applicationContext) // schedules the next one, which replaces this job
            jobFinished(params, false)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters) = true

    companion object {
        private const val JOB_ID = 1002
        /** Some channel's programme ends every few minutes. The TV shouldn't wake up for each. */
        private const val MIN_DELAY_MS = 10 * 60_000L
        private const val MAX_DELAY_MS = 60 * 60_000L

        fun schedule(context: Context, atMs: Long?) {
            val delay = ((atMs ?: Long.MAX_VALUE) - System.currentTimeMillis()).coerceIn(MIN_DELAY_MS, MAX_DELAY_MS)
            context.getSystemService(JobScheduler::class.java)?.schedule(
                JobInfo.Builder(JOB_ID, ComponentName(context, HomeRowJob::class.java))
                    .setMinimumLatency(delay)
                    .setOverrideDeadline(delay + 60_000L)
                    .setPersisted(true) // survives reboots
                    .build()
            )
        }
    }
}

/** Gives the home screen the cards' pictures: the channels' logos on a dark 16:9 card. Read only. */
class CardPictures : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val context = checkNotNull(context)
        if (mode != "r") throw SecurityException("read only")
        // Only known names, so the address can't point at another file.
        val channel = StreamResolver.channels.firstOrNull { it.name == uri.lastPathSegment } ?: throw FileNotFoundException("$uri")
        val file = File(File(context.cacheDir, "cards").apply { mkdirs() }, "$VERSION ${channel.name}.png")
        if (!file.exists()) {
            val logo = runCatching { ChannelLogos.get(context, channel.name) }.getOrNull() ?: throw FileNotFoundException("no logo")
            val part = File.createTempFile("card", ".part", file.parentFile)
            part.writeBytes(TvChannelSync.fitLogo(logo, CARD_COLOR, margin = 72))
            part.renameTo(file)
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri) = "image/png"
    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0

    companion object {
        /** Home screens keep pictures by address: raise it when the cards change. */
        private const val VERSION = "1"
        private const val CARD_COLOR = 0xFF1E1E1E.toInt()

        fun uri(context: Context, channel: Channel): Uri = Uri.Builder().scheme("content")
            .authority("${context.packageName}.cards").appendPath(VERSION).appendPath(channel.name).build()
    }
}
