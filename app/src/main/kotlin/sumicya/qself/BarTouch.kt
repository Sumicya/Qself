// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.graphics.Matrix
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import sumicya.qself.BarGesture.Route

internal class BarTouch(private val bar: ViewGroup) {
    // 一次按下只持有一份快照。MotionEvent 会被 Android 回收复用，不能拿它当手势身份。
    private class Stroke(val owner: ViewGroup, val page: ViewGroup?, event: MotionEvent, badge: Boolean) {
        val down = MotionEvent.obtain(event)
        val gesture = BarGesture().apply { start(badge) }
        var offsetX = 0f
        var offsetY = 0f
    }
    private var active: Stroke? = null
    private val matrix = Matrix()
    private val xy = FloatArray(2)
    private val slop = android.view.ViewConfiguration.get(bar.context).scaledTouchSlop

    private fun point(source: View, dest: View, x: Float, y: Float): FloatArray {
        matrix.between(source, dest)
        xy[0] = x; xy[1] = y
        matrix.mapPoints(xy)
        return xy
    }
    private fun contains(source: View, dest: View, event: MotionEvent): Boolean {
        val p = point(source, dest, event.x, event.y)
        return p[0] >= 0 && p[0] < dest.width && p[1] >= 0 && p[1] < dest.height
    }
    private fun Stroke.send(event: MotionEvent, terminal: Boolean = false): Boolean {
        val dest = page ?: return false
        matrix.between(owner, dest)
        val copy = MotionEvent.obtain(event)
        return try {
            copy.transform(matrix)
            copy.offsetLocation(offsetX, offsetY)
            if (terminal) finish()
            dest.dispatchTouchEvent(copy)
        } finally { copy.recycle() }
    }
    private inline fun cancelCopy(event: MotionEvent, dispatch: (MotionEvent) -> Unit) {
        val copy = MotionEvent.obtain(event)
        try { copy.action = MotionEvent.ACTION_CANCEL; dispatch(copy) } finally { copy.recycle() }
    }
    fun dispatch(source: ViewGroup, event: MotionEvent, native: (MotionEvent) -> Boolean): Boolean {
        val host = bar.parent as? ViewGroup ?: run { cancel(); return native(event) }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            cancel()
            if (!on("玻璃底栏") || active != null) return native(event)
            // 宿主先正常向胶囊分发；胶囊内部由自己的钩子跟踪，不拦设置按钮/浮层。
            if (source === host && contains(host, bar, event)) return native(event)
            // 徽标仍原生拖动/长按，但 DOWN 的视觉反馈不再漏掉。
            var nativeBadge = false
            if (source === bar) {
                fun badgeHit(view: View): Boolean {
                    if (!view.isShown || !contains(bar, view, event)) return false
                    if (generateSequence<Class<*>>(view.javaClass) { it.superclass }
                        .any { it.name == "com.tencent.mobileqq.quibadge.QUIBadge" }) return true
                    return view is ViewGroup && (0 until view.childCount).any { badgeHit(view.getChildAt(it)) }
                }
                nativeBadge = badgeHit(bar)
            }
            // 内容页可能在重进首页时被换掉，每条手势只在按下时绑定一次。
            val pager = nativeBarContent?.invoke(bar)?.takeIf { it.isShown && it.parent === host }
            if (source === host) {
                if (pager == null || contains(host, pager, event)) return native(event)
                if (point(host, bar, event.x, event.y)[1] < 0) return native(event)
                for (i in host.indexOfChild(pager) + 1 until host.childCount) {
                    val child = host.getChildAt(i)
                    if (child !== bar && child.isShown && contains(host, child, event))
                        return native(event)
                }
            }
            active = Stroke(source, pager, event, nativeBadge)
            if (source === bar) (bar.background as? Glass)?.kernelTouchDown(event.x)
        }
        val stroke = active?.takeIf { it.owner === source } ?: return native(event)
        val gesture = stroke.gesture
        val first = stroke.down
        val dest = stroke.page
        if (!on("玻璃底栏") || (gesture.route == Route.PAGE && (dest?.parent !== host || !dest.isShown))) {
            cancel()
            return true
        }
        val up = event.actionMasked == MotionEvent.ACTION_UP
        val terminal = up || event.actionMasked == MotionEvent.ACTION_CANCEL
        val glass = bar.background as? Glass
        val move = event.actionMasked == MotionEvent.ACTION_MOVE
        val pointerDown = event.actionMasked == MotionEvent.ACTION_POINTER_DOWN
        when (gesture.route) {
            Route.BADGE -> {
                if (terminal) stroke.finish()
                val handled = native(event)
                if (!handled && event.actionMasked == MotionEvent.ACTION_DOWN) stroke.finish()
                return handled
            }
            Route.PAGE -> { stroke.send(event, terminal); return true }
            Route.TAB -> {
                if (pointerDown && gesture.interruptTab()) glass?.endKernelDrag(false)
                if (move) glass?.dragKernel(event.x)
                if (terminal) stroke.finish(commit = up)
                return true
            }
            Route.DISCARD -> { if (terminal) stroke.finish(); return true }
            Route.IDLE -> return true
            Route.TRACKING -> if (pointerDown) { stroke.finish(); return native(event) }
        }
        if (move) {
            val target = gesture.dragRoute(event.x - first.x, event.y - first.y, slop)
            if (target == Route.TAB) {
                if (source !== bar || glass?.beginKernelDrag(first.x) != true) {
                    stroke.finish()
                    return native(event)
                }
                if (active !== stroke) return true
                gesture.claim(tab = true)
                host.requestDisallowInterceptTouchEvent(true)
                cancelCopy(event) { native(it) }
                // 原生 CANCEL 可以同步卸载底栏并回收 down，不能再落入纵拖或原生分支。
                if (active === stroke && gesture.route == Route.TAB) glass.dragKernel(event.x)
                return true
            }
            if (target == Route.PAGE && dest != null && dest.parent === host && dest.isShown) {
                val anchor = point(source, dest, first.x, first.y)
                stroke.offsetX = barTouchOffset(anchor[0], dest.width)
                stroke.offsetY = barTouchOffset(anchor[1], dest.height)
                val accepted = stroke.send(first)
                if (active !== stroke) {
                    if (accepted) cancelCopy(event) { stroke.send(it) }
                    return true
                }
                if (!accepted) {
                    stroke.finish()
                    return native(event)
                }
                gesture.claim(tab = false)
                glass?.kernelTouchEnd()
                host.requestDisallowInterceptTouchEvent(true)
                cancelCopy(event) { native(it) }
                if (active === stroke) stroke.send(event)
                return true
            }
        }
        if (source === bar && up) {
            val count = (bar.getChildAt(0) as? ViewGroup)?.let { strip ->
                (0 until strip.childCount).count { strip.getChildAt(it).visibility == View.VISIBLE }
            } ?: 0
            val rtl = bar.layoutDirection == View.LAYOUT_DIRECTION_RTL
            val sameTab = kernelIndex(event.x/bar.dp,bar.width/bar.dp,count,rtl) ==
                kernelIndex(first.x/bar.dp,bar.width/bar.dp,count,rtl)
            val commit = sameTab && event.x in 0f..bar.width.toFloat() && event.y in 0f..bar.height.toFloat()
            stroke.finish(commit) { cancelCopy(event) { native(it) } }
            return true
        }
        if (terminal) stroke.finish()
        native(event)
        return true
    }
    private inline fun Stroke.finish(commit: Boolean = false, beforeClick: () -> Unit = {}) {
        if (active !== this) return
        active = null
        val route = gesture.finish()
        down.recycle()
        if (route == Route.PAGE || route == Route.TAB || route == Route.DISCARD)
            bar.parent?.requestDisallowInterceptTouchEvent(false)
        val glass = bar.background as? Glass
        beforeClick()
        if (active != null || bar.background !== glass) return
        when (route) {
            Route.TAB -> glass?.endKernelDrag(commit)
            Route.TRACKING, Route.BADGE -> glass?.kernelTouchEnd(commit)
            else -> Unit
        }
    }
    fun cancel() {
        val stroke = active ?: return
        when (stroke.gesture.route) {
            Route.PAGE -> cancelCopy(stroke.down) { stroke.send(it, terminal = true) }
            Route.BADGE, Route.TRACKING -> cancelCopy(stroke.down) {
                stroke.finish()
                stroke.owner.dispatchTouchEvent(it)
            }
            else -> stroke.finish()
        }
    }
}

internal val barTouchHosts = WeakHashMap<ViewGroup, WeakReference<ViewGroup>>()
