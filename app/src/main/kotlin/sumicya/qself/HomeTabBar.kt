// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import java.util.Collections
import java.util.WeakHashMap
import java.lang.ref.WeakReference
import kotlin.math.roundToInt

/**
 * 首页底栏（QQTabLayout）与角标（QUIBadge / com.tencent.widget.d）。
 *
 * 为什么整块搬：这两件事共用同一批「原值记账表」——底栏改过的 layoutParams、内边距、
 * 图标 tint，角标改过的文字、最小宽、内边距，都靠 WeakHashMap 记下改前值，开关一关
 * 原样写回。记账表按视图共用、还原顺序也互相关联（先还原角标再还原底栏，否则角标
 * 的宽度会被底栏的重新布局覆盖），拆成两个文件就是两条互相依赖的还原链，所以整族切。
 *
 * 判据（动手前定的，可复算）：一个块能否独立成文件，看两个方向的边数——
 * 搬出符号被原文件引用 8 处（floated/floatStates/restoreBar/homeBar/barTouchHosts/
 * refreshNativeBadges/restoreBadgeLayouts/nativeBarContent），块内引用原文件的
 * 顶层符号只有 hide/texts/windowY/View.dp（都是公开工具，不构成回路）。
 * 8 个符号 private→internal；没有反向依赖。
 *
 * 失败语义：反射拿不到 QQ 的方法/字段时一律 runCatching 得 null，跳过该条美化，
 * 不改动原生布局；还原路径只写回记下的原值，不猜任何默认值。
 */

internal var nativeBarContent: ((ViewGroup) -> ViewGroup?)? = null

/** 三个输入均处于 badge.parent 的局部坐标；不把窗口像素直接写入 translationX。 */
internal fun centeredBadgeTranslation(previous: Float, anchor: Float, center: Float): Float =
    if (anchor.isFinite() && center.isFinite()) previous + anchor - center else previous

internal fun raisedBadgeTranslation(original: Float, glyphHeight: Int): Float =
    original - glyphHeight.coerceAtLeast(0)/2f


// ---- 首页底栏：QQ 自己的 TabLayout 原地浮成一颗玻璃胶囊，频道 / 动态页签藏掉。

internal val floated: MutableSet<View> = Collections.newSetFromMap(WeakHashMap())
private val originalFloatBottomMargin = WeakHashMap<View, Int>()
private val clearedDecorations = WeakHashMap<View, Int>()

private fun copyLayoutParams(lp: ViewGroup.LayoutParams): ViewGroup.LayoutParams = when (lp) {
    is FrameLayout.LayoutParams -> FrameLayout.LayoutParams(lp)
    is LinearLayout.LayoutParams -> LinearLayout.LayoutParams(lp)
    is RelativeLayout.LayoutParams -> RelativeLayout.LayoutParams(lp)
    is ViewGroup.MarginLayoutParams -> ViewGroup.MarginLayoutParams(lp)
    else -> ViewGroup.LayoutParams(lp)
}
private val tabLayoutGravityField by lazy {
    runCatching { cls("com.google.android.material.tabs.TabLayout").getDeclaredField("T").apply { isAccessible = true } }.getOrNull()
}
private val tabLayoutMinWidthField by lazy {
    runCatching { cls("com.google.android.material.tabs.TabLayout").getDeclaredField("P").apply { isAccessible = true } }.getOrNull()
}
private val tabDragSetGravityMethod by lazy {
    runCatching { cls("com.tencent.mobileqq.widget.TabDragAnimationView").getDeclaredMethod("setIconGravity", Integer.TYPE).apply { isAccessible = true } }.getOrNull()
}

