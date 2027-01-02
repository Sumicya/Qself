// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.EditText
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** 不搬移、不隐藏输入或按钮；玻璃只覆盖真实 EditText，不再给整个按钮父框铺底。 */
/** 「输入区被接管」这一个判断散在十来处，改一个开关要改十处；收成一条。 */
internal fun inputStyled(inputPillOn: Boolean, glassBarOn: Boolean): Boolean = inputPillOn || glassBarOn
internal fun inputStyled() = inputStyled(on("输入栏药丸"), on("玻璃底栏"))

/** 快捷栏胶囊只跟随「输入栏药丸」，输入区背景和面板玻璃跟随两项输入样式的总开关。 */
internal fun inputDecorationEnabled(pillOnly: Boolean, inputPillOn: Boolean, glassBarOn: Boolean): Boolean =
    if (pillOnly) inputPillOn else inputStyled(inputPillOn, glassBarOn)

internal val inputs = WeakHashMap<EditText, WeakReference<NativeInput>>()
internal val inputDecorations = WeakHashMap<View, InputDecoration>()
internal val msgListUnderScrolls = WeakHashMap<ViewGroup, MsgListUnderScroll>()

/** 活着的 NativeInput。五处「先 mapNotNull 再去重引用」收成这一条，免得每处各写一遍。 */
internal fun liveInputs() = inputs.values.mapNotNull { it.get() }

@Volatile
internal var aioInputTopY = 0

/**
 * 消息列表底部要留多少：列表底边被浮层盖住的部分，再加一段呼吸间距。
 *
 * 两个数都是窗口坐标，所以键盘弹出、面板展开、浮层整体上移时，量出来的重叠自己就跟着变，
 * 不需要「键盘开着就按 0 算」这类分支 —— 那个分支在真机上正好把最后一条消息摁进输入栏。
 * 浮层完全在列表下方（没重叠）时返回 0；量到 0 或负数（还没布局完）也返回 0，宁可不动。
 */
internal fun listBottomInsetPx(listBottomY: Int, overlayTopY: Int, gapPx: Int, maxPx: Int): Int {
    if (listBottomY <= 0 || overlayTopY <= 0 || maxPx <= 0) return 0
    val overlap = listBottomY - overlayTopY
    if (overlap <= 0) return 0
    return (overlap + gapPx.coerceAtLeast(0)).coerceIn(0, maxPx)
}

/**
 * 浮层最上沿的窗口 y：从锚点（输入框）往上找真正那一层容器，取最小 y。
 *
 * 这个函数在 onGlobalLayout 里每帧都可能跑，所以两个 IntArray 提到外面复用：
 * 原来每层各 new 两个，最多 6 层就是 14 次分配。root 的窗口位置只取一次，循环里不会变。
 *
 * 共用是安全的：只从主线程的 onGlobalLayout 调用，且 topOf() 是叶子调用（内部不再调 topOf），
 * 拿到的值当场就减掉，不跨调用保存。要在这里加嵌套调用，就得先把数组改回局部。
 */
private val overlayHere = IntArray(2)
private val overlayRoot = IntArray(2)

internal fun overlayTopInWindowPx(root: View, anchor: View): Int {
    if (root.height <= 0) return 0
    root.getLocationInWindow(overlayRoot)
    val rootY = overlayRoot[1]
    fun topOf(v: View): Int {
        v.getLocationInWindow(overlayHere)
        return overlayHere[1] - rootY
    }
    val limit = root.height * 2 / 5
    var top = topOf(anchor)
    var cur: View? = anchor.parent as? View
    var guard = 0
    while (cur != null && cur !== root && guard++ < 6) {
        val h = cur.height
        if (h in 1..limit) top = minOf(top, topOf(cur))
        cur = cur.parent as? View
    }
    return top.coerceAtLeast(0)
}

/**
 * 摘掉一个容器妨碍「内容从底下穿过」的三件东西：clipToPadding / clipChildren / 背景。
 *
 * 这些 setter 即使赋的是同一个值，View 也可能走一遍 requestLayout / invalidate；
 * 而本函数挂在 OnPreDrawListener 上每帧都跑，所以每一项都先判断再写。
 */
