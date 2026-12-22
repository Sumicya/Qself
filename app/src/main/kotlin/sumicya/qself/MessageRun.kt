// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.graphics.drawable.Drawable
import android.util.SparseArray
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.roundToInt

/**
 * 消息连发（TG 式成组）：同一个人连续发几条时，昵称只留在组首，续条收紧上间距；
 * 头像不逐条重复：整组只画一颗浮绘头像，居底并随组滚动。
 *
 * 判据（动手前定，可复算）：这批代码围绕一张「视图 → 组绑定」表（runMeasurements /
 * runVisibilities / runIndexes / runAvatars），绑定、测量、布局、还原四步共用同一份
 * 状态。groupRuns() 装钩子，refreshChatLayout/resetChatLayout 是它的开关口，
 * 三者必须同文件，否则「谁记的账谁还原」就跨文件了。气泡表面与行约束几何独立放在
 * MessageBubbleLayout.kt；头像浮绘绘制器独立放在 RunAvatarOverlay.kt。两处只消费本文件
 * 的绑定与布局状态，不另建一套状态账本。
 * 实测：搬出符号被 Chat.kt 引用 2 处（runSenderPair/continuesMessageRun），
 * 向内依赖 Chat.kt 的 msgId/isSelfMsg/follows/record 四条小工具（无回路）。
 * 边数：对外四个纯几何函数（runTopGap / compactMessageTop / nagramBubbleRadii / nagramRowMargins）加一个运行组安装入口；气泡圆角与内边距的读数也在这里，只有设置页写它们。
 *     顶距的唯一定义是 runTopGap：气泡行边距与行间距收紧都调它，别处不许再写一遍 1/2 这个判断。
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
 * 气泡行边距（[nagramRowMargins]）与行间距收紧（[compactMessageTop]）都从它取值，
 * 改一处即改全部。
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

/** 松手时恢复成谁写的值：只有视图上仍是我们写的那个值，才回到 native；GONE 也要恢复。 */
internal fun releasedVisibility(native: Int, override: Int?, lastWritten: Int?, shown: Int?): Int {
    val owner = override ?: lastWritten
    return if (owner != null && shown == lastWritten) {
        if (owner == View.INVISIBLE && native == View.INVISIBLE) releasedRunVisibility(native) else native
    } else native
}

/** 浮绘头像源必须已有 drawable；INVISIBLE 仍可绘制，GONE 与未加载状态跳过。 */
internal fun runAvatarSourceAvailable(imageVisibility: Int, hasDrawable: Boolean): Boolean =
    imageVisibility != View.GONE && hasDrawable

/** 缓存 Face 必须仍属于原绑定、原布局、原 drawable 与原 ImageView 几何。 */
internal fun runAvatarSnapshotCurrent(
    bindingValid: Boolean, groupMatches: Boolean, layoutMatches: Boolean,
    viewAttached: Boolean, targetAttached: Boolean, imageVisible: Boolean,
    drawableMatches: Boolean, imageMatrixMatches: Boolean, imagePaddingMatches: Boolean,
    cropToPaddingMatches: Boolean, imageSizeMatches: Boolean, avatarRegistered: Boolean,
): Boolean = bindingValid && groupMatches && layoutMatches && viewAttached && targetAttached &&
    imageVisible && drawableMatches && imageMatrixMatches && imagePaddingMatches &&
    cropToPaddingMatches && imageSizeMatches && avatarRegistered

/** 活动 Face 还要确认 View 行仍登记在原 RunBinding/RunLayout 下。 */
internal fun runAvatarActiveBindingCurrent(
    snapshotCurrent: Boolean, rowBindingMatches: Boolean, layoutBindingMatches: Boolean,
): Boolean = snapshotCurrent && rowBindingMatches && layoutBindingMatches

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
    private val inherited = runVisibilities[view] ?: releasedVisibilities.remove(view)?.owner
    /** 上一轮登记（同一视图）留给我们的「最后写入值」：用来分辨这 INVISIBLE/GONE 是谁写的。 */
    private var lastWritten: Int? = inherited?.lastWritten
    /**
     * 此刻这个视图本来的可见性。上一轮把 native 留在了 Recording 里，复用行必须继承它；
     * 否则昵称被我们写成 GONE 后，下一轮会把 GONE 当成 QQ 原生状态，组首的 ID/称号就再也回不来。
     */
    var native: Int = inherited?.native ?: view.visibility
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
        val v = view.get()
        // 只在我们**确实占着**隐藏、且视图上那个值仍是**我们写的**时，才恢复。
        // 昵称用 GONE、头像用 INVISIBLE；旧实现只认 INVISIBLE，导致组首的 ID/称号
        // 一旦被续条隐藏过，复用到组首时永远回不来。
        // 新实例的 override 从 null 开始，但 lastWritten 会从上一轮继承；所以这里认
        // lastWritten，不认 override——否则复用到组首时仍会跳过恢复。
        if (value == null && v != null && lastWritten != null && lastWritten == v.visibility) {
            native = releasedVisibility(native, override, lastWritten, v.visibility)
        }
        override = value
        v?.let {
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
        // 只在「我们确实占着隐藏且视图上仍是我们写的值」时才留记录：
        // 下一轮必须知道这个 INVISIBLE/GONE 是我们写的，并继承 native，否则会把隐藏当成 QQ 原生状态。
        // 新实例可能还没 apply（override=null），但 lastWritten 已从上一轮继承，同样要留记录。
        if (lastWritten != null && key.visibility == lastWritten) {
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
    val contentSlots = slots.map { WeakReference(it) }
    fun apply(continued: Boolean, enabled: Boolean) {
        val next = enabled && continued
        if (compact != next) { compact = next; root.get()?.requestLayout() }
        if (measuredContinues != continues) { measuredContinues = continues; root.get()?.requestLayout() }
        spacing.forEach { it.apply(enabled && continued) }
        // 昵称根里包含等级/称号 block；整块隐藏，ID、称号、昵称才一起只留组首。
        // 先更新昵称可见性，使 RowGeometry.apply() 能依据当前是否显示组首 ID 计算正文上边距。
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
internal class RunBinding(var item: Any, adapter: Any, var index: Int, var group: RunKey,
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