internal class BarState(bar: ViewGroup) {
    val params = copyLayoutParams(bar.layoutParams)
    var background = bar.background
    val glass = Glass(bar, kernelBar = true) { selectedTab(bar) }
    val outline = bar.outlineProvider
    val clip = bar.clipToOutline
    val elevation = bar.elevation
    val origTranslationX = bar.translationX
    val origTabGravity = runCatching { tabLayoutGravityField?.getInt(bar) }.getOrNull()
    val origTabMinWidth = runCatching { tabLayoutMinWidthField?.getInt(bar) }.getOrNull()
    val parentClip = (bar.parent as? ViewGroup)?.clipChildren
    val ambientShadow = bar.outlineAmbientShadowColor
    val spotShadow = bar.outlineSpotShadowColor
    val padding = intArrayOf(bar.paddingLeft, bar.paddingTop, bar.paddingRight, bar.paddingBottom)
    val stripClip = (bar.getChildAt(0) as? ViewGroup)?.let { it.clipChildren to it.clipToPadding }
    val stripPadding = bar.getChildAt(0)?.let { intArrayOf(it.paddingLeft, it.paddingTop, it.paddingRight, it.paddingBottom) }
    val tabs = WeakHashMap<View, Pair<ViewGroup.LayoutParams, IntArray>>()
    val tabMinWidths = WeakHashMap<View, Int>()
    val tabCustoms = WeakHashMap<View, ViewGroup.LayoutParams>()
    val tabCustomClips = WeakHashMap<ViewGroup, Pair<Boolean, Boolean>>()
    val tabIcons = WeakHashMap<View, Pair<ViewGroup.LayoutParams, IntArray>>()
    val tabTexts = WeakHashMap<View, ViewGroup.LayoutParams>()
    val tabBadges = WeakHashMap<View, ViewGroup.LayoutParams>()
    val badgeClips = WeakHashMap<ViewGroup, Pair<Boolean, Boolean>>()
    fun restoreBadgeClips() {
        badgeClips.forEach { (group, old) -> group.clipChildren = old.first; group.clipToPadding = old.second }
        badgeClips.clear()
    }
    val touch = BarTouch(bar, nativeBarContent?.invoke(bar))
    var scrollListener: ViewTreeObserver.OnScrollChangedListener? = null
    var layoutListener: ViewTreeObserver.OnGlobalLayoutListener? = null
    var drawListener: ViewTreeObserver.OnPreDrawListener? = null
}
internal val floatStates = WeakHashMap<ViewGroup, BarState>()
internal fun restoreBar(bar: ViewGroup) {
    val state = floatStates.remove(bar) ?: return
    (bar.parent as? ViewGroup)?.let { barTouchHosts.remove(it) }
    state.touch.dispose()
    state.restoreBadgeClips()
    badgeLayouts.forEach { (view, layout) ->
        if (generateSequence(view.parent as? View) { it.parent as? View }.any { it === bar }) layout.restorePosition(view)
    }
    if (bar.viewTreeObserver.isAlive) {
        state.scrollListener?.let(bar.viewTreeObserver::removeOnScrollChangedListener)
        state.layoutListener?.let(bar.viewTreeObserver::removeOnGlobalLayoutListener)
        state.drawListener?.let(bar.viewTreeObserver::removeOnPreDrawListener)
    }
    state.glass.dispose()
    (bar.background as? Glass)?.dispose()
    state.origTabGravity?.let { g -> runCatching { tabLayoutGravityField?.setInt(bar, g) } }
    state.origTabMinWidth?.let { mw -> runCatching { tabLayoutMinWidthField?.setInt(bar, mw) } }
    bar.layoutParams = copyLayoutParams(state.params)
    bar.translationX = state.origTranslationX
    bar.background = state.background; bar.outlineProvider = state.outline; bar.clipToOutline = state.clip
    state.parentClip?.let { (bar.parent as? ViewGroup)?.clipChildren = it }
    bar.outlineAmbientShadowColor = state.ambientShadow; bar.outlineSpotShadowColor = state.spotShadow
    bar.elevation = state.elevation
    state.padding.let { bar.setPadding(it[0], it[1], it[2], it[3]) }
    state.stripPadding?.let { bar.getChildAt(0)?.setPadding(it[0], it[1], it[2], it[3]) }
    state.stripClip?.let { old -> (bar.getChildAt(0) as? ViewGroup)?.let {
        it.clipChildren = old.first; it.clipToPadding = old.second
    } }
    state.tabs.forEach { (tab, old) ->
        tab.layoutParams = copyLayoutParams(old.first)
        old.second.let { tab.setPadding(it[0], it[1], it[2], it[3]) }
    }
    state.tabMinWidths.forEach { (tab, mw) -> tab.minimumWidth = mw }
    state.tabCustoms.forEach { (v, oldLp) -> v.layoutParams = copyLayoutParams(oldLp) }
    state.tabCustomClips.forEach { (g, old) -> g.clipChildren = old.first; g.clipToPadding = old.second }
    state.tabIcons.forEach { (v, old) ->
        v.layoutParams = copyLayoutParams(old.first)
        old.second.let { v.setPadding(it[0], it[1], it[2], it[3]) }
    }
    state.tabTexts.forEach { (v, oldLp) -> v.layoutParams = copyLayoutParams(oldLp) }
    state.tabBadges.forEach { (v, oldLp) -> v.layoutParams = copyLayoutParams(oldLp) }
    floated.remove(bar); absorbed.remove(bar); originalFloatBottomMargin.remove(bar)
}

internal fun homeBar(bar: ViewGroup) {
    if (!on("玻璃底栏")) restoreBar(bar)
    else if (floated.add(bar)) {
        floatStates[bar] = BarState(bar)
        float(bar)
    }
    val glass = bar in floated
    // material TabLayout：bar → SlidingTabIndicator → TabView × N
    (bar.getChildAt(0) as? ViewGroup)?.let { strip ->
        for (i in 0 until strip.childCount) {
            val tab = strip.getChildAt(i)
            hide(tab, on("隐藏频道动态") && texts(tab).any { "频道" in it || "动态" in it || "小世界" in it })
            if (glass) {
                floatStates[bar]?.tabs?.getOrPut(tab) { copyLayoutParams(tab.layoutParams) to
                    intArrayOf(tab.paddingLeft, tab.paddingTop, tab.paddingRight, tab.paddingBottom) }
                fit(tab)
            }
        }
    }
    if (glass) settle(bar)
    if (bar.height == 0) return
    knob(bar)
    // QQ 给底栏铺的通栏模糊带、分割细线、纯色垫底：胶囊两侧会露出来，都藏。
    if (!glass) {
        restoreClearedDecorations()
        return
    }
    val frame = generateSequence(bar.parent as? ViewGroup) { it.parent as? ViewGroup }
        .firstOrNull { it.javaClass.simpleName == "TabFrameLayout" } ?: bar.parent as? ViewGroup
    frame?.let { clear(it, bar) }
}

