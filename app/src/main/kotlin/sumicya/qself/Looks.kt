// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.graphics.Canvas
import android.view.MotionEvent
import android.app.Activity
import android.app.Instrumentation
import android.content.SharedPreferences
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowInsets
import java.lang.ref.WeakReference
import android.view.View
import android.view.ViewGroup
import android.widget.RelativeLayout
import java.util.WeakHashMap

/**
 * 外观：每个 Activity 一到前台就盯住它的 decor，布局一变在同一帧 pre-draw 套规则，不排 150ms 延时队列。
 * 精简规则按视图识别；底栏内容由 QQ 自己的 TabFrameLayout 绑定关系确定，不挑尺寸相近的列表。
 */

fun looks() {
    installNativeBarContent()
    installResumeHook()
    installDispatchDrawHook()
    installTouchHook()
    installTabFrameHooks()
    installMainResourceConfigHooks()
    installMainTitleBarHooks()
    installChatListClipHooks()
    installHomeDividerHooks()
    installSecNavHooks()
    installStatusBarTintHooks()
    runCatching { aioHeader() }
    runCatching { nativeMessageMenu() }
    runCatching { pageAnimations() }
}

/** 真包 onFinishInflate 将 QQTabLayout 存入 e、ViewPager2 存入 d；a() 直接返回 d。 */
private fun installNativeBarContent() {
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
}

private fun installResumeHook() {
    hook(Instrumentation::class.java.getMethod("callActivityOnResume", Activity::class.java)) { chain ->
        chain.proceed().also {
            val activity = chain.getArg(0) as Activity
            val decor = activity.window?.decorView ?: return@also
            // 壁纸动态色资源可在 QQ 后台期间更新；回到前台时丢弃角色缓存，避免继续画旧壁纸色。
            Palette.invalidate()
            watch(decor)
            // 已存在的标题栏、输入区和设置入口不会因为只失效缓存而主动重套文字/tint；
            // 在恢复前台这一条统一入口补一次，保证同一帧切到新的 MD3E 角色色。
            refreshLooks()
            noteTopInsets(decor)
            restoreStatusBar(activity)
            // 每个 Activity 只在第一次恢复前台时展开一次：从对话框、选图页退回来不算「进入」。
            if (enteredActivities.put(activity, true) == null) pageEnter(pageContent(activity), "页面")
        }
    }
}

/**
 * 这个钩子每个 ViewGroup 每帧都要过一遍（真机日志 23.7 万次/5 小时），所以只留一次字段读：
 * 「这一层的背景是不是玻璃」。帧率采样不再搭它的车 —— 那个信号由根视图的 OnDrawListener 给，
 * 一次绘制只来一次；这条钩子也不进钩子计数（counted = false），省掉每次的查表与自增。
 */
private fun installDispatchDrawHook() {
    hook(ViewGroup::class.java.getDeclaredMethod("dispatchDraw", Canvas::class.java), counted = false) { chain ->
        val source = chain.thisObject as? ViewGroup ?: return@hook chain.proceed()
        val background = source.background
        val glass = if (background is Glass) background
        else if (floated.isEmpty()) null else source.barState?.glass
        if (glass != null && glass.drawKernelContent(chain.getArg(0) as Canvas)) null else chain.proceed()
    }
}

private fun installTouchHook() {
    hook(ViewGroup::class.java.getDeclaredMethod("dispatchTouchEvent", MotionEvent::class.java)) { chain ->
        // 手势窗口：按下开一段、抬起收一段。最外层先收到事件，所以同一次触摸只会开一段，
        // 子 View 的重复事件在 noteTouch 里按 gOpen 忽略。
        val event = chain.getArg(0) as? MotionEvent
        FrameMeter.noteTouch(event?.actionMasked ?: -1)
        val source = chain.thisObject as? ViewGroup ?: return@hook chain.proceed()
        if (event == null) return@hook chain.proceed()
        if (on("玻璃底栏")) {
            aioHeaders[source]?.let { header ->
                if (header.multiSelectRoot()?.visibility != View.VISIBLE) {
                    return@hook header.dispatchPillTouch(event)
                }
            }
            secNavBars[source]?.let { sec ->
                return@hook sec.dispatchPillTouch(event)
            }
        }
        val bar = barTouchHosts[source]?.get() ?: source
        val touch = bar.barState?.touch ?: return@hook chain.proceed()
        touch.dispatch(source, event) { forwarded -> chain.proceed(arrayOf<Any?>(forwarded)) as Boolean }
    }
}

/**
 * 真包 TabFrameControllerImpl#checkEnableTabAnim 会在切换页签/主题恢复时把 0x7f0a67ce (QQTabLayout)
 * 高度重设为 106px (54dp) 并重置 TabDragAnimationView 内边距；在此处同步重套 64dp 胶囊与居中规则。
 */
