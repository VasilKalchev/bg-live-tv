package io.github.vasilkalchev.bglivetv

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaSession.QueueItem
import android.media.MediaDescription
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.ui.PlayerView
import com.google.ads.interactivemedia.v3.api.AdEvent
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(UnstableApi::class)
class MainActivity : Activity() {

    /** In the user's order; see [ChannelOrder]. */
    private var channels = StreamResolver.channels
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()

    private lateinit var playerView: PlayerView
    private lateinit var loading: ProgressBar
    private lateinit var loadingScreen: View
    private lateinit var logo: ImageView
    private lateinit var badge: TextView
    private lateinit var errorText: TextView
    private lateinit var statsView: TextView
    private lateinit var menu: LinearLayout
    private lateinit var menuPanel: View
    private lateinit var transport: View
    private lateinit var transportStatus: TextView
    private lateinit var transportProgress: ProgressBar
    private lateinit var transportStart: TextView
    private lateinit var transportHint: TextView
    private lateinit var help: View
    private lateinit var helpRemote: RemoteView
    private lateinit var guide: GuideView
    private lateinit var reminderCard: View
    private var reminder: Reminder? = null // on screen now
    private var reminderShownAt = 0L
    private var reminderOkDown = false

    private var stats: StatsTracker? = null
    private var statsVisible = false
    private var tokenExpiresAtMs = 0L
    private var lastError: String? = null // while the error message shows, for the stats overlay

    private var timeshiftEnabled = true
    private var bufferMinutes = DEFAULT_BUFFER_MINUTES
    private var speed = 1f
    private var subtitlesEnabled = false
    private var lastCueAtMs = 0L // elapsedRealtime of the last non-empty subtitle
    private var recorder: TimeshiftRecorder? = null

    private var player: ExoPlayer? = null
    private var mediaSession: MediaSession? = null
    private var nowTitle: String? = null // programme on air on the current channel, for the media session
    private val refreshProgramme = Runnable { refreshProgramme() }
    private var http: DefaultHttpDataSource.Factory? = null
    private var dai: DaiSession? = null
    private var adPlaying = false
    private var skipAds = true
    private var adBreakEndMs = C.TIME_UNSET // where the current ad break ends, in player position
    private var liveAdNoticeShown = false
    private var current = 0
    private var request = 0 // bumps on every channel load; stale results are dropped
    private var waitingForPicture = false // from a channel change until the first frame
    private var retries = 0
    private var prefetchedFor = 0 // the [request] whose neighbours were prefetched

    private var pendingSeekMs = C.TIME_UNSET
    private var okLongPress = false
    private val settingRows = ArrayList<SettingRow>()
    private lateinit var channelHeader: TextView // above the options of the channel that is playing
    private lateinit var subtitlesRow: SettingRow
    private lateinit var languageRow: SettingRow
    private var languageChanged = false

    private var transportFromKey = false // the viewer brought up the bottom bar, so DOWN opens the menu
    private var helpOpen = false
    private val helpDone = HashSet<HelpStep>()
    private var tvChannelsNotice: String? = null // waits until the help closes
    private val finishHelp = Runnable { closeHelp() }
    private val helpTimeout = Runnable { closeHelp(seen = helpDone.isNotEmpty() || helpRemote.anyUsed) }

    private val hideBadge = Runnable { badge.visibility = View.GONE }
    private val hideReminder = Runnable { closeReminder() }
    private val refreshToken = Runnable { reloadFresh() }
    private val retry = Runnable { reloadFresh() }
    private val hideTransport = Runnable { if (player?.playWhenReady != false) transport.visibility = View.GONE }
    private val applySeek = Runnable {
        val p = player
        if (p != null && pendingSeekMs != C.TIME_UNSET) p.seekTo(pendingSeekMs)
        pendingSeekMs = C.TIME_UNSET
    }
    private val updateStats = object : Runnable {
        override fun run() {
            val s = stats ?: return
            statsView.text = s.render(
                channels[current].name, recorder?.tokenExpiresAtMs ?: tokenExpiresAtMs, displayInfo(), statsExtra()
            )
            main.postDelayed(this, 1_000)
        }
    }
    private val tick = object : Runnable {
        override fun run() {
            checkSpeedAtLiveEdge()
            if (transport.visibility == View.VISIBLE) renderTransport()
            guide.tick()
            checkReminders()
            main.postDelayed(this, 500)
        }
    }

    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLanguage.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        // Publish our channels and guide to the TV's channel app (fails harmlessly without a TV database).
        TvChannelSync.syncInBackground(this, updateChannels = true) {
            main.post {
                checkHiddenTvChannels()
                refreshProgramme() // a new install has no guide until now
            }
        }
        GuideSyncJob.schedule(this)
        channels = ChannelOrder.channels(this)
        ChannelLogos.preload(this, channels.map { it.name })
        playerView = findViewById(R.id.player_view)
        loading = findViewById(R.id.loading)
        loadingScreen = findViewById(R.id.loading_screen)
        logo = findViewById(R.id.logo)
        badge = findViewById(R.id.channel_badge)
        errorText = findViewById(R.id.error_text)
        statsView = findViewById(R.id.stats)
        menu = findViewById(R.id.menu)
        menuPanel = findViewById(R.id.menu_panel)
        transport = findViewById(R.id.transport)
        transportStatus = findViewById(R.id.transport_status)
        transportProgress = findViewById(R.id.transport_progress)
        transportStart = findViewById(R.id.transport_start)
        transportHint = findViewById(R.id.transport_hint)
        help = findViewById(R.id.help)
        helpRemote = findViewById(R.id.help_remote)
        reminderCard = findViewById(R.id.reminder)
        guide = findViewById(R.id.guide)
        guide.onTune = { guide.close(); tune(it) }
        guide.onClose = {
            showBehindGuide(true)
            if (player?.playWhenReady == false) showTransport() // still paused
        }
        // LEFT and RIGHT change a setting while one is selected, so the shortcuts fade then.
        val shortcuts = findViewById<View>(R.id.menu_shortcuts)
        menu.viewTreeObserver.addOnGlobalFocusChangeListener { _, focused ->
            shortcuts.alpha = if (focused?.tag is SettingRow) 0.35f else 1f
        }
        findViewById<View>(R.id.menu_guide).setOnClickListener { openGuide() }
        findViewById<View>(R.id.menu_grid).setOnClickListener { openGrid() }
        val prefs = getPreferences(MODE_PRIVATE)
        // Remembered by name so reordering the list keeps the same channel.
        current = channels.indexOfFirst { it.name == prefs.getString(PREF_CHANNEL_NAME, null) }.takeIf { it >= 0 }
            ?: runCatching { OLD_ORDER.getOrNull(prefs.getInt(PREF_CHANNEL, 0)) }.getOrNull()
                ?.let { old -> channels.indexOfFirst { it.name == old } }?.takeIf { it >= 0 }
            ?: 0
        statsVisible = prefs.getBoolean(PREF_STATS, false)
        timeshiftEnabled = prefs.getBoolean(PREF_TIMESHIFT, true)
        bufferMinutes = prefs.getInt(PREF_BUFFER, DEFAULT_BUFFER_MINUTES)
        subtitlesEnabled = prefs.getBoolean(PREF_SUBTITLES, false)
        skipAds = prefs.getBoolean(PREF_SKIP_ADS, true)
        // Leftovers from a previous run that was killed before it could clean up.
        timeshiftRoot().deleteRecursively()
        buildMenu()
        // A recreated activity still has the intent it was opened with, but the viewer may have moved on.
        if (savedInstanceState == null) openHelpOnFirstRun(tuned = tuneFrom(intent))
        if (savedInstanceState?.getBoolean(STATE_LANGUAGE_CHANGED) == true) {
            menu.post {
                showMenu()
                languageRow.view.requestFocus()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_LANGUAGE_CHANGED, languageChanged)
    }

