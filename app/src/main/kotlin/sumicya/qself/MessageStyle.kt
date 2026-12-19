// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.graphics.Canvas
import android.text.TextUtils
import android.view.View
import android.widget.TextView
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/**
 * 消息外时间标签（`ExternalStamp`）、头像圆角（`AvatarCorners`）与它们的刷新/还原入口。
 *
 * 这个文件原来还装着三样不相干的东西，都已搬走：
 * - 时间格式的解析与求值（纯字符串 + `java.time`）→ `MessageStamp.kt`，单测直接调；
 * - @ 可点（表、点击段、资料卡跳转）→ `MentionTap.kt`；
 * - 气泡圆角/内边距的读数（受设置页驱动、给气泡几何用）→ `MessageRun.kt`，离用它的地方近。
 *
 * 判据：两张「视图 → 状态」的弱表（`externalStamps`、`corners`）与一张「视图 → 原可见性」
 * 的弱表（`timestampSlots`）都只由本文件写；每张表的 apply 与 dispose 必须成对出现，
 * `resetMessageStyle()` 里逐个 clear。命令：数本文件里 `getOrPut` 与 `clear()` 的出现位置。
 *
 * 失败语义：钩子装不上（类名/方法名变了）时 `cls`/`getMethod` 直接抛，由 `Qself` 的装配层
 * 捕获并按「这一族不生效」处理；单条消息取不到时间、取不到头像组件时静默跳过该条，不影响其它消息。
 * 边数：两张视图状态弱表加一张原可见性表，安装入口一个、刷新一个、还原一个。
 */

internal const val AVATAR_RADIUS = "avatar_radius_percent"

internal fun avatarCorner(size: Int, percent: Int): Int =
    (size.coerceAtLeast(0) * percent.coerceAtLeast(0) / 100f).toInt()

/**
 * 头像圆角滑杆的**满档**：拉到这里表示「正圆」，我们不再插手，让 QQ 原生圆形路径自己画
 *（`metaCircle=false` 时不覆盖、`vas_special_shape_mask` 不删）。
 *
 * 这是「让位」而不是「裁圆」：我们只在 `0..49` 之间做圆角裁剪。
 * 以前这个 50 在六个钩子里各写一遍，读代码的人分不清「满档」与「常数」，
 * 于是把 `< 50` 当成「跳过裁剪＝不生效」——实际语义正相反。
 */
internal const val AVATAR_RADIUS_FULL = 50

/** 这一档圆角要不要由我们裁：`0..49` 才裁，满档交给原生正圆。 */
internal fun avatarCornerActive(percent: Int): Boolean = percent < AVATAR_RADIUS_FULL

internal const val TEXT_COMPONENT = "com.tencent.mobileqq.aio.msglist.holder.component.text.AIOTextContentComponent"
private val CONTENT_COMPONENTS = arrayOf(
    TEXT_COMPONENT,
    "com.tencent.mobileqq.aio.msglist.holder.component.file.AIOFileContentComponent",
    "com.tencent.mobileqq.aio.msglist.holder.component.pic.AIOPicContentComponent",
    "com.tencent.mobileqq.aio.msglist.holder.component.reply.AIOReplyComponent",
    "com.tencent.mobileqq.aio.msglist.holder.component.mix.AIOMixContentComponent",
    "com.tencent.mobileqq.aio.msglist.holder.component.ptt.AIOPttContentComponent",
    "com.tencent.mobileqq.aio.msglist.holder.component.marketface.AIOMarketFaceComponent",
    "com.tencent.mobileqq.aio.msglist.holder.component.ark.AIOArkContentComponent",
    "com.tencent.mobileqq.aio.msglist.holder.component.video.AIOVideoContentComponent",
)

private val externalStamps = WeakHashMap<android.view.ViewGroup, ExternalStamp>()
private val timestampSlots = WeakHashMap<View, Int>()

/**
 * Ark 卡片的类名特征：`…msglist.holder.component.ark.*`、`ArkApp*`、`ArkView*`。
 * 单独拎成纯函数，`ProtoTest` 直接用真机出现过的类名跑断言。
 */
internal fun looksLikeArkCard(className: String): Boolean =
    className.contains(".ark.", ignoreCase = true) ||
        className.contains("ArkApp", ignoreCase = true) ||
        className.contains("ArkView", ignoreCase = true)

