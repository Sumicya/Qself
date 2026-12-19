// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

/** DOWN 仍走原生点击；只把越过阈值的纵向拖动交还背后的原生滚动容器。 */
internal fun verticalBarDrag(dx: Float, dy: Float, slop: Int): Boolean =
    kotlin.math.abs(dy) > slop && kotlin.math.abs(dy) > kotlin.math.abs(dx)

/** 把整条手势平移进原生页的边界，保留所有后续位移和速度。 */
internal fun barTouchOffset(point: Float, size: Int): Float =
    if (size <= 2) 0f else point.coerceIn(1f, size - 1f) - point