    /** Recreates the screen, which then opens the menu at the same place. */
    private fun changeLanguage(delta: Int) {
        val all = AppLanguage.values()
        val next = all[(AppLanguage.current(this).ordinal + delta + all.size) % all.size]
        AppLanguage.set(this, next)
        languageChanged = true
        recreate()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!tuneFrom(intent)) return
        guide.close()
        if (player != null) loadChannel(current, showBadge = true)
    }

    /** Handles the [ACTION_TUNE] intent (sent by Home Assistant): selects the channel named in the extra. */
    private fun tuneFrom(intent: Intent?): Boolean {
        if (intent?.action != ACTION_TUNE) return false
        val index = channels.indexOfFirst { it.name == intent.getStringExtra(EXTRA_CHANNEL) }
        if (index < 0) return false
        current = index
        return true
    }

    override fun onStart() {
        super.onStart()
        player = createPlayer().also { playerView.player = it }
        dai = DaiSession(this, findViewById(R.id.ad_ui), { player }, ::onAdEvent)
        createMediaSession()
        loadChannel(current, showBadge = true)
        applyStatsVisibility()
        main.post(tick)
    }

    override fun onStop() {
        super.onStop()
        request++
        main.removeCallbacksAndMessages(null)
        stopRecorder()
        dai?.release()
        dai = null
        mediaSession?.setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_NONE, 0, 0f).build())
        mediaSession?.release()
        mediaSession = null
        playerView.player = null
        player?.release()
        player = null
        stats = null
        pendingSeekMs = C.TIME_UNSET
        transport.visibility = View.GONE
        closeReminder()
    }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdownNow()
    }

    /** Switches to a channel picked in the menu, the guide or a reminder. */
    private fun tune(index: Int) {
        if (index != current) loadChannel(index, showBadge = true) else showBadge()
    }

    private fun openGuide() {
        hideMenu()
        closeHelp()
        showBehindGuide(false)
        guide.open(channels, current)
    }

    /** The video shows through the guide; the player's texts and the subtitles would only get in the way. */
    private fun showBehindGuide(show: Boolean) {
        val visibility = if (show) View.VISIBLE else View.INVISIBLE
        findViewById<View>(R.id.player_overlays).visibility = visibility
        playerView.subtitleView?.visibility = visibility
    }

    /** Shows the message for a programme with a reminder once it starts, or later if the app was closed. */
    private fun checkReminders() {
        if (reminder != null || helpOpen || menuPanel.visibility == View.VISIBLE) return // one thing at a time
        val now = System.currentTimeMillis()
        val due = Reminders.takeDue(this, now) ?: return
        val index = channels.indexOfFirst { it.name == due.channel }
        if (index < 0) return
        if (index == current && !guide.isOpen) return showMessage(getString(R.string.reminder_here, due.title))
        reminder = due
        reminderShownAt = SystemClock.elapsedRealtime()
        reminderOkDown = false
        findViewById<TextView>(R.id.reminder_when).text =
            if (now - due.startMs < 2 * 60_000L) getString(R.string.reminder_now, due.channel)
            else getString(R.string.reminder_since, due.channel, GuideTimes.clock(due.startMs))
        findViewById<TextView>(R.id.reminder_title).text = due.title
        findViewById<TextView>(R.id.reminder_keys).setText(R.string.reminder_keys)
        reminderCard.visibility = View.VISIBLE
        main.postDelayed(hideReminder, REMINDER_MS)
    }

    private fun closeReminder() {
        main.removeCallbacks(hideReminder)
        reminder = null
        reminderCard.visibility = View.GONE
    }

    /** OK and BACK belong to the reminder while it shows. */
    private fun reminderKey(event: KeyEvent): Boolean {
        val due = reminder ?: return false
        val down = event.action == KeyEvent.ACTION_DOWN
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (down) closeReminder()
            return true
        }
        if (!isConfirm(event.keyCode)) return false
        // A press that began before the message, or just as it appeared, was meant for something else.
        if (down && event.repeatCount == 0) {
            reminderOkDown = SystemClock.elapsedRealtime() - reminderShownAt > REMINDER_GRACE_MS
        } else if (!down && reminderOkDown) {
            closeReminder()
            guide.close()
            channels.indexOfFirst { it.name == due.channel }.takeIf { it >= 0 }?.let(::tune)
        }
        return true
    }

    private fun openGrid() {
        hideMenu()
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(this, GridActivity::class.java).putExtra(GridActivity.EXTRA_CHANNEL, current), REQ_GRID)
    }

    private fun openChannelOrder() {
        hideMenu()
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(this, ChannelOrderActivity::class.java), REQ_ORDER)
    }

    /** After the order changed: keep watching the same channel and renumber the menu. */
    private fun reloadChannelOrder() {
        val name = channels[current].name
        channels = ChannelOrder.channels(this)
        current = channels.indexOfFirst { it.name == name }.coerceAtLeast(0)
        menu.removeAllViews()
        settingRows.clear()
        buildMenu()
    }

    /**
     * TCL's channel app hides channels its source setup didn't see. [TvChannelSync] then hides all of
     * them, so the setup runs again when the user opens the source. Says so once per set of hidden channels.
     */
    private fun checkHiddenTvChannels() {
        if (!TvChannelSync.isTcl || isFinishing || isDestroyed) return
        io.execute {
            val hidden = TvChannelSync.hiddenChannels(this)
            val key = hidden.sorted().joinToString("|")
            val prefs = getPreferences(MODE_PRIVATE)
            if (hidden.isEmpty() || prefs.getString(PREF_HIDDEN_NOTICE, null) == key) return@execute
            prefs.edit().putString(PREF_HIDDEN_NOTICE, key).apply()
            main.post {
                tvChannelsNotice = getString(R.string.tv_channels_hidden)
                showTvChannelsNotice()
            }
        }
    }

    private fun showTvChannelsNotice() {
        if (helpOpen) return // one thing at a time
        tvChannelsNotice?.let { showMessage(it, 12_000) }
        tvChannelsNotice = null
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_ORDER) {
            if (resultCode == RESULT_OK) reloadChannelOrder()
            return
        }
        if (requestCode != REQ_GRID || resultCode != RESULT_OK || data == null) return
        val index = data.getIntExtra(GridActivity.EXTRA_CHANNEL, current).coerceIn(channels.indices)
        // This can arrive before or after onStart: before it, onStart loads [current].
        if (player == null) current = index
        else if (index != current) loadChannel(index, showBadge = true)
        else showBadge()
    }

    private fun createPlayer(): ExoPlayer {
        // The CDN rejects playlist and segment requests that don't come "from" tv.bnt.bg.
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(StreamResolver.USER_AGENT)
            .setDefaultRequestProperties(
                mapOf("Referer" to StreamResolver.REFERER, "Origin" to StreamResolver.ORIGIN)
            )
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(15_000)
            .also { http = it }
        // Local files for timeshift, HTTP for direct playback.
        val dataSource = DefaultDataSource.Factory(this, http)
        // Always take the best variant (BNT 1/3: 720p) instead of adapting down.
        val trackSelector = DefaultTrackSelector(this).apply {
            setParameters(
                buildUponParameters()
                    .setForceHighestSupportedBitrate(true)
                    // The captions in BNT's subtitled feed carry no language tag.
                    .setPreferredTextLanguage("bg")
                    .setSelectUndeterminedTextLanguage(true)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !subtitlesEnabled)
            )
        }
        val bandwidthMeter = DefaultBandwidthMeter.getSingletonInstance(this)
        return ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource))
            .setTrackSelector(trackSelector)
            .setBandwidthMeter(bandwidthMeter)
            .build()
            .apply {
                stats = StatsTracker(this, bandwidthMeter).also { addAnalyticsListener(it) }
                playWhenReady = true
                playbackParameters = PlaybackParameters(speed)
                addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) {
                        updateMediaSession()
                        loading.visibility = if (state == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
                        if (state == Player.STATE_READY) {
                            retries = 0
                            showError(null)
                            if (prefetchedFor != request) {
                                prefetchedFor = request
                                prefetchNeighbours()
                            }
                        }
                    }

                    override fun onRenderedFirstFrame() = hideLogo()

                    override fun onPositionDiscontinuity(
                        oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int,
                    ) = updateMediaSession()

                    override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) =
                        updateMediaSession()

                    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                        updateMediaSession()
                        showTransport()
                    }

                    override fun onPlayerError(error: PlaybackException) = handlePlayerError(this@apply, error)

                    override fun onMetadata(metadata: Metadata) {
                        dai?.onMetadata(metadata)
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        updateMediaSession()
                        dai?.onPlayingChanged(isPlaying)
                    }

                    override fun onCues(cueGroup: CueGroup) {
                        if (cueGroup.cues.isNotEmpty()) lastCueAtMs = SystemClock.elapsedRealtime()
                    }
                })
            }
    }

    private fun handlePlayerError(p: ExoPlayer, error: PlaybackException) {
        val fellBehind = error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW ||
            (recorder != null && error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
        if (fellBehind) {
            if (recorder != null) {
                // Paused or rewound past the start of the buffer: continue from the oldest point.
                p.seekTo(OLDEST_MARGIN_MS)
                showMessage(getString(R.string.not_saved))
            } else {
                p.seekToDefaultPosition()
                val channel = channels[current]
                // bTV has its own buffer, so the setting makes no difference there.
                val canHelp = !timeshiftEnabled && channel.dai == null
                showMessage(getString(if (canHelp) R.string.not_kept_timeshift_off else R.string.not_kept, channel.name))
            }
            p.prepare()
            return
        }
        if (recorder != null && retries < 3) {
            // The recording is still running: just reopen the local playlist.
            retries++
            main.postDelayed({ if (player === p) p.prepare() }, 2_000L * retries)
            return
        }
        // Usually an expired token: fetch a new one and try again.
        scheduleRetry(error)
    }

    // ---- Loading channels ----

    private fun loadChannel(index: Int, showBadge: Boolean) {
        current = index
        getPreferences(MODE_PRIVATE).edit().putString(PREF_CHANNEL_NAME, channels[index].name).apply()
        main.removeCallbacks(refreshToken)
        main.removeCallbacks(retry)
        main.removeCallbacks(applySeek)
        pendingSeekMs = C.TIME_UNSET
        if (showBadge) {
            showBadge()
            transportFromKey = false // DOWN changes the channel again
            showError(null) // it was about the previous channel
        }
        nowTitle = null
        updateMediaSession()
        refreshProgramme()
        player?.stop() // its recording is about to be deleted
        stopRecorder()
        stats?.reset()
        loading.visibility = View.VISIBLE
        val id = ++request
        val channel = channels[index]
        if (showBadge) showLogo(channel) // not when the same channel reloads
        val subs = subtitlesActive()
        lastCueAtMs = 0
        adPlaying = false
        adBreakEndMs = C.TIME_UNSET
        http?.setDefaultRequestProperties(
            mapOf("Referer" to channel.pageReferer, "Origin" to StreamResolver.originOf(channel.pageReferer))
        )
        val session = dai
        // The first resolve may use a prefetched URL; the recorder asks again only when that one
        // expired or stopped working, so later calls always fetch a new one.
        val first = AtomicBoolean(true)
        val resolve: () -> Stream = {
            val config = channel.dai
            if (config != null) {
                (session ?: error("player stopped")).newSession(config)
            } else if (first.getAndSet(false)) {
                StreamCache.resolve(channel, subs)
            } else {
                StreamCache.refresh(channel, subs)
            }
        }
        player?.let { p ->
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !subs).build()
        }
        // bTV's own stream keeps about 30 minutes, so it needs no local recording.
        if (timeshiftEnabled && channel.dai == null) {
            recorder = TimeshiftRecorder(
                channel.name, resolve, channel.pageReferer, File(timeshiftRoot(), id.toString()), bufferMinutes * 60_000L,
                onReady = { file -> main.post { if (id == request) playTimeshift(file) } },
                onStatus = { error -> main.post { if (id == request) showError(error) } },
            ).also { it.start() }
            return
        }
        io.execute {
            val result = runCatching { resolve() }
            main.post {
                if (id != request) return@post
                result.onSuccess { play(it) }
                    .onFailure { scheduleRetry(it) }
            }
        }
    }

    /**
     * Covers the previous channel's last picture with the new channel's logo until its first frame.
     * Without a logo only the spinner shows.
     */
    private fun showLogo(channel: Channel) {
        waitingForPicture = true
        loadingScreen.setBackgroundColor(0xFF000000.toInt())
        logo.visibility = View.GONE
        ChannelLogos.load(this, channel.name) {
            if (!waitingForPicture || channels[current].name != channel.name) return@load
            logo.setImageBitmap(it)
            logo.visibility = View.VISIBLE
        }
    }

    private fun hideLogo() {
        waitingForPicture = false
        loadingScreen.background = null
        logo.visibility = View.GONE
        startHelpTimeout()
    }

    /** Reloads the current channel with a new stream URL instead of a cached one. */
    private fun reloadFresh() {
        StreamCache.invalidate(channels[current])
        loadChannel(current, showBadge = false)
    }

    /** Resolves the channels before and after the current one, so switching to them starts sooner. */
    private fun prefetchNeighbours() {
        if (channels.size < 2) return
        val neighbours = listOf(1, -1).map { channels[(current + it + channels.size) % channels.size] }.distinct()
        StreamCache.prefetch(neighbours.map { it to subtitlesEnabled })
    }

    private fun stopRecorder() {
        recorder?.stop()
        recorder = null
    }

    private fun mediaItem(uri: Uri) = MediaItem.Builder()
        .setUri(uri)
        .setMimeType(MimeTypes.APPLICATION_M3U8)
        // Never speed up or slow down on its own to chase the live edge.
        .setLiveConfiguration(
            MediaItem.LiveConfiguration.Builder().setMinPlaybackSpeed(1f).setMaxPlaybackSpeed(1f).build()
        )
        .build()

    private fun playTimeshift(playlist: File) {
        val p = player ?: return
        retries = 0
        p.setMediaItem(mediaItem(Uri.fromFile(playlist)))
        p.prepare()
        p.play()
    }

    private fun play(stream: Stream) {
        val p = player ?: return
        tokenExpiresAtMs = stream.expiresAtMs
        // A prefetched variant playlist saves loading the master playlist first.
        val url = StreamCache.cachedVariant(stream)?.takeIf { it.standalone }?.url ?: stream.url
        p.setMediaItem(mediaItem(Uri.parse(url)))
        p.prepare()
        p.play()
        // Swap in a fresh token shortly before the current one expires.
        StreamCache.refreshDelayMs(channels[current], stream)?.let { main.postDelayed(refreshToken, it) }
    }

    private fun scheduleRetry(error: Throwable) {
        retries++
        showError(error)
        main.removeCallbacks(retry)
        main.postDelayed(retry, (retries * 3_000L).coerceAtMost(30_000L))
    }

    /**
     * Tells the viewer what they can do about [error], or hides the message when it is null.
     * The cause itself is in the log and the stats overlay.
     */
    private fun showError(error: Throwable?) {
        lastError = error?.let { (it as? PlaybackException)?.errorCodeName ?: "${it.javaClass.simpleName}: ${it.message}" }
        errorText.visibility = if (error == null) View.GONE else View.VISIBLE
        if (error == null) return
        Log.w(TAG, "${channels[current].name} failed", error)
        errorText.text = if (isOffline()) getString(R.string.error_offline)
        else getString(R.string.error_channel, channels[current].name)
    }

    private fun isOffline() = getSystemService(ConnectivityManager::class.java)?.activeNetwork == null

    private fun timeshiftRoot() = File(noBackupFilesDir, "timeshift")

    // ---- Pause, seek, speed ----

    private class LivePosition(val positionMs: Long, val liveMs: Long, val bufferedMs: Long) {
        val behindMs get() = (liveMs - positionMs).coerceAtLeast(0)
    }

    /** Where playback is relative to the stream's live point (the player's default position). */
    private fun livePosition(): LivePosition? {
        val p = player ?: return null
        val timeline = p.currentTimeline
        if (timeline.isEmpty) return null
        val window = timeline.getWindow(p.currentMediaItemIndex, Timeline.Window())
        if (window.durationMs == C.TIME_UNSET) return null
        return LivePosition(p.currentPosition, window.defaultPositionMs, p.bufferedPosition)
    }

    // ---- Media session ----

    /**
     * Publishes what's playing to the system, so media keys, Bluetooth remotes, the assistant and
     * "now playing" surfaces can show it and control it (play, pause, channel up and down).
     */
    private fun createMediaSession() {
        mediaSession = MediaSession(this, "BG live TV").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { player?.play() }
                override fun onPause() { player?.pause() }
                override fun onSkipToNext() = switchBy(1)
                override fun onSkipToPrevious() = switchBy(-1)
                override fun onFastForward() = seekBy(30_000)
                override fun onRewind() = seekBy(-30_000)
                override fun onStop() { player?.pause() }
                override fun onSeekTo(pos: Long) { player?.seekTo(pos) }
                override fun onSkipToQueueItem(id: Long) {
                    if (id in channels.indices) loadChannel(id.toInt(), showBadge = true)
                }
            })
            setQueue(channels.mapIndexed { i, c ->
                QueueItem(
                    MediaDescription.Builder()
                        .setMediaId(c.name)
                        .setTitle(c.name)
                        .setIconUri(EpgSources.meta[c.name]?.logoUrl?.let(Uri::parse))
                        .build(),
                    i.toLong(),
                )
            })
            setQueueTitle(getString(R.string.channels))
            isActive = true
        }
        updateMediaSession()
    }

    /** Looks up the programme on air now (off the main thread), shows it, and refreshes at its end. */
    private fun refreshProgramme() {
        main.removeCallbacks(refreshProgramme)
        val name = channels.getOrNull(current)?.name ?: return
        io.execute {
            val now = GuideStore.get(this).at(name, System.currentTimeMillis())
            main.post {
                if (mediaSession == null || channels.getOrNull(current)?.name != name) return@post
                nowTitle = now?.title
                updateMediaSession()
                val wait = now?.endMs?.let { it - System.currentTimeMillis() + 1_000 } ?: 10 * 60_000L
                main.postDelayed(refreshProgramme, wait.coerceIn(30_000L, 60 * 60_000L))
            }
        }
    }

    private fun updateMediaSession() {
        val session = mediaSession ?: return
        val p = player
        val channel = channels.getOrNull(current) ?: return
        val subtitle = nowTitle ?: getString(R.string.media_live, current + 1)
        val logo = EpgSources.meta[channel.name]?.logoUrl
        // No duration: it is a live stream.
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_MEDIA_ID, channel.name)
                .putString(MediaMetadata.METADATA_KEY_TITLE, channel.name)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, subtitle)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, channel.name)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, subtitle)
                .apply {
                    if (logo != null) {
                        putString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI, logo)
                        putString(MediaMetadata.METADATA_KEY_ART_URI, logo)
                        putString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI, logo)
                    }
                }
                .build()
        )
        val state = when {
            p == null -> PlaybackState.STATE_NONE
            p.playbackState == Player.STATE_BUFFERING -> PlaybackState.STATE_BUFFERING
            p.playWhenReady && p.playbackState == Player.STATE_READY -> PlaybackState.STATE_PLAYING
            p.playbackState == Player.STATE_READY -> PlaybackState.STATE_PAUSED
            else -> PlaybackState.STATE_BUFFERING
        }
        val actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
            PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND or PlaybackState.ACTION_STOP or
            PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(actions)
                .setState(
                    state, p?.currentPosition ?: PlaybackState.PLAYBACK_POSITION_UNKNOWN,
                    if (state == PlaybackState.STATE_PLAYING) speed else 0f,
                )
                .build()
        )
    }

    private fun togglePause() {
        val p = player ?: return
        transportFromKey = true
        p.playWhenReady = !p.playWhenReady
    }

    private fun seekBy(deltaMs: Long) {
        val pos = livePosition() ?: return
        val base = if (pendingSeekMs != C.TIME_UNSET) pendingSeekMs else pos.positionMs
        pendingSeekMs = (base + deltaMs).coerceIn(0, pos.liveMs)
        main.removeCallbacks(applySeek)
        main.postDelayed(applySeek, 700)
        transportFromKey = true
        showTransport()
    }

    private fun goLive() {
        val p = player ?: return
        main.removeCallbacks(applySeek)
        pendingSeekMs = C.TIME_UNSET
        p.seekToDefaultPosition()
        p.play()
        transportFromKey = true
        showTransport()
    }

    private fun setSpeed(value: Float) {
        speed = (value * 20).roundToInt() / 20f // 0.05 steps
        speed = speed.coerceIn(MIN_SPEED, MAX_SPEED)
        player?.playbackParameters = PlaybackParameters(speed)
        settingRows.forEach { it.refresh() }
        if (transport.visibility == View.VISIBLE) renderTransport()
    }

    /** Faster than live can't continue once it catches up with the live point. */
    private fun checkSpeedAtLiveEdge() {
        if (speed <= 1f || player?.isPlaying != true || pendingSeekMs != C.TIME_UNSET) return
        val pos = livePosition() ?: return
        if (pos.behindMs < 1_000) {
            setSpeed(1f)
            showMessage(getString(R.string.caught_up))
        }
    }

    private fun showTransport() {
        if (menuPanel.visibility == View.VISIBLE) return // it would run under the menu
        transport.visibility = View.VISIBLE
        renderTransport()
        main.removeCallbacks(hideTransport)
        main.postDelayed(hideTransport, 4_000)
    }

    private fun renderTransport() {
        val p = player ?: return
        val pos = livePosition()
        val seeking = pendingSeekMs != C.TIME_UNSET
        val icon = when {
            seeking && pendingSeekMs < (pos?.positionMs ?: 0) -> R.drawable.ic_rewind
            seeking -> R.drawable.ic_forward
            !p.playWhenReady -> R.drawable.ic_pause
            else -> R.drawable.ic_play
        }
        transportStatus.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
        val sb = StringBuilder()
        if (pos == null) {
            sb.append(getString(R.string.loading))
        } else {
            val shownPos = if (seeking) pendingSeekMs else pos.positionMs
            val behind = (pos.liveMs - shownPos).coerceAtLeast(0)
            sb.append(if (behind < 3_000) getString(R.string.live) else getString(R.string.behind_live, clock(behind)))
            val range = pos.liveMs.coerceAtLeast(1)
            // Full at the live point, also when nothing is saved yet.
            transportProgress.progress = if (behind < 3_000) 1000 else (shownPos * 1000 / range).toInt().coerceIn(0, 1000)
            transportProgress.secondaryProgress = (pos.bufferedMs * 1000 / range).toInt().coerceIn(0, 1000)
            transportStart.text = if (pos.liveMs < 1_000) "" else "−" + clock(pos.liveMs)
        }
        fun status(text: String) = sb.append("  ·  ").append(text)
        if (!p.playWhenReady && !seeking) status(getString(R.string.status_paused))
        if (speed != 1f) status(getString(R.string.status_speed, speed))
        // bTV has its own buffer, so the setting makes no difference there.
        if (!timeshiftEnabled && channels[current].dai == null) status(getString(R.string.status_timeshift_off))
        if (subtitlesActive()) status(getString(R.string.status_subtitles))
        if (adPlaying) status(getString(R.string.status_ad))
        transportStatus.text = sb
        transportHint.setText(
            if (p.playWhenReady) {
                if (transportFromKey) R.string.transport_hint_menu else R.string.transport_hint_hold
            } else {
                if (transportFromKey) R.string.transport_hint_menu_paused else R.string.transport_hint_hold_paused
            }
        )
        if (!p.playWhenReady) main.removeCallbacks(hideTransport)
    }

    // ---- Menu: channels and settings ----

    private inner class SettingRow(
        label: String,
        private val value: () -> String,
        val adjust: (Int) -> Unit,
        val press: () -> Unit,
    ) {
        private val valueView = TextView(this@MainActivity).apply {
            setTextColor(getColor(R.color.text))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        }
        val view = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setBackgroundResource(R.drawable.channel_item_bg)
            isFocusable = true
            isFocusableInTouchMode = true
            tag = this@SettingRow
            addView(TextView(this@MainActivity).apply {
                text = label
                setTextColor(getColor(R.color.text))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(arrow("‹  "))
            addView(valueView)
            addView(arrow("  ›"))
            setOnClickListener { press(); refresh() }
        }

        private fun arrow(text: String) = TextView(this@MainActivity).apply {
            this.text = text
            setTextColor(getColor(R.color.text))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        fun refresh() {
            valueView.text = value()
        }
    }

    private fun buildMenu() {
        menu.addView(header(getString(R.string.channels)))
        val pad = dp(12)
        channels.forEachIndexed { i, ch ->
            menu.addView(menuRow("${ChannelOrder.paddedNumber(i)}   ${ch.name}") {
                hideMenu()
                tune(i)
            })
        }
        menu.addView(menuRow(getString(R.string.arrange_channels), icon = R.drawable.ic_reorder) { openChannelOrder() })
        // Options of the channel that is playing, hidden for channels without any.
        channelHeader = header("")
        subtitlesRow = SettingRow(getString(R.string.setting_subtitles), { onOff(subtitlesEnabled) },
            adjust = { toggleSubtitles() }, press = { toggleSubtitles() })
        menu.addView(channelHeader)
        menu.addView(subtitlesRow.view)
        menu.addView(header(getString(R.string.settings)))
        settingRows += SettingRow(getString(R.string.setting_timeshift), { onOff(timeshiftEnabled) },
            adjust = { toggleTimeshift() }, press = { toggleTimeshift() })
        settingRows += SettingRow(getString(R.string.setting_buffer), ::bufferLabel,
            adjust = { changeBuffer(it) }, press = { changeBuffer(1) })
        settingRows += SettingRow(getString(R.string.setting_skip_ads), { onOff(skipAds) },
            adjust = { toggleSkipAds() }, press = { toggleSkipAds() })
        settingRows += SettingRow(getString(R.string.setting_speed), { getString(R.string.status_speed, speed) },
            adjust = { setSpeed(speed + it * 0.05f) }, press = { setSpeed(1f) })
        settingRows += SettingRow(getString(R.string.setting_stats), { onOff(statsVisible) },
            adjust = { toggleStats() }, press = { toggleStats() })
        languageRow = SettingRow(getString(R.string.setting_language), { AppLanguage.current(this).label },
            adjust = { changeLanguage(it) }, press = { changeLanguage(1) })
        settingRows += languageRow
        settingRows.forEach { it.refresh(); menu.addView(it.view) }
        menu.addView(menuRow(getString(R.string.menu_help), sizeSp = 18f) { hideMenu(); openHelp() })
        menu.addView(TextView(this).apply {
            setText(R.string.menu_hint)
            setTextColor(getColor(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(pad, pad, pad, dp(4))
        })
    }

    private fun menuRow(label: String, sizeSp: Float = 20f, icon: Int = 0, onClick: () -> Unit) = TextView(this).apply {
        text = label
        setTextColor(getColor(R.color.text))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        gravity = Gravity.CENTER_VERTICAL
        compoundDrawablePadding = dp(12)
        setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
        setBackgroundResource(R.drawable.channel_item_bg)
        isFocusable = true
        isFocusableInTouchMode = true
        setOnClickListener { onClick() }
    }

    private fun header(text: String) = TextView(this).apply {
        this.text = text.uppercase(Locale.ROOT)
        setTextColor(getColor(R.color.text_secondary))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        letterSpacing = 0.1f
        setPadding(dp(12), dp(12), dp(12), dp(4))
    }

    private fun bufferLabel(): String {
        // ~2.7 Mbps measured on the 720p channels; use the live figure once recording.
        val bps = recorder?.lastSegmentBitrate?.takeIf { it > 0 } ?: 2_700_000L
        val gb = bufferMinutes * 60.0 * bps / 8 / 1e9
        val free = timeshiftRoot().let { it.mkdirs(); it.usableSpace } / 1e9
        return if (gb > free - 0.3) getString(R.string.buffer_size_low, bufferMinutes, gb, free)
        else getString(R.string.buffer_size, bufferMinutes, gb)
    }

    private fun onOff(on: Boolean) = getString(if (on) R.string.on else R.string.off)

    private fun toggleTimeshift() {
        timeshiftEnabled = !timeshiftEnabled
        getPreferences(MODE_PRIVATE).edit().putBoolean(PREF_TIMESHIFT, timeshiftEnabled).apply()
        loadChannel(current, showBadge = false)
    }

    /** BNT only has a subtitled feed for some channels (BNT 1). */
    private fun subtitlesActive() = subtitlesEnabled && channels[current].subtitledPlayerId != null

    private fun toggleSubtitles() {
        subtitlesEnabled = !subtitlesEnabled
        getPreferences(MODE_PRIVATE).edit().putBoolean(PREF_SUBTITLES, subtitlesEnabled).apply()
        subtitlesRow.refresh()
        loadChannel(current, showBadge = false) // the subtitles are in a separate feed
    }

    private fun toggleSkipAds() {
        skipAds = !skipAds
        getPreferences(MODE_PRIVATE).edit().putBoolean(PREF_SKIP_ADS, skipAds).apply()
    }

    /**
     * bTV's ads are stitched into the stream, so there is no skip button: when watching behind
     * live, jump to where the break ends instead. At the live point the ad is airing right now.
     */
    private fun onAdEvent(ev: AdEvent) {
        when (ev.type) {
            AdEvent.AdEventType.AD_BREAK_STARTED -> {
                adPlaying = true
                adBreakEndMs = C.TIME_UNSET
            }
            AdEvent.AdEventType.AD_BREAK_ENDED -> {
                adPlaying = false
                adBreakEndMs = C.TIME_UNSET
            }
            AdEvent.AdEventType.STARTED -> {
                adPlaying = true
                val ad = ev.ad
                val p = player
                if (skipAds && ad != null && p != null) {
                    val pod = ad.adPodInfo
                    val pos = p.currentPosition
                    // The whole break if its length is known, otherwise this ad.
                    val endMs = if (pod.adPosition == 1 && pod.maxDuration > 0) {
                        pos + (pod.maxDuration * 1000).toLong()
                    } else {
                        pos + (ad.duration * 1000).toLong()
                    }
                    adBreakEndMs = maxOf(adBreakEndMs.takeIf { it != C.TIME_UNSET } ?: 0L, endMs)
                    skipAdBreak()
                }
            }
            else -> {}
        }
        if (transport.visibility == View.VISIBLE) renderTransport()
    }

    private fun skipAdBreak() {
        val p = player ?: return
        val pos = livePosition() ?: return
        val target = adBreakEndMs + 500
        if (target <= pos.liveMs - 1_000) {
            p.seekTo(target)
            adPlaying = false
            showMessage(getString(R.string.ads_skipped, clock(target - pos.positionMs)))
        } else if (target - pos.positionMs > 3_000 && !liveAdNoticeShown) {
            // Not enough video after the ads yet: they are airing now.
            liveAdNoticeShown = true
            showMessage(getString(R.string.ads_live))
        }
    }

    private fun changeBuffer(direction: Int) {
        val i = BUFFER_OPTIONS.indexOfFirst { it >= bufferMinutes }.let { if (it < 0) BUFFER_OPTIONS.size - 1 else it }
        bufferMinutes = BUFFER_OPTIONS[(i + direction).coerceIn(BUFFER_OPTIONS.indices)]
        getPreferences(MODE_PRIVATE).edit().putInt(PREF_BUFFER, bufferMinutes).apply()
        recorder?.maxDurationMs = bufferMinutes * 60_000L
    }

    private fun showMenu() {
        settingRows.forEach { it.refresh() }
        val channel = channels[current]
        val options = if (channel.subtitledPlayerId != null) View.VISIBLE else View.GONE
        channelHeader.text = channel.name.uppercase(Locale.ROOT)
        channelHeader.visibility = options
        subtitlesRow.view.visibility = options
        subtitlesRow.refresh()
        // Marks the channel that is playing, for when the focus moves away from it.
        channels.indices.forEach {
            (menu.getChildAt(1 + it) as TextView)
                .setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, if (it == current) R.drawable.ic_play else 0, 0)
        }
        menuPanel.visibility = View.VISIBLE
        transport.visibility = View.GONE // it would run under the menu
        helpStep(HelpStep.MENU)
        menu.getChildAt(1 + current).requestFocus() // after the "Channels" header
    }

    private fun hideMenu() {
        if (menuPanel.visibility != View.VISIBLE) return
        menuPanel.visibility = View.GONE
        if (player?.playWhenReady == false) showTransport() // still paused
    }

    // ---- Remote control help ----

    /** What the viewer has to have done for the help to close by itself. */
    private enum class HelpStep { CHANNEL, PAUSE, MENU }

    /**
     * Shows the help on the first runs of a new install, until the viewer closes it or uses a button.
     * Not when something else opened the app on a channel ([tuned]): nobody may be holding the remote.
     */
    private fun openHelpOnFirstRun(tuned: Boolean) {
        val prefs = getPreferences(MODE_PRIVATE)
        val knowsApp = prefs.contains(PREF_CHANNEL_NAME) || prefs.contains(PREF_CHANNEL)
        val runs = prefs.getInt(PREF_HELP_RUNS, if (knowsApp) HELP_MAX_RUNS else 0)
        if (tuned && runs == 0) {
            // Remember that it is still due: playing saves a channel, which looks like an old install.
            prefs.edit().putInt(PREF_HELP_RUNS, 0).apply()
        }
        if (tuned || runs >= HELP_MAX_RUNS) return
        prefs.edit().putInt(PREF_HELP_RUNS, runs + 1).apply()
        openHelp()
    }

    private fun openHelp() {
        helpOpen = true
        helpDone.clear()
        helpRemote.reset()
        main.removeCallbacks(finishHelp)
        applyStatsVisibility() // same corner
        placeError()
        help.animate().cancel()
        help.alpha = 0f
        help.visibility = View.VISIBLE
        help.animate().alpha(1f).setDuration(HELP_FADE_MS).withEndAction(null)
        if (player != null && !waitingForPicture) startHelpTimeout()
    }

    /** [seen] is false when it timed out without a button press: then the next run shows it again. */
    private fun closeHelp(seen: Boolean = true) {
        if (!helpOpen) return
        helpOpen = false
        main.removeCallbacks(finishHelp)
        main.removeCallbacks(helpTimeout)
        if (seen) getPreferences(MODE_PRIVATE).edit().putInt(PREF_HELP_RUNS, HELP_MAX_RUNS).apply()
        help.animate().alpha(0f).setDuration(HELP_FADE_MS).withEndAction {
            help.visibility = View.GONE
            applyStatsVisibility()
            placeError()
        }
        showTvChannelsNotice()
    }

    /** Errors show at the top center, or between the channel's name and the help while that is open. */
    private fun placeError() {
        errorText.layoutParams = (errorText.layoutParams as FrameLayout.LayoutParams).apply {
            gravity = Gravity.TOP or if (helpOpen) Gravity.START else Gravity.CENTER_HORIZONTAL
            topMargin = dp(if (helpOpen) 140 else 32)
            marginStart = dp(32)
            marginEnd = if (helpOpen) dp(32) + help.layoutParams.width + dp(16) else dp(32)
        }
    }

    /** Counts from the last channel's first picture, so a slow start doesn't use up the time. */
    private fun startHelpTimeout() {
        main.removeCallbacks(helpTimeout)
        if (helpOpen) main.postDelayed(helpTimeout, HELP_TIMEOUT_MS)
    }

    private fun helpStep(step: HelpStep) {
        if (!helpOpen) return
        helpDone += step
        if (helpDone.size == HelpStep.values().size) {
            main.removeCallbacks(finishHelp)
            main.postDelayed(finishHelp, 1_200) // long enough to see the last button light up
        }
    }

    /** Marks a button the viewer pressed in the player. */
    private fun helpButton(button: RemoteView.Button, step: HelpStep? = null) {
        if (!helpOpen) return
        helpRemote.markUsed(button)
        step?.let(::helpStep)
    }

    // ---- Keys ----

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        val down = event.action == KeyEvent.ACTION_DOWN
        val menuOpen = menuPanel.visibility == View.VISIBLE

        if (reminderKey(event)) return true
        if (guide.isOpen) {
            if (guide.onKey(event)) return true
            // Numbers and MENU lead back to the player.
            if (down && (code == KeyEvent.KEYCODE_MENU || code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9)) guide.close()
        }

        // OK: short press pauses, long press opens the menu.
        if (isConfirm(code) && okLongPress) {
            if (event.action == KeyEvent.ACTION_UP) okLongPress = false
            return true // rest of the press that opened the menu
        }
        if (isConfirm(code) && !menuOpen) {
            if (down && event.repeatCount > 0 &&
                (event.isLongPress || event.eventTime - event.downTime >= LONG_PRESS_MS)
            ) {
                okLongPress = true
                helpButton(RemoteView.Button.OK)
                showMenu()
            } else if (event.action == KeyEvent.ACTION_UP) {
                helpButton(RemoteView.Button.OK, HelpStep.PAUSE)
                togglePause()
            }
            return true
        }

        if (!down) return super.dispatchKeyEvent(event)
        when (code) {
            KeyEvent.KEYCODE_BACK -> when {
                menuOpen -> { hideMenu(); return true }
                helpOpen -> { closeHelp(); return true }
            }
            KeyEvent.KEYCODE_CHANNEL_UP -> { switchBy(1); return true }
            KeyEvent.KEYCODE_CHANNEL_DOWN -> { switchBy(-1); return true }
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> { digit(code - KeyEvent.KEYCODE_0); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { togglePause(); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { player?.play(); return true }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { player?.pause(); return true }
            KeyEvent.KEYCODE_MEDIA_REWIND -> { seekBy(-30_000); return true }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { seekBy(30_000); return true }
            KeyEvent.KEYCODE_MEDIA_NEXT -> { goLive(); return true }
            KeyEvent.KEYCODE_INFO -> { toggleStats(); return true }
            KeyEvent.KEYCODE_GUIDE -> { openGuide(); return true }
            KeyEvent.KEYCODE_CAPTIONS -> {
                if (channels[current].subtitledPlayerId != null) {
                    toggleSubtitles()
                    showMessage(getString(if (subtitlesEnabled) R.string.subtitles_on else R.string.subtitles_off))
                }
                return true
            }
            KeyEvent.KEYCODE_MENU -> {
                if (menuOpen) hideMenu() else showMenu()
                return true
            }
        }
        if (menuOpen) {
            if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                val row = currentFocus?.tag as? SettingRow
                if (row != null) {
                    row.adjust(if (code == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1)
                    row.refresh()
                } else if (event.repeatCount == 0) { // not when seeking was still held as the menu opened
                    if (code == KeyEvent.KEYCODE_DPAD_LEFT) openGuide() else openGrid()
                }
                return true
            }
            return super.dispatchKeyEvent(event)
        }
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> {
                helpButton(RemoteView.Button.UP, HelpStep.CHANNEL)
                switchBy(1)
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                // The bottom bar says so. A way into the menu that needs no long press.
                if (transport.visibility == View.VISIBLE && transportFromKey) {
                    showMenu()
                } else {
                    helpButton(RemoteView.Button.DOWN, HelpStep.CHANNEL)
                    switchBy(-1)
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                helpButton(RemoteView.Button.LEFT)
                seekBy(-seekStep(event))
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                helpButton(RemoteView.Button.RIGHT)
                seekBy(seekStep(event))
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /** 10 s per press; holding the key moves faster the longer it is held. */
    private fun seekStep(event: KeyEvent): Long =
        if (event.repeatCount == 0) 10_000L else (5_000L + event.repeatCount * 500L).coerceAtMost(60_000L)

    private fun isConfirm(code: Int) = code == KeyEvent.KEYCODE_DPAD_CENTER ||
        code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER

    private var typedNumber = 0
    private val commitTyped = Runnable { commitNumber() }

    /** Number keys: "1" waits briefly for a second digit when channel 10+ exists, like a TV. */
    private fun digit(d: Int) {
        main.removeCallbacks(commitTyped)
        typedNumber = typedNumber * 10 + d
        if (typedNumber == 0) return
        if (typedNumber * 10 > channels.size) {
            commitNumber()
        } else {
            showBadgeText("$typedNumber-")
            main.postDelayed(commitTyped, 1500)
        }
    }

    private fun commitNumber() {
        main.removeCallbacks(commitTyped)
        val n = typedNumber
        typedNumber = 0
        if (n in 1..channels.size) { hideMenu(); loadChannel(n - 1, showBadge = true) }
        else showMessage(getString(R.string.no_channel, n))
    }

    private fun switchBy(delta: Int) {
        loadChannel((current + delta + channels.size) % channels.size, showBadge = true)
    }

    private fun showBadge() {
        val text = SpannableStringBuilder("${current + 1}  ${channels[current].name}")
        val start = text.length
        if (subtitlesActive()) text.append("\n").append(getString(R.string.badge_subtitles))
        text.append("\n").append(getString(R.string.badge_menu))
        text.setSpan(RelativeSizeSpan(0.5f), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        showBadgeText(text)
    }

    private fun showMessage(message: String, durationMs: Long = 5_000) {
        val text = SpannableStringBuilder(message)
        text.setSpan(RelativeSizeSpan(0.65f), 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        showBadgeText(text, durationMs)
    }

    private fun showBadgeText(text: CharSequence, durationMs: Long = 3_000) {
        badge.text = text
        badge.visibility = View.VISIBLE
        main.removeCallbacks(hideBadge)
        main.postDelayed(hideBadge, durationMs)
    }

    // ---- Stats overlay ----

    private fun toggleStats() {
        statsVisible = !statsVisible
        getPreferences(MODE_PRIVATE).edit().putBoolean(PREF_STATS, statsVisible).apply()
        applyStatsVisibility()
        settingRows.forEach { it.refresh() }
    }

    private fun applyStatsVisibility() {
        main.removeCallbacks(updateStats)
        val show = statsVisible && !helpOpen
        statsView.visibility = if (show) View.VISIBLE else View.GONE
        if (show) updateStats.run()
    }

    /** The stats overlay is for debugging and stays in English. */
    private fun statsExtra(): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        lastError?.let { out += "Error" to it.take(60) }
        livePosition()?.let { out += "Position" to (if (it.behindMs < 3_000) "live" else "−" + clock(it.behindMs)) }
        if (subtitlesActive()) {
            val ago = (SystemClock.elapsedRealtime() - lastCueAtMs) / 1000
            val text = player?.currentTracks?.groups?.filter { it.type == C.TRACK_TYPE_TEXT }.orEmpty()
            val track = when {
                text.isEmpty() -> "no caption track"
                text.any { it.isSelected } -> "caption track on"
                else -> "caption track not selected"
            }
            val cue = if (lastCueAtMs == 0L) "no captions yet" else "last caption ${ago}s ago"
            out += "Subtitles" to "$track, $cue"
        }
        val r = recorder
        if (r == null) {
            val window = livePosition()?.liveMs
            out += "Timeshift" to if (timeshiftEnabled && channels[current].dai != null && window != null) {
                "bTV's own buffer, ${clock(window)}"
            } else {
                "off"
            }
            if (channels[current].dai != null) {
                out += "Ads" to (if (adPlaying) "ad break now" else "-") + (if (skipAds) ", skipping on" else ", skipping off")
            }
        } else {
            out += "Timeshift" to String.format(
                Locale.US, "%s of %d min saved, %d MB", clock(r.bufferedMs), bufferMinutes, r.bufferedBytes / 1_000_000
            )
            out += "Recording" to String.format(
                Locale.US, "%s, seg %.2f Mbps, dl %.0f Mbps", r.variant, r.lastSegmentBitrate / 1e6, r.lastDownloadBps / 1e6
            )
        }
        return out
    }

    @Suppress("DEPRECATION")
    private fun displayInfo(): String {
        val mode = windowManager.defaultDisplay.mode
        return String.format(
            Locale.US, "%dx%d @ %.0f Hz", mode.physicalWidth, mode.physicalHeight, mode.refreshRate
        )
    }

    private fun clock(ms: Long): String {
        val s = abs(ms) / 1000
        return if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
        else String.format(Locale.US, "%d:%02d", s / 60, s % 60)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val ACTION_TUNE = "io.github.vasilkalchev.bglivetv.TUNE"
        const val EXTRA_CHANNEL = "channel"

        /** Opens the app on [channel], for the link in the TV's channel app. */
        fun tuneIntent(context: Context, channel: String): Intent =
            Intent(ACTION_TUNE).setClass(context, MainActivity::class.java).putExtra(EXTRA_CHANNEL, channel)

        private const val TAG = "MainActivity"
        private const val STATE_LANGUAGE_CHANGED = "language_changed"
        private const val REQ_GRID = 1
        private const val REQ_ORDER = 2
        private const val PREF_HIDDEN_NOTICE = "hidden_tv_channels_notice"
        private const val PREF_CHANNEL = "channel" // index, used before v1.7
        private const val PREF_CHANNEL_NAME = "channel_name"
        private val OLD_ORDER = listOf("BNT 1", "BNT 2", "BNT 3", "BNT 4", "Nova", "bTV")
        private const val PREF_STATS = "stats"
        private const val PREF_TIMESHIFT = "timeshift"
        private const val PREF_BUFFER = "buffer_minutes"
        private const val PREF_SUBTITLES = "subtitles"

        /** The Subtitles option, for the TV input. The file name is the one [getPreferences] uses. */
        fun subtitlesSetting(context: Context): Boolean =
            context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE).getBoolean(PREF_SUBTITLES, false)
        private const val PREF_HELP_RUNS = "help_runs"
        private const val HELP_MAX_RUNS = 3
        private const val HELP_TIMEOUT_MS = 40_000L
        private const val HELP_FADE_MS = 200L
        private const val REMINDER_MS = 60_000L
        private const val REMINDER_GRACE_MS = 800L
        private const val PREF_SKIP_ADS = "skip_ads"
        private const val DEFAULT_BUFFER_MINUTES = 30
        private val BUFFER_OPTIONS = listOf(5, 10, 15, 20, 30, 45, 60, 90, 120, 180)
        private const val MIN_SPEED = 0.25f
        private const val MAX_SPEED = 2f
        private const val LONG_PRESS_MS = 400L
        private const val OLDEST_MARGIN_MS = 15_000L
    }
}
