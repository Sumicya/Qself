// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.content.res.ColorStateList
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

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

internal fun disposeNativeMenus() {
    nativeMenus.values.toList().forEach { it.dispose() }
    nativeMenus.clear()
}
