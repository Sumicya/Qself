// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.graphics.Matrix
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.roundToInt

internal var nativeBarContent: ((ViewGroup) -> ViewGroup?)? = null

/** Android 的视图变换会拼接到传入矩阵；每次映射都从单位矩阵开始。 */
internal fun Matrix.between(source: View, dest: View) {
    reset()
    source.transformMatrixToGlobal(this)
    dest.transformMatrixToLocal(this)
}

/** 只在实际修改时保存，避免底栏和角标把彼此写下的 false 当成原生值。 */
internal class BarClips {
    private val changed = WeakHashMap<ViewGroup, Pair<Boolean, Boolean>>()

    fun open(group: ViewGroup) {
        if (!group.clipChildren && !group.clipToPadding) return
        changed.getOrPut(group) { group.clipChildren to group.clipToPadding }
        group.clipChildren = false
        group.clipToPadding = false
    }

    fun restore() {
        changed.forEach { (group, old) ->
            group.clipChildren = old.first
            group.clipToPadding = old.second
        }
        changed.clear()
    }
}

// View 的 attach listener 持有状态。全局索引不能经 Glass.host 反向保活整棵视图树。
private val states = WeakHashMap<ViewGroup, WeakReference<BarState>>()
internal val floated: Set<ViewGroup> get() = states.keys
internal val ViewGroup.barState get() = states[this]?.get()

private fun copyLayoutParams(lp: ViewGroup.LayoutParams): ViewGroup.LayoutParams = when (lp) {
    is FrameLayout.LayoutParams -> FrameLayout.LayoutParams(lp)
    is LinearLayout.LayoutParams -> LinearLayout.LayoutParams(lp)
    is RelativeLayout.LayoutParams -> RelativeLayout.LayoutParams(lp)
    is ViewGroup.MarginLayoutParams -> ViewGroup.MarginLayoutParams(lp)
    else -> ViewGroup.LayoutParams(lp)
}

internal class Padding(view: View) {
    private val left = view.paddingLeft
    private val top = view.paddingTop
    private val right = view.paddingRight
    private val bottom = view.paddingBottom
    fun restore(view: View) = view.setPadding(left, top, right, bottom)
}

internal enum class TabPart { TAB, ICON, LABEL, BADGE, CONTAINER }

/** 仅保存会被底栏修改的属性。快照不持有 View，角标的独立开关仍由 BadgeLayout 处理。 */
private class TabLayoutSnapshot(view: View, part: TabPart) {
    private val params = if (part == TabPart.BADGE) null else view.layoutParams?.let(::copyLayoutParams)
    private val top = if (part == TabPart.BADGE) (view.layoutParams as ViewGroup.MarginLayoutParams).topMargin else null
    private val padding = if (part == TabPart.ICON || part == TabPart.TAB) Padding(view) else null
    private val minimum = if (part == TabPart.TAB) view.minimumWidth else null
    private val gravity = if (part == TabPart.LABEL) (view as TextView).gravity else null

