// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.SparseArray
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.roundToInt

/**
 * 消息连发（TG 式成组）：同一个人连续发几条时，昵称与头像只留在组首，续条收紧上间距；
 * 头像在组内用浮动方式跟着内容中心走。
 *
 * 判据（动手前定，可复算）：这批代码围绕一张「视图 → 组绑定」表（runMeasurements /
 * runVisibilities / runIndexes / runAvatars），绑定、测量、布局、还原四步共用同一份
 * 状态。groupRuns() 装钩子，refreshChatLayout/resetChatLayout 是它的开关口，
 * 三者必须同文件，否则「谁记的账谁还原」就跨文件了。气泡表面与行约束几何独立放在
 * MessageBubbleLayout.kt；两者共享同一组纯几何策略与约束字段实现，不复制布局状态。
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

/** 模块覆盖与 QQ 原生可见性分开，原生异步刷新不能把续条昵称/重复头像重新亮出来。 */
internal fun runVisibility(native: Int, override: Int?): Int =
    if (override == View.INVISIBLE && native != View.VISIBLE) native else override ?: native

/** 复用的行会把上一轮我们自己写的 INVISIBLE 当成原生状态带回来；松手时按可见处理，否则新消息永远没有头像。 */
internal fun releasedRunVisibility(native: Int): Int = if (native == View.INVISIBLE) View.VISIBLE else native

/**
 * 这次 `setVisibility` 是不是 QQ 在「回声」我们自己写下的隐藏。
 *
 * 三个条件同时成立才算：我们正占着隐藏、视图上现在也正是隐藏、QQ 传来的值还是隐藏。
 * 这时它只是把我们的值原样报回来，**不能**记成原生状态——否则 `native` 被污染成
 * 「本来就要藏」，松手时 [releasedRunVisibility] 会把整组头像点亮。
 */
internal fun isEchoOfOurHide(override: Int?, shown: Int?, value: Int): Boolean =
    override == View.INVISIBLE && shown == View.INVISIBLE && value == View.INVISIBLE

private val runMeasurements = WeakHashMap<View, WeakReference<RunBinding>>()
private val runVisibilities = WeakHashMap<View, RunVisibility>()
/**
 * 已拆账、但视图上还留着我们写的 INVISIBLE 的记录：下一轮 [RunVisibility] 靠它分清谁写的。
 *
 * 存 [Recording] 而不是直接存 [RunVisibility]：弱键回收后要能从 [Recording.gone] 看出「视图没了」，
 * 不能把一份没有视图的记录当成「还占着 INVISIBLE」继续传给下一轮。
 */
private val releasedVisibilities = WeakHashMap<View, Recording>()
private class Recording(val owner: RunVisibility)
internal class RunVisibility(view: View) {
    private val view = WeakReference(view)
    /** 上一轮登记（同一视图）留给我们的「最后写入值」：用来分辨这 INVISIBLE 是谁写的。 */
    private var lastWritten: Int? = (runVisibilities[view] ?: releasedVisibilities.remove(view)?.owner)?.lastWritten
    /** 上一轮是否正占着 INVISIBLE（拆账时留下的记录）：是则视图上的 INVISIBLE 算我们写的。 */
    private val inheritedInvisible = lastWritten == View.INVISIBLE
    /**
     * 此刻这个视图本来的可见性。视图上若挂着 `INVISIBLE` 而我们记着「是最后一次写的是 INVISIBLE」，
     * 那就是我们自己写的，原值应当按 VISIBLE 记；否则它可能来自 QQ 自己的一次异步刷新 ——
     * 那种情况**原样保留**。以前无差别把 INVISIBLE 当 VISIBLE，会把 QQ 主动藏掉的头像永久点亮。
     */
    var native: Int = runVisibilities[view]?.native
        ?: if (view.visibility == View.INVISIBLE && inheritedInvisible) View.VISIBLE else view.visibility
    private var override: Int? = null
    var writing = false
    init { runVisibilities[view] = this }
    /**
     * QQ 自己调 `setVisibility`。
     *
     * 关键在「这值是谁写的」：QQ 内部大量路径是 `if (x) setVisibility(VISIBLE) else setVisibility(GONE)`，
     * 它读到的「旧值」往往是我们刚写下的 INVISIBLE。把它当原生值记下来，`native` 就被污染成
     * 「用户/QQ 本来就要藏」——松手时 [releasedRunVisibility] 再把它点亮，整组头像一起冒出来。
     *
     * 口径：我们正占着 INVISIBLE 且视图上仍是 INVISIBLE 时，这次回调视为 QQ 在回应我们的写入，
     * **不改 `native`**；其余情况（我们没占，或视图已被 QQ 改成别的值）按 QQ 说的记。
     */
    fun receive(value: Int): Int {
        val echo = isEchoOfOurHide(override, view.get()?.visibility, value)
        if (!echo) native = value
        return runVisibility(native, override)
    }
    /** 这个视图现在不可见，是不是我们自己写的。真·原生藏（QQ 本来就没有头像）不该被当成可画源。 */
    val hiddenByUs: Boolean get() = override == View.INVISIBLE || lastWritten == View.INVISIBLE
    fun apply(value: Int?) {
        // 只在我们**确实占着**隐藏、且视图上那个 INVISIBLE 是**我们写的**时，才把原值恢复成可见。
        // 以前无条件 releasedRunVisibility(native)：native 只要曾是 INVISIBLE 就被洗成 VISIBLE，
        // 于是 QQ 自己藏掉的头像被我们永久点亮，而且这个 VISIBLE 还会被下一轮当成「原生值」继承下去
        //（capture→dispose→recreate 每轮都洗一次）——整组每行冒头像就是这么来的。
        if (value == null && override == View.INVISIBLE && lastWritten == View.INVISIBLE) {
            native = releasedRunVisibility(native)
        }
        override = value
        view.get()?.let {
            val target = runVisibility(native, override)
            if (it.visibility != target) {
                writing = true
                try { it.visibility = target; lastWritten = target } finally { writing = false }
            }
        }
    }
    /**
     * 拆账：从登记表摘掉自己，**不碰视图可见性**，「谁还占着 INVISIBLE」这件事要留给下一轮。
     *
     * 表按视图存、一个视图只留一个主人；但下一轮接管时 `lastWritten` 得读得到，
     * 否则它会把我们写的 INVISIBLE 误当成 QQ 自己藏的（或反过来洗成 VISIBLE）。所以摘表之前
     * 把本对象挂进 `releasedVisibilities`，下一轮构造时优先从那里继承。
     */
    fun release() {
        val key = view.get()
        if (key == null || runVisibilities[key] !== this) return
        // 只在「我们确实占着 INVISIBLE 且视图上仍是 INVISIBLE」时才留记录：
        // 这时下一轮必须知道这 INVISIBLE 是我们写的（否则会当成 QQ 自己藏的、或洗成 VISIBLE）。
        if (override == View.INVISIBLE && key.visibility == View.INVISIBLE) {
            releasedVisibilities[key] = Recording(this)
            if (releasedVisibilities.size > 128) {
                releasedVisibilities.entries.removeAll { (k, _) -> !k.isAttachedToWindow }
            }
        } else if (releasedVisibilities[key]?.owner === this) {
            releasedVisibilities.remove(key)
        }
        runVisibilities.remove(key)
        override = null
    }

