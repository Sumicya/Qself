// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.animation.ValueAnimator
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min

/**
 * HyperOS 磨砂玻璃材质：把宿主身后的内容录进 RenderNode，先做可配置高斯模糊，再经 AGSL
 * 做轻量折射、低饱和度校正与主题角色色罩层。材质层级依靠模糊后的背景、surface 透色和轻微
 * 按压高光，不使用 iOS 式强色散或大幅凸透镜。
 *
 * 底栏、设置入口、菜单与输入区共享 KernelBar 的同一组模糊与角色色规则；面板保留自身圆角，
 * 不复制胶囊几何。[radius] 是圆角上限；[selected] 给底栏同步选中页签的高光位置。
 *
 * 底图每 REFRESH_EVERY_FRAMES 帧才录一次。按帧数而不是按时间，避免低帧率时退化为每帧重录。
 */
private const val REFRESH_EVERY_FRAMES = 2

/**
 * 底图录制的**重入闸**。这是「重影」的根因所在。
 *
 * 录一张玻璃的底图，做法是把身前的兄弟视图挨个 `draw()` 进一个 RenderNode
 *（[Glass.recordBehind] 里的 `paint(rc, s) { s.draw(it) }`）。如果那个兄弟视图自己
 * 也挂着玻璃，它的 `draw()` 会再走一遍 [Glass.drawInner] → [Glass.backdrop] → [Glass.recordBehind]，
 * 于是**同一条父链、同一批兄弟、同一段文字**被画进上一层正在录制的底图里；再套一层就再来一遍。
 * 玻璃套玻璃三层的页面上，一行字因此在一帧里被画四遍，每层的偏移与透明度都不一样，
 * 屏幕上看到的就是一摞从小往大、越往下越淡的鬼影。截图里「功能」「隐私」那几摞就是这个。
 *
 * 闸的口径：最外层录，内层一律**不录**，改画纯色罩（[Glass.drawInner] 的 `drawn=false` 支）。
 * 内层本来就是压在别人底图上的小胶囊，画纯色看不出差别；重影却是肉眼可见的硬伤。
 *
 * 纯 Kotlin，不碰 View，能在 JVM 上直接测——重入这种 bug 靠读代码是抓不住的。
 */
/**
 * 这一层玻璃该「录底图」还是「退化成纯色罩」——把判断从绘制流程里拎出来，测试能直接钉住。
 *
 * 两个条件缺一不可：
 *  - 线程上还没有任何人在录（[BackdropRecorder.busy] 为 false）；
 *  - 调用方（[Glass.draw] 的闸）给了录制权。
 *
 * 共享底图那条路（顶栏三颗胶囊直接调 [Glass.recordBehind]）在开始录制时就把线程标成「正在录」，
 * 所以底图里遇到的每一颗玻璃在这里都会得到 false —— 它们画纯色罩，不再各自录一遍整页。
 * 第一版只把这个判断放在 draw() 里，于是共享底图那一段的深度是 0，三颗胶囊各录了一份整页，
 * 屏幕上就是一摞从大到小、越往下越淡的鬼影。
 */
internal fun glassMayRecordBackdrop(recordingAllowed: Boolean, busy: Boolean): Boolean =
    recordingAllowed && !busy

/**
 * 录制入口日志：谁开的录制、当时深度、调用栈前五帧。重影与合并头像改了几轮没修好，
 * 这轮不猜，先埋点让导出的日志说话——先判清是哪条路、哪层深度在开录，再动判定代码。
 *
 * 可导出：走 [log] → [recordQselfEvent] 环形缓冲，随「导出全量日志」按钮进报告 [4] Events 节、
 * 剪贴板与 /storage/emulated/0/Download/qq-diag.txt。
 *
 * 量控：录制一帧要开好几次，逐次全记会把 1500 行缓冲几秒冲垮、反而毁证据；同一入口
 * 首 [FIRST_FULL] 次逐次记全字段，之后 [QUIET_MS] 内只汇总一行（累计次数＋深度区间）。
 * 抓调用栈一次几微秒，只在真的发日志时抓，不占录制热路径。
 */
