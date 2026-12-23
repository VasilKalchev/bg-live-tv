package io.github.vasilkalchev.bglivetv

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.KeyEvent
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.PlayerView
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * All channels in a grid. Only the focused tile plays (with sound). The others show snapshots:
 * a second, hidden player visits them one at a time, starting with the oldest snapshot, and
 * copies the first good frame it gets.
 *
 * OK opens the focused channel full screen (returned as [EXTRA_CHANNEL]), BACK goes back.
 */
@OptIn(UnstableApi::class)
class GridActivity : Activity() {

    private val channels by lazy { ChannelOrder.channels(this) }
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newFixedThreadPool(3)

    private inner class Slot(val player: ExoPlayer, val http: DefaultHttpDataSource.Factory) {
        var tile: Tile? = null
    }

    private var live: Slot? = null // plays the focused tile
    private var grabber: Slot? = null // takes snapshots of the others, one at a time

    private inner class Tile(val index: Int, val view: View) {
        val channel = channels[index]
        val video: PlayerView = view.findViewById(R.id.video)
        val image: ImageView = view.findViewById(R.id.snapshot)
        val status: TextView = view.findViewById(R.id.status)
        val programme: TextView = view.findViewById(R.id.programme)
        var slot: Slot? = null
        var assignId = 0
        var assignedAt = 0L
        var firstFrameAt = 0L // 0 until the current player shows a picture
        var snapshotAt = 0L
        var retryAt = 0L
        var error: String? = null
    }

    private val tiles = ArrayList<Tile>()
    private var focused = 0
    private var assignSeq = 0

    /** Resolved stream URLs by channel index, with the time they were fetched. */
    private val streams = ConcurrentHashMap<Int, Pair<Stream, Long>>()
    private var dai: DaiSession? = null

    private lateinit var nowNext: TextView // what the focused channel shows
    private lateinit var hint: TextView
    private var guide = Guide.EMPTY

    private val tick = object : Runnable {
        override fun run() {
            schedule()
            renderStatus()
            renderGuide()
            main.postDelayed(this, 500)
        }
    }

    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLanguage.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        focused = intent.getIntExtra(EXTRA_CHANNEL, 0).coerceIn(channels.indices)

