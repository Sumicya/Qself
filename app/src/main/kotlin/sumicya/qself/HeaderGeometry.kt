// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.graphics.Rect
import kotlin.math.roundToInt

/**
 * 标题栏几何：三颗胶囊的位置与文字区，纯整数运算，没有 View、没有反射。
 *
 * 为什么单独成文件：这是整个外观模块里唯一一块能离线验证的算法——给定宽高、密度、
 * 右侧按钮数、标题宽度，产出三颗胶囊的矩形。ProtoTest 对它做边界断言（单按钮、
 * 双按钮、偏移、无右侧、真实设备尺寸），所以它必须不依赖任何 Android 对象，
 * 才能被单测直接调用。
 *
 * 依据：NagramXF ActionBar.setupGlass(p=6dp, s=46dp, r=23dp) 与
 * ChatAvatarContainer.getVisualWidth(+64dp/+30dp)。
 *
 * 顶部安全区换算（reducedSafeTop）也放这里：它决定胶囊整体下移多少，和几何同源。
 * 判据：本文件不出现 View、不出现反射，只吃整数与密度——所以单测能直接调。
 * 边数：输入四项（宽、高、密度、按钮数），输出三颗胶囊矩形，无隐藏入参。
 * 失败语义：全部是纯函数，入参非正时返回空矩形，由调用方跳过绘制。
 */

// ---- 聊天顶栏：照 NagramXF ActionBar.setupGlass + ChatAvatarContainer 三胶囊布局（左返回、中 42dp 头像+左对齐标题副标题、右操作）。

internal data class PillBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    fun width(): Int = right - left
    fun height(): Int = bottom - top
    fun centerX(): Int = (left + right) / 2
    fun centerY(): Int = (top + bottom) / 2
    fun isEmpty(): Boolean = left >= right || top >= bottom

    /** 写进已有的 Rect。热路径（顶栏每次布局都调）上不要每次 new 一个。 */
    fun intoRect(out: Rect): Rect {
        out.set(left, top, right, bottom)
        return out
    }

}

internal data class NagramHeaderLayout(
    val leftPill: PillBox,
    val centerPill: PillBox,
    val rightPill: PillBox,
    val avatarLeft: Int,
    val avatarTop: Int,
    val avatarSize: Int,
    val textLeft: Int,
    val textRight: Int,
)

/** NagramXF ActionBar.setupGlass(p=6dp, s=46dp, r=23dp) 与 ChatAvatarContainer.getVisualWidth(+64dp/+30dp)。 */
internal fun nagramHeaderLayout(
    width: Int,
    height: Int,
    density: Float,
    unreadWidth: Int,
    rightCount: Int,
    titleWidth: Int,
    subtitleWidth: Int,
    hasAvatar: Boolean = true,
    topOffsetDp: Float = Float.NaN,
): NagramHeaderLayout {
    val p = (Miuix.HEADER_PAD_DP * density).roundToInt()
    val s = (Miuix.HEADER_PILL_W_DP * density).roundToInt()
    val pillTop = if (topOffsetDp.isFinite()) (topOffsetDp * density).roundToInt()
        else ((height - s) / 2).coerceAtLeast(0)
    val pillBottom = pillTop + s
    val leftW = if (unreadWidth > 0) maxOf(s, (Miuix.HEADER_BTN_MIN_DP * density).roundToInt() + unreadWidth + (Miuix.HEADER_UNREAD_GAP_DP * density).roundToInt()) else s
    val leftPill = PillBox(p, pillTop, (p + leftW).coerceAtMost(width.coerceAtLeast(0)), pillBottom)
    val rightW = when {
        rightCount <= 0 -> 0
        rightCount == 1 -> s
        else -> (Miuix.GAP_M * density).roundToInt() + rightCount * (Miuix.HEADER_BTN_W_DP * density).roundToInt()
    }
    val rightPill = if (rightW > 0) {
        val rRight = (width - p).coerceAtLeast(0)
        val rLeft = (rRight - rightW).coerceAtLeast(leftPill.right + p)
        PillBox(rLeft, pillTop, rRight, pillBottom)
    } else PillBox(width, pillTop, width, pillBottom)
    val availLeft = leftPill.right + p
    val availRight = (if (rightW > 0) rightPill.left else width) - p
    val availW = (availRight - availLeft).coerceAtLeast(0)
    val contentW = maxOf(titleWidth, subtitleWidth).coerceAtLeast(0)
    val extraW = ((if (hasAvatar) 64 else 30) * density).roundToInt()
    val minW = minOf((Miuix.HEADER_CENTER_MIN_DP * density).roundToInt(), availW)
    val centerW = (contentW + extraW).coerceIn(minW, availW)
    val centerLeft = ((width - centerW) / 2).coerceIn(availLeft, (availRight - centerW).coerceAtLeast(availLeft))
    val centerPill = PillBox(centerLeft, pillTop, centerLeft + centerW, pillBottom)
    val avatarSize = (Miuix.HEADER_AVATAR_DP * density).roundToInt()
    val avatarInset = ((s - avatarSize) / 2).coerceAtLeast(0)
    val textLeft = centerPill.left + ((if (hasAvatar) 50 else 14) * density).roundToInt()
    val textRight = (centerPill.right - (Miuix.HEADER_TEXT_GAP_DP * density).roundToInt()).coerceAtLeast(textLeft)
    return NagramHeaderLayout(
        leftPill = leftPill,
        centerPill = centerPill,
        rightPill = rightPill,
        avatarLeft = centerPill.left + avatarInset,
        avatarTop = pillTop + avatarInset,
        avatarSize = avatarSize,
        textLeft = textLeft,
        textRight = textRight,
    )
}

