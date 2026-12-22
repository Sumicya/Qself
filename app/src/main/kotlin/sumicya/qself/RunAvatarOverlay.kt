// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import java.util.WeakHashMap

/** 连发组的浮绘头像 overlay；只消费 MessageRun 的绑定/布局状态，不拥有第二份状态账本。 */
private class RunRow(val row: View, val run: RunBinding, val layout: RunLayout) {
    val group get() = run.group
    val continued get() = run.continued
    /** 拆账（不是还原视图）：可见性交给下一次 apply 按 continues 重算。 */
    fun detach() = layout.dispose()
}

/**
 * 「哪一行还留着原生头像」的登记簿，同时托管连发组的浮绘头像。
 *
 * 规则来自 NagramXF（`Keeperorowner/NagramXF@d170a0e3`，
 * `TMessagesProj/src/main/java/org/telegram/ui/Cells/ChatMessageCell.java:7081`）：
 * `isAvatarVisible = needDrawAvatar() && (currentPosition == null || currentPosition.edge)` ——
 * 多格块里只有底边那一格画头像。QQ 这边在这条之上补两点：整组只画一颗头像，
 * **居底**（整组可见时头像底边贴住组内容底边）、**浮动**（组比屏幕高时贴住可视区底部跟着滚）。
 */
internal class RunAvatars(private val host: ViewGroup) {
    private val rows = WeakHashMap<View, RunRow>()
    private val float = RunFloat(host) { rows }
    fun unbind(row: View) {
        val state = rows.remove(row) ?: return
        float.dropped(state)
        state.detach()
    }
    fun bind(row: View, run: RunBinding) {
        if (rows[row]?.run === run && rows[row]?.layout === run.layout) return
        unbind(row)
        run.layout?.let { layout ->
            layout.apply(run.continued, on("连发合并"))
            rows[row] = RunRow(row, run, layout)
            float.notifyAvatarUpdated()
        }
    }
    fun refresh() {
        val enabled = on("连发合并")
        // 有效行按当前开关重算即可（enabled=false 时 apply 本身就等于全还原）。
        // 失效行要真还原：它已经从快照里消失，这一行马上会被复用去显示别的消息，
        // 留着我们写的 INVISIBLE 会让新消息一进来就没头像。
        rows.values.forEach {
            if (it.run.valid) it.layout.apply(it.continued, enabled) else it.layout.releaseToNative()
        }
        float.notifyAvatarUpdated()
    }
    fun dispose() {
        float.dispose()
        // 这里是「关功能 / 退出聊天 / 重置」：把视图真还原给 QQ，而不是只拆账。
        rows.values.forEach { it.layout.releaseToNative() }
        rows.clear()
    }
    fun touch(event: MotionEvent): Boolean = float.touch(event)

    /** 这一行登记是否还挂着指定的 run（用于判断旧布局是否已被摘干净）。 */
    fun holds(run: RunBinding): Boolean = rows.values.any { it.run === run }
}

/**
 * 连发组的浮绘头像：布局在绑定与设置变化时完成，滚动帧只采样几何、把位置提交到同一帧的 overlay，
 * 不 requestLayout、不取消正在滚动的帧。触控只用来把长按/点击原样转给最后一行那颗原生头像。
 */
