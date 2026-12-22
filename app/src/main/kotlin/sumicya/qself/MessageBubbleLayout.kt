// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.LinearLayout
import android.widget.TextView
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.roundToInt

/** 消息气泡的表面、内层清理与行约束几何；运行组状态与钩子仍由 MessageRun 单点持有。 */
internal fun bubbleCornerDp(): Float =
    (store()?.getInt(BUBBLE_CORNER, Miuix.CARD_DP.toInt()) ?: Miuix.CARD_DP.toInt()).coerceIn(0, 32).toFloat()
internal fun bubblePaddingDp(): Float = (store()?.getInt(BUBBLE_PADDING, Miuix.BUBBLE_PAD_DP.toInt()) ?: Miuix.BUBBLE_PAD_DP.toInt()).coerceIn(0, 16).toFloat()

internal data class BubbleCornerRadii(val topLeft: Int, val topRight: Int, val bottomRight: Int, val bottomLeft: Int)

/** 全部消息保持四角全圆角（默认 17dp，可通过滑条自定义），不切直角、不强限圆角半径，与头像圆角解耦。 */
internal fun nagramBubbleRadii(
    self: Boolean,
    continued: Boolean,
    continues: Boolean,
    density: Float,
    heightPx: Int = 0,
    cornerDp: Float = bubbleCornerDp(),
): BubbleCornerRadii {
    if (density <= 0f) return BubbleCornerRadii(0, 0, 0, 0)
    val outer = (cornerDp.coerceAtLeast(0f) * density).roundToInt()
    return BubbleCornerRadii(
        topLeft = outer,
        topRight = outer,
        bottomRight = outer,
        bottomLeft = outer,
    )
}

internal data class NagramRowMargins(
    val avatarWidth: Int,
    val avatarMarginStart: Int,
    val avatarMarginEnd: Int,
    val contentMarginStart: Int,
    val contentMarginEnd: Int,
    val topGap: Int = 0,
)

/** 他人消息居左（头像适度右移 8dp，正文与头像留 6dp 防侵入）；自己消息居右保持原侧布局，上下紧凑间距。 */
internal fun nagramRowMargins(self: Boolean, density: Float, continued: Boolean = false): NagramRowMargins =
    if (self) {
        NagramRowMargins(
            avatarWidth = (Miuix.AVATAR_DP * density).roundToInt(),
            avatarMarginStart = 0,
            avatarMarginEnd = (Miuix.GAP_S * density).roundToInt(),
            contentMarginStart = (Miuix.GAP_M * density).roundToInt(),
            contentMarginEnd = (Miuix.MSG_EDGE_DP * density).roundToInt(),
            topGap = runTopGap(continued, density),
        )
    } else {
        NagramRowMargins(
            avatarWidth = (Miuix.AVATAR_DP * density).roundToInt(),
            avatarMarginStart = (Miuix.GAP_S * density).roundToInt(),
            avatarMarginEnd = 0,
            contentMarginStart = (Miuix.MSG_EDGE_DP * density).roundToInt(),
            contentMarginEnd = (Miuix.GAP_M * density).roundToInt(),
            topGap = runTopGap(continued, density),
        )
    }

/** 气泡内底部的时间文字；只存文本，方向与颜色由气泡自己决定。 */
internal data class BubbleStamp(val text: String)

/** 键是气泡表面（`BubbleSurface` 的 host），值是该条消息要画的时间。 */
internal val bubbleStamps = WeakHashMap<View, BubbleStamp>()

/** 时间文字写进气泡后，底部要让出这一行；只在真正的气泡表面上改内边距。 */
internal fun refreshBubbleStampPadding(v: View) {
    if (v.background !is NagramBubbleDrawable) return
    val dp = v.dp
    val pad = bubblePaddingPlan(dp, bubblePaddingDp()).edgePx
    val space = if (bubbleStamps[v]?.text?.isNotEmpty() == true) {
        (Miuix.STAMP_H_DP * dp + Miuix.GAP_HAIR * dp).roundToInt()
    } else 0
    if (v.paddingLeft != pad || v.paddingTop != pad || v.paddingRight != pad || v.paddingBottom != pad + space) {
        v.setPadding(pad, pad, pad, pad + space)
    }
    v.invalidate()
}

