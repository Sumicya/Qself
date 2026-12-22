// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.graphics.drawable.Drawable
import android.util.SparseArray
import android.view.View
import android.view.ViewGroup
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.roundToInt

/**
 * 消息连发（TG 式成组）：同一个人连续发几条时，昵称只留在组首，续条收紧上间距；
 * 头像只保留组内最后一条的原生头像，前面各行藏掉，随该行一起滚动。
 *
 * 判据（动手前定，可复算）：这批代码围绕一张「视图 → 组绑定」表（runMeasurements /
 * runVisibilities / runIndexes），绑定、测量、布局、还原四步共用同一份
 * 状态。groupRuns() 装钩子，refreshChatLayout/resetChatLayout 是它的开关口，
 * 三者必须同文件，否则「谁记的账谁还原」就跨文件了。气泡表面与行约束几何独立放在
 * MessageBubbleLayout.kt。
 * 实测：搬出符号被 Chat.kt 引用 2 处（runSenderPair/continuesMessageRun），
 * 向内依赖 Chat.kt 的 msgId/isSelfMsg/follows/record 四条小工具（无回路）。
 * 边数：对外四个纯几何函数（runTopGap / compactMessageTop / nagramBubbleRadii / nagramRowMargins）加一个运行组安装入口；气泡圆角与内边距的读数也在这里，只有设置页写它们。
 *     顶距的唯一定义是 runTopGap：气泡行边距、行间距收紧、消息外时间标签上边距三处都调它，别处不许再写一遍 1/2 这个判断。
 * 失败语义：取不到行或边界为 0 时不动布局，保持 QQ 原生几何。
 */

// ---- TG 连发：昵称固定组首，头像按内容中心浮动；保留原层级，仅收紧续条正上间距。

/** 正常消息按 msgId；待发送消息没有 id 时按组首对象身份，不能跳过自己的待发送消息。 */
internal class RunKey(private val item: Any) {
    private val id = msgId(item)?.takeIf { it != 0L }
    override fun equals(other: Any?): Boolean = other is RunKey &&
        if (id != null) id == other.id else other.id == null && item === other.item
    override fun hashCode(): Int = id?.hashCode() ?: System.identityHashCode(item)
}
/** 同一帧的消息快照共享索引；每个长组只回溯一次，帧前失效，避免复用旧列表缓存。 */
internal class RunStarts(val size: Int) {
    private val starts = IntArray(size) { -1 }
    fun start(index: Int, joinsPrevious: (Int) -> Boolean): Int {
        require(index in 0 until size)
        if (starts[index] >= 0) return starts[index]
        var cursor = index
        while (cursor > 0 && starts[cursor] < 0 && joinsPrevious(cursor)) cursor--
        val start = if (starts[cursor] >= 0) starts[cursor] else cursor
        for (i in cursor..index) starts[i] = start
        return start
    }
}

/**
 * 续条与组首共用的顶距：组首 2dp、续条 1dp。全仓只有这一处写死这两个数——
 * 气泡行边距（[nagramRowMargins]）、行间距收紧（[compactMessageTop]）、
 * 消息外时间标签的上边距（`MessageStyle`）都从它取值，改一处即改全部。
 */
internal fun runTopGap(continued: Boolean, density: Float): Int =
    ((if (continued) 1 else 2) * density).roundToInt()

internal fun compactMessageTop(original: Int, continued: Boolean, density: Float): Int =
    if (original > 0) minOf(original, runTopGap(continued, density)) else original

// 气泡圆角与内边距的读数放在这里而不是设置页那边：这两个值只有气泡几何用，
// 谁读谁负责默认值与夹取范围，设置页只管把数写进 store。
internal const val BUBBLE_CORNER = "bubble_corner_dp"
internal const val BUBBLE_PADDING = "bubble_padding_dp"
private class RunSpacing(view: View) {
    private val view = WeakReference(view)
    private val params = view.layoutParams as? ViewGroup.MarginLayoutParams
    private val top = params?.topMargin ?: 0
    fun apply(continued: Boolean): Boolean {
        val view = view.get() ?: return false
        val params = params ?: return false
        if (view.layoutParams !== params) return false
        val target = compactMessageTop(top, continued, view.dp)
        if (params.topMargin == target) return false
        params.topMargin = target
        view.layoutParams = params
        return true
    }
}

