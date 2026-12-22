// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.view.View
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/**
 * 连发组头像的可见性账本。
 *
 * 浮绘层已移除：组内最后一条保留原生头像，前面各行由 [RunVisibility] 藏掉。
 * 本文件只回答「这个视图现在的可见性是谁写的」，不持有布局与绘制状态。
 * 文件名沿用历史名；浮绘层已移除。
 */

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

internal val runVisibilities = WeakHashMap<View, RunVisibility>()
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
/** 关功能/重置时清空可见性账本；视图本身的可见性由 releaseToNative 先写回。 */
internal fun resetRunAvatarState() {
    runVisibilities.clear()
    releasedVisibilities.clear()
}

internal class RunAvatar(container: View) {
    val container = WeakReference(container)
    val visibility = RunVisibility(container)
    fun hide() = visibility.apply(View.INVISIBLE)
    fun restore() = visibility.apply(null)
}
/**
 * 连发组里这一行要不要保留原生头像。NagramXF 的判据是「多格块的底边那一格画头像」，
 * 换到 QQ 的连发组就是「这一行后面没有同组的下一条」（`continues == false`）。
 * 关掉「连发合并」时全部还原，和改前的原生表现一致。
 */
internal fun avatarVisibleInRun(continues: Boolean, enabled: Boolean): Boolean = !enabled || !continues

