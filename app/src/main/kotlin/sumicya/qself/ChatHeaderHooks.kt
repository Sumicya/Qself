// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import java.util.WeakHashMap
import kotlin.math.roundToInt

/**
 * 聊天页标题栏的钩子安装与三张表（AIO 顶栏、顶栏模糊层、顶栏遮罩）。
 *
 * 与 HeaderStyle.kt 的分工：那边是「状态与画」（HeaderState 的布局账、胶囊绘制、
 * 渐隐 Drawable），这边是「装钩子与保表」——把 QQ 的 AIOUtil/AIOTitleVB/沉浸式
 * 入口逐一钩住，并在开关翻转、Activity 重建时按表刷新或还原。
 *
 * 判据（动手前定，可复算）：aioHeaders / topBlurs / topMasks 三张表同生同灭，
 * refresh 与 reset 必须一起改；三个入口被 looks()/refreshLooks()/resetLooks()
 * 各引用一次，共 4 条边向外；向内只依赖 View.dp 与 nagramHeaderLayout。无回路。
 *
 * 失败语义：每一段安装都整块包在 runCatching 里，QQ 换版本导致某个类/方法没了，
 * 只是这一段美化不生效，不会连带其它钩子一起失败。
 * 边数：三张表（安装句柄、原值记账、已装钩子）与四个安装入口，还原口一个。
 */

internal val aioHeaders = WeakHashMap<ViewGroup, HeaderState>()
private val topBlurs = WeakHashMap<View, Int>()
private val topMasks = WeakHashMap<View, Pair<Int, android.graphics.drawable.Drawable?>>()

internal fun refreshAioHeaders() {
    aioHeaders.values.toList().forEach { it.applyStyle() }
    topBlurs.entries.toList().forEach { (view, vis) ->
        view.visibility = if (on("玻璃底栏")) View.GONE else vis
        view.alpha = if (on("玻璃底栏")) 0f else 1f
    }
    topMasks.entries.toList().forEach { (view, orig) ->
        if (on("玻璃底栏")) {
            view.visibility = View.GONE
            view.alpha = 0f
            view.background = null
        } else {
            view.visibility = orig.first
            view.alpha = 1f
            if (view.background == null && orig.second != null) view.background = orig.second
        }
    }
}

internal fun resetAioHeaders() {
    aioHeaderBottomPx = 0
    aioHeaders.values.toList().forEach { it.dispose() }
    aioHeaders.clear()
    topBlurs.entries.toList().forEach { (view, vis) -> view.visibility = vis; view.alpha = 1f }
    topBlurs.clear()
    topMasks.entries.toList().forEach { (view, orig) ->
        view.visibility = orig.first
        view.alpha = 1f
        if (orig.second != null) view.background = orig.second
    }
    topMasks.clear()
}