private object RecordOpenLog {
    private const val FIRST_FULL = 3
    private const val QUIET_MS = 5_000L

    private class Site {
        var opens = 0
        var dMin = Int.MAX_VALUE
        var dMax = Int.MIN_VALUE
        var lastEmitMs = 0L
    }

    private val sites = ConcurrentHashMap<String, Site>()

    fun open(who: String, depth: Int) {
        val site = sites.computeIfAbsent(who) { Site() }
        synchronized(site) {
            site.opens++
            if (depth < site.dMin) site.dMin = depth
            if (depth > site.dMax) site.dMax = depth
            val now = System.currentTimeMillis()
            if (site.opens > FIRST_FULL && now - site.lastEmitMs < QUIET_MS) return
            site.lastEmitMs = now
            log(recordOpenLine(who, depth, topFrames(5), site.opens, site.dMin, site.dMax))
        }
    }

    /** 调用栈前 n 帧：掐掉取栈与本对象自身，第一帧就是谁开的录制。 */
    private fun topFrames(n: Int): List<String> {
        val out = ArrayList<String>(n)
        for (e in Thread.currentThread().stackTrace) {
            val s = e.toString()
            if (s.startsWith(Thread::class.java.name) || s.contains("RecordOpenLog") || s.contains("BackdropRecorder")) continue
            out.add(s)
            if (out.size == n) break
        }
        return out
    }
}

/**
 * 一次录制入口的开录日志行。纯函数：「谁／深度／调用栈前五帧俱全」这条判据由测试直接钉住，
 * 不靠看真机日志目测。区间分隔符用 `~` 不用 `..`：dexcheck 的「别拼名字」禁插值串里
 * 「有点＋大写」的组合（防拿模板拼类名），字段名与分隔符都不许踩那条线。
 */
internal fun recordOpenLine(who: String, depth: Int, frames: List<String>, opens: Int, dMin: Int, dMax: Int): String =
    "录制入口 who=$who depth=$depth frames=${frames.joinToString(" ← ")} open#$opens depthRange=$dMin~$dMax"

internal object BackdropRecorder {
    private val depth = ThreadLocal<Int>()

    /**
     * 进一层。返回 true 表示这一层是顶层、可以录；无论返回什么，都必须配对调 [end]。
     * [who] 是谁开的录制（调用点名），只用于 [RecordOpenLog] 的日志与量控，不参与判定。
     */
    fun begin(who: String = "(无名)"): Boolean {
        val d = depth.get() ?: 0
        depth.set(d + 1)
        RecordOpenLog.open(who, d + 1)
        return d == 0
    }

    /** 退一层。计数器归零就从 ThreadLocal 里删掉，别在线程池上留垃圾。 */
    fun end() {
        val d = (depth.get() ?: 1) - 1
        if (d <= 0) depth.remove() else depth.set(d)
    }

    /** 当前线程是否已经在录。用于「明知在录就别开第二条路」的判断。 */
    fun busy(): Boolean = (depth.get() ?: 0) > 0
}

