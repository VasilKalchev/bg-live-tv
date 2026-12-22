package io.github.vasilkalchev.bglivetv

import android.app.Activity
import android.os.Bundle
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale

/**
 * Arranges the channel list. OK picks a channel up, UP and DOWN move it, OK (or BACK) puts it down.
 * The order is saved on every drop and also renumbers the channels in the TV's channel app.
 * Returns RESULT_OK if the order changed.
 */
class ChannelOrderActivity : Activity() {
    private lateinit var list: LinearLayout
    private val rows = ArrayList<TextView>()
    private lateinit var order: MutableList<Channel>
    private lateinit var presetRow: TextView
    private var moving = -1
    private var changed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        order = ChannelOrder.channels(this).toMutableList()
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        list.addView(TextView(this).apply {
            text = "Channel order"
            setTextColor(WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            setPadding(dp(12), 0, dp(12), dp(4))
        })
        list.addView(TextView(this).apply {
            text = "OK picks a channel up, ▲ ▼ move it, OK puts it down.\n" +
                "The TV's channel list uses the same order. BACK closes."
            setTextColor(DIM)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(12), 0, dp(12), dp(12))
        })
        presetRow = row().apply { setOnClickListener { nextPreset() } }
        list.addView(presetRow)
        list.addView(header("Channels"))
        order.indices.forEach { i ->
            val r = row().apply { setOnClickListener { toggleMove(i) } }
            rows += r
            list.addView(r)
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = false
            addView(list)
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(0xFF101010.toInt())
            addView(scroll, FrameLayout.LayoutParams(dp(560), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                gravity = android.view.Gravity.CENTER_HORIZONTAL
            })
        })
        render()
        rows.firstOrNull()?.requestFocus()
    }

    /** OK on the preset row cycles through the presets: Default, A to Z. */
    private fun nextPreset() {
        drop()
        val presets = ChannelOrder.Preset.values()
        val now = currentPreset()
        val next = presets[((now?.ordinal ?: -1) + 1) % presets.size]
        ChannelOrder.apply(this, next)
        order = ChannelOrder.channels(this).toMutableList()
        changed = true
        render()
    }

    private fun currentPreset(): ChannelOrder.Preset? = when {
        order == StreamResolver.channels -> ChannelOrder.Preset.DEFAULT
        order == StreamResolver.channels.sortedBy { it.name.lowercase() } -> ChannelOrder.Preset.ALPHABETICAL
        else -> null
    }

    private fun toggleMove(i: Int) {
        if (moving == i) drop() else {
            drop()
            moving = i
            render()
        }
    }

    private fun drop() {
        if (moving < 0) return
        moving = -1
        ChannelOrder.save(this, order)
        render()
    }

    private fun move(delta: Int) {
        val to = moving + delta
        if (to !in order.indices) return
        order.add(to, order.removeAt(moving))
        moving = to
        changed = true
        render()
        rows[to].requestFocus()
    }

    private fun render() {
        presetRow.text = "Order:   ‹  ${currentPreset()?.label ?: "Custom"}  ›"
        rows.forEachIndexed { i, r ->
            val picked = i == moving
            r.text = String.format(Locale.ROOT, "%2d   %s%s", i + 1, if (picked) "⇅  " else "", order[i].name)
            if (picked) r.setBackgroundColor(0xFF1E88E5.toInt()) else r.setBackgroundResource(R.drawable.channel_item_bg)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && moving >= 0) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> { move(-1); return true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { move(1); return true }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> return true
                KeyEvent.KEYCODE_BACK -> { drop(); return true }
            }
        }
        if (event.action == KeyEvent.ACTION_DOWN && currentFocus === presetRow &&
            (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
        ) {
            nextPreset()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun finish() {
        drop()
        if (changed) {
            // Renumber the channels in the TV's channel app too.
            TvChannelSync.syncInBackground(this, updateChannels = true)
            setResult(RESULT_OK)
        }
        super.finish()
    }

    private fun row() = TextView(this).apply {
        setTextColor(WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        setBackgroundResource(R.drawable.channel_item_bg)
        isFocusable = true
        isFocusableInTouchMode = true
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
    }

    private fun header(text: String) = TextView(this).apply {
        this.text = text.uppercase(Locale.ROOT)
        setTextColor(DIM)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        letterSpacing = 0.1f
        setPadding(dp(12), dp(16), dp(12), dp(4))
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private companion object {
        const val WHITE = 0xFFFFFFFF.toInt()
        const val DIM = 0x99FFFFFF.toInt()
    }
}
