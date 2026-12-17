// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.graphics.Matrix
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View

internal class MenuTouchTracker(private val root: View, private val canScroll: () -> Boolean = { false }) : View.OnTouchListener {
    private val tracked = ArrayList<java.lang.ref.WeakReference<View>>()
    private val active = ArrayList<View>()
    private val rects = ArrayList<MenuItemBounds>()
    private val matrix = Matrix()
    private val point = FloatArray(2)
    private var downRawX = 0f
    private var downRawY = 0f
    private var cancelled = false
    private var scrolling = false

    fun track(item: View) {
        if (tracked.none { it.get() === item }) tracked.add(java.lang.ref.WeakReference(item))
        item.setOnTouchListener(this)
    }

    fun clearItems() {
        tracked.mapNotNull { it.get() }.forEach { it.isPressed = false; it.setOnTouchListener(null) }
        tracked.clear(); active.clear(); rects.clear()
    }

    fun dispose() {
        clearItems()
        root.setOnTouchListener(null)
    }

    private fun snapshot() {
        active.clear(); rects.clear()
        val iterator = tracked.iterator()
        while (iterator.hasNext()) {
            val v = iterator.next().get()
            if (v == null) { iterator.remove(); continue }
            if (!v.isAttachedToWindow || v.visibility != View.VISIBLE || v.width <= 0 || v.height <= 0) continue
            matrix.reset(); v.transformMatrixToGlobal(matrix); root.transformMatrixToLocal(matrix)
            val bounds = RectF(0f, 0f, v.width.toFloat(), v.height.toFloat())
            matrix.mapRect(bounds)
            active.add(v); rects.add(MenuItemBounds(bounds.left, bounds.top, bounds.right, bounds.bottom))
        }
    }

    private fun localPoint(source: View, event: MotionEvent) {
        matrix.reset(); source.transformMatrixToGlobal(matrix); root.transformMatrixToLocal(matrix)
        point[0] = event.x; point[1] = event.y
        matrix.mapPoints(point)
    }

    private fun highlight(hit: Int) {
        active.forEachIndexed { index, view -> view.isPressed = index == hit }
    }

    override fun onTouch(source: View, event: MotionEvent): Boolean {
        val slop = android.view.ViewConfiguration.get(source.context).scaledTouchSlop
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX; downRawY = event.rawY
                cancelled = false; scrolling = false
                snapshot(); localPoint(source, event)
                val hit = hitMenuItemIndex(point[0], point[1], rects)
                highlight(hit)
                return hit >= 0 || source === root
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                cancelled = true; highlight(-1); return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount > 1) { cancelled = true; highlight(-1); return true }
                if (canScroll() && !scrolling && verticalBarDrag(event.rawX - downRawX, event.rawY - downRawY, slop)) {
                    scrolling = true; highlight(-1)
                    source.parent?.requestDisallowInterceptTouchEvent(false)
                    return false
                }
                if (!cancelled && !scrolling) {
                    if (!canScroll()) source.parent?.requestDisallowInterceptTouchEvent(true)
                    localPoint(source, event)
                    highlight(hitMenuItemIndex(point[0], point[1], rects))
                }
                return !scrolling
            }
            MotionEvent.ACTION_UP -> {
                localPoint(source, event)
                val hit = if (!cancelled && !scrolling) hitMenuItemIndex(point[0], point[1], rects) else -1
                highlight(-1)
                if (hit in active.indices && active[hit].getTag(0x51534447) == true) lastSelfRecallMs = System.currentTimeMillis()
                runCatching { if (hit in active.indices) active[hit].performClick() }.onFailure { log("菜单项点击失败", it) }
                return true
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_OUTSIDE -> {
                cancelled = true; highlight(-1); return true
            }
        }
        return false
    }
}