class Glass(
    private val host: View,
    private val radius: Float = Float.MAX_VALUE,
    kernelBar: Boolean = false,
    kernelButton: Boolean = false,
    kernelSurface: Boolean = false,
    private val backdropOverride: ((Canvas) -> Boolean)? = null,
    private val selected: (() -> View?)? = null,
) : Drawable() {
    private val kernel = if (kernelBar || kernelButton || kernelSurface) KernelBar(host, { behind(it) }, { invalidateSelf() }, standalone = !kernelBar, cornerRadius = if (kernelSurface) radius else Float.MAX_VALUE, deformBody = !kernelSurface) else null
    private val dp = host.dp
    private val node = RenderNode(null)
    private val pad = (Miuix.GLASS_SAMPLE_DP * dp).toInt() // 边缘折射往里采样，留一点余量就够
    private val lens = RuntimeShader(LENS)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val layerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val here = IntArray(2)
    private val there = IntArray(2)
    private var key = 0L
    private var keyAccent = 0
    private var busy = false
    private var drawableAlpha = 255
    private var drawableColorFilter: ColorFilter? = null
    private var lastFailureKey = Long.MIN_VALUE
    private var draws = 0
    private var lastRecordDraw = -1
    private var recordValid = false
    /** 内层退化成纯色罩的次数：真机上一直涨，就说明这页确实在玻璃里套玻璃。 */
    private var nestedRenders = 0
    private var nestedLogged = 0L
    // 按压：透镜往内凹一点 + 一层柔光，140ms 起落
    private var press = 0f
    private var pressed = false
    private val pressAnim = ValueAnimator.ofFloat(0f, 0f).apply {
        duration = 140
        addUpdateListener { press = it.animatedValue as Float; invalidateSelf() }
    }

    // 选中高亮：圆心从 fromX 弹到 toX
    private var target: View? = null
    private var fromX = 0f
    private var toX = 0f
    private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        key = 0L; recordValid = false; invalidateSelf()
    }
    private val attachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { kernel?.attach(); key = 0L; invalidateSelf() }
        override fun onViewDetachedFromWindow(v: View) { stopAnimations() }
    }
    init {
        if (host.isAttachedToWindow) kernel?.attach()
        host.addOnLayoutChangeListener(layoutListener)
        host.addOnAttachStateChangeListener(attachListener)
    }
    private fun stopAnimations() {
        kernel?.stop()
        pressAnim.cancel(); anim.cancel(); press = 0f; pressed = false; target = null
        busy = false; key = 0L; recordValid = false; node.discardDisplayList()
    }
    fun dispose() {
        stopAnimations()
        host.removeOnLayoutChangeListener(layoutListener)
        host.removeOnAttachStateChangeListener(attachListener)
    }

    /**
     * 内层玻璃退化成一块角色色罩：不录底图、不做折射、不加离屏层。
     *
     * 为什么不干脆什么都不画：内层胶囊（顶栏三颗、设置入口、菜单）本来就是压在别人底图上的
     * 一层半透明面，直接不画会让那一块变透明、露出底下的字，比重影还难看。
     * 这里画的是 [Palette] 的 surfaceContainer + 固定 72% 不透明，圆角与宿主一致；
     * 颜色跟玻璃罩色同源，所以一片页面上看不出两种材质。
     */
    private fun drawPlain(canvas: Canvas, b: android.graphics.Rect) {
        nestedRenders++
        val now = android.os.SystemClock.uptimeMillis()
        if (now - nestedLogged >= 5_000L) {
            nestedLogged = now
            log("玻璃套玻璃：内层改为纯色罩，跳过底图录制（累计 $nestedRenders 次）")
        }
        paint.shader = null
        paint.color = tint(Palette.roles().surfaceContainer, 0xB8)
        paint.alpha = drawableAlpha
        val r = min(radius, min(b.width(), b.height()) / 2f)
        rect.set(b)
        if (r > 0f) canvas.drawRoundRect(rect, r, r, paint) else canvas.drawRect(rect, paint)
        paint.colorFilter = drawableColorFilter
    }

    private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 480
        interpolator = null
        addUpdateListener { invalidateSelf() }
    }

    override fun draw(canvas: Canvas) {
        val started = System.nanoTime()
        // 闸开在 draw() 这一层，不是在某一支分支里。玻璃的两种画法都会去录底图：
        // 非 kernel 走 [backdrop]，kernel 走 KernelBar.prepare 的 behind。
        // 原来只把闸裹在 backdrop 那一支上，kernel 支在前面就 return 了 —— 而这正是
        // 玻璃套玻璃的主犯（底栏、顶栏三胶囊、设置入口都是 kernelSurface/kernelButton）。
        // 于是内层把父链重画进自己的底图，一层套一层，屏幕上就是一摞鬼影。
        //
        // busy 必须在 begin() **之前**取：begin() 把自己那层计进深度，之后再读 busy() 恒真——
        // 上一版把闸接成 glassMayRecordBackdrop(top, begin 后的读数)，判据恒 false，
        // 每块玻璃都退化纯色罩，backdrop/kernel 整条材质路径静默死掉。判据（纯函数）没变，
        // 错的是接线：真机没验过，全绿的单测也钉不住求值顺序。
        val busyBefore = BackdropRecorder.busy()
        val top = BackdropRecorder.begin("Glass.draw")
        try {
            drawInner(canvas, record = top, busy = busyBefore)
        } finally {
            BackdropRecorder.end()
            CostMeter.add(COST_GLASS, started)
        }
    }

    /**
     * @param record 这一层能不能录底图。只有最外层为 true；内层一律 false，
     * 走「不录、画角色色纯色罩」的那条路，见 [BackdropRecorder] 与 [drawPlain].
     * @param busy 开始之前线程上有没有**别人**在录（调用方在 begin() 之前取的读数，自己那层不算）。
     */
    private fun drawInner(canvas: Canvas, record: Boolean, busy: Boolean) {
        val b = bounds
        if (b.isEmpty) return
        if (!glassMayRecordBackdrop(record, busy)) {
            drawPlain(canvas, b)
            return
        }
        kernel?.let { it.draw(canvas, b, drawableAlpha, drawableColorFilter); return }
        val night = night()
        lens.setFloatUniform("press", press)
        rect.set(b)
        // 不透明又没有调色滤镜时不需要离屏层：每帧每人省一次整块 saveLayer。
        val opaque = drawableAlpha == 255 && drawableColorFilter == null
        if (!opaque) {
            layerPaint.alpha = drawableAlpha
            layerPaint.colorFilter = drawableColorFilter
        }
        val layer = if (opaque) -1 else canvas.saveLayer(rect, layerPaint)
        try {
            val drawn = canvas.isHardwareAccelerated && !busy && runCatching { backdrop(canvas, night) }
                .onFailure {
                    val failureKey = (b.width().toLong() shl 32) xor b.height().toLong()
                    if (failureKey != lastFailureKey) {
                        lastFailureKey = failureKey
                        log("玻璃录制失败，本帧退化为纯色并继续重试", it)
                    }
                }.getOrDefault(false)
            val r = min(radius, b.height() / 2f)
            if (!drawn) {
                rect.set(b)
                paint.shader = null
                // 0xB8 = 184/255，昼/夜同透明度；取不到壁纸色时用 surfaceContainer 的角色色，
                // 与设置面板、气泡同一套源色，不再各写各的中性灰。
                paint.color = tint(Palette.roles(night).surfaceContainer, 0xB8)
                canvas.drawRoundRect(rect, r, r, paint)
            }
            pill(canvas, night)
        } finally {
            if (layer >= 0) canvas.restoreToCount(layer)
        }
    }

    /**
     * 底图重录的节流：真机 122Hz，玻璃板后面是整张消息列表，每帧重录一次相当于把列表画两遍。
     * 距上次重录不足 [REFRESH_EVERY_FRAMES] 帧就直接复用上一帧的 RenderNode —— 静止和慢滑几乎看不出差别，
     * 重录频率封顶约 60Hz，滚动帧预算立刻省一半。
     */
    private fun backdrop(canvas: Canvas, night: Boolean): Boolean {
        val b = bounds
        draws++
        if (recordValid && draws - lastRecordDraw < REFRESH_EVERY_FRAMES) {
            // 复用上一帧的底图：位置可能被动画挪过，只更新落点，不重录内容。
            node.setPosition(b.left - pad, b.top - pad, b.right + pad, b.bottom + pad)
            canvas.drawRenderNode(node)
            return true
        }
        busy = true
        try {
            val w = b.width() + 2 * pad
            val h = b.height() + 2 * pad
            val accent = Palette.roles(night).surfaceContainerLowest
            val blurRadius = glassBlurDp() * dp
            val blurKey = (blurRadius * 100f).toLong()
            val k = (w.toLong() shl 32) or ((h.toLong() and 0xFFFFL) shl 16) or
                ((blurKey and 0x7FFFL) shl 1) or (if (night) 1L else 0L)
            if (k != key || accent != keyAccent) {
                node.setRenderEffect(effect(w, h, night, accent, blurRadius))
                key = k; keyAccent = accent; recordValid = false
            }
            node.setPosition(b.left - pad, b.top - pad, b.right + pad, b.bottom + pad)
            val rc = node.beginRecording(w, h)
            try {
                rc.translate((pad - b.left).toFloat(), (pad - b.top).toFloat())
                behind(rc)
            } finally {
                node.endRecording()
            }
            canvas.drawRenderNode(node)
            recordValid = true
            lastRecordDraw = draws
            return true
        } finally {
            busy = false
        }
    }

    private fun effect(w: Int, h: Int, night: Boolean, accent: Int, blurRadius: Float): RenderEffect {
        lens.setFloatUniform("size", w.toFloat(), h.toFloat())
        lens.setFloatUniform("pad", pad.toFloat())
        lens.setFloatUniform("rad", radius)
        lens.setFloatUniform("bend", Miuix.GLASS_SAMPLE_DP * dp)
        lens.setFloatUniform("night", if (night) 1f else 0f)
        lens.setFloatUniform("accent", Color.red(accent) / 255f, Color.green(accent) / 255f, Color.blue(accent) / 255f)
        val refracted = RenderEffect.createRuntimeShaderEffect(lens, "content")
        val radius = blurRadius.coerceAtLeast(0.1f)
        val blur = RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP)
        return RenderEffect.createChainEffect(refracted, blur)
    }

    private val levelsScratch = ArrayList<Pair<ViewGroup, View>>(8)
    private val bandGlobal = RectF()
    private val bandMatrix = Matrix()
    private val siblingClip = RectF()
    private val overlapMatrix = Matrix()
    private val overlapRect = RectF()
    private val paintMatrix = Matrix()

    /** 按画家顺序（先远后近）把宿主底下的东西画到以宿主左上角为原点的画布上。 */
    private fun behind(rc: Canvas) {
        if (backdropOverride?.invoke(rc) == true) return
        recordBehind(rc, useTightBounds = true)
    }

    internal fun recordBehind(rc: Canvas, useTightBounds: Boolean = false) {
        // 一次录制就算一层「正在被画进底图」。闸必须开在这里，不能只开在 draw()：
        // HeaderPillsDrawable 是直接调 recordBehind 录共享底图的，那一刻 draw() 的深度还是 0，
        // 底图里遇到的每一颗玻璃都会拿到「最外层」身份，各自又把整页录一遍 —— 一页三颗胶囊
        // 就是三份整页底图叠在一起。录制期间遇到的玻璃一律降级纯色罩（见 drawInner）。
        BackdropRecorder.begin("Glass.recordBehind")
        try {
            recordBehindInner(rc, useTightBounds)
        } finally {
            BackdropRecorder.end()
        }
    }

    private fun recordBehindInner(rc: Canvas, useTightBounds: Boolean) {
        // 底色只可能从玻璃板正下方那一带透出来。圈出这一带的全局矩形，逐个兄弟视图裁到它里面再画：
        // 否则消息列表会被整张重画一遍（真机 122Hz 下这就是帧预算的大头）。
        bandGlobal.set(bounds)
        if (bandGlobal.isEmpty || !useTightBounds) bandGlobal.set(0f, 0f, host.width.toFloat(), host.height.toFloat())
        bandGlobal.inset(-margin, -margin)
        host.transformMatrixToGlobal(bandMatrix)
        bandMatrix.mapRect(bandGlobal)
        levelsScratch.clear()
        var child: View = host
        while (true) {
            val p = child.parent as? ViewGroup ?: break
            levelsScratch += p to child
            child = p
        }
        for (idx in levelsScratch.size - 1 downTo 0) {
            val (p, c) = levelsScratch[idx]
            p.background?.let { paint(rc, p, background = true) { bg -> it.draw(bg) } }
            val hostIndex = p.indexOfChild(c)
            val hostZ = c.z
            for (i in 0 until p.childCount) {
                if (i == hostIndex) continue
                val s = p.getChildAt(i)
                if (!isBehind(s, i, hostZ, hostIndex)) continue
                if (s.visibility != View.VISIBLE || s.javaClass.simpleName.contains("Blur") || !overlaps(s, useTightBounds)) continue
                paint(rc, s) { s.draw(it) }
            }
        }
    }

    private inline fun paint(rc: Canvas, v: View, background: Boolean = false, body: (Canvas) -> Unit) {
        val transform = paintMatrix
        transform.reset()
        v.transformMatrixToGlobal(transform)
        host.transformMatrixToLocal(transform)
        val save = rc.save()
        rc.concat(transform)
        rc.clipRect(0, 0, v.width, v.height)
        if (!bandGlobal.isEmpty) {
            siblingClip.set(bandGlobal)
            transform.mapRect(siblingClip)
            if (siblingClip.intersect(0f, 0f, v.width.toFloat(), v.height.toFloat())) rc.clipRect(siblingClip)
        }
        if (!background) rc.translate(-v.scrollX.toFloat(), -v.scrollY.toFloat())
        // 半透明的兄弟视图要先进离屏层，否则它的 alpha 会叠进玻璃自己的底图。
        val layer = if (v.alpha >= 1f) -1 else rc.saveLayer(
            0f, 0f, v.width.toFloat(), v.height.toFloat(),
            Paint(Paint.ANTI_ALIAS_FLAG).apply { alpha = (v.alpha * 255f).toInt() },
        )
        try { body(rc) } finally { if (layer >= 0) rc.restoreToCount(layer) }
        rc.restoreToCount(save)
    }

    /** 画家顺序在宿主之后：z 更低，或同一层里排在宿主前面。 */
    private fun isBehind(sibling: View, index: Int, hostZ: Float, hostIndex: Int): Boolean {
        if (hostIndex < 0) return false
        val z = sibling.z
        return z < hostZ || (z == hostZ && index < hostIndex)
    }

    /**
     * 采样余量：走 KernelBar 时多留一圈（它自己往外扩 40dp），普通玻璃 12dp 够用。
     * 算术见构造时的 [margin]，overlaps() 每个兄弟视图都要读它，不重算。
     */
    private val margin: Float = if (kernel != null) Miuix.BLUR_PAD_DP * dp else pad.toFloat()

    private fun overlaps(v: View, useTightBounds: Boolean = true): Boolean {
        if (v.width <= 0 || v.height <= 0) return false
        overlapMatrix.reset()
        v.transformMatrixToGlobal(overlapMatrix); host.transformMatrixToLocal(overlapMatrix)
        overlapRect.set(0f, 0f, v.width.toFloat(), v.height.toFloat())
        overlapMatrix.mapRect(overlapRect)
        val b = bounds
        // 和 recordBehind 圈的是同一带，余量必须一样，不然会画了裁掉 / 该画的没画。
        val l = (if (useTightBounds && !b.isEmpty) b.left else 0) - margin
        val t = (if (useTightBounds && !b.isEmpty) b.top else 0) - margin
        val r = (if (useTightBounds && !b.isEmpty) b.right else host.width) + margin
        val bot = (if (useTightBounds && !b.isEmpty) b.bottom else host.height) + margin
        return overlapRect.intersects(l, t, r, bot)
    }
    /**
     * dispatchDraw 钩子给主底栏合成内容的入口。它在 [Glass.draw] 的 begin/end **之外**跑，
     * 是 draw() 那道闸管不到的第二条录制路：合成图（KernelBar.prepare → behind → recordBehind）
     * 里嵌着一整份身后画面的复写，别人的底图录制正把这一层画进素材时再合成一次，
     * 身后内容就在同一帧里被画两遍——一层套一层就是鬼影（判据与内层玻璃降级纯色罩同一个：
     * 在录就别开第二条路）。[glassMayRecordBackdrop] 钉住的正是这句判断。
     */
    fun drawKernelContent(canvas: Canvas): Boolean {
        if (!glassMayRecordBackdrop(recordingAllowed = true, busy = BackdropRecorder.busy())) return false
        return runCatching {
            kernel?.drawContent(canvas, bounds) ?: false
        }.onFailure {
            if (lastFailureKey != Long.MAX_VALUE) {
                lastFailureKey = Long.MAX_VALUE
                log("KernelSU 内容合成失败，本帧保留 QQ 原生绘制；不是玻璃验收通过", it)
            }
        }.getOrDefault(false)
    }

    private fun setPress(p: Boolean): Boolean {
        if (p == pressed) return false
        pressed = p
        pressAnim.cancel()
        pressAnim.setFloatValues(press, if (p) 1f else 0f)
        if (ValueAnimator.areAnimatorsEnabled()) pressAnim.start() else { press = if (p) 1f else 0f; invalidateSelf() }
        return true
    }

    // 底栏的按压直接由 DOWN/UP/CANCEL 驱动；通用材质才读取 View pressed。
    override fun isStateful() = true

    override fun onStateChange(state: IntArray): Boolean {
        if (kernel != null) {
            kernel.sync()
            return true
        }
        return setPress(state.contains(android.R.attr.state_pressed))
    }

    /** 每帧 pre-draw 同步选中项；仅通用材质检查后代 pressed，底栏由真实触摸驱动。 */
    fun sync() {
        kernel?.let { it.sync(); return }
        if (selected?.invoke() !== target) invalidateSelf()
        setPress(host.isPressed || hasPressedDescendant(host))
    }

    fun kernelTouchDown(x: Float, y: Float = host.height / 2f) { kernel?.touchDown(x, y) }
    fun kernelTouchEnd(commit: Boolean = false) { kernel?.touchEnd(commit) }

    fun beginKernelDrag(x: Float): Boolean {
        val renderer = kernel ?: return false
        renderer.begin(x); return true
    }
    fun dragKernel(x: Float) { kernel?.drag(x) }
    fun endKernelDrag(commit: Boolean) { kernel?.end(commit) }

    private fun hasPressedDescendant(v: View): Boolean {
        if (v.isPressed) return true
        val g = v as? ViewGroup ?: return false
        for (i in 0 until g.childCount) if (hasPressedDescendant(g.getChildAt(i))) return true
        return false
    }

    private fun pill(canvas: Canvas, night: Boolean) {
        val t = selected?.invoke() ?: return
        host.getLocationInWindow(here)
        t.getLocationInWindow(there)
        val x = there[0] - here[0] + t.width / 2f
        if (t !== target) {
            // 从现在画着的位置弹过去；第一次直接落位
            val first = target == null
            val f = if (anim.isRunning) spring(anim.animatedFraction) else 1f
            fromX = if (first) x else fromX + (toX - fromX) * f
            target = t
            anim.cancel()
            if (!first && ValueAnimator.areAnimatorsEnabled()) anim.start()
        }
        toX = x
        val cx = fromX + (toX - fromX) * (if (anim.isRunning) spring(anim.animatedFraction) else 1f)
        val inset = Miuix.GAP_XS * dp
        // 圆贴着页签钮：直径取页签宽和栏高里小的那个，减一圈留白；窄页签不会溢到邻座
        val d = min(t.width.toFloat(), bounds.height().toFloat()) - 2 * inset
        // 光学高光保留透明度，色相跟随选中项容器。
        val accent = Palette.roles(night).primaryContainer
        val top = wash(Palette.glassTop(night), accent)
        val bottom = wash(Palette.glassBottom(night), accent)
        paint.color = -1
        paint.shader = LinearGradient(0f, bounds.top + inset, 0f, bounds.bottom - inset, top, bottom, Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, bounds.centerY().toFloat(), d / 2f, paint)
        paint.shader = null
    }

    /** 欠阻尼弹簧：冲过头一点再回来。 */
    private fun spring(t: Float): Float = (1.0 - exp(-6.0 * t) * cos(2 * PI * 0.9 * t)).toFloat()

    override fun setAlpha(alpha: Int) {
        val next = alpha.coerceIn(0, 255)
        if (drawableAlpha == next) return
        drawableAlpha = next
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        if (drawableColorFilter === colorFilter) return
        drawableColorFilter = colorFilter
        invalidateSelf()
    }

    override fun onBoundsChange(bounds: android.graphics.Rect) {
        super.onBoundsChange(bounds)
        key = 0L
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object {
        /** 输入是身后的原图（不模糊）。坐标是节点像素；胶囊 = 节点四周去掉 pad。 */
        const val LENS = """
uniform shader content;
uniform float2 size;
uniform float pad;
uniform float rad;
uniform float bend;
uniform float press;
uniform float night;
uniform float3 accent;
half4 main(float2 p) {
    float2 c = size * 0.5;
    float2 h = c - float2(pad, pad);
    float r = min(rad, min(h.x, h.y));
    float2 spine = float2(clamp(p.x, c.x - (h.x - r), c.x + (h.x - r)), clamp(p.y, c.y - (h.y - r), c.y + (h.y - r)));
    float2 v = p - spine;
    float d = length(v);
    if (d > r) { return half4(0.0); }
    float2 n = v / max(d, 0.001);
    float w = d / max(r, 0.001); // 全扭曲：折射量从中心 0 长到边缘满，整块都是透镜
    // 按压变形：中心取样往外挪（凹进去），边缘不动
    half4 col = content.eval(p - n * bend * w * w + n * (press * bend * 0.9) * (1.0 - w));
    half l = dot(col.rgb, half3(0.299, 0.587, 0.114));
    col.rgb = mix(half3(l), col.rgb, half(1.12));
    half3 tint = mix(mix(half3(1.0), half3(0.18, 0.21, 0.27), half(night)), half3(accent), half(0.22));
    col.rgb = mix(col.rgb, tint, mix(half(0.16), half(0.24), half(night))) + half3(0.015 * night);
    col.rgb += half3(press * mix(0.09, 0.05, night) * (1.0 - 0.55 * w)); // 按压高光：整面柔光，中心最亮
    col.a = 1.0;
    return col;
}
"""
    }
}

