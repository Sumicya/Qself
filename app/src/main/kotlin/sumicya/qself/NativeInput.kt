// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.animation.ValueAnimator
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.EditText
import android.widget.RelativeLayout
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** 只分配现有按钮之外的剩余空隙，不改按钮宽度/weight，不挤掉原生触摸区。 */
internal fun inputButtonGap(available: Int, occupied: Int, count: Int, desired: Int): Int =
    if (count < 2) 0 else minOf(desired, ((available - occupied) / (count - 1)).coerceAtLeast(0))

/** 开关开着就套上、关着就还原。原来这九处各写一遍三元，条件还各不相同。 */
private fun InputDecoration.sync(on: Boolean) = if (on) apply() else restore()

/** 取（或建）这个 View 的装饰账并按开关节流。十一处调用点原来都是「getOrPut 再三元」两行。 */
internal fun decorate(v: View, hide: Boolean = false, pillOnly: Boolean = false) {
    inputDecorations.getOrPut(v) { InputDecoration(v, hide) }.sync(if (pillOnly) on("输入栏药丸") else inputStyled())
}


internal class InputDecoration(view: View, private val hide: Boolean = false) {
    private val view = WeakReference(view)
    private val background = view.background
    private val foreground = view.foreground
    private val visibility = view.visibility
    // 记下「这一路自己动过没有」。restore 只还自己动过的那几项，坐标、着色同理。
    private var cleared = false
    private var hidden = false
    fun apply() { view.get()?.let {
        if (hide) { if (it.visibility == View.VISIBLE) { it.visibility = View.INVISIBLE; hidden = true } }
        else {
            if (it.background != null) { it.background = null; cleared = true }
            if (it.foreground != null) { it.foreground = null; cleared = true }
        }
    } }
    fun restore() {
        if (!cleared && !hidden) return
        view.get()?.let {
            if (cleared) { it.background = background; it.foreground = foreground; cleared = false }
            if (hidden) { it.visibility = visibility; hidden = false }
        }
    }
}

internal class SendButtonPill(view: View) {
    private val view = WeakReference(view)
    private val outline = view.outlineProvider
    private val clip = view.clipToOutline
    private val origTextColor = (view as? android.widget.TextView)?.currentTextColor
    private val shape = capsule()
    private val origRadii = WeakHashMap<Any, Float>()
    private var lastAppliedHeight = -1
    private var lastAppliedBg: android.graphics.drawable.Drawable? = null
    fun apply() {
        val v = view.get() ?: return
        var dirty = false
        if (v.outlineProvider !== shape) { v.outlineProvider = shape; dirty = true }
        if (!v.clipToOutline) { v.clipToOutline = true; dirty = true }
        if (v.height != lastAppliedHeight || v.background !== lastAppliedBg) {
            lastAppliedHeight = v.height
            lastAppliedBg = v.background
            val targetRadius = if (v.height > 0) v.height / 2f else Miuix.CARD_DP * v.dp
            updateSmoothRadii(v.background, targetRadius)
            dirty = true
        }
        if (v is android.widget.TextView && night()) {
            // 输入框里的字跟气泡一样走 onSurface：写死纯白在浅色玻璃上会看不见。
            val onSurface = Palette.roles().onSurface
            if (v.currentTextColor != onSurface) { v.setTextColor(onSurface); dirty = true }
        }
        if (dirty) {
            v.invalidateOutline()
            v.invalidate()
        }
    }
    fun restore() {
        val v = view.get() ?: return
        lastAppliedHeight = -1
        lastAppliedBg = null
        v.outlineProvider = outline
        v.clipToOutline = clip
        if (v is android.widget.TextView && origTextColor != null) v.setTextColor(origTextColor)
        for ((drawable, orig) in origRadii.entries.toList()) {
            if (drawable is android.graphics.drawable.GradientDrawable) {
                drawable.cornerRadius = orig
            } else {
                runCatching { setRadiusMethod?.invoke(drawable, orig) }
            }
        }
        origRadii.clear()
        v.invalidateOutline()
        v.invalidate()
    }
    private fun updateSmoothRadii(drawable: android.graphics.drawable.Drawable?, radius: Float) {
        if (drawable == null) return
        if (drawable is android.graphics.drawable.GradientDrawable) {
            if (!origRadii.containsKey(drawable)) origRadii[drawable] = drawable.cornerRadius
            if (drawable.cornerRadius != radius) drawable.cornerRadius = radius
            return
        }
        val cls = smoothClass
        if (cls != null && cls.isInstance(drawable)) {
            if (!origRadii.containsKey(drawable)) {
                val orig = runCatching { (getRadiusMethod?.invoke(drawable) as? Number)?.toFloat() }.getOrNull() ?: (Miuix.QQ_SMOOTH_R_DP * (view.get()?.dp ?: 3f))
                origRadii[drawable] = orig
            }
            runCatching { setRadiusMethod?.invoke(drawable, radius) }
            return
        }
        if (drawable is android.graphics.drawable.LayerDrawable) {
            for (i in 0 until drawable.numberOfLayers) updateSmoothRadii(drawable.getDrawable(i), radius)
        }
        val state = drawable.constantState as? android.graphics.drawable.DrawableContainer.DrawableContainerState
        if (state != null) {
            state.children?.forEach { child -> updateSmoothRadii(child, radius) }
        }
    }
    companion object {
        private var smoothClass: Class<*>? = null
        private var getRadiusMethod: java.lang.reflect.Method? = null
        private var setRadiusMethod: java.lang.reflect.Method? = null
        fun initSmoothCorner(cls: Class<*>, getter: java.lang.reflect.Method, setter: java.lang.reflect.Method) {
            smoothClass = cls
            getRadiusMethod = getter.apply { isAccessible = true }
            setRadiusMethod = setter.apply { isAccessible = true }
        }
    }
}

