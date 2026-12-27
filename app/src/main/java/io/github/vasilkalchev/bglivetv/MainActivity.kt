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
import android.view.WindowManager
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
    private lateinit var bar: PlayerBar
    private lateinit var panel: SidePanel
    private lateinit var snapshots: Snapshots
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

    private var timeshiftEnabled = false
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
    private val freshPass = FreshPass()
    private val adWatcher by lazy { AdWatcher(this, { player }, ::onAdCheck) }
    private var adPlaying = false
    private var skipAds = true
    private var liveAdNoticeShown = false
    private var current = 0
    private var request = 0 // bumps on every channel load; stale results are dropped
    private var waitingForPicture = false // from a channel change until the first frame
    private var retries = 0
    private var prefetchedFor = 0 // the [request] whose neighbours were prefetched

    private var pendingSeekMs = C.TIME_UNSET
    private var leftLive = false // the viewer paused or rewound, and didn't go back to live
    private var okOpenedControls = false // until that press ends
    /** The button of the controls that opened the panel or the guide, to go back to. */
    private var openedFrom: Int? = null
    private var orderChanged = false
    private var controlsTimedOutAt = 0L
    private var swallowBackUp = false // leaving the app happens on release
    private var languageChanged = false

    private var helpOpen = false
    private var tvChannelsNotice: String? = null // waits until the help closes
    private val helpTimeout = Runnable { closeHelp(seen = helpRemote.anyUsed) }

    private val hideBadge = Runnable { badge.visibility = View.GONE }
    private val hideReminder = Runnable { closeReminder() }
    private val refreshToken = Runnable { reloadFresh() }
    private val retry = Runnable { reloadFresh() }
    /** While paused the bar stays, to say so. */
    private val hideBar = Runnable {
        if (player?.playWhenReady != false) {
            if (bar.controlsOpen) controlsTimedOutAt = SystemClock.elapsedRealtime()
            closeBar()
        } else if (!bar.controlsOpen) bar.open(PlayerBar.Mode.SEEK, barState())
    }
    private val applySeek = Runnable {
        val p = player
        if (p != null && pendingSeekMs != C.TIME_UNSET) p.seekTo(beforeSkippedAds(p.currentPosition, pendingSeekMs))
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
            if (bar.isOpen) bar.show(barState())
            panel.tick()
            guide.tick()
            keepScreenOn()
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
        bar = findViewById(R.id.player_bar)
        bar.actions = barActions
        bar.onChange = ::placeLoading
        panel = findViewById(R.id.side_panel)
        snapshots = Snapshots(this, findViewById(R.id.snapshot), findViewById(R.id.snapshot_ad_ui))
        snapshots.onPicture = {
            bar.pictureChanged(it)
            panel.pictureChanged(it)
        }
        help = findViewById(R.id.help)
        helpRemote = findViewById(R.id.help_remote)
        reminderCard = findViewById(R.id.reminder)
        guide = findViewById(R.id.guide)
        guide.onTune = {
            openedFrom = null
            guide.close()
            tune(it)
        }
        guide.onClose = {
            showBehindGuide(true)
            backToControls()
        }
        val prefs = getPreferences(MODE_PRIVATE)
        // Remembered by name so reordering the list keeps the same channel.
        current = channels.indexOfFirst { it.name == prefs.getString(PREF_CHANNEL_NAME, null) }.takeIf { it >= 0 }
            ?: runCatching { OLD_ORDER.getOrNull(prefs.getInt(PREF_CHANNEL, 0)) }.getOrNull()
                ?.let { old -> channels.indexOfFirst { it.name == old } }?.takeIf { it >= 0 }
            ?: 0
        statsVisible = prefs.getBoolean(PREF_STATS, false)
        // Off until the viewer picks a length: the recording needs work.
        timeshiftEnabled = prefs.getBoolean(PREF_TIMESHIFT, false)
        bufferMinutes = prefs.getInt(PREF_BUFFER, DEFAULT_BUFFER_MINUTES)
        subtitlesEnabled = prefs.getBoolean(PREF_SUBTITLES, false)
        skipAds = prefs.getBoolean(PREF_SKIP_ADS, true)
        // Leftovers from a previous run that was killed before it could clean up.
        timeshiftRoot().deleteRecursively()
        // A recreated activity still has the intent it was opened with, but the viewer may have moved on.
        if (savedInstanceState == null) openHelpOnFirstRun(tuned = tuneFrom(intent))
        if (savedInstanceState?.getBoolean(STATE_LANGUAGE_CHANGED) == true) {
            panel.post { openSettings(focusLanguage = true) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_LANGUAGE_CHANGED, languageChanged)
    }

    /** Recreates the screen, which then opens the settings at the same place. */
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
        openedFrom = null
        guide.close()
        closePanel()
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
        dai = DaiSession(this, findViewById(R.id.ad_ui)) { player }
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
        adWatcher.stop()
        dai?.release()
        dai = null
        mediaSession?.setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_NONE, 0, 0f).build())
        mediaSession?.release()
        mediaSession = null
        playerView.player = null
        // Forgotten before its release, which can time out and report an error: see handlePlayerError.
        val released = player
        player = null
        released?.release()
        stats = null
        pendingSeekMs = C.TIME_UNSET
        bar.close()
        snapshots.stop()
        closeReminder()
    }

    override fun onDestroy() {
        super.onDestroy()
        snapshots.release()
        io.shutdownNow()
    }

    /** Switches to a channel picked in a list, the guide or a reminder. */
    private fun tune(index: Int) {
        openedFrom = null
        closePanel()
        if (index != current) loadChannel(index, showBadge = true) else showChannelBar()
    }

    private fun openGuide(from: Int? = null) {
        closePanel()
        bar.close()
        snapshots.stop()
        openedFrom = from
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
        if (reminder != null || helpOpen || panel.isOpen || bar.controlsOpen) return // one thing at a time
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
            openedFrom = null
            guide.close()
            channels.indexOfFirst { it.name == due.channel }.takeIf { it >= 0 }?.let(::tune)
        }
        return true
    }

    // ---- The bar under the video ----

    private val barActions = object : PlayerBar.Actions {
        override fun togglePause() = this@MainActivity.togglePause()
        override fun goLive() = this@MainActivity.goLive()
        override fun seek(event: KeyEvent, direction: Int) = seekBy(direction * seekStep(event))
        override fun openChannels() = this@MainActivity.openChannels(from = R.id.button_channels)
        override fun openGuide() = this@MainActivity.openGuide(from = R.id.button_guide)
        override fun toggleSubtitles() = this@MainActivity.toggleSubtitles()
        override fun openSettings() = this@MainActivity.openSettings(from = R.id.button_settings)
        override fun tune(channel: Channel) = this@MainActivity.tune(channels.indexOf(channel))
        override fun cardsInView(channels: List<Channel>) = snapshots.start(channels)
    }

    private fun barState(): PlayerBar.State {
        val channel = channels[current]
        val p = player
        val pos = livePosition()
        val seeking = pendingSeekMs != C.TIME_UNSET
        val paused = p?.playWhenReady == false
        val now = System.currentTimeMillis()
        val behindMs = if (pos == null) 0 else (pos.liveMs - if (seeking) pendingSeekMs else pos.positionMs).coerceAtLeast(0)
        val behind = BarTimeline.isBehind(
            behindMs, leftLive, if (subtitlesActive() && !seeking && !paused) StreamResolver.SUBTITLED_LIVE_JUMP_MS else 0,
        )
        val guide = GuideStore.loaded ?: Guide.EMPTY
        val on = guide.at(channel.name, now - behindMs)
        val status = listOfNotNull(
            "${current + 1}  ${channel.name}",
            getString(R.string.status_paused).takeIf { paused && !seeking },
            getString(R.string.status_speed, speed).takeIf { speed != 1f },
            getString(R.string.status_ad).takeIf { adPlaying },
            getString(R.string.badge_subtitles).takeIf { subtitlesActive() },
        )
        // The recording is on the TV already, whatever the player has read of it.
        val bufferedMs = if (pos == null) 0 else if (recorder != null) pos.newestMs else pos.bufferedMs
        return PlayerBar.State(
            channel = channel.name,
            status = status.joinToString("  ·  "),
            buffered = pos?.let { getString(R.string.status_buffered, clock((bufferedMs - it.liveMs + behindMs).coerceAtLeast(0))) },
            title = on?.title ?: getString(R.string.loading).takeIf { pos == null && GuideStore.loaded == null } ?: channel.name,
            next = guide.next(channel.name, now),
            timeline = when {
                pos != null -> BarTimeline.of(
                    now, on, pos.liveMs - behindMs,
                    bufferedMs, pos.newestMs, atLive = !behind && !seeking && !paused,
                )
                on != null -> BarTimeline.of(now, on, 0, 0, 0, atLive = true)
                else -> null
            },
            behind = if (behind) "−" + clock(behindMs) else null,
            paused = paused,
            hint = getString(if (paused) R.string.hint_paused else R.string.hint_playing),
            subtitles = if (channel.subtitledPlayerId == null) null else subtitlesEnabled,
        )
    }

    /** OK while watching. Also closes the help, which says that this is how to get here. */
    private fun openControls(focus: Int? = null) {
        closeHelp()
        // From the next channel on, so the nearest ones come first.
        val others = channels.indices.drop(1).map { channels[(current + it) % channels.size] }
        bar.setChannels(others, { channels.indexOf(it) + 1 }, GuideStore.loaded ?: Guide.EMPTY, snapshots::picture)
        bar.open(PlayerBar.Mode.CONTROLS, barState(), focus)
        keepControls()
    }

    /** The controls stay for as long as they are used, and while paused. */
    private fun keepControls() {
        main.removeCallbacks(hideBar)
        if (player?.playWhenReady != false) main.postDelayed(hideBar, CONTROLS_MS)
    }

    private fun closeBar() {
        main.removeCallbacks(hideBar)
        if (bar.controlsOpen) snapshots.stop()
        bar.close()
    }

    /** The small bar, unless the controls are open: they show the same. */
    private fun showSeekBar() {
        if (panel.isOpen || guide.isOpen) return
        if (bar.controlsOpen) {
            bar.show(barState())
            return keepControls()
        }
        bar.open(PlayerBar.Mode.SEEK, barState())
        main.removeCallbacks(hideBar)
        main.postDelayed(hideBar, SEEK_BAR_MS)
    }

    private fun showChannelBar() {
        if (panel.isOpen || guide.isOpen) return
        if (bar.controlsOpen) snapshots.stop()
        bar.open(PlayerBar.Mode.CHANNEL, barState())
        main.removeCallbacks(hideBar)
        main.postDelayed(hideBar, CHANNEL_BAR_MS)
    }

    /** A paused picture may stay for as long as the recording lasts, then the TV can start its screen saver. */
    private fun keepScreenOn() {
        val keep = player?.playWhenReady != false || recorder != null
        // Set on the window itself: the same setting on the player view didn't reach the window on a TCL TV.
        val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        val kept = window.attributes.flags and flag != 0
        if (kept != keep) window.setFlags(if (keep) flag else 0, flag)
    }

    // ---- The panel: channels, settings, order ----

    private fun openPanel(from: Int?) {
        openedFrom = from
        closeHelp()
        closeBar()
        badge.visibility = View.GONE
    }

    private fun openChannels(from: Int? = null) {
        openPanel(from)
        panel.openChannels(
            channels, current, { GuideStore.loaded ?: Guide.EMPTY }, snapshots::picture,
            onFocus = { focused ->
                // The focused one first, then its neighbours, but not the one that is playing.
                val at = channels.indexOf(focused)
                snapshots.start(channels.sortedBy { abs(channels.indexOf(it) - at) }.filter { it != channels[current] })
            },
            onTune = ::tune,
        )
    }

    private fun closePanel() {
        if (!panel.isOpen) return
        val order = panel.page == SidePanel.Page.ORDER
        panel.close()
        snapshots.stop()
        if (order) publishOrder()
    }

    /** BACK in the panel: one step at a time, the way in. */
    private fun panelBack() {
        if (panel.page == SidePanel.Page.ORDER) {
            publishOrder()
            return showSettings(orderSetting)
        }
        closePanel()
        backToControls()
    }

    private fun backToControls() {
        val from = openedFrom
        openedFrom = null
        if (from != null) openControls(from) else if (player?.playWhenReady == false) showSeekBar() // still paused
    }

    /** Keeps watching the same channel, with its new number, or the one after it if it was hidden. */
    private fun onNewOrder(order: List<Channel>) {
        if (order == channels) return
        val name = channels[current].name
        channels = order
        orderChanged = true
        val index = channels.indexOfFirst { it.name == name }
        if (index >= 0) current = index else loadChannel(current % channels.size, showBadge = false)
    }

    /** The TV's channel app and the media session number the channels too. */
    private fun publishOrder() {
        if (!orderChanged) return
        orderChanged = false
        // On a TCL, showing a hidden channel again needs the source's setup.
        TvChannelSync.syncInBackground(this, updateChannels = true) { main.post { checkHiddenTvChannels() } }
        mediaSession?.setQueue(sessionQueue())
        updateMediaSession()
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
            if (hidden.isEmpty()) prefs.edit().remove(PREF_HIDDEN_NOTICE).apply() // the next time is news again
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
        val dataSource = DefaultDataSource.Factory(this, freshPass.wrap(http))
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
        return ExoPlayer.Builder(this, AppRenderersFactory(this))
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
                        showLoading(state == Player.STATE_BUFFERING)
                        if (state == Player.STATE_READY) {
                            retries = 0
                            showError(null)
                            if (prefetchedFor != request) {
                                prefetchedFor = request
                                prefetchNeighbours()
                            }
                        }
                    }

                    override fun onTimelineChanged(timeline: Timeline, reason: Int) =
                        freshPass.update(this@apply.currentManifest)

                    override fun onRenderedFirstFrame() = hideLogo()

                    override fun onPositionDiscontinuity(
                        oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int,
                    ) = updateMediaSession()

                    override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) =
                        updateMediaSession()

                    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                        updateMediaSession()
                        if (playWhenReady && (livePosition()?.behindMs ?: 0) >= BarTimeline.LIVE_MS) leftLive = true
                        // A new channel starts to play by itself: its name matters more then.
                        if (!playWhenReady || bar.isOpen && bar.mode != PlayerBar.Mode.CHANNEL) showSeekBar()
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
        // A retry for a player that is being released would run after the activity is gone.
        if (p !== player) return
        val fellBehind = error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW ||
            (recorder != null && error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
        if (fellBehind) {
            if (recorder != null) {
                // Paused or rewound past the start of the buffer: continue from the oldest point.
                p.seekTo(OLDEST_MARGIN_MS)
                leftLive = true
                showMessage(getString(R.string.not_saved))
            } else {
                p.seekToDefaultPosition()
                leftLive = false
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
        leftLive = false
        if (showBadge) {
            showChannelBar()
            showError(null) // it was about the previous channel
        }
        nowTitle = null
        updateMediaSession()
        refreshProgramme()
        player?.stop() // its recording is about to be deleted
        stopRecorder()
        stats?.reset()
        showLoading(true)
        val id = ++request
        val channel = channels[index]
        if (showBadge) showLogo(channel) // not when the same channel reloads
        val subs = subtitlesActive()
        lastCueAtMs = 0
        adWatcher.watch(channel)
        adPlaying = false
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
                startMs = if (subs) StreamResolver.SUBTITLED_LIVE_OFFSET_MS else 0L,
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
            MediaItem.LiveConfiguration.Builder().setMinPlaybackSpeed(1f).setMaxPlaybackSpeed(1f)
                .setTargetOffsetMs(if (subtitlesActive()) StreamResolver.SUBTITLED_LIVE_OFFSET_MS else C.TIME_UNSET)
                .build()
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
        if (error != null) showLoading(false) // the message says that it keeps trying
        if (error == null) return
        Log.w(TAG, "${channels[current].name} failed", error)
        errorText.text = if (isOffline()) getString(R.string.error_offline)
        else getString(R.string.error_channel, channels[current].name)
    }

    private fun showLoading(show: Boolean) {
        loading.visibility = if (show && errorText.visibility != View.VISIBLE) View.VISIBLE else View.GONE
    }

    private fun isOffline() = getSystemService(ConnectivityManager::class.java)?.activeNetwork == null

    private fun timeshiftRoot() = File(noBackupFilesDir, "timeshift")

    // ---- Pause, seek, speed ----

    private class LivePosition(val positionMs: Long, val liveMs: Long, val bufferedMs: Long, val newestMs: Long) {
        val behindMs get() = (liveMs - positionMs).coerceAtLeast(0)
    }

    /** Where playback is relative to the stream's live point (the player's default position). */
    private fun livePosition(): LivePosition? {
        val p = player ?: return null
        val timeline = p.currentTimeline
        if (timeline.isEmpty) return null
        val window = timeline.getWindow(p.currentMediaItemIndex, Timeline.Window())
        if (window.durationMs == C.TIME_UNSET) return null
        return LivePosition(p.currentPosition, window.defaultPositionMs, p.bufferedPosition, window.durationMs)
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
                override fun onSeekTo(pos: Long) {
                    livePosition()?.let { leftLive = it.liveMs - pos >= BarTimeline.LIVE_MS }
                    player?.seekTo(pos)
                }
                override fun onSkipToQueueItem(id: Long) {
                    if (id in channels.indices) loadChannel(id.toInt(), showBadge = true)
                }
            })
            setQueue(sessionQueue())
            setQueueTitle(getString(R.string.channels))
            isActive = true
        }
        updateMediaSession()
    }

    private fun sessionQueue() = channels.mapIndexed { i, c ->
        QueueItem(
            MediaDescription.Builder()
                .setMediaId(c.name)
                .setTitle(c.name)
                .setIconUri(EpgSources.meta[c.name]?.logoUrl?.let(Uri::parse))
                .build(),
            i.toLong(),
        )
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
        p.playWhenReady = !p.playWhenReady
    }

    private fun seekBy(deltaMs: Long) {
        val pos = livePosition() ?: return
        val base = if (pendingSeekMs != C.TIME_UNSET) pendingSeekMs else pos.positionMs
        pendingSeekMs = (base + deltaMs).coerceIn(0, pos.liveMs)
        // Any rewind counts: on a jumping live point it can end up close to live.
        leftLive = deltaMs < 0 || pos.liveMs - pendingSeekMs >= BarTimeline.LIVE_MS
        main.removeCallbacks(applySeek)
        main.postDelayed(applySeek, 700)
        showSeekBar()
    }

    private fun goLive() {
        val p = player ?: return
        main.removeCallbacks(applySeek)
        pendingSeekMs = C.TIME_UNSET
        leftLive = false
        p.seekToDefaultPosition()
        p.play()
        showSeekBar()
    }

    private fun setSpeed(value: Float) {
        speed = (value * 20).roundToInt() / 20f // 0.05 steps
        speed = speed.coerceIn(MIN_SPEED, MAX_SPEED)
        player?.playbackParameters = PlaybackParameters(speed)
        panel.refresh()
        if (bar.isOpen) bar.show(barState())
    }

    /** Faster than live can't continue once it catches up with the live point. */
    private fun checkSpeedAtLiveEdge() {
        if (speed <= 1f || player?.isPlaying != true || pendingSeekMs != C.TIME_UNSET) return
        val pos = livePosition() ?: return
        if (pos.behindMs < 1_000) {
            leftLive = false
            setSpeed(1f)
            showMessage(getString(R.string.caught_up))
        }
    }

    // ---- Settings ----

    private val languageSetting by lazy {
        Setting(
            getString(R.string.setting_language), { AppLanguage.current(this).label },
            adjust = ::changeLanguage, press = { changeLanguage(1) },
        )
    }
    private val orderSetting by lazy {
        Setting(getString(R.string.arrange_channels), press = { panel.openOrder(::onNewOrder) })
    }

    private fun openSettings(from: Int? = null, focusLanguage: Boolean = false) {
        openPanel(from)
        showSettings(if (focusLanguage) languageSetting else null)
    }

    private fun showSettings(focus: Setting? = null) {
        val channel = channels[current]
        val own = listOf(
            Setting(
                getString(R.string.setting_subtitles), { onOff(subtitlesEnabled) }, { getString(R.string.badge_subtitles) },
                adjust = { toggleSubtitles() }, press = { toggleSubtitles() },
            )
        )
        val watching = listOf(
            Setting(
                getString(R.string.setting_timeshift), ::timeshiftValue, ::timeshiftDetail,
                adjust = { changeTimeshift(it, wrap = false) }, press = { changeTimeshift(1, wrap = true) },
            ),
            Setting(
                getString(R.string.setting_skip_ads), { onOff(skipAds) }, { getString(R.string.skip_ads_detail) },
                adjust = { toggleSkipAds() }, press = { toggleSkipAds() },
            ),
            Setting(
                getString(R.string.setting_ad_volume), ::adVolumeValue, { getString(R.string.ad_volume_detail) },
                adjust = { changeAdVolume(it, wrap = false) }, press = { changeAdVolume(1, wrap = true) },
            ),
            Setting(
                getString(R.string.setting_speed), { getString(R.string.status_speed, speed) },
                { getString(R.string.speed_detail) },
                adjust = { setSpeed(speed + it * 0.05f) }, press = { setSpeed(1f) },
            ),
        )
        val app = listOf(
            orderSetting,
            languageSetting,
            Setting(getString(R.string.menu_help), press = {
                openedFrom = null
                closePanel()
                openHelp()
            }),
            Setting(getString(R.string.setting_stats), { onOff(statsVisible) }, adjust = { toggleStats() }, press = { toggleStats() }),
        )
        panel.openSettings(
            listOfNotNull(
                // Options of the channel that is playing, if it has any.
                (channel.name to own).takeIf { channel.subtitledPlayerId != null },
                getString(R.string.group_watching) to watching,
                getString(R.string.group_app) to app,
            ),
            focus,
        )
    }

    private fun onOff(on: Boolean) = getString(if (on) R.string.on else R.string.off)

    private fun timeshiftValue() =
        if (timeshiftEnabled) getString(R.string.timeshift_minutes, bufferMinutes) else getString(R.string.timeshift_off)

    private fun timeshiftDetail(): String {
        if (!timeshiftEnabled) return getString(R.string.timeshift_off_detail)
        // ~2.7 Mbps measured on the 720p channels; use the live figure once recording.
        val bps = recorder?.lastSegmentBitrate?.takeIf { it > 0 } ?: 2_700_000L
        val gb = bufferMinutes * 60.0 * bps / 8 / 1e9
        val free = timeshiftRoot().let { it.mkdirs(); it.usableSpace } / 1e9
        return if (gb > free - 0.3) getString(R.string.timeshift_detail_low, bufferMinutes, gb, free)
        else getString(R.string.timeshift_detail, bufferMinutes, gb)
    }

    /** From off up through the lengths. Only turning it on or off has to load the channel again. */
    private fun changeTimeshift(direction: Int, wrap: Boolean) {
        val steps = listOf(0) + BUFFER_OPTIONS
        val at = if (!timeshiftEnabled) 0 else steps.indexOfFirst { it >= bufferMinutes }.let { if (it < 0) steps.size - 1 else it }
        val minutes = steps[if (wrap) (at + direction).mod(steps.size) else (at + direction).coerceIn(steps.indices)]
        val wasEnabled = timeshiftEnabled
        timeshiftEnabled = minutes > 0
        if (minutes > 0) bufferMinutes = minutes
        getPreferences(MODE_PRIVATE).edit()
            .putBoolean(PREF_TIMESHIFT, timeshiftEnabled).putInt(PREF_BUFFER, bufferMinutes).apply()
        recorder?.maxDurationMs = bufferMinutes * 60_000L
        if (timeshiftEnabled != wasEnabled) loadChannel(current, showBadge = false)
    }

    /** BNT only has a subtitled feed for some channels (BNT 1). */
    private fun subtitlesActive() = subtitlesEnabled && channels[current].subtitledPlayerId != null

    private fun toggleSubtitles() {
        subtitlesEnabled = !subtitlesEnabled
        getPreferences(MODE_PRIVATE).edit().putBoolean(PREF_SUBTITLES, subtitlesEnabled).apply()
        panel.refresh()
        if (bar.controlsOpen) bar.show(barState())
        loadChannel(current, showBadge = false) // the subtitles are in a separate feed
    }

    private fun toggleSkipAds() {
        skipAds = !skipAds
        getPreferences(MODE_PRIVATE).edit().putBoolean(PREF_SKIP_ADS, skipAds).apply()
    }

    private fun adVolumeValue() = when (val percent = AdWatcher.setting(this)) {
        100 -> getString(R.string.ad_volume_normal)
        0 -> getString(R.string.ad_volume_muted)
        else -> getString(R.string.ad_volume_percent, percent)
    }

    /** RIGHT is louder. OK goes down step by step, then back to normal. */
    private fun changeAdVolume(direction: Int, wrap: Boolean) {
        val steps = AdWatcher.OPTIONS
        val at = steps.indexOf(AdWatcher.setting(this)).coerceAtLeast(0)
        AdWatcher.set(this, steps[if (wrap) (at + direction).mod(steps.size) else (at - direction).coerceIn(steps.indices)])
    }

    /**
     * bTV's ads are stitched into the stream, so there is no skip button: when watching behind
     * live, jump to where the break ends instead. At the live point the ad is airing right now.
     */
    private fun onAdCheck(ad: AdWatcher.AdBreak?) {
        if (adPlaying != (ad != null)) {
            adPlaying = ad != null
            if (bar.isOpen) bar.show(barState())
        }
        val p = player ?: return
        if (ad == null || !skipAds || !p.playWhenReady || pendingSeekMs != C.TIME_UNSET) return
        val pos = livePosition() ?: return
        val left = ad.endMs - pos.positionMs
        if (ad.complete && ad.endMs <= pos.liveMs - 1_000) {
            if (left < 1_000) return // over before a jump would be
            Log.i(TAG, "skipping $left ms of ads")
            p.seekTo(ad.endMs)
            showMessage(getString(R.string.ads_skipped, clock(left)))
        } else if (left > 3_000 && !liveAdNoticeShown) {
            // Not enough video after the ads yet: they are airing now.
            liveAdNoticeShown = true
            showMessage(getString(R.string.ads_live))
        }
    }

    /** Rewinding into a break that gets skipped would only bounce back, so go to just before it. */
    private fun beforeSkippedAds(fromMs: Long, toMs: Long): Long {
        val ad = (if (skipAds && toMs < fromMs) adWatcher.breakAt(toMs) else null) ?: return toMs
        return if (ad.complete && fromMs >= ad.endMs) (ad.startMs - BEFORE_ADS_MS).coerceAtLeast(0) else toMs
    }

    // ---- Remote control help ----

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
        helpRemote.reset()
        applyStatsVisibility() // same corner
        placeLoading()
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
        main.removeCallbacks(helpTimeout)
        if (seen) getPreferences(MODE_PRIVATE).edit().putInt(PREF_HELP_RUNS, HELP_MAX_RUNS).apply()
        help.animate().alpha(0f).setDuration(HELP_FADE_MS).withEndAction {
            help.visibility = View.GONE
            applyStatsVisibility()
            placeLoading()
        }
        showTvChannelsNotice()
    }

    /** The logo, spinner and errors keep to the part of the picture that the help and the controls leave free. */
    private fun placeLoading() {
        val controls = bar.controlsOpen
        statsView.alpha = if (controls) 0f else 1f // it would show through them
        loadingScreen.setPadding(
            0, 0, if (helpOpen) help.layoutParams.width + dp(32) else 0, when {
                !controls -> 0
                bar.cardsOpen -> resources.displayMetrics.heightPixels * 3 / 5
                else -> resources.displayMetrics.heightPixels * 2 / 5
            },
        )
        // No room for both, and the controls name the channel.
        val height = if (controls) 0 else dp(135)
        if (logo.layoutParams.height != height) logo.layoutParams = logo.layoutParams.apply { this.height = height }
    }

    /** Counts from the last channel's first picture, so a slow start doesn't use up the time. */
    private fun startHelpTimeout() {
        main.removeCallbacks(helpTimeout)
        if (helpOpen) main.postDelayed(helpTimeout, HELP_TIMEOUT_MS)
    }

    /** Marks a button the viewer pressed in the player. */
    private fun helpButton(button: RemoteView.Button) {
        if (helpOpen) helpRemote.markUsed(button)
    }

    // ---- Keys ----

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        val down = event.action == KeyEvent.ACTION_DOWN

        if (reminderKey(event)) return true
        if (guide.isOpen) {
            if (guide.onKey(event)) return true
            // Numbers and MENU lead back to the player.
            if (down && (code == KeyEvent.KEYCODE_MENU || code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9)) {
                openedFrom = null
                guide.close()
            }
        }

        // The rest of the press that opened the controls must not press a button in them.
        if (isConfirm(code) && okOpenedControls) {
            if (event.action == KeyEvent.ACTION_UP) okOpenedControls = false
            if (event.repeatCount > 0 || !down) return true
        }
        if (panel.isOpen && panel.onKey(event)) return true
        if (justTimedOut(event)) return true
        if (isConfirm(code) && !panel.isOpen && !bar.controlsOpen) {
            if (down && event.repeatCount == 0) {
                helpButton(RemoteView.Button.OK)
                okOpenedControls = true
                // With nothing open, OK brings up the buttons, with Pause selected. A paused channel just goes on.
                if (player?.playWhenReady == false) togglePause() else openControls()
            }
            return true
        }

        if (code == KeyEvent.KEYCODE_BACK && !down && swallowBackUp) {
            swallowBackUp = false
            return true
        }
        if (!down) return super.dispatchKeyEvent(event)
        if (bar.controlsOpen) keepControls()
        when (code) {
            KeyEvent.KEYCODE_BACK -> when {
                panel.isOpen -> { panelBack(); return true }
                bar.controlsOpen -> {
                    closeBar()
                    if (player?.playWhenReady == false) showSeekBar()
                    return true
                }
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
            KeyEvent.KEYCODE_MEDIA_NEXT -> { switchBy(1); return true }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { switchBy(-1); return true }
            KeyEvent.KEYCODE_INFO -> {
                if (!panel.isOpen && !bar.controlsOpen) showChannelBar()
                return true
            }
            KeyEvent.KEYCODE_GUIDE -> { openGuide(); return true }
            KeyEvent.KEYCODE_CAPTIONS -> {
                if (channels[current].subtitledPlayerId != null) {
                    toggleSubtitles()
                    showMessage(getString(if (subtitlesEnabled) R.string.subtitles_on else R.string.subtitles_off))
                }
                return true
            }
            KeyEvent.KEYCODE_MENU -> {
                if (panel.isOpen) panelBack() else openSettings()
                return true
            }
        }
        if (panel.isOpen) return super.dispatchKeyEvent(event)
        if (bar.controlsOpen) return bar.onArrow(event) || super.dispatchKeyEvent(event)
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> {
                helpButton(RemoteView.Button.UP)
                switchBy(1)
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                helpButton(RemoteView.Button.DOWN)
                switchBy(-1)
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

    /**
     * A press just after the controls closed by themselves was still meant for them, not to change the
     * channel or leave the app. The arrows bring them back and move on from there. OK only brings them
     * back, because it could pause or switch by accident.
     */
    private fun justTimedOut(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0 || controlsTimedOutAt == 0L) return false
        val recent = SystemClock.elapsedRealtime() - controlsTimedOutAt < CONTROLS_GRACE_MS
        controlsTimedOutAt = 0 // only the first press
        if (!recent || bar.controlsOpen || panel.isOpen || guide.isOpen) return false
        val confirm = isConfirm(event.keyCode)
        when {
            event.keyCode == KeyEvent.KEYCODE_BACK -> swallowBackUp = true
            confirm || event.keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT -> {
                okOpenedControls = confirm
                bar.open(PlayerBar.Mode.CONTROLS, barState(), resume = true)
                keepControls()
                if (!confirm) bar.onArrow(event)
            }
            else -> return false
        }
        return true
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
        openedFrom = null
        closePanel() // the number shows in its corner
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
        if (n in 1..channels.size) switchTo(n - 1)
        else showMessage(getString(R.string.no_channel, n))
    }

    private fun switchBy(delta: Int) {
        switchTo((current + delta + channels.size) % channels.size)
    }

    private fun switchTo(index: Int) {
        openedFrom = null
        closePanel()
        badge.visibility = View.GONE
        loadChannel(index, showBadge = true)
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
        panel.refresh()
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
        private const val BEFORE_ADS_MS = 10_000L
        private const val DEFAULT_BUFFER_MINUTES = 30
        private val BUFFER_OPTIONS = listOf(5, 10, 15, 20, 30, 45, 60, 90, 120, 180)
        private const val MIN_SPEED = 0.25f
        private const val MAX_SPEED = 2f
        private const val CHANNEL_BAR_MS = 4_000L
        private const val SEEK_BAR_MS = 4_000L
        private const val CONTROLS_GRACE_MS = 500L
        private const val CONTROLS_MS = 8_000L // time to read the cards: once it closes, DOWN changes the channel
        private const val OLDEST_MARGIN_MS = 15_000L
    }
}