private fun ViewGroup.stripChrome() {
    if (clipToPadding) clipToPadding = false
    if (clipChildren) clipChildren = false
    if (background != null) background = null
}

private val panelGlasses = WeakHashMap<View, PanelGlassState>()

private class PanelGlassState(val root: View) : ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
    private val origBg = root.background
    private val glass = Glass(root, Miuix.INPUT_PANEL_R_DP * root.dp, kernelSurface = true)
    init {
        root.viewTreeObserver.addOnPreDrawListener(this)
        root.addOnAttachStateChangeListener(this)
    }
    private val enabled get() = inputStyled()
    fun sync() {
        if (!enabled) { restore(); return }
        if (root.background !== glass) root.background = glass
        glass.sync()
    }
    fun restore() { if (root.background === glass) root.background = origBg }
    /** 脱离只摘 PreDraw；AttachState 留到 dispose，否则挂回来没人通知。 */
    fun detach() {
        restore()
        if (root.viewTreeObserver.isAlive) root.viewTreeObserver.removeOnPreDrawListener(this)
    }
    fun dispose() {
        detach(); glass.dispose()
        root.removeOnAttachStateChangeListener(this)
        panelGlasses.remove(root)
    }
    override fun onPreDraw(): Boolean { if (enabled) glass.sync(); return true }
    override fun onViewAttachedToWindow(v: View) {
        if (root.viewTreeObserver.isAlive) root.viewTreeObserver.addOnPreDrawListener(this)
        sync()
    }
    override fun onViewDetachedFromWindow(v: View) = detach()
}

