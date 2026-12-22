// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ImageView
import java.util.WeakHashMap
import java.lang.ref.WeakReference
import kotlin.math.roundToInt

/**
 * 主页顶栏：状态栏遮罩、顶栏安全区、分割线与列表裁剪。
 *
 * 为什么整块搬（判据动手前定，可复算）：这批代码共享一套「改前原值」记账表——
 * 背景、裁剪、子视图位移、图标 tint、状态栏色块 alpha、安全区三件套。入口
 * homeTopBar / homeListClip / syncStatusBarTintViews 被三层钩子与一次全树遍历驱动，
 * 还原口 resetHomeTopBars 必须把所有表一起清掉，拆开就留下「谁先还原」的跨文件边。
 * 实测边数：搬出符号被原文件引用 9 处，块内引用原文件只剩 View.dp / safeTopShiftDp /
 * safeTopWithShift 三个公开工具，没有回路。
 *
 * 边界：主页顶栏状态栏带直接用 [Glass]；聊天页安全区透明，不再有渐变绘制器。
 * AIO 顶栏的几何日志（aioLayoutSnapshot / aioGeometry）留在 Looks.kt：它记的是
 * AIO 标题栏的账，不是主页顶栏的账。
 * 失败语义：安全区换算失败时保持 QQ 原值，不把列表顶到状态栏下。
 */

// ---- 顶栏状态栏遮罩与主页顶栏安全区清理：隐藏 SystemBarTintManager 状态栏色块，移除主页顶栏不透明安全区垫底。

internal val statusTintAlphas = WeakHashMap<View, Float>()
private val homeTopBgs = WeakHashMap<ViewGroup, android.graphics.drawable.Drawable?>()
private val homeTopRecorded = WeakHashMap<ViewGroup, Boolean>()
private val homeTopClips = WeakHashMap<ViewGroup, Pair<Boolean, Boolean>>()
private val homeTopChildShifts = WeakHashMap<View, Float>()
private val homeTopIconTints = WeakHashMap<android.widget.ImageView, android.content.res.ColorStateList?>()
private val homeTopIconRecorded = WeakHashMap<android.widget.ImageView, Boolean>()
private val homeListClips = WeakHashMap<ViewGroup, Pair<Boolean, Boolean>>()
internal val homeDividers = WeakHashMap<View, Int>()

internal fun syncStatusBarTintViews(decor: ViewGroup) {
    val maxStatusH = (Miuix.STATUS_TINT_MAX_H_DP * decor.dp).roundToInt()
    val enabled = on("玻璃底栏")
    for (i in 0 until decor.childCount) {
        val ch = decor.getChildAt(i)
        val lp = ch.layoutParams as? FrameLayout.LayoutParams ?: continue
        if (ch !is ViewGroup && ch.id == View.NO_ID &&
            (lp.gravity and Gravity.VERTICAL_GRAVITY_MASK) == Gravity.TOP &&
            lp.height in 1..maxStatusH) {
            statusTintAlphas.putIfAbsent(ch, ch.alpha)
            val targetAlpha = if (enabled) 0f else (statusTintAlphas[ch] ?: 1f)
            if (ch.alpha != targetAlpha) ch.alpha = targetAlpha
        }
    }
}

private fun tintHomeIcons(v: View?, dark: Boolean) {
    if (v == null) return
    val bright = android.content.res.ColorStateList.valueOf(Palette.roles().onSurface)
    if (v is android.widget.ImageView) {
        if (homeTopIconRecorded[v] != true) {
            homeTopIconTints[v] = v.imageTintList
            homeTopIconRecorded[v] = true
        }
        val target = if (dark) bright else homeTopIconTints[v]
        if (v.imageTintList != target) v.imageTintList = target
    } else if (v is ViewGroup) {
        for (i in 0 until v.childCount) tintHomeIcons(v.getChildAt(i), dark)
    }
}

private val homeTopBlurVis = WeakHashMap<View, Int>()
private val homeTopAppliedRootBgs = WeakHashMap<ViewGroup, android.graphics.drawable.Drawable?>()
private val homeTopGlasses = WeakHashMap<View, Glass>()


/**
 * 主页（`Conversation` `r/i/e5p.xml`）顶栏安全区三件套，实测值（`1272×2800`、density `1.976`、`statusBars=[0,141,0,0]`）：
 * - `0x7f0a3245` `TitleAreaHeadLayout`（头像）`topMargin = 68px`；
 * - `0x7f0a6cfa` 顶栏容器 `b=[0,0,1272,167]`（`167 = 68 + 99`），其右侧按钮区 `0x7f0a120a` 贴底排布；
 * - `0x7f0a0e96` `ClipSkinnableRecycleView` `paddingTop = 167px`（搜索框与会话列表均在列表内）。
 *
 * 三者用的是同一个安全区高度，所以只要把头像的 `topMargin` 与顶栏容器整体上移同样的 `delta`，
 * 再把会话列表 `paddingTop` 减掉 `delta`，主页顶栏安全区就真的没了；关掉开关时原样还原。
 */
