// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.roundToInt

/**
 * 页面进入与返回转场：点哪一行就从那一行展开，返回手势有进度就把同一套变换反着收。
 *
 * 为什么整块搬（判据动手前定，可复算）：从每页只播一次的入场变换，到 predictive back
 * 的三种注册（OnBackInvokedCallback / OnBackAnimationCallback / 旧 onBackPressed），
 * 再到返回落定与关闭时的交接，是同一件事的三段。注册与注销必须一一对应，散在别处
 * 就会漏注销。实测：搬出符号被原文件引用 4 处（enteredActivities/pageContent/
 * pageEnter/pageAnimations），块内引用原文件只有 View.dp，无回路。
 *
 * 边界：只改 transform（动画在 RenderThread 跑），不动布局、不加逐帧监听——这是
 * 上一版逐帧展开掉帧后整段删掉换来的结论，别再往里加 onPreDraw。
 * 失败语义：回调注册失败时退回旧按键回调，返回键不会失效。
 * 边数：三个注册点（返回回调、动画回调、旧按键回调）对一个还原口，优先级写在同一个函数里。
 */

// ---- 页面进入：从你点的那一行展开。只改 transform（动画在 RenderThread 跑），不动布局、不加逐帧监听。
//
// 旧版「页面动画」在 onPreDraw 里逐帧给列表子视图做下展开，滚动时每帧都要算一遍，已经因为掉帧整段删掉；
// 而且 `pageAnimations()` 一直没在 `looks()` 里装上，等于那版过渡从未生效。这一版每个页面只播一次：
// 起点取最后一次点按的位置（预测你从哪一行进来），没有点按就落回中心；返回手势有进度就把同一套变换反着收。

/** 返回手势进度 → 页面收缩比例：0 不动，1 收到 0.94。 */
internal fun backScale(progress: Float): Float = 1f - 0.06f * progress.coerceIn(0f, 1f)

/** 返回手势进度 → 横向让位（px）：左边缘滑出时向右让 10% 宽，右边缘反过来。 */
internal fun backShift(progress: Float, width: Int, edgeLeft: Boolean): Float =
    (if (edgeLeft) 1f else -1f) * width.coerceAtLeast(0) * 0.10f * progress.coerceIn(0f, 1f)

// 进页参数按 Miuix：SCALE_X/SCALE_Y 0.9→1（各向同性），220ms，
// cubic-bezier(0.34, 1.56, 0.64, 1)，pivot 用视图自身的中心。
// 不再从 alpha 0 开始：整页透明会把窗口底色（暗色安全区）透出来，正是截图里那条暗带。
private val ENTER_MS = Miuix.ENTER_MS.toLong()
private const val ENTER_SCALE = 0.9f
/** 关闭那一支的终点比例（与开启那支同为 0.9）。 */
private const val EXIT_SCALE = 0.9f
private val EXIT_MS = Miuix.EXIT_MS.toLong()

/** Miuix 弹簧曲线：不是 Material 的 emphasized，也不是 NagramXF 的 EASE_OUT_QUINT。 */
private fun spring() = android.view.animation.PathInterpolator(0.34f, 1.56f, 0.64f, 1f)

/** 同一个根 700ms 内只展开一次：Activity 恢复与 AIO 建页会同时来报同一个页面。 */
private val enteredPages = WeakHashMap<View, Long>()

/** 正在播放的进入动画。热重载时必须把半截 transform 还原。 */
private val activeEnterViews = WeakHashMap<View, Boolean>()

/**
 * 跳过一次进页也留一行：验收时要能分清「根本没触发」和「触发了但被挡住」。
 * 少了这一行，五次连开只导出三条收尾时，就只能靠猜是闸挡的、还是页面不该动。
 */
private fun recordEnterSkip(reason: String, source: String, detail: String = "") {
    recordQselfEvent("页面进入 : 跳过 来源=$source 原因=$reason${if (detail.isEmpty()) "" else " $detail"}")
}

/** 已经展开过的 Activity：退对话框、选图页回来再恢复前台时不再播一遍。 */
internal val enteredActivities = WeakHashMap<Activity, Boolean>()

