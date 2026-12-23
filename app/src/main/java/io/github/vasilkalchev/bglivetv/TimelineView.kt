package io.github.vasilkalchev.bglivetv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

/**
 * How far something is. A plain line in lists; with [large] the bar over the video, which has a
 * [knob] where playback is. That gets a ring with the focus, because LEFT and RIGHT seek then.
 */
class TimelineView(context: Context, attrs: AttributeSet?) : View(context, attrs) {

    var large = false
    var knob = false
        set(value) {
            if (field != value) invalidate()
            field = value
        }
    private var played = 0f
    private var aired = 0f

    private val density = resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.track) }
    private val airedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.track_aired) }
    private val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.text) }
    private val accent = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.accent) }

    fun set(played: Float, aired: Float = played) {
        if (played == this.played && aired == this.aired) return
        this.played = played
        this.aired = aired
        invalidate()
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previous: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previous)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val h = when {
            !large -> height.toFloat()
            isFocused -> 8 * density
            else -> 6 * density
        }
        // The knob stays inside the view at both ends.
        val inset = if (large) KNOB_FOCUSED_DP * density else 0f
        val left = paddingLeft + inset
        val w = width - paddingRight - inset - left
        val top = (height - h) / 2
        fun line(to: Float, paint: Paint) {
            if (to > 0f) canvas.drawRoundRect(left, top, left + (w * to).coerceAtLeast(h), top + h, h / 2, h / 2, paint)
        }
        line(1f, track)
        if (aired > played) line(aired, airedPaint)
        line(played, if (large) accent else white)
        if (!knob) return
        val x = left + w * played
        if (isFocused) {
            canvas.drawCircle(x, height / 2f, KNOB_FOCUSED_DP * density, white)
            canvas.drawCircle(x, height / 2f, 7 * density, accent)
        } else {
            canvas.drawCircle(x, height / 2f, 7 * density, white)
        }
    }

    private companion object {
        const val KNOB_FOCUSED_DP = 11
    }
}
