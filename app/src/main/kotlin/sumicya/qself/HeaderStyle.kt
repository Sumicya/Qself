// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.WindowInsets
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.RelativeLayout
import android.view.ViewTreeObserver
import android.widget.ImageView
import android.widget.TextView
import java.util.WeakHashMap
import kotlin.math.roundToInt

/**
 * 聊天页标题栏的状态与绘制。
 *
 * 这两块原来在 Looks.kt 里，和底栏、角标、抽屉、页面转场挤在同一个 3500 行文件里。
 * 它们服务的是同一件事——把 QQ 的 AIO 标题栏改成玻璃胶囊样式并原样还原——
 * 所以按问题边界整族搬出来，而不是按行数切开。
 *
 * 依赖方向是单向的：这里读 Looks.kt 的若干全局判断（开关、状态栏高度、渐隐表），
 * Looks.kt 那边通过 [HeaderState] 的公开方法驱动这里。没有反向依赖。
 * 判据：注册与注销一一对应——预绘制监听、布局变化监听、弱表注册三处挂，注销时必须三处全撤。
 * 边数：对外只有 aioHeaderStyle 一个入口，向内依赖 ChatHeaderHooks 的同一份状态。
 * 失败语义：反射取不到就整族不装，标题栏保持 QQ 原样，不半装。
 */

internal class HeaderPillsDrawable(private val host: View) : android.graphics.drawable.Drawable() {
    private val sharedScene = android.graphics.RenderNode(null)
    private var sharedSceneReady = false
    private var sceneDraws = 0
    private var sceneRecordDraw = -1
    private val sharedOverride: (Canvas) -> Boolean = { rc ->
        if (sharedSceneReady) {
            rc.drawRenderNode(sharedScene)
            true
        } else false
    }
    // 圆角只有一份来源：MIUIX 令牌。原来这里写死 23dp，跟气泡的 17dp、面板的 24dp 各说各话。
    private val backGlass = Glass(host, Miuix.BAR_DP * host.dp, kernelSurface = true, backdropOverride = sharedOverride)
    private val centerGlass = Glass(host, Miuix.BAR_DP * host.dp, kernelSurface = true, backdropOverride = sharedOverride)
    private val rightGlass = Glass(host, Miuix.BAR_DP * host.dp, kernelSurface = true, backdropOverride = sharedOverride)
    var leftRect = Rect()
    var centerRect = Rect()
    var rightRect = Rect()
    /** 三个临时 Rect 复用：原来每次 update 都 new 三个，而 onLayout 每帧都会走到这里。 */
    private val nextLeft = Rect()
    private val nextCenter = Rect()
    private val nextRight = Rect()