/** 这个页面能不能整体缩放：悬浮窗（对话框式 Activity）与带 SurfaceView 的页面（相机、视频）保持原样。 */
private fun pageAnimatable(activity: Activity): Boolean {
    val window = activity.window ?: return false
    if (window.isFloating) return false
    return !hasSurface(window.decorView, intArrayOf(600))
}

private fun pageAnimatable(view: View): Boolean {
    val activity = generateSequence(view.context) { (it as? android.content.ContextWrapper)?.baseContext }
        .filterIsInstance<Activity>().firstOrNull() ?: return true
    return pageAnimatable(activity)
}

private fun hasSurface(v: View, budget: IntArray): Boolean {
    if (budget[0]-- <= 0) return false
    if (v is android.view.SurfaceView) return true
    if (v is ViewGroup) for (i in 0 until v.childCount) if (hasSurface(v.getChildAt(i), budget)) return true
    return false
}

/** Activity 的整页根：android.R.id.content 的第一个孩子；没有孩子就用 content 自己。 */
internal fun pageContent(activity: Activity): View? {
    val content = activity.window?.decorView?.findViewById<ViewGroup>(android.R.id.content) ?: return null
    if (content.childCount == 0) return content
    // content 里正常情况下只有一个孩子；QQ 偶尔会再塞一层浮层，取面积最大的那个当页面根。
    return (0 until content.childCount).map(content::getChildAt)
        .maxByOrNull { it.width.toLong() * it.height } ?: content
}

/** 会话页的整页根：从消息列表往上走到 android.R.id.content 下面那一层。 */
private fun pageRootOf(v: View): View {
    var cur = v
    while (true) {
        val parent = cur.parent as? ViewGroup ?: return cur
        if (parent.id == android.R.id.content) return cur
        cur = parent
    }
}

internal fun pageEnter(view: View?, source: String, wholePage: Boolean = false) {
    val v = view ?: return
    if (!on("页面过渡动效")) return recordEnterSkip("开关未开", source)
    if (!android.animation.ValueAnimator.areAnimatorsEnabled()) return recordEnterSkip("系统动画已关", source)
    if (!pageAnimatable(v)) return recordEnterSkip("页面不可动", source, "类=${v.javaClass.simpleName}")
    // 等它真正接进窗口、量出尺寸之后再向上找整页根：AIO 建页那一刻视图还没挂到页面上。
    OnceLaidOut(WeakReference(v), source) { playEnter(if (wholePage) pageRootOf(it) else it, source) }.start()
}

/**
 * 进页：按 Miuix 弹簧做——scale 0.9→1、220ms、cubic-bezier(0.34, 1.56, 0.64, 1)、pivot 居中。
 * 不从 alpha 0 开始：整页透明会把窗口底色透出来，暗色安全区就会在顶部闪一条。
 */