private fun float(bar: ViewGroup) {
    bar.outlineProvider = capsule()
    bar.clipToOutline = false // 上游按压指示器从 56dp 扩到 78dp，不能裁在 64dp 栏内。
    (bar.parent as? ViewGroup)?.clipChildren = false
    val dp = bar.dp
    (bar.parent as? ViewGroup)?.let { barTouchHosts[it] = WeakReference(bar) }
    bar.elevation = Miuix.ELEV_BAR_DP * dp
    bar.outlineAmbientShadowColor = Palette.shadow(night())
    bar.outlineSpotShadowColor = bar.outlineAmbientShadowColor
    // 胶囊只包住页签、居中：iOS 那样不是通栏。
    bar.layoutParams?.let {
        it.width = ViewGroup.LayoutParams.WRAP_CONTENT
        it.height = (Miuix.ROW_TALL_DP * dp).toInt()
        when (it) {
            is FrameLayout.LayoutParams -> it.gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
            is LinearLayout.LayoutParams -> it.gravity = Gravity.CENTER_HORIZONTAL
            is RelativeLayout.LayoutParams -> it.addRule(RelativeLayout.CENTER_HORIZONTAL)
        }
        if (it is ViewGroup.MarginLayoutParams) {
            val base = originalFloatBottomMargin.getOrPut(bar) { it.bottomMargin }
            it.bottomMargin = base + (Miuix.GAP_M * dp).toInt()
        }
        bar.layoutParams = it
    }
    // 两头的留白放在页签条上而不是 bar 上：material 固定模式会把页签条量成 bar 的整宽（含 padding），放 bar 上会挤歪。
    bar.setPadding(0, 0, 0, 0)
    bar.getChildAt(0)?.setPadding((Miuix.GAP_XS * dp).toInt(), (Miuix.GAP_XS * dp).toInt(), (Miuix.GAP_XS * dp).toInt(), (Miuix.GAP_XS * dp).toInt())
    (bar.getChildAt(0) as? ViewGroup)?.let { it.clipChildren = false; it.clipToPadding = false }
    val glass = floatStates[bar]?.glass ?: Glass(bar, kernelBar = true) { selectedTab(bar) }
    bar.background = glass
    // 内容一滚、布局一变就重画一次玻璃（底栏自己不会因为身后的东西动而重画）；选中页签换了也要重画。
    val weak = WeakReference(bar)
    floatStates[bar]?.let { state ->
        state.scrollListener = ViewTreeObserver.OnScrollChangedListener { weak.get()?.invalidate() }
            .also(bar.viewTreeObserver::addOnScrollChangedListener)
        state.layoutListener = ViewTreeObserver.OnGlobalLayoutListener {
            weak.get()?.let { b ->
                if (b in floated) {
                    settle(b)
                    knob(b)
                    b.invalidate()
                }
            }
        }.also(bar.viewTreeObserver::addOnGlobalLayoutListener)
        state.drawListener = ViewTreeObserver.OnPreDrawListener {
            val b = weak.get() ?: return@OnPreDrawListener true
            if (b in floated) {
                val strip = b.getChildAt(0) as? ViewGroup
                if (strip != null) {
                    for (i in 0 until strip.childCount) {
                        val tab = strip.getChildAt(i)
                        if (tab.visibility != View.GONE) fit(tab)
                    }
                }
                settle(b)
                // 原来这里「布局还在请求中就 return false 取消这一帧」，真机上每帧落一条
                // VRI cancelAndRedraw（predraw_sumicya.qself…）：取消一帧等于让整棵树再走一遍
                // measure/layout。settle 是幂等的，晚一帧生效看不出来，代价却整整少一次遍历。
                knob(b)
            }
            state.glass.sync()
            true
        }.also(bar.viewTreeObserver::addOnPreDrawListener)
    }
}

/** DOWN 仍走原生点击；只把越过阈值的纵向拖动交还背后的原生滚动容器。 */
internal fun verticalBarDrag(dx: Float, dy: Float, slop: Int): Boolean =
    kotlin.math.abs(dy) > slop && kotlin.math.abs(dy) > kotlin.math.abs(dx)

/** 把整条手势平移进原生页的边界，保留所有后续位移和速度。 */
internal fun barTouchOffset(point: Float, size: Int): Float =
    if (size <= 2) 0f else point.coerceIn(1f, size - 1f) - point

