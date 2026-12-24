// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.app.Activity
import android.app.AlertDialog
import android.content.ContextWrapper
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.util.Collections
import java.util.WeakHashMap

private val SHEET = Any()
private const val TAG_SHEET_CLOSE = 0x5153434C
internal val sheets: MutableSet<View> = Collections.newSetFromMap(WeakHashMap())

private fun safeTopText(shiftDp: Int) =
    "顶栏再下移：${shiftDp}dp（保留 QQ 原始安全区，这里只额外往下让）"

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

internal fun settingsSheet(anchor: View) {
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
        // 角色色 scrim：32% 遮罩，避免面板外的聊天内容抢夺视觉焦点。
        setBackgroundColor(tint(roles.onSurface, Palette.SCRIM_ALPHA))
    }
    // 面板只提供玻璃材质；按压反馈由各项自己的状态背景负责，不能驱动整卡高亮。
    // miuix 的卡片圆角 16–20dp、浮层 24dp；这里取浮层值，和菜单项的 16dp 分两级。
    val sheetRadius = Miuix.SHEET_R_DP * dp
    val card = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL; isClickable = true
        // 小屏上占大半屏的滚动卡：全圆会变成胶囊，直角又不像玻璃，取中档 22dp，玻璃与阴影都跟着它走。
        background = Glass(this, sheetRadius, kernelSurface = true, surfaceTintAlpha = 0xA8)
        outlineProvider = capsule(sheetRadius); clipToOutline = true
        // miuix 的深度来自分层（遮罩 32% + glass + 卡面色阶），不靠投影；elevation 归零后
        // 面板边缘由 scrim 的对比托出来，圆角处也不会再出现一圈灰边。
        elevation = 0f
        setPadding((Miuix.GAP_XL * dp).toInt(), (Miuix.GAP_XL * dp).toInt(), (Miuix.GAP_XL * dp).toInt(), (Miuix.GAP_S * dp).toInt())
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
        val mark = Mark()
        val title = TextView(ctx).apply {
            text = feature.name
            textSize = Miuix.TEXT_M
            maxLines = 1
            includeFontPadding = false
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        val desc = TextView(ctx).apply {
            textSize = Miuix.TEXT_XS
            setTextColor(sub)
            includeFontPadding = false
            maxLines = 3
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val rowBackground = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), GradientDrawable().apply {
                cornerRadius = Miuix.MENU_R_DP * dp
                setColor(tint(roles.primary, 0x18))
            })
            addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
        }
        val cell = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = (Miuix.ROW_TALL_DP * dp).toInt()
            setPadding((Miuix.GAP_M * dp).toInt(), (Miuix.GAP_S * dp).toInt(),
                (Miuix.GAP_M * dp).toInt(), (Miuix.GAP_S * dp).toInt())
            contentDescription = feature.name + "，" + feature.desc
            background = rowBackground
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                addView(title)
                addView(desc, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = (Miuix.GAP_XS * dp).toInt() })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(View(ctx).apply { background = mark },
                LinearLayout.LayoutParams((Miuix.SWITCH_W_DP * dp).toInt(), (Miuix.SWITCH_H_DP * dp).toInt())
                    .apply { marginStart = (Miuix.GAP_M * dp).toInt() })
        }
        val paint: () -> Unit = {
            val broken = feature.name in failed
            val enabled = prefs.getBoolean(feature.name, feature.default)
            mark.state(!broken && enabled, broken)
            val state = if (broken) "安装失败，点按查看原因" else if (enabled) "配置已开启" else "配置已关闭"
            desc.text = feature.desc
            cell.contentDescription = feature.name + "，" + feature.desc + "，" + state
            cell.isActivated = enabled && !broken
            title.setTextColor(if (broken) sub else ink)
            cell.isSelected = !broken && enabled
        }
        paints.add(paint)
        paint()
        cell.setOnClickListener {
            if (feature.name in failed) {
                AlertDialog.Builder(ctx).setTitle(feature.name + "：安装失败")
                    .setMessage(failures[feature.name] ?: "请查看诊断日志")
                    .setPositiveButton("好", null).show()
            } else {
                prefs.edit().putBoolean(feature.name, !prefs.getBoolean(feature.name, feature.default)).apply()
                paints.forEach { it() }
                refreshLooks()
                card.invalidate()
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
            // 轨道与滑块统一使用主题 primary 角色色，避免系统 accent 与面板脱节。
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
    // 分组卡片承载同类开关；行内只保留标题、说明和原生语义的药丸开关。
    fun groupHeading(text: String) = TextView(ctx).apply {
        this.text = text
        textSize = Miuix.TEXT_S
        setTextColor(sub)
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        letterSpacing = 0.02f
        gravity = Gravity.START
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        setPadding((Miuix.GAP_S * dp).toInt(), (Miuix.GAP_L * dp).toInt(),
            (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt())
    }
    for ((group, list) in featuresByGroup()) {
        grid.addView(groupHeading(group))
        val groupCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = Miuix.CARD_DP * dp
                setColor(tint(roles.surfaceContainerLow, 0x88))
            }
            outlineProvider = capsule(Miuix.CARD_DP * dp)
            clipToOutline = true
        }
        list.forEachIndexed { index, feature ->
            groupCard.addView(cell(feature).also(sheetTracker::track),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            if (index < list.lastIndex) {
                groupCard.addView(View(ctx).apply {
                    setBackgroundColor(tint(roles.outlineVariant, 0x38))
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    (Miuix.DIVIDER_DP * dp).toInt()).apply {
                    leftMargin = (Miuix.GAP_M * dp).toInt()
                    rightMargin = (Miuix.GAP_M * dp).toInt()
                })
            }
        }
        grid.addView(groupCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = (Miuix.GAP_M * dp).toInt() })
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
    val heading = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding((Miuix.GAP_S * dp).toInt(), 0, (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_M * dp).toInt())
        addView(TextView(ctx).apply {
            text = "外观设置"
            textSize = Miuix.TEXT_TITLE
            setTextColor(ink)
            includeFontPadding = false
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        })
        addView(TextView(ctx).apply {
            text = "外观与功能 · v${moduleVersion()}"
            textSize = Miuix.TEXT_XS
            setTextColor(sub)
            includeFontPadding = false
            setPadding(0, (Miuix.GAP_XS * dp).toInt(), 0, 0)
        })
    }
    card.addView(heading)
    card.addView(TextView(ctx).apply {
        text = "开关状态仅代表配置已保存；部分功能需重进页面或重启 QQ 才会生效。"
        textSize = Miuix.TEXT_XS
        setTextColor(sub)
        background = GradientDrawable().apply {
            cornerRadius = Miuix.MENU_R_DP * dp
            setColor(tint(roles.surfaceContainerHigh, 0xA0))
        }
        setPadding((Miuix.GAP_M * dp).toInt(), (Miuix.GAP_S * dp).toInt(),
            (Miuix.GAP_M * dp).toInt(), (Miuix.GAP_S * dp).toInt())
    })
    card.addView(ScrollView(ctx).apply { isFillViewport = false; addView(grid) },
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    /** Miuix 文字按钮：危险动作使用 error 角色色，其余使用 primary 角色色。 */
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
    /** 控件分组卡片：用同一 surface 层级和细分隔线收纳标签、滑杆与输入项。 */
    fun controlCard(vararg children: View) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = Miuix.CARD_DP * dp
            setColor(tint(roles.surfaceContainerLow, 0x88))
        }
        outlineProvider = capsule(Miuix.CARD_DP * dp)
        clipToOutline = true
        children.forEachIndexed { index, child ->
            addView(child)
            if (index < children.lastIndex) {
                addView(View(ctx).apply { setBackgroundColor(tint(roles.outlineVariant, 0x38)) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        (Miuix.DIVIDER_DP * dp).toInt()).apply {
                        leftMargin = (Miuix.GAP_M * dp).toInt()
                        rightMargin = (Miuix.GAP_M * dp).toInt()
                    })
            }
        }
    }
    grid.addView(section("消息外观", top = true))
    val cornerLabel = TextView(ctx).apply {
        textSize = Miuix.TEXT_S; setTextColor(ink)
        gravity = Gravity.START
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        setPadding((Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_HAIR * dp).toInt())
    }
    grid.addView(section("消息（头像 / 气泡）"))
    val radiusSeek = slider(cornerLabel, 50, prefs.getInt(AVATAR_RADIUS, Miuix.AVATAR_RADIUS_PERCENT),
        { "头像圆角：$it%（0% 为直角，50% 为圆形）" }) {
        prefs.edit().putInt(AVATAR_RADIUS, it).apply(); refreshMessageStyle()
    }.apply { contentDescription = "头像圆角百分比" }
    val blurLabel = TextView(ctx).apply {
        textSize = Miuix.TEXT_S; setTextColor(ink)
        gravity = Gravity.START
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        setPadding((Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_HAIR * dp).toInt())
    }
    val blurSeek = slider(blurLabel, Miuix.GLASS_BLUR_MAX_DP.toInt(), prefs.getInt(GLASS_BLUR, Miuix.GLASS_BLUR_DEFAULT_DP.toInt()),
        { "玻璃模糊：${it}dp（默认 ${Miuix.GLASS_BLUR_DEFAULT_DP.toInt()}dp）" }) {
        prefs.edit().putInt(GLASS_BLUR, it).apply()
        refreshLooks(); card.invalidate()
    }.apply { contentDescription = "玻璃模糊半径" }

    val bubbleCornerLabel = TextView(ctx).apply {
        textSize = Miuix.TEXT_S; setTextColor(ink)
        gravity = Gravity.START
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        setPadding((Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_HAIR * dp).toInt())
    }
    val bubbleCornerSeek = slider(bubbleCornerLabel, 32, prefs.getInt(BUBBLE_CORNER, Miuix.CARD_DP.toInt()),
        { "气泡圆角：${it}dp（默认 ${Miuix.CARD_DP.toInt()}dp）" }) {
        prefs.edit().putInt(BUBBLE_CORNER, it).apply()
        refreshChatLayout()
    }.apply { contentDescription = "气泡圆角半径" }
    val bubblePadLabel = TextView(ctx).apply {
        textSize = Miuix.TEXT_S; setTextColor(ink)
        gravity = Gravity.START
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        setPadding((Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_HAIR * dp).toInt())
    }
    val bubblePadSeek = slider(bubblePadLabel, 16, prefs.getInt(BUBBLE_PADDING, Miuix.BUBBLE_PAD_DP.toInt()),
        { "气泡边距：${it}dp（默认 ${Miuix.BUBBLE_PAD_DP.toInt()}dp）" }) {
        prefs.edit().putInt(BUBBLE_PADDING, it).apply()
        refreshChatLayout()
    }.apply { contentDescription = "气泡四周内边距" }
    grid.addView(controlCard(cornerLabel, radiusSeek, bubbleCornerLabel, bubbleCornerSeek, bubblePadLabel, bubblePadSeek),
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { bottomMargin = (Miuix.GAP_M * dp).toInt() })
    grid.addView(section("玻璃"))
    grid.addView(controlCard(blurLabel, blurSeek),
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { bottomMargin = (Miuix.GAP_M * dp).toInt() })
    grid.addView(section("顶栏"))
    val safeShiftLabel = TextView(ctx).apply {
        textSize = Miuix.TEXT_S; setTextColor(ink)
        gravity = Gravity.START
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        setPadding((Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_HAIR * dp).toInt())
    }
    val safeShiftSeek = slider(safeShiftLabel, 48, prefs.getInt(SAFE_TOP_SHIFT, 0), ::safeTopText) {
        prefs.edit().putInt(SAFE_TOP_SHIFT, it).apply()
        refreshLooks(); card.invalidate()
    }.apply { contentDescription = "顶栏再下移" }
    grid.addView(controlCard(safeShiftLabel, safeShiftSeek),
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { bottomMargin = (Miuix.GAP_M * dp).toInt() })
    grid.addView(section("时间格式"))
    val format = android.widget.EditText(ctx).apply {
        setText(prefs.getString(TIME_PATTERN, "HH:mm")); textSize = Miuix.TEXT_M; setTextColor(ink)
        hint = "时间格式，例如 MM-dd HH:mm:ss"; setHintTextColor(sub); isSingleLine = true
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        setPadding((Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt())
        contentDescription = "消息时间格式"
    }
    val timeGuide = TextView(ctx).apply {
        text = TIME_FORMAT_GUIDE
        textSize = Miuix.TEXT_XXS; setTextColor(sub)
        gravity = Gravity.START
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        setPadding((Miuix.GAP_S * dp).toInt(), (Miuix.GAP_HAIR * dp).toInt(), (Miuix.GAP_S * dp).toInt(), (Miuix.GAP_S * dp).toInt())
    }
    val saveTimeButton = button("保存时间格式") {
        val value = format.text.toString()
        if (!validTimePattern(value)) format.error = "格式无效，例如 HH:mm 或 MM-dd HH:mm:ss"
        else { prefs.edit().putString(TIME_PATTERN, value).apply(); refreshMessageStyle(); format.error = null }
    }
    grid.addView(controlCard(format, timeGuide, saveTimeButton),
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { bottomMargin = (Miuix.GAP_M * dp).toInt() })
    val activity = generateSequence(ctx) { (it as? ContextWrapper)?.baseContext?.takeIf { base -> base !== it } }
        .filterIsInstance<Activity>().firstOrNull()
    grid.addView(LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.END
        addView(TextView(ctx).apply {
            text = "每点一次就与上次的 qq-diag.txt 合并去重，写入 Download/qq-diag.txt，并先清掉历史编号副本，不再写 Android/data 副本，所以永远只留一个文件。"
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
            edit.putString(TIME_PATTERN, "HH:mm").putInt(AVATAR_RADIUS, Miuix.AVATAR_RADIUS_PERCENT)
                .putInt(BUBBLE_CORNER, Miuix.CARD_DP.toInt()).putInt(BUBBLE_PADDING, Miuix.BUBBLE_PAD_DP.toInt())
                .putInt(GLASS_BLUR, Miuix.GLASS_BLUR_DEFAULT_DP.toInt()).putInt(SAFE_TOP_SHIFT, 0)
            edit.apply(); format.setText("HH:mm"); radiusSeek.progress = Miuix.AVATAR_RADIUS_PERCENT; blurSeek.progress = Miuix.GLASS_BLUR_DEFAULT_DP.toInt()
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