/** 顶栏在「状态栏／摄像头下沿」之外再往下让的 dp（0–48，正数下移）。 */
internal const val SAFE_TOP_SHIFT = "safe_top_shift_dp"
internal fun safeTopShiftDp(): Int = (store()?.getInt(SAFE_TOP_SHIFT, 0) ?: 0).coerceIn(0, 96)

/**
 * 顶栏顶部内边距。[origTop] 是 QQ 原本预留的顶部空间（AIO 为 `getStatusBarHeight()`，
 * 主页为 `MainResourceConfig#n()`，二级页为 `QUISecNavBar` 根内边距）。
 *
 * 状态栏照常显示，顶栏就停在 `max(状态栏高, 摄像头挖孔下沿)` 这条线上 —— 用户要的是
 * 「摄像头下面或者原始位置」，不是顶到 y=0 被挖孔压住；[SAFE_TOP_SHIFT] 只在这条线以下再往下让。
 * 还没量到下沿时退回 QQ 原值，绝不把内容推到屏幕最上沿。
 */
/**
 * 主页三件套共用列表的完整顶部预留作为基准。头像自身的 topMargin 只是其中一段，
 * 不能拿它和状态栏高度比较，否则当头像 margin 小于状态栏时会错误算出 delta=0。
 */
internal fun homeSafeAreaDelta(origSafeAreaPx: Int, dp: Float, offsetDp: Float = Float.NaN, edgePx: Int = -1): Int =
    origSafeAreaPx - reducedSafeTop(origSafeAreaPx, dp, offsetDp, edgePx)

internal fun reducedSafeTop(origTop: Int, dp: Float, offsetDp: Float = Float.NaN, edgePx: Int = -1): Int {
    if (origTop <= 0) return 0
    val shiftDp = if (offsetDp.isNaN()) safeTopShiftDp().toFloat() else offsetDp
    // 量到 0 表示这一帧没有状态栏／挖孔（全屏页），此时按 QQ 原值走，绝不把内容推到 y=0。
    val measured = if (edgePx >= 0) edgePx else topInsetPx
    val edge = if (edgePx >= 0 || measured > 0) minOf(measured, origTop) else origTop
    return (edge + shiftDp * dp).roundToInt().coerceIn(0, origTop + (Miuix.HEADER_SHIFT_MAX_DP * dp).roundToInt())
}