internal fun isArkCard(v: android.view.View): Boolean {
    var cur: android.view.View? = v
    var depth = 0
    while (cur != null && depth < 4) {
        if (looksLikeArkCard(cur.javaClass.name)) return true
        cur = (cur as? android.view.ViewGroup)?.takeIf { it.childCount > 0 }?.getChildAt(0)
        depth++
    }
    return false
}

/** 只撤销本模块仍然持有的布局覆盖；QQ 后续改过的值必须保留。 */
internal fun restoreAppliedOverride(current: Int, original: Int, applied: Int): Int =
    if (current == applied) original else current

/** 消息外独立时间标签：挂在 msgContent（BubbleLayoutCompatPress）底部，他人左对齐、自己右对齐，适配全部消息类型。 */
private class ExternalStamp(host: android.view.ViewGroup) {
    private val host = WeakReference(host)
    private val childGravities = WeakHashMap<View, Pair<Int, Int>>()
    private val childWidths = WeakHashMap<View, Pair<Int, Int>>()
    private val labelView = TextView(host.context).apply {
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, Miuix.TEXT_XXS)
        setSingleLine(true)
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
        isClickable = false
        isFocusable = false
    }
    var seconds = 0L
    var self = false
    var uin = 0L
    var seq = 0L
    /** 卡片 (Ark) 内容根必须留在原生 MATCH_PARENT：改成 WRAP_CONTENT 后 QQ 用 AT_MOST 量它，
     *  卡片按自己的宽度排版、却按量到的宽度裁剪，真机上右侧一列按钮和链接图标会被卡片底切掉。 */
    var keepWidth = false
    fun restore() {
        // QQ 可能在两次 bind 之间移除/替换内容节点；遍历弱账本可同时还原已脱离容器的旧节点。
        childWidths.forEach { (ch, saved) ->
            val lp = ch.layoutParams
            if (lp != null) {
                val restored = restoreAppliedOverride(lp.width, saved.first, saved.second)
                if (restored != lp.width) {
                    lp.width = restored
                    ch.layoutParams = lp
                }
            }
        }
        childWidths.clear()
        childGravities.forEach { (ch, saved) ->
            val lp = ch.layoutParams as? android.widget.LinearLayout.LayoutParams
            if (lp != null) {
                val restored = restoreAppliedOverride(lp.gravity, saved.first, saved.second)
                if (restored != lp.gravity) {
                    lp.gravity = restored
                    ch.layoutParams = lp
                }
            }
        }
        childGravities.clear()
        (labelView.parent as? android.view.ViewGroup)?.removeView(labelView)
    }
    fun apply() {
        val container = host.get() ?: return
        if (!on("消息时间")) {
            restore()
            return
        }
        val text = messageStamp(store()?.getString(TIME_PATTERN, "HH:mm") ?: "HH:mm", seconds, uin, seq)
        if (text.isEmpty()) {
            restore()
            return
        }
        val dp = container.dp
        val align = if (self) android.view.Gravity.END else android.view.Gravity.START
        // BaseContentComponent.d1 调用 msgContent.addView(componentRoot) 时未传 LayoutParams，
        // LinearLayout 默认生成 width=MATCH_PARENT；一旦同容器加入 WRAP_CONTENT 的时间标签，
        // LinearLayout.measureVertical 的 allFillParent 变 false 并触发 forceUniformWidth，把图片/表情/卡片/短文本压成时间宽度。
        // 因此把兄弟内容根的 MATCH_PARENT 改为 WRAP_CONTENT 并按发送方向对齐。
        for (i in 0 until container.childCount) {
            val ch = container.getChildAt(i) ?: continue
            if (ch === labelView) continue
            val chLp = ch.layoutParams
            if (chLp != null) {
                var changed = false
                if (keepWidth || isArkCard(ch)) {
                    val saved = childWidths.remove(ch)
                    if (saved != null && chLp.width == saved.second) {
                        chLp.width = saved.first
                        changed = true
                    }
                } else if (chLp.width == android.view.ViewGroup.LayoutParams.MATCH_PARENT) {
                    val original = childWidths[ch]?.first ?: chLp.width
                    childWidths[ch] = original to android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                    chLp.width = android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                    changed = true
                }
                if (chLp is android.widget.LinearLayout.LayoutParams && chLp.gravity != align) {
                    val original = childGravities[ch]?.first ?: chLp.gravity
                    childGravities[ch] = original to align
                    chLp.gravity = align
                    changed = true
                }
                if (changed) ch.layoutParams = chLp
            }
        }
        // MD3 的次要文字只有两个来源：onSurfaceVariant 与它的低透明度；不再写灰。
        val textColor = tint(Palette.roles().onSurfaceVariant, 0xCC)
        if (labelView.text?.toString() != text) labelView.text = text
        if (labelView.currentTextColor != textColor) labelView.setTextColor(textColor)
        if (labelView.gravity != align) labelView.gravity = align
        // 组首顶距跟气泡行共用同一个定义，不再在这里写死一个 2。
        val targetTop = runTopGap(false, dp)
        val curLp = labelView.layoutParams as? android.widget.LinearLayout.LayoutParams
        if (curLp == null || curLp.gravity != align || curLp.topMargin != targetTop ||
            curLp.bottomMargin != 0 || curLp.leftMargin != 0 || curLp.rightMargin != 0 ||
            curLp.marginStart != 0 || curLp.marginEnd != 0) {
            val lp = curLp ?: android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            lp.gravity = align
            lp.topMargin = targetTop
            lp.bottomMargin = 0
            lp.leftMargin = 0
            lp.rightMargin = 0
            lp.marginStart = 0
            lp.marginEnd = 0
            labelView.layoutParams = lp
        }
        if (labelView.parent !== container) {
            (labelView.parent as? android.view.ViewGroup)?.removeView(labelView)
            container.addView(labelView)
        } else if (container.getChildAt(container.childCount - 1) !== labelView) {
            container.removeView(labelView)
            container.addView(labelView)
        }
        if (labelView.visibility != View.VISIBLE) labelView.visibility = View.VISIBLE
    }
    fun dispose() = restore()
}

