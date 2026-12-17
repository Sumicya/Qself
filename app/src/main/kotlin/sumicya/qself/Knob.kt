// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.ContextWrapper
import android.content.res.ColorStateList
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.Outline
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PixelFormat
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.Drawable
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.roundToInt
import kotlin.math.min

private val KNOB = Any()
private val SHEET = Any()
private const val TAG_SHEET_CLOSE = 0x5153434C
private val knobs: MutableSet<View> = Collections.newSetFromMap(WeakHashMap())
private val sheets: MutableSet<View> = Collections.newSetFromMap(WeakHashMap())
private fun easing() = PathInterpolator(0.2f, 0f, 0f, 1f)

/**
 * miuix（HyperOS）的弹簧曲线 cubic-bezier(0.34, 1.56, 0.64, 1)：
 * 只用在「松开回位」这一下——按下要的是立刻贴下去，回弹才允许过冲。
 */
private fun spring() = PathInterpolator(0.34f, 1.56f, 0.64f, 1f)

fun motionDuration(milliseconds: Long): Long = if (ValueAnimator.areAnimatorsEnabled()) milliseconds else 0L

private fun safeTopText(shiftDp: Int) =
    "顶栏再下移：${shiftDp}dp（顶栏固定停在状态栏／摄像头下沿，这里只往下让，不会顶到 y=0）"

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
        setOnClickListener { sheet(it) }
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
private class MenuGlyph(dp: Float) : Drawable() {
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

private class Mark(private val dp: Float) : Drawable() {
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

/** 面板内只用轻量状态填色，不逐项重复采样玻璃或叠加水波纹/缩放；危险动作使用警示底色。 */
internal fun dangerousMenuItem(tag: String?, title: String?): Boolean =
    tag == "DelMenuItem" || tag == "RevokeMenuItem" || title == "删除" || title == "撤回" || title == "结束进程"

internal data class MenuItemBounds(val left: Float, val top: Float, val right: Float, val bottom: Float)

internal fun hitMenuItemIndex(x: Float, y: Float, rects: List<MenuItemBounds>): Int =
    if (!x.isFinite() || !y.isFinite()) -1
    else rects.indexOfFirst { x >= it.left && x < it.right && y >= it.top && y < it.bottom }

/**
 * 行的三段态：静止 = surfaceContainerLow 的实心卡，按下 = 角色色 12% 状态层，危险项用 error。
 * 原来静止态是「什么都没画」，按下是写死的黑白蒙版；MD3 里静止与按下都该由角色推导，
 * 所以这里不再出现任何 0xAARRGGBB 常量，只调 [tint]。
 */
private fun menuPress(dp: Float, danger: Boolean = false, radii: FloatArray? = null) =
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

private class MenuTouchTracker(private val root: View, private val canScroll: () -> Boolean = { false }) : View.OnTouchListener {
    private val tracked = ArrayList<java.lang.ref.WeakReference<View>>()
    private val active = ArrayList<View>()
    private val rects = ArrayList<MenuItemBounds>()
    private val matrix = Matrix()
    private val point = FloatArray(2)
    private var downRawX = 0f
    private var downRawY = 0f
    private var cancelled = false
    private var scrolling = false

    fun track(item: View) {
        if (tracked.none { it.get() === item }) tracked.add(java.lang.ref.WeakReference(item))
        item.setOnTouchListener(this)
    }

    fun clearItems() {
        tracked.mapNotNull { it.get() }.forEach { it.isPressed = false; it.setOnTouchListener(null) }
        tracked.clear(); active.clear(); rects.clear()
    }

    fun dispose() {
        clearItems()
        root.setOnTouchListener(null)
    }

    private fun snapshot() {
        active.clear(); rects.clear()
        val iterator = tracked.iterator()
        while (iterator.hasNext()) {
            val v = iterator.next().get()
            if (v == null) { iterator.remove(); continue }
            if (!v.isAttachedToWindow || v.visibility != View.VISIBLE || v.width <= 0 || v.height <= 0) continue
            matrix.reset(); v.transformMatrixToGlobal(matrix); root.transformMatrixToLocal(matrix)
            val bounds = RectF(0f, 0f, v.width.toFloat(), v.height.toFloat())
            matrix.mapRect(bounds)
            active.add(v); rects.add(MenuItemBounds(bounds.left, bounds.top, bounds.right, bounds.bottom))
        }
    }

    private fun localPoint(source: View, event: MotionEvent) {
        matrix.reset(); source.transformMatrixToGlobal(matrix); root.transformMatrixToLocal(matrix)
        point[0] = event.x; point[1] = event.y
        matrix.mapPoints(point)
    }