private fun playEnter(v: View, source: String) {
    if (!on("页面过渡动效")) return recordEnterSkip("开关未开", source)
    if (!android.animation.ValueAnimator.areAnimatorsEnabled()) return recordEnterSkip("系统动画已关", source)
    if (v.width <= 0 || v.height <= 0) return recordEnterSkip("尺寸未定", source, "尺寸=${v.width}x${v.height}")
    // 同一个根 700ms 内只进一次：Activity 恢复与 AIO 建页会同时来报同一个页面。
    val now = android.os.SystemClock.uptimeMillis()
    val sinceLast = now - (enteredPages[v] ?: 0L)
    if (sinceLast < 700L) return recordEnterSkip("700ms 去重", source, "距上次=${sinceLast}ms")
    enteredPages[v] = now
    activeEnterViews[v] = true
    // 上一次返回手势的半路位移必须在这里清掉：cancel() 会丢掉被取消动画的 withEndAction
    //（AOSP ViewPropertyAnimator 的 onAnimationCancel 把它从 mAnimatorOnEndMap 里删掉），
    // 而 backSettle 的归零正写在那个 endAction 里；不清的话新页面会带着最多 10% 屏宽的横向偏移进来。
    val leftoverShift = v.translationX
    v.animate().cancel()
    v.pivotX = v.width / 2f          // NagramXF 动的是铺满窗口的容器，pivot 即中心
    v.pivotY = v.height / 2f
    v.translationX = 0f
    v.scaleX = ENTER_SCALE
    v.scaleY = ENTER_SCALE
    v.alpha = 1f
    v.animate().scaleX(1f).scaleY(1f)
        .setDuration(ENTER_MS)
        .setInterpolator(spring())
        // 收尾不能写在 withEndAction 里：ViewPropertyAnimator 被 cancel 时会把 endAction 从表里删掉
        //（AOSP ViewPropertyAnimator.java:1091-1096），页面就永久停在半截，下一次进来是「缩着、四周留边」。
        // setListener 的 onAnimationEnd 在 cancel 之后仍会回调（ValueAnimator.cancel → endAnimation →
        // notifyEndListeners），复位和 alpha 都得在这里兜住——alpha 留在 0 就是整页看不见。
        .setListener(object : android.animation.AnimatorListenerAdapter() {
            private var cancelled = false

            override fun onAnimationCancel(animation: android.animation.Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(animation: android.animation.Animator) {
                // 先抓「动画停在视图上的状态」，复位之后就没了：自然结束应读到 1.0/1.0/1.0。
                val restX = v.scaleX
                val restY = v.scaleY
                val restA = v.alpha
                v.animate().setListener(null)
                v.scaleX = 1f
                v.scaleY = 1f
                v.alpha = 1f
                v.translationX = 0f
                v.pivotX = v.width / 2f
                v.pivotY = v.height / 2f
                activeEnterViews.remove(v)
                recordQselfEvent(
                    "进入收尾 : ${if (cancelled) "取消" else "自然结束"} " +
                        "收尾前 比例=${(restX * 1000).roundToInt() / 1000f}," +
                        "${(restY * 1000).roundToInt() / 1000f} 透明=${(restA * 1000).roundToInt() / 1000f}",
                )
            }
        })
        .start()
    recordQselfEvent(
        "页面进入 : 来源=$source 尺寸=${v.width}x${v.height} " +
            "${ENTER_SCALE}→1 透明1 ${ENTER_MS}ms 清位移=${leftoverShift.roundToInt()}px",
    )
}

/** 等这个视图真正量出尺寸的第一帧（最多四帧），在绘制前把起始状态摆好；超时就当这页不该动，安静退出。 */
private class OnceLaidOut(
    private val view: WeakReference<View>,
    private val source: String,
    private val action: (View) -> Unit,
) :
    View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
    private var waited = 0

    fun start() {
        val v = view.get() ?: return
        if (v.isAttachedToWindow) watch(v) else v.addOnAttachStateChangeListener(this)
    }

    private fun watch(v: View) {
        val observer = v.viewTreeObserver
        if (v.isAttachedToWindow && observer.isAlive) observer.addOnPreDrawListener(this) else stop(v)
    }

    override fun onViewAttachedToWindow(v: View) {
        v.removeOnAttachStateChangeListener(this)
        watch(v)
    }

    override fun onViewDetachedFromWindow(v: View) = stop(v)

    override fun onPreDraw(): Boolean {
        val v = view.get() ?: return true
        if (v.width > 0 && v.height > 0) {
            stop(v)
            action(v)
        } else if (++waited >= 4) {
            stop(v)
            // 四帧还没量出尺寸就当这页不该动；留一行，免得把「没等到」记成「没触发」。
            // 带上来源，跟另外六道早退同一格式：判据里 `grep "页面进入 : 跳过" | grep 来源=`
            // 才数得全，不会把这一支漏在分母外。
            recordEnterSkip("四帧内未量出尺寸", source, "尺寸=${v.width}x${v.height}")
        }
        return true
    }

    private fun stop(v: View) {
        v.removeOnAttachStateChangeListener(this)
        if (v.viewTreeObserver.isAlive) v.viewTreeObserver.removeOnPreDrawListener(this)
    }
}

/** 返回手势进度直接映射到页面的 transform；只有 QQ 已启用预测性返回时才会收到进度事件。 */
private fun backApply(root: View, progress: Float, edgeLeft: Boolean) {
    if (!android.animation.ValueAnimator.areAnimatorsEnabled()) return
    root.animate().cancel()
    root.pivotX = if (edgeLeft) 0f else root.width.toFloat()
    root.pivotY = root.height / 2f
    root.scaleX = backScale(progress)
    root.scaleY = backScale(progress)
    root.translationX = backShift(progress, root.width, edgeLeft)
}

