// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.graphics.Canvas
import android.graphics.Rect
import android.view.MotionEvent
import android.view.Gravity
import android.app.Activity
import android.app.Instrumentation
import android.content.SharedPreferences
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowInsets
import java.lang.ref.WeakReference
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RelativeLayout
import android.widget.TextView
import java.util.WeakHashMap
import kotlin.math.roundToInt

/**
 * 外观：每个 Activity 一到前台就盯住它的 decor，布局一变在同一帧 pre-draw 套规则，不排 150ms 延时队列。
 * 精简规则按视图识别；底栏内容由 QQ 自己的 TabFrameLayout 绑定关系确定，不挑尺寸相近的列表。
 */

fun looks() {
    // 真包 onFinishInflate 将 QQTabLayout 存入 e、ViewPager2 存入 d；a() 直接返回 d。
    val frame = cls("com.tencent.mobileqq.tab.TabFrameLayout")
    val tab = frame.getDeclaredField("e").apply { isAccessible = true }
    val content = frame.getDeclaredMethod("a")
    nativeBarContent = { bar ->
        val owner = generateSequence(bar.parent as? ViewGroup) { it.parent as? ViewGroup }
            .firstOrNull { frame.isInstance(it) }
        if (owner == null) null else runCatching {
            if (tab.get(owner) !== bar) null else (content.invoke(owner) as? ViewGroup)
                ?.takeIf { it.parent === bar.parent }
        }.onFailure { log("底栏原生绑定读取失败，不猜测手势目标", it) }.getOrNull()
    }
    hook(Instrumentation::class.java.getMethod("callActivityOnResume", Activity::class.java)) { chain ->
        chain.proceed().also {
            val activity = chain.getArg(0) as Activity
            val decor = activity.window?.decorView ?: return@also
            watch(decor)
            noteTopInsets(decor)
            restoreStatusBar(activity)
            // 每个 Activity 只在第一次恢复前台时展开一次：从对话框、选图页退回来不算「进入」。
            if (enteredActivities.put(activity, true) == null) pageEnter(pageContent(activity), "页面")
        }
    }
    // 这个钩子每个 ViewGroup 每帧都要过一遍（真机日志 23.7 万次/5 小时），所以只留一次字段读：
    // 「这一层的背景是不是玻璃」。帧率采样不再搭它的车 —— 那个信号由根视图的 OnDrawListener 给，
    // 一次绘制只来一次；这条钩子也不进钩子计数（counted = false），省掉每次的查表与自增。
    hook(ViewGroup::class.java.getDeclaredMethod("dispatchDraw", Canvas::class.java), counted = false) { chain ->
        val source = chain.thisObject as? ViewGroup ?: return@hook chain.proceed()
        val background = source.background
        val glass = if (background is Glass) background
        else if (floatStates.isEmpty()) null else floatStates[source]?.glass
        if (glass != null && glass.drawKernelContent(chain.getArg(0) as Canvas)) null else chain.proceed()
    }
    hook(ViewGroup::class.java.getDeclaredMethod("dispatchTouchEvent", MotionEvent::class.java)) { chain ->
        // 手势窗口：按下开一段、抬起收一段。最外层先收到事件，所以同一次触摸只会开一段，
        // 子 View 的重复事件在 noteTouch 里按 gOpen 忽略。
        val event = chain.getArg(0) as? MotionEvent
        FrameMeter.noteTouch(event?.actionMasked ?: -1)
        val source = chain.thisObject as? ViewGroup
        if (source != null && on("玻璃底栏")) {
            aioHeaders[source]?.let { header ->
                if (header.multiSelectRoot()?.visibility != View.VISIBLE) {
                    return@hook header.dispatchPillTouch(chain.getArg(0) as MotionEvent)
                }
            }
            secNavBars[source]?.let { sec ->
                return@hook sec.dispatchPillTouch(chain.getArg(0) as MotionEvent)
            }
        }
        val bar = source?.let { barTouchHosts[it]?.get() ?: it }
        val state = floatStates[bar]?.touch
        if (state == null || source == null) chain.proceed()
        else state.dispatch(source, chain.getArg(0) as MotionEvent) { event -> chain.proceed(arrayOf<Any?>(event)) as Boolean }
    }
    // 真包 TabFrameControllerImpl#checkEnableTabAnim 会在切换页签/主题恢复时把 0x7f0a67ce (QQTabLayout) 高度重设为 106px (54dp) 并重置 TabDragAnimationView 内边距；在此处同步重套 64dp 胶囊与居中规则。
    runCatching {
        val controller = cls("com.tencent.mobileqq.activity.home.impl.TabFrameControllerImpl")
        val frameFrag = cls("com.tencent.mobileqq.app.FrameFragment")
        hook(controller.getDeclaredMethod("checkEnableTabAnim", frameFrag, Boolean::class.javaPrimitiveType), gated = false) { chain ->
            chain.proceed().also {
                floated.toList().forEach { (it as? ViewGroup)?.let(::homeBar) }
            }
        }
        hook(controller.getDeclaredMethod("recoverUselessBackground", View::class.java), gated = false) { chain ->
            if (on("玻璃底栏")) {
                controller.getDeclaredMethod("clearUselessBackground", View::class.java).apply { isAccessible = true }
                    .invoke(chain.thisObject, chain.args.getOrNull(0))
                null
            } else chain.proceed()
        }
    }
    // 真包 MainResourceConfig#n(Context) / #p(Context, Drawable) 决定主页顶栏状态栏安全区高度（140px）与底色，
    // MainUIHelperApiImpl#updateTitleBar、Leba#updateTitleBar 与 TitleAreaHeadLayout#k 均由此派生顶栏总高度（194px）与列表顶部内边距（a$r）。
    runCatching {
        val resCfgCls = cls("com.tencent.mobileqq.resconfig.MainResourceConfig")
        hook(resCfgCls.getDeclaredMethod("n", android.content.Context::class.java), gated = false) { chain ->
            val orig = (chain.proceed() as? Number)?.toInt() ?: 0
            val ctx = chain.args.getOrNull(0) as? android.content.Context
            val out = if (on("玻璃底栏") && orig > 0 && ctx != null) {
                reducedSafeTop(orig, ctx.resources.displayMetrics.density)
            } else orig
            recordQselfEvent("MainResourceConfig#n orig=${orig}px -> ${out}px（下沿=${topInsetPx}px，下移=${safeTopShiftDp()}dp）")
            out
        }
        hook(resCfgCls.getDeclaredMethod("p", android.content.Context::class.java, android.graphics.drawable.Drawable::class.java), gated = false) { chain ->
            val orig = chain.proceed()
            if (on("玻璃底栏")) null else orig
        }
    }
    runCatching {
        val mainUiHelper = cls("com.tencent.mobileqq.main.api.impl.MainUIHelperApiImpl")
        val frameCls = cls("com.tencent.mobileqq.app.Frame")
        val resCfgCls = cls("com.tencent.mobileqq.resconfig.MainResourceConfig")
        hook(mainUiHelper.getDeclaredMethod("updateTitleBar", frameCls, RelativeLayout::class.java, resCfgCls, Boolean::class.javaPrimitiveType), gated = false) { chain ->
            chain.proceed().also {
                (chain.args.getOrNull(1) as? ViewGroup)?.let(::homeTopBar)
            }
        }
    }
    runCatching {
        val lebaCls = cls("com.tencent.mobileqq.leba.Leba")
        val resCfgCls = cls("com.tencent.mobileqq.resconfig.MainResourceConfig")
        hook(lebaCls.getDeclaredMethod("updateTitleBar", RelativeLayout::class.java, resCfgCls), gated = false) { chain ->
            chain.proceed().also {
                (chain.args.getOrNull(0) as? ViewGroup)?.let(::homeTopBar)
            }
        }
    }
    runCatching {
        val headCls = cls("com.tencent.mobileqq.activity.home.view.TitleAreaHeadLayout")
        headCls.declaredMethods.firstOrNull { it.name == "k" && it.parameterTypes.size == 2 }?.let { m ->
            hook(m.apply { isAccessible = true }, gated = false) { chain ->
                chain.proceed().also {
                    (chain.thisObject as? ViewGroup)?.let(::homeTopBar)
                }
            }
        }
    }
    // 真包 SkinnableRecycleView#setClipToTopPadding(true) 会在 dispatchDraw 中用 canvas.clipRect(scrollX, scrollY + paddingTop, ...) 硬裁切会话列表顶部 194px 区域；强制关闭以允许列表滚入顶栏下方。
    runCatching {
        val skinRvCls = cls("com.tencent.qqnt.chats.view.SkinnableRecycleView")
        val clipField = skinRvCls.getDeclaredField("f").apply { isAccessible = true }
        hook(skinRvCls.getDeclaredMethod("setClipToTopPadding", Boolean::class.javaPrimitiveType), gated = false) { chain ->
            if (on("玻璃底栏")) {
                chain.proceed(arrayOf<Any?>(false))
            } else chain.proceed()
        }
        hook(skinRvCls.getDeclaredMethod("dispatchDraw", Canvas::class.java), gated = false) { chain ->
            val rv = chain.thisObject as? ViewGroup
            if (rv != null && on("玻璃底栏")) {
                runCatching { if (clipField.getBoolean(rv)) clipField.setBoolean(rv, false) }
            }
            chain.proceed()
        }
    }
    // 真包 SimpleModeHelper#u / #A 会在主页 Conversation 顶栏底部生成并显示 mStatusTitleDivider 分割线；开启无安全区顶栏时隐藏该分割线。
    runCatching {
        val simpleHelper = cls("com.tencent.mobileqq.utils.SimpleModeHelper")
        hook(simpleHelper.getDeclaredMethod("u", View::class.java), gated = false) { chain ->
            chain.proceed().also { div ->
                (div as? View)?.let { v ->
                    homeDividers.putIfAbsent(v, v.visibility)
                    if (on("玻璃底栏")) v.visibility = View.GONE
                }
            }
        }
        hook(simpleHelper.getDeclaredMethod("A", View::class.java), gated = false) { chain ->
            chain.proceed().also {
                (chain.args.getOrNull(0) as? View)?.let { v ->
                    homeDividers.putIfAbsent(v, v.visibility)
                    if (on("玻璃底栏")) v.visibility = View.GONE
                }
            }
        }
    }
    // 真包 QUISecNavBar#T(Activity) / #U(Fragment) 内联调用 W(Window)->X() 重设 mRoot.paddingTop，Z(ImageView, boolean) 为右侧按钮单独套圆底；全部钩住以保持 NagramXF 三段玻璃胶囊。
    runCatching {
        val secNavCls = cls("com.tencent.biz.qui.quisecnavbar.QUISecNavBar")
        for (mName in listOf("S", "T", "U", "W", "X", "C", "Q", "R", "Z", "updateView", "setBlur", "setTitleBlurAlpha")) {
            secNavCls.declaredMethods.filter { it.name == mName }.forEach { m ->
                hook(m.apply { isAccessible = true }, gated = false) { chain ->
                    chain.proceed().also {
                        val nav = (chain.thisObject as? ViewGroup) ?: (chain.args.firstOrNull { secNavCls.isInstance(it) } as? ViewGroup)
                        nav?.let(::secNavBar)
                    }
                }
            }
        }
    }
    // 真包 SystemBarTintManager 会通过 handleMessage / setStatusBarTintEnabled / setStatusBarAlpha 异步恢复 DecorView 顶部的 140px mStatusBarTintView 色块（遮挡上移后的胶囊上半部）。
    runCatching {
        val tintMgrCls = cls("com.tencent.widget.immersive.SystemBarTintManager")
        val tintViewField = tintMgrCls.getDeclaredField("mStatusBarTintView").apply { isAccessible = true }
        fun syncTintView(mgr: Any?) {
            val v = runCatching { mgr?.let { tintViewField.get(it) as? View } }.getOrNull() ?: return
            statusTintAlphas.putIfAbsent(v, v.alpha)
            val targetAlpha = if (on("玻璃底栏")) 0f else (statusTintAlphas[v] ?: 1f)
            v.clearAnimation()
            if (v.alpha != targetAlpha) v.alpha = targetAlpha
        }
        hook(tintMgrCls.getDeclaredMethod("setupStatusBarView", android.view.Window::class.java, ViewGroup::class.java), gated = false) { chain ->
            chain.proceed().also { syncTintView(chain.thisObject) }
        }
        hook(tintMgrCls.getDeclaredMethod("setStatusBarTintEnabled", Boolean::class.javaPrimitiveType), gated = false) { chain ->
            chain.proceed().also { syncTintView(chain.thisObject) }
        }
        hook(tintMgrCls.getDeclaredMethod("handleMessage", android.os.Message::class.java), gated = false) { chain ->
            chain.proceed().also { syncTintView(chain.thisObject) }
        }
        hook(tintMgrCls.getDeclaredMethod("setStatusBarAlpha", java.lang.Float.TYPE), gated = false) { chain ->
            chain.proceed().also { syncTintView(chain.thisObject) }
        }
    }
    runCatching { aioHeader() }
    runCatching { nativeMessageMenu() }
    runCatching { pageAnimations() }
}