private class ButtonMargin(view: View, val params: ViewGroup.MarginLayoutParams) {
    private val view = WeakReference(view)
    private val start = params.marginStart
    private val end = params.marginEnd
    fun apply(gap: Int) {
        val view = view.get() ?: return
        if (view.layoutParams !== params || params.marginStart == gap && params.marginEnd == 0) return
        params.marginStart = gap; params.marginEnd = 0; view.layoutParams = params
    }
    fun restore() { view.get()?.let { if (it.layoutParams === params) {
        params.marginStart = start; params.marginEnd = end; it.layoutParams = params
    } } }
}

internal class NativeInput(edit: EditText, strip: ViewGroup?, sendBtn: View? = null) :
    ViewTreeObserver.OnPreDrawListener, ViewTreeObserver.OnGlobalLayoutListener, View.OnAttachStateChangeListener {
    private var strip = WeakReference(strip)
    private val edit = WeakReference(edit)
    private val background = edit.background
    private val outline = edit.outlineProvider
    private val clip = edit.clipToOutline
    private val origPadding = intArrayOf(edit.paddingLeft, edit.paddingTop, edit.paddingRight, edit.paddingBottom)
    private val origParentPadding = (edit.parent as? View)?.let { intArrayOf(it.paddingLeft, it.paddingTop, it.paddingRight, it.paddingBottom) }
    private val origGrandPadding = ((edit.parent as? View)?.parent as? View)?.let { intArrayOf(it.paddingLeft, it.paddingTop, it.paddingRight, it.paddingBottom) }
    /** repositionSafeArea 会把这三层实色底抹掉，原样留着，关开关时还回去，否则输入区变成透明窟窿。 */
    private val origBackgrounds = generateSequence(edit.parent as View?) { (it as? View)?.parent as? View }
        .take(3).map { it.background }.toList()
    private val origTextColor = edit.currentTextColor
    private val origHintColor = edit.currentHintTextColor
    private val originalTranslationZ = edit.translationZ
    private val glass = Glass(edit, Float.MAX_VALUE, kernelSurface = true)
    private val shape = capsule()
    private val margins = WeakHashMap<View, ButtonMargin>()
    /** 键在表里就表示「着色被这一路改过」，值可以是 null（原本就没着色）。一张表顶原来两张。 */
    private val iconTints = WeakHashMap<android.widget.ImageView, android.content.res.ColorStateList?>()
    private val decorations = ArrayList<InputDecoration>()
    private var sendPill: SendButtonPill? = null
    private var applied = false
    private var focused = edit.hasFocus()
    private var focusAnimator: ValueAnimator? = null
    init {
        // 真包布局 r/i/{ez,k_...}.xml：InputLinearLayout 和图标带各有一层实色背景。
        strip?.let {
            decorations.add(InputDecoration(it))
            (it.parent as? View)?.let { p -> decorations.add(InputDecoration(p)) }
        }
        // NT dxg.xml：编辑器父层 inputEditRoot (0x7f0a2b87)、inputRoot (0x7f0a2b9a) 与外层容器均自带不透明背景。
        if (edit.javaClass.name == "com.tencent.mobileqq.aio.input.edit.AIOEditText") {
            (edit.parent as? ViewGroup)?.let { parent ->
                // 往上三层，前两层无条件，第三层只认这三种容器。
                generateSequence(parent as View?) { (it as? View)?.parent as? View }.take(3).forEachIndexed { i, v ->
                    if (i < 2 || v.id == 0x7f0a2b81 || v.javaClass.name.endsWith("ConstraintLayout") || v.javaClass.name.endsWith("LinearLayout")) {
                        decorations.add(InputDecoration(v))
                    }
                }
                if (sendBtn == null) {
                    val foundSend = (0 until parent.childCount).map(parent::getChildAt)
                        .firstOrNull { it.javaClass.name == "com.tencent.mobileqq.aio.input.AIOInputSendBtn" || it.id == 0x7f0a61c0 || it.id == 0x7f0a6298 }
                        ?: ((parent.parent as? ViewGroup)?.findViewById(0x7f0a6298))
                    foundSend?.let { sendPill = SendButtonPill(it) }
                }
            }
        }
        if (sendBtn != null) sendPill = SendButtonPill(sendBtn)
        val row = generateSequence(edit.parent as? ViewGroup) { it.parent as? ViewGroup }
            .take(4).firstOrNull { it.javaClass.name.endsWith(".InputLinearLayout") }
        if (row != null) {
            generateSequence(edit.parent as? ViewGroup) { it.parent as? ViewGroup }
                .takeWhile { it !== row.parent }.forEach { decorations.add(InputDecoration(it)) }
            // 只处理明确与输入行对齐的 QQBlurView；不清整页聊天背景，不碰内容/回复面板。
            (row.parent as? ViewGroup)?.let { parent -> for (i in 0 until parent.childCount) {
                val view = parent.getChildAt(i)
                val lp = view.layoutParams as? RelativeLayout.LayoutParams ?: continue
                if (view.javaClass.name.endsWith(".QQBlurView") && row.id != View.NO_ID &&
                    lp.rules[RelativeLayout.ALIGN_TOP] == row.id && lp.rules[RelativeLayout.ALIGN_PARENT_BOTTOM] != 0)
                    decorations.add(InputDecoration(view, true))
            } }
        }
        edit.viewTreeObserver.addOnPreDrawListener(this)
        edit.viewTreeObserver.addOnGlobalLayoutListener(this)
        edit.addOnAttachStateChangeListener(this)
    }
    fun attachStrip(view: ViewGroup) {
        if (strip.get() !== view) {
            strip = WeakReference(view)
            decorations.add(InputDecoration(view))
            (view.parent as? View)?.let { p -> decorations.add(InputDecoration(p)) }
        }
    }
    fun attachSendButton(view: View) {
        if (sendPill == null) sendPill = SendButtonPill(view)
    }
    private fun brightenIconsIn(group: ViewGroup?, dark: Boolean) {
        if (group == null) return
        val brightTint = android.content.res.ColorStateList.valueOf(Palette.roles().onSurface)
        fun walk(v: View) {
            if (v is android.widget.ImageView) {
                if (!iconTints.containsKey(v)) iconTints[v] = v.imageTintList
                val want = if (dark) brightTint else iconTints[v]
                if (v.imageTintList != want) v.imageTintList = want
            } else if (v is ViewGroup && (v as View) !== edit.get()) {
                for (i in 0 until v.childCount) v.getChildAt(i)?.let(::walk)
            }
        }
        walk(group)
    }
    private fun repositionSafeArea(edit: EditText) {
        val dp = edit.dp
        // 去掉底部实色安全区背景后重定位输入行与聊天列表，使胶囊输入框、发送按钮和底部快捷栏悬浮在滚动消息流之上并留出底部安全间距。
        val parent = edit.parent as? ViewGroup
        if (parent != null) {
            if (parent.background != null) parent.background = null
            val padH = (Miuix.GAP_S * dp).toInt()
            val padV = (Miuix.GAP_XS * dp).toInt()
            val pl = maxOf(origParentPadding?.get(0) ?: 0, padH)
            val pt = maxOf(origParentPadding?.get(1) ?: 0, padV)
            val pr = maxOf(origParentPadding?.get(2) ?: 0, padH)
            val pb = maxOf(origParentPadding?.get(3) ?: 0, padV)
            if (parent.paddingLeft != pl || parent.paddingTop != pt || parent.paddingRight != pr || parent.paddingBottom != pb) {
                parent.setPadding(pl, pt, pr, pb)
            }
            (parent.parent as? ViewGroup)?.let { inputRoot ->
                if (inputRoot.background != null) inputRoot.background = null
                (inputRoot.parent as? ViewGroup)?.let { outer -> if (outer.background != null) outer.background = null }
                val stripView = strip.get()
                val shortcutHidden = on("输入区按导航栏留白") || stripView == null || stripView.visibility != View.VISIBLE || stripView.height <= 0
                val navBottom = runCatching {
                    edit.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.navigationBars())?.bottom ?: 0
                }.getOrDefault(0)
                val imeBottom = runCatching {
                    edit.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.ime())?.bottom ?: 0
                }.getOrDefault(0)
                val safeBottom = if (imeBottom > 0) (Miuix.GAP_XS * dp).toInt()
                else if (shortcutHidden) maxOf(navBottom, (Miuix.GAP_S * dp).toInt())
                else (origGrandPadding?.get(3) ?: 0)
                val gpl = origGrandPadding?.get(0) ?: inputRoot.paddingLeft
                val gpt = origGrandPadding?.get(1) ?: inputRoot.paddingTop
                val gpr = origGrandPadding?.get(2) ?: inputRoot.paddingRight
                if (inputRoot.paddingBottom != safeBottom) {
                    inputRoot.setPadding(gpl, gpt, gpr, safeBottom)
                }
            }
        }
        msgListUnderScrolls.values.toList().forEach { it.sync() }
    }
    fun sync() {
        val edit = edit.get() ?: return
        if (!on("输入栏药丸")) { restore(); return }
        decorations.forEach { it.apply() }
        if (edit.background !== glass) edit.background = glass
        if (edit.outlineProvider !== shape) edit.outlineProvider = shape
        if (!edit.clipToOutline) edit.clipToOutline = true
        val minPadH = (Miuix.INPUT_PAD_X_DP * edit.dp).toInt()
        val padL = maxOf(origPadding[0], minPadH)
        val padR = maxOf(origPadding[2], minPadH)
        if (edit.paddingLeft != padL || edit.paddingRight != padR) {
            edit.setPadding(padL, origPadding[1], padR, origPadding[3])
        }
        val dark = night()
        if (dark) {
            // 正文 onSurface、占位 onSurfaceVariant：MD3 里这两级就是「主文字/次文字」。
            val wantText = Palette.roles().onSurface
            val wantHint = Palette.roles().onSurfaceVariant
            if (edit.currentTextColor != wantText) edit.setTextColor(wantText)
            if (edit.currentHintTextColor != wantHint) edit.setHintTextColor(wantHint)
        }
        brightenIconsIn((edit.parent as? ViewGroup)?.parent as? ViewGroup ?: edit.parent as? ViewGroup, dark)
        brightenIconsIn(strip.get(), dark)
        repositionSafeArea(edit)
        sendPill?.apply()
        glass.sync()
        val focus = edit.hasFocus()
        if (!applied || focused != focus) {
            focused = focus; focusAnimator?.cancel()
            val target = originalTranslationZ + if (focus) Miuix.GAP_HAIR * edit.dp else 0f
            if (!ValueAnimator.areAnimatorsEnabled()) edit.translationZ = target
            else focusAnimator = ValueAnimator.ofFloat(edit.translationZ, target).apply {
                duration = 140
                addUpdateListener { this@NativeInput.edit.get()?.translationZ = it.animatedValue as Float }
                start()
            }
        }
        if (!applied) { applied = true; onGlobalLayout() }
    }
    /** 量一次浮层上沿并让消息列表重新让位；位置没变就不碰列表，避免每帧触发重排。 */
    private fun syncBottomOverlay(edit: EditText) {
        val rootView = edit.rootView ?: return
        // 只记「浮层从哪一行开始」，不再把键盘开合折成一个 0：键盘弹出时浮层自己上移，
        // 消息区那边按同一套窗口坐标重新量重叠，该让多少就是多少。
        val top = overlayTopInWindowPx(rootView, edit)
        if (top <= 0 || top == aioInputTopY) return
        aioInputTopY = top
        msgListUnderScrolls.values.toList().forEach { it.sync() }
    }
    override fun onGlobalLayout() {
        if (!on("输入栏药丸")) return
        edit.get()?.let {
            repositionSafeArea(it)
            syncBottomOverlay(it)
            val focus = it.hasFocus()
            if (focused != focus) sync()
        }
        sendPill?.apply()
        val strip = strip.get() ?: return
        if (strip.width <= 0) return
        val children = (0 until strip.childCount).map(strip::getChildAt).filter { it.visibility == View.VISIBLE }
        if (children.any { it.width <= 0 }) return
        val gap = inputButtonGap(strip.width - strip.paddingLeft - strip.paddingRight,
            children.sumOf { it.width }, children.size, (Miuix.GAP_S * strip.dp).toInt())
        children.forEachIndexed { index, view ->
            val lp = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return@forEachIndexed
            val state = margins[view]?.takeIf { it.params === lp } ?: ButtonMargin(view, lp).also { margins[view] = it }
            state.apply(if (index == 0) 0 else gap)
        }
    }
    private fun restore() {
        if (!applied) return
        focusAnimator?.cancel(); focusAnimator = null
        if (aioInputTopY != 0) {
            aioInputTopY = 0
            msgListUnderScrolls.values.toList().forEach { it.sync() }
        }
        edit.get()?.let {
            // 三层父容器：背景与 padding 一起还，两件事原来写在两个地方，容易漏一边。
            val pads = listOf(origParentPadding, origGrandPadding)
            generateSequence(it.parent as View?) { v -> v.parent as? View }.take(3).toList()
                .forEachIndexed { i, v ->
                    v.background = origBackgrounds.getOrNull(i)
                    pads.getOrNull(i)?.let { pad -> v.setPadding(pad[0], pad[1], pad[2], pad[3]) }
                }
            it.background = background; it.outlineProvider = outline; it.clipToOutline = clip
            it.setPadding(origPadding[0], origPadding[1], origPadding[2], origPadding[3])
            it.setTextColor(origTextColor)
            it.setHintTextColor(origHintColor)
            it.translationZ = originalTranslationZ
        }
        iconTints.forEach { (iv, tint) -> iv.imageTintList = tint }
        iconTints.clear()
        msgListUnderScrolls.values.toList().forEach { it.sync() }
        sendPill?.restore()
        decorations.forEach { it.restore() }
        margins.values.forEach { it.restore() }; margins.clear()
        applied = false
    }
    override fun onPreDraw(): Boolean {
        if (on("输入栏药丸")) glass.sync()
        return true
    }
    /**
     * 两个监听挂在 ViewTreeObserver 上，脱离就摘、挂回就补；AttachState 那条**只能在 dispose 摘**，
     * 因为它是唯一能把本实例叫醒的通知，先摘掉就永远收不到「挂回」，药丸、玻璃、图标着色定格在脱离那一刻。
     */
    /** 同 MsgListUnderScroll：记 observer 本体，换代才能重挂。 */
    private var watchingOn: ViewTreeObserver? = null
    private fun watch(start: Boolean) {
        val v = edit.get()?.viewTreeObserver ?: return
        if (!v.isAlive) return
        val old = watchingOn
        if (start && old === v) return
        old?.takeIf { it.isAlive }?.let { it.removeOnPreDrawListener(this); it.removeOnGlobalLayoutListener(this) }
        if (start) { v.addOnPreDrawListener(this); v.addOnGlobalLayoutListener(this); watchingOn = v } else watchingOn = null
    }
    fun detach() { restore(); watch(false) }
    override fun onViewAttachedToWindow(view: View) { watch(true); sync() }
    override fun onViewDetachedFromWindow(view: View) = detach()
    fun dispose() {
        detach(); glass.dispose()
        edit.get()?.let { it.removeOnAttachStateChangeListener(this); inputs.remove(it) }
    }
}