private fun backSettle(root: View) {
    root.animate().scaleX(1f).scaleY(1f).alpha(1f).translationX(0f)
        .setDuration(ENTER_MS)
        .setInterpolator(spring())
        // 同上：withEndAction 会在 cancel 时被丢弃，改用 setListener 才保证复位跑到。
        .setListener(object : android.animation.AnimatorListenerAdapter() {
            private var cancelled = false

            override fun onAnimationCancel(animation: android.animation.Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(animation: android.animation.Animator) {
                val restX = root.scaleX
                val restY = root.scaleY
                root.animate().setListener(null)
                root.scaleX = 1f
                root.scaleY = 1f
                root.alpha = 1f
                root.translationX = 0f
                root.pivotX = root.width / 2f
                root.pivotY = root.height / 2f
                recordQselfEvent(
                    "返回收尾 : ${if (cancelled) "取消" else "自然结束"} " +
                        "收尾前比例=${(restX * 1000).roundToInt() / 1000f},${(restY * 1000).roundToInt() / 1000f}",
                )
            }
        })
        .start()
}

/**
 * 退页：按关闭那一支收成 scale 0.9（160ms、Miuix 弹簧），不把整页透明掉；
 * 收尾之后才把返回交回 QQ——上游把 `removeFragmentFromStackInternal` 放进
 * `onCloseAnimationEndRunnable`（ActionBarLayout.java:2955-2962），动画没跑完不摘页。
 * 改前这里直接调 `backSettle`：把滑到一半的页面弹回 1.0 再让 QQ 摘掉，肉眼看是「先缩一下又弹回原大小」。
 */
private fun backClose(root: View, handoff: () -> Unit, canHandoff: () -> Boolean = { true }) {
    var handed = false
    fun once() {
        if (handed) return
        handed = true
        if (!canHandoff()) return
        handoff()
        // 复位放在交回之后：页面可能被 QQ 复用，留在 alpha 0 就是整页看不见。
        root.animate().setListener(null)
        root.alpha = 1f
        root.scaleX = 1f
        root.scaleY = 1f
        root.translationX = 0f
        root.pivotX = root.width / 2f
        root.pivotY = root.height / 2f
    }
    if (!android.animation.ValueAnimator.areAnimatorsEnabled()) {
        recordQselfEvent("页面退出 : 跳过 原因=系统动画已关")
        return once()
    }
    root.animate().cancel()
    root.pivotX = root.width / 2f          // 关闭那一支不重取 pivot；容器铺满窗口，中心即 pivot
    root.pivotY = root.height / 2f
    root.animate().scaleX(EXIT_SCALE).scaleY(EXIT_SCALE).translationX(0f)
        .setDuration(EXIT_MS)
        .setInterpolator(spring())
        .setListener(object : android.animation.AnimatorListenerAdapter() {
            private var cancelled = false

            override fun onAnimationCancel(animation: android.animation.Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(animation: android.animation.Animator) {
                val restA = root.alpha
                val restX = root.scaleX
                recordQselfEvent(
                    "退出收尾 : ${if (cancelled) "取消" else "自然结束"} " +
                        "比例=${(restX * 1000).roundToInt() / 1000f} " +
                        "透明=${(restA * 1000).roundToInt() / 1000f}",
                )
                once()
            }
        })
        .start()
    // 兜底：动画被系统丢掉（视图提前 detach 之类）时也不把返回吞掉。
    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ once() }, EXIT_MS + 80L)
}

/**
 * 返回手势的观察者：所有事件原样转发，进度只用来给页面做 transform。
 * QQ 注册的 OnBackAnimationCallback 在这里换一个包装件；注销时按原引用换回去，行为与不装模块时一致。
 */
private class BackDispatcher(activity: Activity, private val base: OnBackInvokedDispatcher) : OnBackInvokedDispatcher {
    private val activity = WeakReference(activity)
    private data class Forward(
        val priority: Int,
        val original: OnBackInvokedCallback,
        val wrapped: OnBackInvokedCallback,
    )
    private val forwards = ArrayList<Forward>()

