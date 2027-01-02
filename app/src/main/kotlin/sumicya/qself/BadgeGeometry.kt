// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import java.util.WeakHashMap

/** 只有 QQ 已经把标签压成 99+、且方法仍提供真实数值时才展开；不猜其它徽标文案。 */
internal fun exactBadgeText(label: String?, count: Long): String? =
    if (label == "99+" && count > 99) count.toString() else null

/** 真包 d(TextView, style, count, background, limit, label, flag)：计数不是 style。 */
internal fun legacyBadgeCount(args: Array<out Any?>): Long? {
    val style = (args.getOrNull(1) as? Number)?.toInt() ?: return null
    if (style != 3 && style != 4 && style != 7 && style != 9) return null
    return (args.getOrNull(2) as? Number)?.toLong()?.takeIf { it > 99 }
}

/** QUIBadge 的 d.a 入口会先 setRedText("99+") 并清空 mNum，必须在这个入口保留真计数。 */
internal fun unclampedBadgeArgs(args: Array<Any?>): Array<Any?> =
    if (args.size == 5 && legacyBadgeCount(args) != null)
        args.copyOf().also { it[3] = Int.MAX_VALUE } else args

internal fun bottomNumericBadge(label: String?, type: Int): Boolean =
    (type == 2 || type == 3 || type == 4 || type == 5 || type == 9) &&
        !label.isNullOrEmpty() && label.all { it.isDigit() } && label.any { it != '0' }

internal fun numericBadgeWidth(textWidth: Float, height: Int, horizontalPadding: Int): Int =
    maxOf(height, kotlin.math.ceil(textWidth.toDouble()).toInt() + horizontalPadding * 2)

/** 三个输入均处于 badge.parent 的局部坐标；不把窗口像素直接写入 translationX。 */
internal fun centeredBadgeTranslation(previous: Float, anchor: Float, center: Float): Float =
    if (anchor.isFinite() && center.isFinite()) previous + anchor - center else previous

internal fun raisedBadgeTranslation(original: Float, glyphHeight: Int): Float =
    original - glyphHeight.coerceAtLeast(0) / 2f

/** 一栏一份。角标重新测量只更新宽度，恢复时仍用第一次定位前的坐标。 */
internal class BadgePositions<T : Any> {
    class Position(val x: Float, val y: Float, var width: Int)
    private val positions = WeakHashMap<T, Position>()

    operator fun contains(badge: T) = positions.containsKey(badge)

    fun measure(badge: T, x: Float, y: Float, width: Int): Position =
        positions.getOrPut(badge) { Position(x, y, width) }.also { it.width = width }

    // GONE 不触发 onLayout；每次按当下的可见性取最大值，隐藏后立即缩回。
    fun uniformTabWidth(density: Float, shown: (T) -> Boolean): Int {
        var widest = 0
        for ((badge, position) in positions) {
            if (shown(badge)) widest = maxOf(widest, position.width)
        }
        return kernelTabWidth(density, widest)
    }

    fun remove(badge: T): Position? = positions.remove(badge)

    fun clear(restore: (T, Position) -> Unit): Boolean {
        if (positions.isEmpty()) return false
        positions.forEach { (badge, position) -> restore(badge, position) }
        positions.clear()
        return true
    }
}