internal const val GLASS_BLUR = "glass_blur_dp"
internal fun glassBlurDp(): Float = (store()?.getInt(GLASS_BLUR, Miuix.GLASS_BLUR_DEFAULT_DP.toInt())
    ?: Miuix.GLASS_BLUR_DEFAULT_DP.toInt()).coerceIn(0, Miuix.GLASS_BLUR_MAX_DP.toInt()).toFloat()

/** 圆角上限为 [max] 的胶囊轮廓（不传就是全圆），配合 clipToOutline 用。 */
fun capsule(max: Float = Float.MAX_VALUE) = object : ViewOutlineProvider() {
    override fun getOutline(view: View, o: Outline) = o.setRoundRect(0, 0, view.width, view.height, min(max, view.height / 2f))
}

private val isNight by lazy { runCatching { cls("com.tencent.mobileqq.utils.QQTheme").getMethod("isNowThemeIsNight") }.getOrNull() }

/** 把 Monet 强调色按 0.22 混进 [c]，保留 [c] 自己的透明度；accent 为 null（Monet 关着）就原样返回。 */
internal fun wash(c: Int, accent: Int?): Int {
    if (accent == null) return c
    fun channel(color: Int, shift: Int) = (color ushr shift) and 0xFF // Color.red 是 jar 桩，单测 Stub!
    fun mix(a: Int, b: Int) = (a + ((b - a) * 0.22f).toInt()).coerceIn(0, 255)
    fun rgb(x: Int, y: Int) = (mix(channel(x, 16), channel(y, 16)) shl 16) or (mix(channel(x, 8), channel(y, 8)) shl 8) or mix(channel(x, 0), channel(y, 0))
    return (c and 0xFF000000.toInt()) or rgb(c, accent)
}

/** QQ 自己的夜间模式；拿不到就看系统。 */
fun night(): Boolean = runCatching { isNight?.invoke(null) as? Boolean }.getOrNull() ?: (Resources.getSystem().configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES)
