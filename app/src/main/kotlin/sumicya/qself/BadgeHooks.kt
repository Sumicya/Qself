// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.util.WeakHashMap

/** QQ 的 QUIBadge 只改宽度；旧版 TextView 还改文字、对齐和内边距。 */
private class BadgeLayout(view: View) {
    private val width = view.layoutParams?.width
    private val minWidth = view.minimumWidth
    private val padding = if (view is TextView) Padding(view) else null
    private val text = (view as? TextView)?.text
    private val gravity = (view as? TextView)?.gravity
    fun restore(view: View) {
        if (width != null) view.layoutParams?.let { it.width = width; view.layoutParams = it }
        if (view is TextView) {
            view.minimumWidth = minWidth
            padding?.restore(view)
            view.text = text
            gravity?.let { view.gravity = it }
        }
        view.requestLayout()
    }
}
private val badgeLayouts = WeakHashMap<View, BadgeLayout>()
private var restoreNativeBadge: ((View) -> Unit)? = null
internal var refreshNativeBadges: (() -> Unit)? = null

/** 只认 bar → strip → tab 的直接关系，避免用两个序列反复走祖先链。 */
private fun bottomTab(view: View): View? {
    if (floated.isEmpty()) return null
    var tab = view
    while (true) {
        val strip = tab.parent as? ViewGroup ?: return null
        val bar = strip.parent as? ViewGroup ?: return null
        if (bar in floated) return tab.takeIf { bar.getChildAt(0) === strip }
        tab = strip
    }
}

private val View.tabBadges get() = (parent?.parent as? ViewGroup)?.barState?.badges

internal fun restoreBadgeLayouts() {
    badgeLayouts.entries.toList().forEach { (view, state) ->
        state.restore(view)
        if (view !is TextView) restoreNativeBadge?.invoke(view)
    }
    badgeLayouts.clear()
    restoreTabBadges()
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
        bottomTab(view)?.tabBadges?.release(view)
        badgeLayouts.remove(view)?.restore(view)
        restoreNativeBadge?.invoke(view)
        counts.remove(view)
    }
    val badgePaint = Paint()
    hook(badge.getDeclaredMethod("onLayout", Boolean::class.javaPrimitiveType,
        Integer.TYPE, Integer.TYPE, Integer.TYPE, Integer.TYPE), gated = false) { chain ->
        // 真包 onLayout 会更新 mDelegateRect；先校正位置，再让原生更新触摸区域。
        val view = chain.thisObject as View
        bottomTab(view)?.let { tab ->
            val label = text.get(view) as? String
            if (label != null && on("未读实数") && bottomNumericBadge(label, viewType.getInt(view))) {
                tab.tabBadges?.place(view, tab, label, paint.get(view) as Paint)
            } else tab.tabBadges?.release(view)
        }
        chain.proceed()
    }
    // 底栏纯数字直接绘字，不调用原生 drawBackground/drawBorder；其他场景不动。
    hook(badge.getDeclaredMethod("onDraw", Canvas::class.java)) { chain ->
        val view = chain.thisObject as View
        val label = text.get(view) as? String ?: return@hook chain.proceed()
        if (bottomTab(view) == null || !bottomNumericBadge(label, viewType.getInt(view))) chain.proceed()
        else {
            val p = badgePaint
            p.set(paint.get(view) as Paint)
            p.textAlign = Paint.Align.CENTER
            p.color = Palette.roles().error
            val metrics = p.fontMetrics
            (chain.getArg(0) as Canvas).drawText(label, view.width / 2f,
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
        numericBadgeWidth((paint.get(view) as Paint).measureText(label), minHeight.invoke(view) as Int, (Miuix.BADGE_PAD_H_DP * view.dp).toInt())
    }
    hook(legacy) { chain ->
        val view = chain.getArg(0) as? TextView
        view?.let { badgeLayouts.remove(it)?.restore(it) }
        val count = legacyBadgeCount(Array<Any?>(7) { chain.getArg(it) })
        chain.proceed().also {
            if (view != null && count != null) exactBadgeText(view.text?.toString(), count)?.let { fixed ->
                wrap(view)
                view.text = fixed; view.gravity = Gravity.CENTER
                val gap = (Miuix.BADGE_PAD_H_DP * view.dp).toInt()
                view.setPadding(gap, view.paddingTop, gap, view.paddingBottom)
                view.minimumWidth = maxOf(view.minimumHeight, (Miuix.BADGE_MIN_W_DP * view.dp).toInt())
                view.requestLayout(); view.invalidate()
            }
        }
    }
}