private class RunFloat(private val host: ViewGroup, private val source: () -> Map<View, RunRow>) :
    Drawable(), ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
    private inner class Face(
        val group: RunKey, val row: View, val binding: RunBinding, val layout: RunLayout,
        val view: View, val target: View, val drawable: Drawable,
        val imageMatrix: Matrix, val imagePadding: Rect, val cropToPadding: Boolean,
        val imageWidth: Int, val imageHeight: Int,
        val matrix: Matrix, val toTarget: Matrix, val rect: RectF, val dy: Float,
        /** 这一帧算出的位置被夹在本组范围内（贴住组首或组底），不是真正的「居底」，不参与偏差告警。 */
        val clamped: Boolean = false,
        /** 本帧采样时确认过：绑定快照与图像身份仍有效。 */
        var alive: Boolean = true,
    ) {
        /** 缓存快照可跨短暂解绑保留，但 drawable、图像矩阵与尺寸必须仍是原值。 */
        fun snapshotStillCurrent(): Boolean {
            val image = view as? android.widget.ImageView ?: return false
            return runAvatarSnapshotCurrent(
                binding.valid, binding.group == group, binding.layout === layout,
                view.isAttachedToWindow, target.isAttachedToWindow, view.visibility != View.GONE,
                image.drawable === drawable, image.imageMatrix == imageMatrix,
                image.paddingLeft == imagePadding.left && image.paddingTop == imagePadding.top &&
                    image.paddingRight == imagePadding.right && image.paddingBottom == imagePadding.bottom,
                image.cropToPadding == cropToPadding, view.width == imageWidth && view.height == imageHeight,
                layout.avatars.any { it.image.get() === view && it.container.get() === target },
            )
        }

        /** 活动画面还必须确认 View 行仍登记在原 RunBinding/RunLayout 下。 */
        fun groupIsStillCurrent(): Boolean = runAvatarActiveBindingCurrent(
            snapshotStillCurrent(), rows[row]?.run === binding, rows[row]?.layout === layout,
        )
    }

    private val rows get() = source()
    private var faces = emptyList<Face>()
    /** 被摘下却还没在新行上接回来的组：最后画过的那一面。换源时以它为起点，掉了不会闪一下空白。 */
    private val lastFaces = HashMap<RunKey, Face>()
    private var viewport = Rect()
    private val toHost = Matrix()
    private val tmpGlobal = Matrix()
    private val tmpContentMatrix = Matrix()
    private val tmpContentRect = RectF()
    private val tmpClip = Rect()
    private val groups = LinkedHashMap<RunKey, MutableList<RunRow>>()
    private var pressed: Face? = null
    private var tracking = false
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private val slop = ViewConfiguration.get(host.context).scaledTouchSlop

    init {
        host.overlay.add(this)
        host.viewTreeObserver.addOnPreDrawListener(this)
        host.addOnAttachStateChangeListener(this)
    }

    /** 某一行被复用走了：它的头像不再属于本组，立刻从上一帧里摘掉。 */
    fun dropped(state: RunRow) {
        val containers = state.layout.avatars.mapNotNull { it.container.get() }
        if (containers.isEmpty()) return
        if (pressed?.target in containers) cancelPressed()
        // 只摘掉这一行的面，不动 viewport、不按摘后的列表重排：滚动中一行被复用走，
        // 其余组的头像位置仍由下一帧按本组边界重算，这里先缩帧能避免「跳一下再回来」。
        // 被摘的组记下最后一帧：rebind 到下一行时从同一位置接着画，不出现「空一帧」的消失。
        // 记「这一组最后画过的那一面」是为了换源时无缝续上，但被复用走的行**已经属于别的消息**：
        // 它的 image/container 现在画的是另一个人的头像。所以只在视图仍挂在同一组时才留，
        // 否则下一帧兜底会把别人的头像画到本组底部——那条「头像错乱」就是这么来的。
        for (face in faces) if (face.target in containers && face.snapshotStillCurrent()) lastFaces[face.group] = face
        if (lastFaces.size > 32) lastFaces.keys.retainAll(groups.keys)
        faces = faces.filterNot { it.target in containers }
        invalidateSelf()
    }

    private fun inHost(view: View) = Matrix().also {
        view.transformMatrixToGlobal(it)
        it.postConcat(toHost)
    }

    private fun rectangle(view: View, matrix: Matrix): RectF? {
        if (view.width <= 0 || view.height <= 0) return null
        return RectF(0f, 0f, view.width.toFloat(), view.height.toFloat()).also(matrix::mapRect)
            .takeIf { it.left.isFinite() && it.top.isFinite() && it.right.isFinite() && it.bottom.isFinite() && !it.isEmpty }
    }

    /** 只取纵向上下界时不必造 Matrix，也就省掉每帧每行的一次分配。 */
    private fun boundsInHost(view: View, out: RectF): Boolean {
        if (view.width <= 0 || view.height <= 0) return false
        tmpContentMatrix.reset()
        view.transformMatrixToGlobal(tmpContentMatrix)
        tmpContentMatrix.postConcat(toHost)
        out.set(0f, 0f, view.width.toFloat(), view.height.toFloat())
        tmpContentMatrix.mapRect(out)
        return out.left.isFinite() && out.top.isFinite() && out.bottom.isFinite()
    }

    private fun commitFrame(next: List<Face>, clip: Rect) {
        // 改 Kotlin 坐标不会让硬件 overlay 的 display list 自动失效，必须显式提交重绘；
        // 只在几何/内容变化时失效，静止时不制造无穷刷新循环。
        // 采样阶段本来就有整张登记表，这里一次性判活，绘制阶段只读标记。
        for (face in next) {
            face.alive = face.snapshotStillCurrent()
        }
        val changed = viewport != clip || next.size != faces.size || next.indices.any { i ->
            val old = faces[i]; val new = next[i]
            old.row !== new.row || old.layout !== new.layout || old.view !== new.view ||
                old.target !== new.target || old.drawable !== new.drawable ||
                old.imageMatrix != new.imageMatrix || old.imagePadding != new.imagePadding ||
                old.cropToPadding != new.cropToPadding || old.imageWidth != new.imageWidth ||
                old.imageHeight != new.imageHeight || old.binding !== new.binding ||
                old.group != new.group || old.matrix != new.matrix || new.view.isDirty
        }
        faces = next
        viewport.set(clip)
        pressed?.let { old ->
            val current = next.firstOrNull {
                it.row === old.row && it.target === old.target && it.binding === old.binding &&
                    it.drawable === old.drawable && it.group == old.group
            }
            if (current == null) cancelPressed() else pressed = current
        }
        if (changed) invalidateSelf()
    }

    fun notifyAvatarUpdated() { invalidateSelf() }

    override fun onPreDraw(): Boolean {
        val started = System.nanoTime()
        try {
            return sample()
        } finally {
            CostMeter.add(COST_AVATAR, started)
        }
    }

    private fun sample(): Boolean {
        val clip = tmpClip
        clip.setEmpty()
        if (!on("连发合并") || !host.getLocalVisibleRect(clip)) {
            commitFrame(emptyList(), clip)
            return true
        }
        if (host.clipToPadding) {
            clip.left = maxOf(clip.left, host.paddingLeft)
            clip.top = maxOf(clip.top, host.paddingTop)
            clip.right = minOf(clip.right, host.width - host.paddingRight)
            clip.bottom = minOf(clip.bottom, host.height - host.paddingBottom)
        }
        val safeTop = maxOf(clip.top, host.paddingTop).toFloat()
        val safeBottom = maxOf(safeTop + 1f, minOf(clip.bottom, host.height - host.paddingBottom).toFloat())
        tmpGlobal.reset()
        host.transformMatrixToGlobal(tmpGlobal)
        if (clip.isEmpty || !tmpGlobal.invert(toHost)) { commitFrame(emptyList(), clip); return true }
        setBounds(0, 0, host.width, host.height)
        groups.clear()
        // 不在这里恢复昵称或间距，不 requestLayout，也不取消正在滚动的一帧。
        for ((row, state) in rows) if (state.run.valid && row.isAttachedToWindow && row.parent === host)
            groups.getOrPut(state.group) { ArrayList(4) }.add(state)
        val next = ArrayList<Face>(groups.size)
        lastFaces.entries.removeAll { entry -> !groups.containsKey(entry.key) || !entry.value.snapshotStillCurrent() }
        for ((key, group) in groups) {
            group.sortBy { it.run.index }
            var groupTop = Float.POSITIVE_INFINITY
            var groupBottom = Float.NEGATIVE_INFINITY
            var hasStart = false
            var hasEnd = false
            val bottoms = HashMap<RunRow, Float>(group.size)
            for (state in group) {
                var top = Float.POSITIVE_INFINITY
                var bottom = Float.NEGATIVE_INFINITY
                // 优先取气泡外层槽 contentSlots，文本/混排/表情/图片统一按真实气泡边界算整组上下界。
                val slotCandidates = state.layout.contentSlots.mapNotNull { it.get() }
                    .filter { it.isAttachedToWindow && it.visibility != View.GONE && it.width > 0 && it.height > 0 }
                val bodyViews = slotCandidates.ifEmpty {
                    state.layout.contents.mapNotNull { it.get() }
                        .filter { it.isAttachedToWindow && it.visibility != View.GONE }
                }
                for (content in bodyViews) {
                    if (!boundsInHost(content, tmpContentRect)) continue
                    top = minOf(top, tmpContentRect.top); bottom = maxOf(bottom, tmpContentRect.bottom)
                }
                if (top.isFinite() && bottom.isFinite()) {
                    groupTop = minOf(groupTop, top); groupBottom = maxOf(groupBottom, bottom)
                    hasStart = hasStart || !state.run.continued
                    hasEnd = hasEnd || !state.run.continues
                    bottoms[state] = bottom
                }
            }
            val avatars = ArrayList<RunAvatar>(group.size)
            var anyCont = false
            for (state in group) {
                if (state.run.continued || state.run.continues) anyCont = true
                avatars.addAll(state.layout.avatars)
            }
            val merged = group.size > 1 || !hasStart || !hasEnd || anyCont
            // 画哪一颗只由这一帧决定：组尾那一行（NagramXF 的底边那一格）；组尾没绑定时取最靠下的一行。
            // 不按「上帧画的是哪颗」挑，否则滚入滚出一行就换源，看着就是头像在行与行之间跳。
            val tail = group.firstOrNull { !it.run.continues }
                ?: group.maxByOrNull { bottoms[it] ?: Float.NEGATIVE_INFINITY }
            var face: Face? = null
            var anchorBottom = Float.NaN
            // 源从组尾行取；组尾这一帧拿不出可画的头像时，按「离组尾最近且可画」的行兜底。
            // 只从组尾取、拿不到就空一帧的话，组首原生头像会在「藏/亮」之间闪，
            // 而位置本来就只由组边界决定，换行取源不会让头像跳。
            val sourceRows = listOfNotNull(tail) + group.asReversed().filter { it !== tail }
            src@ for (state in sourceRows) for (avatar in state.layout.avatars) {
                // 浮绘直接画 ImageView 的 drawable，不需要容器可见；只有「真·原生藏」（QQ 本来就不给这颗头像）
                // 才不该拿来当源。以前这里读 native==VISIBLE，而我们自己刚把续条头像写成 INVISIBLE，
                // 下一帧 native 就跟着变成 INVISIBLE —— 组底那颗浮绘头像于是整颗消失（症状②）。
                if (avatar.visibility.native != View.VISIBLE && !avatar.visibility.hiddenByUs) continue
                val image = avatar.image.get() as? android.widget.ImageView ?: continue
                val drawable = image.drawable
                // QQ 异步头像尚未落 drawable 时跳过该源，继续找组内已有图像的行；否则会先藏掉全组头像再画空内容。
                if (!runAvatarSourceAvailable(image.visibility, drawable != null)) continue
                val sourceDrawable = drawable ?: continue
                val imageMatrix = Matrix(image.imageMatrix)
                val imagePadding = Rect(image.paddingLeft, image.paddingTop, image.paddingRight, image.paddingBottom)
                val cropToPadding = image.cropToPadding
                val imageWidth = image.width
                val imageHeight = image.height
                val container = avatar.container.get() ?: continue
                val matrix = inHost(image)
                val rect = rectangle(image, matrix) ?: continue
                val y = floatingRunAvatarTop(groupTop, groupBottom, safeTop, safeBottom,
                    rect.height(), Miuix.GAP_HAIR * host.dp) ?: continue
                val wanted = groupBottom - rect.height()
                val clamped = kotlin.math.abs(y - wanted) > 0.5f
                val delta = y - rect.top
                matrix.postTranslate(0f, delta)
                val targetMatrix = inHost(container).apply { postTranslate(0f, delta) }
                val inverse = Matrix()
                if (!targetMatrix.invert(inverse)) continue
                rect.offset(0f, delta)
                face = Face(key, state.row, state.run, state.layout, image, container, sourceDrawable,
                    imageMatrix, imagePadding, cropToPadding, imageWidth, imageHeight,
                    matrix, inverse, rect, delta, clamped)
                lastFaces.remove(key)
                anchorBottom = minOf(groupBottom, safeBottom - Miuix.GAP_HAIR * host.dp)
                break@src
            }
            if (face == null && merged) {
                // 正文异步切换的一帧：这一帧暂时选不出源（组尾行未绑好、正文正在改高）。
                // 位置仍按本帧算出的组边界定——以前搬上一帧的 dy，滚动中它会滞后，下一帧弹回组底，
                // 看着就是头像「跳一下」；只有组边界这一帧都拿不到时，才退回旧偏移把它留在原地。
                val old = faces.firstOrNull { it.group == key && isCurrent(it) }
                    ?: lastFaces[key]?.takeIf {
                        // 图像异步刷新时 drawable 会短暂为空/换引用；只要行和绑定还属于这一组，
                        // 就先接着画上一帧，别把组首原生头像点亮再熄灭，那看起来就是整颗头像闪一下。
                        it.view.isAttachedToWindow && it.target.isAttachedToWindow &&
                            rows[it.row]?.run === it.binding && rows[it.row]?.layout === it.layout
                    }
                if (old != null && old.view.isAttachedToWindow) {
                    val matrix = inHost(old.view)
                    val rect = rectangle(old.view, matrix)
                    if (rect != null) {
                        val anchor = floatingRunAvatarTop(groupTop, groupBottom, safeTop, safeBottom,
                            rect.height(), Miuix.GAP_HAIR * host.dp)
                        val dy = if (anchor != null) anchor - rect.top else old.dy
                        matrix.postTranslate(0f, dy)
                        val targetMatrix = inHost(old.target).apply { postTranslate(0f, dy) }
                        val inverse = Matrix()
                        if (targetMatrix.invert(inverse)) {
                            rect.offset(0f, dy)
                            face = Face(key, old.row, old.binding, old.layout, old.view, old.target, old.drawable,
                                old.imageMatrix, old.imagePadding, old.cropToPadding, old.imageWidth, old.imageHeight,
                                matrix, inverse, rect, dy, if (anchor != null) false else old.clamped)
                            lastFaces.remove(key)
                        }
                    }
                }
            }
            // 单条消息恢复原生顶对齐头像；连发组若暂时没有浮绘源，只保留组首原生头像，绝不把续条重复头像亮出来。
            if (face != null) {
                avatars.forEach { it.hide() }
                next.add(face)
                // 「合并组头像默认居底」是规则，不是感觉：整组首尾都在屏里时，头像底边必须贴住组内容底边。
                // 偏差超过 1px 就当一次缺陷写进事件流（两秒最多一行），下次导出直接能看见差了多少。
                if (merged && hasStart && hasEnd && !anchorBottom.isNaN() && !face.clamped) {
                    reportAvatarDrift(face.rect.bottom, anchorBottom)
                }
            }
            else if (merged) {
                // 浮绘源短暂缺失时也不要点亮组首原生头像：下一帧浮绘接上会再藏一次，
                // 一明一灭就是「头像闪动」。整组先保持藏，等浮绘源回来。
                group.forEach { st -> st.layout.avatars.forEach { a -> a.hide() } }
            }
            else avatars.forEach { it.restore() }
        }
        commitFrame(next, clip)
        return true
    }

    /** 头像底边与组内容底边的偏差；只在「整组可见」时判，组被裁掉一半时本来就是要贴在视口边上的。 */
    private var lastDriftAt = 0L
    private fun reportAvatarDrift(avatarBottom: Float, groupBottom: Float) {
        val drift = kotlin.math.abs(avatarBottom - groupBottom)
        if (drift <= 1f) return
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastDriftAt < 2000L) return
        lastDriftAt = now
        recordQselfEvent(
            "头像未居底 : 组底=" + groupBottom.toInt() + "px 头像底=" + avatarBottom.toInt() +
                "px 差=" + drift.toInt() + "px（整组可见时应当为 0，这是缺陷）",
        )
    }

    // RecyclerView 可在两次 pre-draw 之间重绑；绘制与每个触摸事件都核对绑定身份。
    /** 触摸这类低频路径仍用它做即时判定（不依赖上一帧的采样标记）。 */
    private fun isCurrent(face: Face): Boolean = face.groupIsStillCurrent()

    private val clipPath = android.graphics.Path()
    override fun draw(canvas: Canvas) {
        val roundOn = on("头像圆角")
        val pct = (store()?.getInt(AVATAR_RADIUS, Miuix.AVATAR_RADIUS_PERCENT) ?: Miuix.AVATAR_RADIUS_PERCENT).coerceAtLeast(0)
        for (face in faces) {
            if (!face.alive || !face.view.isAttachedToWindow || !face.target.isAttachedToWindow) continue
            val save = canvas.save()
            canvas.clipRect(viewport)
            canvas.concat(face.matrix)
            if (roundOn && face.view.width > 0 && face.view.height > 0) {
                val r = avatarCorner(minOf(face.view.width, face.view.height), pct).toFloat()
                if (r > 0f) {
                    clipPath.reset()
                    clipPath.addRoundRect(0f, 0f, face.view.width.toFloat(), face.view.height.toFloat(), r, r,
                        android.graphics.Path.Direction.CW)
                    canvas.clipPath(clipPath)
                }
            }
            // 不调 face.view.draw(canvas)：那个视图还挂在消息列表的层级里，硬件加速下 draw() 会回放它自己的
            // display list，遮罩层上就可能带出上一帧的内容（叠影、亮度不对）。ImageView 的画法本来就是
            // 「按自己坐标空间画 drawable」，这里照做，裁剪与圆角已经在上面设好。
            val image = face.view as? android.widget.ImageView
            // 复现 ImageView.onDraw 的 padding + imageMatrix；绘制采样时捕获的 drawable，避免异步换图串入旧分组。
            // 不调 image.draw(canvas)：它会回放消息行的 display list，遮罩层上可能带出上一帧内容。
            if (image != null) {
                if (face.cropToPadding) {
                    canvas.clipRect(face.imagePadding.left, face.imagePadding.top,
                        face.imageWidth - face.imagePadding.right, face.imageHeight - face.imagePadding.bottom)
                }
                canvas.translate(face.imagePadding.left.toFloat(), face.imagePadding.top.toFloat())
                canvas.concat(face.imageMatrix)
                // 优先画 ImageView 当前 drawable：QQ 异步换头像时同一个 drawable 可能被原地更新，
                // 只抓着采样时的旧引用会把上一个人的头像留在这一组上（错乱）。
                (image.drawable ?: face.drawable).draw(canvas)
            }
            canvas.restoreToCount(save)
        }
    }

    private fun cancelPressed() {
        val face = pressed ?: return
        val now = android.os.SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, downX, downY, 0)
        cancel.transform(face.toTarget)
        try { face.target.dispatchTouchEvent(cancel) } finally { cancel.recycle(); pressed = null }
    }

    fun touch(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            if (!on("连发合并")) return false
            pressed = faces.lastOrNull { isCurrent(it) && viewport.contains(event.x.toInt(), event.y.toInt()) && it.rect.contains(event.x, event.y) }
            tracking = pressed != null
            downX = event.x; downY = event.y; dragging = false
        }
        if (!tracking) return false
        // DOWN 先让列表停旧惯性；之后列表就是触摸目标，只走 onTouchEvent。
        if (event.actionMasked == MotionEvent.ACTION_DOWN && host.onInterceptTouchEvent(event)) {
            cancelPressed(); dragging = true
        }
        host.onTouchEvent(event)
        if (!on("连发合并") || pressed?.let { !isCurrent(it) } == true) cancelPressed()
        val move = kotlin.math.abs(event.x - downX) > slop || kotlin.math.abs(event.y - downY) > slop ||
            event.actionMasked == MotionEvent.ACTION_POINTER_DOWN
        if (!dragging && move) { cancelPressed(); dragging = true }
        pressed?.let { face ->
            val copy = MotionEvent.obtain(event)
            copy.transform(face.toTarget)
            try { face.target.dispatchTouchEvent(copy) } finally { copy.recycle() }
        }
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            pressed = null; tracking = false
        }
        return true
    }

    private fun detach() {
        cancelPressed()
        if (tracking) {
            val now = android.os.SystemClock.uptimeMillis()
            val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, downX, downY, 0)
            try { host.onTouchEvent(cancel) } finally { cancel.recycle(); tracking = false }
        }
        faces = emptyList()
        lastFaces.clear()
        viewport.setEmpty()
        if (host.viewTreeObserver.isAlive) host.viewTreeObserver.removeOnPreDrawListener(this)
        host.overlay.remove(this)
    }

    fun dispose() {
        detach()
        host.removeOnAttachStateChangeListener(this)
    }

    override fun onViewDetachedFromWindow(view: View) = detach()

    override fun onViewAttachedToWindow(view: View) {
        host.overlay.add(this)
        if (host.viewTreeObserver.isAlive) host.viewTreeObserver.addOnPreDrawListener(this)
        notifyAvatarUpdated()
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(filter: ColorFilter?) = Unit
    @Deprecated("Drawable opacity") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * 居底：头像底边贴住组内容底边；组比可视区高时贴住可视区底部（留 gap），整组在可视区外不画。
 * 位置只由这一帧的组边界与可视区决定——不跟内容中心，不看上一帧，所以滚动时不会在两个锚点之间跳。
 */