internal class MsgListUnderScroll(
    val group: ViewGroup,
    val edge: ViewGroup?,
    val refresh: ViewGroup?,
    val recycler: ViewGroup,
) {
    private var savedGroupTop = group.paddingTop.takeIf { it > 0 } ?: recycler.paddingTop
    private var savedGroupBottom = group.paddingBottom.takeIf { it > 0 } ?: recycler.paddingBottom
    private var lastAppliedTop = -1
    private var lastAppliedBottom = -1
    private val origGroupClipToPad = group.clipToPadding
    private val origGroupClipChildren = group.clipChildren
    private val origEdgeClipToPad = edge?.clipToPadding ?: true
    private val origEdgeClipChildren = edge?.clipChildren ?: true
    private val origEdgeI = runCatching { edge?.get("i") as? Int }.getOrNull() ?: 0
    private val origEdgeM = runCatching { edge?.get("m") as? Int }.getOrNull() ?: 0
    private val origEdgeD = runCatching { edge?.get("D") as? Int }.getOrNull() ?: 0
    private val origRefreshClipToPad = refresh?.clipToPadding ?: true
    private val origRefreshClipChildren = refresh?.clipChildren ?: true
    private val origRecyclerClipToPad = recycler.clipToPadding
    private val origRecyclerClipChildren = recycler.clipChildren
    private val origRecyclerTop = recycler.paddingTop
    private val origRecyclerBottom = recycler.paddingBottom
    /** 记着挂在**哪一个** observer 上，而不是「挂过没有」。换代后旧登记失效，boolean 会挡住重挂。 */
    private var watchingOn: ViewTreeObserver? = null
    /** 是否已经接管过这块消息区：没接管过就不要在 restore 里改回别的几何。 */
    private var active = false
    /** 为「从 y=0 铺下来」自己加过的位移，关开关时按这个数还回去。 */
    private var shiftedBy = 0f

    /** 顶栏透明：消息区从窗口最上沿铺下来，滚动时从玻璃胶囊底下穿过；内边距取顶栏真实底边。 */
    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        val started = System.nanoTime()
        try {
            if (inputStyled()) syncGeometry()
        } finally {
            CostMeter.add(COST_LIST, started)
        }
        true
    }

    fun sync() {
        val enabled = inputStyled()
        if (!enabled) {
            restore()
            return
        }
        val gt = group.paddingTop
        val gb = group.paddingBottom
        if (gt > 0) savedGroupTop = gt
        else if (recycler.paddingTop > 0 && recycler.paddingTop != lastAppliedTop) savedGroupTop = recycler.paddingTop
        if (gb > 0) savedGroupBottom = gb
        else if (recycler.paddingBottom > 0 && recycler.paddingBottom != lastAppliedBottom) savedGroupBottom = recycler.paddingBottom
        active = true
        group.stripChrome()
        if (gt != 0 || gb != 0) {
            group.setPadding(group.paddingLeft, 0, group.paddingRight, 0)
        }
        edge?.let { ev ->
            ev.stripChrome()
            // 清零 EdgeTransparentView 的 i / m / D，阻止 drawChild 分配全屏 saveLayer 并用 PorterDuff.Mode.CLEAR 擦除顶部 y=0..238 消息。
            runCatching {
                if ((ev.get("i") as? Int ?: 0) != 0) ev.set("i", 0)
                if ((ev.get("m") as? Int ?: 0) != 0) ev.set("m", 0)
                if ((ev.get("D") as? Int ?: 0) != 0) ev.set("D", 0)
            }
        }
        refresh?.stripChrome()
        recycler.stripChrome()
        watch(true)
        syncGeometry()
    }

    /**
     * 消息区几何：
     *
     * - 状态栏照常显示，消息区不进到它下面：上沿对齐 `topInsetPx()`（状态栏与摄像头挖孔的下沿，
     *   真机 141）。全屏页把它让成 0 时按 0 算，此时列表从窗口最上沿铺下来。
     * - 顶部内边距直接取标题栏真实底边（日志实测 141+99 → 240），减去消息区自己的上沿。
     *   于是消息从胶囊底下滚过，又不和状态栏叠在一起。
     * - 底部内边距 = 列表底边与浮层上沿的重叠量 + 呼吸间距，两边都用窗口坐标，键盘开合不必分支。
     *   真机导出实测：列表 141..1881、浮层顶 1778，重叠 103，加 12 的间距 = 115。
     */
    private fun syncGeometry() {
        if (recycler.height <= 0) return
        val at = IntArray(2) // 每帧取一次窗口坐标；只在本次调用内用，不必留成字段
        if (on("玻璃底栏") && aioHeaderBottom() > 0) {
            group.getLocationInWindow(at)
            val inset = topInsetPx()
            // 还没量到下沿时不要往 y=0 拉：退回 QQ 自己的位置，宁可不动也不要叠进状态栏。
            val want = if (inset > 0) minOf(inset, aioHeaderBottom()) else aioHeaderBottom()
            val delta = at[1] - want
            if (delta != 0) {
                group.translationY -= delta.toFloat()
                shiftedBy += delta.toFloat()
                group.getLocationInWindow(at)
            }
        } else {
            group.getLocationInWindow(at)
        }
        val groupTop = at[1]
        val groupBottom = groupTop + group.height
        val headerBottom = aioHeaderBottom()
        val targetTop = if (on("玻璃底栏") && headerBottom > 0) {
            (headerBottom - groupTop).coerceAtLeast(0)
        } else origRecyclerTop
        val targetBottom = if (inputStyled()) {
            // 浮层上沿与列表底边都取窗口坐标：键盘弹起、面板展开时两边一起动，重叠量自己就对。
            val gap = (Miuix.INPUT_LIST_GAP_DP * group.dp).toInt()
            val cap = group.height * 2 / 5
            maxOf(origRecyclerBottom, listBottomInsetPx(groupBottom, aioInputTopY, gap, cap))
        } else origRecyclerBottom
        if (targetTop != lastAppliedTop || targetBottom != lastAppliedBottom) {
            recordQselfEvent(
                "消息区几何 列表=${groupTop}至${groupBottom} 浮层顶=${aioInputTopY} " +
                    "内边距=上${targetTop}/下${targetBottom}" +
                    if (targetBottom == 0 && aioInputTopY in 1 until groupBottom) " ← 异常：有重叠却没让位" else "",
            )
        }
        lastAppliedTop = targetTop
        lastAppliedBottom = targetBottom
        if (recycler.paddingTop != targetTop || recycler.paddingBottom != targetBottom) {
            recycler.setPadding(recycler.paddingLeft, targetTop, recycler.paddingRight, targetBottom)
        }
    }

    private fun watch(start: Boolean) {
        val vto = group.viewTreeObserver
        if (!vto.isAlive) return
        val old = watchingOn
        if (start && old === vto) return
        old?.takeIf { it.isAlive }?.removeOnPreDrawListener(preDraw)
        watchingOn = if (start) vto.also { it.addOnPreDrawListener(preDraw) } else null
    }
    fun restore() {
        if (!active) return
        active = false
        lastAppliedTop = -1
        lastAppliedBottom = -1
        watch(false)
        if (shiftedBy != 0f) {
            group.translationY -= shiftedBy
            shiftedBy = 0f
        }
        group.clipToPadding = origGroupClipToPad
        group.clipChildren = origGroupClipChildren
        group.setPadding(group.paddingLeft, savedGroupTop, group.paddingRight, savedGroupBottom)
        edge?.let { ev ->
            ev.clipToPadding = origEdgeClipToPad
            ev.clipChildren = origEdgeClipChildren
            runCatching {
                ev.set("i", origEdgeI)
                ev.set("m", origEdgeM)
                ev.set("D", origEdgeD)
            }
        }
        refresh?.let { rf ->
            rf.clipToPadding = origRefreshClipToPad
            rf.clipChildren = origRefreshClipChildren
        }
        recycler.clipToPadding = origRecyclerClipToPad
        recycler.clipChildren = origRecyclerClipChildren
        recycler.setPadding(recycler.paddingLeft, origRecyclerTop, recycler.paddingRight, origRecyclerBottom)
    }
}