    /** 真还原（关功能/重置）：把我们写的可见性还回原值，再拆账。 */
    fun restoreAndRelease() {
        apply(null)
        release()
    }
}
internal class RunAvatar(container: View, image: View) {
    val container = WeakReference(container)
    val image = WeakReference(image)
    val visibility = RunVisibility(container)
    fun hide() = visibility.apply(View.INVISIBLE)
    fun restore() = visibility.apply(null)
}
private class RunLayout(val avatars: List<RunAvatar>, nicks: List<View>, contents: List<View>, slots: List<View>,
    root: View, avatarSlots: List<View>, val bubbles: List<BubbleSurface> = emptyList(),
    val rowGeometry: RowGeometry? = null, var self: Boolean = false, var continues: Boolean = false) {
    private val root = WeakReference(root)
    val avatarSlots = avatarSlots.map { WeakReference(it) }
    private var compact = false
    val spacing = slots.map(::RunSpacing)
    val nicks = nicks.map(::RunVisibility)
    val contents = contents.map { WeakReference(it) }
    val contentSlots = slots.map { WeakReference(it) }
    fun apply(continued: Boolean, enabled: Boolean) {
        val next = enabled && continued
        if (compact != next) { compact = next; root.get()?.requestLayout() }
        spacing.forEach { it.apply(enabled && continued) }
        // 先更新昵称可见性，使 RowGeometry.apply() 能依据当前是否显示组首 ID 计算正文上边距；自己与他人在组首均显示 ID。
        nicks.forEach { it.apply(if (enabled && continued) View.GONE else null) }
        rowGeometry?.apply(self, continued, enabled)
        val bubbleOn = on("气泡统一")
        bubbles.forEach { it.apply(self, continued, continues, bubbleOn) }
        // NagramXF 规则：多格块里只有底边那一格画头像（ChatMessageCell.java:7081）。
        // 对应到 QQ 连发组：只有组内最后一条保留原生头像，前面各行藏掉；浮绘由 RunFloat 按组底统一画一颗。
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
     * 净效果：每个续条行的原生头像都被点亮，而浮绘又在组底画一颗 —— 屏幕上就是一头像一摞。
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
private class RunBinding(var item: Any, adapter: Any, var index: Int, var group: RunKey,
    var continued: Boolean, var continues: Boolean, var self: Boolean = false, var layout: RunLayout? = null) {
    val adapter = WeakReference(adapter)
    var valid = true
}
private val bindingRun = ThreadLocal<Pair<View, RunBinding>>()
private val runIndexes = WeakHashMap<Any, Pair<WeakReference<List<*>>, RunStarts>>()
private val pendingAttachments = WeakHashMap<View, View.OnAttachStateChangeListener>()
private val pendingRun = WeakHashMap<View, RunBinding>()
private val runAvatars = WeakHashMap<ViewGroup, RunAvatars>()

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
        fun unbind(row: View) = runAvatars.values.forEach { it.unbind(row) }
        fun register(row: View, run: RunBinding) {
            if (!row.isAttachedToWindow || pendingRun[row] !== run || run.layout == null) return
            val host = generateSequence(row.parent) { it.parent }.filterIsInstance<ViewGroup>()
                .firstOrNull { parent -> generateSequence<Class<*>>(parent.javaClass) { it.superclass }
                    .any { it.name == "androidx.recyclerview.widget.RecyclerView" } } ?: return
            val renderer = runAvatars[host] ?: RunAvatars(host).also { runAvatars[host] = it }
            renderer.bind(row, run)
            val layout = run.layout ?: return
            if (!reported && layout.avatars.isNotEmpty() && layout.contents.isNotEmpty()) {
                reported = true
                log("TG连发定位：原头像容器=${layout.avatars.size}，实际内容=${layout.contents.size}，昵称=${layout.nicks.size}；头像只留组内最后一条")
            }
        }
        fun capture(binder: Any, row: View, run: RunBinding) {
            // 先摘账再拆旧布局。顺序反了会出两种病：
            //  1) RunAvatars.rows 仍握着旧 RunLayout，下一次 bind 判定「layout 变了」走 unbind→state.detach()，
            //     把已拆过账的旧布局再 restore 一次（气泡/昵称的保存值早被新一轮覆盖）；
            //  2) 旧布局的 avatar 登记残留在浮绘里，与新登记指向同一批视图，一帧画两颗。
            // unbind(row) 已经把这个 run 的旧布局摘账并 restore 过；这里再 dispose 一遍就是重复还原：
            // bubble 的保存值会以「第一次还原后的状态」为基准被覆盖，第二次再也还不回去。
            // 所以只在旧布局**没挂在任何行上**时才补一次 dispose（例如行刚被复用走、登记已空）。
            // 先摘账，再看这个旧布局是否还有别的行挂着（同一 layout 不该被两行共用，但复用竞态下可能）。
            unbind(row)
            val stillBound = runAvatars.values.any { it.holds(run) }
            if (!stillBound) run.layout?.dispose()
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
                // 居中灰字提示（template.m，含撤回后的「你撤回了一条消息」）不生成 RunLayout，保持原生居中且不进入连发浮绘。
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
            if (run.layout != null) register(row, run) else unbind(row)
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
            context?.first?.let(::unbind)
            val previous = bindingVB.get()
            bindingVB.set(true)
            try { chain.proceed().also {
                context?.let { (row, run) -> capture(chain.thisObject, row, run) }
            } } finally { if (previous == null) bindingVB.remove() else bindingVB.set(previous) }
        }
        // 延后激活昵称等附加组件也要登记，不能只拍第一次 k1 的组件快照。
        hook(w.vb.getDeclaredMethod("j1", Integer.TYPE)) { chain ->
            if (bindingVB.get() == true ||
                (w.extras.get(chain.thisObject) as SparseArray<*>).get(chain.getArg(0) as Int) != null) return@hook chain.proceed()
            val context = context(chain.thisObject)
            context?.first?.let(::unbind)
            chain.proceed().also { context?.let { (row, run) -> capture(chain.thisObject, row, run) } }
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
        // 原生头像保持已测量以供浮绘，但续条行高不再被头像槽撑大。
        // 直接采用 ConstraintLayout.onLayout 使用的 w.widget Y/height，不猜子视图坐标。
        hook(w.constraints.getDeclaredMethod("onMeasure", Integer.TYPE, Integer.TYPE)) { chain ->
            chain.proceed().also {
                val row = chain.thisObject as ViewGroup
                val run = runMeasurements[row]?.get() ?: return@also
                val layout = run.layout ?: return@also
                if (!run.valid || !run.continued || !on("连发合并") ||
                    View.MeasureSpec.getMode(chain.getArg(1) as Int) == View.MeasureSpec.EXACTLY) return@also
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
            row?.let { pendingRun.remove(it); unbind(it) }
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
                        if (row.isAttachedToWindow) register(row, run) else if (!pendingAttachments.containsKey(row)) {
                            // 同步接入首次 attach，在这一帧 pre-draw 前定位，不排主线程 post 队列。
                            val listener = object : View.OnAttachStateChangeListener {
                                override fun onViewAttachedToWindow(view: View) {
                                    view.removeOnAttachStateChangeListener(this)
                                    pendingAttachments.remove(view)
                                    pendingRun[view]?.let { register(view, it) }
                                }
                                override fun onViewDetachedFromWindow(view: View) = Unit
                            }
                            pendingAttachments[row] = listener
                            row.addOnAttachStateChangeListener(listener)
                        }
                    }
                }
            } finally { bindingRun.set(previous) }
        }
        // 浮绘头像盖住的那一块不吃列表的手势：按下就记下面，抬手指或长按原样转给最后一行那颗原生头像；
        // 移动超过阈值就当滑动交还列表。关闭「连发合并」时第 3 行直接返回 false，等于没装。
        hook(ViewGroup::class.java.getDeclaredMethod("dispatchTouchEvent", MotionEvent::class.java),
            counted = false) { chain ->
            val renderer = (chain.thisObject as? ViewGroup)?.let { runAvatars[it] }
            if (renderer != null && renderer.touch(chain.getArg(0) as MotionEvent)) true else chain.proceed()
        }
    } finally { feature = owner }
}