    fun update(layout: NagramHeaderLayout) {
        layout.leftPill.intoRect(nextLeft)
        layout.centerPill.intoRect(nextCenter)
        layout.rightPill.intoRect(nextRight)
        if (leftRect == nextLeft && centerRect == nextCenter && rightRect == nextRight) return
        // 拷贝而不是换引用：leftRect 这些本身对外暴露（draw 里读），不能被 next* 复用改掉。
        leftRect.set(nextLeft); centerRect.set(nextCenter); rightRect.set(nextRight)
        backGlass.bounds = leftRect; centerGlass.bounds = centerRect; rightGlass.bounds = rightRect
        invalidateSelf()
    }
    fun onTouch(event: MotionEvent, layout: NagramHeaderLayout) {
        val x = event.x; val y = event.y
        val xi = x.toInt(); val yi = y.toInt()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                when {
                    !layout.leftPill.isEmpty() && xi in layout.leftPill.left..layout.leftPill.right && yi in layout.leftPill.top..layout.leftPill.bottom -> {
                        backGlass.kernelTouchDown(x - layout.leftPill.left, y - layout.leftPill.top)
                        centerGlass.kernelTouchEnd(); rightGlass.kernelTouchEnd()
                    }
                    !layout.centerPill.isEmpty() && xi in layout.centerPill.left..layout.centerPill.right && yi in layout.centerPill.top..layout.centerPill.bottom -> {
                        centerGlass.kernelTouchDown(x - layout.centerPill.left, y - layout.centerPill.top)
                        backGlass.kernelTouchEnd(); rightGlass.kernelTouchEnd()
                    }
                    !layout.rightPill.isEmpty() && xi in layout.rightPill.left..layout.rightPill.right && yi in layout.rightPill.top..layout.rightPill.bottom -> {
                        rightGlass.kernelTouchDown(x - layout.rightPill.left, y - layout.rightPill.top)
                        backGlass.kernelTouchEnd(); centerGlass.kernelTouchEnd()
                    }
                    else -> {
                        backGlass.kernelTouchEnd(); centerGlass.kernelTouchEnd(); rightGlass.kernelTouchEnd()
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                backGlass.kernelTouchEnd(); centerGlass.kernelTouchEnd(); rightGlass.kernelTouchEnd()
            }
        }
    }
    fun sync() {
        backGlass.sync(); centerGlass.sync(); if (!rightRect.isEmpty) rightGlass.sync()
    }
    fun dispose() {
        sharedSceneReady = false
        sharedScene.discardDisplayList()
        backGlass.dispose(); centerGlass.dispose(); rightGlass.dispose()
    }
    override fun draw(canvas: Canvas) {
        val count = (if (!leftRect.isEmpty) 1 else 0) + (if (!centerRect.isEmpty) 1 else 0) + (if (!rightRect.isEmpty) 1 else 0)
        if (count == 0) return
        // 三颗胶囊共用一份底图，但这块底图要重画整个顶栏带（含背后的消息列表）。
        // 每帧重录等于把列表画三遍，这里每两帧录一次：滚动时最多差一帧，肉眼看不出来。
        sceneDraws++
        // 只有「这一帧真的会用到共享底图」才录。原来 count>=2 就录，可三颗胶囊里任何一颗
        // 尺寸为 0 时那颗根本不画，录出来的 sharedScene 只是被丢掉；更糟的是录这段本身会遍历
        // 整条顶栏背后的视图（含消息列表），在玻璃套玻璃的页面上还会把上层再画一遍。
        // 判据：能画的胶囊数 >= 2 且宿主真在窗口里，才值得付这次遍历。
        val painted = listOf(leftRect, centerRect, rightRect).count { !it.isEmpty }
        val hw = canvas.isHardwareAccelerated && host.width > 0 && host.height > 0 && painted >= 2 &&
            host.isAttachedToWindow && (sceneDraws - sceneRecordDraw >= 2 || !sharedSceneReady)
        if (hw) {
            val pad = (Miuix.BLUR_PAD_DP * host.dp).toInt()
            val w = host.width
            val h = host.height
            sharedScene.setPosition(-pad, -pad, w + pad, h + pad)
            // 这一段录制自己占一层深度：里面的任何一颗玻璃都被判为「内层」，不会再录自己的底图。
            // 原来这里直接从深度 0 开始录，于是底图里遇到的每颗胶囊都以「最外层」身份各录了一遍整页。
            BackdropRecorder.record("HeaderStyle.shared") {
                val sc = sharedScene.beginRecording(w + 2 * pad, h + 2 * pad)
                try {
                    sc.translate(pad.toFloat(), pad.toFloat())
                    backGlass.recordBehind(sc, useTightBounds = false)
                    sharedSceneReady = true
                    sceneRecordDraw = sceneDraws
                } finally {
                    sharedScene.endRecording()
                }
            }
        }
        try {
            // 三颗胶囊共一份底图：先画的那颗负责录，后两颗只是把同一份底图裁进各自的圆角。
            // 所以这里必须「录一次、画三颗」，不能让每颗各自再录一遍——那正是顶栏重影的来源。
            for ((rect, glass) in listOf(leftRect to backGlass, centerRect to centerGlass, rightRect to rightGlass)) {
                if (!rect.isEmpty) glass.draw(canvas)
            }
        } finally {
            // 共享底图只在这一次 draw 内有效：退出去就作废，下一帧按 sceneDraws 的节奏重录。
            sharedSceneReady = false
        }
    }
    override fun setAlpha(alpha: Int) {
        backGlass.alpha = alpha; centerGlass.alpha = alpha; rightGlass.alpha = alpha
    }
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
        backGlass.colorFilter = colorFilter; centerGlass.colorFilter = colorFilter; rightGlass.colorFilter = colorFilter
    }
    @Deprecated("Drawable opacity")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
}