    override fun registerOnBackInvokedCallback(priority: Int, callback: OnBackInvokedCallback) {
        val target: OnBackInvokedCallback =
            if (callback is OnBackAnimationCallback) BackGesture(activity, callback) else Plain(callback)
        synchronized(forwards) { forwards += Forward(priority, callback, target) }
        base.registerOnBackInvokedCallback(priority, target)
    }

    override fun unregisterOnBackInvokedCallback(callback: OnBackInvokedCallback) {
        val target = synchronized(forwards) {
            val index = forwards.indexOfFirst { it.original === callback }
            if (index >= 0) forwards.removeAt(index).wrapped else null
        } ?: callback
        base.unregisterOnBackInvokedCallback(target)
    }

    /** 把 QQ 已登记的回调换回真实 dispatcher，避免下一代继续收到旧包装器。 */
    fun dispose() {
        val old = synchronized(forwards) { forwards.toList().also { forwards.clear() } }
        old.forEach { entry ->
            (entry.wrapped as? BackGesture)?.dispose()
            runCatching { base.unregisterOnBackInvokedCallback(entry.wrapped) }
            runCatching { base.registerOnBackInvokedCallback(entry.priority, entry.original) }
        }
    }

    fun refresh() {
        synchronized(forwards) { forwards.map { it.wrapped } }
            .forEach { (it as? BackGesture)?.resetForToggle() }
    }

    private class Plain(private val delegate: OnBackInvokedCallback) : OnBackInvokedCallback {
        override fun onBackInvoked() = delegate.onBackInvoked()
    }
}

private class BackGesture(private val activity: WeakReference<Activity>, private val delegate: OnBackAnimationCallback) :
    OnBackAnimationCallback {
    private var root: WeakReference<View>? = null
    private var edgeLeft = true
    private var maxProgress = 0f
    private var frames = 0
    private var startedAt = 0L
    private var closing = false
    private var disposed = false

    override fun onBackStarted(backEvent: BackEvent) {
        if (disposed) return delegate.onBackStarted(backEvent)
        startedAt = android.os.SystemClock.uptimeMillis()
        frames = 0
        maxProgress = 0f
        edgeLeft = backEvent.swipeEdge != BackEvent.EDGE_RIGHT
        val activity = activity.get()
        root = WeakReference(if (on("页面过渡动效")) activity?.let { pageContent(it)?.takeIf { pageAnimatable(it) } } else null)
        delegate.onBackStarted(backEvent)
    }

    override fun onBackProgressed(backEvent: BackEvent) {
        if (disposed || !on("页面过渡动效")) {
            resetForToggle()
            return delegate.onBackProgressed(backEvent)
        }
        val progress = backEvent.progress.coerceIn(0f, 1f)
        frames++
        if (progress > maxProgress) maxProgress = progress
        root?.get()?.let { backApply(it, progress, edgeLeft) }
        delegate.onBackProgressed(backEvent)
    }

    override fun onBackCancelled() {
        if (disposed) return delegate.onBackCancelled()
        root?.get()?.let(::backSettle)
        report("取消")
        delegate.onBackCancelled()
    }

    override fun onBackInvoked() {
        if (disposed || !on("页面过渡动效")) return delegate.onBackInvoked()
        // 过渡期间吞掉重复的返回：上游拿 transitionAnimationInProgress 挡这一下。
        if (closing) return
        val v = root?.get()
        report("提交")
        if (v == null) return delegate.onBackInvoked()
        closing = true
        backClose(v, { delegate.onBackInvoked() }, { !disposed && on("页面过渡动效") })
    }

    fun resetForToggle() {
        root?.get()?.let(::resetPageTransform)
        root = null
        closing = false
    }

    fun dispose() {
        disposed = true
        resetForToggle()
    }

    /** 没有进度事件就不写这行：那说明 QQ 没启用预测性返回，写了只会变成噪声。 */
    private fun report(result: String) {
        if (frames == 0) return
        recordQselfEvent(
            "返回预测 : $result 边=${if (edgeLeft) "左" else "右"} 进度=最大${(maxProgress * 100).roundToInt()}% " +
                "帧=$frames 用时=${android.os.SystemClock.uptimeMillis() - startedAt}ms",
        )
    }
}

