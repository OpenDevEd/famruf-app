package net.famruf.main

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator

/**
 * „Mir geht es gut" as a slide-up control: the thumb has to be pushed from
 * the bottom of the track to the top. A tap, a brush or a pocket does not
 * trigger it; letting go before the top makes the thumb slide back.
 */
class SlideUpView @JvmOverloads constructor(
    ctx: Context, attrs: AttributeSet? = null,
) : View(ctx, attrs) {

    var label: String = "Mir geht es gut"
    var onSlid: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(27, 94, 32) }
    private val thumb = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val arrow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(27, 94, 32); textSize = 40 * density; textAlign = Paint.Align.CENTER
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 24 * density; textAlign = Paint.Align.CENTER; isFakeBoldText = true
    }
    private val hint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 255, 255, 255); textSize = 18 * density; textAlign = Paint.Align.CENTER
    }

    /** 0 = bottom, 1 = top. */
    private var pos = 0f
    private var dragging = false
    private var grabOffset = 0f
    private var done = false
    private val rect = RectF()

    private val thumbR get() = width * 0.38f
    private val travel get() = (height - 2 * thumbR - 2 * pad).coerceAtLeast(1f)
    private val pad get() = width * 0.08f
    private fun thumbY() = height - pad - thumbR - pos * travel

    override fun onDraw(c: Canvas) {
        val r = width / 2f
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        c.drawRoundRect(rect, r, r, track)
        val cx = width / 2f
        c.drawText(label, cx, pad + 2.2f * text.textSize, text)
        c.drawText("nach oben schieben", cx, pad + 3.4f * text.textSize, hint)
        val ty = thumbY()
        c.drawCircle(cx, ty, thumbR, thumb)
        c.drawText("↑", cx, ty + arrow.textSize * 0.35f, arrow)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (done || !isEnabled) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val ty = thumbY()
                if (Math.abs(e.y - ty) > thumbR * 1.3f) return false   // only the thumb can be grabbed
                dragging = true
                grabOffset = e.y - ty
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> if (dragging) {
                val y = e.y - grabOffset
                pos = ((height - pad - thumbR - y) / travel).coerceIn(0f, 1f)
                invalidate()
                if (pos >= 0.97f) {
                    done = true
                    dragging = false
                    pos = 1f
                    invalidate()
                    onSlid?.invoke()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) {
                dragging = false
                ValueAnimator.ofFloat(pos, 0f).apply {
                    duration = 250
                    interpolator = DecelerateInterpolator()
                    addUpdateListener { pos = it.animatedValue as Float; invalidate() }
                    start()
                }
            }
        }
        return true
    }
}
