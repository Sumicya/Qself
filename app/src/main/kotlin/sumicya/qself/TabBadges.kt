// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup

/** 只管理浮动底栏内的数字角标。文字展开和恢复由未读数钩子独立处理。 */
internal class TabBadges : View.OnAttachStateChangeListener {
    private val positions = BadgePositions<View>()
    private val clips = BarClips()
    private val glyph = Rect()
    private val matrix = Matrix()
    private val point = FloatArray(2)

    operator fun contains(view: View) = view in positions
    fun tabWidth(density: Float) = positions.uniformTabWidth(density) { it.isShown }

    private fun centerX(view: View, parent: View): Float {
        matrix.between(view, parent)
        point[0] = view.width / 2f
        point[1] = view.height / 2f
        matrix.mapPoints(point)
        return point[0]
    }

    fun place(view: View, tab: View, label: String, paint: Paint) {
        val parent = view.parent as? ViewGroup ?: return
        val dp = view.dp
        val width = numericBadgeWidth(paint.measureText(label), (Miuix.TAB_BADGE_MIN_W_DP * dp).toInt(),
            (Miuix.TAB_BADGE_PAD_DP * dp).toInt())
        if (view !in positions) view.addOnAttachStateChangeListener(this)
        val original = positions.measure(view, view.translationX, view.translationY, width)
        var group: ViewGroup? = parent
        while (group != null && group !== tab.parent) {
            clips.open(group)
            group = group.parent as? ViewGroup
        }
        paint.getTextBounds("0123456789", 0, 10, glyph)
        view.translationY = raisedBadgeTranslation(original.y, glyph.height())
        view.translationX = centeredBadgeTranslation(view.translationX, centerX(tab, parent), centerX(view, parent))
    }

    override fun onViewAttachedToWindow(view: View) = Unit
    override fun onViewDetachedFromWindow(view: View) = release(view)

    private fun restore(view: View, original: BadgePositions.Position) {
        view.removeOnAttachStateChangeListener(this)
        view.translationX = original.x
        view.translationY = original.y
        view.requestLayout()
    }

    fun release(view: View) {
        positions.remove(view)?.let { restore(view, it) }
    }

    fun clear(): Boolean {
        clips.restore()
        return positions.clear(::restore)
    }
}