val View.dp: Float get() = resources.displayMetrics.density

private val watched = WeakHashMap<View, WeakReference<AppearanceObserver>>()
private var preferenceListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

fun refreshLooks() {
    if (!on("未读实数")) restoreBadgeLayouts() else refreshNativeBadges?.invoke()
    refreshAioHeaders()
    refreshSecNavBars()
    refreshSearchBars()
    refreshHomeTopBars()
    refreshInputLayout()
    refreshChatLayout()
    refreshMessageStyle()
    watched.values.mapNotNull { it.get() }.forEach { it.refresh() }
}


private fun noteTopInsets(view: View?) {
    val insets = view?.rootWindowInsets ?: return
    val status = runCatching { insets.getInsets(WindowInsets.Type.statusBars()).top }.getOrDefault(0)
    val cutout = runCatching { insets.getInsets(WindowInsets.Type.displayCutout()).top }.getOrDefault(0)
    // 两个都读到 0 时保留上次的值：全屏页可能把状态栏让成 0，不能因此把顶栏推回 y=0。
    if (status > 0 || cutout > 0) topInsetPx = maxOf(status, cutout)
}

/**
 * 退出本模块上一版「把状态栏藏掉」的现场：状态栏现在必须可见。只在恢复前台时看一眼，
 * 不可见就 show 回来一次，不做每帧巡检，也不跟系统来回抢。
 */
