package app.gloam.browser

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator

/**
 * A small custom on/off toggle used by Gloam settings rows. Drawn entirely in
 * code (no appcompat/Material dependency) so the switch matches the Blue Hour
 * palette: a rounded track that fills with the accent when on and a disc that
 * slides across with a short animation.
 *
 * Developed by Ayush Gupta · © 2026 Ayush Gupta
 */
class GloamToggle @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private fun dp(v: Int): Float = v * density

    private val trackWidth = dp(46)
    private val trackHeight = dp(26)
    private val thumbRadius = dp(9)
    private val inset = dp(3)

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    /** 0f = off, 1f = on; drives the thumb position and track blend. */
    private var position = 0f
    private var animator: ValueAnimator? = null

    var isOn: Boolean = false
        private set

    private var listener: ((Boolean) -> Unit)? = null

    init {
        isClickable = true
        isFocusable = true
        contentDescription = null
        setOnClickListener { toggle() }
    }

    fun setOnToggleListener(listener: (Boolean) -> Unit) {
        this.listener = listener
    }

    /** Set the state without firing the listener (used when seeding a row). */
    fun setOn(value: Boolean) {
        isOn = value
        position = if (value) 1f else 0f
        animator?.cancel()
        invalidate()
    }

    fun toggle() {
        val next = !isOn
        isOn = next
        animateTo(if (next) 1f else 0f)
        listener?.invoke(isOn)
    }

    private fun animateTo(target: Float) {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(position, target).apply {
            duration = 160
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener {
                position = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(trackWidth.toInt(), trackHeight.toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val r = trackHeight / 2f
        rect.set(0f, 0f, trackWidth, trackHeight)
        // Track: muted when off, accent when on.
        val off = Color.parseColor(GloamUi.ELEVATED_HIGH)
        val on = Color.parseColor(GloamUi.VIOLET)
        trackPaint.color = blend(off, on, position)
        canvas.drawRoundRect(rect, r, r, trackPaint)

        // Thumb slides from left to right.
        val minX = inset + thumbRadius
        val maxX = trackWidth - inset - thumbRadius
        val cx = minX + (maxX - minX) * position
        thumbPaint.color = Color.parseColor(
            if (position > 0.5f) GloamUi.TEXT else GloamUi.TEXT_SECONDARY
        )
        canvas.drawCircle(cx, trackHeight / 2f, thumbRadius, thumbPaint)
    }

    private fun blend(from: Int, to: Int, ratio: Float): Int {
        val inv = 1f - ratio.coerceIn(0f, 1f)
        return Color.rgb(
            (Color.red(from) * inv + Color.red(to) * ratio).toInt().coerceIn(0, 255),
            (Color.green(from) * inv + Color.green(to) * ratio).toInt().coerceIn(0, 255),
            (Color.blue(from) * inv + Color.blue(to) * ratio).toInt().coerceIn(0, 255)
        )
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }
}
