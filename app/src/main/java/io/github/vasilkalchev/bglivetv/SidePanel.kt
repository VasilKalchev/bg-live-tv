package io.github.vasilkalchev.bglivetv

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** A row of the settings. A null [adjust] means that OK opens something instead of changing a value. */
class Setting(
    val label: String,
    val value: () -> String = { "" },
    /** Explains the setting while it is selected. */
    val detail: () -> String = { "" },
    val adjust: ((Int) -> Unit)? = null,
    val press: () -> Unit,
)

/**
 * The list on the left, next to the picture: all channels, the settings, or the order of the channels.
 * UP and DOWN move through it, OK does what the row says. BACK is up to the owner, except that it
 * puts down a channel that is being moved.
 */
class SidePanel(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {

    enum class Page { CHANNELS, SETTINGS, ORDER }

    val isOpen get() = visibility == VISIBLE && !closing
    var page = Page.CHANNELS
        private set

    private var closing = false
    private val title: TextView
    private val scroll: ScrollView
    private val rows: LinearLayout
    private val hint: TextView
    private val card: View
    private var picture: (String) -> Bitmap? = { null }

    init {
        LayoutInflater.from(context).inflate(R.layout.side_panel, this, true)
        title = findViewById(R.id.panel_title)
        scroll = findViewById(R.id.panel_scroll)
        rows = findViewById(R.id.panel_rows)
        hint = findViewById(R.id.panel_hint)
        card = findViewById(R.id.panel_card)
        scroll.isFocusable = false // the constructor ignores the layout's value
    }

    private fun open(page: Page, titleText: Int, hintText: Int) {
        this.page = page
        title.setText(titleText)
        hint.setText(hintText)
        card.visibility = GONE
        rows.removeAllViews()
        scroll.scrollTo(0, 0)
        closing = false
        animate().cancel()
        if (visibility != VISIBLE) {
            alpha = 0f
            translationX = -32 * resources.displayMetrics.density
        }
        visibility = VISIBLE
        animate().alpha(1f).translationX(0f).setDuration(200).setInterpolator(EASE_OUT).withEndAction(null)
    }

    fun close() {
        if (!isOpen) return
        moving = -1
        closing = true
        clearFocus()
        animate().alpha(0f).setDuration(140).setInterpolator(EASE_OUT).withEndAction {
            closing = false
            visibility = GONE
            rows.removeAllViews()
        }
    }

    private fun inflate(layout: Int) = LayoutInflater.from(context).inflate(layout, rows, false)

    private fun add(row: View, onFocus: () -> Unit = {}, onPress: () -> Unit) {
        row.isFocusable = true
        row.isFocusableInTouchMode = true
        if (Build.VERSION.SDK_INT >= 26) row.defaultFocusHighlightEnabled = false // the row shows it itself
        // Selected, because that also reaches the texts in the row.
        row.setOnFocusChangeListener { v, has ->
            v.isSelected = has
            if (has) onFocus()
        }
        row.setOnClickListener { onPress() }
        rows.addView(row)
    }

    /** Shows [row] in the middle of the list, without the scrolling that focus alone would do. */
    private fun focus(row: View) {
        row.requestFocus()
        scroll.post { scroll.scrollTo(0, row.top - (scroll.height - row.height) / 2) }
    }

    // ---- All channels ----

    private var channels: List<Channel> = emptyList()
    private var focusedChannel = 0
    private var guide: () -> Guide = { Guide.EMPTY }

    fun openChannels(
        channels: List<Channel>, current: Int, guide: () -> Guide, picture: (String) -> Bitmap?,
        onFocus: (Channel) -> Unit, onTune: (Int) -> Unit,
    ) {
        open(Page.CHANNELS, R.string.channels, R.string.hint_channels)
        this.channels = channels
        this.guide = guide
        this.picture = picture
        channels.forEachIndexed { i, channel ->
            val row = channelRow(channel)
            row.isActivated = i == current
            add(row, onFocus = {
                focusedChannel = i
                renderCard()
                onFocus(channel)
            }) { onTune(i) }
        }
        renderChannels()
        focus(rows.getChildAt(current))
    }

    private fun channelRow(channel: Channel): View = inflate(R.layout.guide_channel).apply {
        // Taller with a larger text size, unlike the guide's rows, which have to add up to its height.
        minimumHeight = layoutParams.height
        val gap = (3 * resources.displayMetrics.density).toInt()
        setPadding(paddingLeft, gap, paddingRight, gap)
        layoutParams = layoutParams.apply { height = LinearLayout.LayoutParams.WRAP_CONTENT }
        val logo = findViewById<ImageView>(R.id.logo)
        ChannelLogos.load(context, channel.name) { logo.setImageBitmap(it) }
    }

    /** Call regularly while open: programmes end. */
    fun tick() {
        if (isOpen && page == Page.CHANNELS) renderChannels()
    }

    private fun renderChannels() {
        val now = System.currentTimeMillis()
        val guide = guide()
        channels.forEachIndexed { i, channel ->
            val row = rows.getChildAt(i)
            val on = guide.at(channel.name, now)
            val label = "${i + 1}  ${channel.name}"
            row.findViewById<TextView>(R.id.title).setTextIfNew(on?.title ?: channel.name)
            row.findViewById<TextView>(R.id.detail).setTextIfNew(
                if (on == null) context.getString(R.string.channel_number, i + 1)
                else "$label  ·  " + context.getString(R.string.until, GuideTimes.clock(on.endMs))
            )
            row.findViewById<TimelineView>(R.id.progress).apply {
                visibility = if (on == null) GONE else VISIBLE
                on?.let { set(BarTimeline.fraction(now, it.startMs, it.endMs)) }
            }
        }
        renderCard()
    }

    fun pictureChanged(name: String) {
        if (isOpen && page == Page.CHANNELS && channels.getOrNull(focusedChannel)?.name == name) renderCard()
    }

    /** More about the focused channel, next to the list. */
    private fun renderCard() {
        val channel = channels.getOrNull(focusedChannel) ?: return
        val now = System.currentTimeMillis()
        val on = guide().at(channel.name, now)
        card.visibility = if (on == null) GONE else VISIBLE
        if (on == null) return
        showChannelPicture(card.findViewById(R.id.picture), card.findViewById(R.id.logo), channel.name, picture(channel.name))
        card.findViewById<TextView>(R.id.title).setTextIfNew(on.title)
        card.findViewById<TextView>(R.id.detail).apply {
            setTextIfNew(on.description ?: on.subTitle.orEmpty())
            visibility = if (text.isEmpty()) GONE else VISIBLE
        }
        val next = guide().next(channel.name, now)
        card.findViewById<TextView>(R.id.next).apply {
            setTextIfNew(next?.let { "${GuideTimes.clock(it.startMs)}  ${it.title}" }.orEmpty())
            visibility = if (next == null) GONE else VISIBLE
        }
    }

    // ---- Settings ----

    private val settings = ArrayList<Pair<Setting, View>>()

    /** [groups] by heading. */
    fun openSettings(groups: List<Pair<String, List<Setting>>>, focus: Setting? = null) {
        open(Page.SETTINGS, R.string.settings, R.string.hint_settings)
        settings.clear()
        for ((heading, group) in groups) {
            rows.addView(inflate(R.layout.panel_heading).apply { (this as TextView).text = heading })
            for (setting in group) {
                val row = inflate(R.layout.setting_row)
                settings += setting to row
                add(row, onFocus = ::refresh) { setting.press(); refresh() }
            }
        }
        refresh()
        val row = settings.firstOrNull { it.first === focus }?.second
        if (row == null) settings.first().second.requestFocus() else focus(row)
    }

    /** Shows the current values. */
    fun refresh() {
        if (page != Page.SETTINGS) return
        for ((setting, row) in settings) {
            val adjustable = row.isSelected && setting.adjust != null
            row.findViewById<TextView>(R.id.title).setTextIfNew(setting.label)
            row.findViewById<TextView>(R.id.value).setTextIfNew(setting.value())
            val arrows = if (adjustable) VISIBLE else INVISIBLE
            row.findViewById<View>(R.id.less).visibility = arrows
            row.findViewById<View>(R.id.more).visibility = if (setting.adjust == null) GONE else arrows
            row.findViewById<TextView>(R.id.detail).apply {
                val detail = if (row.isSelected) setting.detail() else ""
                setTextIfNew(detail)
                visibility = if (detail.isEmpty()) GONE else VISIBLE
            }
        }
    }

    // ---- Order of the channels, and which ones to hide ----

    private var order: MutableList<Channel> = ArrayList() // also the hidden ones
    private var hidden: Set<String> = emptySet()
    private var moving = -1
    private var onOrder: (List<Channel>) -> Unit = {}

    /**
     * OK picks a channel up, UP and DOWN move it, OK puts it down. LEFT and RIGHT hide it or show it again.
     * [onOrder] gets the visible channels after every change.
     */
    fun openOrder(onOrder: (List<Channel>) -> Unit) {
        open(Page.ORDER, R.string.arrange_channels, R.string.hint_order)
        this.onOrder = onOrder
        moving = -1
        order = ChannelOrder.all(context).toMutableList()
        hidden = ChannelOrder.hidden(context)
        val preset = inflate(R.layout.setting_row)
        add(preset, onFocus = ::renderOrder) { nextPreset(1) }
        order.indices.forEach { i ->
            val row = inflate(R.layout.order_row)
            add(row, onFocus = ::renderOrder) { if (moving == i) drop() else pickUp(i) }
        }
        renderOrder()
        rows.getChildAt(1).requestFocus()
    }

    private fun currentPreset(): ChannelOrder.Preset? = when (order) {
        StreamResolver.channels -> ChannelOrder.Preset.DEFAULT
        StreamResolver.channels.sortedBy { it.name.lowercase() } -> ChannelOrder.Preset.ALPHABETICAL
        else -> null
    }

    private fun nextPreset(direction: Int) {
        val presets = ChannelOrder.Preset.values()
        val next = presets[Math.floorMod((currentPreset()?.ordinal ?: -1) + direction, presets.size)]
        ChannelOrder.apply(context, next)
        order = ChannelOrder.all(context).toMutableList()
        renderOrder()
        onOrder(ChannelOrder.channels(context))
    }

    private fun pickUp(i: Int) {
        moving = i
        renderOrder()
    }

    private fun drop() {
        moving = -1
        ChannelOrder.save(context, order)
        renderOrder()
        onOrder(ChannelOrder.channels(context))
    }

    private fun toggleHidden(channel: Channel) {
        val next = if (channel.name in hidden) hidden - channel.name else hidden + channel.name
        if (order.all { it.name in next }) return // one has to stay
        hidden = next
        ChannelOrder.saveHidden(context, hidden)
        renderOrder()
        onOrder(ChannelOrder.channels(context))
    }

    private fun move(delta: Int) {
        val to = moving + delta
        if (to !in order.indices) return
        order.add(to, order.removeAt(moving))
        moving = to
        rows.getChildAt(1 + to).requestFocus()
        renderOrder()
    }

    private fun renderOrder() {
        if (page != Page.ORDER) return
        hint.setText(if (moving >= 0) R.string.hint_order_moving else R.string.hint_order)
        val preset = rows.getChildAt(0) ?: return
        preset.findViewById<TextView>(R.id.title).setText(R.string.order)
        preset.findViewById<TextView>(R.id.detail).setText(R.string.order_detail)
        preset.findViewById<TextView>(R.id.value).setText(currentPreset()?.label ?: R.string.order_custom)
        val arrows = if (preset.isSelected) VISIBLE else INVISIBLE
        preset.findViewById<View>(R.id.less).visibility = arrows
        preset.findViewById<View>(R.id.more).visibility = arrows
        var number = 0 // hidden channels have none
        order.forEachIndexed { i, channel ->
            val row = rows.getChildAt(1 + i) ?: return
            val shown = channel.name !in hidden
            row.isActivated = i == moving
            row.findViewById<TextView>(R.id.number).setTextIfNew(if (shown) "${++number}" else "")
            for (id in listOf(R.id.logo, R.id.title)) row.findViewById<View>(id).alpha = if (shown || row.isSelected) 1f else 0.5f
            val canHide = row.isSelected && moving < 0
            row.findViewById<TextView>(R.id.value).apply {
                setText(if (shown) R.string.channel_shown else R.string.channel_hidden)
                visibility = if (canHide || !shown) VISIBLE else GONE
            }
            for (id in listOf(R.id.less, R.id.more)) row.findViewById<View>(id).visibility = if (canHide) VISIBLE else GONE
            row.findViewById<TextView>(R.id.title).setTextIfNew(channel.name)
            row.findViewById<View>(R.id.move).visibility = if (i == moving) VISIBLE else GONE
            val logo = row.findViewById<ImageView>(R.id.logo)
            if (logo.tag != channel.name) {
                logo.tag = channel.name
                logo.setImageDrawable(null)
                ChannelLogos.load(context, channel.name) { if (logo.tag == channel.name) logo.setImageBitmap(it) }
            }
        }
    }

    // ---- Keys ----

    /** Returns false for keys that the focused row or the owner should handle. */
    fun onKey(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        if (moving >= 0) when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> { if (down) move(-1); return true }
            KeyEvent.KEYCODE_DPAD_DOWN -> { if (down) move(1); return true }
            KeyEvent.KEYCODE_BACK -> { if (down) drop(); return true }
        }
        if (event.keyCode != KeyEvent.KEYCODE_DPAD_LEFT && event.keyCode != KeyEvent.KEYCODE_DPAD_RIGHT) return false
        if (!down || moving >= 0) return true
        val direction = if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
        val focus = rows.focusedChild
        if (page == Page.ORDER) {
            val row = rows.indexOfChild(focus)
            if (row == 0) nextPreset(direction) else order.getOrNull(row - 1)?.let(::toggleHidden)
        }
        if (page == Page.SETTINGS) {
            settings.firstOrNull { it.second === focus }?.first?.adjust?.invoke(direction)
            refresh()
        }
        return true
    }

    private companion object {
        val EASE_OUT = PathInterpolator(0.16f, 1f, 0.3f, 1f)
    }
}
