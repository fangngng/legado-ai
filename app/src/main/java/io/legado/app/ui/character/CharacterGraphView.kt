package io.legado.app.ui.character

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import io.legado.app.lib.theme.ThemeStore
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 人物关系图：力导向布局 + 地图式浏览。
 * 默认以可读比例显示（内容超出时可拖动探索），双击切换全览/放大；
 * 节点名称在屏幕空间绘制、字号固定并自动避让，缩放后不会互相压盖；
 * 关系按语义配色（亲属/师徒/敌对/盟友/主从），点击节点回调
 */
@SuppressLint("ViewConstructor")
class CharacterGraphView(context: Context, attrs: AttributeSet? = null) :
    View(context, attrs) {

    data class Edge(val from: String, val to: String, val type: String)

    private class Node(val name: String) {
        var degree = 0
        var x = 0f
        var y = 0f
        var radius = 0f
    }

    private class NodeScreen(val node: Node, val x: Float, val y: Float, val radius: Float)

    private var nodeList: List<Node> = emptyList()
    private var edgeList: List<Edge> = emptyList()
    private var nodeMap: Map<String, Node> = emptyMap()

    var onNodeClick: ((String) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val accentColor = ThemeStore.accentColor(context)
    private val textColor = ThemeStore.textColorPrimary(context)
    private val lineColor = ThemeStore.textColorSecondary(context)
    private val fillColor = ThemeStore.backgroundColor(context)

    private val familyColor = 0xFFE8684A.toInt()
    private val masterColor = 0xFF5B8FF9.toInt()
    private val friendColor = 0xFF52C41A.toInt()
    private val enemyColor = 0xFFF5222D.toInt()
    private val serveColor = 0xFF9270CA.toInt()
    private val neutralColor = (lineColor and 0x00FFFFFF) or (120 shl 24)

    private val edgePaintCache = HashMap<Int, Paint>()
    private val chipRect = RectF()
    private val labelRects = ArrayList<RectF>()

    /** 名称卡底色：背景混入 10% 前景色，与画布拉开层次（暗色下略亮、亮色下略暗） */
    private val chipFillColor = blendColor(fillColor, textColor, 0.10f)
    private val chipBorderColor = blendColor(fillColor, textColor, 0.30f)

    private fun blendColor(base: Int, overlay: Int, ratio: Float): Int {
        val r = ((base shr 16 and 0xFF) * (1 - ratio) + (overlay shr 16 and 0xFF) * ratio).toInt()
        val g = ((base shr 8 and 0xFF) * (1 - ratio) + (overlay shr 8 and 0xFF) * ratio).toInt()
        val b = ((base and 0xFF) * (1 - ratio) + (overlay and 0xFF) * ratio).toInt()
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private val nodeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = fillColor
        style = Paint.Style.FILL
    }
    private val nodeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * density
    }
    private val namePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = textColor
        textAlign = Paint.Align.CENTER
        textSize = 11.5f * density
        isFakeBoldText = true
    }
    private val edgeLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 10 * density
        isFakeBoldText = true
    }
    private val chipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = (chipFillColor and 0x00FFFFFF) or (0xF2 shl 24)
        style = Paint.Style.FILL
    }
    private val chipStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = (chipBorderColor and 0x00FFFFFF) or (0x66 shl 24)
        style = Paint.Style.STROKE
        strokeWidth = 0.8f * density
    }

    private var defaultScale = 1f
    private var scale = 1f
    private var offsetX = 0f
    private var offsetY = 0f
    private var focusedName: String? = null

    private val focusRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        style = Paint.Style.STROKE
    }

    /** 聚焦指定人物：高亮该节点并居中缩放到局部可读比例 */
    fun focusNode(name: String) {
        val node = nodeMap[name] ?: return
        if (width == 0 || height == 0) return
        focusedName = node.name
        val target = (defaultScale * 1.6f).coerceIn(1.2f, 3f)
        scale = target
        offsetX = -(node.x - width / 2f) * target
        offsetY = -(node.y - height / 2f) * target
        invalidate()
    }

    fun setData(nodeNames: List<String>, edges: List<Edge>) {
        val nodes = nodeNames.distinct().map { Node(it) }
        nodeMap = nodes.associateBy { it.name }
        edgeList = edges
            .filter { e ->
                e.from != e.to && nodeMap.containsKey(e.from) && nodeMap.containsKey(e.to)
            }
            .distinctBy { e ->
                val pair =
                    if (e.from <= e.to) "${e.from}\u0000${e.to}" else "${e.to}\u0000${e.from}"
                pair + "\u0000" + e.type
            }
        edgeList.forEach { edge ->
            nodeMap[edge.from]?.let { it.degree++ }
            nodeMap[edge.to]?.let { it.degree++ }
        }
        nodeList = nodes
        rebuildLayout()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildLayout()
        invalidate()
    }

    private fun colorForType(type: String): Int {
        if (type.isEmpty()) return neutralColor
        return when {
            type.any { it in "师父弟子门派宗门长老掌门师尊徒弟教徒" } -> masterColor
            type.any { it in "父母子女兄弟姐妹夫妻叔伯姑婶舅姨爷奶孙婿媳亲族" } -> familyColor
            type.any { it in "敌仇对头对手仇人宿敌" } -> enemyColor
            type.any { it in "友盟伙伴朋" } -> friendColor
            type.any { it in "君臣主仆上下属从" } -> serveColor
            else -> neutralColor
        }
    }

    private fun edgePaint(color: Int): Paint = edgePaintCache.getOrPut(color) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = (color and 0x00FFFFFF) or (110 shl 24)
            strokeWidth = 0.7f * density
            style = Paint.Style.STROKE
        }
    }

    private fun rawRadius(node: Node, maxDegree: Int): Float =
        (8.5f + 11.5f * node.degree / maxDegree) * density

    private fun nameTextSize(node: Node, maxDegree: Int): Float =
        (11.5f + 3.5f * node.degree / maxDegree) * density

    private fun resetTransform() {
        scale = defaultScale
        offsetX = 0f
        offsetY = 0f
    }

    /** 圆点在屏幕空间的半径：放大超过默认可读比例后不再增长，避免膨胀遮挡名称与关系标签 */
    private fun screenRadius(node: Node): Float = node.radius * min(scale, defaultScale)

    private fun rebuildLayout() {
        if (nodeList.isEmpty() || width == 0 || height == 0) return
        val n = nodeList.size
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f
        val cy = h / 2f
        val maxDegree = nodeList.maxOf { it.degree }.coerceAtLeast(1)

        if (n == 1) {
            val node = nodeList[0]
            node.x = cx
            node.y = cy
            node.radius = 14 * density
            defaultScale = 1f
            resetTransform()
            return
        }

        // 初始种子：高连接人物（枢纽）放内圈，其余围绕其已落位的最强邻居展开
        val ordered = nodeList.sortedWith(
            compareByDescending<Node> { it.degree }.thenBy { it.name }
        )
        val hubCount = when {
            n <= 5 -> n
            n <= 12 -> 4
            n <= 24 -> 5
            else -> 6
        }
        val hubRadius = min(w, h) * 0.16f
        val placedNames = HashSet<String>()
        ordered.take(hubCount).forEachIndexed { index, node ->
            val angle = -Math.PI / 2 + 2 * Math.PI * index / hubCount
            node.x = cx + (hubRadius * cos(angle)).toFloat()
            node.y = cy + (hubRadius * sin(angle)).toFloat()
            placedNames.add(node.name)
        }
        val adjacency = HashMap<String, MutableList<Node>>()
        edgeList.forEach { edge ->
            val a = nodeMap[edge.from] ?: return@forEach
            val b = nodeMap[edge.to] ?: return@forEach
            adjacency.getOrPut(a.name) { mutableListOf() }.add(b)
            adjacency.getOrPut(b.name) { mutableListOf() }.add(a)
        }
        val idealDist = sqrt(w.toDouble() * h / n).toFloat() * 1.2f
        var seed = 0
        ordered.drop(hubCount).forEach { node ->
            val anchor = adjacency[node.name]
                ?.filter { it.name in placedNames }
                ?.maxByOrNull { it.degree }
            val angle = seed * 2.399963f
            if (anchor != null) {
                node.x = anchor.x + (idealDist * 0.45f * cos(angle)).toFloat()
                node.y = anchor.y + (idealDist * 0.45f * sin(angle)).toFloat()
            } else {
                node.x = cx + (idealDist * 0.3f * cos(angle)).toFloat()
                node.y = cy + (idealDist * 0.3f * sin(angle)).toFloat()
            }
            placedNames.add(node.name)
            seed++
        }

        // 力导向迭代（斥力 + 边拉力 + 轻微向心引力）
        val iterations = if (n <= 40) 320 else 240
        var temperature = min(w, h) / 5f
        val cooling = temperature / iterations
        val dispX = FloatArray(n)
        val dispY = FloatArray(n)
        val indexOf = HashMap<String, Int>()
        nodeList.forEachIndexed { index, node -> indexOf[node.name] = index }
        repeat(iterations) {
            dispX.fill(0f)
            dispY.fill(0f)
            for (i in 0 until n) {
                val a = nodeList[i]
                for (j in i + 1 until n) {
                    val b = nodeList[j]
                    var dx = a.x - b.x
                    var dy = a.y - b.y
                    var d2 = dx * dx + dy * dy
                    if (d2 < 0.01f) {
                        dx = 0.1f * (i - j)
                        dy = 0.1f
                        d2 = dx * dx + dy * dy
                    }
                    val d = sqrt(d2)
                    val force = idealDist * idealDist / d * 1.25f
                    dx = dx / d * force
                    dy = dy / d * force
                    dispX[i] += dx
                    dispY[i] += dy
                    dispX[j] -= dx
                    dispY[j] -= dy
                }
            }
            edgeList.forEach { edge ->
                val ia = indexOf[edge.from] ?: return@forEach
                val ib = indexOf[edge.to] ?: return@forEach
                if (ia == ib) return@forEach
                val a = nodeList[ia]
                val b = nodeList[ib]
                var dx = a.x - b.x
                var dy = a.y - b.y
                val d = sqrt(dx * dx + dy * dy).coerceAtLeast(0.05f)
                val force = d * d / idealDist
                dx = dx / d * force
                dy = dy / d * force
                dispX[ia] -= dx
                dispY[ia] -= dy
                dispX[ib] += dx
                dispY[ib] += dy
            }
            for (i in 0 until n) {
                val node = nodeList[i]
                dispX[i] += (cx - node.x) * 0.02f
                dispY[i] += (cy - node.y) * 0.02f
                val len = hypot(dispX[i], dispY[i])
                if (len > 0.001f) {
                    val step = min(len, temperature)
                    node.x = (node.x + dispX[i] / len * step).coerceIn(-w, 2 * w)
                    node.y = (node.y + dispY[i] / len * step).coerceIn(-h, 2 * h)
                }
            }
            temperature = (temperature - cooling).coerceAtLeast(0.6f)
        }

        // 防重叠：按节点半径保持最小间距（纵向额外留出标签空间）
        var collisionIter = 0
        var moved = true
        while (moved && collisionIter < 120) {
            moved = false
            for (i in 0 until n) {
                val a = nodeList[i]
                for (j in i + 1 until n) {
                    val b = nodeList[j]
                    var dx = a.x - b.x
                    var dy = a.y - b.y
                    var required = rawRadius(a, maxDegree) + rawRadius(b, maxDegree) +
                            14f * density
                    if (abs(dy) > abs(dx)) required += 10f * density
                    val d2 = dx * dx + dy * dy
                    if (d2 >= required * required) continue
                    var d = sqrt(d2)
                    if (d < 0.01f) {
                        dx = 0.1f * (i - j)
                        dy = 0.1f
                        d = hypot(dx, dy)
                    }
                    val push = (required - d) / 2f
                    val ux = dx / d
                    val uy = dy / d
                    a.x += ux * push
                    a.y += uy * push
                    b.x -= ux * push
                    b.y -= uy * push
                    moved = true
                }
            }
            collisionIter++
        }

        // 归一化适配视图（全览比例），但默认展示不低于可读比例
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        nodeList.forEach { node ->
            val r = rawRadius(node, maxDegree)
            minX = min(minX, node.x - r)
            minY = min(minY, node.y - r)
            maxX = max(maxX, node.x + r)
            maxY = max(maxY, node.y + r + 18f * density)
        }
        val pad = 8f * density
        val contentW = (maxX - minX).coerceAtLeast(1f)
        val contentH = (maxY - minY).coerceAtLeast(1f)
        val fit = min((w - 2 * pad) / contentW, (h - 2 * pad) / contentH)
            .coerceIn(0.15f, 1.6f)
        val shiftX = (w - contentW * fit) / 2f - minX * fit
        val shiftY = (h - contentH * fit) / 2f - minY * fit
        nodeList.forEach { node ->
            node.x = node.x * fit + shiftX
            node.y = node.y * fit + shiftY
            node.radius = rawRadius(node, maxDegree) * fit
        }
        // 默认优先整图全览；仅当全览比例过小（超大图）时才放大到可读尺寸
        defaultScale = (0.25f / fit).coerceIn(1f, 5f)
        resetTransform()
    }

    private fun edgeLabelText(type: String): String =
        if (type.length > 4) type.substring(0, 4) else type

    private fun buildChipRect(
        text: String,
        centerX: Float,
        baselineY: Float,
        textPaint: Paint
    ): RectF {
        val textWidth = textPaint.measureText(text)
        val padH = 3.5f * density
        val padV = 1.5f * density
        chipRect.set(
            centerX - textWidth / 2f - padH,
            baselineY - textPaint.textSize - padV,
            centerX + textWidth / 2f + padH,
            baselineY + padV
        )
        return chipRect
    }

    private fun drawChip(
        canvas: Canvas,
        text: String,
        centerX: Float,
        baselineY: Float,
        textPaint: Paint,
        fillColor: Int = (chipFillColor and 0x00FFFFFF) or (0xF2 shl 24),
        borderColor: Int = (chipBorderColor and 0x00FFFFFF) or (0x66 shl 24)
    ) {
        buildChipRect(text, centerX, baselineY, textPaint)
        val radius = 3.5f * density
        chipPaint.color = fillColor
        chipStrokePaint.color = borderColor
        canvas.drawRoundRect(chipRect, radius, radius, chipPaint)
        canvas.drawRoundRect(chipRect, radius, radius, chipStrokePaint)
        canvas.drawText(text, centerX, baselineY, textPaint)
    }

    private fun intersectsAnyLabel(rect: RectF): Boolean =
        labelRects.any { RectF.intersects(it, rect) }

    private fun intersectsAnyNode(rect: RectF, screens: List<NodeScreen>): Boolean {
        screens.forEach { ns ->
            val nearestX = ns.x.coerceIn(rect.left, rect.right)
            val nearestY = ns.y.coerceIn(rect.top, rect.bottom)
            val dx = ns.x - nearestX
            val dy = ns.y - nearestY
            if (dx * dx + dy * dy < ns.radius * ns.radius) return true
        }
        return false
    }

    private fun fitLabel(node: Node): String {
        if (node.name.length <= 6) return node.name
        return node.name.substring(0, 6) + "…"
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (nodeList.isEmpty()) return
        val centerX = width / 2f
        val centerY = height / 2f
        canvas.save()
        canvas.translate(offsetX, offsetY)
        canvas.scale(scale, scale, centerX, centerY)
        // 关系线屏幕宽度恒定：缩放时按 inverseScale 变细，不会随放大变粗
        val edgeStroke = 0.7f * density / scale
        edgeList.forEach { edge ->
            val from = nodeMap[edge.from] ?: return@forEach
            val to = nodeMap[edge.to] ?: return@forEach
            val paint = edgePaint(colorForType(edge.type))
            paint.strokeWidth = edgeStroke
            canvas.drawLine(from.x, from.y, to.x, to.y, paint)
        }
        val inverseScale = 1f / scale
        nodeStrokePaint.strokeWidth = 1.4f * density * inverseScale
        val focusedNode = focusedName?.let { nodeMap[it] }
        nodeList.forEach { node ->
            if (node === focusedNode) return@forEach
            val r = screenRadius(node) * inverseScale
            canvas.drawCircle(node.x, node.y, r, nodeFillPaint)
            canvas.drawCircle(node.x, node.y, r, nodeStrokePaint)
        }
        focusedNode?.let { node ->
            val r = screenRadius(node) * inverseScale
            canvas.drawCircle(node.x, node.y, r, nodeFillPaint)
            canvas.drawCircle(node.x, node.y, r, nodeStrokePaint)
            focusRingPaint.strokeWidth = 2.5f * density * inverseScale
            canvas.drawCircle(node.x, node.y, r + 3.5f * density * inverseScale, focusRingPaint)
        }
        canvas.restore()

        val screens = nodeList.map { node ->
            NodeScreen(
                node,
                (node.x - centerX) * scale + centerX + offsetX,
                (node.y - centerY) * scale + centerY + offsetY,
                screenRadius(node)
            )
        }

        // 节点名称：屏幕空间字号随关系数放大，碰撞则跳过（放大后逐一显现）
        labelRects.clear()
        val maxDegree = nodeList.maxOf { it.degree }.coerceAtLeast(1)
        // 聚焦人物名称优先放置：下→上→右→左取第一个不压节点/标签的位置，都放不下则强制放下方
        screens.firstOrNull { it.node === focusedNode }?.let { ns ->
            namePaint.textSize = nameTextSize(ns.node, maxDegree)
            val text = fitLabel(ns.node)
            val halfW = namePaint.measureText(text) / 2f + 3.5f * density
            val gap = 2.5f * density
            val sideGap = 6f * density
            val below = ns.y + ns.radius + gap + namePaint.textSize
            val above = ns.y - ns.radius - gap - 1.5f * density
            val midY = ns.y + namePaint.textSize / 3f
            val candidates = listOf(
                Pair(ns.x, below),
                Pair(ns.x, above),
                Pair(ns.x + ns.radius + sideGap + halfW, midY),
                Pair(ns.x - ns.radius - sideGap - halfW, midY)
            )
            val spot = candidates.firstOrNull { (cx, bl) ->
                buildChipRect(text, cx, bl, namePaint)
                !intersectsAnyLabel(chipRect) && !intersectsAnyNode(chipRect, screens)
            } ?: Pair(ns.x, below)
            labelRects.add(RectF(buildChipRect(text, spot.first, spot.second, namePaint)))
            drawChip(canvas, text, spot.first, spot.second, namePaint)
        }
        screens.sortedByDescending { it.node.degree }.forEach { ns ->
            if (ns.node === focusedNode) return@forEach
            namePaint.textSize = nameTextSize(ns.node, maxDegree)
            val baseline = ns.y + ns.radius + 2.5f * density + namePaint.textSize
            if (baseline - namePaint.textSize < -4 || baseline > height + 4) return@forEach
            val text = fitLabel(ns.node)
            buildChipRect(text, ns.x, baseline, namePaint)
            if (intersectsAnyLabel(chipRect)) return@forEach
            if (intersectsAnyNode(chipRect, screens)) return@forEach
            labelRects.add(RectF(chipRect))
            drawChip(canvas, text, ns.x, baseline, namePaint)
        }

        // 关系类型标签：放大后显示，且避开已绘标签与节点
        if (scale >= 1.3f) {
            edgeList.forEachIndexed { index, edge ->
                if (edge.type.isBlank()) return@forEachIndexed
                val fromNode = nodeMap[edge.from] ?: return@forEachIndexed
                val toNode = nodeMap[edge.to] ?: return@forEachIndexed
                val from = (fromNode.x - centerX) * scale + centerX + offsetX
                val fromY = (fromNode.y - centerY) * scale + centerY + offsetY
                val to = (toNode.x - centerX) * scale + centerX + offsetX
                val toY = (toNode.y - centerY) * scale + centerY + offsetY
                val dx = to - from
                val dy = toY - fromY
                val dist = hypot(dx, dy)
                val rFrom = screenRadius(fromNode)
                val rTo = screenRadius(toNode)
                if (dist < (rFrom + rTo) * 1.8f + 18f * density) return@forEachIndexed
                val jitter = ((index % 3) - 1) * 7f * density
                val mx = (from + to) / 2f - dy / dist * jitter
                val my = (fromY + toY) / 2f + dx / dist * jitter
                val baseline = my + edgeLabelPaint.textSize / 3f
                val text = edgeLabelText(edge.type)
                buildChipRect(text, mx, baseline, edgeLabelPaint)
                if (intersectsAnyLabel(chipRect)) return@forEachIndexed
                if (intersectsAnyNode(chipRect, screens)) return@forEachIndexed
                labelRects.add(RectF(chipRect))
                // 关系文案：语义色文字 + 同色系浅底，与中性色的名称卡区分
                val typeColor = colorForType(edge.type)
                val isNeutral = typeColor == neutralColor
                val tint = if (isNeutral) lineColor else typeColor
                edgeLabelPaint.color = tint
                val fill = blendColor(chipFillColor, tint, if (isNeutral) 0f else 0.18f)
                drawChip(
                    canvas, text, mx, baseline, edgeLabelPaint,
                    (fill and 0x00FFFFFF) or (0xF2 shl 24),
                    (tint and 0x00FFFFFF) or (0x80 shl 24)
                )
            }
        }
    }

    private fun handleTap(screenX: Float, screenY: Float) {
        if (nodeList.isEmpty()) return
        val centerX = width / 2f
        val centerY = height / 2f
        nodeList.firstOrNull { node ->
            val x = (node.x - centerX) * scale + centerX + offsetX
            val y = (node.y - centerY) * scale + centerY + offsetY
            val dx = x - screenX
            val dy = y - screenY
            val hitRadius = screenRadius(node) + 9f * density
            dx * dx + dy * dy <= hitRadius * hitRadius
        }?.let { onNodeClick?.invoke(it.name) }
    }

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val target = (scale * detector.scaleFactor).coerceIn(0.4f, 5f)
                val factor = target / scale
                if (factor == 1f) return true
                val focusX = detector.focusX
                val focusY = detector.focusY
                val centerX = width / 2f
                val centerY = height / 2f
                offsetX = focusX - centerX - (focusX - offsetX - centerX) * factor
                offsetY = focusY - centerY - (focusY - offsetY - centerY) * factor
                scale = target
                invalidate()
                return true
            }
        })

    private val tapDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float
            ): Boolean {
                offsetX -= distanceX
                offsetY -= distanceY
                invalidate()
                return true
            }

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                handleTap(e.x, e.y)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val zoomLevel = max(defaultScale, 2f)
                scale = if (abs(scale - zoomLevel) < 0.05f) 1f else zoomLevel
                offsetX = 0f
                offsetY = 0f
                invalidate()
                return true
            }
        })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        if (!scaleDetector.isInProgress) {
            tapDetector.onTouchEvent(event)
        }
        return true
    }
}