internal class BarTouch(bar: ViewGroup, pager: ViewGroup?) {
    private val pager = pager?.let { WeakReference(it) }
    private val bar = WeakReference(bar)
    private var owner: WeakReference<ViewGroup>? = null
    private var target: WeakReference<View>? = null
    private var down: MotionEvent? = null
    private var forwarding = false
    private var selecting = false
    private var badgeGesture = false
    private var offsetX = 0f
    private var offsetY = 0f
    private val slop = android.view.ViewConfiguration.get(bar.context).scaledTouchSlop
    private val attach = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) = cancel()
    }
    init {
        bar.addOnAttachStateChangeListener(attach)
        if (pager == null) log("底栏原生内容页未绑定：保留按压/横拖，不猜纵滑目标")
    }
    fun dispose() { cancel(); bar.get()?.removeOnAttachStateChangeListener(attach) }

    private fun point(source: View, dest: View, x: Float, y: Float): FloatArray {
        val matrix = android.graphics.Matrix()
        source.transformMatrixToGlobal(matrix); dest.transformMatrixToLocal(matrix)
        return floatArrayOf(x, y).also(matrix::mapPoints)
    }
    private fun contains(source: View, dest: View, event: MotionEvent): Boolean {
        val p = point(source, dest, event.x, event.y)
        return p[0] >= 0 && p[0] < dest.width && p[1] >= 0 && p[1] < dest.height
    }
    private fun send(source: View, dest: View, event: MotionEvent): Boolean {
        val matrix = android.graphics.Matrix()
        source.transformMatrixToGlobal(matrix); dest.transformMatrixToLocal(matrix)
        val copy = MotionEvent.obtain(event)
        return try { copy.transform(matrix); copy.offsetLocation(offsetX, offsetY); dest.dispatchTouchEvent(copy) } finally { copy.recycle() }
    }
    fun dispatch(source: ViewGroup, event: MotionEvent, native: (MotionEvent) -> Boolean): Boolean {
        val bar = bar.get() ?: return native(event)
        val host = bar.parent as? ViewGroup ?: return native(event)
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            // 宿主先正常向胶囊分发；胶囊内部由自己的钩子跟踪，不拦设置按钮/浮层。
            if (source === host && contains(host, bar, event)) return native(event)
            // 徽标仍原生拖动/长按，但 DOWN 的视觉反馈不再漏掉。
            var nativeBadge = false
            if (source === bar) {
                fun badgeHit(view: View): Boolean {
                    if (!view.isShown || !contains(bar, view, event)) return false
                    if (generateSequence<Class<*>>(view.javaClass) { it.superclass }
                        .any { it.name == "com.tencent.mobileqq.quibadge.QUIBadge" }) return true
                    return view is ViewGroup && (0 until view.childCount).any { badgeHit(view.getChildAt(it)) }
                }
                nativeBadge = badgeHit(bar)
            }
            val pager = pager?.get()?.takeIf { it.isShown && it.parent === host }
            if (source === host) {
                if (pager == null) return native(event)
                if (point(host, bar, event.x, event.y)[1] < 0) return native(event)
                for (i in host.indexOfChild(pager) + 1 until host.childCount) {
                    val child = host.getChildAt(i)
                    if (child !== bar && child.isShown && child !in clearedDecorations && contains(host, child, event))
                        return native(event)
                }
            }
            cancel()
            badgeGesture = nativeBadge
            owner = WeakReference(source); target = pager?.let { WeakReference(it) }
            down = MotionEvent.obtain(event)
            if (source === bar) (bar.background as? Glass)?.kernelTouchDown(event.x)
        }
        if (owner?.get() !== source || down == null) return native(event)
        val first = down!!
        val dest = target?.get()
        if (!on("玻璃底栏") || (dest != null && !dest.isAttachedToWindow)) { cancel(); return native(event) }
        if (badgeGesture) {
            val handled = native(event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) clear()
            return handled
        }
        // 未接管前的多指手势仍归原生；不向列表合成缺失的 POINTER_DOWN。
        if (!forwarding && event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            (bar.background as? Glass)?.endKernelDrag(false)
            clear(); return native(event)
        }
        if (!forwarding && !selecting && event.actionMasked == MotionEvent.ACTION_MOVE &&
            kotlin.math.abs(event.x - first.x) > slop &&
            kotlin.math.abs(event.x - first.x) >= kotlin.math.abs(event.y - first.y)) {
            val glass = bar.background as? Glass
            val start = point(source, bar, first.x, first.y)
            if (source === bar && glass?.beginKernelDrag(start[0]) == true) {
                val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                try { native(cancel) } finally { cancel.recycle() }
                selecting = true; host.requestDisallowInterceptTouchEvent(true)
            } else { clear(); return native(event) }
        }
        if (selecting) {
            val glass = bar.background as? Glass
            if (event.actionMasked == MotionEvent.ACTION_MOVE) glass?.dragKernel(point(source, bar, event.x, event.y)[0])
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                selecting = false
                glass?.endKernelDrag(event.actionMasked == MotionEvent.ACTION_UP)
                clear()
            }
            return true
        }
        if (!forwarding && dest != null && event.actionMasked == MotionEvent.ACTION_MOVE &&
            verticalBarDrag(event.x - first.x, event.y - first.y, slop)) {
            val anchor = point(source, dest, first.x, first.y)
            offsetX = barTouchOffset(anchor[0], dest.width)
            offsetY = barTouchOffset(anchor[1], dest.height)
            val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
            try { native(cancel) } finally { cancel.recycle() }
            if (!send(source, dest, first)) {
                clear()
                return native(event) // 原生页拒绝 DOWN 就不能宣称已接管，也不能吞掉后续事件。
            }
            forwarding = true
            (bar.background as? Glass)?.kernelTouchEnd()
            host.requestDisallowInterceptTouchEvent(true)
        }
        if (!forwarding && source === bar && event.actionMasked == MotionEvent.ACTION_UP) {
            val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
            try { native(cancel) } finally { cancel.recycle() }
            val count = (bar.getChildAt(0) as? ViewGroup)?.let { strip ->
                (0 until strip.childCount).count { strip.getChildAt(it).visibility == View.VISIBLE }
            } ?: 0
            val rtl = bar.layoutDirection == View.LAYOUT_DIRECTION_RTL
            val sameTab = kernelIndex(event.x/bar.dp,bar.width/bar.dp,count,rtl) ==
                kernelIndex(first.x/bar.dp,bar.width/bar.dp,count,rtl)
            (bar.background as? Glass)?.kernelTouchEnd(sameTab && event.x in 0f..bar.width.toFloat() && event.y in 0f..bar.height.toFloat())
            clear(); return true
        }
        if (forwarding && dest != null) send(source, dest, event) else native(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) clear()
        return true
    }
    private fun clear() {
        if (selecting) (bar.get()?.background as? Glass)?.endKernelDrag(false)
        selecting = false; badgeGesture = false
        (bar.get()?.background as? Glass)?.kernelTouchEnd()
        down?.recycle(); down = null; owner = null; target = null; forwarding = false; offsetX = 0f; offsetY = 0f
        bar.get()?.parent?.requestDisallowInterceptTouchEvent(false)
    }
    fun cancel() {
        val source = owner?.get(); val dest = target?.get()
        val event = down?.let { MotionEvent.obtain(it).apply { action = MotionEvent.ACTION_CANCEL } }
        val active = forwarding
        if (source != null && event != null) try {
            if (active && dest != null) send(source, dest, event)
            else { clear(); source.dispatchTouchEvent(event) }
        } finally { event.recycle(); clear() } else { event?.recycle(); clear() }
    }
}
internal val barTouchHosts = WeakHashMap<ViewGroup, WeakReference<ViewGroup>>()

/** 上游最小宽 76dp、指示器高 56dp；各项等宽，数字变长时一同扩展。 */
private val countTabWidths = WeakHashMap<View, Int>()

private fun uniformTabWidth(strip: ViewGroup?, dp: Float): Int {
    val maxCountW = strip?.let { group ->
        (0 until group.childCount).filter { group.getChildAt(it).visibility != View.GONE }
            .maxOfOrNull { countTabWidths[group.getChildAt(it)] ?: 0 }
    } ?: 0
    return kernelTabWidth(dp, maxCountW)
}