internal class HeaderState(
    val bar: ViewGroup,
    val root: View?,
    val outer: View?,
    val dividerLine: View?,
    val upMask: View?,
    val leftBtn: View?,
    val unreadBadge: TextView?,
    val titleTv: TextView?,
    val titleTailTv: TextView?,
    val subIcon: View?,
    val right1: View?,
    val right2: View?,
    val right3: () -> View?,
    val centerFlipper: () -> View?,
    val centerSub1: () -> TextView?,
    val centerSub2: () -> TextView?,
    val multiSelectRoot: () -> View?,
) {
    val barBg = bar.background
    val rootBg = root?.background
    val outerBg = outer?.background
    val parentBg = (root?.parent as? View)?.background
    /** 从顶栏一直到 decor 的整条祖先链底色：顶部那块「背景板」就藏在其中某个容器上。 */
    private val ancestorBgs = LinkedHashMap<View, android.graphics.drawable.Drawable?>()
    private var ancestorScanned = false
    var origOuterPad = outer?.let { intArrayOf(it.paddingLeft, it.paddingTop, it.paddingRight, it.paddingBottom) }
    var lastAppliedOuterTop = -1
    var origRootPad = root?.let { intArrayOf(it.paddingLeft, it.paddingTop, it.paddingRight, it.paddingBottom) }
    var lastAppliedRootTop = -1
    val dividerVis = dividerLine?.visibility
    val upMaskVis = upMask?.visibility
    val right1Bg = right1?.background
    val right2Bg = right2?.background
    val origTouchDelegate = bar.touchDelegate
    val titleSize = titleTv?.textSize
    val titleGravity = titleTv?.gravity
    val origTitleColor = titleTv?.currentTextColor
    val origTailColor = titleTailTv?.currentTextColor
    private val savedIconTints = WeakHashMap<android.widget.ImageView, android.content.res.ColorStateList?>()
    private val recordedIconTints = WeakHashMap<android.widget.ImageView, Boolean>()
    private val savedBgTints = WeakHashMap<View, android.content.res.ColorStateList?>()
    private val recordedBgTints = WeakHashMap<View, Boolean>()
    private val savedSubColors = WeakHashMap<TextView, Int>()
    private val collapsedBadges = WeakHashMap<View, Int>()
    var lastGeom: NagramHeaderLayout? = null
    var lastRightViews: List<View> = emptyList()
    private var activeTouchTarget: View? = null
    private var downX = 0f
    private var downY = 0f
    val pills = HeaderPillsDrawable(bar)
    val avatar = android.widget.ImageView(bar.context).apply {
        scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
        outlineProvider = capsule()
        clipToOutline = true
        setOnClickListener { titleTv?.performClick() }
    }
    val preDraw = ViewTreeObserver.OnPreDrawListener {
        val started = System.nanoTime()
        try {
            headerPreDraw()
        } finally {
            CostMeter.add(COST_HEADER, started)
        }
        true
    }
    private fun headerPreDraw() {
        if (on("玻璃底栏")) {
            val o = outer
            val r = root
            val outerHasForeignBg = o?.background != null && o.background !== statusFades[o]
            if (bar.background !== pills || outerHasForeignBg || r?.background != null ||
                dividerLine?.visibility == View.VISIBLE || upMask?.visibility == View.VISIBLE ||
                (o != null && ((lastAppliedOuterTop >= 0 && o.paddingTop != lastAppliedOuterTop) || (lastAppliedOuterTop < 0 && o.paddingTop > 0))) ||
                (r != null && ((lastAppliedRootTop >= 0 && r.paddingTop != lastAppliedRootTop) || (lastAppliedRootTop < 0 && r.paddingTop > 0)))) {
                applyStyle()
            } else {
                pills.sync()
            }
        }
    }
    init {
        bar.viewTreeObserver.addOnPreDrawListener(preDraw)
    }
    private fun tintIcons(view: View?, dark: Boolean) {
        if (view == null || view === avatar) return
        val bright = android.content.res.ColorStateList.valueOf(Palette.roles().onSurface)
        if (view is android.widget.ImageView) {
            if (recordedIconTints[view] != true) {
                savedIconTints[view] = view.imageTintList
                recordedIconTints[view] = true
            }
            if (dark) {
                if (view.imageTintList != bright) view.imageTintList = bright
            } else {
                val orig = savedIconTints[view]
                if (view.imageTintList != orig) view.imageTintList = orig
            }
        } else if (view is TextView) {
            // sm1.u#f (0x7f0a2ec2 ivTitleBtnLeft) 是 TextView，返回箭头图标设在其 background 上，不能置空其 background！
            if (recordedBgTints[view] != true) {
                savedBgTints[view] = view.backgroundTintList
                recordedBgTints[view] = true
            }
            if (!savedSubColors.containsKey(view)) savedSubColors[view] = view.currentTextColor
            if (dark) {
                if (view.backgroundTintList != bright) view.backgroundTintList = bright
                view.compoundDrawableTintList = bright
                view.setTextColor(Palette.roles().onSurface)
            } else {
                val orig = savedBgTints[view]
                if (view.backgroundTintList != orig) view.backgroundTintList = orig
                view.compoundDrawableTintList = null
                savedSubColors[view]?.let(view::setTextColor)
            }
        } else if (view is ViewGroup) {
            for (i in 0 until view.childCount) tintIcons(view.getChildAt(i), dark)
        }
    }
    private fun findClickableTarget(view: View?): View? {
        var cur = view
        while (cur != null && cur !== bar) {
            if (cur.hasOnClickListeners() || cur.isClickable) return cur
            cur = cur.parent as? View
        }
        return view
    }
    fun dispatchPillTouch(event: MotionEvent): Boolean {
        val geom = lastGeom ?: return false
        if (bar.visibility != View.VISIBLE) return false
        pills.onTouch(event, geom)
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            activeTouchTarget = null
            downX = event.x; downY = event.y
            val x = event.x.toInt()
            val y = event.y.toInt()
            val rawTarget: View? = when {
                !geom.leftPill.isEmpty() && x in geom.leftPill.left..geom.leftPill.right && y in geom.leftPill.top..geom.leftPill.bottom -> {
                    val unread = unreadBadge?.takeIf { it.visibility == View.VISIBLE && (it.hasOnClickListeners() || it.isClickable) }
                    if (unread != null && x >= unread.left) unread
                    else leftBtn?.takeIf { it.visibility == View.VISIBLE }
                }
                !geom.centerPill.isEmpty() && x in geom.centerPill.left..geom.centerPill.right && y in geom.centerPill.top..geom.centerPill.bottom -> {
                    val flip = centerFlipper()?.takeIf { it.visibility == View.VISIBLE && (it.hasOnClickListeners() || it.isClickable) }
                    if (flip != null && y >= flip.top) flip else titleTv?.takeIf { it.visibility == View.VISIBLE }
                }
                !geom.rightPill.isEmpty() && x in geom.rightPill.left..geom.rightPill.right && y in geom.rightPill.top..geom.rightPill.bottom -> {
                    if (lastRightViews.size == 1) lastRightViews[0]
                    else if (lastRightViews.isNotEmpty()) {
                        val slotW = (geom.rightPill.width().toFloat() / lastRightViews.size).coerceAtLeast(1f)
                        val idx = ((x - geom.rightPill.left) / slotW).toInt().coerceIn(0, lastRightViews.lastIndex)
                        lastRightViews[idx]
                    } else null
                }
                else -> null
            }
            activeTouchTarget = findClickableTarget(rawTarget)
        }
        val target = activeTouchTarget ?: return false
        val copy = MotionEvent.obtain(event)
        copy.setLocation(target.width / 2f, target.height / 2f)
        val handled = try { target.dispatchTouchEvent(copy) } finally { copy.recycle() }
        if (action == MotionEvent.ACTION_UP) {
            val slop = android.view.ViewConfiguration.get(bar.context).scaledTouchSlop
            if (!handled && kotlin.math.abs(event.x - downX) <= slop && kotlin.math.abs(event.y - downY) <= slop) {
                target.performClick()
            }
            activeTouchTarget = null
        } else if (action == MotionEvent.ACTION_CANCEL) {
            activeTouchTarget = null
        }
        return true
    }
    fun applyStyle() {
        if (!on("玻璃底栏")) { restore(); return }
        if (avatar.parent == null) {
            val size = (Miuix.HEADER_AVATAR_DP * bar.dp).roundToInt()
            bar.addView(avatar, RelativeLayout.LayoutParams(size, size))
        }
        avatar.visibility = View.VISIBLE
        if (bar.background !== pills) bar.background = pills
        // 清除 ViewUtils.d 按旧坐标挂载的 TouchDelegate，交由 dispatchPillTouch 精确按胶囊命中转发。
        if (bar.touchDelegate != null) bar.touchDelegate = null
        bar.clipChildren = false; bar.clipToPadding = false
        (root as? ViewGroup)?.let { it.clipChildren = false; it.clipToPadding = false }
        (outer as? ViewGroup)?.let { it.clipChildren = false; it.clipToPadding = false }
        root?.background = null
        outer?.background = null
        // 聊天页同一条规则：顶栏外层（sm1.u#k，从 y=0 铺到标题栏底）自己的背景换成安全区渐变。
        outer?.let { statusFade(it) }
        (root?.parent as? View)?.background = null
        // 顶部背景板：不只顶栏自己，整条祖先链上任何一层的不透明底色都会把顶上那条盖住，
        // 让消息和壁纸透不上来。逐层清空并记住原值，关开关时按原样还回去。
        if (!ancestorScanned) {
            ancestorScanned = true
            var p: View? = bar.parent as? View
            while (p != null && p !is android.widget.FrameLayout) {
                ancestorBgs[p] = p.background
                p = p.parent as? View
            }
        }
        // 自己挂上去的安全区渐变不算「祖先底色」，别在这一步把它抹掉。
        for (v in ancestorBgs.keys) if (v.background != null && v.background !== statusFades[v]) v.background = null
        // 动态捕获 AIOTitleVB#Y1 / #A1 延后设置的 statusBarHeight（140px）并按 reducedSafeTop 压缩顶部内边距。
        outer?.let { o ->
            if (o.paddingTop != lastAppliedOuterTop && o.paddingTop > 0) {
                origOuterPad = intArrayOf(o.paddingLeft, o.paddingTop, o.paddingRight, o.paddingBottom)
            }
            val orig = origOuterPad
            if (orig != null && orig[1] > 0) {
                val reducedTop = reducedSafeTop(orig[1], bar.dp)
                if (lastAppliedOuterTop != reducedTop) {
                    lastAppliedOuterTop = reducedTop
                    aioSafeTopRemovedPx = (orig[1] - reducedTop).coerceAtLeast(0)
                    recordQselfEvent("AIO 顶栏 outer 顶部 ${orig[1]}px -> ${reducedTop}px（状态栏/摄像头下沿=${topInsetPx}px，下移=${safeTopShiftDp()}dp）")
                    refreshInputLayout()
                }
                if (o.paddingTop != reducedTop || o.paddingBottom != 0) o.setPadding(orig[0], reducedTop, orig[2], 0)
                // 安全区一去掉，标题栏就被推到 y=0，里面的按钮会落到状态栏底下（真机：状态栏 0~141px，
                // 返回键跑到 y=26）。把去掉的那段补成标题栏自己的内容内边距，玻璃板从 y=0 铺满顶部，
                // 按钮仍留在状态栏以下，两边不相撞。
                compensateTitleSafeTop(bar, aioTopCompensation())
            }
        }
        root?.takeIf { it !== outer }?.let { r ->
            if (r.paddingTop != lastAppliedRootTop && r.paddingTop > 0) {
                origRootPad = intArrayOf(r.paddingLeft, r.paddingTop, r.paddingRight, r.paddingBottom)
            }
            val orig = origRootPad
            if (orig != null && orig[1] > 0) {
                val reducedTop = reducedSafeTop(orig[1], bar.dp)
                if (lastAppliedRootTop != reducedTop) {
                    lastAppliedRootTop = reducedTop
                    recordQselfEvent("AIO 顶栏 root 顶部 ${orig[1]}px -> ${reducedTop}px（下沿=${topInsetPx}px，下移=${safeTopShiftDp()}dp）")
                }
                if (r.paddingTop != reducedTop || r.paddingBottom != 0) r.setPadding(orig[0], reducedTop, orig[2], 0)
            }
        }
        dividerLine?.visibility = View.GONE
        upMask?.visibility = View.GONE
        right1?.background = null
        right2?.background = null
        right3()?.background = null
        val dark = night()
        for (btn in listOf(leftBtn, right1, right2, right3(), bar.findViewById(0x7f0a1630), multiSelectRoot())) tintIcons(btn, dark)
        titleTv?.let {
            it.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, Miuix.HEADER_TITLE_SP)
            it.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            if (dark) it.setTextColor(Palette.roles().onSurface) else origTitleColor?.let(it::setTextColor)
        }
        titleTailTv?.let {
            if (dark) it.setTextColor(Palette.roles().onSurfaceVariant) else origTailColor?.let(it::setTextColor)
        }
        for (sub in listOf(centerSub1(), centerSub2())) sub?.let {
            if (!savedSubColors.containsKey(it)) savedSubColors[it] = it.currentTextColor
            it.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, Miuix.HEADER_SUB_SP)
            it.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            if (dark) it.setTextColor(Palette.roles().onSurfaceVariant) else savedSubColors[it]?.let(it::setTextColor)
        }
        bar.requestLayout(); bar.invalidate()
    }
    fun restore() {
        activeTouchTarget = null
        lastGeom = null
        lastRightViews = emptyList()
        lastAppliedOuterTop = -1
        lastAppliedRootTop = -1
        if (avatar.parent === bar) bar.removeView(avatar)
        if (bar.background === pills) bar.background = barBg
        bar.touchDelegate = origTouchDelegate
        root?.background = rootBg
        outer?.let(::dropStatusFade)
        outer?.background = outerBg
        (root?.parent as? View)?.background = parentBg
        for ((v, bg) in ancestorBgs) v.background = bg
        ancestorBgs.clear()
        ancestorScanned = false
        outer?.let { o -> origOuterPad?.let { o.setPadding(it[0], it[1], it[2], it[3]) } }
        root?.takeIf { it !== outer }?.let { r -> origRootPad?.let { r.setPadding(it[0], it[1], it[2], it[3]) } }
        if (dividerLine != null && dividerVis != null) dividerLine.visibility = dividerVis
        if (upMask != null && upMaskVis != null) upMask.visibility = upMaskVis
        right1?.background = right1Bg
        right2?.background = right2Bg
        for ((iv, _) in recordedIconTints) {
            iv.imageTintList = savedIconTints[iv]
        }
        savedIconTints.clear(); recordedIconTints.clear()
        for ((v, _) in recordedBgTints) {
            v.backgroundTintList = savedBgTints[v]
            if (v is TextView) v.compoundDrawableTintList = null
        }
        savedBgTints.clear(); recordedBgTints.clear()
        for ((v, vis) in collapsedBadges) v.visibility = vis
        collapsedBadges.clear()
        if (titleTv != null && titleSize != null && titleGravity != null) {
            titleTv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, titleSize)
            titleTv.gravity = titleGravity
            origTitleColor?.let(titleTv::setTextColor)
        }
        if (titleTailTv != null && origTailColor != null) titleTailTv.setTextColor(origTailColor)
        for ((sub, col) in savedSubColors) sub.setTextColor(col)
        savedSubColors.clear()
        bar.requestLayout(); bar.invalidate()
    }
    fun collapseBadge(v: View, hide: Boolean) {
        if (hide) {
            collapsedBadges.putIfAbsent(v, v.visibility)
            if (v.visibility != View.GONE) v.visibility = View.GONE
        } else {
            collapsedBadges.remove(v)?.let { if (v.visibility != it) v.visibility = it }
        }
    }
    fun dispose() {
        if (bar.viewTreeObserver.isAlive) bar.viewTreeObserver.removeOnPreDrawListener(preDraw)
        restore()
        pills.dispose()
    }
}