private class HomeSafeArea(head: View, container: View, list: View) {
    // rootView 是 WeakHashMap 的 key；值不能强持有其子 View，否则会经 parent 链反向保活整个窗口。
    val headRef = WeakReference(head)
    val containerRef = WeakReference(container)
    val listRef = WeakReference(list)
    var origHeadTop: Int = (head.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin ?: 0
    var origContainerTy: Float = container.translationY
    var origListPad: Int = list.paddingTop
    var appliedHeadTop: Int? = null
    var appliedContainerTy: Float? = null
    var appliedListPad: Int? = null
}

private val homeSafeAreas = WeakHashMap<View, HomeSafeArea>()

private fun homeSafeArea(bar: ViewGroup): Boolean {
    // 同一窗口会命中多个顶栏子 View；三件套必须只保存一份原始值，不能按每个命中 view 重复记账。
    val rootView = bar.rootView
    var state = homeSafeAreas[rootView]
    if (state != null) {
        val oldHead = state.headRef.get()
        val oldContainer = state.containerRef.get()
        val oldList = state.listRef.get()
        if (oldHead == null || oldContainer == null || oldList == null ||
            oldHead.rootView !== rootView || oldContainer.rootView !== rootView || oldList.rootView !== rootView) {
            homeSafeAreas.remove(rootView)
            state = null
        }
    }
    if (state == null) {
        val root = rootView as? ViewGroup
        val head = bar.takeIf { it.id == 0x7f0a3245 } ?: root?.findViewById(0x7f0a3245)
        val container = root?.findViewById<View>(0x7f0a6cfa)
        val list = root?.findViewById<View>(0x7f0a0e96)
        // 首次扫描可能早于 QQ 的首次 layout；三者完成布局后再记账。paddingTop=0 也是有效原值。
        val ready = head?.isLaidOut == true && container?.isLaidOut == true &&
            list?.isLaidOut == true && list.height > 0
        val made = if (ready && head != null && container != null && list != null) HomeSafeArea(head, container, list) else null
        if (made != null) homeSafeAreas[rootView] = made
        state = made
    }
    if (state == null) return false
    val head = state.headRef.get() ?: return false
    val container = state.containerRef.get() ?: return false
    val list = state.listRef.get() ?: return false
    val lp = head.layoutParams as? ViewGroup.MarginLayoutParams
    // QQ 重绑/换布局后可能重新写入原始值；用上次实际应用值识别外部改动，再更新原值快照。
    if (lp != null && state.appliedHeadTop != null && lp.topMargin != state.appliedHeadTop) state.origHeadTop = lp.topMargin
    if (state.appliedContainerTy != null && container.translationY != state.appliedContainerTy) state.origContainerTy = container.translationY
    if (state.appliedListPad != null && list.paddingTop != state.appliedListPad) state.origListPad = list.paddingTop
    // 列表 paddingTop 才是整块共享的安全区高度；头像 topMargin 只是其中一段。
    // 主页保留 QQ 的完整安全区，不再把列表顶部预留压到状态栏下沿。
    val delta = 0
    val targetHeadTop = (state.origHeadTop - delta).coerceAtLeast(0)
    if (lp != null) {
        if (lp.topMargin != targetHeadTop) {
            lp.topMargin = targetHeadTop
            head.layoutParams = lp
            recordQselfEvent("homeSafeArea 共享顶部预留 ${state.origListPad}px，头像 margin ${state.origHeadTop}px -> ${targetHeadTop}px（delta=$delta，状态栏/挖孔=${topInsetPx()}px，下移=${safeTopShiftDp()}dp）")
        }
        state.appliedHeadTop = targetHeadTop
    }
    val ty = state.origContainerTy - delta
    if (container.translationY != ty) container.translationY = ty
    state.appliedContainerTy = ty
    val pad = (state.origListPad - delta).coerceAtLeast(0)
    if (list.paddingTop != pad) list.setPadding(list.paddingLeft, pad, list.paddingRight, list.paddingBottom)
    state.appliedListPad = pad
    return true
}

private val homeSafeAreaRetries = WeakHashMap<View, ViewTreeObserver.OnPreDrawListener>()

/** 首次顶栏钩子可能早于 QQ 首次 layout；用弱引用 pre-draw 重试，拿到完整原值后立即卸载。 */
private fun retryHomeSafeArea(bar: ViewGroup) {
    val root = bar.rootView
    if (homeSafeAreaRetries.containsKey(root)) return
    val rootRef = WeakReference(root)
    val barRef = WeakReference(bar)
    lateinit var listener: ViewTreeObserver.OnPreDrawListener
    listener = ViewTreeObserver.OnPreDrawListener {
        val currentRoot = rootRef.get()
        val currentBar = barRef.get()
        if (currentRoot == null || currentBar == null || currentBar.rootView !== currentRoot || homeSafeArea(currentBar)) {
            currentRoot?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(listener)
            if (currentRoot != null) homeSafeAreaRetries.remove(currentRoot)
        }
        true
    }
    root.viewTreeObserver.addOnPreDrawListener(listener)
    homeSafeAreaRetries[root] = listener
}

internal fun homeTopBar(bar: ViewGroup) {
    if (!homeSafeArea(bar) && (bar.id == 0x7f0a6cfa || bar.id == 0x7f0a3245 ||
            (bar.rootView as? ViewGroup)?.findViewById<View>(0x7f0a6cfa) != null)) retryHomeSafeArea(bar)
    if (homeTopRecorded[bar] != true) {
        homeTopBgs[bar] = bar.background
        homeTopClips[bar] = bar.clipChildren to bar.clipToPadding
        homeTopRecorded[bar] = true
    }
    val scope = (bar.parent as? ViewGroup) ?: bar
    if (!on("玻璃底栏")) {
        homeTopGlasses.remove(bar)?.let { glass ->
            glass.dispose()
            if (bar.background === glass) bar.background = homeTopBgs[bar]
        }
        if (bar.id != 0x7f0a3245 && bar.background == null && homeTopBgs[bar] != null) bar.background = homeTopBgs[bar]
        homeTopClips[bar]?.let { bar.clipChildren = it.first; bar.clipToPadding = it.second }
        bar.findViewById<View>(0x7f0a0951)?.let { blur ->
            homeTopBlurVis.remove(blur)?.let { blur.visibility = it }
        }
        scope.findViewById<View>(0x7f0a6596)?.let { div ->
            homeDividers.remove(div)?.let { div.visibility = it }
        }
        (bar.parent as? ViewGroup)?.takeIf { it.id == 0x7f0a1142 }?.let { root ->
            if (root.background === homeTopAppliedRootBgs[root]) {
                root.background = homeTopBgs[root]
                homeTopAppliedRootBgs.remove(root)
            }
        }
        for (id in intArrayOf(0x7f0a3245, 0x7f0a3d3f, 0x7f0a120a, 0x7f0a2ef9, 0x7f0a2ed1, 0x7f0a6bb6, 0x7f0a6bb7)) {
            scope.findViewById<View>(id)?.let { ch ->
                homeTopChildShifts[ch]?.let { ch.translationY = it }
            }
        }
        for ((iv, _) in homeTopIconRecorded) iv.imageTintList = homeTopIconTints[iv]
        return
    }
    // 0x7f0a6cfa 是整条 0..194 的顶栏容器（原本透明、在列表之后绘制）：安全区渐变就挂在它自己的背景上。
    if (bar.id == 0x7f0a6cfa) {
        val glass = homeTopGlasses.getOrPut(bar) { Glass(bar, 0f, kernelSurface = true) }
        if (bar.background !== glass) {
            homeTopBgs.putIfAbsent(bar, bar.background)
            bar.background = glass
        }
    } else if (bar.id != 0x7f0a3245 && bar.background != null) bar.background = null
    bar.clipChildren = false; bar.clipToPadding = false
    bar.findViewById<View>(0x7f0a0951)?.let { blur ->
        homeTopBlurVis.putIfAbsent(blur, blur.visibility)
        if (blur.visibility != View.GONE) blur.visibility = View.GONE
    }
    scope.findViewById<View>(0x7f0a6596)?.let { div ->
        homeDividers.putIfAbsent(div, div.visibility)
        if (div.visibility != View.GONE) div.visibility = View.GONE
    }
    // Contacts 顶栏（r/i/e51.xml：0x7f0a1142 Vertical LinearLayout -> 0x7f0a6588 immersive_title_container_layout）
    // 为 Y 轴串联结构，清空 0x7f0a6588 背景后需把根容器 0x7f0a1142 背景同步为 0x7f0a1143 或列表表面色，避免露出顶部黑底。
    (bar.parent as? ViewGroup)?.takeIf { it.id == 0x7f0a1142 }?.let { root ->
        if (homeTopRecorded[root] != true) {
            homeTopBgs[root] = root.background
            homeTopClips[root] = root.clipChildren to root.clipToPadding
            homeTopRecorded[root] = true
        }
        val bgIv = root.findViewById<android.widget.ImageView>(0x7f0a1143)
        val fill = bgIv?.drawable?.constantState?.newDrawable(root.resources)?.mutate()
            ?: android.graphics.drawable.ColorDrawable(Palette.roles().surface)
        if (root.background !== homeTopAppliedRootBgs[root]) {
            homeTopAppliedRootBgs[root] = fill
            root.background = fill
        }
    }
    // 主页顶栏（Conversation r/i/e5p.xml / Contacts / Leba）：安全区由 homeSafeArea 按「顶栏安全区」滑条整体去掉，
    // 未命中 homeSafeArea 三件套的页面（Contacts / Leba）仍按旧的 4dp 微调，并对夜间模式图标统一提亮。
    val shiftY = if (homeSafeAreas.containsKey(bar.rootView)) 0f else -Miuix.GAP_XS * bar.dp
    val dark = night()
    for (id in intArrayOf(0x7f0a3245, 0x7f0a3d3f, 0x7f0a120a, 0x7f0a2ef9, 0x7f0a2ed1, 0x7f0a6bb6, 0x7f0a6bb7)) {
        scope.findViewById<View>(id)?.let { ch ->
            if (id != 0x7f0a3245) {
                val origY = homeTopChildShifts.getOrPut(ch) { ch.translationY }
                val targetY = origY + shiftY
                if (ch.translationY != targetY) ch.translationY = targetY
            }
            if (id == 0x7f0a120a || id == 0x7f0a2ed1 || id == 0x7f0a6bb7) tintHomeIcons(ch, dark)
        }
    }
    scope.findViewById<View>(0x7f0a1209)?.let { tintHomeIcons(it, dark) }
    captureViewRootSnapshot(bar, "HomeTopBar:0x${Integer.toHexString(bar.id)}")
}

internal fun homeListClip(group: ViewGroup) {
    homeListClips.putIfAbsent(group, group.clipChildren to group.clipToPadding)
    if (on("玻璃底栏")) {
        if (group.clipChildren) group.clipChildren = false
        if (group.clipToPadding) group.clipToPadding = false
    } else {
        homeListClips[group]?.let {
            group.clipChildren = it.first
            group.clipToPadding = it.second
        }
    }
}

internal fun refreshHomeTopBars() {
    homeTopRecorded.keys.toList().forEach { homeTopBar(it) }
    homeListClips.keys.toList().forEach { homeListClip(it) }
    homeDividers.entries.toList().forEach { (div, vis) ->
        div.visibility = if (on("玻璃底栏")) View.GONE else vis
    }
    statusTintAlphas.keys.toList().forEach { ch ->
        (ch.parent as? ViewGroup)?.let(::syncStatusBarTintViews)
    }
}

internal fun resetHomeTopBars() {
    homeSafeAreaRetries.entries.toList().forEach { (root, listener) ->
        root.viewTreeObserver.takeIf { it.isAlive }?.removeOnPreDrawListener(listener)
    }
    homeSafeAreaRetries.clear()
    homeTopRecorded.keys.toList().forEach { bar ->
        bar.background = homeTopBgs[bar]
        homeTopClips[bar]?.let { bar.clipChildren = it.first; bar.clipToPadding = it.second }
    }
    homeTopBlurVis.forEach { (blur, vis) -> blur.visibility = vis }
    homeDividers.forEach { (div, vis) -> div.visibility = vis }
    homeTopChildShifts.forEach { (ch, origY) -> ch.translationY = origY }
    for ((iv, _) in homeTopIconRecorded) iv.imageTintList = homeTopIconTints[iv]
    homeListClips.forEach { (g, old) -> g.clipChildren = old.first; g.clipToPadding = old.second }
    statusTintAlphas.forEach { (ch, origA) -> ch.alpha = origA }
    homeSafeAreas.values.toList().forEach { st ->
        st.headRef.get()?.let { head ->
            (head.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                if (lp.topMargin != st.origHeadTop) { lp.topMargin = st.origHeadTop; head.layoutParams = lp }
            }
        }
        st.containerRef.get()?.let { container ->
            if (container.translationY != st.origContainerTy) container.translationY = st.origContainerTy
        }
        st.listRef.get()?.let { list ->
            if (list.paddingTop != st.origListPad) {
                list.setPadding(list.paddingLeft, st.origListPad, list.paddingRight, list.paddingBottom)
            }
        }
    }
    homeSafeAreas.clear()
    homeTopGlasses.values.forEach { it.dispose() }
    homeTopGlasses.clear()
    homeTopBgs.clear(); homeTopRecorded.clear(); homeTopClips.clear()
    homeTopBlurVis.clear(); homeDividers.clear(); homeTopAppliedRootBgs.clear()
    homeTopChildShifts.clear(); homeTopIconTints.clear(); homeTopIconRecorded.clear()
    homeListClips.clear(); statusTintAlphas.clear()
}
