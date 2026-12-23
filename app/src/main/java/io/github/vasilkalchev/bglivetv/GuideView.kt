package io.github.vasilkalchev.bglivetv

import android.content.Context
import android.text.format.DateFormat
import android.util.AttributeSet
import android.util.TypedValue
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat

/**
 * The schedule: what every channel shows at a chosen time, and one channel's programmes next to it.
 * The player keeps playing and recording behind it, dimmed so that the text stays readable.
 *
 * UP and DOWN change the channel and LEFT and RIGHT the time, like in the player. OK steps into the
 * channel's programmes, where OK switches to the one on air or sets a reminder for a later one.
 *
 * The rows are a fixed set of views that get new content as the selection moves, so a channel with
 * hundreds of programmes costs the same as one with ten.
 */
class GuideView(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {

    var onTune: (Int) -> Unit = {}
    var onClose: () -> Unit = {}

    val isOpen get() = visibility == VISIBLE

    private var channels: List<Channel> = emptyList()
    private var guide = Guide.EMPTY
    private var updating = false // a download may still bring a guide
    private var channel = 0
    private var firstRow = 0
    private var slot = 0L // 0 is now
    private var programme: Programme? = null // selected in the channel's programmes, or null while on the channels
    private var drawnMinute = 0L
    private var okDown = false

    private val clock: TextView
    private val timeScroll: HorizontalScrollView
    private val times: LinearLayout
    private val channelRows: LinearLayout
    private val day: View
    private val dayTitle: TextView
    private val dayDate: TextView
    private val dayScroll: View // only so that the rows in it keep their full height
    private val dayRows: LinearLayout
    private val dayEmpty: TextView
    private val hint: TextView
    private val message: TextView

    init {
        LayoutInflater.from(context).inflate(R.layout.guide, this, true)
        clock = findViewById(R.id.guide_clock)
        timeScroll = findViewById(R.id.guide_time_scroll)
        times = findViewById(R.id.guide_times)
        channelRows = findViewById(R.id.guide_channels)
        day = findViewById(R.id.guide_day)
        dayTitle = findViewById(R.id.guide_day_title)
        dayDate = findViewById(R.id.guide_day_date)
        dayRows = findViewById(R.id.guide_day_rows)
        dayEmpty = findViewById(R.id.guide_day_empty)
        hint = findViewById(R.id.guide_hint)
        message = findViewById(R.id.guide_message)
        timeScroll.isFocusable = false // the constructor ignores the layout's value; keys come through onKey
        dayScroll = findViewById(R.id.guide_day_scroll)
        dayScroll.isFocusable = false
        dayRows.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitDay() }
        channelRows.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) post { if (isOpen) render() }
        }
    }

    fun open(channels: List<Channel>, current: Int) {
        this.channels = channels
        channel = current
        firstRow = 0
        slot = 0
        programme = null
        okDown = false
        visibility = VISIBLE
        load()
    }

    fun close() {
        if (!isOpen) return
        visibility = GONE
        onClose()
    }

    private fun load() {
        updating = true
        GuideStore.open(context) { loaded, more ->
            guide = loaded
            updating = more
            if (isOpen) render()
        }
        render()
    }

    /** Call regularly while open: programmes end and times pass. */
    fun tick() {
        if (isOpen && System.currentTimeMillis() / 60_000 != drawnMinute) render()
    }

    // ---- Keys ----

    /** Returns false for keys the guide has no use for. */
    fun onKey(event: KeyEvent): Boolean {
        val code = event.keyCode
        val down = event.action == KeyEvent.ACTION_DOWN
        val confirm = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER ||
            code == KeyEvent.KEYCODE_NUMPAD_ENTER
        if (confirm) {
            // On release, and only for a press that began here, so no half of it reaches the player.
            if (down && event.repeatCount == 0) okDown = true
            if (!down && okDown) {
                okDown = false
                confirm()
            }
            return true
        }
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> if (down) move(-1)
            KeyEvent.KEYCODE_DPAD_DOWN -> if (down) move(1)
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> if (down) move(-PAGE)
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> if (down) move(PAGE)
            KeyEvent.KEYCODE_DPAD_LEFT -> if (down) {
                if (programme != null) leaveDay() else changeTime(-1)
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (down && programme == null) changeTime(1)
            KeyEvent.KEYCODE_BACK -> if (down) {
                if (programme != null) leaveDay() else close()
            }
            KeyEvent.KEYCODE_GUIDE -> if (down) close()
            KeyEvent.KEYCODE_INFO -> {} // the player's overlay is out of sight
            else -> return false
        }
        return true
    }

    private fun move(delta: Int) {
        val p = programme
        if (p == null) {
            channel = (channel + delta).coerceIn(channels.indices)
        } else {
            val list = guide.upcoming(name(), now())
            val i = list.indexOf(p).coerceAtLeast(0)
            programme = list.getOrNull((i + delta).coerceIn(0, (list.size - 1).coerceAtLeast(0)))
        }
        render()
    }

    private fun changeTime(delta: Int) {
        val all = listOf(0L) + GuideTimes.slots(now())
        slot = all[(all.indexOf(slot).coerceAtLeast(0) + delta).coerceIn(all.indices)]
        render()
    }

    private fun leaveDay() {
        programme = null
        render()
    }

    private fun confirm() {
        val now = now()
        if (!guide.hasAnyAfter(now)) {
            if (!updating) load()
            return
        }
        val p = programme
        when {
            p == null -> {
                val list = guide.upcoming(name(), now)
                if (list.isEmpty()) return onTune(channel)
                programme = selectedIn(list, now)
            }
            p.startMs <= now -> return onTune(channel)
            else -> Reminders.toggle(context, name(), p)
        }
        render()
    }

    // ---- Drawing ----

    private fun now() = System.currentTimeMillis()
    private fun name() = channels[channel].name

    /** The programme at the chosen time, or the first one after it. */
    private fun selectedIn(list: List<Programme>, now: Long): Programme {
        val time = if (slot == 0L) now else slot
        return guide.at(name(), time) ?: list.firstOrNull { it.startMs > time } ?: list.last()
    }

    private fun render() {
        val now = now()
        drawnMinute = now / 60_000
        if (slot <= now) slot = 0
        clock.text = GuideTimes.clock(now)

        val empty = !guide.hasAnyAfter(now)
        message.visibility = if (empty) VISIBLE else GONE
        val content = if (empty) GONE else VISIBLE
        listOf(timeScroll, channelRows, day).forEach { it.visibility = content }
        if (empty) {
            programme = null
            message.setText(if (updating) R.string.guide_loading else R.string.guide_failed)
            hint.setText(if (updating) R.string.guide_hint_loading else R.string.guide_hint_failed)
            return
        }

        val list = guide.upcoming(name(), now)
        // The selected programme may have ended, or a newer guide may have replaced it.
        programme = programme?.let { p ->
            list.firstOrNull { it.startMs == p.startMs } ?: list.firstOrNull { it.startMs >= p.startMs } ?: list.lastOrNull()
        }
        renderTimes(now)
        renderChannels(now)
        renderDay(list, now)
        hint.setText(
            when {
                programme != null -> R.string.guide_hint_day
                list.isEmpty() -> R.string.guide_hint_no_guide
                else -> R.string.guide_hint
            }
        )
    }

    private fun renderTimes(now: Long) {
        val slots = GuideTimes.slots(now)
        times.removeAllViews()
        var selected: View? = null
        fun add(text: String, time: Long) {
            val chip = LayoutInflater.from(context).inflate(R.layout.guide_time, times, false) as TextView
            chip.text = text
            chip.isActivated = time == slot
            if (time == slot) selected = chip
            times.addView(chip)
        }
        add(context.getString(R.string.guide_now), 0)
        var tomorrow = false
        for (s in slots) {
            if (!tomorrow && GuideTimes.daysAhead(s, now) == 1) {
                tomorrow = true
                times.addView(LayoutInflater.from(context).inflate(R.layout.guide_time_day, times, false))
            }
            add(GuideTimes.clock(s), s)
        }
        // Keep the neighbours in view, so it shows that there is more.
        timeScroll.post {
            selected?.let { timeScroll.scrollTo(it.left - (timeScroll.width - it.width) / 2, 0) }
        }
    }

    private fun renderChannels(now: Long) {
        if (channelRows.height == 0) return // not laid out yet; the layout listener renders again
        val rowHeight = rowHeight()
        val count = (channelRows.height / rowHeight).coerceIn(1, channels.size)
        fill(channelRows, count, R.layout.guide_channel)
        // Scroll only when the selection would leave, with one row to spare.
        val spare = if (count > 2) 1 else 0
        firstRow = firstRow.coerceIn(channel - count + 1 + spare, (channel - spare).coerceAtLeast(channel - count + 1 + spare))
            .coerceIn(0, channels.size - count)
        val time = if (slot == 0L) now else slot
        for (i in 0 until count) {
            val index = firstRow + i
            val row = channelRows.getChildAt(i)
            if (row.layoutParams.height != rowHeight) row.layoutParams = row.layoutParams.apply { height = rowHeight }
            val name = channels[index].name
            val p = guide.at(name, time)
            row.isSelected = index == channel && programme == null
            row.isActivated = index == channel && programme != null
            row.findViewById<TextView>(R.id.title).text = p?.title ?: context.getString(R.string.guide_none)
            row.findViewById<TextView>(R.id.title).alpha = if (p == null) 0.7f else 1f
            val label = "${index + 1}  $name"
            row.findViewById<TextView>(R.id.detail).text =
                if (p == null) label else "$label  ·  ${GuideTimes.clock(p.startMs)} – ${GuideTimes.clock(p.endMs)}"
            row.findViewById<View>(R.id.bell).visibility =
                if (p != null && Reminders.has(context, name, p)) VISIBLE else GONE
            showLogo(row.findViewById(R.id.logo), name)
        }
    }

    /** Grows with the TV's text size. Android enlarges small text more than large, so ask for the title's size. */
    private fun rowHeight(): Int {
        val metrics = resources.displayMetrics
        val title = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 17f, metrics)
        return (46 / 17f * title).toInt().coerceAtLeast((46 * metrics.density).toInt())
    }

    private fun showLogo(view: ImageView, name: String) {
        if (view.tag == name) return
        view.tag = name
        view.setImageDrawable(null)
        ChannelLogos.load(context, name) { if (view.tag == name) view.setImageBitmap(it) }
    }

    private fun renderDay(list: List<Programme>, now: Long) {
        dayTitle.text = name()
        dayEmpty.visibility = if (list.isEmpty()) VISIBLE else GONE
        dayRows.visibility = if (list.isEmpty()) GONE else VISIBLE
        if (list.isEmpty()) {
            dayDate.text = null
            return
        }
        val inDay = programme != null
        val selected = programme ?: selectedIn(list, now)
        val at = list.indexOf(selected)
        val first = (at - ROWS_BEFORE).coerceAtLeast(0)
        fill(dayRows, DAY_ROWS, R.layout.guide_programme)
        dayDate.text = dayName(list[first].startMs.coerceAtLeast(now), now)
        for (i in 0 until DAY_ROWS) {
            val row = dayRows.getChildAt(i)
            val p = list.getOrNull(first + i)
            row.visibility = if (p == null) GONE else VISIBLE
            if (p == null) continue
            val isSelected = p === selected
            val date = row.findViewById<TextView>(R.id.date)
            val newDay = i > 0 && GuideTimes.daysAhead(p.startMs, list[first + i - 1].startMs) > 0
            date.visibility = if (newDay) VISIBLE else GONE
            if (newDay) date.text = dayName(p.startMs, now)
            val box = row.findViewById<View>(R.id.programme)
            box.isSelected = isSelected && inDay
            box.isActivated = isSelected && !inDay
            row.findViewById<TextView>(R.id.time).text = GuideTimes.clock(p.startMs)
            row.findViewById<TextView>(R.id.title).apply {
                text = p.title
                maxLines = if (isSelected) 3 else 1
            }
            row.findViewById<TextView>(R.id.detail).apply {
                val description = if (isSelected) listOfNotNull(p.subTitle, p.description).joinToString("\n") else ""
                text = description
                maxLines = if (inDay) 8 else 3
                visibility = if (description.isEmpty()) GONE else VISIBLE
            }
            val reminded = Reminders.has(context, name(), p)
            row.findViewById<View>(R.id.bell).visibility = if (reminded) VISIBLE else GONE
            row.findViewById<TextView>(R.id.action).apply {
                visibility = if (isSelected && inDay) VISIBLE else GONE
                text = when {
                    p.startMs <= now -> context.getString(R.string.guide_ok_watch, name())
                    reminded -> context.getString(R.string.guide_ok_forget)
                    else -> context.getString(R.string.guide_ok_remind)
                }
            }
        }
    }

    /** Shortens the selected programme's description if it doesn't fit, and hides rows that only partly do. */
    private fun fitDay() {
        for (i in 0 until dayRows.childCount) {
            val row = dayRows.getChildAt(i)
            val overflow = row.bottom - dayScroll.height
            val box = row.findViewById<View>(R.id.programme)
            val selected = box.isSelected || box.isActivated
            row.alpha = if (overflow > 0 && !selected) 0f else 1f
            if (overflow <= 0 || !selected || row.visibility != VISIBLE) continue
            val detail = row.findViewById<TextView>(R.id.detail)
            val lines = detail.lineCount.coerceAtMost(detail.maxLines)
            val fitting = (lines - 1 - overflow / detail.lineHeight).coerceAtLeast(1)
            if (fitting < lines) detail.post { detail.maxLines = fitting }
        }
    }

    private fun dayName(time: Long, now: Long): String = when (GuideTimes.daysAhead(time, now)) {
        0 -> context.getString(R.string.guide_today)
        1 -> context.getString(R.string.guide_tomorrow)
        else -> {
            val locale = resources.configuration.locales[0]
            SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, "EEEEdMMMM"), locale).format(time)
        }
    }

    private fun fill(parent: ViewGroup, count: Int, layout: Int) {
        while (parent.childCount < count) LayoutInflater.from(context).inflate(layout, parent, true)
        while (parent.childCount > count) parent.removeViewAt(parent.childCount - 1)
    }

    private companion object {
        const val PAGE = 5
        const val ROWS_BEFORE = 2 // programmes to show above the selected one
        const val DAY_ROWS = 13 // more than fit
    }
}