internal var aioSafeTopRemovedPx = 0

/**
 * 顶栏内容要往下让的像素数：状态栏还在时等于「QQ 预留的状态栏高度减去我们压掉的量」，
 * 按钮因此停在状态栏以下；状态栏被本模块藏掉后这段让位本身就是空白，一律让 0，
 * 标题栏直接顶到屏幕最上沿。
 */
internal fun aioTopCompensation(): Int = aioSafeTopRemovedPx

/**
 * AIO 标题栏底边在窗口里的 y（px）。顶栏本身透明、三颗玻璃胶囊浮在上面：
 * 消息区从窗口最上沿铺下来（滚动时从胶囊底下穿过），顶部内边距取这条底边，
 * 于是收起状态栏后不再留一条空白背景带，最后一条消息也不会顶到胶囊上。
 */
@Volatile
internal var aioHeaderBottomPx = 0

internal fun aioHeaderBottom(): Int = aioHeaderBottomPx


/**
 * AIO 顶栏被去掉的安全区像素数。真包 `AIOMsgListGroup.paddingTop = 238 = 141(状态栏) + 97(标题栏)`，
 * 顶栏整体上移后消息列表顶部内边距必须同步减掉同样的量，否则标题栏与第一条消息之间会空出一大段。
 */
@Volatile
private var aioSnapshotAt = 0L