private fun restoreStatusBar(activity: Activity?) {
    val window = activity?.window ?: return
    runCatching {
        val shown = window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.statusBars()) ?: true
        if (shown) return@runCatching
        window.insetsController?.show(WindowInsets.Type.statusBars())
        recordQselfEvent("系统状态栏不是可见状态，已还原（本模块不再藏状态栏）")
    }.onFailure { log("状态栏还原失败，保持原样", it) }
}

private fun watch(decor: View) {
    if (preferenceListener == null) store()?.let { prefs ->
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refreshLooks() }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        preferenceListener = listener
    }
    (decor.context as? Activity)?.let { scheduleActivitySnapshot(it, "watch") }
    if (watched[decor]?.get() != null) { watched[decor]?.get()?.refresh(); return }
    watched[decor] = WeakReference(AppearanceObserver(decor))
}

/** 整树遍历的最小间隔：藏东西的规则不需要逐帧精度。 */
private const val WALK_MIN_GAP_MS = 200L

private class AppearanceObserver(decor: View) : ViewTreeObserver.OnGlobalLayoutListener,
    ViewTreeObserver.OnPreDrawListener, ViewTreeObserver.OnDrawListener, View.OnAttachStateChangeListener {
    private val root = WeakReference(decor)
    private var dirty = true
    private var lastWalkAt = 0L
    init {
        decor.viewTreeObserver.addOnGlobalLayoutListener(this)
        decor.viewTreeObserver.addOnPreDrawListener(this)
        // 帧率采样：整棵树真画了一帧才叫一帧。挂在根视图的绘制回调上，一次绘制只来一次；
        // 原来靠 ViewGroup#dispatchDraw 的全局钩子，每个 ViewGroup 每帧都要过一遍才算得出同一件事。
        decor.viewTreeObserver.addOnDrawListener(this)
        decor.addOnAttachStateChangeListener(this)
        decor.invalidate()
    }

    override fun onDraw() = FrameMeter.noteDraw()
    fun refresh() { dirty = true; root.get()?.invalidate() }
    override fun onGlobalLayout() { dirty = true }
    override fun onPreDraw(): Boolean {
        val decor = root.get() ?: return true
        if (!dirty) return true
        // 滚动时 RecyclerView 每帧都会触发全局布局，逐帧整树遍历等于每帧几百个视图各查一遍文案。
        // 规则只影响「藏不藏东西」，200ms 一次足够，dirty 会保持到下一次真正遍历。
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastWalkAt < WALK_MIN_GAP_MS) return true
        lastWalkAt = now
        dirty = false
        noteTopInsets(decor)
        walk(decor, false)
        // 规则改出来的布局请求交给下一次遍历；这里不取消当前帧 —— 取消会让整棵树再走一遍，
        // 真机日志里那条 cancelAndRedraw（predraw_sumicya.qself…）就是它。
        if (decor.isLayoutRequested) dirty = true
        return true
    }
    fun dispose() {
        root.get()?.let { decor ->
            if (decor.viewTreeObserver.isAlive) {
                decor.viewTreeObserver.removeOnGlobalLayoutListener(this)
                decor.viewTreeObserver.removeOnPreDrawListener(this)
                runCatching { decor.viewTreeObserver.removeOnDrawListener(this) }
            }
            decor.removeOnAttachStateChangeListener(this)
            watched.remove(decor)
        }
    }
    override fun onViewAttachedToWindow(view: View) = refresh()
    override fun onViewDetachedFromWindow(view: View) = dispose()
}

