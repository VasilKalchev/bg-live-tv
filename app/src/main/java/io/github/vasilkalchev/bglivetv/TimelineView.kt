package io.github.vasilkalchev.bglivetv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View

/**
 * How far something is. A plain line in lists; with [large] the bar over the video, which also shows
 * what is saved and where live is, and has a [knob] where playback is. The knob gets a ring with the
 * focus, because LEFT and RIGHT seek then.
 */
class TimelineView(context: Context, attrs: AttributeSet?) : View(context, attrs) {

    var large = false
    var knob = false
        set(value) {
            if (field != value) invalidate()
            field = value
        }
    private var played = 0f
    private var savedFrom = 0f
    private var savedTo = 0f
    private var live: Float? = null

    private val density = resources.displayMetrics.density
    private fun paint(colorId: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(colorId) }
    private val track = paint(R.color.track)
    private val saved = paint(R.color.track_saved)
    private val missed = paint(R.color.track_missed)
    private val white = paint(R.color.text)
    private val accent = paint(R.color.accent)
    private val label = paint(R.color.text).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
        textAlign = Paint.Align.CENTER
    }
    private val liveText = context.getString(R.string.live)

    fun set(played: Float) = set(played, 0f, 0f, null)

    fun set(t: BarTimeline?) = if (t == null) set(0f) else set(t.played, t.savedFrom, t.savedTo, t.live)

    private fun set(played: Float, savedFrom: Float, savedTo: Float, live: Float?) {
        if (played == this.played && savedFrom == this.savedFrom && savedTo == this.savedTo && live == this.live) return
        this.played = played
        this.savedFrom = savedFrom
        this.savedTo = savedTo
        this.live = live
        invalidate()
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previous: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previous)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (large) drawLarge(canvas) else {
            val h = height.toFloat()
            canvas.drawRoundRect(0f, 0f, width.toFloat(), h, h / 2, h / 2, track)
            if (played > 0f) canvas.drawRoundRect(0f, 0f, (width * played).coerceAtLeast(h), h, h / 2, h / 2, white)
        }
    }

    private fun drawLarge(canvas: Canvas) {
        val h = (if (isFocused) 8 else 6) * density
        // The knob stays inside the view at both ends. Above the line is room for the "Live" label.
        val left = KNOB_FOCUSED_DP * density
        val w = width - 2 * left
        val y = height - 13 * density
        fun line(from: Float, to: Float, paint: Paint) {
            if (to > from) canvas.drawRect(left + w * from, y - h / 2, left + w * to, y + h / 2, paint)
        }
        line(0f, 1f, track)
        line(0f, minOf(played, savedFrom), missed)
        line(savedFrom, played, accent)
        line(maxOf(played, savedFrom), savedTo, saved)
        live?.let {
            val x = left + w * it
            val half = label.measureText(liveText) / 2
            canvas.drawRect(x - density, y - 13 * density, x + density, y + h / 2, white)
            canvas.drawText(liveText, x.coerceIn(half, maxOf(half, width - half)), y - 15 * density, label)
        }
        if (!knob) return
        val x = left + w * played
        if (isFocused) {
            canvas.drawCircle(x, y, KNOB_FOCUSED_DP * density, white)
            canvas.drawCircle(x, y, 7 * density, accent)
        } else {
            canvas.drawCircle(x, y, 7 * density, white)
        }
    }

    private companion object {
        const val KNOB_FOCUSED_DP = 11
    }
}
