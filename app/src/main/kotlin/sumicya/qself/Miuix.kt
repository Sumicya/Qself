// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import kotlin.math.min

/**
 * MIUIX 设计令牌 —— 形状、间距、线宽、动效的唯一来源。
 *
 * 为什么要有这个文件：这套界面原来把 23dp 的胶囊、17dp 的气泡、5dp 的气泡内边距、
 * 56/60/64dp 的底栏、24dp 的面板顶角分别写死在四个文件里。同一个「圆角」在五处各有一份
 * 数字，改一处就得记得另外四处，做出来的界面自然互相打架。从这一版起，**任何尺寸只在这里定义一次**，
 * 其它文件只许调语义名（[Miuix.pill]、[Miuix.card]…），不许再写裸数字。
 *
 * 取色不在这里：颜色只有一套源（MD3 Expressive 的 [Palette] 角色），
 * 形状、间距、材质、动效照 MIUIX / HyperOS。两边各管一段，边界不重叠。
 *
 * 数值依据（HyperOS 视觉规范，2026-12 核对）：
 *  - 圆角即签名：内容卡片 16–20dp；浮层、抽屉、面板只用**顶角** 24dp；滑块/开关全胶囊。
 *  - 卡片在浅灰底上**不加描边**，层次靠底色差和间距，不靠 border。
 *  - 页边距 16dp；列表行高 56–64dp；分隔线用 0.75dp 发丝线。
 *  - 面板/对话框不用 Material 的 elevation 阴影，改用 [Palette] 的 surfaceContainer 阶梯。
 *  - 动效走弹簧：cubic-bezier(0.34, 1.56, 0.64, 1)；scrim 与缩放不用 Material 的 emphasized 曲线。
 *  - 图标与方块控件走 squircle（超椭圆，k≈0.55），不是正圆角矩形。
 */
internal object Miuix {
    // ---- 圆角：只有这几档，别处不许自造 ----
    /** 全胶囊：滑块、开关、筛选 chip、底栏页签选中底。取 min(w,h)/2，永远不出棱角。 */
    const val PILL = -1f
    /** 内容卡片（消息气泡、设置项卡片、会话条目）。 */
    const val CARD_DP = 18f
    /** 顶栏/底栏胶囊。 */
    const val BAR_DP = 24f

    /** 把语义圆角折成实际像素半径；[PILL] 折成短边的一半。 */
    fun radius(specDp: Float, width: Float, height: Float, density: Float): Float =
        if (specDp == PILL) min(width, height) / 2f
        else (specDp * density).coerceAtMost(min(width, height) / 2f)

    // ---- 间距：4 的倍数，只有这几档 ----
    const val GAP_HAIR = 2f
    const val GAP_XS = 4f
    const val GAP_S = 8f
    const val GAP_M = 12f
    const val GAP_XL = 24f

    const val ROW_TALL_DP = 64f


    // ---- 气泡与头像 ----
    /** 消息气泡的内边距。原来写死 5dp，实测中文行高下偏挤，MIUIX 的卡片内留白是 8dp 档。 */
    const val BUBBLE_PAD_DP = 8f
    /** 消息头像直径。 */
    const val AVATAR_DP = 40f
    /** 头像圆角百分比：0 就是正圆角矩形的直角，100 是正圆；MIUIX 头像默认走 squircle 档。 */
    const val AVATAR_RADIUS_PERCENT = 34

    // ---- 动效 ----
    /** 弹簧：MIUIX/HyperOS 的 overshoot 感来自这条曲线，不是 Material 的 emphasized。 */
    fun spring(t: Float): Float {
        val p = t.coerceIn(0f, 1f)
        // cubic-bezier(0.34, 1.56, 0.64, 1) 的解析近似（牛顿迭代解 x→t，再取 y）。
        var lo = 0f
        var hi = 1f
        var u = p
        repeat(8) {
            val x = bezier(u, 0.34f, 0.64f)
            if (x < p) lo = u else hi = u
            u = (lo + hi) / 2f
        }
        return bezier(u, 1.56f, 1f)
    }

    /** 一维三次贝塞尔（首尾固定 0/1），用于把 x 解回参数、再求 y。 */
    internal fun bezier(t: Float, c1: Float, c2: Float): Float {
        val v = 1f - t
        return 3f * v * v * t * c1 + 3f * v * t * t * c2 + t * t * t
    }

    /** 面板/浮层进场时长：MIUIX 是 220ms 一类短时，不是 Material 的 400ms。 */
    const val ENTER_MS = 220
    /** 退出比进场快，避免拖沓。 */
    const val EXIT_MS = 160
}
