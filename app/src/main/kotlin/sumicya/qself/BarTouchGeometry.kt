// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

/** 一次 DOWN 只能转交一次；原生收到 CANCEL 后不能再把半条手势还给它。 */
internal class BarGesture {
    enum class Route { IDLE, TRACKING, BADGE, TAB, PAGE, DISCARD }

    var route = Route.IDLE
        private set

    fun start(badge: Boolean) {
        check(route == Route.IDLE)
        route = if (badge) Route.BADGE else Route.TRACKING
    }

    fun claim(tab: Boolean) {
        check(route == Route.TRACKING)
        route = if (tab) Route.TAB else Route.PAGE
    }

    /** 只在首次越过阈值时选方向。真正转交要等接收方接受 DOWN。 */
    fun dragRoute(dx: Float, dy: Float, slop: Int): Route = when {
        route != Route.TRACKING -> route
        verticalBarDrag(dx, dy, slop) -> Route.PAGE
        kotlin.math.abs(dx) > slop -> Route.TAB
        else -> Route.TRACKING
    }

    // 已发送原生 CANCEL 后，多指打断横拖时消费余下的事件，禁止提交或再次取消。
    fun interruptTab(): Boolean {
        if (route != Route.TAB) return false
        route = Route.DISCARD
        return true
    }

    fun finish(): Route = route.also { route = Route.IDLE }
}

/** DOWN 仍走原生点击；只把越过阈值的纵向拖动交还背后的原生滚动容器。 */
internal fun verticalBarDrag(dx: Float, dy: Float, slop: Int): Boolean =
    kotlin.math.abs(dy) > slop && kotlin.math.abs(dy) > kotlin.math.abs(dx)

/** 把整条手势平移进原生页的边界，保留所有后续位移和速度。 */
internal fun barTouchOffset(point: Float, size: Int): Float =
    if (size <= 2) 0f else point.coerceIn(1f, size - 1f) - point