internal fun aioHeader() {
    // 真包 AIOUtil#b(a) / #A(a) 在未设置自定义聊天背景时返回 false，驱动 AIOTitleVM->UpdateVasTheme(false) 设 #25272d 顶栏安全区底色与分割线、
    // 驱动 AIOMsgListVB#K3/#L3 将 M2() paddingTop 设为 238px 硬裁切消息列表；开启玻璃底栏或输入栏药丸时统一返回 true 切入全屏透明叠层模式。
    runCatching {
        val aioUtil = cls("com.tencent.mobileqq.aio.utils.AIOUtil")
        val aioCtx = cls("com.tencent.aio.api.runtime.a")
        for (mName in listOf("b", "A")) {
            aioUtil.declaredMethods.firstOrNull { it.name == mName && it.parameterTypes.size == 1 && it.parameterTypes[0] == aioCtx }?.let { m ->
                hook(m.apply { isAccessible = true }, gated = false) { chain ->
                    val orig = chain.proceed()
                    if (on("玻璃底栏") || on("输入栏药丸")) true else orig
                }
            }
        }
        for (mName in listOf("C", "D")) {
            aioUtil.declaredMethods.firstOrNull { it.name == mName && it.parameterTypes.size == 2 && it.parameterTypes[0] == View::class.java }?.let { m ->
                hook(m.apply { isAccessible = true }, gated = false) { chain ->
                    val v = chain.args.getOrNull(0) as? View
                    if (v != null && on("玻璃底栏") && (v in aioHeaders || aioHeaders.values.any { it.root === v || it.outer === v })) {
                        return@hook null
                    }
                    chain.proceed()
                }
            }
        }
    }
    val w = HeaderWiring()

    fun bindHeader(vb: Any) {
        val u = runCatching { w.bindingField.get(vb) }.getOrNull() ?: return
        val bar = runCatching { w.uBar.get(u) as? ViewGroup }.getOrNull() ?: return
        val state = aioHeaders.getOrPut(bar) {
            HeaderState(
                bar = bar,
                root = runCatching { w.uRoot.get(u) as? View }.getOrNull(),
                outer = runCatching { w.uOuter.get(u) as? View }.getOrNull(),
                dividerLine = runCatching { w.uDivider.get(u) as? View }.getOrNull(),
                upMask = runCatching { w.uUpMask.get(u) as? View }.getOrNull(),
                leftBtn = runCatching { w.uLeft.get(u) as? View }.getOrNull(),
                unreadBadge = runCatching { w.uUnread.get(u) as? TextView }.getOrNull(),
                titleTv = runCatching { w.uTitle.get(u) as? TextView }.getOrNull(),
                titleTailTv = runCatching { w.uTail.get(u) as? TextView }.getOrNull(),
                subIcon = runCatching { w.uSubIcon.get(u) as? View }.getOrNull(),
                right1 = runCatching { w.uRight1.get(u) as? View }.getOrNull(),
                right2 = runCatching { w.uRight2.get(u) as? View }.getOrNull(),
                right3 = { runCatching { w.right3Field.get(vb)?.let { w.wRight3.get(it) as? View } }.getOrNull() },
                centerFlipper = { runCatching { w.centerField.get(vb)?.let { w.centerFlipper.invoke(it) as? View } }.getOrNull() },
                centerSub1 = { runCatching { w.centerField.get(vb)?.let { w.centerSub1.invoke(it) as? TextView } }.getOrNull() },
                centerSub2 = { runCatching { w.centerField.get(vb)?.let { w.centerSub2.invoke(it) as? TextView } }.getOrNull() },
                multiSelectRoot = { runCatching { w.multiSelectField.get(vb)?.let { w.vRoot.invoke(it) as? View } }.getOrNull() },
            )
        }
        state.applyStyle()
        if (on("玻璃底栏")) w.loadHeaderAvatar(vb, state.avatar)
        captureViewRootSnapshot(bar, "AIO-Header:${bar.context.javaClass.simpleName}")
    }

    for (name in listOf("onCreateView", "bindViewAndData", "handleUIState", "H1", "I1", "w1", "P1", "X1", "Z1", "Y1", "z1", "A1", "D1", "C1", "R1", "S1", "W1", "h1", "l1")) {
        val m = w.titleVB.declaredMethods.firstOrNull { it.name == name } ?: continue
        hook(m.apply { isAccessible = true }, gated = false) { chain ->
            chain.proceed().also {
                val target = chain.thisObject?.takeIf(w.titleVB::isInstance) ?: chain.args.firstOrNull(w.titleVB::isInstance)
                if (target != null) bindHeader(target)
            }
        }
    }
    val titleContainerVB = cls("com.tencent.mobileqq.aio.title.AIODefaultTitleContainerVB")
    val titleContainerField = titleContainerVB.getDeclaredField("d").apply { isAccessible = true }
    for (name in listOf("onCreateView", "handleUIState")) {
        val m = titleContainerVB.declaredMethods.firstOrNull { it.name == name } ?: continue
        hook(m.apply { isAccessible = true }, gated = false) { chain ->
            chain.proceed().also {
                if (titleContainerVB.isInstance(chain.thisObject) && on("玻璃底栏")) {
                    (runCatching { titleContainerField.get(chain.thisObject) as? View }.getOrNull())?.background = null
                }
            }
        }
    }
    for (immersiveName in listOf(
        "com.tencent.widget.immersive.ImmersiveTitleBar2",
        "com.tencent.mobileqq.qqui.widget.ImmersiveTitleBar",
        "com.tencent.qqnt.base.widget.NTImmersiveTitleBar",
    )) {
        val immCls = cls(immersiveName)
        for (mName in listOf("a", "initUI", "resetBkColor", "onMeasure")) {
            immCls.declaredMethods.filter { it.name == mName }.forEach { m ->
                hook(m.apply { isAccessible = true }, gated = false) { chain ->
                    chain.proceed().also {
                        if (on("玻璃底栏") && chain.thisObject is View) {
                            val v = chain.thisObject as View
                            v.background = null
                            v.alpha = 0f
                        }
                    }
                }
            }
        }
    }
    hook(w.centerVB.getDeclaredMethod("handleUIState", cls("com.tencent.mvi.base.mvi.MviUIState")), gated = false) { chain ->
        chain.proceed().also {
            aioHeaders.values.forEach { state ->
                if (on("玻璃底栏")) { state.applyStyle(); state.bar.requestLayout() }
            }
        }
    }

    val titleLayout = cls("com.tencent.mobileqq.aio.widget.AIOTitleRelativeLayout")
    val setMeasured = View::class.java.getDeclaredMethod("setMeasuredDimension", Integer.TYPE, Integer.TYPE).apply { isAccessible = true }
    hook(titleLayout.getDeclaredMethod("onMeasure", Integer.TYPE, Integer.TYPE), gated = false) { chain ->
        chain.proceed().also {
            val bar = chain.thisObject as? ViewGroup ?: return@also
            if (!on("玻璃底栏") || bar !in aioHeaders) return@also
            // 标题栏高度 = 50dp + 补进去的安全区高度，不然补的内边距会把按钮挤出可视区。
            val minH = (50 * bar.dp).roundToInt() + aioTopCompensation()
            if (bar.measuredHeight in 1 until minH) setMeasured.invoke(bar, bar.measuredWidthAndState, minH)
        }
    }
    hook(titleLayout.getDeclaredMethod("onLayout", java.lang.Boolean.TYPE, Integer.TYPE, Integer.TYPE, Integer.TYPE, Integer.TYPE), gated = false) { chain ->
        chain.proceed().also {
            val bar = chain.thisObject as? ViewGroup ?: return@also
            val state = aioHeaders[bar] ?: return@also
            if (!on("玻璃底栏")) { aioHeaderBottomPx = 0; return@also }
            val w = bar.width; val h = bar.height
            if (w <= 0 || h <= 0) return@also
            // 顶栏的底边（窗口坐标）= 标题栏当前位置 + 自身高度。状态栏藏掉后它就是 99px，
            // 消息列表顶部内边距与「从 y=0 铺下来」的上移量都按这个数算。
            val where = IntArray(2)
            bar.getLocationInWindow(where)
            val headerBottom = where[1] + h
            if (aioHeaderBottomPx != headerBottom) {
                aioHeaderBottomPx = headerBottom
                recordQselfEvent("AIO 顶栏底边 ${headerBottom}px（标题栏 y=${where[1]} 高=$h），消息区从 y=0 铺下来")
                refreshInputLayout()
            }
            // 顶栏真正完成布局后抓一次带真实尺寸的 AIO 视图树（此前只在预加载阶段抓到 0×0 的空树）。
            aioLayoutSnapshot(bar)
            val dp = bar.dp
            if (bar.touchDelegate != null) bar.touchDelegate = null
            // 清理或收纳标题栏内动态 inflate 的铭牌/火花/VIP 装饰，保留功能性的听筒图标（0x7f0a1630）。
            for (id in intArrayOf(0x7f0a7836, 0x7f0a7831, 0x7f0a0d74, 0x7f0a0d75)) {
                bar.findViewById<View>(id)?.let { state.collapseBadge(it, on("侧栏精简")) }
            }
            val earIcon = bar.findViewById<View>(0x7f0a1630)?.takeIf { it.visibility == View.VISIBLE && it.measuredWidth > 0 }
            val earW = if (earIcon != null) earIcon.measuredWidth + (4 * dp).roundToInt() else 0
            val unread = state.unreadBadge?.takeIf { it.visibility == View.VISIBLE && !it.text.isNullOrEmpty() }
            val unreadW = unread?.measuredWidth ?: 0
            val rightViews = listOfNotNull(state.right3(), state.right2, state.right1).filter { it.visibility == View.VISIBLE && it.measuredWidth > 0 }
            val tail = state.titleTailTv?.takeIf { it.visibility == View.VISIBLE && !it.text.isNullOrEmpty() }
            val flipper = state.centerFlipper()?.takeIf { it.visibility == View.VISIBLE }
            val sub1 = state.centerSub1()
            val sub2 = state.centerSub2()
            val subText = listOfNotNull(sub1, sub2).firstOrNull { it.visibility == View.VISIBLE && !it.text.isNullOrEmpty() }
            val hasSub = flipper != null && subText != null
            val subIcon = state.subIcon?.takeIf { hasSub && it.visibility == View.VISIBLE }
            val subW = if (hasSub) ((subText.paint?.measureText(subText.text?.toString().orEmpty())?.toInt()) ?: flipper.measuredWidth) +
                (if (subIcon != null) subIcon.measuredWidth + (4 * dp).roundToInt() else 0) else 0
            val multiRoot = state.multiSelectRoot()
            val knownChildren = setOfNotNull(
                state.avatar, state.leftBtn, state.unreadBadge, state.titleTv, state.titleTailTv,
                earIcon, state.subIcon, flipper, sub1, sub2, state.right1, state.right2, state.right3(), multiRoot
            )
            if (multiRoot?.visibility != View.VISIBLE) {
                for (i in 0 until bar.childCount) {
                    val ch = bar.getChildAt(i)
                    if (ch !in knownChildren && !knownChildren.any { k -> ((k as? ViewGroup)?.indexOfChild(ch) ?: -1) >= 0 }) {
                        state.collapseBadge(ch, true)
                    }
                }
            }
            val titleTextW = ((state.titleTv?.paint?.measureText(state.titleTv.text?.toString().orEmpty())?.toInt()) ?: (state.titleTv?.measuredWidth ?: 0)) +
                (if (tail != null) tail.measuredWidth + (2 * dp).roundToInt() else 0) + earW
            val geom = nagramHeaderLayout(w, h, dp, unreadW, rightViews.size, titleTextW, subW, hasAvatar = true)
            state.lastGeom = geom
            state.lastRightViews = rightViews
            state.pills.update(geom)

            // 1. 左返回胶囊：返回箭头（sm1.u#f 0x7f0a2ec2） + 未读气泡
            val backBtn = state.leftBtn?.takeIf { it.visibility == View.VISIBLE }
            if (backBtn != null) {
                val bw = backBtn.measuredWidth.coerceAtLeast((24 * dp).roundToInt())
                val bh = backBtn.measuredHeight.coerceAtLeast((24 * dp).roundToInt())
                val bx = if (unread != null) geom.leftPill.left + (8 * dp).roundToInt() else geom.leftPill.centerX() - bw / 2
                val by = geom.leftPill.centerY() - bh / 2
                backBtn.layout(bx, by, bx + bw, by + bh)
            }
            if (unread != null) {
                val uw = unread.measuredWidth; val uh = unread.measuredHeight
                val ux = (geom.leftPill.right - (12 * dp).roundToInt() - uw).coerceAtLeast(geom.leftPill.left + (28 * dp).roundToInt())
                val uy = geom.leftPill.centerY() - uh / 2
                unread.layout(ux, uy, ux + uw, uy + uh)
            }

            // 2. 中间 ChatAvatarContainer 胶囊：42dp 圆形头像 + 左对齐标题与副标题（先按目标宽度重测 TextView 再 layout，使内部 Layout 与自绘胶囊一致）
            val avSpec = View.MeasureSpec.makeMeasureSpec(geom.avatarSize, View.MeasureSpec.EXACTLY)
            state.avatar.measure(avSpec, avSpec)
            state.avatar.layout(geom.avatarLeft, geom.avatarTop, geom.avatarLeft + geom.avatarSize, geom.avatarTop + geom.avatarSize)
            val tailW = tail?.measuredWidth ?: 0
            val maxTitleW = (geom.textRight - geom.textLeft - tailW - earW).coerceAtLeast(0)
            state.titleTv?.let { tv ->
                val rawTitleW = (titleTextW - tailW - earW + (2 * dp).roundToInt()).coerceAtLeast(0)
                val tw = minOf(maxOf(tv.measuredWidth, rawTitleW), maxTitleW)
                val th = tv.measuredHeight.coerceAtLeast((24 * dp).roundToInt())
                tv.gravity = Gravity.START or Gravity.CENTER_VERTICAL
                tv.measure(
                    View.MeasureSpec.makeMeasureSpec(tw, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(th, View.MeasureSpec.EXACTLY),
                )
                val ty = if (hasSub) geom.centerPill.top + (4 * dp).roundToInt() else geom.centerPill.centerY() - th / 2
                tv.layout(geom.textLeft, ty, geom.textLeft + tw, ty + th)
                var curRight = geom.textLeft + tw
                tail?.let { tl ->
                    val tlh = tl.measuredHeight.coerceAtLeast((20 * dp).roundToInt())
                    tl.measure(
                        View.MeasureSpec.makeMeasureSpec(tailW, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(tlh, View.MeasureSpec.EXACTLY),
                    )
                    val tly = ty + (th - tlh) / 2
                    val gap = (2 * dp).roundToInt()
                    tl.layout(curRight + gap, tly, curRight + gap + tailW, tly + tlh)
                    curRight += gap + tailW
                }
                earIcon?.let { ear ->
                    val ew = ear.measuredWidth; val eh = ear.measuredHeight
                    val ey = ty + (th - eh) / 2
                    val gap = (4 * dp).roundToInt()
                    ear.layout(curRight + gap, ey, curRight + gap + ew, ey + eh)
                }
            }
            if (hasSub) {
                var sx = geom.textLeft
                val sy = geom.centerPill.top + (24 * dp).roundToInt()
                val sh = (20 * dp).roundToInt()
                subIcon?.let { ic ->
                    val iw = ic.measuredWidth; val ih = ic.measuredHeight
                    val iy = sy + (sh - ih) / 2
                    ic.layout(sx, iy, sx + iw, iy + ih)
                    sx += iw + (4 * dp).roundToInt()
                }
                val fw = (geom.textRight - sx).coerceAtLeast(0)
                for (sub in listOfNotNull(sub1, sub2)) {
                    sub.gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    (sub.layoutParams as? FrameLayout.LayoutParams)?.gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    sub.measure(
                        View.MeasureSpec.makeMeasureSpec(fw, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(sh, View.MeasureSpec.EXACTLY),
                    )
                }
                flipper.measure(
                    View.MeasureSpec.makeMeasureSpec(fw, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(sh, View.MeasureSpec.EXACTLY),
                )
                flipper.layout(sx, sy, sx + fw, sy + sh)
                for (sub in listOfNotNull(sub1, sub2)) sub.layout(0, 0, fw, sh)
            }

            // 3. 右侧操作胶囊
            if (rightViews.size == 1) {
                val rv = rightViews[0]
                val rw = rv.measuredWidth; val rh = rv.measuredHeight
                val rx = geom.rightPill.centerX() - rw / 2; val ry = geom.rightPill.centerY() - rh / 2
                rv.layout(rx, ry, rx + rw, ry + rh)
            } else if (rightViews.size > 1) {
                val slotW = (40 * dp).roundToInt()
                var slotLeft = geom.rightPill.left + (8 * dp).roundToInt()
                for (rv in rightViews) {
                    val rw = rv.measuredWidth; val rh = rv.measuredHeight
                    val rx = slotLeft + (slotW - rw) / 2; val ry = geom.rightPill.centerY() - rh / 2
                    rv.layout(rx, ry, rx + rw, ry + rh)
                    slotLeft += slotW
                }
            }
        }
    }

    val topBlur = cls("com.tencent.mobileqq.aio.reserve1.blur.f")
    val topBlurBindingField = topBlur.getDeclaredField("d").apply { isAccessible = true }
    val topBlurViewField = cls("sm1.t").getDeclaredField("a").apply { isAccessible = true }
    fun syncTopBlur(vb: Any) {
        val binding = runCatching { topBlurBindingField.get(vb) }.getOrNull() ?: return
        val blur = runCatching { topBlurViewField.get(binding) as? View }.getOrNull() ?: return
        topBlurs.putIfAbsent(blur, blur.visibility)
        if (on("玻璃底栏")) { blur.visibility = View.GONE; blur.alpha = 0f; blur.background = null }
        else topBlurs[blur]?.let { blur.visibility = it; blur.alpha = 1f }
    }
    for (name in listOf("onCreateView", "bindViewAndData", "handleUIState", "d1", "f1", "g1")) {
        val m = topBlur.declaredMethods.firstOrNull { it.name == name } ?: continue
        hook(m.apply { isAccessible = true }, gated = false) { chain ->
            chain.proceed().also {
                val target = chain.thisObject?.takeIf(topBlur::isInstance) ?: chain.args.firstOrNull(topBlur::isInstance)
                if (target != null) syncTopBlur(target)
            }
        }
    }

    val topMask = cls("com.tencent.mobileqq.aio.reserve1.mask.b")
    val topMaskBindingField = topMask.getDeclaredField("d").apply { isAccessible = true }
    val topMaskViewField = cls("sm1.y").getDeclaredField("a").apply { isAccessible = true }
    fun syncTopMask(vb: Any) {
        val binding = runCatching { topMaskBindingField.get(vb) }.getOrNull() ?: return
        val mask = runCatching { topMaskViewField.get(binding) as? View }.getOrNull() ?: return
        topMasks.putIfAbsent(mask, mask.visibility to mask.background)
        if (on("玻璃底栏")) {
            mask.visibility = View.GONE
            mask.alpha = 0f
            mask.background = null
        } else {
            topMasks[mask]?.let {
                mask.visibility = it.first
                mask.alpha = 1f
                if (mask.background == null && it.second != null) mask.background = it.second
            }
        }
    }
    for (name in listOf("onCreateView", "bindViewAndData", "handleUIState", "e1", "f1", "g1")) {
        val m = topMask.declaredMethods.firstOrNull { it.name == name } ?: continue
        hook(m.apply { isAccessible = true }, gated = false) { chain ->
            chain.proceed().also {
                val target = chain.thisObject?.takeIf(topMask::isInstance) ?: chain.args.firstOrNull(topMask::isInstance)
                if (target != null) syncTopMask(target)
            }
        }
    }
}
