// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

/**
 * QQ 徽标文案与尺寸的纯策略。
 *
 * 与 HomeTabBar 的 View/Hook 生命周期分离：这里仅保留参数判定和数值计算，
 * 不触碰视图、反射或全局状态。集合成员判断使用分支而不是每次调用构造 Set。
 */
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
