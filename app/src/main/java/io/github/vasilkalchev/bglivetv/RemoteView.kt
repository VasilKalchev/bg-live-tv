package io.github.vasilkalchev.bglivetv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/** The arrows and OK button of a TV remote. Buttons that were [used][markUsed] are drawn in red. */
class RemoteView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    enum class Button(val angle: Float) { UP(0f), RIGHT(90f), DOWN(180f), LEFT(270f), OK(0f) }

    private val used = HashSet<Button>()
    private val accent = context.getColor(R.color.accent)
    private val density = resources.displayMetrics.density
    private val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2B2B2B.toInt() }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3 * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val chevron = Path()

    val anyUsed get() = used.isNotEmpty()

    fun markUsed(button: Button) {
        if (used.add(button)) invalidate()
    }

    fun reset() {
        used.clear()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = min(cx, cy)
        canvas.drawCircle(cx, cy, r, body)
        val size = r * 0.13f
        chevron.rewind()
        chevron.moveTo(cx - size, cy - r * 0.74f + size / 2)
        chevron.lineTo(cx, cy - r * 0.74f - size / 2)
        chevron.lineTo(cx + size, cy - r * 0.74f + size / 2)
        for (b in Button.values()) {
            if (b == Button.OK) continue
            line.color = if (b in used) accent else Color.WHITE
            canvas.save()
            canvas.rotate(b.angle, cx, cy)
            canvas.drawPath(chevron, line)
            canvas.restore()
        }
        fill.color = if (Button.OK in used) accent else 0xFF4A4A4A.toInt()
        canvas.drawCircle(cx, cy, r * 0.45f, fill)
        label.textSize = r * 0.32f
        canvas.drawText("OK", cx, cy - (label.ascent() + label.descent()) / 2, label)
    }
}