private fun fit(tab: View) {
    val strip = tab.parent as? ViewGroup
    val bar = strip?.parent as? ViewGroup
    val state = bar?.let { floatStates[it] }
    val dp = tab.dp
    val w = uniformTabWidth(strip, dp)
    if (bar != null) {
        runCatching {
            if (tabLayoutGravityField?.getInt(bar) != 0) tabLayoutGravityField?.setInt(bar, 0)
            if (tabLayoutMinWidthField?.getInt(bar) != w) tabLayoutMinWidthField?.setInt(bar, w)
        }
    }
    state?.tabMinWidths?.getOrPut(tab) { tab.minimumWidth }
    if (tab.minimumWidth != w) tab.minimumWidth = w
    val lp = tab.layoutParams as? LinearLayout.LayoutParams ?: return
    if (lp.width != w || lp.height != ViewGroup.LayoutParams.MATCH_PARENT || lp.weight != 0f ||
        tab.paddingLeft != 0 || tab.paddingTop != 0 || tab.paddingRight != 0 || tab.paddingBottom != 0) {
        lp.width = w
        lp.height = ViewGroup.LayoutParams.MATCH_PARENT
        lp.weight = 0f
        tab.setPadding(0, 0, 0, 0)
        tab.layoutParams = lp
    }
    // 真包 TabLayout$TabView 子视图顺序为：0=f(ImageView), 1=e(TextView), 2=m(customView: r/i/c07.xml 或 TianshuRedTouch)。
    // 严禁用 getChildAt(0) as? ViewGroup（恒为 null），直接通过 findViewById 定位图标/文字/角标并向上遍历至 tab。
    val icon = tab.findViewById<View>(0x7f0a67c7)
    val text = tab.findViewById<TextView>(0x7f0a7345)
    val badge = tab.findViewById<View>(0x7f0a74a1)
    val anchor = tab.findViewById<View>(0x7f0a75e0)
    var cur = (icon ?: text ?: badge)?.parent as? ViewGroup
    while (cur != null && cur !== tab && cur !== strip) {
        val group = cur
        state?.tabCustomClips?.getOrPut(group) { group.clipChildren to group.clipToPadding }
        if (group.clipChildren || group.clipToPadding) {
            group.clipChildren = false
            group.clipToPadding = false
        }
        group.layoutParams?.let { clp ->
            state?.tabCustoms?.getOrPut(group) { copyLayoutParams(clp) }
            if (clp.width != ViewGroup.LayoutParams.MATCH_PARENT || clp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
                clp.width = ViewGroup.LayoutParams.MATCH_PARENT
                clp.height = ViewGroup.LayoutParams.MATCH_PARENT
                when (clp) {
                    is LinearLayout.LayoutParams -> clp.gravity = Gravity.CENTER
                    is FrameLayout.LayoutParams -> clp.gravity = Gravity.CENTER
                }
                group.layoutParams = clp
            }
        }
        cur = group.parent as? ViewGroup
    }
    anchor?.layoutParams?.let { alp ->
        state?.tabCustoms?.getOrPut(anchor) { copyLayoutParams(alp) }
        if (alp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
            alp.height = ViewGroup.LayoutParams.MATCH_PARENT
            anchor.layoutParams = alp
        }
    }
    icon?.let { iv ->
        val ilp = iv.layoutParams
        if (ilp != null) {
            state?.tabIcons?.getOrPut(iv) {
                copyLayoutParams(ilp) to intArrayOf(iv.paddingLeft, iv.paddingTop, iv.paddingRight, iv.paddingBottom)
            }
            val hasLabel = text != null && text.visibility != View.GONE
            val padTop = if (hasLabel) (Miuix.GAP_S * dp).roundToInt() else 0
            val targetGravity = if (hasLabel) 1 else 0
            runCatching { tabDragSetGravityMethod?.invoke(iv, targetGravity) }
            if (ilp.width != ViewGroup.LayoutParams.MATCH_PARENT || ilp.height != ViewGroup.LayoutParams.MATCH_PARENT ||
                iv.paddingTop != padTop || iv.paddingBottom != 0 || iv.paddingLeft != 0 || iv.paddingRight != 0) {
                ilp.width = ViewGroup.LayoutParams.MATCH_PARENT
                ilp.height = ViewGroup.LayoutParams.MATCH_PARENT
                iv.setPadding(0, padTop, 0, 0)
                iv.layoutParams = ilp
            }
        }
    }
    text?.let { tv ->
        val tlp = tv.layoutParams as? ViewGroup.MarginLayoutParams
        if (tlp != null) {
            state?.tabTexts?.getOrPut(tv) { copyLayoutParams(tlp) }
            val btm = (Miuix.GAP_S * dp).roundToInt()
            if (tlp is RelativeLayout.LayoutParams) {
                tlp.addRule(RelativeLayout.CENTER_HORIZONTAL, RelativeLayout.TRUE)
                tlp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM, RelativeLayout.TRUE)
            }
            if (tlp.bottomMargin != btm || tlp.leftMargin != 0 || tlp.rightMargin != 0 || tv.gravity != Gravity.CENTER) {
                tlp.bottomMargin = btm
                tlp.leftMargin = 0
                tlp.rightMargin = 0
                tv.gravity = Gravity.CENTER
                tv.layoutParams = tlp
            }
        }
    }
    badge?.let { bv ->
        if (bv in badgeLayouts && bv.visibility == View.VISIBLE && tab.width > 0 && bv.width > 0) {
            val targetTx = tab.width / 2f - (bv.left + bv.width / 2f)
            if (bv.translationX != targetTx) bv.translationX = targetTx
        } else {
            val blp = bv.layoutParams as? RelativeLayout.LayoutParams
            if (blp != null) {
                state?.tabBadges?.getOrPut(bv) { copyLayoutParams(blp) }
                val topM = (Miuix.BADGE_TOP_DP * dp).roundToInt()
                if (blp.topMargin != topM) {
                    blp.topMargin = topM
                    bv.layoutParams = blp
                }
            }
        }
    }
}

/** material TabLayout 选中的那个 TabView（bar → SlidingTabIndicator → TabView × N）。 */
fun selectedTab(bar: ViewGroup): View? {
    val strip = bar.getChildAt(0) as? ViewGroup ?: return null
    for (i in 0 until strip.childCount) strip.getChildAt(i).let { if (it.isSelected && it.visibility == View.VISIBLE) return it }
    return null
}

/** QQ 给手势条留的底部内边距（可能随 insets 反复设回来）挪成外边距，胶囊本身不带空腔。 */
private val absorbed = WeakHashMap<View, Int>()

