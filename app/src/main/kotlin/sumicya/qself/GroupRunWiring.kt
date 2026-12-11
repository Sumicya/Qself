// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.view.View
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/**
 * 「连发合并」用到的全部 QQ 内部句柄，装的时候一次性解析。
 *
 * 原来这 89 个 val 和 481 行的逻辑挤在同一个函数里：装的时候哪一行抛了，
 * 看不出是解析失败还是钩子里失败；想读逻辑的人要先翻过一百行 getDeclaredMethod。
 *
 * 解析顺序有依赖（component → avatarType → avatarImage 这样链下去），
 * 类体属性的初始化顺序就是书写顺序，所以顺序原样保留，不要重排。
 * 任何一个解析不出来都会在构造时抛，由 installFeature 接住、整项回滚 —— 与原来一致。
 */
internal class GroupRunWiring {
    val fasterViewType = cls("android.widget.FasterTextView")
    val fasterWrapperClass = cls("com.tencent.fastertextview.wrapper.a")
    val fasterWrapperView = fasterWrapperClass.getDeclaredMethod("g").apply { isAccessible = true }
    val fasterWrapperSetPad = fasterWrapperClass.getDeclaredMethod("l", Integer.TYPE, Integer.TYPE, Integer.TYPE, Integer.TYPE).apply { isAccessible = true }
    val fasterWrapperSetMinH = fasterWrapperClass.getDeclaredMethod("j", Integer.TYPE).apply { isAccessible = true }
    val fasterWrapperSetMinW = fasterWrapperClass.getDeclaredMethod("k", Integer.TYPE).apply { isAccessible = true }
    val adapter = cls("com.tencent.aio.part.root.panel.content.firstLevel.msglist.mvx.vb.ui.adapter.a")
    val data = adapter.getMethod("d0")
    val head = adapter.getMethod("i0")
    val differ = cls("com.tencent.aio.part.root.panel.content.firstLevel.msglist.mvx.vb.ui.adapter.differ.AutoCancelAsyncListDiffer")
    val current = differ.getDeclaredMethod("u")
    val committed = differ.getDeclaredMethod("j", List::class.java,
        cls("com.tencent.aio.part.root.panel.content.firstLevel.msglist.mvx.vb.ui.adapter.differ.e"))
    val differAdapters = WeakHashMap<Any, WeakReference<Any>>()
    val vb = cls("com.tencent.mobileqq.aio.msglist.holder.AIOBubbleMsgItemVB")
    val vbRoot = vb.getMethod("s1")
    val vbTemplate = vb.getDeclaredField("d").apply { isAccessible = true }
    val templateClass = cls("com.tencent.mobileqq.aio.msglist.holder.template.n")
    val tplAvatar = templateClass.getDeclaredMethod("a")
    val tplContent = templateClass.getDeclaredMethod("b")
    val tplNick = templateClass.getDeclaredMethod("e")
    val tplTail = templateClass.getDeclaredMethod("i")
    val tplHead = templateClass.getDeclaredMethod("u")
    val tplReceiver = cls("com.tencent.mobileqq.aio.msglist.holder.template.g")
    val tplSender = cls("com.tencent.mobileqq.aio.msglist.holder.template.l")
    val registry = vb.getMethod("o1")
    val components = cls("com.tencent.mobileqq.aio.msglist.holder.g").getMethod("get")
    val component = cls("com.tencent.mobileqq.aio.msglist.holder.component.c")
    val componentRoot = component.getMethod("f1")
    val componentBubble = component.getMethod("h1")
    val componentSlot = component.getMethod("i1")
    val extras = vb.getDeclaredField("G").apply { isAccessible = true }
    val constraints = cls("androidx.constraintlayout.widget.ConstraintLayout")
    val params = cls("androidx.constraintlayout.widget.ConstraintLayout\$LayoutParams")
    val constraintFields = ConstraintFields(params)
    val widget = params.getDeclaredMethod("getConstraintWidget")
    val widgetType = cls("androidx.constraintlayout.solver.widgets.ConstraintWidget")
    val widgetY = widgetType.getDeclaredMethod("getY")
    val widgetHeight = widgetType.getDeclaredMethod("getHeight")
    val measured = View::class.java.getDeclaredMethod("setMeasuredDimension", Integer.TYPE, Integer.TYPE)
        .apply { isAccessible = true }
    val avatarType = cls("com.tencent.mobileqq.aio.msglist.holder.component.avatar.AIOAvatarContentComponent")
    val avatarImage = avatarType.method("C1").apply { isAccessible = true }
    val avatarLongClick = avatarType.getDeclaredMethod("w1", avatarType, View::class.java).apply { isAccessible = true }
    val nickType = cls("com.tencent.mobileqq.aio.msglist.holder.component.nick.pit.AIONickComponentV2")
    val slotNickType = cls("com.tencent.mobileqq.aio.msglist.holder.component.nick.slot.AIONickComponentV4")
    val contentType = cls("com.tencent.mobileqq.aio.msglist.holder.component.BaseContentComponent")
    val mixType = cls("com.tencent.mobileqq.aio.msglist.holder.base.BaseMixContentComponent")
    val mixFgGetter = mixType.getDeclaredMethod("j2").apply { isAccessible = true }
    val mixImagesGetter = mixType.getDeclaredMethod("l2").apply { isAccessible = true }
    val mixTextsGetter = mixType.getDeclaredMethod("m2").apply { isAccessible = true }
    val aioMixType = cls("com.tencent.mobileqq.aio.msglist.holder.component.mix.AIOMixContentComponent")
    val aioMixContainerGetter = aioMixType.getDeclaredMethod("G2").apply { isAccessible = true }
    val replyType = cls("com.tencent.mobileqq.aio.msglist.holder.component.reply.AIOReplyComponent")
    val replyContainerGetter = replyType.getDeclaredMethod("f3").apply { isAccessible = true }
    val textType = cls("com.tencent.mobileqq.aio.msglist.holder.component.text.AIOTextContentComponent")
    val textContentGetter = textType.getDeclaredMethod("k2").apply { isAccessible = true }
    val textMsgContentType = cls("com.tencent.mobileqq.aio.msg.TextMsgContent")
    val textFgField = textMsgContentType.getDeclaredField("b").apply { isAccessible = true }
    val textSelectableField = textMsgContentType.getDeclaredField("c").apply { isAccessible = true }
    val textLinearField = textMsgContentType.getDeclaredField("d").apply { isAccessible = true }
    val textWrapperField = textMsgContentType.getDeclaredField("e").apply { isAccessible = true }
    val textRelField = textMsgContentType.getDeclaredField("f").apply { isAccessible = true }
    val textViewGetter = textMsgContentType.getDeclaredMethod("l").apply { isAccessible = true }
    val aiMsgClass = cls("com.tencent.mobileqq.aio.msg.ai")
    val textUpdateBubble = textMsgContentType.getDeclaredMethod("H", aiMsgClass).apply { isAccessible = true }
    val textBindEntry = textMsgContentType.getDeclaredMethod("e", aiMsgClass).apply { isAccessible = true }
    val textApplyPadR = textMsgContentType.getDeclaredMethod("r", cls("com.tencent.mobileqq.aio.msglist.holder.skin.AIOBubbleSkinInfo"), aiMsgClass).apply { isAccessible = true }
    val textApplyPadS = textMsgContentType.getDeclaredMethod("s", cls("com.tencent.mobileqq.aio.msglist.holder.skin.AIOBubbleSkinInfo"), aiMsgClass).apply { isAccessible = true }
    val textAddExtA = textMsgContentType.getDeclaredMethod("A", View::class.java, aiMsgClass, Integer.TYPE).apply { isAccessible = true }
    val textUpdateRichF = textMsgContentType.getDeclaredMethod("F", aiMsgClass, cls("com.tencent.qqnt.kernel.nativeinterface.LinkInfo")).apply { isAccessible = true }
    val pttType = cls("com.tencent.mobileqq.aio.msglist.holder.component.ptt.AIOPttContentComponent")
    val unsupportType = cls("com.tencent.mobileqq.aio.msglist.holder.component.text.AIOUnsuportContentComponent")
    val unsupportTextGetter = unsupportType.getDeclaredMethod("Y1").apply { isAccessible = true }
    val skinInfoType = cls("com.tencent.mobileqq.aio.msglist.holder.skin.AIOBubbleSkinInfo")
    val msgItemClass = cls("com.tencent.mobileqq.aio.msg.AIOMsgItem")
    val paddingType = cls("com.tencent.mobileqq.aio.msglist.holder.skin.padding.j")
    val paddingCalc = paddingType.getDeclaredMethod("a", msgItemClass)
    val padLeft = paddingType.getDeclaredField("a").apply { isAccessible = true }
    val padRight = paddingType.getDeclaredField("b").apply { isAccessible = true }
    val padTop = paddingType.getDeclaredField("c").apply { isAccessible = true }
    val padBottom = paddingType.getDeclaredField("d").apply { isAccessible = true }
    val richPaddingType = cls("com.tencent.mobileqq.aio.msglist.holder.skin.padding.h")
    val richPaddingCalc = richPaddingType.getDeclaredMethod("a", msgItemClass)
    val richPadLeft = richPaddingType.getDeclaredField("j").apply { isAccessible = true }
    val richPadRight = richPaddingType.getDeclaredField("k").apply { isAccessible = true }
    val richPadTop = richPaddingType.getDeclaredField("l").apply { isAccessible = true }
    val richPadBottom = richPaddingType.getDeclaredField("m").apply { isAccessible = true }
    val richReplyTextTop = richPaddingType.getDeclaredField("n").apply { isAccessible = true }
    val richQuoteInnerPad = richPaddingType.getDeclaredField("o").apply { isAccessible = true }
    val holderMarginClass = cls("com.tencent.mobileqq.aio.msglist.holder.c")
}
