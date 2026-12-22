// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.LinearLayout
import android.widget.TextView
import java.util.WeakHashMap
import kotlin.math.roundToInt

/**
 * 二级页顶栏（QUISecNavBar）与搜索栏（QUISearchBar）的状态机。
 *
 * 为什么整块搬：这两块原来和底栏、角标、抽屉、页面转场挤在同一个 3000 行文件里，
 * 一个改动要在五个不相干的块之间来回找。它们服务同一件事——把 QQ 自绘的二级页标题
 * 和搜索框换成玻璃胶囊、并原样还原——按问题边界整族搬出，而不是按行数切开。
 *
 * 判据（动手前定的，可复算）：状态类与它的入口/刷新/复位函数是一个整体，注册与注销
 * 必须一一对应。SecNavBarState 三次注册（preDraw、layoutChange、pills 的 WeakHashMap）
 * 在 dispose 里三次注销；SearchBarState 只记原始值、不留监听，restore 逐项写回。
 * 拆开搬会留下「注册在这里、注销在那里」的跨文件边，所以整块切。
 *
 * 依赖方向单向：这里读 Looks.kt 的开关（on）、夜间判断（night）、胶囊 provider（capsule）
 * 与标题栏几何（nagramHeaderLayout），Looks.kt 只通过顶层函数 secNavBar/searchBar 及
 * refresh/reset 驱动这里，没有反向依赖。
 * 失败语义：装不上时二级页顶栏保持原样；已装的监听在还原时三处全撤。
 * 边数：两个类（顶栏、搜索栏）各一个安装入口，还原口各一个，无共享可变表。
 */

// ---- 二级页顶栏（QUISecNavBar：聊天设置、聊天记录、转发、通用设置）与搜索栏（QUISearchBar）：延续玻璃胶囊与夜间提亮。

