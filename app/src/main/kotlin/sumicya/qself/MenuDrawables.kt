// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import kotlin.math.min

internal class MenuGlyph(dp: Float) : Drawable() {
    private val intrinsic = (Miuix.ICON_DP * dp).toInt()
    private var tint: ColorStateList? = null
    override fun getIntrinsicWidth() = intrinsic
    override fun getIntrinsicHeight() = intrinsic
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = -1; strokeWidth = 2f; strokeCap = Paint.Cap.ROUND
    }
    override fun setTintList(tint: ColorStateList?) {
        this.tint = tint
        invalidateSelf()
    }
    override fun draw(canvas: Canvas) {
        val baseColor = tint?.defaultColor ?: Palette.roles().onSurface
        val prevAlpha = paint.alpha
        paint.color = baseColor
        paint.alpha = prevAlpha
        val save = canvas.save()
        val size = min(bounds.width(),bounds.height()).toFloat()
        canvas.translate(bounds.exactCenterX()-size/2,bounds.exactCenterY()-size/2)
        canvas.scale(size/24f,size/24f)
        for (y in listOf(6f, 12f, 18f)) canvas.drawLine(4f, y, 20f, y, paint)
        canvas.restoreToCount(save)
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter; invalidateSelf() }
    @Deprecated("Drawable opacity") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

internal class Mark(private val dp: Float) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = Miuix.STROKE_MARK_DP * dp
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val segment = Path()
    private val measure = PathMeasure()
    private var on = false
    private var broken = false
    private var initialized = false
    private var progress = 1f
    /** 底色与勾色随主题变，不写死 iOS 那套绿/红/灰。 */
    private var color = Palette.roles().outline
    private var fill = Palette.roles().primary
    private var animator: ValueAnimator? = null
    fun state(on: Boolean, broken: Boolean) {
        if (initialized && this.on == on && this.broken == broken) return
        animator?.cancel()
        this.on = on; this.broken = broken
        val roles = Palette.roles()
        // MD3：选中用 primary 实心 + onPrimary 勾；未选用 outline 描边；
        // 装不上用 error。原来用 iOS 的绿/红/灰，和整套主题对不上。
        fill = when { broken -> roles.error; on -> roles.primary; else -> 0 }
        val target = when {
            broken -> roles.onError
            on -> roles.onPrimary
            else -> roles.outline
        }
        val fromColor = color
        val fromFill = fill
        val toFill = fill
        if (initialized && ValueAnimator.areAnimatorsEnabled()) {
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 160; interpolator = easing()
                addUpdateListener {
                    progress = it.animatedValue as Float
                    color = ArgbEvaluator().evaluate(progress, fromColor, target) as Int
                    // 底色和勾色一起过渡，否则中途会看到旧底色配新勾色。
                    fill = ArgbEvaluator().evaluate(progress, fromFill, toFill) as Int
                    invalidateSelf()
                }
                start()
            }
        } else { color = target; progress = 1f; invalidateSelf() }
        initialized = true
    }
    override fun draw(canvas: Canvas) {
        val cx = bounds.exactCenterX(); val cy = bounds.exactCenterY()
        val radius = min(bounds.width(), bounds.height()) * 0.42f
        val unit = radius * 0.52f
        path.reset(); segment.reset()
        // MD3 的选择指示：开 = primary 实心圆 + onPrimary 勾；关 = outline 描边圆；
        // 装不上 = error 实心 + 叉。原来是三种笔形裸画，没有容器，看着像上个版本的图标。
        paint.style = Paint.Style.FILL
        if (on || broken) {
            paint.color = if (progress >= 1f) fill
                else ArgbEvaluator().evaluate(progress, 0, fill) as Int
            canvas.drawCircle(cx, cy, radius, paint)
        } else {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = radius * 0.16f
            paint.color = color
            canvas.drawCircle(cx, cy, radius - paint.strokeWidth / 2, paint)
            paint.style = Paint.Style.FILL
        }
        paint.strokeWidth = radius * 0.18f
        when {
            broken -> {
                path.moveTo(cx - unit, cy - unit); path.lineTo(cx + unit, cy + unit)
                path.moveTo(cx + unit, cy - unit); path.lineTo(cx - unit, cy + unit)
            }
            on -> {
                path.moveTo(cx - unit, cy + unit * 0.05f)
                path.lineTo(cx - unit * 0.2f, cy + unit * 0.75f)
                path.lineTo(cx + unit, cy - unit * 0.65f)
            }
            else -> return
        }
        paint.color = color
        if (broken || progress >= 1f) canvas.drawPath(path, paint)
        else {
            measure.setPath(path, false)
            measure.getSegment(0f, measure.length * progress, segment, true)
            canvas.drawPath(segment, paint)
        }
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter; invalidateSelf() }
    @Deprecated("Drawable opacity") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/**
 * 行的三段态：静止 = surfaceContainerLow 的实心卡，按下 = 角色色 12% 状态层，危险项用 error。
 * 原来静止态是「什么都没画」，按下是写死的黑白蒙版；MD3 里静止与按下都该由角色推导，
 * 所以这里不再出现任何 0xAARRGGBB 常量，只调 [tint]。
 */
internal fun menuPress(dp: Float, danger: Boolean = false, radii: FloatArray? = null) =
    android.graphics.drawable.StateListDrawable().apply {
        val roles = Palette.roles()
        fun shape(color: Int) = android.graphics.drawable.GradientDrawable().apply {
            if (radii != null && radii.size == 8) cornerRadii = radii else cornerRadius = Miuix.MENU_R_DP * dp
            setColor(color)
        }
        addState(intArrayOf(android.R.attr.state_pressed),
            shape(tint(if (danger) roles.error else roles.onSurface, if (danger) 0x22 else 0x14)))
        addState(intArrayOf(), shape(if (danger) tint(roles.error, 0x14) else roles.surfaceContainerLow))
    }