    private fun highlight(hit: Int) {
        active.forEachIndexed { index, view -> view.isPressed = index == hit }
    }

    override fun onTouch(source: View, event: MotionEvent): Boolean {
        val slop = android.view.ViewConfiguration.get(source.context).scaledTouchSlop
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX; downRawY = event.rawY
                cancelled = false; scrolling = false
                snapshot(); localPoint(source, event)
                val hit = hitMenuItemIndex(point[0], point[1], rects)
                highlight(hit)
                return hit >= 0 || source === root
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                cancelled = true; highlight(-1); return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount > 1) { cancelled = true; highlight(-1); return true }
                if (canScroll() && !scrolling && verticalBarDrag(event.rawX - downRawX, event.rawY - downRawY, slop)) {
                    scrolling = true; highlight(-1)
                    source.parent?.requestDisallowInterceptTouchEvent(false)
                    return false
                }
                if (!cancelled && !scrolling) {
                    if (!canScroll()) source.parent?.requestDisallowInterceptTouchEvent(true)
                    localPoint(source, event)
                    highlight(hitMenuItemIndex(point[0], point[1], rects))
                }
                return !scrolling
            }
            MotionEvent.ACTION_UP -> {
                localPoint(source, event)
                val hit = if (!cancelled && !scrolling) hitMenuItemIndex(point[0], point[1], rects) else -1
                highlight(-1)
                if (hit in active.indices && active[hit].getTag(0x51534447) == true) lastSelfRecallMs = System.currentTimeMillis()
                runCatching { if (hit in active.indices) active[hit].performClick() }.onFailure { log("菜单项点击失败", it) }
                return true
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_OUTSIDE -> {
                cancelled = true; highlight(-1); return true
            }
        }
        return false
    }
}