private val backDispatchers = WeakHashMap<Activity, BackDispatcher>()

private fun predictiveBack() {
    hook(Activity::class.java.getMethod("getOnBackInvokedDispatcher"), gated = false) { chain ->
        val real = chain.proceed() as? OnBackInvokedDispatcher ?: return@hook chain.proceed()
        val activity = chain.thisObject as? Activity ?: return@hook real
        if (activity.window?.isFloating == true) return@hook real
        backDispatchers.getOrPut(activity) { BackDispatcher(activity, real) }
    }
}

private fun resetPageTransform(view: View) {
    view.animate().cancel()
    view.animate().setListener(null)
    view.alpha = 1f
    view.scaleX = 1f
    view.scaleY = 1f
    view.translationX = 0f
    view.pivotX = view.width / 2f
    view.pivotY = view.height / 2f
}

/** 关闭开关时立即清掉当前页面变换，dispatcher 包装继续保留以便重新打开后接住回调。 */
internal fun refreshPageAnimations() {
    if (on("页面过渡动效")) return
    (activeEnterViews.keys.toList() + enteredPages.keys.toList()).distinct().forEach(::resetPageTransform)
    activeEnterViews.clear()
    enteredPages.clear()
    enteredActivities.clear()
    backDispatchers.values.toList().forEach { it.refresh() }
}

/** 热重载的完整页面动效清理：状态、半截变换、预测返回包装器一起收口。 */
internal fun resetPageAnimations() {
    (activeEnterViews.keys.toList() + enteredPages.keys.toList()).distinct().forEach(::resetPageTransform)
    activeEnterViews.clear()
    enteredPages.clear()
    enteredActivities.clear()
    backDispatchers.values.toList().forEach { it.dispose() }
    backDispatchers.clear()
}

/**
 * 装入全部页面进入动效。页签、会话、群聊、普通页面各走一条钩子，最终都落到 `pageEnter`：
 * 同一个页面根只展开一次，所以 Activity 恢复与 AIO 建页同时到达也不会播两遍。
 */
fun pageAnimations() {
    runCatching {
        val controller = cls("com.tencent.mobileqq.activity.home.impl.TabFrameControllerImpl")
        val frameFrag = cls("com.tencent.mobileqq.app.FrameFragment")
        val bfCls = cls("com.tencent.mobileqq.app.bf")
        val getContentView = bfCls.getDeclaredMethod("getContentView").apply { isAccessible = true }
        val updateAfter = controller.getDeclaredMethod(
            "updateUIAfterTabChange",
            frameFrag,
            String::class.java,
            String::class.java,
            bfCls,
        )
        hook(updateAfter, gated = false) { chain ->
            chain.proceed().also {
                if (!on("页面过渡动效")) return@also
                val newTag = chain.args.getOrNull(1) as? String ?: return@also
                val oldTag = chain.args.getOrNull(2) as? String ?: return@also
                if (newTag == oldTag || oldTag.isEmpty()) return@also
                val frame = chain.args.getOrNull(3) ?: return@also
                val content = runCatching { getContentView.invoke(frame) as? View }.getOrNull() ?: return@also
                pageEnter(content, "页签")
            }
        }
    }
    // 会话与群聊共用 AIO：消息列表一建出来，就从它所在的整页根展开，标题栏与消息区一起进来。
    runCatching {
        val msgListVB = cls("com.tencent.mobileqq.aio.msglist.AIOMsgListVB")
        val helpParam = cls("com.tencent.mvi.api.help.a")
        val onCreate = generateSequence<Class<*>>(msgListVB) { it.superclass }
            .mapNotNull { c -> c.declaredMethods.firstOrNull { it.name == "onCreateView" && it.parameterTypes.size == 1 && it.parameterTypes[0] == helpParam } }
            .firstOrNull()
        if (onCreate != null) {
            hook(onCreate.apply { isAccessible = true }, gated = false) { chain ->
                chain.proceed().also { res ->
                    if (msgListVB.isInstance(chain.thisObject) && on("页面过渡动效")) {
                        (res as? View)?.let { pageEnter(it, "会话或群聊", wholePage = true) }
                    }
                }
            }
        }
    }
    runCatching { predictiveBack() }
}
