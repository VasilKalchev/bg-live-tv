package io.github.vasilkalchev.bglivetv

import android.content.Context
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Everything about the channel that is playing, at the bottom of the picture. It has three sizes,
 * so that it never covers more than the moment needs:
 *
 * - [Mode.CHANNEL]: which channel and programme this is, after a change of channel.
 * - [Mode.SEEK]: how far behind live, while seeking or paused.
 * - [Mode.CONTROLS]: the same with buttons, on OK. DOWN adds the other channels below them.
 */
class PlayerBar(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {

    enum class Mode { CHANNEL, SEEK, CONTROLS }

    /** What to show; see [show]. */
    class State(
        val channel: String,
        val status: String, // over the title, such as the channel and "Paused"
        val buffered: String?, // how much can play without the channel, null while nothing plays yet
        val title: String,
        val next: Programme?,
        val timeline: BarTimeline?, // null while nothing plays yet
        val behind: String?, // null at live
        val paused: Boolean,
        val hint: String,
        val subtitles: Boolean?, // null when the channel has none
    )

    /** Takes over from the class that owns the player. */
    interface Actions {
        fun togglePause()
        fun goLive()
        fun seek(event: KeyEvent, direction: Int)
        fun openChannels()
        fun openGuide()
        fun toggleSubtitles()
        fun openSettings()
        fun tune(channel: Channel)
        /** The channels whose cards are in view, the focused one first. None when the cards close. */
        fun cardsInView(channels: List<Channel>)
    }

    lateinit var actions: Actions
    /** The bar opened, closed or changed its size. */
    var onChange: () -> Unit = {}
    var mode = Mode.CHANNEL
        private set
    val isOpen get() = visibility == VISIBLE && !closing
    val controlsOpen get() = isOpen && mode == Mode.CONTROLS
    val cardsOpen get() = controlsOpen && cardScroll.visibility == VISIBLE

    private var closing = false
    private var channels: List<Channel> = emptyList()
    private var picture: (String) -> android.graphics.Bitmap? = { null }

    private val content: View
    private val logo: ImageView
    private val status: TextView
    private val title: TextView
    private val sideLabel: TextView
    private val sideText: TextView
    private val behind: TextView
    private val start: TextView
    private val end: TextView
    private val timeline: TimelineView
    private val hint: TextView
    private val buttonRow: View
    private val buttons: List<TextView>
    private val pause: TextView
    private val live: TextView
    private val subtitles: TextView
    private val cardScroll: HorizontalScrollView
    private val cards: LinearLayout
    private var lastButton: View
    private var lastCard = 0
    private var focusAtClose: View? = null

    init {
        LayoutInflater.from(context).inflate(R.layout.player_bar, this, true)
        content = findViewById(R.id.bar_content)
        logo = findViewById(R.id.bar_logo)
        status = findViewById(R.id.bar_status)
        title = findViewById(R.id.bar_title)
        sideLabel = findViewById(R.id.bar_side_label)
        sideText = findViewById(R.id.bar_side_text)
        behind = findViewById(R.id.bar_behind)
        start = findViewById(R.id.bar_start)
        end = findViewById(R.id.bar_end)
        timeline = findViewById(R.id.bar_timeline)
        hint = findViewById(R.id.bar_hint)
        buttonRow = findViewById(R.id.bar_buttons)
        pause = findViewById(R.id.button_pause)
        live = findViewById(R.id.button_live)
        subtitles = findViewById(R.id.button_subtitles)
        cardScroll = findViewById(R.id.bar_card_scroll)
        cards = findViewById(R.id.bar_cards)
        cardScroll.isFocusable = false // the constructor ignores the layout's value
        timeline.large = true
        lastButton = pause
        fun button(id: Int, action: () -> Unit) = findViewById<TextView>(id).apply {
            setOnClickListener { action() }
            setOnFocusChangeListener { v, has -> if (has) lastButton = v }
        }
        buttons = listOf(
            button(R.id.button_pause) { actions.togglePause() },
            button(R.id.button_live) { actions.goLive() },
            button(R.id.button_channels) { actions.openChannels() },
            button(R.id.button_guide) { actions.openGuide() },
            button(R.id.button_subtitles) { actions.toggleSubtitles() },
            button(R.id.button_settings) { actions.openSettings() },
        )
        timeline.setOnClickListener { actions.togglePause() }
    }

    /**
     * Shows the bar in [mode]. The buttons get the focus when they appear, on [focus] or on Pause, or
     * with [resume] where it was when they closed.
     */
    fun open(mode: Mode, state: State, focus: Int? = null, resume: Boolean = false) {
        val fresh = !isOpen
        val buttonsAppear = mode == Mode.CONTROLS && (fresh || this.mode != Mode.CONTROLS)
        this.mode = mode
        val controls = if (mode == Mode.CONTROLS) VISIBLE else GONE
        buttonRow.visibility = controls
        if (mode != Mode.CONTROLS || buttonsAppear) hideCards()
        hint.visibility = if (mode == Mode.SEEK) VISIBLE else GONE
        logo.visibility = if (mode == Mode.CHANNEL) VISIBLE else GONE
        timeline.knob = mode != Mode.CHANNEL
        timeline.isFocusable = mode == Mode.CONTROLS
        timeline.isFocusableInTouchMode = mode == Mode.CONTROLS
        show(state)
        closing = false
        animate().cancel()
        if (visibility != VISIBLE) {
            alpha = 0f
            translationY = 24 * resources.displayMetrics.density
        }
        visibility = VISIBLE
        animate().alpha(1f).translationY(0f).setDuration(200).setInterpolator(EASE_OUT).withEndAction(null)
        if (buttonsAppear && resume) {
            val last = focusAtClose?.takeIf { it.visibility == VISIBLE } ?: pause
            if (cards.indexOfChild(last) >= 0) openCards() else last.requestFocus()
        } else if (buttonsAppear) {
            lastCard = 0
            cardScroll.scrollTo(0, 0)
            (focus?.let { findViewById<View>(it) }?.takeIf { it.visibility == VISIBLE } ?: pause).requestFocus()
        }
        onChange()
    }

    fun close() {
        if (!isOpen) return
        closing = true
        focusAtClose = findFocus()
        clearFocus()
        animate().alpha(0f).setDuration(140).setInterpolator(EASE_OUT).withEndAction {
            closing = false
            visibility = GONE
        }
        onChange()
    }

    fun show(s: State) {
        // As text too: on a long programme it is too short to see on the timeline.
        val buffered = s.buffered.takeIf { mode != Mode.CHANNEL }
        status.setTextIfNew(listOfNotNull(s.status, buffered).joinToString("  ·  "))
        title.setTextIfNew(s.title)
        title.visibility = if (s.title.isEmpty()) GONE else VISIBLE
        behind.setTextIfNew(s.behind.orEmpty())
        behind.visibility = if (s.behind == null) GONE else VISIBLE
        val next = s.next.takeIf { s.behind == null }
        sideLabel.visibility = if (next == null && s.behind == null) GONE else VISIBLE
        sideText.visibility = if (next == null) GONE else VISIBLE
        sideLabel.setTextIfNew(
            when {
                next != null -> context.getString(R.string.bar_next, GuideTimes.clock(next.startMs))
                else -> context.getString(R.string.bar_behind)
            }
        )
        sideText.setTextIfNew(next?.title.orEmpty())
        val t = s.timeline
        timeline.set(t)
        start.setTextIfNew(if (t == null || t.endMs - t.startMs < 1_000) "" else GuideTimes.clock(t.startMs))
        end.setTextIfNew(if (t == null) "" else GuideTimes.clock(t.endMs))
        hint.setTextIfNew(s.hint)
        if (logo.tag != s.channel) {
            logo.tag = s.channel
            logo.setImageDrawable(null)
            ChannelLogos.load(context, s.channel) { if (logo.tag == s.channel) logo.setImageBitmap(it) }
        }
        pause.setTextIfNew(context.getString(if (s.paused) R.string.button_play else R.string.button_pause))
        pause.setCompoundDrawablesRelativeWithIntrinsicBounds(if (s.paused) R.drawable.ic_play else R.drawable.ic_pause, 0, 0, 0)
        if (s.behind == null && live.isFocused) pause.requestFocus()
        live.visibility = if (s.behind == null) GONE else VISIBLE
        if (s.subtitles == null && subtitles.isFocused) pause.requestFocus()
        subtitles.visibility = if (s.subtitles == null) GONE else VISIBLE
        subtitles.setTextIfNew(
            context.getString(if (s.subtitles == true) R.string.button_subtitles_on else R.string.button_subtitles_off)
        )
    }

    // ---- The other channels ----

    /** [channels] in the order of their cards; [number] is a channel's number. */
    fun setChannels(
        channels: List<Channel>, number: (Channel) -> Int, guide: Guide, picture: (String) -> android.graphics.Bitmap?,
    ) {
        this.channels = channels
        this.picture = picture
        while (cards.childCount > channels.size) cards.removeViewAt(cards.childCount - 1)
        while (cards.childCount < channels.size) LayoutInflater.from(context).inflate(R.layout.channel_card, cards, true)
        val now = System.currentTimeMillis()
        channels.forEachIndexed { i, channel ->
            val card = cards.getChildAt(i)
            val on = guide.at(channel.name, now)
            card.findViewById<TextView>(R.id.title).setTextIfNew(on?.title ?: channel.name)
            card.findViewById<TextView>(R.id.detail).setTextIfNew("${number(channel)}  ${channel.name}")
            card.findViewById<TimelineView>(R.id.progress).apply {
                visibility = if (on == null) INVISIBLE else VISIBLE
                on?.let { set(BarTimeline.fraction(now, it.startMs, it.endMs)) }
            }
            card.setOnClickListener { actions.tune(channel) }
            card.setOnFocusChangeListener { v, has -> if (has) onCardFocus(cards.indexOfChild(v)) }
            showPicture(card, channel)
        }
    }

    fun pictureChanged(name: String) {
        val i = channels.indexOfFirst { it.name == name }
        if (i >= 0) cards.getChildAt(i)?.let { showPicture(it, channels[i]) }
    }

    private fun showPicture(card: View, channel: Channel) =
        showChannelPicture(card.findViewById(R.id.picture), card.findViewById(R.id.logo), channel.name, picture(channel.name))

    /** Moves the focus to the last card. The bar slides up to make room for the cards. */
    private fun openCards() {
        val card = cards.getChildAt(lastCard.coerceIn(0, (cards.childCount - 1).coerceAtLeast(0))) ?: return
        val opening = cardScroll.visibility != VISIBLE
        cardScroll.visibility = VISIBLE
        card.requestFocus()
        if (!opening) return
        cardScroll.measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
        )
        content.translationY = cardScroll.measuredHeight.toFloat()
        content.animate().translationY(0f).setDuration(200).setInterpolator(EASE_OUT)
        onChange()
    }

    /** Back to the buttons. */
    private fun closeCards() {
        (lastButton.takeIf { it.visibility == VISIBLE } ?: pause).requestFocus()
        hideCards()
        actions.cardsInView(emptyList())
        onChange()
    }

    private fun hideCards() {
        content.animate().cancel()
        content.translationY = 0f
        cardScroll.visibility = GONE
    }

    private fun onCardFocus(index: Int) {
        lastCard = index
        val card = cards.getChildAt(index)
        // The card before it stays partly in view, so it shows that there is more on that side.
        val margin = if (index == 0) 0 else card.width / 2
        cardScroll.smoothScrollTo(card.left - margin, 0)
        reportCards()
    }

    private fun reportCards() {
        // Those in view, and one more for the next press.
        val inView = channels.drop((lastCard - 1).coerceAtLeast(0)).take(CARDS_IN_VIEW + 1)
        actions.cardsInView((listOfNotNull(channels.getOrNull(lastCard)) + inView).distinct())
    }

    // ---- Keys ----

    /** The arrows while the controls are open. OK goes to the focused view and BACK to the owner. */
    fun onArrow(event: KeyEvent): Boolean {
        val focus = findFocus()
        val card = cards.indexOfChild(focus)
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> when {
                card >= 0 -> closeCards()
                focus !== timeline -> timeline.requestFocus()
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> when {
                focus === timeline -> lastButton.takeIf { it.visibility == VISIBLE }.let { it ?: pause }.requestFocus()
                card < 0 -> openCards()
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val direction = if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
                when {
                    focus === timeline -> actions.seek(event, direction)
                    card >= 0 -> cards.getChildAt(card + direction)?.requestFocus()
                    else -> {
                        val shown = buttons.filter { it.visibility == VISIBLE }
                        shown.getOrNull(shown.indexOf(focus) + direction)?.requestFocus()
                    }
                }
            }
            else -> return false
        }
        return true
    }

    private companion object {
        const val CARDS_IN_VIEW = 5
        val EASE_OUT = PathInterpolator(0.16f, 1f, 0.3f, 1f)
    }
}

/** Setting the same text again would lay the view out again. */
internal fun TextView.setTextIfNew(value: String) {
    if (text.toString() != value) text = value
}

/** A channel's recent [bitmap], or its logo while there is none. */
internal fun showChannelPicture(picture: ImageView, logo: ImageView, name: String, bitmap: android.graphics.Bitmap?) {
    (picture.parent as View).clipToOutline = true // the attribute only works from Android 12
    picture.setImageBitmap(bitmap)
    logo.visibility = if (bitmap == null) View.VISIBLE else View.GONE
    if (logo.tag == name) return
    logo.tag = name
    logo.setImageDrawable(null)
    ChannelLogos.load(logo.context, name) { if (logo.tag == name) logo.setImageBitmap(it) }
}