private val nativeMenus = java.util.WeakHashMap<View, MenuTouchTracker>()
fun nativeMessageMenu() {
    val menuClass = cls("com.tencent.qqnt.aio.menu.ui.QQCustomMenuExpandableLayout")
    val itemClass = cls("com.tencent.qqnt.aio.menu.ui.d")
    val itemType = itemClass.getDeclaredMethod("e").apply { isAccessible = true }
    val itemTitle = itemClass.getDeclaredMethod("f").apply { isAccessible = true }
    val rowHeightField = menuClass.getDeclaredField("C").apply { isAccessible = true }
    val colCountField = menuClass.getDeclaredField("H").apply { isAccessible = true }
    val scrollField = menuClass.getDeclaredField("Q").apply { isAccessible = true }
    val listField = menuClass.getDeclaredField("R").apply { isAccessible = true }
    val blurField = menuClass.getDeclaredField("S").apply { isAccessible = true }
    val sourceField = menuClass.getDeclaredField("T").apply { isAccessible = true }
    val radiusField = menuClass.getDeclaredField("W").apply { isAccessible = true }
    val expanded = menuClass.getDeclaredField("a0").apply { isAccessible = true }
    val createItem = menuClass.getDeclaredMethod("p", Integer.TYPE, itemClass, java.lang.Boolean.TYPE, FloatArray::class.java)
        .apply { isAccessible = true }
    val createExpand = menuClass.getDeclaredMethod("l", Integer.TYPE).apply { isAccessible = true }
    val buildMenu = menuClass.getDeclaredMethod("H").apply { isAccessible = true }
    val showMenu = menuClass.getDeclaredMethod("G")
    fun trackerFor(menu: View) = nativeMenus.getOrPut(menu) {
        MenuTouchTracker(menu) { runCatching { expanded.getBoolean(menu) }.getOrDefault(false) }
    }
    hook(buildMenu, gated = false) { chain ->
        val menu = chain.thisObject as? View
        menu?.let {
            nativeMenus[it]?.clearItems()
            runCatching {
                colCountField.setInt(it, 24)
                rowHeightField.setInt(it, (220 * it.dp).roundToInt())
                radiusField.setFloat(it, 12 * it.dp)
            }
        }
        chain.proceed().also {
            val host = menu ?: return@also
            val dp = host.dp
            runCatching {
                colCountField.setInt(host, 5)
                rowHeightField.setInt(host, (Miuix.MENU_ROW_H_DP * dp).roundToInt())
                expanded.setBoolean(host, true)
                (blurField.get(host) as? View)?.let { s -> s.alpha = 0f; s.scaleX = 0f; s.scaleY = 0f; s.visibility = View.GONE }
                // 字段 T 是聊天列表 mSourceView（RecyclerView），严禁设为 GONE，否则关闭菜单后整个聊天空白。
                (sourceField.get(host) as? View)?.let { src -> if (src.visibility == View.GONE) src.visibility = View.VISIBLE }
                if (host is ViewGroup) {
                    for (i in 0 until host.childCount) {
                        val ch = host.getChildAt(i)
                        if (ch != null && ch.javaClass == View::class.java) ch.visibility = View.GONE
                    }
                }
                val scroll = scrollField.get(host) as? ScrollView
                val list = listField.get(host) as? LinearLayout
                if (scroll != null && list != null) {
                    val items = ArrayList<LinearLayout>()
                    fun collect(group: ViewGroup) {
                        for (i in 0 until group.childCount) {
                            when (val ch = group.getChildAt(i)) {
                                is LinearLayout -> if (ch.getTag(0x51534D4E) == true) items.add(ch) else collect(ch)
                                is ViewGroup -> collect(ch)
                            }
                        }
                    }
                    collect(list)
                    if (items.isNotEmpty()) {
                        list.removeAllViews()
                        list.orientation = LinearLayout.VERTICAL
                        val pad = (Miuix.GAP_XS * dp).roundToInt()
                        list.setPadding(pad, pad, pad, pad)
                        list.minimumWidth = (Miuix.LIST_MIN_W_DP * dp).roundToInt()
                        val rowH = (Miuix.ROW_H_DP * dp).roundToInt()
                        val padX = (Miuix.GAP_XL * dp).roundToInt()
                        for (cell in items) {
                            (cell.parent as? ViewGroup)?.removeView(cell)
                            // 原生 q()->r()/s()/t() 会在 p() 返回后覆盖 setPadding(0, D=16dp, 0, D=16dp)，在此归零纵向内边距防止文字下部被截断。
                            cell.setPadding(padX, 0, padX, 0)
                            cell.gravity = Gravity.CENTER_VERTICAL
                            list.addView(cell, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, rowH))
                        }
                    }
                    scroll.background = Glass(scroll, Miuix.SCROLL_R_DP * dp, kernelSurface = true)
                    scroll.outlineProvider = capsule(Miuix.SCROLL_R_DP * dp)
                    scroll.clipToOutline = true
                    (scroll.layoutParams as? android.widget.RelativeLayout.LayoutParams)?.let { lp ->
                        lp.width = (Miuix.LIST_W_DP * dp).roundToInt()
                        scroll.layoutParams = lp
                    }
                }
            }
        }
    }
    hook(createItem, gated = false) { chain ->
        val out = chain.proceed()
        val menu = chain.thisObject as? View ?: return@hook out
        val cell = out as? View ?: return@hook out
        val dp = cell.dp
        val item = chain.getArg(1)
        val tag = runCatching { itemType.invoke(item) as? String }.getOrNull()
        val title = runCatching { itemTitle.invoke(item) as? String }.getOrNull()
        val danger = dangerousMenuItem(tag, title)
        val ink = if (danger) Palette.roles().error else Palette.roles().onSurface
        if (cell is LinearLayout) {
            cell.setTag(0x51534D4E, true)
            cell.setTag(0x51534447, danger)
            cell.orientation = LinearLayout.HORIZONTAL
            cell.gravity = Gravity.CENTER_VERTICAL
            cell.minimumHeight = (Miuix.ROW_H_DP * dp).roundToInt()
            cell.minimumWidth = (Miuix.CELL_MIN_W_DP * dp).roundToInt()
            val padX = (Miuix.GAP_XL * dp).roundToInt()
            cell.setPadding(padX, 0, padX, 0)
            for (i in 0 until cell.childCount) {
                when (val child = cell.getChildAt(i)) {
                    is ImageView -> {
                        child.imageTintList = ColorStateList.valueOf(ink)
                        val iconSize = (Miuix.ICON_S_DP * dp).roundToInt()
                        child.layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply {
                            rightMargin = (Miuix.GAP_M * dp).roundToInt()
                            gravity = Gravity.CENTER_VERTICAL
                        }
                    }
                    is TextView -> {
                        if (!title.isNullOrEmpty()) child.text = title
                        child.setTextColor(ink)
                        child.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                        child.includeFontPadding = false
                        child.maxLines = 1
                        child.gravity = Gravity.START or Gravity.CENTER_VERTICAL
                        child.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            gravity = Gravity.CENTER_VERTICAL
                        }
                    }
                }
            }
        }
        val itemRadii = FloatArray(8) { Miuix.CARD_S_R_DP * dp }
        cell.background = menuPress(dp, danger = danger, radii = itemRadii)
        trackerFor(menu).track(cell)
        out
    }
    hook(createExpand, gated = false) { chain ->
        val out = chain.proceed()
        val menu = chain.thisObject as? View ?: return@hook out
        (out as? View)?.let { trackerFor(menu).track(it) }
        out
    }
    hook(showMenu, gated = false) { chain ->
        val out = chain.proceed()
        val menu = chain.thisObject as? View ?: return@hook out
        val tracker = trackerFor(menu)
        menu.setOnTouchListener(tracker)
        (runCatching { scrollField.get(menu) as? View }.getOrNull())?.setOnTouchListener(tracker)
        out
    }
}