/** 覆盖全部消息类型（文字、图片、文件、引用、混排、语音、表情、卡片、视频、合并转发等）的消息外时间与顶部时间条折叠。 */
fun messageTimestamps() {
    val component = cls("com.tencent.mobileqq.aio.msglist.holder.component.c")
    val slot = component.getMethod("i1")
    val msgItem = cls("com.tencent.mobileqq.aio.msglist.holder.component.BaseContentComponent").getMethod("M1")
    val dataType = cls("com.tencent.aio.data.msglist.a")
    val vb = cls("com.tencent.mobileqq.aio.msglist.holder.AIOBubbleMsgItemVB")
    val vbTemplate = vb.getDeclaredField("d").apply { isAccessible = true }
    val templateClass = cls("com.tencent.mobileqq.aio.msglist.holder.template.n")
    val tplContent = templateClass.getDeclaredMethod("b")
    val tplReceiver = cls("com.tencent.mobileqq.aio.msglist.holder.template.g")
    val tplSender = cls("com.tencent.mobileqq.aio.msglist.holder.template.l")
    fun bindSlot(slotView: android.view.ViewGroup, item: Any?, arkCard: Boolean = false) {
        val rec = msgRecordOf(item)
        val time = rec?.get("msgTime") as? Long ?: 0L
        val self = isSelfMsgOf(item)
        externalStamps.getOrPut(slotView) { ExternalStamp(slotView) }.also {
            it.seconds = time
            it.self = self
            it.uin = (rec?.get("senderUin") as? Number)?.toLong() ?: 0L
            it.seq = (rec?.get("msgSeq") as? Number)?.toLong() ?: 0L
            it.keepWidth = arkCard
            it.apply()
        }
    }
    for (name in CONTENT_COMPONENTS) {
        val bind = cls(name).getDeclaredMethod("d1", Integer.TYPE, dataType, List::class.java)
        hook(bind, gated = false) { chain ->
            val previousSlot = runCatching { slot.invoke(chain.thisObject) as? android.view.ViewGroup }.getOrNull()
            // 先撤掉上一轮标签与布局覆盖，再让 QQ 重新绑定；这样原生更新不会被我们自己的
            // WRAP_CONTENT / gravity / 时间标签兄弟节点污染。
            previousSlot?.let { externalStamps[it]?.restore() }
            chain.proceed().also {
                val slotView = runCatching { slot.invoke(chain.thisObject) as? android.view.ViewGroup }.getOrNull() ?: return@also
                val item = chain.args.getOrNull(1) ?: runCatching { msgItem.invoke(chain.thisObject) }.getOrNull()
                bindSlot(slotView, item, arkCard = name.endsWith(".AIOArkContentComponent"))
            }
        }
    }
    hook(vb.method("k1"), gated = false) { chain ->
        val beforeTemplate = runCatching { vbTemplate.get(chain.thisObject) }.getOrNull()
        if (beforeTemplate != null && (tplReceiver.isInstance(beforeTemplate) || tplSender.isInstance(beforeTemplate))) {
            runCatching { tplContent.invoke(beforeTemplate) as? android.view.ViewGroup }.getOrNull()
                ?.let { externalStamps[it]?.restore() }
        }
        chain.proceed().also {
            if (!vb.isInstance(chain.thisObject)) return@also
            val tpl = runCatching { vbTemplate.get(chain.thisObject) }.getOrNull() ?: return@also
            if (!tplReceiver.isInstance(tpl) && !tplSender.isInstance(tpl)) return@also
            val slotView = runCatching { tplContent.invoke(tpl) as? android.view.ViewGroup }.getOrNull() ?: return@also
            bindSlot(slotView, chain.args.getOrNull(1))
        }
    }
    val topStamp = cls("com.tencent.mobileqq.aio.msglist.holder.component.timestamp.AIOTimestampComponent")
        .getDeclaredMethod("d1", Integer.TYPE, dataType, List::class.java)
    hook(topStamp, gated = false) { chain ->
        val view = runCatching { slot.invoke(chain.thisObject) as? View }.getOrNull()
        // 先把我们隐藏的时间条还原给 QQ，再让 QQ 完成本轮 bind；否则 QQ 在功能开启期间
        // 把原生时间条改成 GONE/VISIBLE 时，我们只看到覆盖后的 GONE，原生状态就会丢失。
        if (view != null && timestampSlots.containsKey(view)) {
            view.visibility = timestampSlots[view] ?: view.visibility
        }
        try {
            chain.proceed()
        } finally {
            // 首次 bind 时 slot 可能尚未创建；必须在原生 bind 后重新取一次，才能隐藏新生成的时间条。
            val boundView = runCatching { slot.invoke(chain.thisObject) as? View }.getOrNull() ?: view
            if (view != null && view !== boundView) timestampSlots.remove(view)
            boundView?.let {
                if (on("消息时间")) {
                    timestampSlots[it] = it.visibility
                    it.visibility = View.GONE
                } else {
                    timestampSlots.remove(it)
                }
            }
        }
    }
}