internal fun aioLayoutSnapshot(bar: View) {
    if (!on("全量日志")) return
    val now = android.os.SystemClock.uptimeMillis()
    if (now - aioSnapshotAt < 3000L) return
    aioSnapshotAt = now
    aioGeometry(bar)
    captureViewRootSnapshot(bar, "AIO-Header-LaidOut:${bar.context.javaClass.simpleName}")
}

/**
 * AIO 顶栏的一行几何账：状态栏到底多高、顶栏被压到多少、标题栏与消息区实际落在屏幕哪个 y、
 * 以及还有没有祖先开着 `fitsSystemWindows`（开了就会把状态栏高度重新贴回 AIO 内容区，
 * 「顶栏安全区还是没去」的残余往往就藏在这里）。只写日志，不改任何布局。
 */
/**
 * 顶栏安全区被去掉 `removed` px 后，把同样一段补成标题栏自己的内容内边距：
 * 玻璃板从 y=0 一直铺到底，按钮（返回键、群名、右侧按钮）仍停在状态栏以下，不与状态栏相撞。
 * `removed = 0`（滑条在 100%，或开关关闭）时把内边距还原成 0。
 */
private fun aioGeometry(bar: View) {
    val root = bar.rootView
    val statusTop = runCatching {
        root.rootWindowInsets?.getInsets(WindowInsets.Type.statusBars())?.top ?: 0
    }.getOrDefault(0)
    val loc = IntArray(2)
    fun screenTop(v: View?): Int =
        if (v == null) -1 else runCatching { v.getLocationOnScreen(loc); loc[1] }.getOrDefault(-1)
    val title = runCatching { root.findViewById<View>(0x7f0a6c15) }.getOrNull()       // AIOTitleRelativeLayout
    val titleOuter = runCatching { root.findViewById<View>(0x7f0a6bc6) }.getOrNull()  // 顶栏外层容器
    val msgArea = runCatching { root.findViewById<View>(0x7f0a02b5) }.getOrNull()     // AIOAnimationContainer（消息区）
    val back = runCatching { root.findViewById<View>(0x7f0a2ec2) }.getOrNull()        // ivTitleBtnLeft
    var fit: View? = null
    var p = bar.parent as? View
    while (p != null) {
        if (p.fitsSystemWindows) { fit = p; break }
        p = p.parent as? View
    }
    recordQselfEvent(
        "AIO 几何 : 状态栏=${statusTop}px 顶栏容器padTop=${titleOuter?.paddingTop ?: -1}px " +
            "标题栏y=${screenTop(title)} 高=${title?.height ?: -1} 消息区y=${screenTop(msgArea)} " +
            "返回键y=${screenTop(back)} 已去掉安全区=${aioSafeTopRemovedPx}px " +
            "fitsSystemWindows祖先=${fit?.javaClass?.simpleName ?: "无"}(padTop=${fit?.paddingTop ?: -1}) " +
            "(下移=${safeTopShiftDp()}dp)",
    )
}