private fun installTabFrameHooks() {
    runCatching {
        val controller = cls("com.tencent.mobileqq.activity.home.impl.TabFrameControllerImpl")
        val frameFrag = cls("com.tencent.mobileqq.app.FrameFragment")
        hook(controller.getDeclaredMethod("checkEnableTabAnim", frameFrag, Boolean::class.javaPrimitiveType), gated = false) { chain ->
            chain.proceed().also {
                floated.toList().forEach(::homeBar)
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
}

/**
 * 真包 MainResourceConfig#n(Context) / #p(Context, Drawable) 决定主页顶栏状态栏安全区高度（140px）与底色，
 * MainUIHelperApiImpl#updateTitleBar、Leba#updateTitleBar 与 TitleAreaHeadLayout#k 均由此派生顶栏总高度
 * （194px）与列表顶部内边距（a$r）。
 */
private fun installMainResourceConfigHooks() {
    runCatching {
        val resCfgCls = cls("com.tencent.mobileqq.resconfig.MainResourceConfig")
        hook(resCfgCls.getDeclaredMethod("n", android.content.Context::class.java), gated = false) { chain ->
            val orig = (chain.proceed() as? Number)?.toInt() ?: 0
            val ctx = chain.args.getOrNull(0) as? android.content.Context
            val out = if (on("玻璃底栏") && orig > 0 && ctx != null) {
                safeTopWithShift(orig, ctx.resources.displayMetrics.density)
            } else orig
            recordQselfEvent("MainResourceConfig#n orig=${orig}px -> ${out}px（下沿=${topInsetPx}px，下移=${safeTopShiftDp()}dp）")
            out
        }
        hook(resCfgCls.getDeclaredMethod("p", android.content.Context::class.java, android.graphics.drawable.Drawable::class.java), gated = false) { chain ->
            // 主页安全区保留：不再清空 QQ 的状态栏底色。
            chain.proceed()
        }
    }
}

private fun installMainTitleBarHooks() {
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
}

/**
 * 真包 SkinnableRecycleView#setClipToTopPadding(true) 会在 dispatchDraw 中用
 * canvas.clipRect(scrollX, scrollY + paddingTop, ...) 硬裁切会话列表顶部 194px 区域；
 * 强制关闭以允许列表滚入顶栏下方。
 */
private fun installChatListClipHooks() {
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
}

/**
 * 真包 SimpleModeHelper#u / #A 会在主页 Conversation 顶栏底部生成并显示 mStatusTitleDivider 分割线；
 * 开启无安全区顶栏时隐藏该分割线。
 */
private fun installHomeDividerHooks() {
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
}

/**
 * 真包 QUISecNavBar#T(Activity) / #U(Fragment) 内联调用 W(Window)->X() 重设 mRoot.paddingTop，
 * Z(ImageView, boolean) 为右侧按钮单独套圆底；全部钩住以保持 NagramXF 三段玻璃胶囊。
 */
private fun installSecNavHooks() {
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
}

/**
 * 真包 SystemBarTintManager 会通过 handleMessage / setStatusBarTintEnabled / setStatusBarAlpha
 * 异步恢复 DecorView 顶部的 140px mStatusBarTintView 色块（遮挡上移后的胶囊上半部）。
 */
private fun installStatusBarTintHooks() {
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
}

val View.dp: Float get() = resources.displayMetrics.density

private val watched = WeakHashMap<View, WeakReference<AppearanceObserver>>()
private var preferenceListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

fun refreshLooks() {
    // 壁纸或主题变化时开关值可能不变；统一刷新先丢缓存，让所有现有材质读取同一份角色色。
    Palette.invalidate()
    refreshPageAnimations()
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
    if (status > 0 || cutout > 0) {
        val next = maxOf(status, cutout)
        if (next != topInsetPx) {
            topInsetPx = next
            // inset 首次可读或旋转后变化时，重算已绑定的 AIO、二级页与主页顶栏；否则原先的 padding 会一直沿用旧值。
            refreshAioHeaders()
            refreshSecNavBars()
            refreshHomeTopBars()
        }
    }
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
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            refreshLooks()
            if (key == "未读实数" && on(key)) floated.toList().forEach(::requestTabBadgeLayout)
        }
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
    resetPageAnimations()
    watched.values.mapNotNull { it.get() }.forEach { it.dispose() }
    watched.clear()
    preferenceListener?.let { store()?.unregisterOnSharedPreferenceChangeListener(it) }
    preferenceListener = null
    floated.toList().forEach(::restoreBar)
    hidden.entries.toList().forEach { (view, visibility) -> view.visibility = visibility }
    hidden.clear()
    restoreBadgeLayouts()
    resetAioHeaders()
    resetSecNavBars()
    resetSearchBars()
    resetHomeTopBars()
}

/** 一轮遍历内复用的开关值：每个视图各查一次 SharedPreferences 是纯浪费。 */
