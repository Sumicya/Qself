// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.util.WeakHashMap

/**
 * 视图识别与隐藏：标题栏里那排「一起听／QQ秀」，侧栏里的打卡、天气、等级、会员，
 * 还有聊天标题栏昵称下面的在线状态。
 *
 * 判据（动手前定，可复算）：这批代码只做一件事——按长相认视图、按开关藏起来、
 * 规则不再匹配时原样恢复。四张表（TITLE/DRAWER/ONLINE/KEEP）与 hidden 记账表同生同灭，
 * 匹配一律整名相等；KEEP（退登、切换账号、设置……）优先于任何藏规则，
 * 列表项被复用时靠 hidden 逐项还原；drawerMenu() 是同一条规则的数据源侧，必须一起搬，
 * 否则「视图拦一半、数据源拦一半」分在两个文件里，改名单只要漏一处就失效。
 *
 * 向外共 3 条边（walk 调 trim、resetLooks 清 hidden、drawerMenu 由 Qself 注册），
 * 向内只有 View.dp，没有回路。
 *
 * 失败语义：认不出就什么都不做（不猜、不按尺寸相近去匹配）；藏之前把原 visibility
 * 记进 hidden，开关关掉只写回记下的原值。
 * 边数：三张文案表加一张可见性记账表，对外只有 sideTrim 一个入口。
 */

private var sideTrimOn = true
private var onlineHideOn = true

internal fun walk(v: View, inDrawer: Boolean) {
    if (v.parent == null && v is ViewGroup) {
        sideTrimOn = on("侧栏精简")
        onlineHideOn = on("隐藏在线状态")
        syncWindowTopInset(v)
        syncStatusBarTintViews(v)
    }
    val name = v.javaClass.name
    when {
        name.endsWith(".QQTabLayout") -> { homeBar(v as ViewGroup); return }
        name == "com.tencent.biz.qui.quisecnavbar.QUISecNavBar" && v is ViewGroup -> { secNavBar(v); return }
        name == "com.tencent.mobileqq.widget.search.QUISearchBar" && v is ViewGroup -> { searchBar(v); return }
        name.endsWith(".PanelIconLinearLayout") -> { tgInput(v as ViewGroup); return }
        name == "com.tencent.mobileqq.aio.input.edit.AIOEditText" && v is android.widget.EditText -> { tgInput(v); return }
        else -> trim(v, inDrawer)
    }
    if (v is ViewGroup && (v.id == 0x7f0a11f9 || v.id == 0x7f0a6594 || v.id == 0x7f0a6cfa ||
            v.id == 0x7f0a5dff || v.id == 0x7f0a6588 || v.id == 0x7f0a3245 ||
            v.id == 0x7f0a64c2 || v.id == 0x7f0a7361 || v.id == 0x7f0a5e9c)) homeTopBar(v)
    if (v is ViewGroup && (v.id == 0x7f0a0e96 || v.id == 0x7f0a6401 || v.id == 0x7f0a5b55)) homeListClip(v)
    if (!inDrawer && generateSequence<Class<*>>(v.javaClass) { it.superclass }
            .any { it.name == "androidx.recyclerview.widget.RecyclerView" }) return
    if (v is ViewGroup) {
        val drawer = inDrawer || name.contains("QQSettingMe") // 侧栏根是 QQSettingMeRelativeLayout
        for (i in 0 until v.childCount) walk(v.getChildAt(i), drawer)
    }
}

// ---- 标题栏、侧栏：多余的入口藏掉。规则不再匹配时恢复（列表项会被复用）。
//
// 匹配一律用「整名相等」，不做子串包含。子串包含出过一次事故：侧栏菜单项在改造后会拼上
// 副标题（「会员」+「开通享折扣」），`"会员" in s` 于是命中「超级会员」以外的自由文本；
// 更糟的是「等级」「钱包」这类短词会被任何带这两个字的句子命中，整列菜单一起消失，
// 界面上只剩空白，而用户既看不到入口也不知道是模块干的。
// 白名单（KEEP）优先于任何藏规则：退登、切换账号、注销这类「人必须够得着」的出口永不被藏。

private val TITLE = setOf("一起听", "一起看", "一起玩", "一起派对", "一起K歌", "QQ秀", "厘米秀", "群游戏", "小世界")
private val DRAWER = setOf(
    "会员", "SVIP", "钱包", "装扮", "小世界", "免流量", "小游戏", "厘米秀", "QQ秀", "QQ空间", "游戏中心", "腾讯文档", "打卡", "天气", "等级",
)

/**
 * 宁可不藏，不可藏错。侧栏里这些字一出现就整行保留：
 * 退登 / 退出登录 / 切换账号 / 注销 / 账号管理 / 设置 / 隐私 / 安全。
 * 这些是账号的出口，藏掉它们等于把人锁在 App 里，比多留一个会员入口严重得多。
 */
private val KEEP = setOf(
    "退登", "退出登录", "退出账号", "登出", "切换账号", "切换帐号", "注销", "注销账号",
    "账号管理", "帐号管理", "账号与安全", "设置", "隐私", "安全", "帮助与反馈",
)