internal fun compensateTitleSafeTop(bar: View, removed: Int) {
    if (bar.paddingTop == removed) return
    val before = bar.paddingTop
    bar.setPadding(bar.paddingLeft, removed, bar.paddingRight, bar.paddingBottom)
    recordQselfEvent(
        "AIO 顶栏内容补偿：去掉安全区 ${removed}px 补进标题栏 paddingTop（$before -> $removed），" +
            "按钮留在状态栏以下；标题栏目标高度=${(Miuix.HEADER_H_DP * bar.dp).roundToInt() + removed}px",
    )
}


internal class StatusFadeDrawable(val color: Int) : android.graphics.drawable.Drawable() {
    private val paint = android.graphics.Paint()
    private var shader: android.graphics.LinearGradient? = null
    private var builtHeight = -1

    override fun draw(canvas: Canvas) {
        val h = bounds.height()
        if (h <= 0 || bounds.width() <= 0) return
        val live = shader?.takeIf { builtHeight == h } ?: build(h)
        paint.shader = live
        canvas.drawRect(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat(), paint)
    }

    private fun build(h: Int): android.graphics.LinearGradient {
        builtHeight = h
        val made = android.graphics.LinearGradient(
            0f, 0f, 0f, h.toFloat(), statusFadeColors(color), null, android.graphics.Shader.TileMode.CLAMP,
        )
        shader = made
        probe(h, made)
        return made
    }