private val runMeasurements = WeakHashMap<View, WeakReference<RunBinding>>()
internal class RunLayout(val avatars: List<RunAvatar>, nicks: List<View>, contents: List<View>, slots: List<View>,
    root: View, avatarSlots: List<View>, val bubbles: List<BubbleSurface> = emptyList(),
    val rowGeometry: RowGeometry? = null, var self: Boolean = false, var continues: Boolean = false) {
    private val root = WeakReference(root)
    val avatarSlots = avatarSlots.map { WeakReference(it) }
    private var compact = false
    private var measuredContinues: Boolean? = null
    private val spacing = slots.map(::RunSpacing)
    val nicks = nicks.map(::RunVisibility)
    val contents = contents.map { WeakReference(it) }
    fun apply(continued: Boolean, enabled: Boolean) {
        val next = enabled && continued
        if (compact != next) { compact = next; root.get()?.requestLayout() }
        if (measuredContinues != continues) { measuredContinues = continues; root.get()?.requestLayout() }
        spacing.forEach { it.apply(enabled && continued) }
        // 先更新昵称可见性，使 RowGeometry.apply() 能依据当前是否显示组首 ID 计算正文上边距；自己与他人在组首均显示 ID。
        nicks.forEach { it.apply(if (enabled && continued) View.GONE else null) }
        rowGeometry?.apply(self, continued, enabled)
        val bubbleOn = on("气泡统一")
        bubbles.forEach { it.apply(self, continued, continues, bubbleOn) }
        // NagramXF 规则：多格块里只有底边那一格画头像（ChatMessageCell.java:7081）。
        // 对应到 QQ 连发组：只有组内最后一条保留原生头像，前面各行藏掉。
        val avatarOn = avatarVisibleInRun(continues, enabled)
        avatars.forEach { if (avatarOn) it.restore() else it.hide() }
    }
    fun applyBubblesOnly() {
        val bubbleOn = on("气泡统一")
        bubbles.forEach { it.apply(self, compact, continues, bubbleOn) }
    }
    // 没有 restore()：以前它等于 apply(false,false)，被当成「重置」乱调，每调一次就把
    // 全组头像点亮（见 dispose 注释）。真还原只有 releaseToNative()，拆账只有 dispose()。

    /**
     * 真还原 + 摘账：把头像/昵称的可见性写回原值，再把登记表里的条目清掉。
     * 只给「整项关闭 / 重置」用；行复用与重绑一律走 [dispose]（拆账不动视图）。
     */
    fun releaseToNative() {
        rowGeometry?.restore()
        bubbles.forEach { it.restore() }
        avatars.forEach { it.visibility.restoreAndRelease() }
        nicks.forEach { it.restoreAndRelease() }
        root.get()?.let { if (runMeasurements[it]?.get()?.layout === this) runMeasurements.remove(it) }
    }

    /**
     * 拆账：释放登记、不动头像可见性。
     *
     * 这里曾经调 [restore]，于是 `capture()` 每次重绑（滚动、正文异步更新、组件重扫）
     * 都先把组里所有头像写成 VISIBLE，再由新 `RunVisibility` 读回 `native = VISIBLE`。
     * 净效果：每个续条行的原生头像都被点亮 —— 屏幕上就是一头像一摞。
     * 拆账不是还原：可见性由下一次 [apply] 按本帧的 `continues` 重算。
     */
    fun dispose() {
        rowGeometry?.restore()
        bubbles.forEach { it.restore() }
        avatars.forEach { it.visibility.release() }
        nicks.forEach { it.release() }
        root.get()?.let { if (runMeasurements[it]?.get()?.layout === this) runMeasurements.remove(it) }
    }
}
internal class RunBinding(var item: Any, adapter: Any, var index: Int, var group: RunKey,
    var continued: Boolean, var continues: Boolean, var self: Boolean = false, var layout: RunLayout? = null) {
    val adapter = WeakReference(adapter)
    var valid = true
}
private val bindingRun = ThreadLocal<Pair<View, RunBinding>>()
private val runIndexes = WeakHashMap<Any, Pair<WeakReference<List<*>>, RunStarts>>()
private val pendingRun = WeakHashMap<View, RunBinding>()