internal class NagramBubbleDrawable(
    private var fill: Int,
    private var self: Boolean,
    private var continued: Boolean,
    private var continues: Boolean,
    private var dp: Float,
    private val sp: Float,
    private val stamp: () -> BubbleStamp?,
) : Drawable() {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = fill }
    private val stampPaint = TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var cachedCornerDp = Float.NaN
    fun update(nextFill: Int, nextSelf: Boolean, nextContinued: Boolean, nextContinues: Boolean, nextDp: Float): Boolean {
        val corner = bubbleCornerDp()
        if (fill == nextFill && self == nextSelf && continued == nextContinued && continues == nextContinues &&
            dp == nextDp && cachedCornerDp == corner) return false
        fill = nextFill; self = nextSelf; continued = nextContinued; continues = nextContinues; dp = nextDp
        cachedCornerDp = corner
        paint.color = nextFill
        invalidateSelf()
        return true
    }
    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        rect.set(b)
        val radii = nagramBubbleRadii(self, continued, continues, dp, b.height())
        val r = radii.topLeft.toFloat().coerceAtMost(minOf(b.width(), b.height()) / 2f)
        canvas.drawRoundRect(rect, r, r, paint)
        val text = stamp()?.text ?: return
        if (text.isEmpty()) return
        val inset = (bubblePaddingDp() * dp).coerceAtLeast(Miuix.GAP_XS * dp)
        stampPaint.textSize = Miuix.TEXT_XXS * sp
        stampPaint.color = tint(Palette.roles().onSurfaceVariant, 0xCC)
        val tw = stampPaint.measureText(text)
        val fm = stampPaint.fontMetrics
        val x = if (self) b.right - inset - tw else b.left + inset
        val y = b.bottom - inset - fm.descent
        canvas.drawText(text, x, y, stampPaint)
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Drawable opacity") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

private class InnerClearState(view: View) {
    val ref = WeakReference(view)
    val bg = view.background
    val pad = intArrayOf(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom)
    val minW = view.minimumWidth
    val minH = view.minimumHeight
    val margins = (view.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
        intArrayOf(it.leftMargin, it.topMargin, it.rightMargin, it.bottomMargin, it.marginStart, it.marginEnd)
    }
    val textIncludePad = (view as? android.widget.TextView)?.includeFontPadding
    val fasterIncludePad = BubbleSurface.getFasterIncludePad(view)
}

private fun collectBubbleInners(root: View, quote: View?, extras: List<View>): List<View> {
    val out = ArrayList<View>()
    fun walk(v: View) {
        if (v === quote) return
        if (v !== root) out.add(v)
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) v.getChildAt(i)?.let(::walk)
        }
    }
    walk(root)
    for (e in extras) if (e !== root && e !== quote && out.none { it === e }) out.add(e)
    return out
}