private val inAioAvatarLoad = ThreadLocal<Boolean>()
private val inAioAvatarDraw = ThreadLocal<Boolean>()
private val aioAvatarOptions: MutableSet<Any> = java.util.Collections.synchronizedSet(
    java.util.Collections.newSetFromMap(WeakHashMap())
)
private val aioProDrawables: MutableSet<Any> = java.util.Collections.synchronizedSet(
    java.util.Collections.newSetFromMap(WeakHashMap())
)
/**
 * 头像该是什么形状。抽成不碰 View 的纯函数，因为「关掉开关之后能不能变回圆的」这件事
 * 只有它能给出判据：JVM 上 View 全是桩，写进 apply() 里就再也测不到。
 *
 * 回溯表（nativeMode=0 表示 QQ 原样没有圆角，圆形是 drawable 自己裁的）：
 *   开关开 → 按百分比给圆角，0% 直角（mode 0），>0 四角等半径（mode 1）。
 *   开关关 + 上一次是「去圆」加载的 → drawable 已经是方图，QQ 原生半径恢复不出圆形，
 *     必须补成 size/2 的圆；否则关掉开关头像直接变方。
 *   开关关 + 没去掉圆 / 原生本来就有圆角 → 原样还回去。
 */
internal data class AvatarShape(val radius: Int, val mode: Int)

internal fun avatarShape(enabled: Boolean, percent: Int, size: Int, nativeRadius: Int, nativeMode: Int,
    loadedNoCircle: Boolean): AvatarShape {
    if (enabled) {
        val radius = avatarCorner(size, percent.coerceIn(0, 50))
        return AvatarShape(radius, if (radius > 0) 1 else 0)
    }
    if (nativeMode == 0 && loadedNoCircle && size > 0) return AvatarShape(size / 2, 1)
    return AvatarShape(nativeRadius, nativeMode)
}

