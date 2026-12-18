// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import kotlin.math.min

/** 紧凑面板上限 360×520dp；屏幕/键盘边缘仍留出 16dp。 */
internal fun menuSize(width: Int, height: Int, density: Float): Pair<Int, Int> {
    val old = min((height * 0.62f).toInt().coerceAtLeast(0), (Miuix.SHEET_H_DP * density).toInt())
    return min((width - 2 * Miuix.GAP_L * density).toInt().coerceAtLeast(0), (Miuix.SHEET_W_DP * density).toInt()) to
        min(old + (Miuix.SHEET_HEAD_DP * density).toInt(), (height - 2 * Miuix.GAP_L * density).toInt().coerceAtLeast(0))
}

/** 坐标均为去除系统栏/键盘后的安全区；狭矮窗口允许覆盖入口，但不越界。 */
internal data class MenuPlacement(val left: Int, val top: Int, val width: Int, val height: Int)
/** 把长 [len] 的块从 [start] 摆起，夹在 [0, size] 内、两边各留 [margin]。屏幕过窄时区间为空，下界先跟上界取大。 */
private fun fitStart(start: Int, len: Int, size: Int, margin: Int): Int {
    val low = min(margin, size.coerceAtLeast(0))
    return start.coerceIn(low, (size - len - margin).coerceAtLeast(low))
}

internal fun menuPlacement(width: Int, height: Int, left: Int, top: Int, right: Int, bottom: Int,
    density: Float): MenuPlacement {
    val (w, limit) = menuSize(width, height, density)
    val margin = (Miuix.GAP_L * density).toInt()
    val gap = (Miuix.GAP_M * density).toInt()
    val above = (top - gap - margin).coerceAtLeast(0)
    val below = (height - bottom - gap - margin).coerceAtLeast(0)
    val room = maxOf(above, below)
    val h = if (room >= (Miuix.SHEET_ROOM_DP * density).toInt()) min(limit, room) else limit
    val x = fitStart((left + right - w) / 2, w, width, margin)
    val y = fitStart(if (above >= below) top - gap - h else bottom + gap, h, height, margin)
    return MenuPlacement(x, y, w, h)
}

/** 明确的三线菜单，替换 Android 自带的小扳手图标；支持深浅色自动取色与 setTintList。 */

/** 面板内只用轻量状态填色，不逐项重复采样玻璃或叠加水波纹/缩放；危险动作使用警示底色。 */
/** 开关胶囊内的滑块中心；进度 0..1 从左端连续移动到右端。 */
internal fun switchThumbCenterX(left: Float, width: Float, height: Float, progress: Float): Float {
    val inset = height * 0.08f
    val radius = (height - inset * 2f) / 2f
    val travel = (width - inset * 2f - radius * 2f).coerceAtLeast(0f)
    return left + inset + radius + travel * progress.coerceIn(0f, 1f)
}

internal fun dangerousMenuItem(tag: String?, title: String?): Boolean =
    tag == "DelMenuItem" || tag == "RevokeMenuItem" || title == "删除" || title == "撤回" || title == "结束进程"

internal data class MenuItemBounds(val left: Float, val top: Float, val right: Float, val bottom: Float)

internal fun hitMenuItemIndex(x: Float, y: Float, rects: List<MenuItemBounds>): Int =
    if (!x.isFinite() || !y.isFinite()) -1
    else rects.indexOfFirst { x >= it.left && x < it.right && y >= it.top && y < it.bottom }