internal class BubbleSurface(
    surface: View,
    innerClears: List<View> = emptyList(),
    quote: View? = null,
    private val compactPadding: Boolean = false,
    private val fasterWrappers: List<Any> = emptyList(),
    clipTarget: View? = null,
) {
    private val surface = WeakReference(surface)
    private val clipView = WeakReference(clipTarget ?: surface)
    private val innerClears = java.util.concurrent.CopyOnWriteArrayList(
        collectBubbleInners(surface, quote, innerClears).map(::InnerClearState)
    )
    private val quote = WeakReference(quote)
    private val savedBg = surface.background
    private val savedSurfacePadding = intArrayOf(surface.paddingLeft, surface.paddingTop, surface.paddingRight, surface.paddingBottom)
    private val savedSurfaceMin = intArrayOf(surface.minimumWidth, surface.minimumHeight)
    private val savedSurfaceIncludePad = (surface as? android.widget.TextView)?.includeFontPadding
    private val savedSurfaceFasterPad = getFasterIncludePad(surface)
    private val savedClipToOutline = (clipTarget ?: surface).clipToOutline
    private val savedOutlineProvider = (clipTarget ?: surface).outlineProvider
    private var lastSelf = false
    private var lastContinued = false
    private var lastContinues = false
    private val bubbleOutline = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            val w = view.width.coerceAtLeast(1)
            val h = view.height.coerceAtLeast(1)
            val r = nagramBubbleRadii(lastSelf, lastContinued, lastContinues, view.dp).topLeft.toFloat()
                .coerceAtMost(minOf(w, h) / 2f)
            outline.setRoundRect(0, 0, w, h, r)
        }
    }
    private val savedQuoteBg = quote?.background
    private val savedQuotePadding = quote?.let { intArrayOf(it.paddingLeft, it.paddingTop, it.paddingRight, it.paddingBottom) }
    private val savedQuoteMargins = (quote?.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
        intArrayOf(it.leftMargin, it.topMargin, it.rightMargin, it.bottomMargin, it.marginStart, it.marginEnd)
    }
    private val hiddenQuoteBars = WeakHashMap<View, Int>() // 弱键：视图回收后条目自己消失
    private val savedQuoteMsgMargins = WeakHashMap<View, IntArray>()
    // Ark 卡片画到底板外面的像素数：记下来好在关闭或复用时还原右侧内边距。
    private var arkOverflowPx = 0
    private var active = false
    private var drawable: NagramBubbleDrawable? = null
    private var lastChildCount = -1
    fun apply(self: Boolean, continued: Boolean, continues: Boolean, enabled: Boolean) {
        val v = surface.get() ?: return
        if (!enabled) { restore(); return }
        if (active) restoreInnerState()
        active = true
        lastSelf = self; lastContinued = continued; lastContinues = continues
        (clipView.get() ?: v).let { c ->
            if (c.outlineProvider !== bubbleOutline) c.outlineProvider = bubbleOutline
            if (!c.clipToOutline) c.clipToOutline = true
            c.invalidateOutline()
        }
        val dp = v.dp
        val roles = Palette.roles()
        // QQ 原生消息内容保持原样，浅色容器避免用饱和强调色直接垫在正文下。
        val fill = if (self) roles.primaryContainer else roles.surfaceContainerHigh
        val pad = bubblePaddingPlan(dp, bubblePaddingDp()).edgePx
        val stampSpace = if (bubbleStamps[v]?.text?.isNotEmpty() == true) {
            (Miuix.STAMP_H_DP * dp + Miuix.GAP_HAIR * dp).roundToInt()
        } else 0
        val curDrawable = drawable
        if (curDrawable == null) {
            val created = NagramBubbleDrawable(fill, self, continued, continues, dp, v.resources.displayMetrics.scaledDensity) { bubbleStamps[v] }
            drawable = created
            v.background = created
        } else {
            curDrawable.update(fill, self, continued, continues, dp)
            if (v.background !== curDrawable) v.background = curDrawable
        }
        if (v.paddingLeft != pad || v.paddingTop != pad || v.paddingRight != pad || v.paddingBottom != pad + stampSpace) {
            v.setPadding(pad, pad, pad, pad + stampSpace)
        }
        if (v.minimumWidth != 0) v.minimumWidth = 0
        if (v.minimumHeight != 0) v.minimumHeight = 0
        // Ark 卡片按自己排版后的宽度整块绘制，真机上右侧成排按钮会画到底板外面（截图逐像素量到 19px）。
        // 裁掉会把按钮右边缘切掉，比现状更难看；正确做法是让底板长到卡片那么宽，见 [fitArkOverflow]。
        if (v is ViewGroup && isArkCard(v)) v.post { fitArkOverflow(v, pad, pad + stampSpace) }
        if (v is android.widget.TextView && v.includeFontPadding) v.includeFontPadding = false
        setFasterIncludePad(v, false)
        val qView = quote.get()
        val curChildCount = (v as? ViewGroup)?.childCount ?: 0
        if (curChildCount != lastChildCount) {
            lastChildCount = curChildCount
            // 动态加入的子视图（如链接卡片、富文本区）也一并纳入内层清零列表，确保外层 5dp 内边距不被内层叠加。
            for (dyn in collectBubbleInners(v, qView, emptyList())) {
                if (innerClears.none { it.ref.get() === dyn }) innerClears.add(InnerClearState(dyn))
            }
        }
        for (w in fasterWrappers) {
            setWrapperPadding(w, 0, 0, 0, 0)
            setWrapperMinSize(w, 0, 0)
        }
        for (state in innerClears) {
            state.ref.get()?.let { inner ->
                if (inner.background != null) inner.background = null
                if (inner.paddingLeft != 0 || inner.paddingTop != 0 || inner.paddingRight != 0 || inner.paddingBottom != 0) {
                    inner.setPadding(0, 0, 0, 0)
                }
                if (inner.minimumWidth != 0) inner.minimumWidth = 0
                if (inner.minimumHeight != 0) inner.minimumHeight = 0
                if (inner is android.widget.TextView && inner.includeFontPadding) inner.includeFontPadding = false
                setFasterIncludePad(inner, false)
            }
        }
        // 被回复消息（0x7f0a5c31 ReplyTextRelativeLayout）去掉独立外框与左竖条，与外层气泡共用统一的 5dp 内边距。
        qView?.let { q ->
            if (q.background != null) q.background = null
            if (q.paddingLeft != 0 || q.paddingTop != 0 || q.paddingRight != 0 || q.paddingBottom != 0) {
                q.setPadding(0, 0, 0, 0)
            }
            val gap4 = (Miuix.GAP_XS * dp).roundToInt()
            (q.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                if (lp.leftMargin != 0 || lp.topMargin != 0 || lp.rightMargin != 0 || lp.bottomMargin != gap4 ||
                    lp.marginStart != 0 || lp.marginEnd != 0) {
                    lp.leftMargin = 0; lp.topMargin = 0; lp.rightMargin = 0; lp.bottomMargin = gap4
                    lp.marginStart = 0; lp.marginEnd = 0
                    q.layoutParams = lp
                }
            }
            restoreQuoteState()
            fun cleanQuoteTree(node: View) {
                if (node is android.widget.TextView && node.includeFontPadding) node.includeFontPadding = false
                setFasterIncludePad(node, false)
                if (node.id == 0x7f0a5c11 && (node.paddingLeft != 0 || node.paddingTop != 0 || node.paddingRight != 0 || node.paddingBottom != 0)) {
                    node.setPadding(0, 0, 0, 0)
                }
                if (node.id == 0x7f0a126a || node.id == 0x7f0a1395 || node.id == 0x7f0a480f || node.javaClass == View::class.java) {
                    hiddenQuoteBars.putIfAbsent(node, node.visibility)
                    if (node.visibility != View.GONE) node.visibility = View.GONE
                    return
                }
                if (node.id == 0x7f0a64bc) {
                    if (node.paddingLeft != 0 || node.paddingTop != 0 || node.paddingRight != 0 || node.paddingBottom != 0) {
                        node.setPadding(0, 0, 0, 0)
                    }
                    (node.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                        if (!savedQuoteMsgMargins.containsKey(node)) {
                            savedQuoteMsgMargins[node] = intArrayOf(lp.leftMargin, lp.topMargin, lp.rightMargin, lp.bottomMargin)
                        }
                        val gap2 = (Miuix.GAP_HAIR * dp).roundToInt()
                        if (lp.leftMargin != 0 || lp.rightMargin != 0 || lp.topMargin != gap2) {
                            lp.leftMargin = 0; lp.rightMargin = 0; lp.marginStart = 0; lp.marginEnd = 0
                            lp.topMargin = gap2
                            node.layoutParams = lp
                        }
                    }
                }
                if (node is ViewGroup) {
                    for (i in 0 until node.childCount) node.getChildAt(i)?.let(::cleanQuoteTree)
                }
            }
            cleanQuoteTree(q)
        }
    }
    /** 复用同一行时先把上一条消息对引用树做的隐藏与边距还回去，否则隐藏条会粘在下一条消息上。 */
    private fun restoreQuoteState() {
        for ((view, vis) in hiddenQuoteBars) view.visibility = vis
        hiddenQuoteBars.clear()
        for ((view, m) in savedQuoteMsgMargins) {
            (view.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                lp.leftMargin = m[0]; lp.topMargin = m[1]; lp.rightMargin = m[2]; lp.bottomMargin = m[3]
                view.layoutParams = lp
            }
        }
        savedQuoteMsgMargins.clear()
    }

    /** 把内层视图与引用树恢复到 QQ 的原始状态；复用同一行时先还原，再按当前消息重新清理。 */
    private fun restoreInnerState() {
        for (state in innerClears) {
            state.ref.get()?.let { inner ->
                inner.background = state.bg
                inner.setPadding(state.pad[0], state.pad[1], state.pad[2], state.pad[3])
                inner.minimumWidth = state.minW
                inner.minimumHeight = state.minH
                if (inner is android.widget.TextView && state.textIncludePad != null) inner.includeFontPadding = state.textIncludePad
                state.fasterIncludePad?.let { pad -> setFasterIncludePad(inner, pad) }
                state.margins?.let { m ->
                    (inner.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                        lp.leftMargin = m[0]; lp.topMargin = m[1]; lp.rightMargin = m[2]; lp.bottomMargin = m[3]
                        lp.marginStart = m[4]; lp.marginEnd = m[5]
                        inner.layoutParams = lp
                    }
                }
            }
        }
        quote.get()?.let { q ->
            q.background = savedQuoteBg
            savedQuotePadding?.let { q.setPadding(it[0], it[1], it[2], it[3]) }
            (q.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                savedQuoteMargins?.let {
                    lp.leftMargin = it[0]; lp.topMargin = it[1]; lp.rightMargin = it[2]; lp.bottomMargin = it[3]
                    lp.marginStart = it[4]; lp.marginEnd = it[5]
                    q.layoutParams = lp
                }
            }
        }
        restoreQuoteState()
    }

    fun restore() {
        if (!active) return
        active = false
        lastChildCount = -1
        surface.get()?.let {
            it.background = savedBg
            it.setPadding(savedSurfacePadding[0], savedSurfacePadding[1], savedSurfacePadding[2], savedSurfacePadding[3])
            it.minimumWidth = savedSurfaceMin[0]
            it.minimumHeight = savedSurfaceMin[1]
            (it as? ViewGroup)?.let { group -> restoreArkOverflow(group) }
            if (it is android.widget.TextView && savedSurfaceIncludePad != null) it.includeFontPadding = savedSurfaceIncludePad
            savedSurfaceFasterPad?.let { pad -> setFasterIncludePad(it, pad) }
        }
        clipView.get()?.let {
            it.outlineProvider = savedOutlineProvider
            it.clipToOutline = savedClipToOutline
        }
        restoreInnerState()
    }

    /**
     * 把底板补到 Ark 卡片实际画到的宽度。
     *
     * 真机截图逐像素量过：底板 x=105..1078、卡片蓝框 x=107..1097，左侧对齐，右侧多出 19px ——
     * 卡片按自己排版后的宽度画，画到了底板外面。裁掉会把按钮右边切掉，所以改成给气泡加右侧内边距
     * （气泡是 `WRAP_CONTENT`，加右内边距等于把底板加宽）。补完再量一次：还在溢出说明卡片按固定宽度
     * 画、加宽不解决问题，那就退回原值，不折腾也不留隐患；两种情况都写一行日志，下次导出能核对。
     */
    private fun fitArkOverflow(v: ViewGroup, pad: Int, bottom: Int = pad) {
        if (!active || arkOverflowPx != 0) return
        val over = arkOverflow(v)
        if (over <= 0 || over > (Miuix.ARK_OVERFLOW_MAX_DP * v.dp).toInt()) return
        arkOverflowPx = over
        v.setPadding(pad, pad, pad + over, bottom)
        v.post {
            if (!active) return@post
            if (arkOverflow(v) > 0) {
                arkOverflowPx = 0
                v.setPadding(pad, pad, pad, bottom)
                recordQselfEvent("Ark 底板补齐无效，已退回（溢 ${over}px）")
            } else {
                recordQselfEvent("Ark 底板已按卡片宽度补齐 ${over}px")
            }
        }
    }

    private fun restoreArkOverflow(v: ViewGroup) {
        arkOverflowPx = 0
    }

    /** 子树里画到最右边的像素减去气泡自身宽度；量不到（还没布局）就是 0。 */
    private fun arkOverflow(root: ViewGroup): Int {
        val w = root.width
        if (w <= 0) return 0
        var maxRight = 0
        fun walk(g: ViewGroup, base: Int, depth: Int) {
            if (depth > 6) return
            for (i in 0 until g.childCount) {
                val c = g.getChildAt(i)
                if (c.visibility == View.GONE) continue
                val left = base + c.left
                if (left + c.width > maxRight) maxRight = left + c.width
                if (c is ViewGroup) walk(c, left, depth + 1)
            }
        }
        walk(root, 0, 0)
        return maxRight - w
    }

    companion object {
        private var fasterCls: Class<*>? = null
        private var fasterPadField: java.lang.reflect.Field? = null
        private var fasterPadSetter: java.lang.reflect.Method? = null
        private var wrapperPadSetter: java.lang.reflect.Method? = null
        private var wrapperMinHSetter: java.lang.reflect.Method? = null
        private var wrapperMinWSetter: java.lang.reflect.Method? = null
        fun initFasterTextView(
            cls: Class<*>,
            field: java.lang.reflect.Field,
            setter: java.lang.reflect.Method,
            wrapperSetter: java.lang.reflect.Method? = null,
            minHSetter: java.lang.reflect.Method? = null,
            minWSetter: java.lang.reflect.Method? = null,
        ) {
            fasterCls = cls
            fasterPadField = field.apply { isAccessible = true }
            fasterPadSetter = setter.apply { isAccessible = true }
            wrapperPadSetter = wrapperSetter?.apply { isAccessible = true }
            wrapperMinHSetter = minHSetter?.apply { isAccessible = true }
            wrapperMinWSetter = minWSetter?.apply { isAccessible = true }
        }
        fun setWrapperPadding(wrapper: Any?, l: Int, t: Int, r: Int, b: Int) {
            if (wrapper == null) return
            runCatching { wrapperPadSetter?.invoke(wrapper, l, t, r, b) }
        }
        fun setWrapperMinSize(wrapper: Any?, minW: Int, minH: Int) {
            if (wrapper == null) return
            runCatching {
                wrapperMinHSetter?.invoke(wrapper, minH)
                wrapperMinWSetter?.invoke(wrapper, minW)
            }
        }
        fun getFasterIncludePad(view: View?): Boolean? {
            val c = fasterCls ?: return null
            if (view == null || !c.isInstance(view)) return null
            return runCatching { fasterPadField?.getBoolean(view) }.getOrNull()
        }
        fun setFasterIncludePad(view: View?, include: Boolean) {
            val c = fasterCls ?: return
            if (view == null || !c.isInstance(view)) return
            runCatching {
                if (fasterPadField?.getBoolean(view) != include) {
                    fasterPadSetter?.invoke(view, include)
                }
            }
        }
    }
}