internal class SecNavBarState(val nav: ViewGroup) : ViewTreeObserver.OnPreDrawListener, View.OnLayoutChangeListener {
    private val getBlur = runCatching { nav.javaClass.getDeclaredMethod("k").apply { isAccessible = true } }.getOrNull()
    private val getBorder = runCatching { nav.javaClass.getDeclaredMethod("l").apply { isAccessible = true } }.getOrNull()
    private val getCenter = runCatching { nav.javaClass.getDeclaredMethod("n").apply { isAccessible = true } }.getOrNull()
    private val getLeftIcon = runCatching { nav.javaClass.getDeclaredMethod("p").apply { isAccessible = true } }.getOrNull()
    private val getLeftText = runCatching { nav.javaClass.getDeclaredMethod("s").apply { isAccessible = true } }.getOrNull()
    private val getRightLayout = runCatching { nav.javaClass.getDeclaredMethod("t").apply { isAccessible = true } }.getOrNull()
    private val getRightText = runCatching { nav.javaClass.getDeclaredMethod("w").apply { isAccessible = true } }.getOrNull()
    private val getRoot = runCatching { nav.javaClass.getDeclaredMethod("x").apply { isAccessible = true } }.getOrNull()
    private val getTitleBg = runCatching { nav.javaClass.getDeclaredMethod("y").apply { isAccessible = true } }.getOrNull()
    private val getTitleRoot = runCatching { nav.javaClass.getDeclaredMethod("z").apply { isAccessible = true } }.getOrNull()
    val titleRoot: ViewGroup = (runCatching { getTitleRoot?.invoke(nav) as? ViewGroup }.getOrNull()) ?: nav
    private val rootView: ViewGroup? = (runCatching { getRoot?.invoke(nav) as? ViewGroup }.getOrNull())
        ?: (titleRoot.parent as? ViewGroup)?.takeIf { it !== nav }
    private val origNavBg = nav.background
    private val origParentBg = (nav.parent as? View)?.background
    private var appliedParentBg: android.graphics.drawable.Drawable? = null
    private val origTitleRootBg = titleRoot.background
    private var origNavPad = intArrayOf(nav.paddingLeft, nav.paddingTop, nav.paddingRight, nav.paddingBottom)
    private var lastAppliedNavTop = -1
    private var origRootPad = rootView?.let { intArrayOf(it.paddingLeft, it.paddingTop, it.paddingRight, it.paddingBottom) }
    private var lastAppliedRootTop = -1
    private var origTitleRootPad = intArrayOf(titleRoot.paddingLeft, titleRoot.paddingTop, titleRoot.paddingRight, titleRoot.paddingBottom)
    private var lastAppliedTitleRootTop = -1
    private val origTitleRootHeight = titleRoot.layoutParams?.height
    private val origNavClip = nav.clipChildren to nav.clipToPadding
    private val origRootClip = rootView?.let { it.clipChildren to it.clipToPadding }
    private val origTitleRootClip = titleRoot.clipChildren to titleRoot.clipToPadding
    private val titleBgView = runCatching { getTitleBg?.invoke(nav) as? View }.getOrNull()
    private val blurView = runCatching { getBlur?.invoke(nav) as? View }.getOrNull()
    private val borderView = runCatching { getBorder?.invoke(nav) as? View }.getOrNull()
    private val origTitleBgVis = titleBgView?.visibility
    private val origBlurVis = blurView?.visibility
    private val origBorderVis = borderView?.visibility
    private val savedIconTints = WeakHashMap<android.widget.ImageView, android.content.res.ColorStateList?>()
    private val recordedIconTints = WeakHashMap<android.widget.ImageView, Boolean>()
    private val savedIconBgs = WeakHashMap<View, android.graphics.drawable.Drawable?>()
    private val recordedIconBgs = WeakHashMap<View, Boolean>()
    private val savedTextColors = WeakHashMap<TextView, Int>()
    val pills = HeaderPillsDrawable(titleRoot)
    var lastGeom: NagramHeaderLayout? = null
    private var activeTarget: View? = null
    init {
        titleRoot.viewTreeObserver.addOnPreDrawListener(this)
        titleRoot.addOnLayoutChangeListener(this)
    }
    private fun tintTree(v: View?, dark: Boolean) {
        if (v == null) return
        val bright = android.content.res.ColorStateList.valueOf(Palette.roles().onSurface)
        if (v is android.widget.ImageView) {
            if (recordedIconTints[v] != true) {
                savedIconTints[v] = v.imageTintList
                recordedIconTints[v] = true
            }
            if (recordedIconBgs[v] != true) {
                savedIconBgs[v] = v.background
                recordedIconBgs[v] = true
            }
            if (v.background != null) v.background = null
            if (dark) {
                if (v.imageTintList != bright) v.imageTintList = bright
            } else {
                val orig = savedIconTints[v]
                if (v.imageTintList != orig) v.imageTintList = orig
            }
        } else if (v is TextView) {
            if (!savedTextColors.containsKey(v)) savedTextColors[v] = v.currentTextColor
            if (dark) v.setTextColor(Palette.roles().onSurface) else savedTextColors[v]?.let(v::setTextColor)
        } else if (v is ViewGroup) {
            for (i in 0 until v.childCount) tintTree(v.getChildAt(i), dark)
        }
    }
    private fun updateGeometry() {
        val w = titleRoot.width; val h = titleRoot.height
        if (w <= 0 || h <= 0) return
        val dp = titleRoot.dp
        val leftIcon = runCatching { getLeftIcon?.invoke(nav) as? View }.getOrNull()?.takeIf { it.visibility == View.VISIBLE }
        val leftText = runCatching { getLeftText?.invoke(nav) as? View }.getOrNull()?.takeIf { it.visibility == View.VISIBLE }
        val centerTv = runCatching { getCenter?.invoke(nav) as? TextView }.getOrNull()
        val titleW = (centerTv?.paint?.measureText(centerTv.text?.toString().orEmpty())?.toInt())
            ?: (centerTv?.measuredWidth ?: (Miuix.NAV_CENTER_W_DP * dp).roundToInt())
        val rightLayout = runCatching { getRightLayout?.invoke(nav) as? ViewGroup }.getOrNull()
        val rightTv = runCatching { getRightText?.invoke(nav) as? TextView }.getOrNull()
        val rightCount = (if (rightLayout != null && rightLayout.visibility == View.VISIBLE) {
            (0 until rightLayout.childCount).count { rightLayout.getChildAt(it).visibility == View.VISIBLE }
        } else 0) + (if (rightTv != null && rightTv.visibility == View.VISIBLE && !rightTv.text.isNullOrEmpty()) 1 else 0)
        val geom = nagramHeaderLayout(w, h, dp, 0, rightCount, titleW, 0, hasAvatar = false)
        lastGeom = geom
        pills.update(geom)
        // 同步重定位 QUISecNavBar 内部左返回按钮、居中标题与右侧按钮到三段玻璃胶囊中心，消除自绘胶囊与原生按钮位置错位。
        (leftIcon ?: leftText)?.let { lb ->
            val lw = lb.measuredWidth.takeIf { it > 0 } ?: lb.width.takeIf { it > 0 } ?: (Miuix.GAP_XXL * dp).roundToInt()
            val lh = lb.measuredHeight.takeIf { it > 0 } ?: lb.height.takeIf { it > 0 } ?: (Miuix.GAP_XXL * dp).roundToInt()
            val lx = geom.leftPill.centerX() - lw / 2
            val ly = geom.leftPill.centerY() - lh / 2
            lb.layout(lx, ly, lx + lw, ly + lh)
        }
        centerTv?.takeIf { it.visibility == View.VISIBLE }?.let { tv ->
            val cw = (geom.textRight - geom.textLeft).coerceAtLeast(0)
            val ch = tv.measuredHeight.takeIf { it > 0 } ?: tv.height.takeIf { it > 0 } ?: (Miuix.GAP_XXL * dp).roundToInt()
            val cy = geom.centerPill.centerY() - ch / 2
            tv.gravity = Gravity.CENTER
            tv.measure(
                View.MeasureSpec.makeMeasureSpec(cw, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(ch, View.MeasureSpec.EXACTLY),
            )
            tv.layout(geom.textLeft, cy, geom.textLeft + cw, cy + ch)
        }
        if (!geom.rightPill.isEmpty()) {
            val rv = rightLayout?.takeIf { it.visibility == View.VISIBLE && it.width > 0 }
                ?: rightTv?.takeIf { it.visibility == View.VISIBLE && !it.text.isNullOrEmpty() }
            rv?.let {
                val rw = it.measuredWidth.takeIf { v -> v > 0 } ?: it.width.takeIf { v -> v > 0 } ?: geom.rightPill.width()
                val rh = it.measuredHeight.takeIf { v -> v > 0 } ?: it.height.takeIf { v -> v > 0 } ?: (Miuix.GAP_XXL * dp).roundToInt()
                val rx = geom.rightPill.centerX() - rw / 2
                val ry = geom.rightPill.centerY() - rh / 2
                it.layout(rx, ry, rx + rw, ry + rh)
            }
        }
    }
    private var downX = 0f
    private var downY = 0f
    fun dispatchPillTouch(event: MotionEvent): Boolean {
        val geom = lastGeom ?: return false
        pills.onTouch(event, geom)
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            activeTarget = null
            downX = event.x; downY = event.y
            val x = event.x.toInt(); val y = event.y.toInt()
            activeTarget = when {
                !geom.leftPill.isEmpty() && x in geom.leftPill.left..geom.leftPill.right && y in geom.leftPill.top..geom.leftPill.bottom -> {
                    (runCatching { getLeftIcon?.invoke(nav) as? View }.getOrNull())?.takeIf { it.visibility == View.VISIBLE }
                        ?: (runCatching { getLeftText?.invoke(nav) as? View }.getOrNull())?.takeIf { it.visibility == View.VISIBLE }
                }
                !geom.rightPill.isEmpty() && x in geom.rightPill.left..geom.rightPill.right && y in geom.rightPill.top..geom.rightPill.bottom -> {
                    val rl = (runCatching { getRightLayout?.invoke(nav) as? ViewGroup }.getOrNull())?.takeIf { it.visibility == View.VISIBLE }
                    val rt = (runCatching { getRightText?.invoke(nav) as? View }.getOrNull())?.takeIf { it.visibility == View.VISIBLE }
                    if (rl != null && rl.childCount > 0) {
                        val visibleChildren = (0 until rl.childCount).map(rl::getChildAt).filter { it.visibility == View.VISIBLE }
                        if (visibleChildren.size == 1) visibleChildren[0]
                        else if (visibleChildren.isNotEmpty()) {
                            val slotW = (geom.rightPill.width().toFloat() / visibleChildren.size).coerceAtLeast(1f)
                            val idx = ((x - geom.rightPill.left) / slotW).toInt().coerceIn(0, visibleChildren.lastIndex)
                            visibleChildren[idx]
                        } else rl
                    } else rt ?: rl
                }
                else -> null
            }
        }
        val target = activeTarget ?: return false
        val copy = MotionEvent.obtain(event)
        copy.setLocation(target.width / 2f, target.height / 2f)
        val handled = try { target.dispatchTouchEvent(copy) } finally { copy.recycle() }
        if (action == MotionEvent.ACTION_UP) {
            val slop = android.view.ViewConfiguration.get(nav.context).scaledTouchSlop
            if (!handled && kotlin.math.abs(event.x - downX) <= slop && kotlin.math.abs(event.y - downY) <= slop) {
                target.performClick()
            }
            activeTarget = null
        } else if (action == MotionEvent.ACTION_CANCEL) {
            activeTarget = null
        }
        return true
    }
    fun applyStyle() {
        if (!on("玻璃底栏")) { restore(); return }
        nav.background = null
        nav.clipChildren = false; nav.clipToPadding = false
        rootView?.let { it.clipChildren = false; it.clipToPadding = false }
        titleRoot.clipChildren = false; titleRoot.clipToPadding = false
        (nav.parent as? ViewGroup)?.let { parentView ->
            parentView.clipChildren = false; parentView.clipToPadding = false
            if (parentView is LinearLayout && parentView.orientation == LinearLayout.VERTICAL) {
                // Y 轴串联布局（如 r/i/fte.xml 0x7f0a5ef0）中，父容器背景常被设为 #000000（0x7f083633），
                // 清空 nav.background 后顶部会露出纯黑断层；优先用 nav 原始表面背景（0x7f083688 #1b1c1e）或兄弟列表背景统一铺满。
                val navSurface = origNavBg?.constantState?.newDrawable(nav.resources)?.mutate()
                val siblingBg = (0 until parentView.childCount).map(parentView::getChildAt)
                    .firstOrNull { it !== nav && it.background != null }
                    ?.background?.constantState?.newDrawable(nav.resources)?.mutate()
                val fill = navSurface ?: siblingBg
                    ?: android.graphics.drawable.ColorDrawable(Palette.roles().surface)
                if (parentView.background !== appliedParentBg) {
                    appliedParentBg = fill
                    parentView.background = fill
                }
            } else {
                parentView.background = null
            }
        }
        if (titleRoot.background !== pills) titleRoot.background = pills
        titleRoot.layoutParams?.let { lp ->
            val targetH = (Miuix.NAV_TITLE_H_DP * nav.dp).roundToInt()
            if (lp.height in 1 until targetH) {
                lp.height = targetH
                titleRoot.layoutParams = lp
            }
        }
        rootView?.let { rv ->
            if (rv.paddingTop != lastAppliedRootTop && rv.paddingTop > 0) {
                origRootPad = intArrayOf(rv.paddingLeft, rv.paddingTop, rv.paddingRight, rv.paddingBottom)
            }
            val orig = origRootPad
            if (orig != null && orig[1] > 0) {
                val reduced = safeTopWithShift(orig[1], nav.dp)
                lastAppliedRootTop = reduced
                if (rv.paddingTop != reduced || rv.paddingBottom != 0) {
                    rv.setPadding(orig[0], reduced, orig[2], 0)
                }
            }
        }
        if (rootView === nav && origRootPad != null) {
            // 反射拿到的 root 可能就是 nav 本身，不能把刚压过的 padding 再当成原值。
            origNavPad = origRootPad!!
            lastAppliedNavTop = lastAppliedRootTop
        } else {
            if (lastAppliedNavTop < 0 || (nav.paddingTop != lastAppliedNavTop && nav.paddingTop > 0)) {
                origNavPad = intArrayOf(nav.paddingLeft, nav.paddingTop, nav.paddingRight, nav.paddingBottom)
            }
            if (origNavPad[1] > 0) {
                val reduced = safeTopWithShift(origNavPad[1], nav.dp)
                if (nav.paddingTop != reduced || nav.paddingBottom != 0) nav.setPadding(origNavPad[0], reduced, origNavPad[2], 0)
                lastAppliedNavTop = reduced
            } else lastAppliedNavTop = nav.paddingTop
        }
        if (titleRoot === nav) {
            origTitleRootPad = origNavPad.copyOf()
            lastAppliedTitleRootTop = lastAppliedNavTop
        } else if (rootView === titleRoot && origRootPad != null) {
            origTitleRootPad = origRootPad!!
            lastAppliedTitleRootTop = lastAppliedRootTop
        } else {
            if (lastAppliedTitleRootTop < 0 || (titleRoot.paddingTop != lastAppliedTitleRootTop && titleRoot.paddingTop > 0)) {
                origTitleRootPad = intArrayOf(titleRoot.paddingLeft, titleRoot.paddingTop, titleRoot.paddingRight, titleRoot.paddingBottom)
            }
            if (origTitleRootPad[1] > 0) {
                val reduced = safeTopWithShift(origTitleRootPad[1], titleRoot.dp)
                if (titleRoot.paddingTop != reduced || titleRoot.paddingBottom != 0) titleRoot.setPadding(origTitleRootPad[0], reduced, origTitleRootPad[2], 0)
                lastAppliedTitleRootTop = reduced
            } else lastAppliedTitleRootTop = titleRoot.paddingTop
        }
        titleBgView?.visibility = View.GONE
        blurView?.visibility = View.GONE
        borderView?.visibility = View.GONE
        val dark = night()
        tintTree(titleRoot, dark)
        updateGeometry()
        pills.sync()
    }
    fun restore() {
        activeTarget = null
        lastGeom = null
        lastAppliedRootTop = -1
        lastAppliedNavTop = -1
        lastAppliedTitleRootTop = -1
        nav.background = origNavBg
        nav.clipChildren = origNavClip.first; nav.clipToPadding = origNavClip.second
        rootView?.let { rv ->
            origRootClip?.let { rv.clipChildren = it.first; rv.clipToPadding = it.second }
            origRootPad?.let { rv.setPadding(it[0], it[1], it[2], it[3]) }
        }
        titleRoot.clipChildren = origTitleRootClip.first; titleRoot.clipToPadding = origTitleRootClip.second
        (nav.parent as? View)?.let { parentView ->
            if (parentView.background === appliedParentBg || origParentBg != null) {
                parentView.background = origParentBg
            }
            appliedParentBg = null
        }
        nav.setPadding(origNavPad[0], origNavPad[1], origNavPad[2], origNavPad[3])
        if (titleRoot.background === pills) titleRoot.background = origTitleRootBg
        titleRoot.setPadding(origTitleRootPad[0], origTitleRootPad[1], origTitleRootPad[2], origTitleRootPad[3])
        if (origTitleRootHeight != null && titleRoot.layoutParams != null && titleRoot.layoutParams.height != origTitleRootHeight) {
            titleRoot.layoutParams.height = origTitleRootHeight
            titleRoot.layoutParams = titleRoot.layoutParams
        }
        if (titleBgView != null && origTitleBgVis != null) titleBgView.visibility = origTitleBgVis
        if (blurView != null && origBlurVis != null) blurView.visibility = origBlurVis
        if (borderView != null && origBorderVis != null) borderView.visibility = origBorderVis
        for ((iv, _) in recordedIconTints) iv.imageTintList = savedIconTints[iv]
        savedIconTints.clear(); recordedIconTints.clear()
        for ((v, _) in recordedIconBgs) v.background = savedIconBgs[v]
        savedIconBgs.clear(); recordedIconBgs.clear()
        for ((tv, col) in savedTextColors) tv.setTextColor(col)
        savedTextColors.clear()
        titleRoot.invalidate()
    }
    override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
        if (on("玻璃底栏")) updateGeometry()
    }
    override fun onPreDraw(): Boolean {
        if (on("玻璃底栏")) {
            val rv = rootView
            if ((rv != null && ((lastAppliedRootTop >= 0 && rv.paddingTop != lastAppliedRootTop) ||
                    (lastAppliedRootTop < 0 && rv.paddingTop > 0))) ||
                (lastAppliedNavTop >= 0 && nav.paddingTop != lastAppliedNavTop) ||
                (lastAppliedTitleRootTop >= 0 && titleRoot.paddingTop != lastAppliedTitleRootTop) ||
                titleBgView?.visibility == View.VISIBLE || blurView?.visibility == View.VISIBLE) {
                applyStyle()
            } else {
                pills.sync()
            }
        }
        return true
    }
    fun dispose() {
        if (titleRoot.viewTreeObserver.isAlive) titleRoot.viewTreeObserver.removeOnPreDrawListener(this)
        titleRoot.removeOnLayoutChangeListener(this)
        restore()
        pills.dispose()
    }
}

