// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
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

internal class Mark : Drawable() {
    private var drawableAlpha = 255
    private var drawableColorFilter: ColorFilter? = null
    private val track = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumb = Paint(Paint.ANTI_ALIAS_FLAG)
    private var checked = false
    private var broken = false
    private var initialized = false
    private var progress = 0f
    private var trackColor = Palette.roles().surfaceContainerHighest
    private var thumbColor = Palette.roles().surface
    private var animator: ValueAnimator? = null

    fun state(on: Boolean, broken: Boolean) {
        val roles = Palette.roles()
        val targetProgress = if (on || broken) 1f else 0f
        val targetTrack = when { broken -> roles.error; on -> roles.primary; else -> roles.surfaceContainerHighest }
        val targetThumb = when { broken -> roles.onError; on -> roles.onPrimary; else -> roles.surface }
        if (initialized && checked == on && this.broken == broken &&
            trackColor == targetTrack && thumbColor == targetThumb) return
        animator?.cancel()
        val fromProgress = progress
        val fromTrack = trackColor
        val fromThumb = thumbColor
        checked = on
        this.broken = broken
        if (initialized && ValueAnimator.areAnimatorsEnabled()) {
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = Miuix.EXIT_MS.toLong()
                interpolator = easing()
                addUpdateListener {
                    val t = it.animatedValue as Float
                    progress = fromProgress + (targetProgress - fromProgress) * t
                    trackColor = ArgbEvaluator().evaluate(t, fromTrack, targetTrack) as Int
                    thumbColor = ArgbEvaluator().evaluate(t, fromThumb, targetThumb) as Int
                    invalidateSelf()
                }
                start()
            }
        } else {
            progress = targetProgress
            trackColor = targetTrack
            thumbColor = targetThumb
            invalidateSelf()
        }
        initialized = true
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val height = b.height().toFloat()
        if (b.isEmpty || height <= 0f) return
        val inset = height * 0.08f
        val left = b.left + inset
        val top = b.top + inset
        val right = b.right - inset
        val bottom = b.bottom - inset
        val radius = (bottom - top) / 2f
        track.color = trackColor
        track.alpha = drawableAlpha
        track.colorFilter = drawableColorFilter
        canvas.drawRoundRect(left, top, right, bottom, radius, radius, track)
        val thumbRadius = radius * 0.72f
        val cx = switchThumbCenterX(left, right - left, bottom - top, progress)
        thumb.color = thumbColor
        thumb.alpha = drawableAlpha
        thumb.colorFilter = drawableColorFilter
        canvas.drawCircle(cx, (top + bottom) / 2f, thumbRadius, thumb)
    }

    override fun setAlpha(alpha: Int) { drawableAlpha = alpha.coerceIn(0, 255); invalidateSelf() }
    override fun setColorFilter(filter: ColorFilter?) { drawableColorFilter = filter; invalidateSelf() }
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