fun groupRuns() {
    // 始终跟踪复用；昵称/间距在绑定和开关变化时处理，绘制器只跟随滚动。
    val owner = feature
    feature = null
    try {
        val w = GroupRunWiring()
        val scan = ComponentScan(w)
        BubbleSurface.initFasterTextView(
            w.fasterViewType,
            w.fasterViewType.getDeclaredField("mIncludePad"),
            w.fasterViewType.getDeclaredMethod("setIncludeFontPadding", java.lang.Boolean.TYPE),
            w.fasterWrapperSetPad,
            w.fasterWrapperSetMinH,
            w.fasterWrapperSetMinW,
        )
        // 连发头像长按：命中后补一次震动，原逻辑其余部分不动。
        hook(w.avatarLongClick) { chain ->
            val res = chain.proceed()
            if (res == true && on("连发合并")) {
                (chain.args.getOrNull(1) as? View)?.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            }
            res
        }
        val bindingVB = ThreadLocal<Boolean>()
        var reported = false
        var warned = false
        fun register(run: RunBinding) {
            val layout = run.layout ?: return
            if (!reported && layout.avatars.isNotEmpty() && layout.contents.isNotEmpty()) {
                reported = true
                log("TG连发定位：原头像容器=${layout.avatars.size}，实际内容=${layout.contents.size}，昵称=${layout.nicks.size}；头像只留组内最后一条")
            }
        }
        fun capture(binder: Any, run: RunBinding) {
            // 先拆旧账再建新布局。dispose 只摘账、不动视图；可见性由下一次 apply 按本帧 continues 重算。
            run.layout?.dispose()
            run.layout = runCatching {
                scan.run(binder)
                val avatars = scan.avatars
                val avatarSlots = scan.avatarSlots
                val nicks = scan.nicks
                val contents = scan.contents
                val slots = scan.slots
                val bubbles = scan.bubbles
                val rootView = w.vbRoot.invoke(binder) as View
                val tpl = runCatching { w.vbTemplate.get(binder) }.getOrNull()
                val isBubbleRow = tpl != null && (w.tplReceiver.isInstance(tpl) || w.tplSender.isInstance(tpl))
                // 居中灰字提示（template.m，含撤回后的「你撤回了一条消息」）不生成 RunLayout，保持原生居中且不进入连发分组。
                if (!isBubbleRow) {
                    runMeasurements.remove(rootView)
                    null
                } else {
                    val avSlot = runCatching { w.tplAvatar.invoke(tpl) as? View }.getOrNull() ?: avatarSlots.firstOrNull()
                    val ctSlot = runCatching { w.tplContent.invoke(tpl) as? View }.getOrNull() ?: slots.firstOrNull()
                    val nkSlot = runCatching { w.tplNick.invoke(tpl) as? View }.getOrNull() ?: nicks.firstOrNull()
                    val tlSlot = runCatching { w.tplTail.invoke(tpl) as? View }.getOrNull()
                    val hdSlot = runCatching { w.tplHead.invoke(tpl) as? View }.getOrNull()
                    val geom = if (avSlot != null && ctSlot != null) {
                        RowGeometry(rootView, avSlot, ctSlot, nkSlot, tlSlot, hdSlot, w.constraintFields, bubbles.isNotEmpty())
                    } else null
                    RunLayout(avatars, nicks.distinct(), contents.distinct(), slots.distinct(),
                        rootView, avatarSlots.distinct(), bubbles, geom, run.self, run.continues)
                }
            }.onFailure { if (!warned) { warned = true; log("TG连发定位：组件读取失败，未改该消息布局", it) } }.getOrNull()
            run.layout?.let { runMeasurements[w.vbRoot.invoke(binder) as View] = WeakReference(run) }
            run.layout?.apply(run.continued, on("连发合并"))
            register(run)
        }
        fun context(binder: Any): Pair<View, RunBinding>? {
            bindingRun.get()?.let { return it }
            val root = runCatching { w.vbRoot.invoke(binder) as? View }.getOrNull() ?: return null
            val row = generateSequence(root) { it.parent as? View }.firstOrNull { pendingRun.containsKey(it) } ?: return null
            return pendingRun[row]?.let { row to it }
        }
        hook(w.vb.method("k1")) { chain ->
            if (!w.vb.isInstance(chain.thisObject)) return@hook chain.proceed()
            val context = context(chain.thisObject)
            val previous = bindingVB.get()
            bindingVB.set(true)
            try { chain.proceed().also {
                context?.let { (_, run) -> capture(chain.thisObject, run) }
            } } finally { if (previous == null) bindingVB.remove() else bindingVB.set(previous) }
        }
        // 延后激活昵称等附加组件也要登记，不能只拍第一次 k1 的组件快照。
        hook(w.vb.getDeclaredMethod("j1", Integer.TYPE)) { chain ->
            if (bindingVB.get() == true ||
                (w.extras.get(chain.thisObject) as SparseArray<*>).get(chain.getArg(0) as Int) != null) return@hook chain.proceed()
            val context = context(chain.thisObject)
            chain.proceed().also { context?.let { (_, run) -> capture(chain.thisObject, run) } }
        }
        hook(w.vb.getDeclaredMethod("H1", w.msgItemClass)) { chain ->
            chain.proceed().also {
                if (bindingVB.get() == true) return@also
                context(chain.thisObject)?.let { (_, run) -> run.layout?.apply(run.continued, on("连发合并")) }
            }
        }
        hook(View::class.java.getDeclaredMethod("setVisibility", Integer.TYPE)) { chain ->
            val state = runVisibilities[chain.thisObject]
            if (state == null || state.writing) chain.proceed()
            else chain.proceed(arrayOf<Any?>(state.receive(chain.getArg(0) as Int)))
        }
        // 原生头像保持已测量，但续条行高不再被头像槽撑大。
        // 直接采用 ConstraintLayout.onLayout 使用的 w.widget Y/height，不猜子视图坐标。
        hook(w.constraints.getDeclaredMethod("onMeasure", Integer.TYPE, Integer.TYPE)) { chain ->
            chain.proceed().also {
                val row = chain.thisObject as ViewGroup
                val run = runMeasurements[row]?.get() ?: return@also
                val layout = run.layout ?: return@also
                if (!shouldCompactRunHeight(run.valid, run.continues, on("连发合并"),
                        View.MeasureSpec.getMode(chain.getArg(1) as Int) == View.MeasureSpec.EXACTLY)) return@also
                val excluded = layout.avatarSlots.mapNotNull { it.get() }
                var bottom = 0
                for (i in 0 until row.childCount) {
                    val child = row.getChildAt(i)
                    val lp = child.layoutParams
                    if (child in excluded || child.visibility == View.GONE ||
                        lp.height == ViewGroup.LayoutParams.MATCH_PARENT || !w.params.isInstance(lp)) continue
                    val native = w.widget.invoke(lp) ?: continue
                    bottom = maxOf(bottom, (w.widgetY.invoke(native) as Int) + (w.widgetHeight.invoke(native) as Int))
                }
                val target = compactRunHeight(row.measuredHeight, bottom, row.paddingBottom, row.minimumHeight)
                if (target < row.measuredHeight) w.measured.invoke(row, row.measuredWidthAndState,
                    View.resolveSizeAndState(target, chain.getArg(1) as Int,
                        row.measuredHeightAndState and View.MEASURED_STATE_MASK))
            }
        }
        fun restyleComponent(comp: Any?) {
            if (bindingVB.get() == true) return
            val rootView = runCatching { comp?.let { w.componentRoot.invoke(it) as? View } }.getOrNull() ?: return
            val row = generateSequence(rootView) { it.parent as? View }.firstOrNull { pendingRun.containsKey(it) } ?: return
            pendingRun[row]?.let { run -> run.layout?.applyBubblesOnly() }
        }
        for (skinOwner in listOf(w.mixType, w.aioMixType, w.replyType)) {
            hook(skinOwner.getDeclaredMethod("C2", w.skinInfoType)) { chain ->
                chain.proceed().also { restyleComponent(chain.thisObject) }
            }
            hook(skinOwner.getDeclaredMethod("s2", Drawable::class.java, Integer.TYPE, Integer.TYPE)) { chain ->
                chain.proceed().also { restyleComponent(chain.thisObject) }
            }
        }
        for (replyPadMethod in listOf("K3", "L3")) {
            hook(w.replyType.getDeclaredMethod(replyPadMethod, w.richPaddingType)) { chain ->
                chain.proceed().also { restyleComponent(chain.thisObject) }
            }
        }
        for (textPostMethod in listOf("Z1", "n2")) {
            hook(w.textType.getDeclaredMethod(textPostMethod, List::class.java)) { chain ->
                chain.proceed().also { restyleComponent(chain.thisObject) }
            }
        }
        fun restyleTextMsgContent(tmc: Any?) {
            if (tmc == null || bindingVB.get() == true) return
            val anchor = runCatching { w.textLinearField.get(tmc) as? View }.getOrNull()
                ?: runCatching { w.textSelectableField.get(tmc) as? View }.getOrNull()
                ?: runCatching { w.textViewGetter.invoke(tmc) as? View }.getOrNull()
                ?: runCatching { w.textFgField.get(tmc) as? View }.getOrNull()
                ?: return
            val row = generateSequence(anchor) { it.parent as? View }.firstOrNull { pendingRun.containsKey(it) } ?: return
            pendingRun[row]?.let { run -> run.layout?.applyBubblesOnly() }
        }
        for (m in listOf(w.textUpdateBubble, w.textBindEntry, w.textApplyPadR, w.textApplyPadS, w.textAddExtA, w.textUpdateRichF)) {
            hook(m) { chain ->
                chain.proceed().also { restyleTextMsgContent(chain.thisObject) }
            }
        }
        BubblePadding(w).install()
        for (tplType in listOf(w.tplReceiver, w.tplSender)) {
            hook(tplType.getDeclaredMethod("q", java.lang.Boolean.TYPE)) { chain ->
                chain.proceed().also {
                    val av = runCatching { w.tplAvatar.invoke(chain.thisObject) as? View }.getOrNull() ?: return@also
                    val row = generateSequence(av) { it.parent as? View }.firstOrNull { pendingRun.containsKey(it) } ?: return@also
                    pendingRun[row]?.let { run -> run.layout?.apply(run.continued, on("连发合并")) }
                }
            }
        }
        fun regroup(owner: Any, list: List<*>, starts: RunStarts) {
            val mergeEnabled = on("连发合并")
            for ((_, run) in pendingRun) if (run.adapter.get() === owner) {
                val index = runItemIndex(list, run.item, run.index)
                val currentItem = if (index in list.indices) list[index] else null
                val msgType = msgRecordOf(currentItem)?.get("msgType") as? Int
                val isGrayTip = msgType != null && (msgType == 5 || msgType == 29)
                run.valid = index >= 0 && currentItem != null && !isGrayTip
                // 消息从快照里消失（撤回/删除/换会话）：拆账，但**不能** restore——
                // restore 会把我们藏的全组头像点亮，屏幕上就是这个会话每行都冒出头像。
                if (!run.valid) { run.layout?.dispose(); continue }
                run.item = currentItem!!
                run.index = index
                val start = starts.start(index) { i -> follows(list[i - 1], list[i]) }
                val prevGroup = run.group
                val prevContinued = run.continued
                val prevContinues = run.continues
                val prevSelf = run.self
                run.group = RunKey(list[start]!!)
                run.continued = start < index
                run.continues = index < list.lastIndex && follows(list[index], list[index + 1])
                run.self = isSelfMsgOf(run.item)
                val changed = prevGroup != run.group || prevContinued != run.continued ||
                    prevContinues != run.continues || prevSelf != run.self
                run.layout?.let {
                    it.self = run.self
                    it.continues = run.continues
                    if (changed) it.apply(run.continued, mergeEnabled)
                }
            }
        }
        hook(w.committed) { chain -> chain.proceed().also {
            val owner = w.differAdapters[chain.thisObject]?.get() ?: return@also
            val list = w.current.invoke(chain.thisObject) as? List<*> ?: return@also
            runIndexes.remove(owner)
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) regroup(owner, list, RunStarts(list.size))
        } }
        hook(w.adapter.method("n0")) { chain ->
            val row = runCatching { chain.getArg(0)?.get("itemView") as? View }.getOrNull()
            row?.let { pendingRun.remove(it)?.layout?.dispose() }
            val source = w.data.invoke(chain.thisObject)
            if (source != null) w.differAdapters[source] = WeakReference(chain.thisObject)
            val list = source?.let { w.current.invoke(it) as? List<*> }
            val index = chain.getArg(1) as Int - (w.head.invoke(chain.thisObject) as Int)
            val run = if (list != null && index in list.indices) {
                val cache = runIndexes[chain.thisObject]?.takeIf { it.first.get() === list && it.second.size == list.size }
                    ?: (WeakReference(list) to RunStarts(list.size)).also { runIndexes[chain.thisObject] = it }
                val start = cache.second.start(index) { i -> follows(list[i - 1], list[i]) }
                list[index]?.let { RunBinding(it, chain.thisObject, index, RunKey(list[start]!!), start < index,
                    index < list.lastIndex && follows(list[index], list[index + 1]), isSelfMsgOf(it)) }
            } else null
            if (row != null && run != null) pendingRun[row] = run
            val previous = bindingRun.get()
            bindingRun.set(if (row != null && run != null) row to run else null)
            try {
                chain.proceed().also {
                    if (row != null && run != null) {
                        pendingRun[row] = run
                        if (list != null) {
                            val cache = runIndexes[chain.thisObject]?.takeIf { it.first.get() === list && it.second.size == list.size }
                                ?: (WeakReference(list) to RunStarts(list.size)).also { runIndexes[chain.thisObject] = it }
                            regroup(chain.thisObject, list, cache.second)
                        }
                        register(run)
                    }
                }
            } finally { bindingRun.set(previous) }
        }
    } finally { feature = owner }
}