internal val secNavBars = WeakHashMap<ViewGroup, SecNavBarState>()

internal fun secNavBar(nav: ViewGroup) {
    val state = secNavBars.getOrPut(nav) {
        SecNavBarState(nav).also { secNavBars[it.titleRoot] = it }
    }
    state.applyStyle()
    captureViewRootSnapshot(nav, "QUISecNavBar:${nav.context.javaClass.simpleName}")
}

internal fun refreshSecNavBars() {
    secNavBars.values.distinct().forEach { it.applyStyle() }
}

internal fun resetSecNavBars() {
    secNavBars.values.distinct().forEach { it.dispose() }
    secNavBars.clear()
}

internal class SearchBarState(val bar: ViewGroup) {
    private val getInputBg = runCatching { bar.javaClass.getDeclaredMethod("getInputBg").apply { isAccessible = true } }.getOrNull()
    private val inputBg = runCatching { getInputBg?.invoke(bar) as? View }.getOrNull()
    private val origBarBg = bar.background
    private val origInputBg = inputBg?.background
    private val origInputOutline = inputBg?.outlineProvider
    private val origInputClip = inputBg?.clipToOutline ?: false
    private val shape = capsule()
    private val glass = inputBg?.let { Glass(it, Float.MAX_VALUE, kernelSurface = true) }
    private val savedIconTints = WeakHashMap<android.widget.ImageView, android.content.res.ColorStateList?>()
    private val recordedIconTints = WeakHashMap<android.widget.ImageView, Boolean>()
    private val savedTextColors = WeakHashMap<TextView, Int>()
    private fun tintTree(v: View?, dark: Boolean) {
        if (v == null) return
        val bright = android.content.res.ColorStateList.valueOf(Palette.roles().onSurface)
        if (v is android.widget.ImageView) {
            if (recordedIconTints[v] != true) {
                savedIconTints[v] = v.imageTintList
                recordedIconTints[v] = true
            }
            if (dark) {
                if (v.imageTintList != bright) v.imageTintList = bright
            } else {
                val orig = savedIconTints[v]
                if (v.imageTintList != orig) v.imageTintList = orig
            }
        } else if (v is TextView) {
            if (!savedTextColors.containsKey(v)) savedTextColors[v] = v.currentTextColor
            if (dark) v.setTextColor(Palette.roles().onSurface) else savedTextColors[v]?.let(v::setTextColor)
        } else if (v is ViewGroup) {
            for (i in 0 until v.childCount) tintTree(v.getChildAt(i), dark)
        }
    }
    fun applyStyle() {
        if (!on("玻璃底栏") && !on("输入栏药丸")) { restore(); return }
        bar.background = null
        inputBg?.let {
            if (it.background !== glass) it.background = glass
            if (it.outlineProvider !== shape) it.outlineProvider = shape
            if (!it.clipToOutline) it.clipToOutline = true
        }
        tintTree(bar, night())
    }
    fun restore() {
        bar.background = origBarBg
        inputBg?.let {
            it.background = origInputBg
            it.outlineProvider = origInputOutline
            it.clipToOutline = origInputClip
        }
        glass?.dispose()
        for ((iv, _) in recordedIconTints) iv.imageTintList = savedIconTints[iv]
        savedIconTints.clear(); recordedIconTints.clear()
        for ((tv, col) in savedTextColors) tv.setTextColor(col)
        savedTextColors.clear()
    }
}

internal val searchBars = WeakHashMap<ViewGroup, SearchBarState>()

internal fun searchBar(bar: ViewGroup) {
    searchBars.getOrPut(bar) { SearchBarState(bar) }.applyStyle()
}

internal fun refreshSearchBars() {
    searchBars.values.toList().forEach { it.applyStyle() }
}

internal fun resetSearchBars() {
    searchBars.values.toList().forEach { it.restore() }
    searchBars.clear()
}
