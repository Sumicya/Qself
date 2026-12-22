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
    /** 16dp：页边距 / 大内边距。 */
    const val GAP_L = 16f
    /** 20dp：面板横向内边距。 */
    const val GAP_XL = 20f
    /** 24dp：大间隔（旧 GAP_XL 的值，更名归档）。 */
    const val GAP_XXL = 24f

    const val ROW_TALL_DP = 64f

    // ---- 元素与材质几何：全仓 UI 尺寸只有这一份定义 ----
    /** 常规图标/glyph 边长。 */
    const val ICON_DP = 24f
    /** 小图标/勾选块边长。 */
    const val ICON_S_DP = 20f
    /** HyperOS 风格开关轨道尺寸；所有设置项共用这一档。 */
    const val SWITCH_W_DP = 44f
    const val SWITCH_H_DP = 26f
    /** 分组卡片内的细分隔线。 */
    const val DIVIDER_DP = 1f
    /** 面板品牌标题。 */
    const val TEXT_TITLE = 20f
    /** 标题/副标题行最小高度。 */
    const val TEXT_MIN_H_DP = 20f
    /** 底栏投影高度。 */
    const val ELEV_BAR_DP = 12f
    /** 角标顶部偏移。 */
    const val BADGE_TOP_DP = 3f
    /** 带数字角标的页签宽度预算下限（取值与 TAB_H_DP 同为 56：那是高，这是宽，别混用）。 */
    const val TAB_BADGE_MIN_W_DP = 56f
    /** 页签适配数字角标时的横向余量（页签宽度预算口径，与角标自身内边距不同值、不同语义）。 */
    const val TAB_BADGE_PAD_DP = 6f
    /** 数字角标文字左右内边距。 */
    const val BADGE_PAD_H_DP = 4f
    /** 数字角标最小宽。 */
    const val BADGE_MIN_W_DP = 18f
    /** 底栏元素/指示器高度（上游 BottomBarMiuix 56dp）。 */
    const val TAB_H_DP = 56f
    /** 底栏页签圆角＝高度一半，永远胶囊。 */
    const val TAB_R_DP = 28f
    /** 底栏元素最小宽（上游 76dp）。 */
    const val BAR_MIN_W_DP = 76f
    /** 底栏玻璃带下沿（顶 4dp 留白 + 56dp 高）。 */
    const val BAR_BAND_DP = 60f
    /** 底栏上方随栏一并清场的装饰带：窗口坐标上沿 = 栏顶 − 本值。 */
    const val BAR_CLEAR_BAND_DP = 24f
    /** 模糊采样垫：RenderEffect 表面外扩一圈。 */
    const val BLUR_PAD_DP = 40f
    /** HyperOS 磨砂材质默认模糊；用户可在设置中调至 0..24dp。 */
    const val GLASS_BLUR_DEFAULT_DP = 8f
    const val GLASS_BLUR_MAX_DP = 24f
    /** 按压模糊半径（随按压量动画）。 */
    const val BLUR_R_DP = 8f
    /** 色散透镜内半径（随按压量动画）。 */
    const val DISP_R_IN_DP = 10f
    /** 色散透镜外半径（随按压量动画）。 */
    const val DISP_R_OUT_DP = 14f
    /** 透镜模糊半径。 */
    const val LENS_R_DP = 24f
    /** 短胶囊 glyph 全圆半径。 */
    const val CAPSULE_R_DP = 32f
    /** 菜单项/通用卡圆角档。 */
    const val MENU_R_DP = 16f
    /** 原生菜单网格行高改写值（5 列展开态）。 */
    const val MENU_ROW_H_DP = 220f
    /** 原生菜单网格容器圆角（展开态）。 */
    const val MENU_GRID_R_DP = 12f
    /** 原生菜单项字号（QQ 原生档，不在 MD3 五档内）。 */
    const val MENU_TEXT_SP = 16f
    /** 玻璃滚动卡圆角。 */
    const val SCROLL_R_DP = 12f
    /** 玻璃采样余量（边缘折射往里采样）。 */
    const val GLASS_SAMPLE_DP = 12f
    /** 浮层/抽屉顶角（MIUIX 签名：只圆顶角）。 */
    const val SHEET_R_DP = 24f
    /** 紧凑面板宽度上限。 */
    const val SHEET_W_DP = 360f
    /** 紧凑面板高度基准（加 [SHEET_HEAD_DP] 头部余量＝520dp 上限）。 */
    const val SHEET_H_DP = 440f
    /** 面板头部余量。 */
    const val SHEET_HEAD_DP = 80f
    /** 面板可用空间阈值（低于它整体收进紧凑档）。 */
    const val SHEET_ROOM_DP = 240f
    /** 设置行高（列表行）。 */
    const val ROW_H_DP = 48f
    /** 菜单项小圆角。 */
    const val CARD_S_R_DP = 8f
    /** 菜单格最小宽。 */
    const val CELL_MIN_W_DP = 188f
    /** 菜单列表宽。 */
    const val LIST_W_DP = 208f
    /** 菜单列表最小宽。 */
    const val LIST_MIN_W_DP = 196f
    /** 消息正文与头像防侵入边距。 */
    const val MSG_EDGE_DP = 6f
    /** 消息组续条顶距下限。 */
    const val MSG_TOP_MIN_DP = 1f
    /** 二级导航中央标题兜底宽。 */
    const val NAV_CENTER_W_DP = 80f
    /** 二级页标题区目标高度。 */
    const val NAV_TITLE_H_DP = 48f

    // ---- 聊天顶栏：NagramXF ActionBar 三胶囊布局（p=6dp，s=46dp，r=23dp 派生）----
    const val HEADER_PAD_DP = 6f
    const val HEADER_PILL_W_DP = 46f
    const val HEADER_BTN_W_DP = 38f
    const val HEADER_BTN_MIN_DP = 36f
    const val HEADER_UNREAD_GAP_DP = 10f
    const val HEADER_TEXT_GAP_DP = 14f
    const val HEADER_CENTER_MIN_DP = 132f
    const val HEADER_SHIFT_MAX_DP = 96f
    const val HEADER_AVATAR_DP = 42f
    /** 未读角标相对左胶囊的最小内缩。 */
    const val HEADER_PILL_INSET_DP = 28f
    /** 标题栏目标高度：玻璃底栏模式下保底（真包 50dp，另加安全区补偿）。 */
    const val HEADER_H_DP = 50f
    /** 聊天标题字号（NagramXF 原生档，不在 MD3 五档内）。 */
    const val HEADER_TITLE_SP = 17.5f
    /** 聊天副标题字号（同为原生档）。 */
    const val HEADER_SUB_SP = 13.5f

    // ---- 侧栏识别几何（真包实测阈值，非设计档）----
    const val SIDE_ROW_SHORT_DP = 72f
    const val SIDE_ROW_MAX_DP = 96f
    const val SIDE_TITLE_Y_DP = 160f
    const val SIDE_STATUS_H_DP = 40f
    const val SIDE_STATUS_Y_DP = 200f

    // ---- 主页顶栏识别阈值（真包实测，非设计档）----
    /** 状态栏 tint 视图识别上限：顶部无 id 视图高度在 1..本值 内才算染色层。 */
    const val STATUS_TINT_MAX_H_DP = 120f

    // ---- 输入区 ----
    /** 输入浮层（图片面板等）玻璃圆角：卡片圆角档上沿 20dp。 */
    const val INPUT_PANEL_R_DP = 20f
    /** 输入浮层上沿与消息列表底边的间隙。 */
    const val INPUT_LIST_GAP_DP = 6f
    /** 输入框文字最小左右内边距；原生 padding 不足本值才补。 */
    const val INPUT_PAD_X_DP = 14f
    /** 发送按钮平滑 Drawable 原始圆角的真包兜底：反射读不到 QQ 自己的值时按本值记账。 */
    const val QQ_SMOOTH_R_DP = 4f

    // ---- 气泡与头像 ----
    /** 消息气泡的内边距。原来写死 5dp，实测中文行高下偏挤，MIUIX 的卡片内留白是 8dp 档。 */
    const val BUBBLE_PAD_DP = 8f
    /** 气泡内时间行高（11sp × 1.2 折成 dp 的语义档），只给底部留白用。 */
    const val STAMP_H_DP = 13.2f
    /** 消息头像直径。 */
    const val AVATAR_DP = 40f
    /** 真包 QQ 默认头像边长兜底：布局、测量、LayoutParams 都取不到时用它。 */
    const val AVATAR_QQ_DEFAULT_DP = 37f
    /** Ark 卡片溢出补边上限：溢出超过本值视为卡片按固定宽度画，退回原值不折腾。 */
    const val ARK_OVERFLOW_MAX_DP = 40f
    /** 头像圆角百分比：0 就是正圆角矩形的直角，100 是正圆；MIUIX 头像默认走 squircle 档。 */
    const val AVATAR_RADIUS_PERCENT = 34

    // ---- 字阶：MD3E/miuix 五档，只有这几档 ----
    /** 15sp：面板标题、卡头。 */
    const val TEXT_L = 15f
    /** 14sp：正文、项目名、按钮。 */
    const val TEXT_M = 14f
    /** 13sp：标签、次要行。 */
    const val TEXT_S = 13f
    /** 12sp：说明、描述。 */
    const val TEXT_XS = 12f
    /** 11sp：微标、脚注、版本号。 */
    const val TEXT_XXS = 11f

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