/** 底栏与右侧设置按钮作为整体在父容器内水平居中时，底栏相对父容器中心的水平平移量。 */
internal fun centeredBarTranslationX(hostWidth: Int, barWidth: Int, density: Float, rtl: Boolean): Float {
    if (hostWidth <= 0 || barWidth <= 0) return 0f
    val gap = (Miuix.GAP_M * density).toInt()
    val knobW = (Miuix.BAR_MIN_W_DP * density).toInt()
    val edge = (Miuix.GAP_S * density).toInt()
    if (barWidth + gap + knobW + 2 * edge > hostWidth) return 0f
    val shift = (gap + knobW) / 2f
    return if (rtl) shift else -shift
}

private fun settle(bar: ViewGroup) {
    floatStates[bar]?.let { state ->
        if (bar.background !== state.glass) {
            if (bar.background !is Glass) state.background = bar.background
            bar.background = state.glass
        }
        val shadow = Palette.shadow(night())
        bar.outlineAmbientShadowColor = shadow
        bar.outlineSpotShadowColor = shadow
    }
    val dp = bar.dp
    val pad4 = (Miuix.GAP_XS * dp).toInt()
    val strip = bar.getChildAt(0) as? ViewGroup
    val tabW = uniformTabWidth(strip, dp)
    var visibleTabs = 0
    strip?.let {
        if (it.paddingLeft != pad4 || it.paddingTop != pad4 || it.paddingRight != pad4 || it.paddingBottom != pad4) {
            it.setPadding(pad4, pad4, pad4, pad4)
        }
        if (it.clipChildren || it.clipToPadding) {
            it.clipChildren = false
            it.clipToPadding = false
        }
        for (i in 0 until it.childCount) {
            if (it.getChildAt(i).visibility != View.GONE) visibleTabs++
        }
    }
    runCatching {
        if (tabLayoutGravityField?.getInt(bar) != 0) tabLayoutGravityField?.setInt(bar, 0)
        if (tabLayoutMinWidthField?.getInt(bar) != tabW) tabLayoutMinWidthField?.setInt(bar, tabW)
    }
    val inset = bar.paddingBottom
    val delta = if (inset > 0) inset - (absorbed[bar] ?: 0) else 0
    if (inset > 0) absorbed[bar] = inset
    if (bar.paddingLeft != 0 || bar.paddingTop != 0 || bar.paddingRight != 0 || bar.paddingBottom != 0) {
        bar.setPadding(0, 0, 0, 0)
    }
    val targetW = if (visibleTabs > 0) visibleTabs * tabW + 2 * pad4 else ViewGroup.LayoutParams.WRAP_CONTENT
    val targetH = (Miuix.ROW_TALL_DP * dp).toInt()
    val hostW = (bar.parent as? View)?.width?.takeIf { it > 0 } ?: bar.resources.displayMetrics.widthPixels
    val barW = if (targetW > 0) targetW else (bar.width.takeIf { it > 0 } ?: bar.measuredWidth)
    val targetTx = centeredBarTranslationX(hostW, barW, dp, bar.layoutDirection == View.LAYOUT_DIRECTION_RTL)
    if (bar.translationX != targetTx) bar.translationX = targetTx
    (bar.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
        val base = originalFloatBottomMargin.getOrPut(bar) { it.bottomMargin }
        val minBottom = base + (Miuix.GAP_M * dp).toInt() + (absorbed[bar] ?: 0)
        val targetBottom = if (delta != 0) it.bottomMargin + delta else it.bottomMargin.coerceAtLeast(minBottom)
        if (it.width != targetW || it.height != targetH || it.bottomMargin != targetBottom) {
            it.width = targetW
            it.height = targetH
            it.bottomMargin = targetBottom
            when (it) {
                is FrameLayout.LayoutParams -> it.gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
                is LinearLayout.LayoutParams -> it.gravity = Gravity.CENTER_HORIZONTAL
                is RelativeLayout.LayoutParams -> it.addRule(RelativeLayout.CENTER_HORIZONTAL)
            }
            bar.layoutParams = it
        }
    }
}
/** 只有 QQ 已经把标签压成 99+、且方法仍提供真实数值时才展开；不猜其它徽标文案。 */
internal fun exactBadgeText(label: String?, count: Long): String? =
    if (label == "99+" && count > 99) count.toString() else null

/** 真包 d(TextView, style, count, background, limit, label, flag)：计数不是 style。 */
internal fun legacyBadgeCount(args: Array<out Any?>): Long? =
    (args.getOrNull(2) as? Number)?.toLong()?.takeIf { it > 99 && (args.getOrNull(1) as? Number)?.toInt() in setOf(3, 4, 7, 9) }

/** QUIBadge 的 d.a 入口会先 setRedText("99+") 并清空 mNum，必须在这个入口保留真计数。 */
internal fun unclampedBadgeArgs(args: Array<Any?>): Array<Any?> =
    if (args.size == 5 && legacyBadgeCount(args) != null)
        args.copyOf().also { it[3] = Int.MAX_VALUE } else args

internal fun bottomNumericBadge(label: String?, type: Int): Boolean =
    type in setOf(2, 3, 4, 5, 9) && !label.isNullOrEmpty() && label.all { it.isDigit() } && label.any { it != '0' }

internal fun numericBadgeWidth(textWidth: Float, height: Int, horizontalPadding: Int): Int =
    maxOf(height, kotlin.math.ceil(textWidth.toDouble()).toInt() + horizontalPadding * 2)