internal class ConstraintFields(params: Class<*>) {
    val topToTop = params.getDeclaredField("topToTop").apply { isAccessible = true }
    val topToBottom = params.getDeclaredField("topToBottom").apply { isAccessible = true }
    val bottomToBottom = params.getDeclaredField("bottomToBottom").apply { isAccessible = true }
    val startToStart = params.getDeclaredField("startToStart").apply { isAccessible = true }
    val startToEnd = params.getDeclaredField("startToEnd").apply { isAccessible = true }
    val endToStart = params.getDeclaredField("endToStart").apply { isAccessible = true }
    val endToEnd = params.getDeclaredField("endToEnd").apply { isAccessible = true }
    val leftToLeft = params.getDeclaredField("leftToLeft").apply { isAccessible = true }
    val leftToRight = params.getDeclaredField("leftToRight").apply { isAccessible = true }
    val rightToLeft = params.getDeclaredField("rightToLeft").apply { isAccessible = true }
    val rightToRight = params.getDeclaredField("rightToRight").apply { isAccessible = true }
    val horizontalBias = params.getDeclaredField("horizontalBias").apply { isAccessible = true }
    val validate = params.getDeclaredMethod("validate").apply { isAccessible = true }
}

private class SavedConstraint(view: View?, private val f: ConstraintFields) {
    val ref = WeakReference(view)
    val lp = view?.layoutParams as? ViewGroup.MarginLayoutParams
    val width = lp?.width ?: 0
    val height = lp?.height ?: 0
    val leftMargin = lp?.leftMargin ?: 0
    val rightMargin = lp?.rightMargin ?: 0
    val topMargin = lp?.topMargin ?: 0
    val bottomMargin = lp?.bottomMargin ?: 0
    val marginStart = lp?.marginStart ?: 0
    val marginEnd = lp?.marginEnd ?: 0
    val topToTop = getInt(f.topToTop)
    val topToBottom = getInt(f.topToBottom)
    val bottomToBottom = getInt(f.bottomToBottom)
    val startToStart = getInt(f.startToStart)
    val startToEnd = getInt(f.startToEnd)
    val endToStart = getInt(f.endToStart)
    val endToEnd = getInt(f.endToEnd)
    val leftToLeft = getInt(f.leftToLeft)
    val leftToRight = getInt(f.leftToRight)
    val rightToLeft = getInt(f.rightToLeft)
    val rightToRight = getInt(f.rightToRight)
    val horizontalBias = runCatching { lp?.let { f.horizontalBias.getFloat(it) } }.getOrNull()
    private fun getInt(field: java.lang.reflect.Field): Int? = runCatching { lp?.let { field.getInt(it) } }.getOrNull()
    fun restoreFieldsOnly(): Boolean {
        val v = ref.get() ?: return false
        val p = lp ?: return false
        if (v.layoutParams !== p) return false
        p.width = width; p.height = height
        p.leftMargin = leftMargin; p.rightMargin = rightMargin
        p.topMargin = topMargin; p.bottomMargin = bottomMargin
        p.marginStart = marginStart; p.marginEnd = marginEnd
        runCatching {
            topToTop?.let { f.topToTop.setInt(p, it) }
            topToBottom?.let { f.topToBottom.setInt(p, it) }
            bottomToBottom?.let { f.bottomToBottom.setInt(p, it) }
            startToStart?.let { f.startToStart.setInt(p, it) }
            startToEnd?.let { f.startToEnd.setInt(p, it) }
            endToStart?.let { f.endToStart.setInt(p, it) }
            endToEnd?.let { f.endToEnd.setInt(p, it) }
            leftToLeft?.let { f.leftToLeft.setInt(p, it) }
            leftToRight?.let { f.leftToRight.setInt(p, it) }
            rightToLeft?.let { f.rightToLeft.setInt(p, it) }
            rightToRight?.let { f.rightToRight.setInt(p, it) }
            horizontalBias?.let { f.horizontalBias.setFloat(p, it) }
            f.validate.invoke(p)
        }
        return true
    }
    fun restore() {
        val v = ref.get() ?: return
        val p = lp ?: return
        if (restoreFieldsOnly()) v.layoutParams = p
    }
}