/** NT 绑定器直接提供真实 EditText 与发送按钮；发现钩子始终运行，开关只控制样式，关闭时也能登记。 */
fun inputLayout() {
    val adornType = cls("com.tencent.mobileqq.aio.input.adorn.e")
    val adornEdit = adornType.getDeclaredMethod("a")
    val adornSend = adornType.getDeclaredMethod("d")
    val smoothType = cls("com.tencent.qui.smoothcorner.b")
    val smoothGetRadius = smoothType.getDeclaredMethod("e")
    val smoothSetRadius = smoothType.getDeclaredMethod("j", java.lang.Float.TYPE)
    SendButtonPill.initSmoothCorner(smoothType, smoothGetRadius, smoothSetRadius)
    val delegate = cls("com.tencent.mobileqq.aio.input.edit.delegate.InputEditTextVBDelegate")
    val edit = delegate.getDeclaredField("e").apply { isAccessible = true }
    val prepared = delegate.getDeclaredMethod("U", cls("com.tencent.mobileqq.aio.input.adorn.e"))
    hook(prepared, gated = false) { chain -> chain.proceed().also {
        val adorn = chain.args.getOrNull(0)
        val ed = (edit.get(chain.thisObject) as? EditText) ?: runCatching { adorn?.let { adornEdit.invoke(it) as? EditText } }.getOrNull()
        val send = runCatching { adorn?.let { adornSend.invoke(it) as? View } }.getOrNull()
        ed?.let { tgInput(it, sendBtn = send) }
    } }
    val styleDelegate = cls("com.tencent.mobileqq.aio.input.inputbar.compat.b")
    val styleBinding = styleDelegate.getDeclaredField("e").apply { isAccessible = true }
    fun syncCompatDelegate(delegateObj: Any?) {
        refreshInputLayout()
        runCatching { delegateObj?.let { styleBinding.get(it) } }.getOrNull()?.let { adorn ->
            // 两条取编辑器的路都失败时留一行；不然混淆名一换，输入区就静默失去全部样式。
            val ed = runCatching { adornEdit.invoke(adorn) as? EditText }.getOrNull()
                ?: runCatching { adorn.get("b") as? EditText }.getOrNull()
            if (ed == null) log("输入栏编辑器落点缺失：adorn.e#a 与 b 都没拿到 EditText")
            val send = runCatching { adornSend.invoke(adorn) as? View }.getOrNull()
            ed?.let { tgInput(it, sendBtn = send) }
        }
    }
    for (name in listOf("handleUIState", "e", "g", "i", "n")) {
        val ms = styleDelegate.declaredMethods.filter { it.name == name } // 顺序不保证，firstOrNull 拿到哪个是随机的
        if (ms.isEmpty()) log("输入栏同步落点缺失：${styleDelegate.simpleName}#$name")
        for (m in ms) hook(m.apply { isAccessible = true }, gated = false) { chain -> chain.proceed().also { syncCompatDelegate(chain.thisObject) } }
    }
    val sendRadiusCompanion = cls("com.tencent.mobileqq.aio.input.inputbar.compat.e\$b")
    hook(sendRadiusCompanion.getDeclaredMethod("f", android.content.Context::class.java, Integer.TYPE, Integer.TYPE), gated = false) { chain ->
        val orig = chain.proceed()
        if (!on("输入栏药丸")) orig
        else {
            val ctx = chain.args.getOrNull(0) as? android.content.Context
            val h = (chain.args.getOrNull(2) as? Number)?.toInt() ?: 0
            if (h > 0) h / 2
            else if (ctx != null) (18f * ctx.resources.displayMetrics.density).toInt()
            else orig
        }
    }
    val expandable = cls("com.tencent.mobileqq.aio.input.AIOInputExpandableVB")
    val expContainer = expandable.getDeclaredField("e").apply { isAccessible = true }
    val expDivider = expandable.getDeclaredField("f").apply { isAccessible = true }
    val helpParam = cls("com.tencent.mvi.api.help.a")
    fun syncExpandable(vb: Any?) {
        val target = vb ?: return
        val bindingOrView = runCatching { expContainer.get(target) }.getOrNull()
        val rootView = (bindingOrView as? View) ?: runCatching { bindingOrView?.get("a") as? View }.getOrNull()
        rootView?.let { v -> generateSequence(v as View?) { it.parent as? View }.take(2).forEach { decorate(it, pillOnly = true) } }
        for (fieldName in listOf("d", "f")) {
            (runCatching { bindingOrView?.get(fieldName) as? View }.getOrNull())?.let { decorate(it, pillOnly = true) }
        }
        (runCatching { expDivider.get(target) as? View }.getOrNull())?.let { decorate(it, true, pillOnly = true) }
        val ed = runCatching { bindingOrView?.get("c") as? EditText }.getOrNull()
        val send = runCatching { bindingOrView?.get("i") as? View }.getOrNull()
        if (ed != null) tgInput(ed, sendBtn = send)
    }
    for (name in listOf("onCreateView", "handleUIState", "o1", "p1", "f1", "m1")) {
        hookAll(expandable, expandable::isInstance, name) { syncExpandable(it) }
    }
    val topBlur = cls("com.tencent.mobileqq.aio.reserve1.blur.f")
    val topBlurBindingField = topBlur.getDeclaredField("d").apply { isAccessible = true }
    val topBlurViewField = cls("sm1.t").getDeclaredField("a").apply { isAccessible = true }
    // 原来写成 `val dec = decorate(v, true)`：decorate 是 Unit 函数，那个 val 只是把结果接住又扔掉，
    // 读起来像在用它的返回值。三处一起改成直接调用。
    fun syncTopBlur(vb: Any?) {
        val target = vb ?: return
        val binding = runCatching { topBlurBindingField.get(target) }.getOrNull() ?: return
        (runCatching { topBlurViewField.get(binding) as? View }.getOrNull())?.let { decorate(it, true) }
    }
    for (name in listOf("onCreateView", "bindViewAndData", "handleUIState", "d1", "f1", "g1")) {
        hookAll(topBlur, topBlur::isInstance, name) { syncTopBlur(it) }
    }
    val topMask = cls("com.tencent.mobileqq.aio.reserve1.mask.b")
    val topMaskBindingField = topMask.getDeclaredField("d").apply { isAccessible = true }
    val topMaskViewField = cls("sm1.y").getDeclaredField("a").apply { isAccessible = true }
    fun syncTopMask(vb: Any?) {
        val target = vb ?: return
        val binding = runCatching { topMaskBindingField.get(target) }.getOrNull() ?: return
        (runCatching { topMaskViewField.get(binding) as? View }.getOrNull())?.let { decorate(it, true) }
    }
    for (name in listOf("onCreateView", "bindViewAndData", "handleUIState", "e1", "f1", "g1")) {
        hookAll(topMask, topMask::isInstance, name) { syncTopMask(it) }
    }
    val bottomBlur = cls("com.tencent.mobileqq.aio.reserve1.blur.BottomBlurVB")
    val getBottomBlurI1 = runCatching { bottomBlur.getDeclaredMethod("i1").apply { isAccessible = true } }.getOrNull()
    val getBottomBlurK1 = runCatching { bottomBlur.getDeclaredMethod("k1").apply { isAccessible = true } }.getOrNull()
    fun syncBottomBlur(vb: Any?) {
        val target = vb ?: return
        for (getter in listOfNotNull(getBottomBlurI1, getBottomBlurK1)) {
            (runCatching { getter.invoke(target) as? View }.getOrNull())?.let { decorate(it, true) }
        }
    }
    for (name in listOf("onCreateView", "handleUIState", "h1", "j1", "l1", "n1", "e1", "f1", "m1", "o1")) {
        hookAll(bottomBlur, bottomBlur::isInstance, name) { syncBottomBlur(it) }
    }
    val edgeTransparent = cls("com.tencent.mobileqq.aio.widget.EdgeTransparentView")
    for (name in listOf("setTransparentSize", "setPositionAndDrawSize")) {
        edgeTransparent.declaredMethods.filter { it.name == name }.forEach { m ->
            hook(m.apply { isAccessible = true }, gated = false) { chain ->
                chain.proceed().also {
                    val ev = chain.thisObject as? View ?: return@also
                    if (inputStyled()) {
                        runCatching {
                            ev.set("i", 0)
                            ev.set("m", 0)
                            ev.set("D", 0)
                        }
                    }
                }
            }
        }
    }
    edgeTransparent.declaredMethods.firstOrNull { it.name == "drawChild" }?.let { m ->
        hook(m.apply { isAccessible = true }, gated = false) { chain ->
            val ev = chain.thisObject as? View
            if (ev != null && (inputStyled())) {
                runCatching {
                    if ((ev.get("i") as? Int ?: 0) != 0) ev.set("i", 0)
                    if ((ev.get("m") as? Int ?: 0) != 0) ev.set("m", 0)
                    if ((ev.get("D") as? Int ?: 0) != 0) ev.set("D", 0)
                }
            }
            chain.proceed()
        }
    }
    edgeTransparent.declaredMethods.firstOrNull { it.name == "onInterceptTouchEvent" }?.let { m ->
        hook(m.apply { isAccessible = true }, gated = false) { chain ->
            val ev = chain.thisObject as? View
            if (ev != null && (inputStyled())) {
                runCatching {
                    if ((ev.get("i") as? Int ?: 0) != 0) ev.set("i", 0)
                    if ((ev.get("m") as? Int ?: 0) != 0) ev.set("m", 0)
                }
            }
            chain.proceed()
        }
    }
    val msgListGroupCls = cls("com.tencent.mobileqq.aio.widget.AIOMsgListGroup")
    val groupEdgeField = runCatching { msgListGroupCls.getDeclaredField("h").apply { isAccessible = true } }.getOrNull()
    val groupRefreshField = runCatching { msgListGroupCls.getDeclaredField("i").apply { isAccessible = true } }.getOrNull()
    fun findRecyclerInTree(root: ViewGroup): ViewGroup? {
        for (i in 0 until root.childCount) {
            val ch = root.getChildAt(i) as? ViewGroup ?: continue
            if (generateSequence<Class<*>>(ch.javaClass) { it.superclass }.any { it.name == "androidx.recyclerview.widget.RecyclerView" }) {
                return ch
            }
            findRecyclerInTree(ch)?.let { return it }
        }
        return null
    }
    msgListGroupCls.declaredMethods.firstOrNull { it.name == "onMeasure" }?.let { m ->
        hook(m.apply { isAccessible = true }, gated = false) { chain ->
            val group = chain.thisObject as? ViewGroup
            if (group != null) {
                msgListUnderScrolls[group]?.sync() ?: run {
                    val edge = (runCatching { groupEdgeField?.get(group) as? ViewGroup }.getOrNull())
                        ?: (0 until group.childCount).map(group::getChildAt).filterIsInstance<ViewGroup>().firstOrNull { edgeTransparent.isInstance(it) }
                    val refresh = (runCatching { groupRefreshField?.get(group) as? ViewGroup }.getOrNull())
                    val rv = findRecyclerInTree(edge ?: group)
                    if (rv != null) msgListUnderScrolls.getOrPut(group) { MsgListUnderScroll(group, edge, refresh, rv) }.sync()
                }
            }
            chain.proceed()
        }
    }
    val msgListVB = cls("com.tencent.mobileqq.aio.msglist.AIOMsgListVB")
    val absMsgListVB = cls("com.tencent.aio.part.root.panel.content.firstLevel.msglist.mvx.vb.core.AbsMsgListVB")
    val msgListGroupGetter = msgListVB.getDeclaredMethod("M2").apply { isAccessible = true }
    val msgListRecyclerGetter = msgListVB.getDeclaredMethod("S2").apply { isAccessible = true }
    val msgListRefreshGetter = absMsgListVB.getDeclaredMethod("m1").apply { isAccessible = true }
    fun syncMsgListPadding(vb: Any?) {
        val target = vb ?: return
        val group = runCatching { msgListGroupGetter.invoke(target) as? ViewGroup }.getOrNull() ?: return
        val recycler = runCatching { msgListRecyclerGetter.invoke(target) as? ViewGroup }.getOrNull()
            ?: findRecyclerInTree(group) ?: return
        val refresh = runCatching { msgListRefreshGetter.invoke(target) as? ViewGroup }.getOrNull()
            ?: (recycler.parent as? ViewGroup)?.takeIf { it !== group && !edgeTransparent.isInstance(it) }
        val edge = (runCatching { groupEdgeField?.get(group) as? ViewGroup }.getOrNull())
            ?: (refresh?.parent as? ViewGroup)?.takeIf { it !== group }
            ?: (recycler.parent as? ViewGroup)?.takeIf { it !== group && it !== refresh }
        msgListUnderScrolls.getOrPut(group) { MsgListUnderScroll(group, edge, refresh, recycler) }.sync()
    }
    for (name in listOf("U0", "v0", "S0", "K3", "L3", "M3", "T3", "I3", "G3", "H3", "N3", "x3")) {
        hookAll(msgListVB, msgListVB::isInstance, name) { syncMsgListPadding(it) }
    }
    val chatBgApi = cls("com.tencent.qqnt.aio.adapter.api.impl.AIOChatBackgroundApiImpl")
    chatBgApi.declaredMethods.firstOrNull { it.name == "setImmersiveBottomDrawable" }?.let { m ->
        hook(m.apply { isAccessible = true }, gated = false) { chain ->
            if (inputStyled()) {
                val vg = chain.args.getOrNull(0) as? ViewGroup
                chain.proceed(arrayOf(vg, android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)))
            } else chain.proceed()
        }
    }
    val quiImmersive = cls("com.tencent.mobileqq.qui.b")
    quiImmersive.declaredMethods.firstOrNull { it.name == "g" && it.parameterTypes.size == 3 }?.let { m ->
        hook(m.apply { isAccessible = true }, gated = false) { chain ->
            if (inputStyled()) {
                val view = chain.args.getOrNull(0) as? View
                val top = (chain.args.getOrNull(1) as? Number)?.toInt() ?: 0
                chain.proceed(arrayOf(view, top, 0))
            } else chain.proceed()
        }
    }
    val rfwImmersive = cls("com.tencent.richframework.compat.immersive.RFWNavigationBarImmersiveHelper")
    rfwImmersive.declaredMethods.firstOrNull { it.name == "fillNavigationBarBackgroundView" }?.let { m ->
        hook(m.apply { isAccessible = true }, gated = false) { chain ->
            if (inputStyled()) null else chain.proceed()
        }
    }
    val shortcutBar = cls("com.tencent.mobileqq.aio.shortcurtbar.AIOShortcutBarVB")
    val getShortcutStrip = shortcutBar.getDeclaredMethod("j1")
    fun syncShortcutBar(vb: Any?) {
        val target = vb ?: return
        (runCatching { getShortcutStrip.invoke(target) as? ViewGroup }.getOrNull())?.let { strip ->
            generateSequence(strip as View?) { it.parent as? View }.take(3).forEach { decorate(it, pillOnly = true) }
            tgInput(strip)
        }
    }
    for (name in listOf("onCreateView", "handleUIState", "x1", "d1", "s1", "u1", "v1", "w1", "y1", "z1")) {
        val m = shortcutBar.declaredMethods.firstOrNull { it.name == name } ?: continue
        hook(m.apply { isAccessible = true }, gated = false) { chain ->
            chain.proceed().also {
                val target = chain.thisObject?.takeIf(shortcutBar::isInstance) ?: chain.args.firstOrNull(shortcutBar::isInstance)
                if (target != null) syncShortcutBar(target)
            }
        }
    }
    val panelStrip = cls("com.tencent.qqnt.aio.shortcutbar.PanelIconLinearLayout")
    panelStrip.declaredMethods.firstOrNull { it.name == "f" }?.let { m ->
        hook(m.apply { isAccessible = true }, gated = false) { chain ->
            chain.proceed().also {
                (chain.thisObject as? ViewGroup)?.let { strip ->
                    decorate(strip, false, pillOnly = true)
                    tgInput(strip)
                }
            }
        }
    }
    for (panelName in listOf(
        "com.tencent.mobileqq.aio.panel.emoticon.c",
        "com.tencent.mobileqq.aio.panel.photo.PhotoPanelVB",
        "com.tencent.mobileqq.aio.panel.b",
    )) {
        val panelCls = cls(panelName)
        hook(panelCls.getDeclaredMethod("onCreateView", helpParam), gated = false) { chain ->
            chain.proceed().also { res ->
                (res as? View)?.let { root ->
                    panelGlasses.getOrPut(root) { PanelGlassState(root) }.sync()
                }
            }
        }
    }
}

