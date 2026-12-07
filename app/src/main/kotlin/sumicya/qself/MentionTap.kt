// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.app.AlertDialog
import android.content.Intent
import android.os.Parcelable
import android.text.Spannable
import android.text.SpannableString
import android.text.style.ClickableSpan
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.TextView
import java.util.WeakHashMap

/**
 * 群消息里的 @ 可点：把 `@名字` 找出来、贴上点击段、点开对应资料卡。
 *
 * 判据：三张表（`mentions` 文本→@元素、`mentionDown` 按下点、`openMention` 打开动作）
 * 的所有者只有本文件；`MessageStyle.kt` 只在刷新与还原时调 `refreshMentionSpans` /
 * `resetMentionSpans`，不直接摸表。
 *
 * 失败语义：找不到 `@名字` 的元素跳过；原有链接与宿主点击段优先，只补缺失的；
 * 查不到 UID 对应的 QQ 号时弹一句话说明，不静默失败。
 * 边数：一个安装入口、两个刷新/还原入口，三张表全部文件内私有。
 */

/**
 * 收集子树里所有的消息正文 TextView（类名精确匹配 AIOMsgTextView）。
 *
 * 原来写的是 `sequence { ... yieldAll(textViews(...)) }`：每条文本消息渲染时都会走这条路，
 * 而递归每下一层就分配一个 Sequence 协程对象。改成显式栈把结果填进调用方给的列表，
 * 复用同一个 ArrayList，不再每层分配。
 */
private fun collectTextViews(root: View, into: MutableList<TextView>) {
    val stack = ArrayDeque<View>()
    stack.addLast(root)
    while (stack.isNotEmpty()) {
        val v = stack.removeLast()
        if (v is TextView && v.javaClass.name == "com.tencent.qqnt.aio.widget.AIOMsgTextView") into.add(v)
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) stack.addLast(v.getChildAt(i))
    }
}

