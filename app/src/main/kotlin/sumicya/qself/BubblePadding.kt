// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.content.res.Resources
import kotlin.math.roundToInt

/**
 * 气泡内边距的唯一策略。
 *
 * QQ 把边距拆在外层视图、skin padding 与 rich-text padding 三条链上。
 * 外层与富文本底部使用同一份用户配置；skin、回复文本顶部和引用内层归零，
 * 避免默认值、滑杆值与 QQ 自身 padding 叠成三套真相。
 *
 * 此对象只计算像素，不接触 Android View，能在 JVM 上用反例验证。
 */
internal data class BubblePaddingPlan(
    val outerPx: Int,
    val skinPx: Int,
    val richBottomPx: Int,
    val replyTextTopPx: Int,
    val quoteInnerPx: Int,
)

internal fun bubblePaddingPlan(density: Float, paddingDp: Float): BubblePaddingPlan {
    if (!density.isFinite() || density <= 0f) return BubblePaddingPlan(0, 0, 0, 0, 0)
    val safeDp = if (paddingDp.isFinite()) paddingDp.coerceIn(0f, 16f) else Miuix.BUBBLE_PAD_DP
    val edge = (safeDp * density).roundToInt().coerceAtLeast(0)
    return BubblePaddingPlan(
        outerPx = edge,
        skinPx = 0,
        richBottomPx = edge,
        replyTextTopPx = 0,
        quoteInnerPx = 0,
    )
}

/** 每次进入钩子都读取最新偏好；滑杆变更后不缓存旧密度或旧 dp 值。 */
private fun currentBubblePaddingPlan() = bubblePaddingPlan(
    Resources.getSystem().displayMetrics.density,
    bubblePaddingDp(),
)

/**
 * 将 QQ 的多层 padding 收敛到 BubblePaddingPlan。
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

        for (getter in listOf("a", "b", "c", "d")) {
            hook(w.holderMarginClass.getDeclaredMethod(getter)) { chain ->
                if (on("连发合并") || on("气泡统一")) 0 else chain.proceed()
            }
        }

        for (getter in listOf("b", "c", "d", "e")) {
            hook(w.paddingType.getDeclaredMethod(getter)) { chain ->
                if (on("气泡统一")) currentBubblePaddingPlan().skinPx else chain.proceed()
            }
        }

        for (getter in listOf("j", "k", "l", "n", "o")) {
            hook(w.richPaddingType.getDeclaredMethod(getter)) { chain ->
                if (!on("气泡统一")) chain.proceed()
                else {
                    val plan = currentBubblePaddingPlan()
                    when (getter) {
                        "n" -> plan.replyTextTopPx
                        "o" -> plan.quoteInnerPx
                        else -> 0
                    }
                }
            }
        }

        // richPaddingType.m() 与字段 m 都代表富文本底部留白，必须共享同一份动态值。
        hook(w.richPaddingType.getDeclaredMethod("m")) { chain ->
            if (on("气泡统一")) currentBubblePaddingPlan().richBottomPx else chain.proceed()
        }

        fun clearSkinPadding(target: Any) {
            if (!on("气泡统一")) return
            val plan = currentBubblePaddingPlan()
            w.padLeft.setInt(target, plan.skinPx)
            w.padRight.setInt(target, plan.skinPx)
            w.padTop.setInt(target, plan.skinPx)
            w.padBottom.setInt(target, plan.skinPx)
        }

        hook(w.paddingCalc) { chain ->
            chain.proceed().also { clearSkinPadding(chain.thisObject) }
        }

        hook(w.richPaddingCalc) { chain ->
            chain.proceed().also {
                if (!on("气泡统一")) return@also
                val plan = currentBubblePaddingPlan()
                w.padLeft.setInt(chain.thisObject, plan.skinPx)
                w.padRight.setInt(chain.thisObject, plan.skinPx)
                w.padTop.setInt(chain.thisObject, plan.skinPx)
                w.padBottom.setInt(chain.thisObject, plan.skinPx)
                w.richPadLeft.setInt(chain.thisObject, plan.skinPx)
                w.richPadRight.setInt(chain.thisObject, plan.skinPx)
                w.richPadTop.setInt(chain.thisObject, plan.skinPx)
                w.richPadBottom.setInt(chain.thisObject, plan.richBottomPx)
                w.richReplyTextTop.setInt(chain.thisObject, plan.replyTextTopPx)
                w.richQuoteInnerPad.setInt(chain.thisObject, plan.quoteInnerPx)
            }
        }
    }
}