fun refreshChatLayout() {
    pendingRun.values.forEach { run -> run.layout?.apply(run.continued, on("连发合并")) }
}

fun resetChatLayout() {
    // 关功能是「真还原」：先把每行登记里的头像/昵称可见性写回原值，再拆表。
    // 只 dispose（拆账不动视图）会让关掉开关后头像仍然缺席——那些 INVISIBLE 是我们写的。
    pendingRun.values.forEach { it.layout?.releaseToNative() }
    pendingRun.clear(); runIndexes.clear()
    resetRunAvatarState(); runMeasurements.clear(); bindingRun.remove()
}


/** 只有双方共有的标识才能比较；不能一条用 UID、另一条用后来才补齐的 UIN。 */
internal fun runSenderPair(uid: String?, uin: Long?, self: Boolean, previousUid: String?, previousUin: Long?,
    previousSelf: Boolean): Pair<String?, String?> = when {
    self && previousSelf -> "self" to "self"
    !uid.isNullOrBlank() && !previousUid.isNullOrBlank() -> "uid:$uid" to "uid:$previousUid"
    uin != null && uin > 0 && previousUin != null && previousUin > 0 -> "uin:$uin" to "uin:$previousUin"
    else -> null to null
}

internal fun runItemIndex(list: List<*>, item: Any, previous: Int): Int {
    if (list.getOrNull(previous) === item) return previous
    list.indexOfFirst { it === item }.takeIf { it >= 0 }?.let { return it }
    val id = msgId(item)?.takeIf { it != 0L } ?: return -1
    return list.indexOfFirst { msgId(it) == id }
}

