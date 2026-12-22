// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import kotlin.math.roundToInt

/**
 * 气泡内边距的唯一策略。
 *
 * QQ 把边距拆在外层视图、skin padding 与 rich-text padding 三条链上。
 * 这里只保留一份外层边缘值；内层全部归零，避免默认值、滑杆值与 QQ 自身
 * padding 叠成两套底部留白。此对象只算像素，不碰 Android View，可在 JVM 上验证。
 */
internal data class BubblePaddingPlan(val edgePx: Int)

internal fun bubblePaddingPlan(density: Float, paddingDp: Float): BubblePaddingPlan {
    if (!density.isFinite() || density <= 0f) return BubblePaddingPlan(0)
    val safeDp = if (paddingDp.isFinite()) paddingDp.coerceIn(0f, 16f) else Miuix.BUBBLE_PAD_DP
    return BubblePaddingPlan((safeDp * density).roundToInt().coerceAtLeast(0))
}

/**
 * 把 QQ 的多层 padding 收敛到一层：外层由 [BubbleSurface] 直接写入，
 * 这里只负责让内层 getter / 计算器一律返回 0。
 *
 * 反射句柄由 GroupRunWiring 在装配阶段一次性解析；任一入口不存在时，
 * 由 feature 安装层整体标记失败，不在单条消息绘制时重复查找方法。
 */
internal class BubblePadding(private val w: GroupRunWiring) {
    fun install() {
        val skinBgInfoClass = cls("com.tencent.mobileqq.aio.msglist.holder.skin.AIOBubbleSkinInfo\$BackgroundImageInfo")

        for (getter in listOf("f", "g")) {
            hook(skinBgInfoClass.getDeclaredMethod(getter)) { chain ->
                if (on("气泡统一")) 0 else chain.proceed()
            }
        }

        // 皮肤底图在 QQ 生成气泡时就被换透明，外层玻璃才是唯一底板；
        // 逐 View 清背景保留为兜底，不再承担主路径。
        val skinDrawableClass = cls("com.tencent.mobileqq.aio.msglist.holder.skin.AIOBubbleSkinInfo\$b")
        hook(skinDrawableClass.getDeclaredMethod("a")) { chain ->
            if (on("气泡统一")) ColorDrawable(Color.TRANSPARENT) else chain.proceed()
        }

        for (getter in listOf("a", "b", "c", "d")) {
            hook(w.holderMarginClass.getDeclaredMethod(getter)) { chain ->
                if (on("连发合并") || on("气泡统一")) 0 else chain.proceed()
            }
        }

        for (getter in listOf("b", "c", "d", "e")) {
            hook(w.paddingType.getDeclaredMethod(getter)) { chain ->
                if (on("气泡统一")) 0 else chain.proceed()
            }
        }

        for (getter in listOf("j", "k", "l", "n", "o")) {
            hook(w.richPaddingType.getDeclaredMethod(getter)) { chain ->
                if (on("气泡统一")) 0 else chain.proceed()
            }
        }

        // richPaddingType.m() 与字段 m 都代表富文本底部留白；外层已经承担边缘，这里归零。
        hook(w.richPaddingType.getDeclaredMethod("m")) { chain ->
            if (on("气泡统一")) 0 else chain.proceed()
        }

        fun clearSkinPadding(target: Any) {
            if (!on("气泡统一")) return
            w.padLeft.setInt(target, 0)
            w.padRight.setInt(target, 0)
            w.padTop.setInt(target, 0)
            w.padBottom.setInt(target, 0)
        }

        hook(w.paddingCalc) { chain ->
            chain.proceed().also { clearSkinPadding(chain.thisObject) }
        }

        hook(w.richPaddingCalc) { chain ->
            chain.proceed().also {
                if (!on("气泡统一")) return@also
                w.richPadLeft.setInt(chain.thisObject, 0)
                w.richPadRight.setInt(chain.thisObject, 0)
                w.richPadTop.setInt(chain.thisObject, 0)
                w.richPadBottom.setInt(chain.thisObject, 0)
                w.richReplyTextTop.setInt(chain.thisObject, 0)
                w.richQuoteInnerPad.setInt(chain.thisObject, 0)
            }
        }
    }
}
