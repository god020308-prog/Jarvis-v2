package com.jarvis.ai

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.sin

/** Floating JARVIS orb. state: 0 idle, 1 listening, 2 thinking */
class OrbView(c: Context) : View(c) {
    var state = 0
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private var t = 0f
    private val anim = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 3000
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { t = it.animatedValue as Float; invalidate() }
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); anim.start() }
    override fun onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow() }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f; val r = width / 2f - 6f
        val color = when (state) { 1 -> Color.parseColor("#FFB300"); 2 -> Color.WHITE; else -> Color.parseColor("#00E5FF") }
        p.style = Paint.Style.FILL
        p.shader = RadialGradient(cx, cy, r, intArrayOf(0xAA00E5FF.toInt(), 0x2200B8D4, 0x00000000),
            floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, r, p)
        p.shader = null
        p.style = Paint.Style.STROKE
        p.color = color
        p.strokeWidth = 5f
        val rect = RectF(cx - r + 8, cy - r + 8, cx + r - 8, cy + r - 8)
        val speed = if (state == 2) 3f else 1f
        c.drawArc(rect, t * speed, 80f, false, p)
        c.drawArc(rect, t * speed + 180f, 80f, false, p)
        p.strokeWidth = 2f
        val pulse = if (state == 1) 1f + 0.15f * sin(t * 0.1f) else 1f
        c.drawCircle(cx, cy, r * 0.45f * pulse, p)
    }
}

/** Full-screen overlay where the user circles something with a finger. */
class CircleDrawView(c: Context, private val onDone: (RectF) -> Unit) : View(c) {
    private val path = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 8f; color = Color.parseColor("#00E5FF")
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val hint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 46f; textAlign = Paint.Align.CENTER
        setShadowLayer(8f, 0f, 0f, Color.BLACK)
    }
    private var drawing = false
    private var l = 0f; private var t = 0f; private var r = 0f; private var b = 0f

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.action) {
            MotionEvent.ACTION_DOWN -> {
                path.reset(); path.moveTo(e.x, e.y); drawing = true
                l = e.rawX; r = e.rawX; t = e.rawY; b = e.rawY
            }
            MotionEvent.ACTION_MOVE -> {
                path.lineTo(e.x, e.y)
                l = minOf(l, e.rawX); r = maxOf(r, e.rawX); t = minOf(t, e.rawY); b = maxOf(b, e.rawY)
            }
            MotionEvent.ACTION_UP -> {
                val pad = 30f
                onDone(RectF(l - pad, t - pad, r + pad, b + pad))
            }
        }
        invalidate()
        return true
    }

    override fun onDraw(c: Canvas) {
        if (!drawing) c.drawText("Jis cheez ko samajhna hai, uske chaaron taraf gola banayein", width / 2f, 220f, hint)
        else c.drawPath(path, paint)
    }
}