private class RunRow(val run: RunBinding, val layout: RunLayout) {
    val group get() = run.group
    val continued get() = run.continued
    /** 拆账（不是还原视图）：可见性交给下一次 apply 按 continues 重算。 */
    fun detach() = layout.dispose()
}

/**
 * 「哪一行还留着原生头像」的登记簿，同时托管连发组的浮绘头像。
 *
 * 规则来自 NagramXF（`Keeperorowner/NagramXF@d170a0e3`，
 * `TMessagesProj/src/main/java/org/telegram/ui/Cells/ChatMessageCell.java:7081`）：
 * `isAvatarVisible = needDrawAvatar() && (currentPosition == null || currentPosition.edge)` ——
 * 多格块里只有底边那一格画头像。QQ 这边在这条之上补两点：整组只画一颗头像，
 * **居底**（整组可见时头像底边贴住组内容底边）、**浮动**（组比屏幕高时贴住可视区底部跟着滚）。
 */
private class RunAvatars(private val host: ViewGroup) {
    private val rows = WeakHashMap<View, RunRow>()
    private val float = RunFloat(host) { rows }
    fun unbind(row: View) {
        val state = rows.remove(row) ?: return
        float.dropped(state)
        state.detach()
    }
    fun bind(row: View, run: RunBinding) {
        if (rows[row]?.run === run && rows[row]?.layout === run.layout) return
        unbind(row)
        run.layout?.let { layout ->
            layout.apply(run.continued, on("连发合并"))
            rows[row] = RunRow(run, layout)
            float.notifyAvatarUpdated()
        }
    }
    fun refresh() {
        val enabled = on("连发合并")
        // 有效行按当前开关重算即可（enabled=false 时 apply 本身就等于全还原）。
        // 失效行要真还原：它已经从快照里消失，这一行马上会被复用去显示别的消息，
        // 留着我们写的 INVISIBLE 会让新消息一进来就没头像。
        rows.values.forEach {
            if (it.run.valid) it.layout.apply(it.continued, enabled) else it.layout.releaseToNative()
        }
        float.notifyAvatarUpdated()
    }
    fun dispose() {
        float.dispose()
        // 这里是「关功能 / 退出聊天 / 重置」：把视图真还原给 QQ，而不是只拆账。
        rows.values.forEach { it.layout.releaseToNative() }
        rows.clear()
    }
    fun touch(event: MotionEvent): Boolean = float.touch(event)

