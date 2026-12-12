// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import kotlin.math.roundToInt

/**
 * 「气泡统一」的间距归零。
 *
 * 三层各自都会加内边距：外层 BubbleSurface 四周 5dp、内层 skin.padding、富文本的
 * replyTextTop / quoteInnerPad。只压其中一层就会叠出双倍留白，所以这三层必须一起压，
 * 且各自挂在各自的计算入口上——分散在 groupRuns 里时漏掉一组不会有任何报错，
 * 只表现为某类气泡比别的高几 dp。
 *
 * 关闭「气泡统一」时一律走 chain.proceed()，等于没装。
 */
internal class BubblePadding(private val w: GroupRunWiring) {
    fun install() {
        val skinBgInfoClass = cls("com.tencent.mobileqq.aio.msglist.holder.skin.AIOBubbleSkinInfo\$BackgroundImageInfo")
        for (minGetter in listOf("f", "g")) {
            hook(skinBgInfoClass.getDeclaredMethod(minGetter)) { chain ->
                if (on("气泡统一")) 0 else chain.proceed()
            }
        }
        for (getterName in listOf("a", "b", "c", "d")) {
            hook(w.holderMarginClass.getDeclaredMethod(getterName)) { chain ->
                if (on("连发合并") || on("气泡统一")) 0 else chain.proceed()
            }
        }
        for (getterName in listOf("b", "c", "d", "e")) {
            hook(w.paddingType.getDeclaredMethod(getterName)) { chain ->
                if (on("气泡统一")) 0 else chain.proceed()
            }
        }
        for (getterName in listOf("j", "k", "l", "n", "o")) {
            hook(w.richPaddingType.getDeclaredMethod(getterName)) { chain ->
                if (on("气泡统一")) 0 else chain.proceed()
            }
        }
        hook(w.richPaddingType.getDeclaredMethod("m")) { chain ->
            if (on("气泡统一")) (4 * android.content.res.Resources.getSystem().displayMetrics.density).roundToInt() else chain.proceed()
        }
        fun compactBubblePadding(target: Any) {
            if (!on("气泡统一")) return
            // 外层 BubbleSurface 已设置统一的四周 5dp 内边距，内层 skin.padding 必须置 0 防止双重叠加。
            w.padLeft.setInt(target, 0)
            w.padRight.setInt(target, 0)
            w.padTop.setInt(target, 0)
            w.padBottom.setInt(target, 0)
        }
        hook(w.paddingCalc) { chain ->
            chain.proceed().also { compactBubblePadding(chain.thisObject) }
        }
        hook(w.richPaddingCalc) { chain ->
            chain.proceed().also {
                compactBubblePadding(chain.thisObject)
                if (!on("气泡统一")) return@also
                val density = android.content.res.Resources.getSystem().displayMetrics.density
                w.richPadLeft.setInt(chain.thisObject, 0)
                w.richPadRight.setInt(chain.thisObject, 0)
                w.richPadTop.setInt(chain.thisObject, 0)
                // 富文本最后一行留白＝气泡内边距本身的底部（与外层 v.setPadding 同一语义）。
                // 以前这里另取 GAP_XS(4) —— 外层 8、富文本 4，同类气泡高矮差一截，正是「气泡高度/间距」与
                // 头像贴底错位的共同上游。三层从这一版起只认 [Miuix.BUBBLE_PAD_DP]。
                w.richPadBottom.setInt(chain.thisObject, (Miuix.BUBBLE_PAD_DP * density).roundToInt())
                w.richReplyTextTop.setInt(chain.thisObject, 0)
                w.richQuoteInnerPad.setInt(chain.thisObject, 0)
            }
        }
    }
}