    /** 让 Skia 把这条渐变真正渲染成像素再读回来：量的是渲染结果，不是自己验算。 */
    private fun probe(h: Int, live: android.graphics.Shader) {
        if (h !in 1..1024) return   // 只给顶栏那一条带子读，别为异常高度分配位图
        val column = IntArray(h)
        val rendered = runCatching {
            val bitmap = android.graphics.Bitmap.createBitmap(1, h, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val brush = android.graphics.Paint()
            brush.shader = live
            canvas.drawRect(0f, 0f, 1f, h.toFloat(), brush)
            bitmap.getPixels(column, 0, 1, 0, 0, 1, h)
            bitmap.recycle()
        }
        if (rendered.isFailure) {
            log("状态栏渐变自检没能渲染，跳过读数", rendered.exceptionOrNull())
            return
        }
        var worst = 0
        var prev = (column[0] ushr 24) and 0xFF
        for (i in 1 until h) {
            val a = (column[i] ushr 24) and 0xFF
            worst = maxOf(worst, kotlin.math.abs(a - prev))
            prev = a
        }
        recordQselfEvent(
            "状态栏渐变 : 高=${h}px 底色=#${Integer.toHexString(color)} " +
                "Skia 读数 相邻行不透明度最大差=${worst}/255 亮度上限=${worst}/255 阈值=6",
        )
    }

    // 宿主偶尔会对背景做 setAlpha 渐变；这条带子不跟着变，否则安全区又露出来了。
    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) = Unit
    // 抽象方法必须覆写；API 35 起它已弃用，两条 suppress 与 EdgeFadeDrawable 当年同一处理。
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
}