/**
 * 就近声明类的**全部**同名方法挂上钩子。原来取第一个再 `?: continue`：方法表顺序不保证，
 * 重载也不止一个，于是挂到哪个随机、漏掉的落点还彻底静默。父类只在子类没有时兜底，
 * 免得子类已经 override 又把父实现一起挂上，同一次事件 sync 两遍。
 */
/** 兼容旧布局，但不再从任意祖先搜索第一个编辑器，更不强制把用户关闭的开关改回开启。 */
fun tgInput(strip: ViewGroup) {
    fun findEdit(view: View): EditText? {
        if (view is EditText) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) findEdit(view.getChildAt(i))?.let { return it }
        return null
    }
    val parent = strip.parent as? ViewGroup ?: return
    val row = (0 until parent.childCount).map(parent::getChildAt)
        .firstOrNull { it.javaClass.name.endsWith(".InputLinearLayout") }
    if (row != null) {
        findEdit(row)?.let { tgInput(it, strip) }
        return
    }
    // QQNT 的 AIOShortcutBarVB 与 AIOInputExpandableVB 同属底部输入容器：直接挂入当前活动的 NativeInput。
    liveInputs().firstOrNull()?.let {
        it.attachStrip(strip)
        it.sync()
    }
}

fun tgInput(edit: EditText, strip: ViewGroup? = null, sendBtn: View? = null) {
    inputs[edit]?.get()?.let {
        if (strip != null) it.attachStrip(strip)
        if (sendBtn != null) it.attachSendButton(sendBtn)
        it.sync()
        return
    }
    inputs[edit] = WeakReference(NativeInput(edit, strip, sendBtn).also { it.sync() })
}

fun refreshInputLayout() {
    inputDecorations.values.toList().forEach { it.syncCurrent() }
    msgListUnderScrolls.values.toList().forEach { it.sync() }
    panelGlasses.values.toList().forEach { it.sync() }
    liveInputs().forEach { it.sync() }
}


fun resetInputLayout() {
    inputDecorations.values.toList().forEach { it.restore() }; inputDecorations.clear()
    msgListUnderScrolls.values.toList().forEach { it.restore() }; msgListUnderScrolls.clear()
    panelGlasses.values.toList().forEach { it.dispose() }; panelGlasses.clear()
    liveInputs().forEach { it.dispose() }; inputs.clear()
    aioInputTopY = 0
}