private class BadgeLayout(view: View) {
    private val params = view.layoutParams?.let(::copyLayoutParams)
    private val minWidth = view.minimumWidth
    private val translationX = view.translationX
    private val translationY = view.translationY
    fun raise(view: View, glyphHeight: Int) { view.translationY = raisedBadgeTranslation(translationY,glyphHeight) }
    fun restorePosition(view: View) { view.translationX = translationX; view.translationY = translationY; view.requestLayout() }
    private val padding = intArrayOf(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom)
    private val text = (view as? TextView)?.text
    private val gravity = (view as? TextView)?.gravity
    fun restore(view: View) {
        params?.let { view.layoutParams = copyLayoutParams(it) }
        view.minimumWidth = minWidth
        restorePosition(view)
        view.setPadding(padding[0], padding[1], padding[2], padding[3])
        if (view is TextView) { view.text = text; gravity?.let { view.gravity = it } }
    }
}
private val badgeLayouts = WeakHashMap<View, BadgeLayout>()
private var restoreNativeBadge: ((View) -> Unit)? = null
internal var refreshNativeBadges: (() -> Unit)? = null
private fun refitBarForTab(tab: View) {
    val strip = tab.parent as? ViewGroup ?: run { fit(tab); return }
    for (i in 0 until strip.childCount) {
        val child = strip.getChildAt(i)
        if (child.visibility != View.GONE) fit(child)
    }
    (strip.parent as? ViewGroup)?.let { bar -> if (bar in floated) settle(bar) }
}
internal fun restoreBadgeLayouts() {
    badgeLayouts.entries.toList().forEach { (view, state) ->
        state.restore(view)
        if (view !is TextView) restoreNativeBadge?.invoke(view)
    }
    badgeLayouts.clear()
    floatStates.values.forEach { it.restoreBadgeClips() }
    countTabWidths.keys.toList().forEach { tab -> countTabWidths.remove(tab); refitBarForTab(tab) }
}