private class AvatarCorners(
    view: View,
    component: Any,
    private var nativeRadius: Int,
    private var nativeMode: Int,
    private val setter: java.lang.reflect.Method,
    private val lastRadiusField: java.lang.reflect.Field?,
    private val loadAvatar: java.lang.reflect.Method,
    private val msgField: java.lang.reflect.Field,
    private val cacheField: java.lang.reflect.Field,
) : View.OnLayoutChangeListener {
    private val view = WeakReference(view)
    private var component = WeakReference(component)
    private val origOutline = view.outlineProvider
    private val origClip = view.clipToOutline
    var loadedNoCircle = false
    var loadedSkipVas = false
    private var appliedEnabled: Boolean? = null
    private var appliedRadius: Int = Int.MIN_VALUE
    private var appliedMode: Int = Int.MIN_VALUE
    private var outlineRadius = 0f
    private val reusableOutline = object : android.view.ViewOutlineProvider() {
        override fun getOutline(v: View, outline: android.graphics.Outline) {
            // 与外接的 radius 同一条算式：用 min 夹住短边的一半，宽高不等的头像不会画出越界的圆角。
            val r = minOf(outlineRadius, v.width / 2f, v.height / 2f)
            outline.setRoundRect(0, 0, v.width, v.height, r)
        }
    }

    private fun currentPercent(): Int =
        (store()?.getInt(AVATAR_RADIUS, Miuix.AVATAR_RADIUS_PERCENT) ?: Miuix.AVATAR_RADIUS_PERCENT)
            .coerceIn(0, AVATAR_RADIUS_FULL)

    /**
     * 记下「刚完成的那次加载用的是哪套参数」。只在该加载真的发生了（[inAioAvatarLoad] 为真）时写：
     * 原来写这两行的是 syncView 里两支复制粘贴，且不看加载是否发生——绑定/复用时也会把
     * 「没重载过」标成「重载过」，于是关掉开关后头像留在方图+方框。
     */
    /**
     * 同一个 View 被回收给另一条消息时，组件与原生的半径都会换人。
     * 原来这两样是构造时一次读死的：列表一滚，头像仍按**上一条消息**的组件重新加载，
     * 于是出现「头像变成别人的/一直不刷新」。换绑同时把已应用记账清零，逼下一帧重算。
     */
    fun rebind(comp: Any, radius: Int, mode: Int) {
        if (component.get() === comp && nativeRadius == radius && nativeMode == mode) return
        component = WeakReference(comp)
        nativeRadius = radius
        nativeMode = mode
        appliedEnabled = null
        loadedNoCircle = false
        loadedSkipVas = false
    }

    fun markLoaded() {
        if (inAioAvatarLoad.get() != true) return
        loadedNoCircle = on("头像圆角")
        loadedSkipVas = loadedNoCircle && avatarCornerActive(currentPercent())
    }

    /**
     * 让 QQ 用「不去圆」的图重新加载一次。原来两个 loaded 标志在 invoke 之前就写，
     * invoke 抛异常被 runCatching 吞掉时，标志已经是新值 → 之后的 apply 都以为加载过了，
     * 再也不会重试；头像停在「圆图 + 外接方框圆角」，四角露出底色。现在成功才记账。
     */
    private fun reload(wantNoCircle: Boolean, wantSkipVas: Boolean) {
        val v = view.get() ?: return
        val comp = component.get() ?: return
        runCatching {
            val item = msgField.get(comp) ?: return
            cacheField.set(comp, null)
            loadAvatar.invoke(comp, v.context, item)
            cacheField.get(comp)?.let { aioAvatarOptions.add(it) }
            loadedNoCircle = wantNoCircle
            loadedSkipVas = wantSkipVas
        }.onFailure { log("头像重新加载失败，保持原图并下轮重试", it) }
    }

    fun apply(enabled: Boolean = on("头像圆角"), allowReload: Boolean = true, fromDraw: Boolean = false) {
        val v = view.get() ?: return
        val percent = currentPercent()
        val wantNoCircle = enabled
        val wantSkipVas = enabled && avatarCornerActive(percent)
        if (allowReload && !fromDraw && inAioAvatarLoad.get() != true &&
            (wantNoCircle != loadedNoCircle || wantSkipVas != loadedSkipVas)) {
            reload(wantNoCircle, wantSkipVas)
        }
        val size = avatarSize(v)
        val target = avatarShape(enabled, percent, size, nativeRadius, nativeMode, loadedNoCircle)
        val curRadius = v.get("mRadius") as? Int
        val curMode = v.get("mRoundMode") as? Int
        if (appliedEnabled == enabled && appliedRadius == target.radius && appliedMode == target.mode &&
            curRadius == target.radius && curMode == target.mode) {
            return
        }
        appliedEnabled = enabled
        appliedRadius = target.radius
        appliedMode = target.mode
        runCatching { lastRadiusField?.setInt(v, -1) }
        setter.invoke(v, target.radius, target.mode)
        if (enabled && target.radius > 0) {
            outlineRadius = target.radius.toFloat()
            if (v.outlineProvider !== reusableOutline) v.outlineProvider = reusableOutline else v.invalidateOutline()
            if (!v.clipToOutline) v.clipToOutline = true
        } else {
            if (v.outlineProvider !== origOutline) v.outlineProvider = origOutline
            if (v.clipToOutline != origClip) v.clipToOutline = origClip
        }
        if (!fromDraw) v.invalidate()
    }

    override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
        if (r - l == or - ol && b - t == ob - ot && appliedEnabled != null) return
        apply(allowReload = false)
    }

    fun dispose() { apply(false, allowReload = false); view.get()?.removeOnLayoutChangeListener(this) }
}

