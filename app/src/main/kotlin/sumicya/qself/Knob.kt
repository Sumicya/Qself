// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.RectF
import android.graphics.drawable.InsetDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.roundToInt

private val KNOB = Any()
private val knobs: MutableSet<View> = Collections.newSetFromMap(WeakHashMap())
internal fun easing() = PathInterpolator(0.2f, 0f, 0f, 1f)

/**
 * miuix（HyperOS）的弹簧曲线 cubic-bezier(0.34, 1.56, 0.64, 1)：
 * 只用在「松开回位」这一下——按下要的是立刻贴下去，回弹才允许过冲。
 */
private fun spring() = PathInterpolator(0.34f, 1.56f, 0.64f, 1f)

fun motionDuration(milliseconds: Long): Long = if (ValueAnimator.areAnimatorsEnabled()) milliseconds else 0L

/** 缩放动画。按下是缓出，抬起是弹簧——两段曲线不一样，参数留在调用处看不出这件事。 */
private fun View.pressScale(to: Float, ms: Long) {
    val curve = if (to >= 1f) spring() else easing()
    animate().scaleX(to).scaleY(to).setDuration(motionDuration(ms)).setInterpolator(curve).start()
}

/** 只用于模块自己创建的按钮，不替换 QQ 原控件的触摸监听器。 */
private fun View.pressMotion(kernel: Glass? = null) {
    setOnTouchListener { view, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE ->
                if (kernel != null) kernel.kernelTouchDown(event.x, event.y)
                else if (event.actionMasked == MotionEvent.ACTION_DOWN) view.pressScale(0.96f, 80)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                if (kernel != null) kernel.kernelTouchEnd() else view.pressScale(1f, 150)
        }
        false
    }
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) {
            view.animate().cancel()
            if (kernel == null) (view.background as? Glass)?.dispose()
            // Kernel Glass 自己的 attach listener 停帧/释放速度跟踪器，重新挂载时可再次启动。
        }
    })
}

/** 间距以静止可见玻璃边缘计，不把最大的动画包络当作静态空白。 */
internal data class KnobPlacement(val width: Int, val height: Int, val bottom: Int, val end: Int, val beside: Boolean)

/** 短胶囊几何（dp）：可见 76x64，四周 8dp 绘制空间，离底栏 12dp。 */
private const val KNOB_VISIBLE_W = 76f
private const val KNOB_VISIBLE_H = 64f
private const val KNOB_INSET = 8f
private const val KNOB_GAP = 12f

/** 优先放底栏一侧的空地，放不下就贴屏幕边；两种情况算法完全不同，所以 beside 要带出去。 */
internal fun knobPlacement(decorWidth: Int, decorHeight: Int, left: Float, top: Float,
    right: Float, bottom: Float, density: Float, rtl: Boolean): KnobPlacement {
    val inset = (KNOB_INSET * density).toInt()
    val visibleWidth = (KNOB_VISIBLE_W * density).toInt()
    val visibleHeight = (KNOB_VISIBLE_H * density).toInt()
    val gap = (KNOB_GAP * density).toInt()
    // 原来 inset 与 edge 是两个变量、算同一个值：改一个忘一个就会让贴边距离和包络错开。
    val width = visibleWidth + 2 * inset
    val height = visibleHeight + 2 * inset
    val room = if (rtl) left else decorWidth - right
    val beside = room >= gap + visibleWidth + 2 * inset
    val end = if (beside) (room - gap - visibleWidth - inset).roundToInt() else inset
    val marginBottom = if (beside) (decorHeight - (top + bottom) / 2 - height / 2f).roundToInt()
    else (decorHeight - top + gap - inset).roundToInt()
    return KnobPlacement(width, height, marginBottom, end, beside)
}

fun knob(bar: View) {
    val decor = bar.rootView as? ViewGroup ?: return
    val old = decor.findViewWithTag<View>(KNOB)
    if (bar.height == 0) return
    if (!bar.isShown) { old?.visibility = View.GONE; return }
    val dp = bar.dp
    // 可见 76×64dp，与静止底栏同高；物理布局保留四周 8dp 绘制空间。
    val inset = (Miuix.GAP_S * dp).toInt()
    val transform = Matrix()
    bar.transformMatrixToGlobal(transform); decor.transformMatrixToLocal(transform)
    val rect = RectF(0f,0f,bar.width.toFloat(),bar.height.toFloat()).also(transform::mapRect)
    val placement = knobPlacement(decor.width,decor.height,rect.left,rect.top,rect.right,rect.bottom,
        dp,decor.layoutDirection == View.LAYOUT_DIRECTION_RTL)
    val width = placement.width; val height = placement.height
    val bottom = placement.bottom; val end = placement.end
    if (old != null) {
        old.visibility = View.VISIBLE
        val shadow = Palette.shadow(night())
        old.outlineAmbientShadowColor = shadow
        old.outlineSpotShadowColor = shadow
        (old as? ImageView)?.let { iv ->
            iv.imageTintList = ColorStateList.valueOf(
                Palette.roles().onSurface
            )
            iv.drawable?.invalidateSelf()
        }
        val lp = old.layoutParams as ViewGroup.MarginLayoutParams
        if (lp.width != width || lp.height != height || lp.bottomMargin != bottom || lp.marginEnd != end) {
            lp.width = width; lp.height = height; lp.bottomMargin = bottom; lp.marginEnd = end
            old.layoutParams = lp
        }
        return
    }
    val button = ImageView(bar.context).apply {
        tag = KNOB
        contentDescription = "设置"
        isFocusable = true
        setImageDrawable(MenuGlyph(dp))
        imageTintList = ColorStateList.valueOf(Palette.roles().onSurface)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        val glyphSize = (Miuix.ICON_DP*dp).toInt()
        val horizontal = (width-glyphSize)/2; val vertical = (height-glyphSize)/2
        setPadding(horizontal,vertical,horizontal,vertical)
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(inset,inset,view.width-inset,view.height-inset,Miuix.CAPSULE_R_DP*dp)
            }
        }
        clipToOutline = false; elevation = Miuix.ELEV_BAR_DP * dp
        outlineAmbientShadowColor = Palette.shadow(night())
        outlineSpotShadowColor = outlineAmbientShadowColor
        val glass = Glass(this, kernelButton = true)
        background = InsetDrawable(glass,inset)
        setOnClickListener { settingsSheet(it) }
        pressMotion(glass)
        alpha = 0f; scaleX = 0.9f; scaleY = 0.9f
    }
    knobs.add(button)
    decor.addView(button, FrameLayout.LayoutParams(width, height, Gravity.END or Gravity.BOTTOM).apply {
        marginEnd = end; bottomMargin = bottom
    })
    button.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(motionDuration(180)).setInterpolator(easing()).start()
}

/** 紧凑面板上限 360×520dp；屏幕/键盘边缘仍留出 16dp。 */

fun resetMenus() {
    (sheets.toList() + knobs.toList()).forEach { view ->
        view.animate().cancel()
        (view.parent as? ViewGroup)?.removeView(view)
    }
    sheets.clear()
    knobs.clear()
    disposeNativeMenus()
}