/**
 * 一行文字的「整名命中」判据：相等才算，不做子串。
 * 抽成顶层函数是为了能直接在 JVM 上测——这条判据出过错，必须有一条能跑的断言钉住它。
 */
internal fun drawerHit(text: String, table: Set<String>): Boolean = table.any { it == text.trim() }

/** 这段文字是不是账号出口（退登、切换账号、注销……）。整名匹配，同 [drawerHit]。 */
internal fun keepName(text: String): Boolean = drawerHit(text, KEEP)

/** 一个视图是否写着账号出口。 */
private fun keeps(v: View): Boolean = texts(v).any(::keepName)

// 好友聊天标题栏昵称下面那行在线状态（文案是服务器发的，所以只能按长相认：小、在顶部、字就是这些）
private val ONLINE = setOf(
    "在线", "离线", "忙碌", "隐身", "Q我", "手机在线", "WiFi在线", "Wi-Fi在线", "4G在线", "5G在线", "PC在线", "平板在线",
)

private fun trim(v: View, inDrawer: Boolean) {
    if (!sideTrimOn && !onlineHideOn) { hide(v, false); return } // 都关时也要走 hide，否则先前藏掉的恢复不了
    // 白名单先判：一眼能认出是账号出口的行，无论开关怎么开都不动它。
    if (keeps(v)) { hide(v, false); return }
    val dp = v.dp
    val shortRow = v.height in 1..(Miuix.SIDE_ROW_SHORT_DP * dp).toInt()
    val desc = if (shortRow) v.contentDescription?.toString().orEmpty() else ""
    // 聊天标题栏右上角那排：有 contentDescription、矮、贴着窗口顶。整名相等。
    val title = shortRow && drawerHit(desc, TITLE) && windowY(v) < Miuix.SIDE_TITLE_Y_DP * dp
    // 侧栏里一行行可点的：打卡、天气、等级、会员、装扮……整名相等，副标题不影响判定。
    val row = inDrawer && v.isClickable && v.height in 1..(Miuix.SIDE_ROW_MAX_DP * dp).toInt() &&
        texts(v).any { t -> drawerHit(t, DRAWER) }
    val status = v is TextView && v.height in 1..(Miuix.SIDE_STATUS_H_DP * dp).toInt() &&
        (v.text?.toString()?.trim() ?: "") in ONLINE && windowY(v) < Miuix.SIDE_STATUS_Y_DP * dp
    // 走到这里说明 keeps(v) 已经是 false（函数开头判过并 return 了），所以不必再算一次。
    hide(v, sideTrimOn && (title || row || v.javaClass.simpleName == "WeatherSettingMeItemView") ||
        onlineHideOn && status)
}

internal val hidden = WeakHashMap<View, Int>()

fun hide(v: View, on: Boolean) {
    if (on) {
        hidden.putIfAbsent(v, v.visibility)
        if (v.visibility != View.GONE) v.visibility = View.GONE
    } else {
        hidden.remove(v)?.let { if (v.visibility != it) v.visibility = it }
    }
}

private val windowYLoc = IntArray(2)

fun windowY(v: View): Int {
    v.getLocationInWindow(windowYLoc)
    return windowYLoc[1]
}

/** 一个视图「写着什么」：自己的 contentDescription 加上里面（4 层内）每个 TextView 的字。 */
fun texts(v: View, depth: Int = 4): List<String> {
    val out = ArrayList<String>(2)
    fun go(x: View, d: Int) {
        x.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let(out::add)
        if (x is TextView) x.text?.toString()?.takeIf { it.isNotBlank() }?.let(out::add)
        else if (x is ViewGroup && d > 0) for (i in 0 until x.childCount) go(x.getChildAt(i), d - 1)
    }
    go(v, depth)
    return out
}


/** 侧栏菜单的数据源：会员 / 钱包 / 装扮 / 小世界……这些行连生成都不生成（视图规则是兜底）。 */
@Suppress("UNCHECKED_CAST")
fun drawerMenu() {
    val config = cls("com.tencent.mobileqq.activity.qqsettingme.config.QQSettingMeMenuConfigBeanV3")
    hook(config.method("b")) { chain ->
        val groups = chain.proceed() as? Array<Array<Any?>> ?: return@hook null // QQSettingMeBizBean[][]
        val out = java.util.Arrays.copyOf(groups, groups.size) // copyOf 保住运行时的数组类型
        for ((i, g) in groups.withIndex()) {
            // 同一个判据两处：数据源侧也不许碰白名单里的行，且只按整名删。
            val kept = g.filter { bean ->
                if (bean == null) return@filter true
                val names = strings(bean).map { it.trim() }
                if (names.any(::keepName)) return@filter true
                names.none { n -> drawerHit(n, DRAWER) }
            }
            out[i] = java.util.Arrays.copyOf(g, kept.size).also { kept.forEachIndexed { j, bean -> it[j] = bean } }
        }
        out
    }
}

private fun strings(o: Any): List<String> = generateSequence<Class<*>>(o.javaClass) { it.superclass }
    .flatMap { it.declaredFields.asSequence() }
    .filter { it.type == String::class.java && !java.lang.reflect.Modifier.isStatic(it.modifiers) }
    .mapNotNull { it.isAccessible = true; it.get(o) as? String }
    .toList()