// ---- 状态栏安全区：顶栏底下那一段自己变成渐变。
//
// 不是「在列表上再叠一层」：载体是顶栏容器自己的背景（原本透明、在列表之后绘制），所以从消息区滚上来的
// 内容在顶栏底下淡出，标题按钮仍在它之上。曲线取 1 - smoothstep，两端斜率为 0：顶端不硬，底端也不在
// 容器下沿留折线。整块只有一层 LinearGradient，没有第二层，也没有描边。

private const val STATUS_FADE_STOPS = 13

/** 0..1 上的不透明度：顶端 1、底端 0，两端斜率为 0。 */
internal fun statusFadeAlpha(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    val y = 1f - x
    return y * y * (1f + 2f * x)
}

/** 停靠点颜色：同一个颜色只改 alpha，首尾精确为 255 与 0。 */
internal fun statusFadeColors(argb: Int, stops: Int = STATUS_FADE_STOPS): IntArray {
    val n = stops.coerceAtLeast(2)
    return IntArray(n) { i ->
        val a = if (i == 0) 255 else if (i == n - 1) 0 else (255 * statusFadeAlpha(i / (n - 1f))).roundToInt()
        tint(argb, a)
    }
}

internal fun resetStatusFades() {
    statusFades.keys.toList().forEach(::dropStatusFade)
    statusFades.clear(); statusFadeOrig.clear(); fadedRoots.clear()
}

internal val statusFades = WeakHashMap<View, StatusFadeDrawable>()

internal fun statusFade(container: View) {
    if (!on("玻璃底栏")) { dropStatusFade(container); return }
    // 还没量出尺寸就等下一次（walk 200ms 一次），别在首帧把已经挂好的渐变撤掉。
    if (container.width <= 0 || container.height <= 0) return
    val root = container.rootView
    val owner = fadedRoots[root]
    if (owner != null && owner !== container) return
    val (color, source) = fadeColorBehind(container)
    val existing = statusFades[container]
    val fade = if (existing != null && existing.color == color) existing else {
        statusFadeOrig.putIfAbsent(container, container.background)
        StatusFadeDrawable(color).also {
            statusFades[container] = it
            recordQselfEvent(
                "状态栏渐变 : 挂到 ${container.javaClass.simpleName}@0x${Integer.toHexString(container.id)} " +
                    "高=${container.height}px 底色=#${Integer.toHexString(color)} 来源=$source",
            )
        }
    }
    fadedRoots[root] = container
    if (container.background !== fade) container.background = fade
}

/** 撤掉这一层的渐变，原背景原样还回去（原来没有背景就还成没有）。 */
internal fun dropStatusFade(container: View) {
    val fade = statusFades.remove(container) ?: return
    val original = statusFadeOrig.remove(container)
    if (container.background === fade) container.background = original
    val root = container.rootView
    if (fadedRoots[root] === container) fadedRoots.remove(root)
}

internal var topInsetPx = 0


internal val fadedRoots = WeakHashMap<View, View>()

/** 这块底下真实的底色：先看同父里排在它前面、铺满整块的实心底，再退到窗口根与 DecorView。 */


internal fun topInsetPx(): Int = topInsetPx

internal val statusFadeOrig = WeakHashMap<View, android.graphics.drawable.Drawable?>()
private fun fadeColorBehind(container: View): Pair<Int, String> {
    val parent = container.parent as? ViewGroup
    if (parent != null) {
        val index = parent.indexOfChild(container)
        for (i in index - 1 downTo 0) {
            val sibling = parent.getChildAt(i)
            if (sibling.visibility != View.VISIBLE) continue
            if (sibling.width < container.width || sibling.height < container.height) continue
            val c = (sibling.background as? android.graphics.drawable.ColorDrawable)?.color ?: continue
            if ((c ushr 24) and 0xFF != 0xFF) continue
            return c to "同层 ${sibling.javaClass.simpleName} 底色"
        }
    }
    val root = container.rootView
    ((root.background as? android.graphics.drawable.ColorDrawable)?.color)
        ?.takeIf { (it ushr 24) and 0xFF == 0xFF }?.let { return it to "窗口根底色" }
    (((root.context as? Activity)?.window?.decorView?.background) as? android.graphics.drawable.ColorDrawable)
        ?.color?.takeIf { (it ushr 24) and 0xFF == 0xFF }?.let { return it to "DecorView 底色" }
    return Palette.roles().surfaceContainerLowest to "MD3 角色色兜底"
}

/** 给这一层挂上安全区渐变；同一窗口只挂一层，重复调用没有副作用。 */