/**
 * GPL-3 §5(d)：交互程序要有可点的「关于」入口，里面给出版权、无担保声明与许可全文入口。
 * 许可全文随包放在 assets（与仓根 LICENSE 逐字节相同的副本），不另外写一份摘要。
 */
private fun aboutQself(ctx: android.content.Context) {
    val dp = ctx.resources.displayMetrics.density
    val body = TextView(ctx).apply {
        text = buildString {
            append("v").append(moduleVersion()).append("\n\n")
            append("Copyright (C) 2026 Sumicya\n")
            append("许可：GNU General Public License 第 3 版或更高版本（GPL-3.0-or-later）\n\n")
            append("本程序按现状提供，不附带任何担保，包括但不限于适销性与特定用途适用性的担保。")
            append("完整条款以 GPL-3.0 全文为准；点「许可全文」查看。")
        }
        textSize = Miuix.TEXT_S
        setTextColor(Palette.roles().onSurface)
        setPadding((Miuix.GAP_XL * dp).toInt(), (Miuix.GAP_M * dp).toInt(), (Miuix.GAP_XL * dp).toInt(), (Miuix.GAP_S * dp).toInt())
        setTextIsSelectable(true)
    }
    AlertDialog.Builder(ctx)
        .setTitle("关于")
        .setView(body)
        .setPositiveButton("许可全文") { _, _ -> showLicense(ctx) }
        .setNegativeButton("好", null)
        .show()
}

/** 许可全文：直接读随包的 GPL-3.0.txt，读不到就照实说读不到，不伪造正文。 */
private fun showLicense(ctx: android.content.Context) {
    val text = runCatching {
        ctx.assets.open("GPL-3.0.txt").bufferedReader().use { it.readText() }
    }.getOrElse { "许可全文读取失败：" + (it.message ?: "包内缺少 assets 里的 GPL 全文") }
    val page = TextView(ctx).apply {
        this.text = text
        textSize = Miuix.TEXT_XXS
        typeface = android.graphics.Typeface.MONOSPACE
        setPadding(24, 16, 24, 16)
        setTextIsSelectable(true)
    }
    AlertDialog.Builder(ctx)
        .setTitle("GPL-3.0 全文")
        .setView(ScrollView(ctx).apply { addView(page) })
        .setPositiveButton("好", null)
        .show()
}