fun resetLooks() {
    resetStatusFades()
    watched.values.mapNotNull { it.get() }.forEach { it.dispose() }
    watched.clear()
    preferenceListener?.let { store()?.unregisterOnSharedPreferenceChangeListener(it) }
    preferenceListener = null
    floatStates.keys.toList().forEach(::restoreBar)
    hidden.entries.toList().forEach { (view, visibility) -> view.visibility = visibility }
    hidden.clear()
    restoreClearedDecorations()
    restoreBadgeLayouts()
    resetAioHeaders()
    resetSecNavBars()
    resetSearchBars()
    resetHomeTopBars()
}

/** 一轮遍历内复用的开关值：每个视图各查一次 SharedPreferences 是纯浪费。 */
private var sideTrimOn = true
private var onlineHideOn = true

private fun walk(v: View, inDrawer: Boolean) {
    if (v.parent == null && v is ViewGroup) {
        sideTrimOn = on("侧栏精简")
        onlineHideOn = on("隐藏在线状态")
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

private val TITLE = setOf("一起听", "一起看", "一起玩", "一起派对", "一起K歌", "QQ秀", "厘米秀", "群游戏", "小世界")
private val DRAWER = setOf(
    "会员", "SVIP", "钱包", "装扮", "小世界", "免流量", "小游戏", "厘米秀", "QQ秀", "QQ空间", "游戏中心", "腾讯文档", "打卡", "天气", "等级",
)

// 好友聊天标题栏昵称下面那行在线状态（文案是服务器发的，所以只能按长相认：小、在顶部、字就是这些）
private val ONLINE = setOf(
    "在线", "离线", "忙碌", "隐身", "Q我", "手机在线", "WiFi在线", "Wi-Fi在线", "4G在线", "5G在线", "PC在线", "平板在线",
)

private fun trim(v: View, inDrawer: Boolean) {
    if (!sideTrimOn && !onlineHideOn) { hide(v, false); return } // 都关时也要走 hide，否则先前藏掉的恢复不了
    val dp = v.dp
    val shortRow = v.height in 1..(72 * dp).toInt()
    val desc = if (shortRow) v.contentDescription?.toString().orEmpty() else ""
    // 聊天标题栏右上角那排：有 contentDescription、矮、贴着窗口顶。
    val title = shortRow && desc.length in 1..10 && TITLE.any { it in desc } && windowY(v) < 160 * dp
    // 侧栏里一行行可点的：打卡、天气、等级、会员、装扮……（文案多半带「我的」前缀，所以用包含）
    val row = inDrawer && v.isClickable && v.height in 1..(96 * dp).toInt() &&
        texts(v).any { t -> DRAWER.any { it in t } }
    val status = v is TextView && v.height in 1..(40 * dp).toInt() &&
        (v.text?.toString()?.trim() ?: "") in ONLINE && windowY(v) < 200 * dp
    hide(v, sideTrimOn && (title || row || v.javaClass.simpleName == "WeatherSettingMeItemView") ||
        onlineHideOn && status)
}

private val hidden = WeakHashMap<View, Int>()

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
            val kept = g.filter { bean -> bean == null || strings(bean).none { s -> DRAWER.any { it in s } } }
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

// ---- 聊天顶栏：照 NagramXF ActionBar.setupGlass + ChatAvatarContainer 三胶囊布局（左返回、中 42dp 头像+左对齐标题副标题、右操作）。

internal data class PillBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    fun width(): Int = right - left
    fun height(): Int = bottom - top
    fun centerX(): Int = (left + right) / 2
    fun centerY(): Int = (top + bottom) / 2
    fun isEmpty(): Boolean = left >= right || top >= bottom

    /** 写进已有的 Rect。热路径（顶栏每次布局都调）上不要每次 new 一个。 */
    fun intoRect(out: Rect): Rect {
        out.set(left, top, right, bottom)
        return out
    }

}

internal data class NagramHeaderLayout(
    val leftPill: PillBox,
    val centerPill: PillBox,
    val rightPill: PillBox,
    val avatarLeft: Int,
    val avatarTop: Int,
    val avatarSize: Int,
    val textLeft: Int,
    val textRight: Int,
)

/** NagramXF ActionBar.setupGlass(p=6dp, s=46dp, r=23dp) 与 ChatAvatarContainer.getVisualWidth(+64dp/+30dp)。 */
internal fun nagramHeaderLayout(
    width: Int,
    height: Int,
    density: Float,
    unreadWidth: Int,
    rightCount: Int,
    titleWidth: Int,
    subtitleWidth: Int,
    hasAvatar: Boolean = true,
    topOffsetDp: Float = Float.NaN,
): NagramHeaderLayout {
    val p = (6 * density).roundToInt()
    val s = (46 * density).roundToInt()
    val pillTop = if (topOffsetDp.isFinite()) (topOffsetDp * density).roundToInt()
        else ((height - s) / 2).coerceAtLeast(0)
    val pillBottom = pillTop + s
    val leftW = if (unreadWidth > 0) maxOf(s, (36 * density).roundToInt() + unreadWidth + (10 * density).roundToInt()) else s
    val leftPill = PillBox(p, pillTop, (p + leftW).coerceAtMost(width.coerceAtLeast(0)), pillBottom)
    val rightW = when {
        rightCount <= 0 -> 0
        rightCount == 1 -> s
        else -> (12 * density).roundToInt() + rightCount * (38 * density).roundToInt()
    }
    val rightPill = if (rightW > 0) {
        val rRight = (width - p).coerceAtLeast(0)
        val rLeft = (rRight - rightW).coerceAtLeast(leftPill.right + p)
        PillBox(rLeft, pillTop, rRight, pillBottom)
    } else PillBox(width, pillTop, width, pillBottom)
    val availLeft = leftPill.right + p
    val availRight = (if (rightW > 0) rightPill.left else width) - p
    val availW = (availRight - availLeft).coerceAtLeast(0)
    val contentW = maxOf(titleWidth, subtitleWidth).coerceAtLeast(0)
    val extraW = ((if (hasAvatar) 64 else 30) * density).roundToInt()
    val minW = minOf((132 * density).roundToInt(), availW)
    val centerW = (contentW + extraW).coerceIn(minW, availW)
    val centerLeft = ((width - centerW) / 2).coerceIn(availLeft, (availRight - centerW).coerceAtLeast(availLeft))
    val centerPill = PillBox(centerLeft, pillTop, centerLeft + centerW, pillBottom)
    val avatarSize = (42 * density).roundToInt()
    val avatarInset = ((s - avatarSize) / 2).coerceAtLeast(0)
    val textLeft = centerPill.left + ((if (hasAvatar) 50 else 14) * density).roundToInt()
    val textRight = (centerPill.right - (14 * density).roundToInt()).coerceAtLeast(textLeft)
    return NagramHeaderLayout(
        leftPill = leftPill,
        centerPill = centerPill,
        rightPill = rightPill,
        avatarLeft = centerPill.left + avatarInset,
        avatarTop = pillTop + avatarInset,
        avatarSize = avatarSize,
        textLeft = textLeft,
        textRight = textRight,
    )
}

/** 顶栏在「状态栏／摄像头下沿」之外再往下让的 dp（0–48，正数下移）。 */
internal const val SAFE_TOP_SHIFT = "safe_top_shift_dp"
internal fun safeTopShiftDp(): Int = (store()?.getInt(SAFE_TOP_SHIFT, 0) ?: 0).coerceIn(0, 96)

/**
 * 顶栏顶部内边距。[origTop] 是 QQ 原本预留的顶部空间（AIO 为 `getStatusBarHeight()`，
 * 主页为 `MainResourceConfig#n()`，二级页为 `QUISecNavBar` 根内边距）。
 *
 * 状态栏照常显示，顶栏就停在 `max(状态栏高, 摄像头挖孔下沿)` 这条线上 —— 用户要的是
 * 「摄像头下面或者原始位置」，不是顶到 y=0 被挖孔压住；[SAFE_TOP_SHIFT] 只在这条线以下再往下让。
 * 还没量到下沿时退回 QQ 原值，绝不把内容推到屏幕最上沿。
 */
internal fun reducedSafeTop(origTop: Int, dp: Float, offsetDp: Float = Float.NaN, edgePx: Int = -1): Int {
    if (origTop <= 0) return 0
    val shiftDp = if (offsetDp.isNaN()) safeTopShiftDp().toFloat() else offsetDp
    // 量到 0 表示这一帧没有状态栏／挖孔（全屏页），此时按 QQ 原值走，绝不把内容推到 y=0。
    val measured = if (edgePx >= 0) edgePx else topInsetPx
    val edge = if (measured > 0) minOf(measured, origTop) else origTop
    return (edge + shiftDp * dp).roundToInt().coerceIn(0, origTop + (96 * dp).roundToInt())
}


private val aioHeaders = WeakHashMap<ViewGroup, HeaderState>()
private val topBlurs = WeakHashMap<View, Int>()
private val topMasks = WeakHashMap<View, Pair<Int, android.graphics.drawable.Drawable?>>()

private fun refreshAioHeaders() {
    aioHeaders.values.toList().forEach { it.applyStyle() }
    topBlurs.entries.toList().forEach { (view, vis) ->
        view.visibility = if (on("玻璃底栏")) View.GONE else vis
        view.alpha = if (on("玻璃底栏")) 0f else 1f
    }
    topMasks.entries.toList().forEach { (view, orig) ->
        if (on("玻璃底栏")) {
            view.visibility = View.GONE
            view.alpha = 0f
            view.background = null
        } else {
            view.visibility = orig.first
            view.alpha = 1f
            if (view.background == null && orig.second != null) view.background = orig.second
        }
    }
}

private fun resetAioHeaders() {
    aioHeaderBottomPx = 0
    aioHeaders.values.toList().forEach { it.dispose() }
    aioHeaders.clear()
    topBlurs.entries.toList().forEach { (view, vis) -> view.visibility = vis; view.alpha = 1f }
    topBlurs.clear()
    topMasks.entries.toList().forEach { (view, orig) ->
        view.visibility = orig.first
        view.alpha = 1f
        if (orig.second != null) view.background = orig.second
    }
    topMasks.clear()
}

private fun aioHeader() {
    // 真包 AIOUtil#b(a) / #A(a) 在未设置自定义聊天背景时返回 false，驱动 AIOTitleVM->UpdateVasTheme(false) 设 #25272d 顶栏安全区底色与分割线、
    // 驱动 AIOMsgListVB#K3/#L3 将 M2() paddingTop 设为 238px 硬裁切消息列表；开启玻璃底栏或输入栏药丸时统一返回 true 切入全屏透明叠层模式。
    runCatching {
        val aioUtil = cls("com.tencent.mobileqq.aio.utils.AIOUtil")
        val aioCtx = cls("com.tencent.aio.api.runtime.a")
        for (mName in listOf("b", "A")) {
            aioUtil.declaredMethods.firstOrNull { it.name == mName && it.parameterTypes.size == 1 && it.parameterTypes[0] == aioCtx }?.let { m ->
                hook(m.apply { isAccessible = true }, gated = false) { chain ->
                    val orig = chain.proceed()
                    if (on("玻璃底栏") || on("输入栏药丸")) true else orig
                }
            }
        }
        for (mName in listOf("C", "D")) {
            aioUtil.declaredMethods.firstOrNull { it.name == mName && it.parameterTypes.size == 2 && it.parameterTypes[0] == View::class.java }?.let { m ->
                hook(m.apply { isAccessible = true }, gated = false) { chain ->
                    val v = chain.args.getOrNull(0) as? View
                    if (v != null && on("玻璃底栏") && (v in aioHeaders || aioHeaders.values.any { it.root === v || it.outer === v })) {
                        return@hook null
                    }
                    chain.proceed()
                }
            }
        }
    }
    val w = HeaderWiring()

    fun bindHeader(vb: Any) {
        val u = runCatching { w.bindingField.get(vb) }.getOrNull() ?: return
        val bar = runCatching { w.uBar.get(u) as? ViewGroup }.getOrNull() ?: return
        val state = aioHeaders.getOrPut(bar) {
            HeaderState(
                bar = bar,
                root = runCatching { w.uRoot.get(u) as? View }.getOrNull(),
                outer = runCatching { w.uOuter.get(u) as? View }.getOrNull(),
                dividerLine = runCatching { w.uDivider.get(u) as? View }.getOrNull(),
                upMask = runCatching { w.uUpMask.get(u) as? View }.getOrNull(),
                leftBtn = runCatching { w.uLeft.get(u) as? View }.getOrNull(),
                unreadBadge = runCatching { w.uUnread.get(u) as? TextView }.getOrNull(),
                titleTv = runCatching { w.uTitle.get(u) as? TextView }.getOrNull(),
                titleTailTv = runCatching { w.uTail.get(u) as? TextView }.getOrNull(),
                subIcon = runCatching { w.uSubIcon.get(u) as? View }.getOrNull(),
                right1 = runCatching { w.uRight1.get(u) as? View }.getOrNull(),
                right2 = runCatching { w.uRight2.get(u) as? View }.getOrNull(),
                right3 = { runCatching { w.right3Field.get(vb)?.let { w.wRight3.get(it) as? View } }.getOrNull() },
                centerFlipper = { runCatching { w.centerField.get(vb)?.let { w.centerFlipper.invoke(it) as? View } }.getOrNull() },
                centerSub1 = { runCatching { w.centerField.get(vb)?.let { w.centerSub1.invoke(it) as? TextView } }.getOrNull() },
                centerSub2 = { runCatching { w.centerField.get(vb)?.let { w.centerSub2.invoke(it) as? TextView } }.getOrNull() },
                multiSelectRoot = { runCatching { w.multiSelectField.get(vb)?.let { w.vRoot.invoke(it) as? View } }.getOrNull() },
            )
        }
        state.applyStyle()
        if (on("玻璃底栏")) w.loadHeaderAvatar(vb, state.avatar)
        captureViewRootSnapshot(bar, "AIO-Header:${bar.context.javaClass.simpleName}")
    }

    for (name in listOf("onCreateView", "bindViewAndData", "handleUIState", "H1", "I1", "w1", "P1", "X1", "Z1", "Y1", "z1", "A1", "D1", "C1", "R1", "S1", "W1", "h1", "l1")) {
        val m = w.titleVB.declaredMethods.firstOrNull { it.name == name } ?: continue
        hook(m.apply { isAccessible = true }, gated = false) { chain ->
            chain.proceed().also {
                val target = chain.thisObject?.takeIf(w.titleVB::isInstance) ?: chain.args.firstOrNull(w.titleVB::isInstance)
                if (target != null) bindHeader(target)
            }
        }
    }
    val titleContainerVB = cls("com.tencent.mobileqq.aio.title.AIODefaultTitleContainerVB")
    val titleContainerField = titleContainerVB.getDeclaredField("d").apply { isAccessible = true }
    for (name in listOf("onCreateView", "handleUIState")) {
        val m = titleContainerVB.declaredMethods.firstOrNull { it.name == name } ?: continue
        hook(m.apply { isAccessible = true }, gated = false) { chain ->
            chain.proceed().also {
                if (titleContainerVB.isInstance(chain.thisObject) && on("玻璃底栏")) {
                    (runCatching { titleContainerField.get(chain.thisObject) as? View }.getOrNull())?.background = null
                }
            }
        }
    }
    for (immersiveName in listOf(
        "com.tencent.widget.immersive.ImmersiveTitleBar2",
        "com.tencent.mobileqq.qqui.widget.ImmersiveTitleBar",
        "com.tencent.qqnt.base.widget.NTImmersiveTitleBar",
    )) {
        val immCls = cls(immersiveName)
        for (mName in listOf("a", "initUI", "resetBkColor", "onMeasure")) {
            immCls.declaredMethods.filter { it.name == mName }.forEach { m ->
                hook(m.apply { isAccessible = true }, gated = false) { chain ->
                    chain.proceed().also {
                        if (on("玻璃底栏") && chain.thisObject is View) {
                            val v = chain.thisObject as View
                            v.background = null
                            v.alpha = 0f
                        }
                    }
                }
            }
        }
    }
    hook(w.centerVB.getDeclaredMethod("handleUIState", cls("com.tencent.mvi.base.mvi.MviUIState")), gated = false) { chain ->
        chain.proceed().also {
            aioHeaders.values.forEach { state ->
                if (on("玻璃底栏")) { state.applyStyle(); state.bar.requestLayout() }
            }
        }
    }

    val titleLayout = cls("com.tencent.mobileqq.aio.widget.AIOTitleRelativeLayout")
    val setMeasured = View::class.java.getDeclaredMethod("setMeasuredDimension", Integer.TYPE, Integer.TYPE).apply { isAccessible = true }
    hook(titleLayout.getDeclaredMethod("onMeasure", Integer.TYPE, Integer.TYPE), gated = false) { chain ->
        chain.proceed().also {
            val bar = chain.thisObject as? ViewGroup ?: return@also
            if (!on("玻璃底栏") || bar !in aioHeaders) return@also
            // 标题栏高度 = 50dp + 补进去的安全区高度，不然补的内边距会把按钮挤出可视区。
            val minH = (50 * bar.dp).roundToInt() + aioTopCompensation()
            if (bar.measuredHeight in 1 until minH) setMeasured.invoke(bar, bar.measuredWidthAndState, minH)
        }
    }
    hook(titleLayout.getDeclaredMethod("onLayout", java.lang.Boolean.TYPE, Integer.TYPE, Integer.TYPE, Integer.TYPE, Integer.TYPE), gated = false) { chain ->
        chain.proceed().also {
            val bar = chain.thisObject as? ViewGroup ?: return@also
            val state = aioHeaders[bar] ?: return@also
            if (!on("玻璃底栏")) { aioHeaderBottomPx = 0; return@also }
            val w = bar.width; val h = bar.height
            if (w <= 0 || h <= 0) return@also
            // 顶栏的底边（窗口坐标）= 标题栏当前位置 + 自身高度。状态栏藏掉后它就是 99px，
            // 消息列表顶部内边距与「从 y=0 铺下来」的上移量都按这个数算。
            val where = IntArray(2)
            bar.getLocationInWindow(where)
            val headerBottom = where[1] + h
            if (aioHeaderBottomPx != headerBottom) {
                aioHeaderBottomPx = headerBottom
                recordQselfEvent("AIO 顶栏底边 ${headerBottom}px（标题栏 y=${where[1]} 高=$h），消息区从 y=0 铺下来")
                refreshInputLayout()
            }
            // 顶栏真正完成布局后抓一次带真实尺寸的 AIO 视图树（此前只在预加载阶段抓到 0×0 的空树）。
            aioLayoutSnapshot(bar)
            val dp = bar.dp
            if (bar.touchDelegate != null) bar.touchDelegate = null
            // 清理或收纳标题栏内动态 inflate 的铭牌/火花/VIP 装饰，保留功能性的听筒图标（0x7f0a1630）。
            for (id in intArrayOf(0x7f0a7836, 0x7f0a7831, 0x7f0a0d74, 0x7f0a0d75)) {
                bar.findViewById<View>(id)?.let { state.collapseBadge(it, on("侧栏精简")) }
            }
            val earIcon = bar.findViewById<View>(0x7f0a1630)?.takeIf { it.visibility == View.VISIBLE && it.measuredWidth > 0 }
            val earW = if (earIcon != null) earIcon.measuredWidth + (4 * dp).roundToInt() else 0
            val unread = state.unreadBadge?.takeIf { it.visibility == View.VISIBLE && !it.text.isNullOrEmpty() }
            val unreadW = unread?.measuredWidth ?: 0
            val rightViews = listOfNotNull(state.right3(), state.right2, state.right1).filter { it.visibility == View.VISIBLE && it.measuredWidth > 0 }
            val tail = state.titleTailTv?.takeIf { it.visibility == View.VISIBLE && !it.text.isNullOrEmpty() }
            val flipper = state.centerFlipper()?.takeIf { it.visibility == View.VISIBLE }
            val sub1 = state.centerSub1()
            val sub2 = state.centerSub2()
            val subText = listOfNotNull(sub1, sub2).firstOrNull { it.visibility == View.VISIBLE && !it.text.isNullOrEmpty() }
            val hasSub = flipper != null && subText != null
            val subIcon = state.subIcon?.takeIf { hasSub && it.visibility == View.VISIBLE }
            val subW = if (hasSub) ((subText.paint?.measureText(subText.text?.toString().orEmpty())?.toInt()) ?: flipper.measuredWidth) +
                (if (subIcon != null) subIcon.measuredWidth + (4 * dp).roundToInt() else 0) else 0
            val multiRoot = state.multiSelectRoot()
            val knownChildren = setOfNotNull(
                state.avatar, state.leftBtn, state.unreadBadge, state.titleTv, state.titleTailTv,
                earIcon, state.subIcon, flipper, sub1, sub2, state.right1, state.right2, state.right3(), multiRoot
            )
            if (multiRoot?.visibility != View.VISIBLE) {
                for (i in 0 until bar.childCount) {
                    val ch = bar.getChildAt(i)
                    if (ch !in knownChildren && !knownChildren.any { k -> ((k as? ViewGroup)?.indexOfChild(ch) ?: -1) >= 0 }) {
                        state.collapseBadge(ch, true)
                    }
                }
            }
            val titleTextW = ((state.titleTv?.paint?.measureText(state.titleTv.text?.toString().orEmpty())?.toInt()) ?: (state.titleTv?.measuredWidth ?: 0)) +
                (if (tail != null) tail.measuredWidth + (2 * dp).roundToInt() else 0) + earW
            val geom = nagramHeaderLayout(w, h, dp, unreadW, rightViews.size, titleTextW, subW, hasAvatar = true)
            state.lastGeom = geom
            state.lastRightViews = rightViews
            state.pills.update(geom)

            // 1. 左返回胶囊：返回箭头（sm1.u#f 0x7f0a2ec2） + 未读气泡
            val backBtn = state.leftBtn?.takeIf { it.visibility == View.VISIBLE }
            if (backBtn != null) {
                val bw = backBtn.measuredWidth.coerceAtLeast((24 * dp).roundToInt())
                val bh = backBtn.measuredHeight.coerceAtLeast((24 * dp).roundToInt())
                val bx = if (unread != null) geom.leftPill.left + (8 * dp).roundToInt() else geom.leftPill.centerX() - bw / 2
                val by = geom.leftPill.centerY() - bh / 2
                backBtn.layout(bx, by, bx + bw, by + bh)
            }
            if (unread != null) {
                val uw = unread.measuredWidth; val uh = unread.measuredHeight
                val ux = (geom.leftPill.right - (12 * dp).roundToInt() - uw).coerceAtLeast(geom.leftPill.left + (28 * dp).roundToInt())
                val uy = geom.leftPill.centerY() - uh / 2
                unread.layout(ux, uy, ux + uw, uy + uh)
            }

            // 2. 中间 ChatAvatarContainer 胶囊：42dp 圆形头像 + 左对齐标题与副标题（先按目标宽度重测 TextView 再 layout，使内部 Layout 与自绘胶囊一致）
            val avSpec = View.MeasureSpec.makeMeasureSpec(geom.avatarSize, View.MeasureSpec.EXACTLY)
            state.avatar.measure(avSpec, avSpec)
            state.avatar.layout(geom.avatarLeft, geom.avatarTop, geom.avatarLeft + geom.avatarSize, geom.avatarTop + geom.avatarSize)
            val tailW = tail?.measuredWidth ?: 0
            val maxTitleW = (geom.textRight - geom.textLeft - tailW - earW).coerceAtLeast(0)
            state.titleTv?.let { tv ->
                val rawTitleW = (titleTextW - tailW - earW + (2 * dp).roundToInt()).coerceAtLeast(0)
                val tw = minOf(maxOf(tv.measuredWidth, rawTitleW), maxTitleW)
                val th = tv.measuredHeight.coerceAtLeast((24 * dp).roundToInt())
                tv.gravity = Gravity.START or Gravity.CENTER_VERTICAL
                tv.measure(
                    View.MeasureSpec.makeMeasureSpec(tw, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(th, View.MeasureSpec.EXACTLY),
                )
                val ty = if (hasSub) geom.centerPill.top + (4 * dp).roundToInt() else geom.centerPill.centerY() - th / 2
                tv.layout(geom.textLeft, ty, geom.textLeft + tw, ty + th)
                var curRight = geom.textLeft + tw
                tail?.let { tl ->
                    val tlh = tl.measuredHeight.coerceAtLeast((20 * dp).roundToInt())
                    tl.measure(
                        View.MeasureSpec.makeMeasureSpec(tailW, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(tlh, View.MeasureSpec.EXACTLY),
                    )
                    val tly = ty + (th - tlh) / 2
                    val gap = (2 * dp).roundToInt()
                    tl.layout(curRight + gap, tly, curRight + gap + tailW, tly + tlh)
                    curRight += gap + tailW
                }
                earIcon?.let { ear ->
                    val ew = ear.measuredWidth; val eh = ear.measuredHeight
                    val ey = ty + (th - eh) / 2
                    val gap = (4 * dp).roundToInt()
                    ear.layout(curRight + gap, ey, curRight + gap + ew, ey + eh)
                }
            }
            if (hasSub) {
                var sx = geom.textLeft
                val sy = geom.centerPill.top + (24 * dp).roundToInt()
                val sh = (20 * dp).roundToInt()
                subIcon?.let { ic ->
                    val iw = ic.measuredWidth; val ih = ic.measuredHeight
                    val iy = sy + (sh - ih) / 2
                    ic.layout(sx, iy, sx + iw, iy + ih)
                    sx += iw + (4 * dp).roundToInt()
                }
                val fw = (geom.textRight - sx).coerceAtLeast(0)
                for (sub in listOfNotNull(sub1, sub2)) {
                    sub.gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    (sub.layoutParams as? FrameLayout.LayoutParams)?.gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    sub.measure(
                        View.MeasureSpec.makeMeasureSpec(fw, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(sh, View.MeasureSpec.EXACTLY),
                    )
                }
                flipper.measure(
                    View.MeasureSpec.makeMeasureSpec(fw, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(sh, View.MeasureSpec.EXACTLY),
                )
                flipper.layout(sx, sy, sx + fw, sy + sh)
                for (sub in listOfNotNull(sub1, sub2)) sub.layout(0, 0, fw, sh)
            }

            // 3. 右侧操作胶囊
            if (rightViews.size == 1) {
                val rv = rightViews[0]
                val rw = rv.measuredWidth; val rh = rv.measuredHeight
                val rx = geom.rightPill.centerX() - rw / 2; val ry = geom.rightPill.centerY() - rh / 2
                rv.layout(rx, ry, rx + rw, ry + rh)
            } else if (rightViews.size > 1) {
                val slotW = (40 * dp).roundToInt()
                var slotLeft = geom.rightPill.left + (8 * dp).roundToInt()
                for (rv in rightViews) {
                    val rw = rv.measuredWidth; val rh = rv.measuredHeight
                    val rx = slotLeft + (slotW - rw) / 2; val ry = geom.rightPill.centerY() - rh / 2
                    rv.layout(rx, ry, rx + rw, ry + rh)
                    slotLeft += slotW
                }
            }
        }
    }

    val topBlur = cls("com.tencent.mobileqq.aio.reserve1.blur.f")
    val topBlurBindingField = topBlur.getDeclaredField("d").apply { isAccessible = true }
    val topBlurViewField = cls("sm1.t").getDeclaredField("a").apply { isAccessible = true }
    fun syncTopBlur(vb: Any) {
        val binding = runCatching { topBlurBindingField.get(vb) }.getOrNull() ?: return
        val blur = runCatching { topBlurViewField.get(binding) as? View }.getOrNull() ?: return
        topBlurs.putIfAbsent(blur, blur.visibility)
        if (on("玻璃底栏")) { blur.visibility = View.GONE; blur.alpha = 0f; blur.background = null }
        else topBlurs[blur]?.let { blur.visibility = it; blur.alpha = 1f }
    }
    for (name in listOf("onCreateView", "bindViewAndData", "handleUIState", "d1", "f1", "g1")) {
        val m = topBlur.declaredMethods.firstOrNull { it.name == name } ?: continue
        hook(m.apply { isAccessible = true }, gated = false) { chain ->
            chain.proceed().also {
                val target = chain.thisObject?.takeIf(topBlur::isInstance) ?: chain.args.firstOrNull(topBlur::isInstance)
                if (target != null) syncTopBlur(target)
            }
        }
    }

    val topMask = cls("com.tencent.mobileqq.aio.reserve1.mask.b")
    val topMaskBindingField = topMask.getDeclaredField("d").apply { isAccessible = true }
    val topMaskViewField = cls("sm1.y").getDeclaredField("a").apply { isAccessible = true }
    fun syncTopMask(vb: Any) {
        val binding = runCatching { topMaskBindingField.get(vb) }.getOrNull() ?: return
        val mask = runCatching { topMaskViewField.get(binding) as? View }.getOrNull() ?: return
        topMasks.putIfAbsent(mask, mask.visibility to mask.background)
        if (on("玻璃底栏")) {
            mask.visibility = View.GONE
            mask.alpha = 0f
            mask.background = null
        } else {
            topMasks[mask]?.let {
                mask.visibility = it.first
                mask.alpha = 1f
                if (mask.background == null && it.second != null) mask.background = it.second
            }
        }
    }
    for (name in listOf("onCreateView", "bindViewAndData", "handleUIState", "e1", "f1", "g1")) {
        val m = topMask.declaredMethods.firstOrNull { it.name == name } ?: continue
        hook(m.apply { isAccessible = true }, gated = false) { chain ->
            chain.proceed().also {
                val target = chain.thisObject?.takeIf(topMask::isInstance) ?: chain.args.firstOrNull(topMask::isInstance)
                if (target != null) syncTopMask(target)
            }
        }
    }
}