    fun restore(view: View) {
        params?.let { view.layoutParams = it }
        // 「未读实数」可能仍开启，只还原底栏修改的上边距，保留当前宽度。
        if (top != null) (view.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
            it.topMargin = top
            view.layoutParams = it
        }
        padding?.restore(view)
        minimum?.let { view.minimumWidth = it }
        gravity?.let { (view as TextView).gravity = it }
    }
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

internal class BarState(bar: ViewGroup) : View.OnAttachStateChangeListener {
    val params = copyLayoutParams(bar.layoutParams)
    var absorbedInset = 0
    var background = bar.background
    val glass = Glass(bar, kernelBar = true, selected = { selectedTab(bar) })
    val outline = bar.outlineProvider
    val clip = bar.clipToOutline
    val elevation = bar.elevation
    val origTranslationX = bar.translationX
    val origTabGravity = runCatching { tabLayoutGravityField?.getInt(bar) }.getOrNull()
    val origTabMinWidth = runCatching { tabLayoutMinWidthField?.getInt(bar) }.getOrNull()
    val parentClip = (bar.parent as? ViewGroup)?.clipChildren
    val ambientShadow = bar.outlineAmbientShadowColor
    val spotShadow = bar.outlineSpotShadowColor
    private val padding = Padding(bar)
    private val stripClip = (bar.getChildAt(0) as? ViewGroup)?.let { it.clipChildren to it.clipToPadding }
    private val stripPadding = bar.getChildAt(0)?.let(::Padding)
    private val layouts = WeakHashMap<View, TabLayoutSnapshot>()
    val tabCustomClips = BarClips()
    fun remember(view: View, part: TabPart = TabPart.CONTAINER) {
        layouts.getOrPut(view) { TabLayoutSnapshot(view, part) }
    }
    fun restoreContent(bar: ViewGroup) {
        padding.restore(bar)
        bar.getChildAt(0)?.let { strip ->
            stripPadding?.restore(strip)
            if (strip is ViewGroup && stripClip != null) {
                strip.clipChildren = stripClip.first
                strip.clipToPadding = stripClip.second
            }
        }
        layouts.forEach { (view, layout) -> layout.restore(view) }
        tabCustomClips.restore()
    }
    val badges = TabBadges()
    val decorations = WeakHashMap<View, Int>()
    val touch = BarTouch(bar)
    var scrollListener: ViewTreeObserver.OnScrollChangedListener? = null
    var layoutListener: ViewTreeObserver.OnGlobalLayoutListener? = null
    var drawListener: ViewTreeObserver.OnPreDrawListener? = null
    override fun onViewAttachedToWindow(view: View) = Unit
    override fun onViewDetachedFromWindow(view: View) {
        if (view is ViewGroup && view.barState === this) restoreBar(view)
    }
}
internal fun restoreBar(bar: ViewGroup) {
    val state = states.remove(bar)?.get() ?: return
    bar.removeOnAttachStateChangeListener(state)
    (bar.parent as? ViewGroup)?.let { if (barTouchHosts[it]?.get() === bar) barTouchHosts.remove(it) }
    state.touch.cancel()
    state.decorations.forEach { (view, visibility) ->
        if (view.visibility == View.INVISIBLE) view.visibility = visibility
    }
    state.decorations.clear()
    state.badges.clear()
    if (bar.viewTreeObserver.isAlive) {
        state.scrollListener?.let(bar.viewTreeObserver::removeOnScrollChangedListener)
        state.layoutListener?.let(bar.viewTreeObserver::removeOnGlobalLayoutListener)
        state.drawListener?.let(bar.viewTreeObserver::removeOnPreDrawListener)
    }
    state.glass.dispose()
    (bar.background as? Glass)?.takeUnless { it === state.glass }?.dispose()
    state.origTabGravity?.let { g -> runCatching { tabLayoutGravityField?.setInt(bar, g) } }
    state.origTabMinWidth?.let { mw -> runCatching { tabLayoutMinWidthField?.setInt(bar, mw) } }
    bar.layoutParams = copyLayoutParams(state.params)
    bar.translationX = state.origTranslationX
    bar.background = state.background; bar.outlineProvider = state.outline; bar.clipToOutline = state.clip
    state.parentClip?.let { (bar.parent as? ViewGroup)?.clipChildren = it }
    bar.outlineAmbientShadowColor = state.ambientShadow; bar.outlineSpotShadowColor = state.spotShadow
    bar.elevation = state.elevation
    state.restoreContent(bar)
}

internal fun homeBar(bar: ViewGroup) {
    if (!on("玻璃底栏")) restoreBar(bar)
    else if (bar.barState == null) {
        val state = BarState(bar)
        bar.addOnAttachStateChangeListener(state)
        states[bar] = WeakReference(state)
        try {
            float(bar, state)
        } catch (failure: Throwable) {
            restoreBar(bar)
            throw failure
        }
    }
    val state = bar.barState
    // material TabLayout：bar → SlidingTabIndicator → TabView × N
    (bar.getChildAt(0) as? ViewGroup)?.let { strip ->
        val hideChannels = on("隐藏频道动态")
        for (i in 0 until strip.childCount) {
            val tab = strip.getChildAt(i)
            hide(tab, hideChannels && texts(tab).any { "频道" in it || "动态" in it || "小世界" in it })
        }
    }
    if (state != null) settle(bar, fitTabs = true)
    if (bar.height == 0) return
    knob(bar)
    // QQ 给底栏铺的通栏模糊带、分割细线、纯色垫底：胶囊两侧会露出来，都藏。
    if (state == null) return
    val frame = generateSequence(bar.parent as? ViewGroup) { it.parent as? ViewGroup }
        .firstOrNull { it.javaClass.simpleName == "TabFrameLayout" } ?: bar.parent as? ViewGroup
    frame?.let { clear(it, bar, state) }
}

private fun float(bar: ViewGroup, state: BarState) {
    bar.outlineProvider = capsule()
    bar.clipToOutline = false // 上游按压指示器从 56dp 扩到 78dp，不能裁在 64dp 栏内。
    (bar.parent as? ViewGroup)?.clipChildren = false
    val dp = bar.dp
    (bar.parent as? ViewGroup)?.let { barTouchHosts[it] = WeakReference(bar) }
    bar.elevation = Miuix.ELEV_BAR_DP * dp
    bar.outlineAmbientShadowColor = Palette.shadow(night())
    bar.outlineSpotShadowColor = bar.outlineAmbientShadowColor
    // 胶囊只包住页签并居中，不铺成通栏。
    bar.layoutParams?.let {
        it.width = ViewGroup.LayoutParams.WRAP_CONTENT
        it.height = (Miuix.ROW_TALL_DP * dp).toInt()
        when (it) {
            is FrameLayout.LayoutParams -> it.gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
            is LinearLayout.LayoutParams -> it.gravity = Gravity.CENTER_HORIZONTAL
            is RelativeLayout.LayoutParams -> it.addRule(RelativeLayout.CENTER_HORIZONTAL)
        }
        if (it is ViewGroup.MarginLayoutParams) {
            it.bottomMargin += (Miuix.GAP_M * dp).toInt()
        }
        bar.layoutParams = it
    }
    // 两头的留白放在页签条上而不是 bar 上：material 固定模式会把页签条量成 bar 的整宽（含 padding），放 bar 上会挤歪。
    bar.setPadding(0, 0, 0, 0)
    bar.getChildAt(0)?.setPadding((Miuix.GAP_XS * dp).toInt(), (Miuix.GAP_XS * dp).toInt(), (Miuix.GAP_XS * dp).toInt(), (Miuix.GAP_XS * dp).toInt())
    (bar.getChildAt(0) as? ViewGroup)?.let { it.clipChildren = false; it.clipToPadding = false }
    bar.background = state.glass
    if (on("未读实数")) requestTabBadgeLayout(bar)
    // 内容一滚、布局一变就重画一次玻璃（底栏自己不会因为身后的东西动而重画）；选中页签换了也要重画。
    val weak = WeakReference(bar)
    with(bar.viewTreeObserver) {
        state.scrollListener = ViewTreeObserver.OnScrollChangedListener { weak.get()?.invalidate() }
            .also(::addOnScrollChangedListener)
        state.layoutListener = ViewTreeObserver.OnGlobalLayoutListener {
            weak.get()?.let { b ->
                if (b in floated) {
                    settle(b)
                    knob(b)
                    b.invalidate()
                }
            }
        }.also(::addOnGlobalLayoutListener)
        state.drawListener = ViewTreeObserver.OnPreDrawListener {
            val b = weak.get() ?: return@OnPreDrawListener true
            if (b in floated) {
                settle(b, fitTabs = true)
                // 原来这里「布局还在请求中就 return false 取消这一帧」，真机上每帧落一条
                // VRI cancelAndRedraw（predraw_sumicya.qself…）：取消一帧等于让整棵树再走一遍
                // measure/layout。settle 是幂等的，晚一帧生效看不出来，代价却整整少一次遍历。
                knob(b)
            }
            b.barState?.glass?.sync()
            true
        }.also(::addOnPreDrawListener)
    }
}

private val View.tabBadge get() = findViewById<View>(0x7f0a74a1)

/** 重新开启时数量可能没变，主动让 QQ 重新计算角标位置和触摸区域。 */
internal fun requestTabBadgeLayout(bar: ViewGroup) {
    val strip = bar.getChildAt(0) as? ViewGroup ?: return
    for (i in 0 until strip.childCount) strip.getChildAt(i).tabBadge?.requestLayout()
}

private fun fit(tab: View, strip: ViewGroup, state: BarState, w: Int) {
    val dp = tab.dp
    // 预绘制时也可能首次遇到动态插入的页签，必须在修改前取快照。
    state.remember(tab, TabPart.TAB)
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
    val badge = tab.tabBadge
    val anchor = tab.findViewById<View>(0x7f0a75e0)
    var cur = (icon ?: text ?: badge)?.parent as? ViewGroup
    while (cur != null && cur !== tab && cur !== strip) {
        val group = cur
        state.tabCustomClips.open(group)
        group.layoutParams?.let { clp ->
            state.remember(group)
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
        state.remember(anchor)
        if (alp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
            alp.height = ViewGroup.LayoutParams.MATCH_PARENT
            anchor.layoutParams = alp
        }
    }
    icon?.let { iv ->
        val ilp = iv.layoutParams
        if (ilp != null) {
            state.remember(iv, TabPart.ICON)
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
            state.remember(tv, TabPart.LABEL)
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
    // 数字角标由 QUIBadge.onLayout 在自身父坐标系定位，不在预绘制时重复平移。
    if (badge != null && badge !in state.badges) {
        val params = badge.layoutParams as? RelativeLayout.LayoutParams ?: return
        val top = (Miuix.BADGE_TOP_DP * dp).roundToInt()
        if (params.topMargin != top) {
            state.remember(badge, TabPart.BADGE)
            params.topMargin = top
            badge.layoutParams = params
        }
    }
}

/** material TabLayout 选中的那个 TabView（bar → SlidingTabIndicator → TabView × N）。 */
fun selectedTab(bar: ViewGroup): View? {
    val strip = bar.getChildAt(0) as? ViewGroup ?: return null
    for (i in 0 until strip.childCount) strip.getChildAt(i).let { if (it.isSelected && it.visibility == View.VISIBLE) return it }
    return null
}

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

private fun settle(bar: ViewGroup, fitTabs: Boolean = false) {
    val state = bar.barState ?: return
    if (bar.background !== state.glass) {
        if (bar.background !is Glass) state.background = bar.background
        bar.background = state.glass
    }
    val shadow = Palette.shadow(night())
    bar.outlineAmbientShadowColor = shadow
    bar.outlineSpotShadowColor = shadow
    val dp = bar.dp
    val pad4 = (Miuix.GAP_XS * dp).toInt()
    val strip = bar.getChildAt(0) as? ViewGroup
    var visibleTabs = 0
    val tabW = state.badges.tabWidth(dp)
    strip?.let {
        if (it.paddingLeft != pad4 || it.paddingTop != pad4 || it.paddingRight != pad4 || it.paddingBottom != pad4) {
            it.setPadding(pad4, pad4, pad4, pad4)
        }
        if (it.clipChildren || it.clipToPadding) {
            it.clipChildren = false
            it.clipToPadding = false
        }
        for (i in 0 until it.childCount) {
            val child = it.getChildAt(i)
            if (child.visibility == View.GONE) continue
            visibleTabs++
            if (fitTabs) fit(child, it, state, tabW)
        }
    }
    runCatching {
        if (tabLayoutGravityField?.getInt(bar) != 0) tabLayoutGravityField?.setInt(bar, 0)
        if (tabLayoutMinWidthField?.getInt(bar) != tabW) tabLayoutMinWidthField?.setInt(bar, tabW)
    }
    val inset = bar.paddingBottom
    val delta = if (inset > 0) inset - state.absorbedInset else 0
    if (inset > 0) state.absorbedInset = inset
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
        val base = (state.params as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0
        val minBottom = base + (Miuix.GAP_M * dp).toInt() + state.absorbedInset
        val targetBottom = (it.bottomMargin + delta).coerceAtLeast(minBottom)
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

internal fun restoreTabBadges() {
    floated.toList().forEach { bar ->
        if (bar.barState?.badges?.clear() == true) settle(bar, fitTabs = true)
    }
}

/** 底栏父容器里除内容页（ViewPager）与底栏自身之外、盖在底栏那一带的装饰：模糊层、细线、纯 View 垫底。 */
private fun clear(root: ViewGroup, bar: ViewGroup, state: BarState) {
    val top = windowY(bar) - (Miuix.BAR_CLEAR_BAND_DP * bar.dp).toInt()
    val content = nativeBarContent?.invoke(bar)
    fun go(v: View) {
        if (v === bar || v === content) return
        val name = v.javaClass.simpleName
        val strip = v.height <= bar.height * 2 && v.width > bar.width / 2
        val decorative = name.contains("Blur") || (strip && (v.javaClass == View::class.java || v.height <= 2))
        if (decorative && windowY(v) + v.height > top && !v.isAncestorOf(bar)) {
            state.decorations.putIfAbsent(v, v.visibility)
            if (v.visibility == View.VISIBLE) v.visibility = View.INVISIBLE
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) go(v.getChildAt(i))
    }
    go(root)
}

private fun View.isAncestorOf(v: View): Boolean = generateSequence(v.parent) { it.parent }.any { it === this }