/** 旧 TextView 与 QUIBadge 分别在真实数据入口处理；文字、测量宽度和内边距同时更新。 */
fun exactCount() {
    val badge = cls("com.tencent.mobileqq.quibadge.QUIBadge")
    val viewType = badge.getDeclaredField("mViewType").apply { isAccessible = true }
    val text = badge.getDeclaredField("mText").apply { isAccessible = true }
    val num = badge.getDeclaredField("mNum").apply { isAccessible = true }
    val paint = badge.getDeclaredField("mTextPaint").apply { isAccessible = true }
    val minHeight = badge.method("getMinHeight").apply { isAccessible = true }
    // 关闭时保留真实数据记录、恢复原文字；再开启不必等新消息触发一次绑定。
    val counts = WeakHashMap<View, Long>()
    val nativeTexts = WeakHashMap<View, String>()
    restoreNativeBadge = { view -> nativeTexts.remove(view)?.let { text.set(view, it); view.invalidate() } }
    val legacy = cls("com.tencent.widget.d").getDeclaredMethod("d", TextView::class.java,
        Integer.TYPE, Integer.TYPE, Integer.TYPE, Integer.TYPE, String::class.java, Boolean::class.javaPrimitiveType)
    fun wrap(view: View) {
        badgeLayouts.getOrPut(view) { BadgeLayout(view) }
        view.layoutParams?.let { lp -> if (lp.width != ViewGroup.LayoutParams.WRAP_CONTENT) {
            lp.width = ViewGroup.LayoutParams.WRAP_CONTENT; view.layoutParams = lp
        } }
    }
    fun expand(value: Any?) {
        val view = value as? View ?: return
        val label = text.get(view) as? String ?: return
        val count = counts[view] ?: (num.get(view) as? Number)?.toLong() ?: return
        val fixed = exactBadgeText(label, count) ?: return
        nativeTexts.putIfAbsent(view, label)
        wrap(view); text.set(view, fixed)
        view.requestLayout(); view.invalidate()
    }
    refreshNativeBadges = { counts.keys.toList().forEach { expand(it) } }
    fun beforeBinding(view: View) {
        badgeLayouts.remove(view)?.restore(view)
        restoreNativeBadge?.invoke(view)
        counts.remove(view)
    }
    fun bottomTab(view: View): View? {
        val bar = generateSequence(view.parent as? ViewGroup) { it.parent as? ViewGroup }
            .firstOrNull { it in floated } ?: return null
        val strip = bar.getChildAt(0) ?: return null
        return generateSequence(view) { it.parent as? View }.firstOrNull { it.parent === strip }
    }
    val glyphBounds = Rect()
    // onLayout 每次布局都跑，这三样不能每次 new。
    val badgeMatrix = Matrix()
    val badgeAnchor = FloatArray(2)
    val badgeCenter = FloatArray(2)
    // 底栏数字的画笔与颜色：onDraw 每次绘制都要用，按夜/昼缓存。
    val badgePaint = Paint()
    var badgeDark: Boolean? = null
    var badgeColor = 0
    hook(badge.getDeclaredMethod("onLayout", Boolean::class.javaPrimitiveType,
        Integer.TYPE, Integer.TYPE, Integer.TYPE, Integer.TYPE), gated = false) { chain ->
        // 真包 onLayout 会更新 mDelegateRect；先校正位置，再让原生更新触摸区域。
        run {
            val view = chain.thisObject as View
            val tab = bottomTab(view) ?: return@run
            val label = text.get(view) as? String
            if (on("未读实数") && bottomNumericBadge(label, viewType.getInt(view))) {
                val layout = badgeLayouts.getOrPut(view) { BadgeLayout(view) }
                // 用数字字形的实际高度，不以字号或 dp 猜测；从原始位置计算，重复布局不累积。
                (paint.get(view) as Paint).getTextBounds("0123456789",0,10,glyphBounds)
                layout.raise(view,glyphBounds.height())
                val bar = tab.parent?.parent as? ViewGroup
                floatStates[bar]?.let { state ->
                    var group = view.parent as? ViewGroup
                    while (group != null && group !== tab.parent) {
                        state.badgeClips.getOrPut(group) { group.clipChildren to group.clipToPadding }
                        group.clipChildren = false; group.clipToPadding = false
                        if (group === tab) break
                        group = group.parent as? ViewGroup
                    }
                }
                val parent = view.parent as? View ?: return@run
                // Matrix 与两个 float[2] 复用：onLayout 每次布局都会走到这里。
                tab.transformMatrixToGlobal(badgeMatrix); parent.transformMatrixToLocal(badgeMatrix)
                badgeAnchor[0] = tab.width / 2f; badgeAnchor[1] = tab.height / 2f
                badgeMatrix.mapPoints(badgeAnchor)
                badgeMatrix.reset()
                view.transformMatrixToGlobal(badgeMatrix); parent.transformMatrixToLocal(badgeMatrix)
                badgeCenter[0] = view.width / 2f; badgeCenter[1] = view.height / 2f
                badgeMatrix.mapPoints(badgeCenter)
                view.translationX = centeredBadgeTranslation(view.translationX, badgeAnchor[0], badgeCenter[0])
                val needed = maxOf((56 * view.dp).toInt(), numericBadgeWidth((paint.get(view) as Paint).measureText(label), 0, (6 * view.dp).toInt()))
                if (countTabWidths.put(tab, needed) != needed) refitBarForTab(tab)
            } else if (countTabWidths.remove(tab) != null) refitBarForTab(tab)
        }
        chain.proceed()
    }
    // 底栏纯数字直接绘字，不调用原生 drawBackground/drawBorder；其他场景不动。
    hook(badge.getDeclaredMethod("onDraw", android.graphics.Canvas::class.java)) { chain ->
        val view = chain.thisObject as View
        val label = text.get(view) as? String ?: return@hook chain.proceed()
        if (bottomTab(view) == null || !bottomNumericBadge(label, viewType.getInt(view))) chain.proceed()
        else {
            // 这是一次绘制会走到的路：night() 要反射查 QQ 主题，monet() 还要读开关与系统资源。
            // 两者都只取决于「夜/昼」，按这个缓存，昼夜里各算一次。
            val dark = night()
            if (badgeDark != dark) {
                badgeDark = dark
                badgeColor = monet(dark, 0xFF) ?: Palette.roles().error
            }
            val p = badgePaint
            p.set(paint.get(view) as Paint)
            p.textAlign = Paint.Align.CENTER
            p.color = badgeColor
            val metrics = p.fontMetrics
            (chain.getArg(0) as android.graphics.Canvas).drawText(label, view.width / 2f,
                view.height / 2f - (metrics.ascent + metrics.descent) / 2f, p)
            null
        }
    }
    val binding = cls("com.tencent.widget.d").getDeclaredMethod("a", badge,
        Integer.TYPE, Integer.TYPE, Integer.TYPE, String::class.java)
    hook(binding, gated = false) { chain ->
        val args = chain.args.toTypedArray()
        val view = args[0] as? View
        chain.proceed(if (on("未读实数")) unclampedBadgeArgs(args) else args).also {
            if (view != null) {
                legacyBadgeCount(args)?.let { counts[view] = it } ?: counts.remove(view)
                if (on("未读实数")) expand(view)
            }
        }
    }
    // 用公开数量入口，不依赖私有 updateNum 是否被内联；关闭时也记录以支持即时重开。
    for (name in listOf("setRedNum", "setGrayNum", "setAIOBarNum")) {
        hook(badge.getDeclaredMethod(name, Integer.TYPE), gated = false) { chain ->
            val view = chain.thisObject as View
            beforeBinding(view)
            chain.proceed().also {
                counts[view] = (chain.getArg(0) as Number).toLong()
                if (on("未读实数")) expand(view)
            }
        }
    }
    // 数字变成 NEW、红点或图标时清掉旧计数，禁止把复用视图的旧数字填到新文案。
    for (name in listOf("setRedText", "setGrayText", "setRedDot", "setGrayDot", "setIcon",
            "setRedNumWithIcon", "setGrayNumWIthIcon")) {
        hook(badge.method(name), gated = false) { chain ->
            beforeBinding(chain.thisObject as View)
            chain.proceed()
        }
    }
    hook(badge.method("getMinWidth")) { chain ->
        val native = chain.proceed()
        val view = chain.thisObject as? View ?: return@hook native
        val label = text.get(view) as? String ?: return@hook native
        val count = counts[view] ?: (num.get(view) as? Number)?.toLong() ?: return@hook native
        if (count <= 99 || label != count.toString()) return@hook native
        numericBadgeWidth((paint.get(view) as Paint).measureText(label), minHeight.invoke(view) as Int, (4 * view.dp).toInt())
    }
    hook(legacy) { chain ->
        val view = chain.getArg(0) as? TextView
        view?.let { badgeLayouts.remove(it)?.restore(it) }
        val count = legacyBadgeCount(Array<Any?>(7) { chain.getArg(it) })
        chain.proceed().also {
            if (view != null && count != null) exactBadgeText(view.text?.toString(), count)?.let { fixed ->
                wrap(view)
                view.text = fixed; view.gravity = Gravity.CENTER
                val gap = (4 * view.dp).toInt()
                view.setPadding(gap, view.paddingTop, gap, view.paddingBottom)
                view.minimumWidth = maxOf(view.minimumHeight, (18 * view.dp).toInt())
                view.requestLayout(); view.invalidate()
            }
        }
    }
}
/** 底栏父容器里除内容页（ViewPager）与底栏自身之外、盖在底栏那一带的装饰：模糊层、细线、纯 View 垫底。 */
private fun clear(root: ViewGroup, bar: ViewGroup) {
    val top = windowY(bar) - (24 * bar.dp).toInt()
    val content = nativeBarContent?.invoke(bar)
    fun go(v: View) {
        if (v === bar || v === content) return
        val name = v.javaClass.simpleName
        val strip = v.height <= bar.height * 2 && v.width > bar.width / 2
        val decorative = name.contains("Blur") || (strip && (v.javaClass == View::class.java || v.height <= 2))
        if (decorative && windowY(v) + v.height > top && !v.isAncestorOf(bar)) {
            clearedDecorations.putIfAbsent(v, v.visibility)
            if (v.visibility == View.VISIBLE) v.visibility = View.INVISIBLE
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) go(v.getChildAt(i))
    }
    go(root)
}

internal fun restoreClearedDecorations() {
    val it = clearedDecorations.entries.iterator()
    while (it.hasNext()) {
        val (v, visibility) = it.next()
        if (v.visibility == View.INVISIBLE) v.visibility = visibility
        it.remove()
    }
}

private fun View.isAncestorOf(v: View): Boolean = generateSequence(v.parent) { it.parent }.any { it === this }