/** 头像边长：先看实际布局，退到测量值，再退到 LayoutParams，最后按 QQ 默认 37dp。 */
private fun avatarSize(v: View): Int = minOf(v.width, v.height).takeIf { it > 0 }
    ?: minOf(v.measuredWidth, v.measuredHeight).takeIf { it > 0 }
    ?: v.layoutParams?.let { minOf(it.width, it.height) }?.takeIf { it > 0 }
    ?: (Miuix.AVATAR_QQ_DEFAULT_DP * v.dp).toInt()

private val corners = WeakHashMap<View, AvatarCorners>()
fun customAvatarCorners() {
    val type = cls("com.tencent.mobileqq.aio.msglist.holder.component.avatar.AIOAvatarContentComponent")
    val msgItemType = cls("com.tencent.mobileqq.aio.msg.AIOMsgItem")
    val image = type.getDeclaredMethod("C1").apply { isAccessible = true }
    val loadAvatar = type.getDeclaredMethod("K1", android.content.Context::class.java, msgItemType).apply { isAccessible = true }
    val defaultFace = type.getDeclaredMethod("D1").apply { isAccessible = true }
    val msgField = type.getDeclaredField("i").apply { isAccessible = true }
    val cacheField = type.getDeclaredField("m").apply { isAccessible = true }
    val roundRectView = cls("com.tencent.qqnt.base.widget.RoundRectImageView")
    val setter = roundRectView.getDeclaredMethod("setCornerRadiusAndMode", Integer.TYPE, Integer.TYPE)
    val lastRadiusField = runCatching { roundRectView.getDeclaredField("mLastRadius").apply { isAccessible = true } }.getOrNull()
    val roundRectDraw = roundRectView.getDeclaredMethod("draw", Canvas::class.java)
    val metaBuilder = cls("com.tencent.qqnt.avatar.meta.b\$a")
    val metaCircle = metaBuilder.getDeclaredMethod("m", java.lang.Boolean.TYPE)
    val metaPutExtra = metaBuilder.getDeclaredMethod("a", String::class.java, Any::class.java)
    val metaExtras = runCatching { metaBuilder.getDeclaredMethod("e").apply { isAccessible = true } }.getOrNull()
    val metaBuild = metaBuilder.getDeclaredMethod("b")
    val optionBuilder = cls("com.tencent.qqnt.avatar.b\$a")
    val optionBuild = optionBuilder.getDeclaredMethod("a")
    val optionVas = optionBuilder.getDeclaredMethod("i", cls("com.tencent.qqnt.avatar.i"))
    val engineClass = cls("com.tencent.qqnt.avatar.impl.engine.a")
    val engineOptionField = engineClass.getDeclaredField("a").apply { isAccessible = true }
    val engineLoadC = engineClass.getDeclaredMethod("c", String::class.java, android.content.Context::class.java)
    val engineLoadD = engineClass.getDeclaredMethod("d", String::class.java, android.content.Context::class.java)
    val proParamBuilder = cls("com.tencent.mobileqq.proavatar.e\$a").getDeclaredMethod("a")
    val proParamType = cls("com.tencent.mobileqq.proavatar.e")
    val proCircleField = proParamType.getDeclaredField("p").apply { isAccessible = true }
    val proVasAvatarField = proParamType.getDeclaredField("d").apply { isAccessible = true }
    val proVasFrameField = proParamType.getDeclaredField("f").apply { isAccessible = true }
    val proDrawableClass = cls("com.tencent.mobileqq.proavatar.QQProAvatarDrawable")
    val proDrawableMask = proDrawableClass.getDeclaredMethod(
        "z",
        cls("com.tencent.qqnt.avatar.layer.d"),
        Canvas::class.java,
        android.graphics.Rect::class.java,
        android.graphics.Paint::class.java,
        cls("kotlin.jvm.functions.Function0"),
    ).apply { isAccessible = true }
    val fnInvoke = cls("kotlin.jvm.functions.Function0").getMethod("invoke")
    val circleBitmap = cls("com.tencent.mobileqq.utils.BaseImageUtil").getDeclaredMethod(
        "getCircleFaceBitmap", android.graphics.Bitmap::class.java, Integer.TYPE, Integer.TYPE
    )
    fun syncView(comp: Any) {
        runCatching { cacheField.get(comp) }.getOrNull()?.let { aioAvatarOptions.add(it) }
        val v = image.invoke(comp) as? View ?: return
        (v as? android.widget.ImageView)?.drawable?.let { aioProDrawables.add(it) }
        val existing = corners[v]
        if (existing == null) {
            val state = AvatarCorners(
                v, comp, v.get("mRadius") as Int, v.get("mRoundMode") as Int,
                setter, lastRadiusField, loadAvatar, msgField, cacheField,
            )
            // 这一帧就是 QQ 自己装头像的那一帧：记下「这次加载用的是哪套参数」。
            // 原来这里和下面 existing 那支各抄一遍同样的两行；现在一支写，判据留在类里。
            state.markLoaded()
            corners[v] = state
            v.addOnLayoutChangeListener(state)
            state.apply(allowReload = inAioAvatarLoad.get() != true)
        } else {
            existing.rebind(comp, v.get("mRadius") as Int, v.get("mRoundMode") as Int)
            existing.markLoaded()
            existing.apply(allowReload = false)
        }
    }
    hook(optionBuild, gated = false) { chain ->
        chain.proceed().also { opt ->
            if (inAioAvatarLoad.get() == true && opt != null) aioAvatarOptions.add(opt)
        }
    }
    for (m in listOf(engineLoadC, engineLoadD)) {
        hook(m, gated = false) { chain ->
            val opt = runCatching { engineOptionField.get(chain.thisObject) }.getOrNull()
            val isAio = inAioAvatarLoad.get() == true || (opt != null && opt in aioAvatarOptions)
            if (!isAio) chain.proceed()
            else {
                val prev = inAioAvatarLoad.get()
                inAioAvatarLoad.set(true)
                try {
                    chain.proceed().also { d -> if (d != null) aioProDrawables.add(d) }
                } finally {
                    if (prev == null) inAioAvatarLoad.remove() else inAioAvatarLoad.set(prev)
                }
            }
        }
    }
    for (name in listOf("onUpdate", "C", "x")) {
        proDrawableClass.declaredMethods.filter { it.name == name }.forEach { m ->
            hook(m.apply { isAccessible = true }, gated = false) { chain ->
                val isAio = inAioAvatarLoad.get() == true || (chain.thisObject != null && chain.thisObject in aioProDrawables)
                if (!isAio) chain.proceed()
                else {
                    val prev = inAioAvatarLoad.get()
                    inAioAvatarLoad.set(true)
                    try {
                        chain.proceed()
                    } finally { if (prev == null) inAioAvatarLoad.remove() else inAioAvatarLoad.set(prev) }
                }
            }
        }
    }
    hook(metaPutExtra, gated = false) { chain ->
        if (inAioAvatarLoad.get() == true && on("头像圆角") &&
            avatarCornerActive(store()?.getInt(AVATAR_RADIUS, Miuix.AVATAR_RADIUS_PERCENT) ?: Miuix.AVATAR_RADIUS_PERCENT) &&
            chain.args.getOrNull(0) == "vas_special_shape_mask"
        ) chain.thisObject else chain.proceed()
    }
    // 普通聊天（J1=false）K1 走 FaceDrawableEngine（协程工作线程）默认裁成 360° 圆形；开启头像圆角时切到 _no_circle 并清除 vas_special_shape_mask，交给 RoundRectImageView 裁剪。
    hook(metaBuild, gated = false) { chain ->
        if (inAioAvatarLoad.get() == true && on("头像圆角")) {
            metaCircle.invoke(chain.thisObject, false)
            if (avatarCornerActive(store()?.getInt(AVATAR_RADIUS, Miuix.AVATAR_RADIUS_PERCENT) ?: Miuix.AVATAR_RADIUS_PERCENT)) {
                (runCatching { metaExtras?.invoke(chain.thisObject) as? MutableMap<*, *> }.getOrNull())
                    ?.remove("vas_special_shape_mask")
            }
        }
        chain.proceed()
    }
    hook(proParamBuilder, gated = false) { chain ->
        chain.proceed().also { bean ->
            if (inAioAvatarLoad.get() == true && on("头像圆角") && bean != null) {
                val pct = (store()?.getInt(AVATAR_RADIUS, Miuix.AVATAR_RADIUS_PERCENT) ?: Miuix.AVATAR_RADIUS_PERCENT).coerceIn(0, 50)
                proCircleField.setBoolean(bean, false)
                if (avatarCornerActive(pct)) {
                    proVasAvatarField.setBoolean(bean, false)
                    proVasFrameField.setBoolean(bean, false)
                }
            }
        }
    }
    hook(optionVas, gated = false) { chain ->
        if (inAioAvatarLoad.get() == true && on("头像圆角") &&
            avatarCornerActive(store()?.getInt(AVATAR_RADIUS, Miuix.AVATAR_RADIUS_PERCENT) ?: Miuix.AVATAR_RADIUS_PERCENT)) {
            chain.proceed(arrayOf<Any?>(null))
        } else chain.proceed()
    }
    hook(circleBitmap, gated = false) { chain ->
        if (inAioAvatarLoad.get() == true && on("头像圆角")) chain.getArg(0) else chain.proceed()
    }
    hook(roundRectDraw, gated = false) { chain ->
        val state = corners[chain.thisObject]
        if (state == null) chain.proceed()
        else {
            state.apply(allowReload = false, fromDraw = true)
            val prev = inAioAvatarDraw.get()
            inAioAvatarDraw.set(true)
            try { chain.proceed() } finally { if (prev == null) inAioAvatarDraw.remove() else inAioAvatarDraw.set(prev) }
        }
    }
    hook(proDrawableMask, gated = false) { chain ->
        if (inAioAvatarDraw.get() == true && on("头像圆角") &&
            avatarCornerActive(store()?.getInt(AVATAR_RADIUS, Miuix.AVATAR_RADIUS_PERCENT) ?: Miuix.AVATAR_RADIUS_PERCENT)) {
            chain.args.getOrNull(4)?.let { fnInvoke.invoke(it) }
            null
        } else chain.proceed()
    }
    hook(defaultFace, gated = false) { chain ->
        val prev = inAioAvatarLoad.get()
        inAioAvatarLoad.set(true)
        try { chain.proceed() } finally { if (prev == null) inAioAvatarLoad.remove() else inAioAvatarLoad.set(prev) }
    }
    hook(loadAvatar, gated = false) { chain ->
        val prev = inAioAvatarLoad.get()
        inAioAvatarLoad.set(true)
        try {
            chain.proceed().also { syncView(chain.thisObject) }
        } finally { if (prev == null) inAioAvatarLoad.remove() else inAioAvatarLoad.set(prev) }
    }
    hook(type.getDeclaredMethod("d1", Integer.TYPE, cls("com.tencent.aio.data.msglist.a"), List::class.java), gated = false) { chain ->
        chain.proceed().also { syncView(chain.thisObject) }
    }
}

fun refreshMessageStyle() {
    externalStamps.values.toList().forEach { it.apply() }
    timestampSlots.entries.toList().forEach { (slot, saved) ->
        if (!slot.isAttachedToWindow) timestampSlots.remove(slot)
        else slot.visibility = if (on("消息时间")) View.GONE else saved
    }
    corners.values.toList().forEach { it.apply() }
    refreshMentionSpans()
    refreshChatLayout()
}
fun resetMessageStyle() {
    externalStamps.values.toList().forEach { it.dispose() }; externalStamps.clear()
    timestampSlots.entries.toList().forEach { (slot, saved) -> slot.visibility = saved }; timestampSlots.clear()
    corners.values.toList().forEach { it.dispose() }; corners.clear()
    resetMentionSpans()
    inAioAvatarLoad.remove(); inAioAvatarDraw.remove()
    aioAvatarOptions.clear(); aioProDrawables.clear()
}