internal data class MentionRange(val start: Int, val end: Int, val uin: Long, val uid: String)
/** 按元素顺序匹配；重复名字不总是指向首个，偏移使用 Android 的 UTF-16 单位。 */
internal fun mentionRanges(text: String, elements: List<Triple<String, Long, String>>): List<MentionRange> {
    var cursor = 0
    return elements.mapNotNull { (name, uin, uid) ->
        if (name.length < 2 || !name.startsWith("@")) return@mapNotNull null
        val start = text.indexOf(name, cursor)
        if (start < 0) return@mapNotNull null
        cursor = start + name.length
        if (uin <= 0 && !uid.startsWith("u_")) null else MentionRange(start, cursor, uin, uid)
    }
}
private class AtSpan(private val open: (View) -> Unit) : ClickableSpan() {
    override fun onClick(widget: View) = open(widget)
}
private val mentions = WeakHashMap<TextView, List<Triple<String, Long, String>>>()
private val mentionDown = WeakHashMap<TextView, Triple<Float, Float, Long>>()
private fun clearAtSpans(v: TextView): SpannableString {
    val text = SpannableString(v.text)
    text.getSpans(0, text.length, AtSpan::class.java).forEach(text::removeSpan)
    return text
}
private var openMention: ((View, MentionRange) -> Unit)? = null
private fun applyMentions(v: TextView) {
    val text = clearAtSpans(v)
    if (on("At可点")) for (range in mentionRanges(text.toString(), mentions[v].orEmpty())) {
        // 原有链接和宿主点击段优先；只补缺失的 @ 对象链接。
        if (text.getSpans(range.start, range.end, ClickableSpan::class.java).isNotEmpty()) continue
        text.setSpan(AtSpan { openMention?.invoke(it, range) }, range.start, range.end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    v.text = text
}
fun clickableMentions() {
    val root = textRoot()
    val relation = cls("com.tencent.relation.common.api.IRelationNTUinAndUidApi")
    val lookup = relation.getMethod("getUinFromUid", String::class.java)
    val api = cls("com.tencent.mobileqq.qroute.QRoute").getMethod("api", Class::class.java)
    val all = cls("com.tencent.mobileqq.profilecard.data.AllInOne").getConstructor(String::class.java, Integer.TYPE)
    val profile = cls("com.tencent.mobileqq.profilecard.activity.FriendProfileCardActivity")
    openMention = { view, range ->
        runCatching {
            val uin = if (range.uin > 0) range.uin.toString() else lookup.invoke(api.invoke(null, relation), range.uid) as? String
            require(!uin.isNullOrBlank() && uin.toLongOrNull()?.let { it > 0 } == true) { "暂未找到此 UID 对应的 QQ 号：${range.uid}" }
            view.context.startActivity(Intent(view.context, profile).apply {
                putExtra("AllInOne", all.newInstance(uin, 35) as Parcelable)
                if (view.context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }.onFailure { AlertDialog.Builder(view.context).setTitle("无法打开 At 对象").setMessage(it.message).setPositiveButton("好", null).show() }
    }
    hook(textBind(), gated = false) { chain ->
        chain.proceed().also {
            val body = root.invoke(chain.thisObject) as? View ?: return@also
            val record = msgRecordOf(chain.getArg(1))
            val elements = if (record?.get("chatType") == 2) (record.get("elements") as? List<*>).orEmpty().mapNotNull { e ->
                val t = e?.get("textElement") ?: return@mapNotNull null
                if ((t.get("atType") as? Int ?: 0) == 0) null else Triple(t.get("content") as? String ?: "",
                    t.get("atUid") as? Long ?: 0L, t.get("atNtUid") as? String ?: "")
            } else emptyList()
            val found = ArrayList<TextView>(4)
            collectTextViews(body, found)
            for (v in found) { mentions[v] = elements; applyMentions(v) }
        }
    }
    hook(cls("com.tencent.qqnt.aio.widget.SelectableTextView").getDeclaredMethod("onTouchEvent", MotionEvent::class.java), gated = false) { chain ->
        val v = chain.thisObject as? TextView ?: return@hook chain.proceed()
        val event = chain.getArg(0) as MotionEvent
        if (!on("At可点") || v !in mentions) return@hook chain.proceed()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> mentionDown[v] = Triple(event.x, event.y, event.eventTime)
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> mentionDown.remove(v)
            MotionEvent.ACTION_UP -> {
                val down = mentionDown.remove(v)
                val slop = ViewConfiguration.get(v.context).scaledTouchSlop
                if (down != null && event.eventTime - down.third < ViewConfiguration.getLongPressTimeout() &&
                    kotlin.math.abs(event.x - down.first) < slop && kotlin.math.abs(event.y - down.second) < slop) {
                    val layout = v.layout
                    val x = event.x - v.totalPaddingLeft + v.scrollX
                    val y = event.y - v.totalPaddingTop + v.scrollY
                    if (layout != null && y >= 0 && y < layout.height) {
                        val line = layout.getLineForVertical(y.toInt())
                        if (x >= layout.getLineLeft(line) && x <= layout.getLineRight(line)) {
                            val offset = layout.getOffsetForHorizontal(line, x)
                            val text = v.text as? android.text.Spanned
                            val spans = text?.getSpans(offset, offset, AtSpan::class.java)
                            spans?.firstOrNull { text.getSpanStart(it) <= offset && offset < text.getSpanEnd(it) }?.let {
                                val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                                try { chain.proceed(arrayOf<Any?>(cancel)) } finally { cancel.recycle() }
                                it.onClick(v); return@hook true
                            }
                        }
                    }
                }
            }
        }
        chain.proceed()
    }
}

private fun textBind() = cls(TEXT_COMPONENT).getDeclaredMethod("d1", Integer.TYPE,
    cls("com.tencent.aio.data.msglist.a"), List::class.java)
private fun textRoot() = cls(TEXT_COMPONENT).getDeclaredMethod("f1")

internal fun refreshMentionSpans() { mentions.keys.toList().forEach(::applyMentions) }
internal fun resetMentionSpans() {
    mentions.keys.toList().forEach { it.text = clearAtSpans(it) }
    mentions.clear(); mentionDown.clear(); openMention = null
}