private const val ID_MULTI_SELECT = 0x7f0a3afd

internal class RowGeometry(
    root: View,
    avatarSlot: View?,
    contentSlot: View?,
    nickSlot: View?,
    tailSlot: View?,
    headSlot: View?,
    private val f: ConstraintFields,
    private val hasBubbleSurface: Boolean = false,
) {
    private val root = WeakReference(root)
    private val origRootPadding = intArrayOf(root.paddingLeft, root.paddingTop, root.paddingRight, root.paddingBottom)
    private val origAvatarPadding = avatarSlot?.let { intArrayOf(it.paddingLeft, it.paddingTop, it.paddingRight, it.paddingBottom) }
    private val origContentPadding = contentSlot?.let { intArrayOf(it.paddingLeft, it.paddingTop, it.paddingRight, it.paddingBottom) }
    private val origNickPadding = nickSlot?.let { intArrayOf(it.paddingLeft, it.paddingTop, it.paddingRight, it.paddingBottom) }
    private val avatar = SavedConstraint(avatarSlot, f)
    private val content = SavedConstraint(contentSlot, f)
    private val nick = SavedConstraint(nickSlot, f)
    private val tail = SavedConstraint(tailSlot, f)
    private val head = SavedConstraint(headSlot, f)
    private val origContentGravity = (contentSlot as? LinearLayout)?.gravity
    private val savedChildPaddings = WeakHashMap<View, IntArray>()
    private val savedChildMargins = WeakHashMap<View, IntArray>()
    private val savedNickGravities = WeakHashMap<LinearLayout, Int>()
    private val savedFrameGravities = WeakHashMap<View, Int>()
    private var applied = false
    private var lastAppliedKey = Long.MIN_VALUE
    private fun clearPadIfNonZero(v: View?) {
        if (v != null && (v.paddingLeft != 0 || v.paddingTop != 0 || v.paddingRight != 0 || v.paddingBottom != 0)) {
            v.setPadding(0, 0, 0, 0)
        }
    }
    private fun zeroHorizontalInsets(v: View?) {
        if (v == null) return
        if (!savedChildPaddings.containsKey(v)) {
            savedChildPaddings[v] = intArrayOf(v.paddingLeft, v.paddingTop, v.paddingRight, v.paddingBottom)
        }
        if (v.paddingLeft != 0 || v.paddingRight != 0) {
            v.setPadding(0, v.paddingTop, 0, v.paddingBottom)
        }
        (v.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
            if (!savedChildMargins.containsKey(v)) {
                savedChildMargins[v] = intArrayOf(lp.leftMargin, lp.topMargin, lp.rightMargin, lp.bottomMargin, lp.marginStart, lp.marginEnd)
            }
            if (lp.leftMargin != 0 || lp.rightMargin != 0 || lp.marginStart != 0 || lp.marginEnd != 0) {
                lp.leftMargin = 0; lp.rightMargin = 0; lp.marginStart = 0; lp.marginEnd = 0
                v.layoutParams = lp
            }
        }
    }
    private fun alignNickAndContentChildren(nv: View?, cv: View?, self: Boolean) {
        val targetHoriz = if (self) Gravity.END else Gravity.START
        (nv as? ViewGroup)?.let { ng ->
            for (i in 0 until ng.childCount) {
                val child = ng.getChildAt(i) ?: continue
                zeroHorizontalInsets(child)
                (child.layoutParams as? android.widget.FrameLayout.LayoutParams)?.let { flp ->
                    if (!savedFrameGravities.containsKey(child)) savedFrameGravities[child] = flp.gravity
                    val g = targetHoriz or Gravity.CENTER_VERTICAL
                    if (flp.gravity != g) { flp.gravity = g; child.layoutParams = flp }
                }
                if (child is LinearLayout) {
                    if (!savedNickGravities.containsKey(child)) savedNickGravities[child] = child.gravity
                    val g = targetHoriz or Gravity.CENTER_VERTICAL
                    if (child.gravity != g) child.gravity = g
                    if (child.childCount > 0) zeroHorizontalInsets(child.getChildAt(0))
                }
            }
        }
        if (!hasBubbleSurface) {
            // 原生非文本组件（图片、视频、卡片、表情包）内层自带 9-patch 补偿边距，清零使其与自绘气泡严丝合缝对齐。
            (cv as? ViewGroup)?.let { cg ->
                for (i in 0 until cg.childCount) {
                    val compRoot = cg.getChildAt(i) ?: continue
                    zeroHorizontalInsets(compRoot)
                    if (compRoot is ViewGroup && compRoot.childCount > 0) {
                        zeroHorizontalInsets(compRoot.getChildAt(0))
                    }
                }
            }
        }
    }
    fun apply(self: Boolean, continued: Boolean, enabled: Boolean) {
        if (!enabled) { restore(); return }
        val row = root.get()
        val av = avatar.ref.get()
        val cv = content.ref.get()
        val nv = nick.ref.get()
        val dp = (av ?: cv ?: row)?.dp ?: return
        val nvVis = nv != null && nv.visibility == View.VISIBLE
        val hasMultiSelect = !self && (row as? ViewGroup)?.findViewById<View>(ID_MULTI_SELECT) != null
        val nvChildCount = (nv as? ViewGroup)?.childCount ?: 0
        val cvChildCount = (cv as? ViewGroup)?.childCount ?: 0
        val key = (if (self) 1L else 0L) or
            (if (continued) 2L else 0L) or
            (if (nvVis) 4L else 0L) or
            (if (hasMultiSelect) 8L else 0L) or
            ((nvChildCount and 0xFF).toLong() shl 4) or
            ((cvChildCount and 0xFF).toLong() shl 12) or
            (dp.toRawBits().toLong() shl 32)
        clearPadIfNonZero(row)
        clearPadIfNonZero(av)
        clearPadIfNonZero(cv)
        clearPadIfNonZero(nv)
        alignNickAndContentChildren(nv, cv, self)
        if (applied && lastAppliedKey == key) return
        applied = true
        lastAppliedKey = key
        val m = nagramRowMargins(self, dp, continued)
        if (self) {
            tail.restore()
            head.restore()
            if (av != null && avatar.lp != null && av.layoutParams === avatar.lp) {
                avatar.restoreFieldsOnly()
                val p = avatar.lp
                p.leftMargin = 0
                p.marginStart = 0
                p.rightMargin = m.avatarMarginEnd
                p.marginEnd = m.avatarMarginEnd
                p.topMargin = m.topGap
                p.bottomMargin = 0
                av.layoutParams = p
            }
            if (nv != null && nick.lp != null && nv.layoutParams === nick.lp) {
                nick.restoreFieldsOnly()
                val p = nick.lp
                p.leftMargin = m.contentMarginStart
                p.marginStart = m.contentMarginStart
                p.rightMargin = m.contentMarginEnd
                p.marginEnd = m.contentMarginEnd
                p.topMargin = m.topGap
                p.bottomMargin = 0
                nv.layoutParams = p
            }
            if (cv != null && content.lp != null && cv.layoutParams === content.lp) {
                content.restoreFieldsOnly()
                val p = content.lp
                p.leftMargin = m.contentMarginStart
                p.marginStart = m.contentMarginStart
                p.rightMargin = m.contentMarginEnd
                p.marginEnd = m.contentMarginEnd
                p.topMargin = if (!continued && nvVis) (Miuix.MSG_TOP_MIN_DP * dp).roundToInt() else m.topGap
                p.bottomMargin = 0
                if (cv is LinearLayout) cv.gravity = Gravity.END or Gravity.TOP
                cv.layoutParams = p
            }
            return
        }
        val avId = av?.id?.takeIf { it != View.NO_ID } ?: 0x7f0a3aea
        val cvId = cv?.id?.takeIf { it != View.NO_ID } ?: 0x7f0a11b9
        if (av != null && avatar.lp != null && av.layoutParams === avatar.lp) {
            val p = avatar.lp
            p.width = avatar.width
            p.height = avatar.height
            p.leftMargin = m.avatarMarginStart
            p.marginStart = m.avatarMarginStart
            p.rightMargin = m.avatarMarginEnd
            p.marginEnd = m.avatarMarginEnd
            p.topMargin = m.topGap
            p.bottomMargin = 0
            runCatching {
                f.startToEnd.setInt(p, if (hasMultiSelect) ID_MULTI_SELECT else -1)
                f.startToStart.setInt(p, if (hasMultiSelect) -1 else 0)
                f.leftToLeft.setInt(p, if (hasMultiSelect) -1 else 0)
                f.leftToRight.setInt(p, -1)
                f.endToEnd.setInt(p, -1)
                f.endToStart.setInt(p, -1)
                f.rightToRight.setInt(p, -1)
                f.rightToLeft.setInt(p, -1)
                avatar.topToTop?.let { f.topToTop.setInt(p, it) }
                avatar.topToBottom?.let { f.topToBottom.setInt(p, it) }
                f.bottomToBottom.setInt(p, -1)
                f.validate.invoke(p)
            }
            av.layoutParams = p
        }
        if (nv != null && nick.lp != null && nv.layoutParams === nick.lp) {
            val p = nick.lp
            p.leftMargin = m.contentMarginStart
            p.marginStart = m.contentMarginStart
            p.rightMargin = m.contentMarginEnd
            p.marginEnd = m.contentMarginEnd
            p.topMargin = m.topGap
            p.bottomMargin = 0
            runCatching {
                f.startToEnd.setInt(p, avId)
                f.startToStart.setInt(p, -1)
                f.leftToRight.setInt(p, avId)
                f.leftToLeft.setInt(p, -1)
                f.endToEnd.setInt(p, 0)
                f.endToStart.setInt(p, -1)
                f.rightToRight.setInt(p, 0)
                f.rightToLeft.setInt(p, -1)
                f.horizontalBias.setFloat(p, 0f)
                f.validate.invoke(p)
            }
            nv.layoutParams = p
        }
        if (cv != null && content.lp != null && cv.layoutParams === content.lp) {
            val p = content.lp
            p.leftMargin = m.contentMarginStart
            p.marginStart = m.contentMarginStart
            p.rightMargin = m.contentMarginEnd
            p.marginEnd = m.contentMarginEnd
            p.topMargin = if (!continued && nv != null && nv.visibility == View.VISIBLE) runTopGap(true, dp) else m.topGap
            p.bottomMargin = 0
            runCatching {
                f.startToEnd.setInt(p, avId)
                f.startToStart.setInt(p, -1)
                f.leftToRight.setInt(p, avId)
                f.leftToLeft.setInt(p, -1)
                f.endToEnd.setInt(p, 0)
                f.endToStart.setInt(p, -1)
                f.rightToRight.setInt(p, 0)
                f.rightToLeft.setInt(p, -1)
                f.horizontalBias.setFloat(p, 0f)
                f.validate.invoke(p)
            }
            if (cv is LinearLayout) cv.gravity = Gravity.START or Gravity.TOP
            cv.layoutParams = p
        }
        for (aux in listOf(tail, head)) {
            val v = aux.ref.get() ?: continue
            val p = aux.lp ?: continue
            if (v.layoutParams !== p) continue
            p.leftMargin = m.contentMarginStart
            p.marginStart = m.contentMarginStart
            p.rightMargin = 0
            p.marginEnd = 0
            runCatching {
                f.startToEnd.setInt(p, cvId)
                f.leftToRight.setInt(p, cvId)
                f.endToStart.setInt(p, -1)
                f.rightToLeft.setInt(p, -1)
                f.validate.invoke(p)
            }
            v.layoutParams = p
        }
    }
    fun restore() {
        if (!applied) return
        applied = false
        lastAppliedKey = Long.MIN_VALUE
        root.get()?.setPadding(origRootPadding[0], origRootPadding[1], origRootPadding[2], origRootPadding[3])
        avatar.ref.get()?.let { av ->
            origAvatarPadding?.let { av.setPadding(it[0], it[1], it[2], it[3]) }
        }
        content.ref.get()?.let { cv ->
            origContentPadding?.let { cv.setPadding(it[0], it[1], it[2], it[3]) }
        }
        nick.ref.get()?.let { nv ->
            origNickPadding?.let { nv.setPadding(it[0], it[1], it[2], it[3]) }
        }
        for ((v, pad) in savedChildPaddings) v.setPadding(pad[0], pad[1], pad[2], pad[3])
        savedChildPaddings.clear()
        for ((v, m) in savedChildMargins) {
            (v.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                lp.leftMargin = m[0]; lp.topMargin = m[1]; lp.rightMargin = m[2]; lp.bottomMargin = m[3]
                lp.marginStart = m[4]; lp.marginEnd = m[5]
                v.layoutParams = lp
            }
        }
        savedChildMargins.clear()
        for ((ll, g) in savedNickGravities) ll.gravity = g
        savedNickGravities.clear()
        for ((v, g) in savedFrameGravities) {
            (v.layoutParams as? android.widget.FrameLayout.LayoutParams)?.let { flp ->
                flp.gravity = g; v.layoutParams = flp
            }
        }
        savedFrameGravities.clear()
        avatar.restore()
        nick.restore()
        content.restore()
        (content.ref.get() as? LinearLayout)?.let { cv -> origContentGravity?.let { cv.gravity = it } }
        tail.restore()
        head.restore()
    }
}