        val root = FrameLayout(this).apply { setBackgroundColor(0xFF000000.toInt()) }
        // Google IMA wants a view for its ad UI (bTV); the grid never shows it.
        val adUi = FrameLayout(this)
        root.addView(adUi, FrameLayout.LayoutParams(1, 1))

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(12), dp(24), dp(16))
        }
        nowNext = TextView(this).apply {
            setTextColor(getColor(R.color.text))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(4), 0, dp(4), dp(2))
        }
        column.addView(nowNext)
        hint = TextView(this).apply {
            setText(R.string.grid_hint)
            setTextColor(getColor(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(4), 0, 0, dp(6))
        }
        column.addView(hint)
        val rows = (channels.size + COLUMNS - 1) / COLUMNS
        for (r in 0 until rows) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in 0 until COLUMNS) {
                val i = r * COLUMNS + c
                if (i >= channels.size) {
                    // Same margins as a tile so the last row's tiles keep the same width.
                    row.addView(Space(this), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                        .apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
                    continue
                }
                val view = layoutInflater.inflate(R.layout.grid_tile, row, false)
                val tile = Tile(i, view)
                view.findViewById<TextView>(R.id.label).text = "${i + 1}  ${channels[i].name}"
                view.setOnFocusChangeListener { _, has -> if (has) onFocus(i) }
                view.setOnClickListener { open(i) }
                showLogo(tile)
                tiles += tile
                row.addView(view)
            }
            column.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        root.addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.keepScreenOn = true
        setContentView(root)

        dai = DaiSession(this, adUi, { null }, {})
        tiles[focused].view.requestFocus()
        GuideStore.open(this) { loaded, _ ->
            guide = loaded
            if (!isDestroyed) renderGuide()
        }
    }

    override fun onStart() {
        super.onStart()
        live = createSlot()
        grabber = createSlot()
        main.post(tick)
    }

    override fun onStop() {
        super.onStop()
        main.removeCallbacksAndMessages(null)
        tiles.forEach { release(it, snapshot = true) }
        listOfNotNull(live, grabber).forEach { it.player.release() }
        live = null
        grabber = null
    }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdownNow()
        dai?.release()
        dai = null
    }

    // ---- Players ----

    private fun createSlot(): Slot {
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(StreamResolver.USER_AGENT)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(10_000)
        // The tiles are small: the lowest variant is enough and saves bandwidth and decoder time.
        // Channels with one playlist per quality have a separate address for it (lowQualityUrl).
        val trackSelector = DefaultTrackSelector(this).apply {
            setParameters(
                buildUponParameters()
                    .setForceLowestBitrate(true)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            )
        }
        // Short buffers: start fast and keep memory low with many players.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(4_000, 10_000, 1_000, 2_000)
            .build()
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(http))
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .build()
        val slot = Slot(player, http)
        player.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                val t = slot.tile ?: return
                t.firstFrameAt = SystemClock.elapsedRealtime()
                t.error = null
                // The snapshot player stays hidden behind the old snapshot (if there is one) until it is copied.
                if (slot === live || t.snapshotAt == 0L) t.image.visibility = View.GONE
            }

            override fun onPlayerError(error: PlaybackException) = onSlotError(slot, error)
        })
        return slot
    }

    private fun assign(tile: Tile, slot: Slot) {
        val now = SystemClock.elapsedRealtime()
        slot.tile = tile
        tile.slot = slot
        tile.assignId = ++assignSeq
        tile.assignedAt = now
        tile.firstFrameAt = 0
        slot.player.volume = if (slot === live) 1f else 0f
        tile.video.player = slot.player
        val id = tile.assignId
        resolve(tile.index) { result ->
            if (tile.assignId != id || tile.slot !== slot) return@resolve
            result.onSuccess { stream ->
                val referer = tile.channel.pageReferer
                slot.http.setDefaultRequestProperties(
                    mapOf("Referer" to referer, "Origin" to StreamResolver.originOf(referer))
                )
                slot.player.setMediaItem(mediaItem(stream.url))
                slot.player.prepare()
                slot.player.play()
            }.onFailure { fail(tile, it.message ?: "could not load") }
        }
    }

    /** Stops the tile's player and gives it back to the pool, keeping the last frame as a snapshot. */
    private fun release(tile: Tile, snapshot: Boolean) {
        val slot = tile.slot ?: return
        if (snapshot && tile.firstFrameAt > 0) {
            (tile.video.videoSurfaceView as? TextureView)?.takeIf { it.width > 0 }?.bitmap?.let {
                tile.image.setPadding(0, 0, 0, 0)
                tile.image.scaleType = ImageView.ScaleType.CENTER_CROP
                tile.image.setImageBitmap(it)
                tile.snapshotAt = SystemClock.elapsedRealtime()
            }
        }
        tile.image.visibility = View.VISIBLE
        slot.player.stop()
        slot.player.clearMediaItems()
        tile.video.player = null
        tile.slot = null
        tile.firstFrameAt = 0
        slot.tile = null
    }

    private fun fail(tile: Tile, message: String) {
        Log.w("GridActivity", "${tile.channel.name}: $message") // the tile only says it isn't loading
        release(tile, snapshot = true)
        tile.error = message
        tile.retryAt = SystemClock.elapsedRealtime() + RETRY_MS
        streams.remove(tile.index) // most errors are an expired token or session
    }

    private fun onSlotError(slot: Slot, error: PlaybackException) {
        val tile = slot.tile ?: return
        fail(tile, error.errorCodeName)
    }

    private fun schedule() {
        val now = SystemClock.elapsedRealtime()
        val liveSlot = live ?: return
        val grab = grabber ?: return
        // Give up on streams that never show a picture.
        tiles.filter { it.slot != null && it.firstFrameAt == 0L && now - it.assignedAt > LOAD_TIMEOUT_MS }
            .forEach { fail(it, "timed out") }

        // The focused tile plays. If the snapshot player happens to be on it, let it go first.
        val focusTile = tiles[focused]
        if (focusTile.slot !== liveSlot) {
            if (focusTile.slot === grab) release(focusTile, snapshot = true)
            liveSlot.tile?.let { release(it, snapshot = true) }
            assign(focusTile, liveSlot)
        }

        // Snapshot player: copy the frame once it has settled, then move on to the next tile.
        grab.tile?.let { t ->
            if (t.firstFrameAt > 0 && now - t.firstFrameAt >= SETTLE_MS) {
                release(t, snapshot = true)
                t.retryAt = now + SNAPSHOT_GAP_MS // don't come straight back to it
            }
        }
        if (grab.tile == null) {
            tiles.filter { it.slot == null && it.retryAt <= now }
                .minWithOrNull(compareBy<Tile> { it.snapshotAt }.thenBy { distance(it.index) })
                ?.let { assign(it, grab) }
        }
    }

    /** Grid distance from the focused tile, so tiles near it refresh first. */
    private fun distance(i: Int): Int {
        val dr = i / COLUMNS - focused / COLUMNS
        val dc = i % COLUMNS - focused % COLUMNS
        return dr * dr + dc * dc
    }

    private fun mediaItem(url: String) = MediaItem.Builder()
        .setUri(Uri.parse(url))
        .setMimeType(MimeTypes.APPLICATION_M3U8)
        .build()

    /** Fetches (or reuses) a channel's stream URL off the main thread. */
    private fun resolve(index: Int, done: (Result<Stream>) -> Unit) {
        val now = System.currentTimeMillis()
        streams[index]?.let { (stream, at) ->
            val fresh = if (stream.expiresAtMs > 0) stream.expiresAtMs - now > 10 * 60_000L else now - at < MAX_URL_AGE_MS
            if (fresh) return done(Result.success(stream))
        }
        val channel = channels[index]
        val session = dai
        io.execute {
            val result = runCatching {
                val config = channel.dai
                when {
                    config != null -> (session ?: error("closed")).newSession(config)
                    channel.lowQualityUrl != null -> Stream(channel.lowQualityUrl, 0L)
                    else -> StreamResolver.resolve(channel)
                }
            }
            result.onSuccess { streams[index] = it to System.currentTimeMillis() }
            main.post { if (!isDestroyed) done(result) }
        }
    }

    // ---- UI ----

    /** The channel's logo stands in for the picture until the tile has one. */
    private fun showLogo(tile: Tile) = ChannelLogos.load(this, tile.channel.name) {
        if (tile.snapshotAt > 0) return@load
        tile.image.setPadding(dp(20), dp(24), dp(20), dp(48)) // between the status and the texts
        tile.image.setImageBitmap(it)
    }

    private fun onFocus(index: Int) {
        focused = index
        schedule()
        renderGuide()
    }

    private fun open(index: Int) {
        setResult(RESULT_OK, Intent().putExtra(EXTRA_CHANNEL, index))
        finish()
    }

    private fun renderGuide() {
        val now = System.currentTimeMillis()
        for (t in tiles) t.programme.showText(guide.at(t.channel.name, now)?.title.orEmpty())
        val name = channels[focused].name
        val on = guide.at(name, now)
        val next = guide.next(name, now)
        nowNext.showText(
            when {
                on == null -> name
                next == null -> getString(R.string.tile_now, name, on.title, GuideTimes.clock(on.endMs))
                else -> getString(R.string.tile_now_next, name, on.title, GuideTimes.clock(on.endMs), next.title)
            }
        )
    }

    private fun TextView.showText(value: String) {
        if (text.toString() != value) text = value
    }

    private fun renderStatus() {
        val now = SystemClock.elapsedRealtime()
        for (t in tiles) {
            t.status.text = when {
                t.slot != null && t.slot === live && t.firstFrameAt > 0 -> getString(R.string.tile_live)
                t.slot != null && t.slot === live -> getString(R.string.tile_loading)
                t.slot != null && t.snapshotAt == 0L -> getString(R.string.tile_loading)
                t.slot == null && t.error != null -> getString(R.string.tile_error)
                t.snapshotAt > 0 -> ago(now - t.snapshotAt)
                else -> null // waiting for its turn: the logo is enough
            }
            t.status.visibility = if (t.status.text.isEmpty()) View.GONE else View.VISIBLE
            t.status.setTextColor(if (t.slot === live && t.firstFrameAt > 0) getColor(R.color.text_live) else getColor(R.color.text))
        }
    }

    private fun ago(ms: Long) = (ms / 1000).toInt().let {
        if (it < 60) getString(R.string.tile_seconds_ago, it) else getString(R.string.tile_minutes_ago, it / 60)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_GUIDE) {
            finish()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_CHANNEL = "channel"
        private const val COLUMNS = 5
        private const val SETTLE_MS = 700L // after the first frame, so the snapshot isn't a half-decoded picture
        private const val SNAPSHOT_GAP_MS = 5_000L
        private const val LOAD_TIMEOUT_MS = 25_000L
        private const val RETRY_MS = 20_000L
        private const val MAX_URL_AGE_MS = 30 * 60_000L
    }
}
