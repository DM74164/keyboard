package com.bg5jum.dualkeyboard.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.bg5jum.dualkeyboard.hid.MouseButton
import com.bg5jum.dualkeyboard.input.InputController
import kotlin.math.hypot
import kotlin.math.min

/**
 * 触控板手势：
 *  - 单指滑动：移动指针（按速度做与屏幕刷新率无关的指针加速）
 *  - 单指轻点：左键；双指轻点：右键
 *  - 双指滑动：滚动（自然滚动方向）
 */
@SuppressLint("ViewConstructor")
class TouchpadView(context: Context, private val input: InputController) : View(context) {

    var sensitivity = 1.0f
    var scrollSpeed = 1.0f
    var naturalScroll = true
    var tapToClick = true

    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val scrollStepPx = 18 * density

    private var downTime = 0L
    private var lastMoveTime = 0L
    private var maxPointers = 0
    private var travelled = 0f
    private var lastX = 0f
    private var lastY = 0f

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2A2B2F") }
    private val hint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#80FFFFFF"); textAlign = Paint.Align.CENTER; textSize = 14 * density
    }
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        canvas.drawRoundRect(rect, 12 * density, 12 * density, bg)
        val fullHint = "触控板：单指移动 · 轻点左键 · 双指轻点右键 · 双指滑动滚动"
        val shortHint = "触控板：单指移动/轻点左键 · 双指右键/滚动"
        val maxW = (width - 24 * density).coerceAtLeast(1f)
        hint.textSize = 14 * density
        val text = if (hint.measureText(fullHint) <= maxW) fullHint else shortHint
        val tw = hint.measureText(text)
        if (tw > maxW) hint.textSize = (14 * density * (maxW / tw)).coerceAtLeast(10 * density)
        canvas.drawText(text, width / 2f, height / 2f, hint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downTime = e.eventTime; lastMoveTime = e.eventTime
                maxPointers = 1; travelled = 0f
                resetAnchor(e, -1)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                maxPointers = maxOf(maxPointers, e.pointerCount)
                lastMoveTime = e.eventTime
                resetAnchor(e, -1)
            }
            MotionEvent.ACTION_POINTER_UP -> {
                lastMoveTime = e.eventTime
                resetAnchor(e, e.actionIndex)
            }
            MotionEvent.ACTION_MOVE -> {
                val (x, y) = centroid(e, -1)
                val dx = x - lastX; val dy = y - lastY
                val dtMs = (e.eventTime - lastMoveTime).coerceIn(4L, 100L)
                lastX = x; lastY = y; lastMoveTime = e.eventTime
                travelled += hypot(dx, dy)
                if (travelled < slop) return true
                if (e.pointerCount == 1 && maxPointers == 1) {
                    val dpDx = dx / density; val dpDy = dy / density
                    // 归一化到 60Hz（16.67ms）参考帧率，保证 60/120/144Hz 屏幕加速手感一致
                    val speedRef = hypot(dpDx, dpDy) * (16.67f / dtMs)
                    val accel = 1f + min(speedRef * 0.12f, 2.5f)
                    input.move(dpDx * accel * sensitivity * 1.4f, dpDy * accel * sensitivity * 1.4f)
                } else if (e.pointerCount >= 2) {
                    val dir = if (naturalScroll) 1f else -1f
                    val step = (scrollStepPx / scrollSpeed.coerceIn(0.4f, 2.5f)).coerceAtLeast(1f)
                    input.scroll(dir * dy / step, -dir * dx / step)
                }
            }
            MotionEvent.ACTION_UP -> {
                val quick = e.eventTime - downTime < TAP_MS
                if (tapToClick && quick && travelled < slop) {
                    input.click(if (maxPointers >= 2) MouseButton.RIGHT else MouseButton.LEFT)
                }
                resetGesture()
            }
            MotionEvent.ACTION_CANCEL -> resetGesture()
        }
        return true
    }

    private fun resetGesture() {
        maxPointers = 0
        travelled = 0f
    }

    /** 手指数量变化时重置参考点，避免指针跳动。excluded 为正在抬起的手指。 */
    private fun resetAnchor(e: MotionEvent, excluded: Int) {
        val (x, y) = centroid(e, excluded); lastX = x; lastY = y
    }

    private fun centroid(e: MotionEvent, excluded: Int): Pair<Float, Float> {
        var sx = 0f; var sy = 0f; var n = 0
        for (i in 0 until e.pointerCount) {
            if (i == excluded) continue
            sx += e.getX(i); sy += e.getY(i); n++
        }
        return if (n == 0) lastX to lastY else sx / n to sy / n
    }

    companion object { private const val TAP_MS = 220L }
}