/** 只有藏掉头像的行才收紧高度；最后一条要留出原生头像的高度。 */
internal fun shouldCompactRunHeight(valid: Boolean, continues: Boolean, enabled: Boolean, exact: Boolean): Boolean =
    valid && continues && enabled && !exact

internal fun compactRunHeight(nativeHeight: Int, contentBottom: Int, paddingBottom: Int, minimum: Int): Int =
    if (contentBottom <= 0) nativeHeight else minOf(nativeHeight, maxOf(minimum, contentBottom + paddingBottom))

/** 跨日、倒序、不同发送者和系统消息均断组；默认五分钟或按调用方上限合并同发送者连续消息。 */
internal fun continuesMessageRun(sender: String?, previousSender: String?, time: Long, previousTime: Long,
    type: Int?, previousType: Int?, maxGapSeconds: Long = 300L): Boolean = !sender.isNullOrEmpty() && sender == previousSender &&
    type != null && previousType != null && type !in setOf(5, 29) && previousType !in setOf(5, 29) &&
    time >= previousTime && time - previousTime <= maxGapSeconds &&
    (time + 8 * 3600) / 86400 == (previousTime + 8 * 3600) / 86400


private fun follows(prev: Any?, cur: Any?): Boolean {
    if (prev === cur) return false
    val previousId = msgId(prev)
    if (previousId != null && previousId != 0L && previousId == msgId(cur)) return false
    val a = msgRecordOf(prev) ?: return false
    val b = msgRecordOf(cur) ?: return false
    val rawT0 = a.get("msgTime") as? Long ?: return false
    val rawT1 = b.get("msgTime") as? Long ?: return false
    val t0 = if (rawT0 > 0L) rawT0 else rawT1
    val t1 = if (rawT1 > 0L) rawT1 else rawT0
    val sender = runSenderPair(b.get("senderUid") as? String, b.get("senderUin") as? Long, isSelfMsgOf(cur),
        a.get("senderUid") as? String, a.get("senderUin") as? Long, isSelfMsgOf(prev))
    return continuesMessageRun(sender.first, sender.second, maxOf(t0, t1), minOf(t0, t1), b.get("msgType") as? Int, a.get("msgType") as? Int, maxGapSeconds = Long.MAX_VALUE)
}

