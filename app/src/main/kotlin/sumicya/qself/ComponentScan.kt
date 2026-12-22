// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.util.SparseArray
import android.view.View
import android.view.ViewGroup

/**
 * 把一条消息的组件表扫成「头像 / 昵称 / 正文 / 槽位 / 气泡面」五组。
 *
 * 原来这段 when 嵌在 capture() 里第四层，六种组件各一段、共用五个收集表，
 * 读的人要同时记住「当前是哪类组件」和「这张表已经收到什么」。拆出来以后，
 * 扫描只负责认类型、收视图；组装（哪张表进 RunLayout、槽位怎么兜底）留在 capture。
 *
 * 判定顺序不能改：avatar → nick → content(BaseContentComponent) → mix/text/ptt/unsupported。
 * BaseContentComponent 是 mix/text/ptt/unsupported 的共同父类，排在前面会把它们全吞掉。
 */
internal class ComponentScan(private val w: GroupRunWiring) {
    val avatars = ArrayList<RunAvatar>()
    val avatarSlots = ArrayList<View>()
    val nicks = ArrayList<View>()
    val contents = ArrayList<View>()
    val slots = ArrayList<View>()
    val bubbles = ArrayList<BubbleSurface>()

    /**
     * 一个实例反复用：capture() 在滚动绑定的主线程上跑，每次绑定新造六个 ArrayList
     * 是白白摊到滚动手感上的开销。调用方在安装时建一次，这里开跑先清空。
     */
    fun run(binder: Any) {
        avatars.clear(); avatarSlots.clear(); nicks.clear()
        contents.clear(); slots.clear(); bubbles.clear()
        val table = w.components.invoke(w.registry.invoke(binder)) as SparseArray<*>
        val active = w.extras.get(binder) as SparseArray<*>
        val all = (0 until table.size()).map { table.valueAt(it) } +
            (0 until active.size()).map { active.valueAt(it) }
        // 主表 + 已激活附加表 G；不是把未创建容器的 f.a 全部拿来猜。
        for (c in all.filterNotNull().distinct()) {
            when {
                w.avatarType.isInstance(c) -> {
                    val view = w.componentRoot.invoke(c) as? View ?: continue
                    val image = w.avatarImage.invoke(c) as? View ?: continue
                    (w.componentSlot.invoke(c) as? View)?.let { avatarSlots.add(it) }
                    if (avatars.none { it.container.get() === view }) avatars.add(RunAvatar(view, image))
                }
                (w.nickType.isInstance(c) || w.slotNickType.isInstance(c)) -> {
                    // 昵称根里还有等级/称号 block；根和 slot 都登记，续条才能把 ID+称号一起藏掉。
                    (w.componentRoot.invoke(c) as? View)?.let { nicks.add(it) }
                    (w.componentSlot.invoke(c) as? View)?.let { if (nicks.none { n -> n === it }) nicks.add(it) }
                }
                w.contentType.isInstance(c) -> {
                    val rootView = w.componentRoot.invoke(c) as? View
                    val bubbleView = runCatching { w.componentBubble.invoke(c) as? View }.getOrNull()
                    (rootView ?: bubbleView)?.let { contents.add(it) }
                    // VB.H1 改的是 w.component.i1().layoutParams.topMargin，不是 VB 根视图。
                    (w.componentSlot.invoke(c) as? View)?.let { slots.add(it) }
                    if (w.mixType.isInstance(c) && rootView != null) {
                        val inners = ArrayList<View>()
                        val wrappers = ArrayList<Any>()
                        bubbleView?.let(inners::add)
                        (runCatching { w.mixFgGetter.invoke(c) as? View }.getOrNull())?.let(inners::add)
                        if (w.aioMixType.isInstance(c)) {
                            (runCatching { w.aioMixContainerGetter.invoke(c) as? View }.getOrNull())?.let(inners::add)
                        }
                        if (rootView is ViewGroup && rootView.childCount > 0) {
                            rootView.getChildAt(0)?.let(inners::add)
                        }
                        (runCatching { w.mixTextsGetter.invoke(c) as? Iterable<*> }.getOrNull())?.forEach { tw ->
                            if (tw != null) wrappers.add(tw)
                            (runCatching { tw?.let { w.fasterWrapperView.invoke(it) as? View } }.getOrNull())?.let(inners::add)
                        }
                        (runCatching { w.mixImagesGetter.invoke(c) as? Iterable<*> }.getOrNull())?.forEach { iv ->
                            (iv as? View)?.let(inners::add)
                        }
                        val quote = if (w.replyType.isInstance(c)) {
                            val replyBox = (runCatching { w.replyContainerGetter.invoke(c) as? ViewGroup }.getOrNull())
                                ?: (rootView as? ViewGroup)?.getChildAt(0) as? ViewGroup
                            replyBox?.let(inners::add)
                            val q = replyBox?.findViewById<View>(0x7f0a5c31) ?: replyBox?.getChildAt(0)
                            (q as? ViewGroup)?.findViewById<View>(0x7f0a5c11)?.let(inners::add)
                            q
                        } else null
                        bubbles.add(BubbleSurface(rootView, inners, quote, fasterWrappers = wrappers, clipTarget = bubbleView))
                    } else if (w.textType.isInstance(c) && (rootView ?: bubbleView) != null) {
                        val tmc = runCatching { w.textContentGetter.invoke(c) }.getOrNull()
                        val fg = runCatching { tmc?.let { w.textFgField.get(it) as? View } }.getOrNull()
                        val sel = runCatching { tmc?.let { w.textSelectableField.get(it) as? View } }.getOrNull()
                        val linear = runCatching { tmc?.let { w.textLinearField.get(it) as? View } }.getOrNull()
                        val rel = runCatching { tmc?.let { w.textRelField.get(it) as? View } }.getOrNull()
                        val wrapper = runCatching { tmc?.let { w.textWrapperField.get(it) } }.getOrNull()
                        val tv = runCatching { tmc?.let { w.textViewGetter.invoke(it) as? View } }.getOrNull()
                        val surfaceTarget = rootView ?: bubbleView!!
                        bubbles.add(
                            BubbleSurface(
                                surfaceTarget,
                                listOfNotNull(bubbleView, fg, sel, linear, rel, tv),
                                fasterWrappers = listOfNotNull(wrapper),
                                clipTarget = bubbleView,
                            )
                        )
                    } else if (w.pttType.isInstance(c) && (bubbleView ?: rootView) != null) {
                        val surfaceTarget = rootView ?: bubbleView!!
                        val inners = if (rootView != null && bubbleView != null && rootView !== bubbleView) listOf(bubbleView) else emptyList()
                        bubbles.add(BubbleSurface(surfaceTarget, inners, clipTarget = bubbleView))
                    } else if (w.unsupportType.isInstance(c)) {
                        (runCatching { w.unsupportTextGetter.invoke(c) as? View }.getOrNull())?.let { tv ->
                            bubbles.add(BubbleSurface(tv, compactPadding = true, clipTarget = tv))
                        }
                    }
                }
            }
        }
    }
}