private fun sheet(anchor: View) {
    val decor = anchor.rootView as? ViewGroup ?: return
    val existing = decor.findViewWithTag<View>(SHEET)
    if (existing != null) {
        @Suppress("UNCHECKED_CAST")
        val closeFn = existing.getTag(TAG_SHEET_CLOSE) as? (() -> Unit)
        if (closeFn != null) closeFn() else (existing.parent as? ViewGroup)?.removeView(existing)
        return
    }
    val prefs = store() ?: return
    val ctx = anchor.context
    val dp = anchor.dp
    // 每次打开面板都重新取一次角色色：用户可能刚换过壁纸或切了深浅主题。
    Palette.invalidate()
    val roles = Palette.roles()
    val ink = roles.onSurface
    val sub = roles.onSurfaceVariant
    val dim = FrameLayout(ctx).apply {
        tag = SHEET; alpha = 0f
        // MD3 的 scrim：32% 的角色色遮罩。原来这里没有底色，面板外面点哪都还看得见聊天。
        setBackgroundColor(tint(roles.onSurface, Palette.SCRIM_ALPHA))
    }
    // 面板只提供玻璃材质；按压反馈由各项自己的状态背景负责，不能驱动整卡高亮。
    // miuix 的卡片圆角 16–20dp、浮层 24dp；这里取浮层值，和菜单项的 16dp 分两级。
    val sheetRadius = Miuix.SHEET_R_DP * dp
    val card = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL; isClickable = true
        // 小屏上占大半屏的滚动卡：全圆会变成胶囊，直角又不像玻璃，取中档 22dp，玻璃与阴影都跟着它走。
        background = Glass(this, sheetRadius, kernelSurface = true)
        outlineProvider = capsule(sheetRadius); clipToOutline = true
        // miuix 的深度来自分层（遮罩 32% + glass + 卡面色阶），不靠投影；elevation 归零后
        // 面板边缘由 scrim 的对比托出来，圆角处也不会再出现一圈灰边。
        elevation = 0f
        setPadding((Miuix.GAP_L * dp).toInt(), (Miuix.GAP_L * dp).toInt(), (Miuix.GAP_L * dp).toInt(), (Miuix.GAP_S * dp).toInt())
        scaleX = 0.94f; scaleY = 0.94f
    }
    var closing = false
    fun close() {
        if (closing) return
        closing = true
        dim.tag = null
        card.animate().cancel(); dim.animate().cancel()
        card.animate().scaleX(0.94f).scaleY(0.94f)
            .setDuration(motionDuration(140)).setInterpolator(easing()).start()
        dim.animate().alpha(0f).setDuration(motionDuration(140)).withEndAction {
            (dim.parent as? ViewGroup)?.removeView(dim)
            anchor.requestFocus()
        }.start()
    }
    dim.setTag(TAG_SHEET_CLOSE, ::close)
    val paints = ArrayList<() -> Unit>()
    fun cell(feature: Feature): View {
        val mark = Mark(dp)
        val title = TextView(ctx).apply { text = feature.name; textSize = Miuix.TEXT_M; maxLines = 2 }
        val desc = TextView(ctx).apply { textSize = Miuix.TEXT_XS; setTextColor(sub) }
        val cell = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = (Miuix.ROW_TALL_DP * dp).toInt()
            setPadding((Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt())
            contentDescription = feature.name + "，" + feature.desc
            addView(View(ctx).apply { background = mark }, LinearLayout.LayoutParams((Miuix.ICON_S_DP * dp).toInt(), (Miuix.ICON_S_DP * dp).toInt()).apply {
                marginEnd = (Miuix.GAP_S * dp).toInt()
            })
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL; addView(title); addView(desc)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            background = menuPress(dp)
        }
        val paint: () -> Unit = {
            val broken = feature.name in failed
            val enabled = prefs.getBoolean(feature.name, feature.default)
            mark.state(!broken && enabled, broken)
            val state = if (broken) "安装失败，点按查看原因" else if (enabled) "配置已开启" else "配置已关闭"
            desc.text = feature.desc + "\n" + state
            cell.contentDescription = feature.name + "，" + feature.desc + "，" + state
            cell.isActivated = enabled && !broken
            title.setTextColor(if (broken) sub else ink)
            cell.isSelected = !broken && prefs.getBoolean(feature.name, feature.default)
        }
        paints.add(paint); paint()
        cell.setOnClickListener {
            if (feature.name in failed) {
                AlertDialog.Builder(ctx).setTitle(feature.name + "：安装失败")
                    .setMessage(failures[feature.name] ?: "请查看诊断日志")
                    .setPositiveButton("好", null).show()
            } else {
                prefs.edit().putBoolean(feature.name, !prefs.getBoolean(feature.name, feature.default)).apply()
                paints.forEach { it() }; refreshLooks(); card.invalidate()
            }
        }
        return cell
    }
    /**
     * 面板里 5 个滑杆，每个都写一遍「max/进度夹取/标签文字/两个空回调/拖动时改标签」
     * 是同一件事写了五遍，改一处样式要改五处。这里收成一处。
     *
     * 标签文字也由调用方给，避免「标签建在滑杆之前、却要引用滑杆进度」的顺序问题。
     */
    fun slider(label: TextView, max: Int, initial: Int, text: (Int) -> String,
        onDone: (Int) -> Unit): android.widget.SeekBar {
        label.text = text(initial)
        return android.widget.SeekBar(ctx).apply {
            this.max = max; progress = initial.coerceIn(0, max)
            // MD3：滑块与已选轨道用 primary。系统 SeekBar 默认跟 accent，主题换了会跳出这套色。
            progressTintList = ColorStateList.valueOf(roles.primary)
            progressBackgroundTintList = ColorStateList.valueOf(roles.surfaceContainerHighest)
            thumbTintList = ColorStateList.valueOf(roles.primary)
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: android.widget.SeekBar, value: Int, user: Boolean) {
                    label.text = text(value)
                }
                override fun onStartTrackingTouch(bar: android.widget.SeekBar) = Unit
                override fun onStopTrackingTouch(bar: android.widget.SeekBar) = onDone(bar.progress)
            })
        }
    }
    val grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    val sheetTracker = MenuTouchTracker(grid) { true }
    // 开关按分组摆：30 个开关平铺一列等于没有顺序，找不着也记不住。
    fun groupHeading(text: String) = TextView(ctx).apply {
        this.text = text; textSize = Miuix.TEXT_L; setTextColor(ink); gravity = Gravity.START
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        setPadding((Miuix.GAP_S * dp).toInt(), (Miuix.GAP_L * dp).toInt(), 0, (Miuix.GAP_S * dp).toInt())
    }

    /**
     * 小节标题。原来「消息外观」「消息（头像 / 气泡）」「玻璃」「顶栏」「时间格式」
     * 五处各写一段一模一样的 TextView 设置，字号还分 15/13.5 两种。
     * MD3 里一级分组用 titleSmall、二级用 labelLarge，这里按层级给，不按调用处手写。
     */
    fun section(text: String, top: Boolean = false) = TextView(ctx).apply {
        this.text = text
        textSize = if (top) Miuix.TEXT_L else Miuix.TEXT_S
        setTextColor(if (top) ink else sub)
        gravity = Gravity.START
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        setPadding((Miuix.GAP_S * dp).toInt(), ((if (top) Miuix.GAP_XL else Miuix.GAP_L) * dp).toInt(), 0, ((if (top) Miuix.GAP_S else Miuix.GAP_XS) * dp).toInt())
    }
    for ((group, list) in featuresByGroup()) {
        grid.addView(groupHeading(group))
        list.forEach {
            grid.addView(cell(it).also(sheetTracker::track),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = (Miuix.GAP_HAIR * dp).toInt(); bottomMargin = (Miuix.GAP_HAIR * dp).toInt() })
        }
    }
    val heading = TextView(ctx).apply {
        text = "v${moduleVersion()}"; textSize = Miuix.TEXT_L; gravity = Gravity.START; setTextColor(ink)
        minimumHeight = (Miuix.ROW_S_DP * dp).toInt()
        setPadding((Miuix.GAP_S * dp).toInt(), 0, (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt())
    }
    card.addView(heading)
    card.addView(TextView(ctx).apply {
        text = "勾选仅表示配置开启，不代表效果已验证。部分功能需重进页面或重启 QQ（结束进程只结束当前进程）；恢复默认也遵循此规则。"
        textSize = Miuix.TEXT_XS; setTextColor(sub)
        setPadding((Miuix.GAP_S * dp).toInt(), 0, (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt())
    })
    card.addView(ScrollView(ctx).apply { isFillViewport = false; addView(grid) },
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    /**
     * MD3 的按钮形态：危险动作走 error 文字、其余走 primary 文字，
     * 而不是给每颗按钮套一块不透明的按压底色——原来叫「按钮」，看着像一排灰块。
     */
    fun button(label: String, body: () -> Unit) = TextView(ctx).apply {
        val danger = dangerousMenuItem(null, label)
        text = label; textSize = Miuix.TEXT_M; gravity = Gravity.CENTER
        setTextColor(if (danger) roles.error else roles.primary)
        minimumHeight = (Miuix.ROW_H_DP * dp).toInt()
        setPadding((Miuix.GAP_L * dp).toInt(), (Miuix.GAP_M * dp).toInt(), (Miuix.GAP_L * dp).toInt(), (Miuix.GAP_M * dp).toInt())
        background = menuPress(dp, danger = danger)
        setOnClickListener { body() }
        sheetTracker.track(this)
    }
    grid.addView(section("消息外观", top = true))
    val cornerLabel = TextView(ctx).apply {
        textSize = Miuix.TEXT_S; setTextColor(ink)
        gravity = Gravity.START
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        setPadding((Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_HAIR * dp).toInt())
    }
    grid.addView(section("消息（头像 / 气泡）"))
    grid.addView(cornerLabel)
    val radiusSeek = slider(cornerLabel, 50, prefs.getInt(AVATAR_RADIUS, Miuix.AVATAR_RADIUS_PERCENT),
        { "头像圆角：$it%（0% 为直角，50% 为圆形）" }) {
        prefs.edit().putInt(AVATAR_RADIUS, it).apply(); refreshMessageStyle()
    }.apply { contentDescription = "头像圆角百分比" }
    grid.addView(radiusSeek)
    val blurLabel = TextView(ctx).apply {
        textSize = Miuix.TEXT_S; setTextColor(ink)
        gravity = Gravity.START
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        setPadding((Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_HAIR * dp).toInt())
    }
    grid.addView(section("玻璃"))
    grid.addView(blurLabel)
    val blurSeek = slider(blurLabel, 15, prefs.getInt(GLASS_BLUR, 1),
        { "玻璃模糊：${it}dp（默认 1dp）" }) {
        prefs.edit().putInt(GLASS_BLUR, it).apply()
        refreshLooks(); card.invalidate()
    }.apply { contentDescription = "玻璃模糊半径" }
    grid.addView(blurSeek)
    val bubbleCornerLabel = TextView(ctx).apply {
        textSize = Miuix.TEXT_S; setTextColor(ink)
        gravity = Gravity.START
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        setPadding((Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_HAIR * dp).toInt())
    }
    grid.addView(bubbleCornerLabel)
    val bubbleCornerSeek = slider(bubbleCornerLabel, 32, prefs.getInt(BUBBLE_CORNER, Miuix.CARD_DP.toInt()),
        { "气泡圆角：${it}dp（默认 ${Miuix.CARD_DP.toInt()}dp）" }) {
        prefs.edit().putInt(BUBBLE_CORNER, it).apply()
        refreshChatLayout()
    }.apply { contentDescription = "气泡圆角半径" }
    grid.addView(bubbleCornerSeek)
    val bubblePadLabel = TextView(ctx).apply {
        textSize = Miuix.TEXT_S; setTextColor(ink)
        gravity = Gravity.START
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        setPadding((Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_HAIR * dp).toInt())
    }
    grid.addView(bubblePadLabel)
    val bubblePadSeek = slider(bubblePadLabel, 16, prefs.getInt(BUBBLE_PADDING, Miuix.BUBBLE_PAD_DP.toInt()),
        { "气泡边距：${it}dp（默认 ${Miuix.BUBBLE_PAD_DP.toInt()}dp）" }) {
        prefs.edit().putInt(BUBBLE_PADDING, it).apply()
        refreshChatLayout()
    }.apply { contentDescription = "气泡四周内边距" }
    grid.addView(bubblePadSeek)
    grid.addView(section("顶栏"))
    val safeShiftLabel = TextView(ctx).apply {
        textSize = Miuix.TEXT_S; setTextColor(ink)
        gravity = Gravity.START
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        setPadding((Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_HAIR * dp).toInt())
    }
    grid.addView(safeShiftLabel)
    val safeShiftSeek = slider(safeShiftLabel, 48, prefs.getInt(SAFE_TOP_SHIFT, 0), ::safeTopText) {
        prefs.edit().putInt(SAFE_TOP_SHIFT, it).apply()
        refreshLooks(); card.invalidate()
    }.apply { contentDescription = "顶栏再下移" }
    grid.addView(safeShiftSeek)
    grid.addView(section("时间格式"))
    val format = android.widget.EditText(ctx).apply {
        setText(prefs.getString(TIME_PATTERN, "HH:mm")); textSize = Miuix.TEXT_M; setTextColor(ink)
        hint = "时间格式，例如 MM-dd HH:mm:ss"; setHintTextColor(sub); isSingleLine = true
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        setPadding((Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt())
        contentDescription = "消息时间格式"
    }
    grid.addView(format)
    grid.addView(TextView(ctx).apply {
        text = TIME_FORMAT_GUIDE
        textSize = Miuix.TEXT_XXS; setTextColor(sub)
        gravity = Gravity.START
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        setPadding((Miuix.GAP_S * dp).toInt(), (Miuix.GAP_HAIR * dp).toInt(), (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt())
    })
    grid.addView(button("保存时间格式") {
        val value = format.text.toString()
        if (!validTimePattern(value)) format.error = "格式无效，例如 HH:mm 或 MM-dd HH:mm:ss"
        else { prefs.edit().putString(TIME_PATTERN, value).apply(); refreshMessageStyle(); format.error = null }
    })
    val activity = generateSequence(ctx) { (it as? ContextWrapper)?.baseContext?.takeIf { base -> base !== it } }
        .filterIsInstance<Activity>().firstOrNull()
    grid.addView(LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.END
        addView(TextView(ctx).apply {
            text = "每点一次就与上次的 qq-diag.txt 合并去重，并先清掉 Download 里的历史编号副本，所以永远只留一个文件。"
            textSize = Miuix.TEXT_XXS; setTextColor(sub)
            gravity = Gravity.END
            textAlignment = View.TEXT_ALIGNMENT_VIEW_END
            setPadding((Miuix.GAP_S * dp).toInt(), (Miuix.GAP_HAIR * dp).toInt(), (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt())
        })
        addView(button("导出全量日志（合并去重）") {
            exportFullQqLog(ctx, activity)
        })
        addView(button("恢复默认") {
            val edit = prefs.edit()
            features.forEach { edit.putBoolean(it.name, it.default) }
            edit.putString(TIME_PATTERN, "HH:mm").putInt(AVATAR_RADIUS, Miuix.AVATAR_RADIUS_PERCENT).putInt(GLASS_BLUR, 1)
                .putInt(BUBBLE_CORNER, Miuix.CARD_DP.toInt()).putInt(BUBBLE_PADDING, Miuix.BUBBLE_PAD_DP.toInt())
                .putInt(SAFE_TOP_SHIFT, 0)
            edit.apply(); format.setText("HH:mm"); radiusSeek.progress = Miuix.AVATAR_RADIUS_PERCENT; blurSeek.progress = 1
            bubbleCornerSeek.progress = Miuix.CARD_DP.toInt(); bubblePadSeek.progress = Miuix.BUBBLE_PAD_DP.toInt()
            safeShiftSeek.progress = 0
            safeShiftLabel.text = safeTopText(0)
            paints.forEach { it() }; refreshLooks(); card.invalidate()
        })
        addView(button("关于") { aboutQself(ctx) })
        addView(button("结束进程") {
            android.os.Process.killProcess(android.os.Process.myPid())
        })
        addView(button("好", ::close))
    })
    dim.addView(card, FrameLayout.LayoutParams(0, 0, Gravity.TOP or Gravity.LEFT))
    fun place() {
        val insets = decor.rootWindowInsets?.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
        val safeLeft = insets?.left ?: 0; val safeTop = insets?.top ?: 0
        val matrix = Matrix()
        anchor.transformMatrixToGlobal(matrix); decor.transformMatrixToLocal(matrix)
        val bounds = RectF(0f, 0f, anchor.width.toFloat(), anchor.height.toFloat())
        matrix.mapRect(bounds)
        val p = menuPlacement(decor.width - safeLeft - (insets?.right ?: 0),
            decor.height - safeTop - (insets?.bottom ?: 0),
            bounds.left.toInt() - safeLeft, bounds.top.toInt() - safeTop,
            bounds.right.toInt() - safeLeft, bounds.bottom.toInt() - safeTop, dp)
        val lp = card.layoutParams as FrameLayout.LayoutParams
        if (lp.width != p.width || lp.height != p.height || lp.leftMargin != p.left + safeLeft || lp.topMargin != p.top + safeTop) {
            lp.width = p.width; lp.height = p.height
            lp.leftMargin = p.left + safeLeft; lp.topMargin = p.top + safeTop
            card.layoutParams = lp
        }
        card.pivotX = (bounds.centerX() - p.left - safeLeft).coerceIn(0f, p.width.toFloat())
        card.pivotY = (bounds.centerY() - p.top - safeTop).coerceIn(0f, p.height.toFloat())
    }
    val layout = android.view.ViewTreeObserver.OnGlobalLayoutListener { place() }
    dim.setOnClickListener { close() }
    dim.isFocusableInTouchMode = true
    dim.setOnKeyListener { _, key, event ->
        if (key == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) { close(); true } else false
    }
    val back = OnBackInvokedCallback { close() }
    dim.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) {
            activity?.onBackInvokedDispatcher?.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, back)
        }
        override fun onViewDetachedFromWindow(view: View) {
            activity?.onBackInvokedDispatcher?.unregisterOnBackInvokedCallback(back)
            card.animate().cancel(); dim.animate().cancel()
            if (decor.viewTreeObserver.isAlive) decor.viewTreeObserver.removeOnGlobalLayoutListener(layout)
            (card.background as? Glass)?.dispose()
            sheets.remove(dim)
        }
    })
    sheets.add(dim)
    decor.addView(dim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    anchor.bringToFront()
    decor.viewTreeObserver.addOnGlobalLayoutListener(layout)
    place()
    dim.requestFocus()
    dim.animate().alpha(1f).setDuration(motionDuration(180)).setInterpolator(easing()).start()
    card.animate().scaleX(1f).scaleY(1f).translationY(0f)
        .setDuration(motionDuration(200)).setInterpolator(easing()).start()
}

fun resetMenus() {
    (sheets.toList() + knobs.toList()).forEach { view ->
        view.animate().cancel()
        (view.parent as? ViewGroup)?.removeView(view)
    }
    sheets.clear(); knobs.clear()
    nativeMenus.values.toList().forEach { it.dispose() }; nativeMenus.clear()
}