    /** 这一行登记是否还挂着指定的 run（用于判断旧布局是否已被摘干净）。 */
    fun holds(run: RunBinding): Boolean = rows.values.any { it.run === run }
}

/**
 * 连发组的浮绘头像：布局在绑定与设置变化时完成，滚动帧只采样几何、把位置提交到同一帧的 overlay，
 * 不 requestLayout、不取消正在滚动的帧。触控只用来把长按/点击原样转给最后一行那颗原生头像。
 */
private class RunFloat(private val host: ViewGroup, private val source: () -> Map<View, RunRow>) :
    Drawable(), ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
    private class Face(val group: RunKey, val binding: RunBinding, val view: View, val target: View,
        val matrix: Matrix, val toTarget: Matrix, val rect: RectF, val dy: Float,
        /** 这一帧算出的位置被夹在本组范围内（贴住组首或组底），不是真正的「居底」，不参与偏差告警。 */
        val clamped: Boolean = false,
        /** 本帧采样时确认过：绑定仍有效、视图仍挂着。绘制只读它，不再每帧扫全表。 */
        var alive: Boolean = true) {
        /**
         * 这个面还能不能代表它那一组：绑定分组没变、这颗图仍登记在绑定里。
         * 行被复用走之后绑定会指向别的消息，这里就会是 false。
         */
        fun groupIsStillCurrent(): Boolean = binding.valid && binding.group == group &&
            binding.layout?.avatars?.any { it.image.get() === view && it.container.get() === target } == true
    }

    private val rows get() = source()
    private var faces = emptyList<Face>()
    /** 被摘下却还没在新行上接回来的组：最后画过的那一面。换源时以它为起点，掉了不会闪一下空白。 */
    private val lastFaces = HashMap<RunKey, Face>()
    private var viewport = Rect()
    private val toHost = Matrix()
    private val tmpGlobal = Matrix()
    private val tmpContentMatrix = Matrix()
    private val tmpContentRect = RectF()
    private val tmpClip = Rect()
    private val groups = LinkedHashMap<RunKey, MutableList<RunRow>>()
    private var pressed: Face? = null
    private var tracking = false
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private val slop = ViewConfiguration.get(host.context).scaledTouchSlop

    init {
        host.overlay.add(this)
        host.viewTreeObserver.addOnPreDrawListener(this)
        host.addOnAttachStateChangeListener(this)
    }

    /** 某一行被复用走了：它的头像不再属于本组，立刻从上一帧里摘掉。 */
    fun dropped(state: RunRow) {
        val containers = state.layout.avatars.mapNotNull { it.container.get() }
        if (containers.isEmpty()) return
        if (pressed?.target in containers) cancelPressed()
        // 只摘掉这一行的面，不动 viewport、不按摘后的列表重排：滚动中一行被复用走，
        // 其余组的头像位置仍由下一帧按本组边界重算，这里先缩帧能避免「跳一下再回来」。
        // 被摘的组记下最后一帧：rebind 到下一行时从同一位置接着画，不出现「空一帧」的消失。
        // 记「这一组最后画过的那一面」是为了换源时无缝续上，但被复用走的行**已经属于别的消息**：
        // 它的 image/container 现在画的是另一个人的头像。所以只在视图仍挂在同一组时才留，
        // 否则下一帧兜底会把别人的头像画到本组底部——那条「头像错乱」就是这么来的。
        for (face in faces) if (face.target in containers && face.groupIsStillCurrent()) lastFaces[face.group] = face
        if (lastFaces.size > 32) lastFaces.keys.retainAll(groups.keys)
        faces = faces.filterNot { it.target in containers }
        invalidateSelf()
    }

    private fun inHost(view: View) = Matrix().also {
        view.transformMatrixToGlobal(it)
        it.postConcat(toHost)
    }

    private fun rectangle(view: View, matrix: Matrix): RectF? {
        if (view.width <= 0 || view.height <= 0) return null
        return RectF(0f, 0f, view.width.toFloat(), view.height.toFloat()).also(matrix::mapRect)
            .takeIf { it.left.isFinite() && it.top.isFinite() && it.right.isFinite() && it.bottom.isFinite() && !it.isEmpty }
    }

    /** 只取纵向上下界时不必造 Matrix，也就省掉每帧每行的一次分配。 */
    private fun boundsInHost(view: View, out: RectF): Boolean {
        if (view.width <= 0 || view.height <= 0) return false
        tmpContentMatrix.reset()
        view.transformMatrixToGlobal(tmpContentMatrix)
        tmpContentMatrix.postConcat(toHost)
        out.set(0f, 0f, view.width.toFloat(), view.height.toFloat())
        tmpContentMatrix.mapRect(out)
        return out.left.isFinite() && out.top.isFinite() && out.bottom.isFinite()
    }

    private fun commitFrame(next: List<Face>, clip: Rect) {
        // 改 Kotlin 坐标不会让硬件 overlay 的 display list 自动失效，必须显式提交重绘；
        // 只在几何/内容变化时失效，静止时不制造无穷刷新循环。
        // 采样阶段本来就有整张登记表，这里一次性判活，绘制阶段只读标记。
        for (face in next) {
            face.alive = face.binding.valid && face.binding.group == face.group &&
                face.view.isAttachedToWindow && face.target.isAttachedToWindow &&
                rows.values.any { state ->
                    state.run === face.binding && state.layout.avatars.any {
                        it.image.get() === face.view && it.container.get() === face.target
                    }
                }
        }
        val changed = viewport != clip || next.size != faces.size || next.indices.any { i ->
            val old = faces[i]; val new = next[i]
            old.view !== new.view || old.target !== new.target || old.binding !== new.binding ||
                old.group != new.group || old.matrix != new.matrix || new.view.isDirty
        }
        faces = next
        viewport.set(clip)
        pressed?.let { old ->
            val current = next.firstOrNull { it.target === old.target && it.binding === old.binding && it.group == old.group }
            if (current == null) cancelPressed() else pressed = current
        }
        if (changed) invalidateSelf()
    }

    fun notifyAvatarUpdated() { invalidateSelf() }

    override fun onPreDraw(): Boolean {
        val started = System.nanoTime()
        try {
            return sample()
        } finally {
            CostMeter.add(COST_AVATAR, started)
        }
    }

    private fun sample(): Boolean {
        val clip = tmpClip
        clip.setEmpty()
        if (!on("连发合并") || !host.getLocalVisibleRect(clip)) {
            commitFrame(emptyList(), clip)
            return true
        }
        if (host.clipToPadding) {
            clip.left = maxOf(clip.left, host.paddingLeft)
            clip.top = maxOf(clip.top, host.paddingTop)
            clip.right = minOf(clip.right, host.width - host.paddingRight)
            clip.bottom = minOf(clip.bottom, host.height - host.paddingBottom)
        }
        val safeTop = maxOf(clip.top, host.paddingTop).toFloat()
        val safeBottom = maxOf(safeTop + 1f, minOf(clip.bottom, host.height - host.paddingBottom).toFloat())
        tmpGlobal.reset()
        host.transformMatrixToGlobal(tmpGlobal)
        if (clip.isEmpty || !tmpGlobal.invert(toHost)) { commitFrame(emptyList(), clip); return true }
        setBounds(0, 0, host.width, host.height)
        groups.clear()
        // 不在这里恢复昵称或间距，不 requestLayout，也不取消正在滚动的一帧。
        for ((row, state) in rows) if (state.run.valid && row.isAttachedToWindow && row.parent === host)
            groups.getOrPut(state.group) { ArrayList(4) }.add(state)
        val next = ArrayList<Face>(groups.size)
        for ((key, group) in groups) {
            var groupTop = Float.POSITIVE_INFINITY
            var groupBottom = Float.NEGATIVE_INFINITY
            var hasStart = false
            var hasEnd = false
            val bottoms = HashMap<RunRow, Float>(group.size)
            for (state in group) {
                var top = Float.POSITIVE_INFINITY
                var bottom = Float.NEGATIVE_INFINITY
                // 优先取气泡外层槽 contentSlots，文本/混排/表情/图片统一按真实气泡边界算整组上下界。
                val slotCandidates = state.layout.contentSlots.mapNotNull { it.get() }
                    .filter { it.isAttachedToWindow && it.visibility != View.GONE && it.width > 0 && it.height > 0 }
                val bodyViews = slotCandidates.ifEmpty {
                    state.layout.contents.mapNotNull { it.get() }
                        .filter { it.isAttachedToWindow && it.visibility != View.GONE }
                }
                for (content in bodyViews) {
                    if (!boundsInHost(content, tmpContentRect)) continue
                    top = minOf(top, tmpContentRect.top); bottom = maxOf(bottom, tmpContentRect.bottom)
                }
                if (top.isFinite() && bottom.isFinite()) {
                    groupTop = minOf(groupTop, top); groupBottom = maxOf(groupBottom, bottom)
                    hasStart = hasStart || !state.run.continued
                    hasEnd = hasEnd || !state.run.continues
                    bottoms[state] = bottom
                }
            }
            val avatars = ArrayList<RunAvatar>(group.size)
            var anyCont = false
            for (state in group) {
                if (state.run.continued || state.run.continues) anyCont = true
                avatars.addAll(state.layout.avatars)
            }
            val merged = group.size > 1 || !hasStart || !hasEnd || anyCont
            // 画哪一颗只由这一帧决定：组尾那一行（NagramXF 的底边那一格）；组尾没绑定时取最靠下的一行。
            // 不按「上帧画的是哪颗」挑，否则滚入滚出一行就换源，看着就是头像在行与行之间跳。
            val tail = group.firstOrNull { !it.run.continues }
                ?: group.maxByOrNull { bottoms[it] ?: Float.NEGATIVE_INFINITY }
            var face: Face? = null
            var anchorBottom = Float.NaN
            // 源从组尾行取；组尾这一帧拿不出可画的头像时，按「离组尾最近且可画」的行兜底。
            // 只从组尾取、拿不到就空一帧的话，组首原生头像会在「藏/亮」之间闪，
            // 而位置本来就只由组边界决定，换行取源不会让头像跳。
            val sourceRows = listOfNotNull(tail) + group.asReversed().filter { it !== tail }
            src@ for (state in sourceRows) for (avatar in state.layout.avatars) {
                // 浮绘直接画 ImageView 的 drawable，不需要容器可见；只有「真·原生藏」（QQ 本来就不给这颗头像）
                // 才不该拿来当源。以前这里读 native==VISIBLE，而我们自己刚把续条头像写成 INVISIBLE，
                // 下一帧 native 就跟着变成 INVISIBLE —— 组底那颗浮绘头像于是整颗消失（症状②）。
                if (avatar.visibility.native != View.VISIBLE && !avatar.visibility.hiddenByUs) continue
                val image = avatar.image.get() ?: continue
                // ImageView 自己也可能是 GONE（QQ 异步收合头像位）。那说明这一行此刻没有图可画，
                // 换下一行兜底；但 INVISIBLE 的图仍可画（浮绘不依赖视图可见性），继续用。
                if (image.visibility == View.GONE) continue
                val container = avatar.container.get() ?: continue
                val matrix = inHost(image)
                val rect = rectangle(image, matrix) ?: continue
                val y = floatingRunAvatarTop(groupTop, groupBottom, safeTop, safeBottom,
                    rect.height(), 2 * host.dp) ?: continue
                val wanted = groupBottom - rect.height()
                val clamped = kotlin.math.abs(y - wanted) > 0.5f
                val delta = y - rect.top
                matrix.postTranslate(0f, delta)
                val targetMatrix = inHost(container).apply { postTranslate(0f, delta) }
                val inverse = Matrix()
                if (!targetMatrix.invert(inverse)) continue
                rect.offset(0f, delta)
                val binding = group.first { owner -> avatar in owner.layout.avatars }.run
                face = Face(key, binding, image, container, matrix, inverse, rect, delta, clamped)
                lastFaces.remove(key)
                anchorBottom = minOf(groupBottom, safeBottom - 2 * host.dp)
                break@src
            }
            if (face == null && merged) {
                // 正文异步切换的一帧：这一帧暂时选不出源（组尾行未绑好、正文正在改高）。
                // 位置仍按本帧算出的组边界定——以前搬上一帧的 dy，滚动中它会滞后，下一帧弹回组底，
                // 看着就是头像「跳一下」；只有组边界这一帧都拿不到时，才退回旧偏移把它留在原地。
                val old = faces.firstOrNull { it.group == key && isCurrent(it) }
                    ?: lastFaces[key]?.takeIf { it.view.isAttachedToWindow && it.target.isAttachedToWindow }
                if (old != null && old.view.isAttachedToWindow) {
                    val matrix = inHost(old.view)
                    val rect = rectangle(old.view, matrix)
                    if (rect != null) {
                        val anchor = floatingRunAvatarTop(groupTop, groupBottom, safeTop, safeBottom,
                            rect.height(), 2 * host.dp)
                        val dy = if (anchor != null) anchor - rect.top else old.dy
                        matrix.postTranslate(0f, dy)
                        val targetMatrix = inHost(old.target).apply { postTranslate(0f, dy) }
                        val inverse = Matrix()
                        if (targetMatrix.invert(inverse)) {
                            rect.offset(0f, dy)
                            face = Face(key, old.binding, old.view, old.target, matrix, inverse, rect, dy,
                                if (anchor != null) false else old.clamped)
                            lastFaces.remove(key)
                        }
                    }
                }
            }
            // 单条消息恢复原生顶对齐头像；连发组若暂时没有浮绘源，只保留组首原生头像，绝不把续条重复头像亮出来。
            if (face != null) {
                avatars.forEach { it.hide() }
                next.add(face)
                // 「合并组头像默认居底」是规则，不是感觉：整组首尾都在屏里时，头像底边必须贴住组内容底边。
                // 偏差超过 1px 就当一次缺陷写进事件流（两秒最多一行），下次导出直接能看见差了多少。
                if (merged && hasStart && hasEnd && !anchorBottom.isNaN() && !face.clamped) {
                    reportAvatarDrift(face.rect.bottom, anchorBottom)
                }
            }
            else if (merged) group.forEach { st ->
                if (st.run.continued) st.layout.avatars.forEach { a -> a.hide() }
                else st.layout.avatars.forEach { a -> a.restore() }
            }
            else avatars.forEach { it.restore() }
        }
        commitFrame(next, clip)
        return true
    }

    /** 头像底边与组内容底边的偏差；只在「整组可见」时判，组被裁掉一半时本来就是要贴在视口边上的。 */
    private var lastDriftAt = 0L
    private fun reportAvatarDrift(avatarBottom: Float, groupBottom: Float) {
        val drift = kotlin.math.abs(avatarBottom - groupBottom)
        if (drift <= 1f) return
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastDriftAt < 2000L) return
        lastDriftAt = now
        recordQselfEvent(
            "头像未居底 : 组底=" + groupBottom.toInt() + "px 头像底=" + avatarBottom.toInt() +
                "px 差=" + drift.toInt() + "px（整组可见时应当为 0，这是缺陷）",
        )
    }

    // RecyclerView 可在两次 pre-draw 之间重绑；绘制与每个触摸事件都核对绑定身份。
    /** 触摸这类低频路径仍用它做即时判定（不依赖上一帧的采样标记）。 */
    private fun isCurrent(face: Face): Boolean = face.binding.valid && face.binding.group == face.group &&
        face.view.isAttachedToWindow && face.target.isAttachedToWindow && rows.values.any { state ->
            state.run === face.binding && state.layout.avatars.any {
                it.image.get() === face.view && it.container.get() === face.target
            }
        }

    private val clipPath = android.graphics.Path()
    override fun draw(canvas: Canvas) {
        val roundOn = on("头像圆角")
        val pct = (store()?.getInt(AVATAR_RADIUS, Miuix.AVATAR_RADIUS_PERCENT) ?: Miuix.AVATAR_RADIUS_PERCENT).coerceAtLeast(0)
        for (face in faces) {
            if (!face.alive || !face.view.isAttachedToWindow || !face.target.isAttachedToWindow) continue
            val save = canvas.save()
            canvas.clipRect(viewport)
            canvas.concat(face.matrix)
            if (roundOn && face.view.width > 0 && face.view.height > 0) {
                val r = avatarCorner(minOf(face.view.width, face.view.height), pct).toFloat()
                if (r > 0f) {
                    clipPath.reset()
                    clipPath.addRoundRect(0f, 0f, face.view.width.toFloat(), face.view.height.toFloat(), r, r,
                        android.graphics.Path.Direction.CW)
                    canvas.clipPath(clipPath)
                }
            }
            // 不调 face.view.draw(canvas)：那个视图还挂在消息列表的层级里，硬件加速下 draw() 会回放它自己的
            // display list，遮罩层上就可能带出上一帧的内容（叠影、亮度不对）。ImageView 的画法本来就是
            // 「按自己坐标空间画 drawable」，这里照做，裁剪与圆角已经在上面设好。
            val drawable = (face.view as? android.widget.ImageView)?.drawable
            // 没有 drawable 就这一帧不画：fallback 到 view.draw() 会回放它自己的 display list，
            // 正是遮罩层叠影的来源（这行注释上面已经写明）。宁可空一帧，不要鬼影。
            drawable?.draw(canvas)
            canvas.restoreToCount(save)
        }
    }

    private fun cancelPressed() {
        val face = pressed ?: return
        val now = android.os.SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, downX, downY, 0)
        cancel.transform(face.toTarget)
        try { face.target.dispatchTouchEvent(cancel) } finally { cancel.recycle(); pressed = null }
    }

    fun touch(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            if (!on("连发合并")) return false
            pressed = faces.lastOrNull { isCurrent(it) && viewport.contains(event.x.toInt(), event.y.toInt()) && it.rect.contains(event.x, event.y) }
            tracking = pressed != null
            downX = event.x; downY = event.y; dragging = false
        }
        if (!tracking) return false
        // DOWN 先让列表停旧惯性；之后列表就是触摸目标，只走 onTouchEvent。
        if (event.actionMasked == MotionEvent.ACTION_DOWN && host.onInterceptTouchEvent(event)) {
            cancelPressed(); dragging = true
        }
        host.onTouchEvent(event)
        if (!on("连发合并") || pressed?.let { !isCurrent(it) } == true) cancelPressed()
        val move = kotlin.math.abs(event.x - downX) > slop || kotlin.math.abs(event.y - downY) > slop ||
            event.actionMasked == MotionEvent.ACTION_POINTER_DOWN
        if (!dragging && move) { cancelPressed(); dragging = true }
        pressed?.let { face ->
            val copy = MotionEvent.obtain(event)
            copy.transform(face.toTarget)
            try { face.target.dispatchTouchEvent(copy) } finally { copy.recycle() }
        }
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            pressed = null; tracking = false
        }
        return true
    }

    private fun detach() {
        cancelPressed()
        if (tracking) {
            val now = android.os.SystemClock.uptimeMillis()
            val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, downX, downY, 0)
            try { host.onTouchEvent(cancel) } finally { cancel.recycle(); tracking = false }
        }
        faces = emptyList()
        lastFaces.clear()
        viewport.setEmpty()
        if (host.viewTreeObserver.isAlive) host.viewTreeObserver.removeOnPreDrawListener(this)
        host.overlay.remove(this)
    }

    fun dispose() {
        detach()
        host.removeOnAttachStateChangeListener(this)
    }

    override fun onViewDetachedFromWindow(view: View) = detach()

    override fun onViewAttachedToWindow(view: View) {
        host.overlay.add(this)
        if (host.viewTreeObserver.isAlive) host.viewTreeObserver.addOnPreDrawListener(this)
        notifyAvatarUpdated()
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(filter: ColorFilter?) = Unit
    @Deprecated("Drawable opacity") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * 居底：头像底边贴住组内容底边；组比可视区高时贴住可视区底部（留 gap），整组在可视区外不画。
 * 位置只由这一帧的组边界与可视区决定——不跟内容中心，不看上一帧，所以滚动时不会在两个锚点之间跳。
 */
internal fun floatingRunAvatarTop(groupTop: Float, groupBottom: Float, viewportTop: Float,
    viewportBottom: Float, height: Float, gap: Float): Float? {
    if (!groupTop.isFinite() || !groupBottom.isFinite() || !height.isFinite() || height <= 0f ||
        !viewportTop.isFinite() || !viewportBottom.isFinite() || viewportBottom <= viewportTop ||
        !gap.isFinite() || gap < 0f || groupTop > groupBottom) return null
    if (groupBottom <= viewportTop || groupTop >= viewportBottom) return null
    // 头像只能落在「本组的纵向范围」与「可视区」的交集里。原来的 minOf 只夹了上界：
    // 组刚滚到屏幕底部时（组首在可视区下沿之上不到一个头像高），它会算到可视区底部那个 y，
    // 而那个 y 在组首之上 —— 头像跑到上一组的内容上，压在别人气泡的文字上，这就是「一坨」。
    // 下界因此必须是组首与可视区上沿的较大者：宁可头像贴住组首，也不许越出本组去画。
    val low = maxOf(groupTop, viewportTop)
    val high = minOf(groupBottom, viewportBottom - gap) - height
    // 组本身比可视区矮、却被夹掉时（组首在可视区上沿附近、组底刚好在视口下沿之外），
    // 旧实现返回 low＝贴组首，头像就压到本组第一条的文字上，看着像「错位」。
    // 居底是规则：只要组底还在屏幕里，就贴组底；组底真的出了屏幕，才夹到可视区下沿。
    if (high <= low) return maxOf(low, minOf(groupBottom, viewportBottom - gap) - height)
    return (groupBottom - height).coerceIn(low, high)
}

fun refreshChatLayout() {
    runAvatars.values.forEach { it.refresh() }
    pendingRun.values.forEach { run -> run.layout?.apply(run.continued, on("连发合并")) }
}

fun resetChatLayout() {
    // 关功能是「真还原」：先把每行登记里的头像/昵称可见性写回原值，再拆表。
    // 只 dispose（拆账不动视图）会让关掉开关后头像仍然缺席——那些 INVISIBLE 是我们写的。
    runAvatars.values.forEach { it.dispose() }
    pendingAttachments.entries.toList().forEach { (view, listener) -> view.removeOnAttachStateChangeListener(listener) }
    // pendingRun 里可能还有没进 runAvatars 登记的行（刚绑上、还没 attach）：同样真还原。
    pendingRun.values.forEach { it.layout?.releaseToNative() }
    runAvatars.clear(); pendingRun.clear(); runIndexes.clear(); pendingAttachments.clear()
    runVisibilities.clear(); releasedVisibilities.clear(); runMeasurements.clear(); bindingRun.remove()
}

/**
 * 连发组里这一行要不要保留原生头像。NagramXF 的判据是「多格块的底边那一格画头像」，
 * 换到 QQ 的连发组就是「这一行后面没有同组的下一条」（`continues == false`）。
 * 关掉「连发合并」时全部还原，和改前的原生表现一致。
 */
internal fun avatarVisibleInRun(continues: Boolean, enabled: Boolean): Boolean = !enabled || !continues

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

