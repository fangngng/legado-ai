package io.legado.app.ui.character

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import io.legado.app.lib.theme.ThemeStore
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 人物关系图：按阵营聚类的力导向布局 + 地图式浏览。
 * 优先以国家/政权分簇，无政权归属时回退到家族/门派/势力；
 * 关系最多的阵营与人物居中，其余阵营排在外环，环绕顺序按簇间连线交叉最少优化，
 * 簇内成员朝向其对外邻居的方向落位，布局后再以同阵营换位进一步减少交叉；
 * 同簇人物以同色底圈标出，无归属信息的自成一簇排在外环；
 * 跨阵营关系线经各自簇质心做贝塞尔捆绑，同一对人物的多条关系合并为一条；
 * 默认以可读比例显示（内容超出时可拖动探索），双击切换全览/放大；
 * 节点名称在屏幕空间绘制、字号固定并自动避让，缩放后不会互相压盖；
 * 关系按语义配色（亲属/师徒/敌对/盟友/主从），点击节点回调
 */
@SuppressLint("ViewConstructor")
class CharacterGraphView(context: Context, attrs: AttributeSet? = null) :
    View(context, attrs) {

    data class Edge(val from: String, val to: String, val type: String)

    data class NodeInput(
        val name: String,
        val faction: String = "",
        val regime: String = ""
    )

    /** 关系分类：综合视图默认隐藏敌对类关系，其余分类只展示命中该语义的关系并重新布局 */
    enum class RelationCategory { ALL, FACTION, FAMILY, ENEMY, MASTER, FRIEND }

    private class Node(val name: String) {
        var degree = 0
        var faction = ""
        var anchorX = 0f
        var anchorY = 0f
        var x = 0f
        var y = 0f
        var radius = 0f
        /** 屏幕空间基准半径与填充色：全览压缩布局后节点仍保持可辨认的大小与对比度 */
        var screenR = 0f
        var tintColor = 0
    }

    private class Cluster(val label: String, val color: Int, val x: Float, val y: Float, val radius: Float)

    /** 绘制用关系线：同一对人物只画一条；跨阵营线经两侧簇质心弯曲，midX/midY 为标签锚点 */
    private class DrawEdge(
        val from: Int,
        val to: Int,
        val label: String,
        val color: Int,
        val curved: Boolean,
        val midX: Float,
        val midY: Float,
        val c1x: Float,
        val c1y: Float,
        val c2x: Float,
        val c2y: Float,
        val minX: Float,
        val minY: Float,
        val maxX: Float,
        val maxY: Float,
        /** 标签卡片半宽（含内边距），布局时预计算避免每帧 measureText */
        val labelHalfW: Float,
        /** 全览主干关系线：跨阵营关系每个节点只保留少量主线，其余放大后显示 */
        val core: Boolean
    )

    /**
     * 关系线绘制批次：同色、空间相邻的一组折线共用一份 Path，按包围盒做视口剔除。
     * 折线在布局阶段一次性按固定容差拍扁，缩放时不再重建路径，放大只减少可见批次数量
     */
    private class EdgeBatch(
        val path: Path,
        val color: Int,
        val alpha: Int,
        val core: Boolean,
        val minX: Float,
        val minY: Float,
        val maxX: Float,
        val maxY: Float
    )

    private var rawInputs: List<NodeInput> = emptyList()
    private var rawEdges: List<Edge> = emptyList()
    private var relationCategory = RelationCategory.ALL
    private var nodeList: List<Node> = emptyList()
    private var edgeList: List<Edge> = emptyList()
    private var nodeMap: Map<String, Node> = emptyMap()
    private var drawEdges: List<DrawEdge> = emptyList()
    private var edgeBatches: List<EdgeBatch> = emptyList()
    private val edgePaintCache = HashMap<Long, Paint>()
    private val flatPtsX = FloatArray(40)
    private val flatPtsY = FloatArray(40)
    private var flatPtsCount = 0
    /** 布局完成后预计算的标签文本/字号/半宽与按度数排序的节点下标，避免每帧重复测量与排序 */
    private var sortedNodeIdx = IntArray(0)
    private var labelTexts: Array<String> = emptyArray()
    private var labelSizes = FloatArray(0)
    private var labelHalfWidths = FloatArray(0)
    private var hubIndex = -1
    private var nodeScreenX = FloatArray(0)
    private var nodeScreenY = FloatArray(0)
    private var nodeScreenR = FloatArray(0)
    private var visibleNodeIdx = IntArray(0)
    private var visibleNodeCount = 0
    /** 屏幕空间均匀网格：可见节点与已放标签按格挂链，标签碰撞检测从 O(N) 降到只看邻近格 */
    private var gridCols = 0
    private var gridRows = 0
    private var nodeGridHeads = IntArray(0)
    private var nodeGridItem = IntArray(0)
    private var nodeGridLink = IntArray(0)
    private var nodeGridCount = 0
    private var labelGridHeads = IntArray(0)
    private var labelGridItem = IntArray(0)
    private var labelGridLink = IntArray(0)
    private var labelGridCount = 0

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

    private val chipRect = RectF()
    private val labelRects = ArrayList<RectF>()

    /** 名称/关系标签小卡片离屏缓存：文字排版只在首次出现时做一次，绘制时直接贴图 */
    private class ChipBitmap(val bitmap: Bitmap, val offsetX: Float, val offsetY: Float)

    private val chipCache = HashMap<String, ChipBitmap>()
    private val chipDrawPaint = Paint()
    private val textWidthCache = HashMap<String, Float>()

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

    /** 阵营簇底圈与标签；配色独立于关系语义色 */
    private val clusterFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val clusterStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val clusterLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 12f * density
        isFakeBoldText = true
    }
    private val factionPalette = intArrayOf(
        0xFF4E8FF7.toInt(),
        0xFF3FB56C.toInt(),
        0xFFE8684A.toInt(),
        0xFF9270CA.toInt(),
        0xFF13A8A8.toInt(),
        0xFFD4A017.toInt(),
        0xFFD94F9E.toInt(),
        0xFF6889B0.toInt()
    )

    /** 阵营名归一：截掉括注/解释，剥掉泛称后缀，「石勒部」含石勒本人时归入该部 */
    private val factionCutChars = "（(，,、/：:·"
    private val factionSuffixes =
        arrayOf("军政团体", "集团", "势力", "宗室", "皇族", "宗亲", "军政")
    private val regimeSuffixes = arrayOf("政权", "朝廷", "王朝", "帝国")
    private val regimeAliases = mapOf(
        "前赵" to "汉赵",
        "汉国" to "汉赵",
        "刘汉" to "汉赵",
        "石赵" to "后赵"
    )
    private val leaderSuffixes = setOf("部", "军", "军团", "集团", "势力", "阵营")
    private val factionColorMap = HashMap<String, Int>()
    private var clusterList: List<Cluster> = emptyList()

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

    /** 去掉括注与泛称后缀，避免同一势力因措辞不同被拆成多簇 */
    private fun normalizeFaction(raw: String): String {
        var label = raw.trim()
        val cutIndex = label.indexOfFirst { it in factionCutChars }
        if (cutIndex > 0) label = label.substring(0, cutIndex).trim()
        var stripped = true
        while (stripped) {
            stripped = false
            for (suffix in factionSuffixes) {
                if (label.length > suffix.length && label.endsWith(suffix)) {
                    label = label.dropLast(suffix.length).trim()
                    stripped = true
                }
            }
        }
        return label
    }

    /** 政权名归一：截掉括注、剥掉「政权/朝廷」等后缀并统一常见别称 */
    private fun normalizeRegime(raw: String): String {
        var label = raw.trim()
        val cutIndex = label.indexOfFirst { it in factionCutChars }
        if (cutIndex > 0) label = label.substring(0, cutIndex).trim()
        var stripped = true
        while (stripped) {
            stripped = false
            for (suffix in regimeSuffixes) {
                if (label.length > suffix.length && label.endsWith(suffix)) {
                    label = label.dropLast(suffix.length).trim()
                    stripped = true
                }
            }
        }
        return regimeAliases[label] ?: label
    }

    fun setData(inputs: List<NodeInput>, edges: List<Edge>) {
        rawInputs = inputs
        rawEdges = edges
        applyData()
    }

    fun setRelationCategory(category: RelationCategory) {
        if (category == relationCategory) return
        relationCategory = category
        if (rawInputs.isNotEmpty()) applyData()
    }

    private fun applyData() {
        // 优先以国家/政权分簇，无政权归属时回退到家族/门派/势力
        val nodes = rawInputs.distinctBy { it.name }.map { input ->
            Node(input.name).apply {
                faction = normalizeRegime(input.regime).ifEmpty { normalizeFaction(input.faction) }
            }
        }
        val factionKeys = nodes.map { it.faction }.filter { it.isNotEmpty() }.toSet()
        nodes.forEach { node ->
            if (node.name.length < 2) return@forEach
            val target = factionKeys.firstOrNull { key ->
                key.length > node.name.length && key.startsWith(node.name) &&
                        key.removePrefix(node.name) in leaderSuffixes
            }
            if (target != null) node.faction = target
        }
        nodeMap = nodes.associateBy { it.name }
        val modeMask = when (relationCategory) {
            RelationCategory.ALL -> 0
            RelationCategory.FACTION -> CAT_FACTION
            RelationCategory.FAMILY -> CAT_FAMILY
            RelationCategory.ENEMY -> CAT_ENEMY
            RelationCategory.MASTER -> CAT_MASTER
            RelationCategory.FRIEND -> CAT_FRIEND
        }
        // 综合视图隐藏敌对类关系；其余分类只保留命中该语义的关系。被过滤的关系不参与布局与度数统计
        edgeList = rawEdges
            .filter { e ->
                if (e.from == e.to || !nodeMap.containsKey(e.from) || !nodeMap.containsKey(e.to)) {
                    return@filter false
                }
                val mask = categoryMask(e.type)
                if (relationCategory == RelationCategory.ALL) {
                    mask and CAT_ENEMY == 0
                } else {
                    mask and modeMask != 0
                }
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
        chipCache.clear()
        rebuildLayout()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildLayout()
        invalidate()
    }

    /** 关系语义分类位掩码：AI 生成的关系文案是自由文本，一条关系可能同时命中多个分类（如「兄弟/政敌」） */
    private fun categoryMask(type: String): Int {
        if (type.isEmpty()) return 0
        var mask = 0
        if (FAMILY_KEYWORDS.any { type.contains(it) }) mask = mask or CAT_FAMILY
        if (ENEMY_KEYWORDS.any { type.contains(it) }) mask = mask or CAT_ENEMY
        if (MASTER_KEYWORDS.any { type.contains(it) }) mask = mask or CAT_MASTER
        if (FRIEND_KEYWORDS.any { type.contains(it) }) mask = mask or CAT_FRIEND
        if (FACTION_KEYWORDS.any { type.contains(it) }) mask = mask or CAT_FACTION
        return mask
    }

    private fun colorForType(type: String): Int {
        val mask = categoryMask(type)
        return when {
            mask and CAT_FAMILY != 0 -> familyColor
            mask and CAT_ENEMY != 0 -> enemyColor
            mask and CAT_MASTER != 0 -> masterColor
            mask and CAT_FRIEND != 0 -> friendColor
            mask and CAT_FACTION != 0 -> serveColor
            else -> neutralColor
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

    /** 圆点在屏幕空间的半径：随度数变化，视图缩放时保持恒定屏幕尺寸（缩小于全览比例时按比例收缩） */
    private fun screenRadius(node: Node): Float = node.screenR * min(1f, scale)

    private fun rebuildLayout() {
        if (nodeList.isEmpty() || width == 0 || height == 0) return
        clusterList = emptyList()
        drawEdges = emptyList()
        edgeBatches = emptyList()
        factionColorMap.clear()
        val n = nodeList.size
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f
        val cy = h / 2f
        val maxDegree = nodeList.maxOf { it.degree }.coerceAtLeast(1)
        val indexOf = HashMap<String, Int>()
        nodeList.forEachIndexed { index, node -> indexOf[node.name] = index }
        // 同一对人物只保留一条绘制用关系线，多类型关系取语义上最有辨识度的类型
        val pairEndpoints = ArrayList<IntArray>()
        val pairTypes = ArrayList<String>()
        val pairPriority = ArrayList<Int>()
        run {
            val pairIndex = HashMap<Long, Int>()
            edgeList.forEach { edge ->
                val ia = indexOf[edge.from] ?: return@forEach
                val ib = indexOf[edge.to] ?: return@forEach
                if (ia == ib) return@forEach
                val lo = min(ia, ib)
                val hi = max(ia, ib)
                val key = (lo.toLong() shl 32) or (hi.toLong() and 0xFFFFFFFFL)
                val priority = relationPriority(edge.type)
                val existing = pairIndex[key]
                if (existing == null) {
                    pairIndex[key] = pairEndpoints.size
                    pairEndpoints.add(intArrayOf(lo, hi))
                    pairTypes.add(edge.type)
                    pairPriority.add(priority)
                } else if (priority > pairPriority[existing]) {
                    pairTypes[existing] = edge.type
                    pairPriority[existing] = priority
                }
            }
        }

        // 全览降噪：跨阵营关系线每个节点只保留最重要的 1 条（按语义优先级与两端度数择优），
        // 其余跨阵营线在放大后显示，避免大量横跨整图的长线淹没图谱；簇内关系不受影响
        val coreEdge = BooleanArray(pairEndpoints.size) { true }
        run {
            val crossIds = ArrayList<Int>()
            for (i in pairEndpoints.indices) {
                val a = nodeList[pairEndpoints[i][0]]
                val b = nodeList[pairEndpoints[i][1]]
                if (a.faction != b.faction) {
                    coreEdge[i] = false
                    crossIds.add(i)
                }
            }
            if (crossIds.isNotEmpty()) {
                val used = IntArray(n)
                crossIds.sortWith(
                    compareByDescending<Int> { pairPriority[it] }
                        .thenByDescending {
                            val a = nodeList[pairEndpoints[it][0]]
                            val b = nodeList[pairEndpoints[it][1]]
                            min(a.degree, b.degree)
                        }
                        .thenByDescending {
                            val a = nodeList[pairEndpoints[it][0]]
                            val b = nodeList[pairEndpoints[it][1]]
                            max(a.degree, b.degree)
                        }
                )
                for (id in crossIds) {
                    val ia = pairEndpoints[id][0]
                    val ib = pairEndpoints[id][1]
                    if (used[ia] >= CORE_CROSS_LIMIT || used[ib] >= CORE_CROSS_LIMIT) continue
                    used[ia]++
                    used[ib]++
                    coreEdge[id] = true
                }
            }
        }

        if (n == 1) {
            val node = nodeList[0]
            node.x = cx
            node.y = cy
            node.radius = 14 * density
            node.screenR = 14 * density
            node.tintColor = blendColor(fillColor, accentColor, 0.22f)
            defaultScale = 1f
            prepareDrawCache()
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

        // 阵营分簇：关系最多的阵营与人物居中，其余阵营（含无归属组）排在外环，
        // 环绕顺序按簇间连线的交叉数与弦长爬山优化，减少长距离连线交叉
        val factionGroups = nodeList.groupBy { it.faction }
        val namedFactions = factionGroups.keys
            .filter { it.isNotEmpty() }
            .sortedWith(
                compareByDescending<String> { f -> factionGroups[f]?.sumOf { it.degree } ?: 0 }
                    .thenByDescending { f -> factionGroups[f]?.size ?: 0 }
                    .thenBy { it }
            )
        namedFactions.forEachIndexed { index, faction ->
            factionColorMap[faction] = factionPalette[index % factionPalette.size]
        }
        val blankMembers = factionGroups[""].orEmpty()
        var centerHub: Node? = null
        val factionAnchorX = HashMap<String, Float>()
        val factionAnchorY = HashMap<String, Float>()
        if (namedFactions.isEmpty()) {
            blankMembers.forEach { node ->
                node.anchorX = cx
                node.anchorY = cy
            }
        } else {
            val centerFactionKey = namedFactions[0]
            val centerMembers = factionGroups[centerFactionKey].orEmpty()
            centerHub = centerMembers.maxWithOrNull(
                compareBy<Node> { it.degree }.thenByDescending { it.name }
            )
            centerMembers.forEach { node ->
                node.anchorX = cx
                node.anchorY = cy
            }
            factionAnchorX[centerFactionKey] = cx
            factionAnchorY[centerFactionKey] = cy
            val outerKeys = ArrayList<String>()
            namedFactions.drop(1).forEach { outerKeys.add(it) }
            if (blankMembers.isNotEmpty()) outerKeys.add("")
            if (outerKeys.isNotEmpty()) {
                placeFactionsOnRing(
                    outerKeys, factionGroups, pairEndpoints, centerFactionKey,
                    cx, cy, factionAnchorX, factionAnchorY
                )
            }
        }
        val centerFaction = centerHub?.faction
        // 簇内种子：有对外连线的成员朝向对应邻居簇的方向落位，其余成员围绕锚点螺旋填充
        if (namedFactions.isNotEmpty()) {
            val adjacency = HashMap<Int, MutableList<Int>>()
            pairEndpoints.forEach { pair ->
                adjacency.getOrPut(pair[0]) { mutableListOf() }.add(pair[1])
                adjacency.getOrPut(pair[1]) { mutableListOf() }.add(pair[0])
            }
            factionGroups.forEach { (faction, members) ->
                val ax = factionAnchorX[faction] ?: cx
                val ay = factionAnchorY[faction] ?: cy
                val groupRadius = estimatedGroupRadius(members.size)
                val orderedMembers = members.sortedWith(
                    compareByDescending<Node> { it.degree }.thenBy { it.name }
                )
                val aimAngle = HashMap<Node, Float>()
                orderedMembers.forEach { node ->
                    val nodeIdx = indexOf[node.name] ?: return@forEach
                    var vx = 0f
                    var vy = 0f
                    var cnt = 0
                    adjacency[nodeIdx]?.forEach { otherIdx ->
                        val other = nodeList[otherIdx]
                        if (other.faction != faction) {
                            val ox = factionAnchorX[other.faction] ?: cx
                            val oy = factionAnchorY[other.faction] ?: cy
                            val dx = ox - ax
                            val dy = oy - ay
                            val d = hypot(dx, dy)
                            if (d > 0.01f) {
                                vx += dx / d
                                vy += dy / d
                                cnt++
                            }
                        }
                    }
                    if (cnt > 0 && node !== centerHub) aimAngle[node] = atan2(vy, vx)
                }
                val withAim = orderedMembers
                    .filter { aimAngle.containsKey(it) }
                    .sortedWith(
                        compareBy<Node> { aimAngle[it] ?: 0f }
                            .thenByDescending { it.degree }
                            .thenBy { it.name }
                    )
                val noAim = orderedMembers.filter { !aimAngle.containsKey(it) }
                withAim.forEachIndexed { index, node ->
                    val angle = aimAngle[node] ?: 0f
                    val layer = index % 2
                    val jitter = (index / 2) * 0.06f - 0.03f
                    val r = groupRadius * if (layer == 0) 0.58f else 0.34f
                    node.x = ax + (r * cos(angle + jitter)).toFloat()
                    node.y = ay + (r * sin(angle + jitter)).toFloat()
                }
                var innerIdx = 0
                noAim.forEach { node ->
                    if (node === centerHub) {
                        node.x = ax
                        node.y = ay
                        return@forEach
                    }
                    val angle = innerIdx * 2.399963f
                    val r = min(
                        groupRadius * 0.30f,
                        idealDist * 0.30f * sqrt((innerIdx + 1).toFloat())
                    )
                    node.x = ax + (r * cos(angle)).toFloat()
                    node.y = ay + (r * sin(angle)).toFloat()
                    innerIdx++
                }
            }
        }

        // 力导向迭代（斥力 + 边拉力 + 锚点引力）：斥力只算网格相邻单元内的节点对，
        // 远处斥力相对锚点引力可忽略，人物多时复杂度从 O(n²) 降到近似线性
        val iterations = when {
            n <= 40 -> 320
            n <= 110 -> 240
            n <= 200 -> 130
            n <= 320 -> 80
            else -> 55
        }
        var temperature = min(w, h) / 5f
        val cooling = temperature / iterations
        val dispX = FloatArray(n)
        val dispY = FloatArray(n)
        val edgeFrom = IntArray(edgeList.size)
        val edgeTo = IntArray(edgeList.size)
        var usedEdgeCount = 0
        edgeList.forEach { edge ->
            val ia = indexOf[edge.from]
            val ib = indexOf[edge.to]
            if (ia != null && ib != null && ia != ib) {
                edgeFrom[usedEdgeCount] = ia
                edgeTo[usedEdgeCount] = ib
                usedEdgeCount++
            }
        }
        val idealDistSq = idealDist * idealDist
        val repelScale = if (namedFactions.isEmpty()) 1f else 0.05f
        val repCellSize = max(2f * idealDist, 1f)
        val invRepCell = 1f / repCellSize
        val repCellX = IntArray(n)
        val repCellY = IntArray(n)
        val repNext = IntArray(n)
        repeat(iterations) {
            dispX.fill(0f)
            dispY.fill(0f)
            var minCx = Int.MAX_VALUE
            var maxCx = Int.MIN_VALUE
            var minCy = Int.MAX_VALUE
            var maxCy = Int.MIN_VALUE
            for (i in 0 until n) {
                val node = nodeList[i]
                val gx = floor(node.x * invRepCell).toInt()
                val gy = floor(node.y * invRepCell).toInt()
                repCellX[i] = gx
                repCellY[i] = gy
                if (gx < minCx) minCx = gx
                if (gx > maxCx) maxCx = gx
                if (gy < minCy) minCy = gy
                if (gy > maxCy) maxCy = gy
            }
            val cols = maxCx - minCx + 1
            val rows = maxCy - minCy + 1
            val head = IntArray(cols * rows) { -1 }
            for (i in 0 until n) {
                val c = (repCellY[i] - minCy) * cols + (repCellX[i] - minCx)
                repNext[i] = head[c]
                head[c] = i
            }
            for (i in 0 until n) {
                val a = nodeList[i]
                val ax = repCellX[i] - minCx
                val ay = repCellY[i] - minCy
                val y0 = max(0, ay - 1)
                val y1 = min(rows - 1, ay + 1)
                val x0 = max(0, ax - 1)
                val x1 = min(cols - 1, ax + 1)
                for (gy in y0..y1) {
                    val rowBase = gy * cols
                    for (gx in x0..x1) {
                        var j = head[rowBase + gx]
                        while (j != -1) {
                            if (j > i) {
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
                                val repel = when {
                                    namedFactions.isEmpty() -> 1.25f
                                    a.faction == b.faction -> 0.9f
                                    else -> 1.2f
                                }
                                val force = idealDistSq / d * repel * repelScale
                                dx = dx / d * force
                                dy = dy / d * force
                                dispX[i] += dx
                                dispY[i] += dy
                                dispX[j] -= dx
                                dispY[j] -= dy
                            }
                            j = repNext[j]
                        }
                    }
                }
            }
            for (e in 0 until usedEdgeCount) {
                val ia = edgeFrom[e]
                val ib = edgeTo[e]
                val a = nodeList[ia]
                val b = nodeList[ib]
                var dx = a.x - b.x
                var dy = a.y - b.y
                val d = sqrt(dx * dx + dy * dy).coerceAtLeast(0.05f)
                // 温和的线性弹簧：只轻微拉近被拉长的关系，避免跨阵营连线把各簇拽成一团
                val force = if (namedFactions.isEmpty()) {
                    d * d / idealDist
                } else {
                    (d - idealDist).coerceAtLeast(0f) * 0.02f
                }
                dx = dx / d * force
                dy = dy / d * force
                dispX[ia] -= dx
                dispY[ia] -= dy
                dispX[ib] += dx
                dispY[ib] += dy
            }
            for (i in 0 until n) {
                val node = nodeList[i]
                if (node === centerHub) {
                    // 中心人物始终钉在圆心，避免被连线拉偏
                    node.x = node.anchorX
                    node.y = node.anchorY
                    continue
                }
                val gravity = when {
                    namedFactions.isEmpty() -> 0.02f
                    node.faction.isEmpty() -> 0.3f
                    else -> 0.6f
                }
                dispX[i] += (node.anchorX - node.x) * gravity
                dispY[i] += (node.anchorY - node.y) * gravity
                val len = hypot(dispX[i], dispY[i])
                if (len > 0.001f) {
                    val step = min(len, temperature)
                    node.x = (node.x + dispX[i] / len * step).coerceIn(-w, 2 * w)
                    node.y = (node.y + dispY[i] / len * step).coerceIn(-h, 2 * h)
                }
            }
            temperature = (temperature - cooling).coerceAtLeast(0.6f)
        }

        // 防重叠：按节点半径保持最小间距（纵向额外留出标签空间），网格只查邻近单元
        val rawRadii = FloatArray(n) { rawRadius(nodeList[it], maxDegree) }
        var maxRawRadius = 0f
        rawRadii.forEach { if (it > maxRawRadius) maxRawRadius = it }
        val collCellSize = (2f * maxRawRadius + 24f * density).coerceAtLeast(1f)
        val invCollCell = 1f / collCellSize
        val collCellX = IntArray(n)
        val collCellY = IntArray(n)
        val collNext = IntArray(n)
        val maxCollisionIter = when {
            n <= 140 -> 120
            n <= 300 -> 80
            else -> 50
        }
        var collisionIter = 0
        var moved = true
        while (moved && collisionIter < maxCollisionIter) {
            moved = false
            var minCx = Int.MAX_VALUE
            var maxCx = Int.MIN_VALUE
            var minCy = Int.MAX_VALUE
            var maxCy = Int.MIN_VALUE
            for (i in 0 until n) {
                val node = nodeList[i]
                val gx = floor(node.x * invCollCell).toInt()
                val gy = floor(node.y * invCollCell).toInt()
                collCellX[i] = gx
                collCellY[i] = gy
                if (gx < minCx) minCx = gx
                if (gx > maxCx) maxCx = gx
                if (gy < minCy) minCy = gy
                if (gy > maxCy) maxCy = gy
            }
            val cols = maxCx - minCx + 1
            val rows = maxCy - minCy + 1
            val head = IntArray(cols * rows) { -1 }
            for (i in 0 until n) {
                val c = (collCellY[i] - minCy) * cols + (collCellX[i] - minCx)
                collNext[i] = head[c]
                head[c] = i
            }
            for (i in 0 until n) {
                val a = nodeList[i]
                val ax = collCellX[i] - minCx
                val ay = collCellY[i] - minCy
                val y0 = max(0, ay - 1)
                val y1 = min(rows - 1, ay + 1)
                val x0 = max(0, ax - 1)
                val x1 = min(cols - 1, ax + 1)
                for (gy in y0..y1) {
                    val rowBase = gy * cols
                    for (gx in x0..x1) {
                        var j = head[rowBase + gx]
                        while (j != -1) {
                            if (j > i) {
                                val b = nodeList[j]
                                var dx = a.x - b.x
                                var dy = a.y - b.y
                                var required = rawRadii[i] + rawRadii[j] + 14f * density
                                if (abs(dy) > abs(dx)) required += 10f * density
                                val d2 = dx * dx + dy * dy
                                if (d2 < required * required) {
                                    var d = sqrt(d2)
                                    if (d < 0.01f) {
                                        dx = 0.1f * (i - j)
                                        dy = 0.1f
                                        d = hypot(dx, dy)
                                    }
                                    val ux = dx / d
                                    val uy = dy / d
                                    if (a === centerHub) {
                                        b.x -= ux * (required - d)
                                        b.y -= uy * (required - d)
                                    } else if (b === centerHub) {
                                        a.x += ux * (required - d)
                                        a.y += uy * (required - d)
                                    } else {
                                        val push = (required - d) / 2f
                                        a.x += ux * push
                                        a.y += uy * push
                                        b.x -= ux * push
                                        b.y -= uy * push
                                    }
                                    moved = true
                                }
                            }
                            j = collNext[j]
                        }
                    }
                }
            }
            collisionIter++
        }

        // 阵营簇分离：重叠的簇沿中心连线整体推开，保证阵营区域界限清晰
        repeat(4) {
            val clusters = buildClusters(maxDegree)
            for (i in clusters.indices) {
                for (j in i + 1 until clusters.size) {
                    val a = clusters[i]
                    val b = clusters[j]
                    val dx = a.x - b.x
                    val dy = a.y - b.y
                    val d = hypot(dx, dy).coerceAtLeast(0.05f)
                    val required = a.radius + b.radius + 4f * density
                    if (d >= required) continue
                    val ux = dx / d
                    val uy = dy / d
                    val aPinned = a.label == centerFaction
                    val bPinned = b.label == centerFaction
                    val pushA: Float
                    val pushB: Float
                    if (aPinned && !bPinned) {
                        pushA = 0f
                        pushB = required - d
                    } else if (bPinned && !aPinned) {
                        pushA = required - d
                        pushB = 0f
                    } else {
                        pushA = (required - d) / 2f
                        pushB = pushA
                    }
                    if (pushA != 0f) {
                        factionGroups[a.label]?.forEach { node ->
                            node.x += ux * pushA
                            node.y += uy * pushA
                        }
                    }
                    if (pushB != 0f) {
                        factionGroups[b.label]?.forEach { node ->
                            node.x -= ux * pushB
                            node.y -= uy * pushB
                        }
                    }
                }
            }
        }

        // 交叉后优化：同阵营内节点换位，进一步减少连线交叉
        optimizeCrossingsBySwaps(pairEndpoints, centerHub)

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
        val clusters = buildClusters(maxDegree)
        clusters.forEach { cluster ->
            minX = min(minX, cluster.x - cluster.radius)
            maxX = max(maxX, cluster.x + cluster.radius)
            minY = min(minY, cluster.y - cluster.radius)
            maxY = max(maxY, cluster.y + cluster.radius)
        }
        val pad = 8f * density
        val contentW = (maxX - minX).coerceAtLeast(1f)
        val contentH = (maxY - minY).coerceAtLeast(1f)
        val fit = min((w - 2 * pad) / contentW, (h - 2 * pad) / contentH)
            .coerceIn(0.01f, 1.6f)
        val shiftX = (w - contentW * fit) / 2f - minX * fit
        val shiftY = (h - contentH * fit) / 2f - minY * fit
        nodeList.forEach { node ->
            node.x = node.x * fit + shiftX
            node.y = node.y * fit + shiftY
            node.radius = rawRadius(node, maxDegree) * fit
            node.screenR = (3.8f + 4.6f * node.degree / maxDegree) * density
            node.tintColor = blendColor(fillColor, factionColorMap[node.faction] ?: accentColor, 0.22f)
        }
        clusterList = clusters.map { cluster ->
            Cluster(
                cluster.label,
                cluster.color,
                cluster.x * fit + shiftX,
                cluster.y * fit + shiftY,
                cluster.radius * fit
            )
        }
        // 关系线绘制数据：同阵营直连，跨阵营经各自簇质心做三次贝塞尔捆绑
        val centroids = HashMap<String, FloatArray>()
        factionGroups.forEach { (faction, members) ->
            var sx = 0f
            var sy = 0f
            members.forEach { node ->
                sx += node.x
                sy += node.y
            }
            centroids[faction] = floatArrayOf(sx / members.size, sy / members.size)
        }
        val builtEdges = ArrayList<DrawEdge>(pairEndpoints.size)
        for (index in pairEndpoints.indices) {
            val pair = pairEndpoints[index]
            val fromNode = nodeList[pair[0]]
            val toNode = nodeList[pair[1]]
            val type = pairTypes[index]
            val color = colorForType(type)
            val ca = centroids[fromNode.faction]
            val cb = centroids[toNode.faction]
            val curved = fromNode.faction != toNode.faction && ca != null && cb != null
            val midX: Float
            val midY: Float
            val c1x: Float
            val c1y: Float
            val c2x: Float
            val c2y: Float
            if (curved) {
                c1x = ca!![0]
                c1y = ca[1]
                c2x = cb!![0]
                c2y = cb[1]
                // 三次贝塞尔在 t=0.5 处的坐标
                midX = 0.125f * fromNode.x + 0.375f * c1x + 0.375f * c2x + 0.125f * toNode.x
                midY = 0.125f * fromNode.y + 0.375f * c1y + 0.375f * c2y + 0.125f * toNode.y
            } else {
                c1x = 0f
                c1y = 0f
                c2x = 0f
                c2y = 0f
                midX = (fromNode.x + toNode.x) / 2f
                midY = (fromNode.y + toNode.y) / 2f
            }
            // 精确包围盒（含三次贝塞尔极值点），放大时用于剔除视口外关系线
            var minX = min(fromNode.x, toNode.x)
            var maxX = max(fromNode.x, toNode.x)
            var minY = min(fromNode.y, toNode.y)
            var maxY = max(fromNode.y, toNode.y)
            if (curved) {
                for (axis in 0 until 2) {
                    val p0 = if (axis == 0) fromNode.x else fromNode.y
                    val p1 = if (axis == 0) c1x else c1y
                    val p2 = if (axis == 0) c2x else c2y
                    val p3 = if (axis == 0) toNode.x else toNode.y
                    val qa = p3 - 3f * p2 + 3f * p1 - p0
                    val qb = 2f * (p2 - 2f * p1 + p0)
                    val qc = p1 - p0
                    for (rootIdx in 0 until 2) {
                        val t: Float
                        if (abs(qa) < 1e-6f) {
                            if (rootIdx > 0 || abs(qb) < 1e-6f) continue
                            t = -qc / qb
                        } else {
                            val disc = qb * qb - 4f * qa * qc
                            if (disc < 0f) continue
                            val sq = sqrt(disc)
                            t = if (rootIdx == 0) (-qb + sq) / (2f * qa) else (-qb - sq) / (2f * qa)
                        }
                        if (t <= 0f || t >= 1f) continue
                        val mt = 1f - t
                        val value = mt * mt * mt * p0 + 3f * mt * mt * t * p1 +
                            3f * mt * t * t * p2 + t * t * t * p3
                        if (axis == 0) {
                            if (value < minX) minX = value
                            if (value > maxX) maxX = value
                        } else {
                            if (value < minY) minY = value
                            if (value > maxY) maxY = value
                        }
                    }
                }
            }
            val label = edgeLabelText(type)
            val labelHalfW = textWidthCache.getOrPut(label) {
                edgeLabelPaint.measureText(label) / 2f + 3.5f * density
            }
            builtEdges.add(
                DrawEdge(
                    pair[0], pair[1], label, color, curved, midX, midY,
                    c1x, c1y, c2x, c2y, minX, minY, maxX, maxY, labelHalfW, coreEdge[index]
                )
            )
        }
        drawEdges = builtEdges
        buildEdgeBatches()
        prepareDrawCache()
        // 默认优先整图全览；仅当全览比例过小（超大图）时才放大到可读尺寸
        defaultScale = (0.15f / fit).coerceIn(1f, 5f)
        resetTransform()
    }

    /** 把关系线按颜色与空间相邻关系打包成折线 Path 批次，供 onDraw 直接 drawPath 并做包围盒剔除 */
    private fun buildEdgeBatches() {
        val total = drawEdges.size
        if (total == 0) {
            edgeBatches = emptyList()
            return
        }
        val byStyle = HashMap<Long, ArrayList<Int>>()
        for (i in 0 until total) {
            val edge = drawEdges[i]
            val key = (edge.color.toLong() shl 32) or
                    ((if (edge.core) 1L else 0L) shl 16) or
                    (if (edge.curved) CROSS_EDGE_ALPHA.toLong() else EDGE_ALPHA.toLong())
            byStyle.getOrPut(key) { ArrayList() }.add(i)
        }
        val batches = ArrayList<EdgeBatch>()
        for (ids in byStyle.values) {
            val sample = drawEdges[ids[0]]
            val alpha = if (sample.curved) CROSS_EDGE_ALPHA else EDGE_ALPHA
            val pending = ArrayList<List<Int>>()
            pending.add(ids)
            while (pending.isNotEmpty()) {
                val group = pending.removeAt(pending.size - 1)
                if (group.size <= EDGE_BATCH_MAX_EDGES) {
                    batches.add(buildEdgeBatch(sample.color, alpha, sample.core, group))
                    continue
                }
                // 沿跨度更大的包围盒轴中位二分，保证每个批次包围盒紧凑，放大时整批剔除
                var minX = Float.MAX_VALUE
                var maxX = -Float.MAX_VALUE
                var minY = Float.MAX_VALUE
                var maxY = -Float.MAX_VALUE
                for (id in group) {
                    val edge = drawEdges[id]
                    if (edge.minX < minX) minX = edge.minX
                    if (edge.maxX > maxX) maxX = edge.maxX
                    if (edge.minY < minY) minY = edge.minY
                    if (edge.maxY > maxY) maxY = edge.maxY
                }
                val sorted = if (maxX - minX >= maxY - minY) {
                    group.sortedBy { (drawEdges[it].minX + drawEdges[it].maxX) * 0.5f }
                } else {
                    group.sortedBy { (drawEdges[it].minY + drawEdges[it].maxY) * 0.5f }
                }
                val half = sorted.size / 2
                pending.add(sorted.subList(0, half))
                pending.add(sorted.subList(half, sorted.size))
            }
        }
        edgeBatches = batches
    }

    /** 单个批次：把组内每条关系线拍扁为折线后追加进同一份 Path，并累计包围盒 */
    private fun buildEdgeBatch(color: Int, alpha: Int, core: Boolean, ids: List<Int>): EdgeBatch {
        val path = Path()
        var minX = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (id in ids) {
            val edge = drawEdges[id]
            if (edge.minX < minX) minX = edge.minX
            if (edge.maxX > maxX) maxX = edge.maxX
            if (edge.minY < minY) minY = edge.minY
            if (edge.maxY > maxY) maxY = edge.maxY
            val fromNode = nodeList[edge.from]
            val toNode = nodeList[edge.to]
            flatPtsX[0] = fromNode.x
            flatPtsY[0] = fromNode.y
            flatPtsCount = 1
            if (edge.curved) {
                flattenCubic(
                    fromNode.x, fromNode.y, edge.c1x, edge.c1y,
                    edge.c2x, edge.c2y, toNode.x, toNode.y,
                    EDGE_FLATTEN_TOL, 0
                )
            } else {
                flatPtsX[1] = toNode.x
                flatPtsY[1] = toNode.y
                flatPtsCount = 2
            }
            path.moveTo(flatPtsX[0], flatPtsY[0])
            for (i in 1 until flatPtsCount) {
                path.lineTo(flatPtsX[i], flatPtsY[i])
            }
        }
        return EdgeBatch(path, color, alpha, core, minX, minY, maxX, maxY)
    }

    /** 自适应细分三次贝塞尔为折线点列（结果追加到 flatPts 缓冲）；容差为布局坐标单位 */
    private fun flattenCubic(
        x0: Float, y0: Float, x1: Float, y1: Float,
        x2: Float, y2: Float, x3: Float, y3: Float,
        tol: Float, depth: Int
    ) {
        val dx = x3 - x0
        val dy = y3 - y0
        val d1 = abs((x1 - x0) * dy - (y1 - y0) * dx)
        val d2 = abs((x2 - x0) * dy - (y2 - y0) * dx)
        if (depth >= EDGE_FLATTEN_MAX_DEPTH || (d1 + d2) <= tol * hypot(dx, dy)) {
            flatPtsX[flatPtsCount] = x3
            flatPtsY[flatPtsCount] = y3
            flatPtsCount++
            return
        }
        val x01 = (x0 + x1) * 0.5f
        val y01 = (y0 + y1) * 0.5f
        val x12 = (x1 + x2) * 0.5f
        val y12 = (y1 + y2) * 0.5f
        val x23 = (x2 + x3) * 0.5f
        val y23 = (y2 + y3) * 0.5f
        val x012 = (x01 + x12) * 0.5f
        val y012 = (y01 + y12) * 0.5f
        val x123 = (x12 + x23) * 0.5f
        val y123 = (y12 + y23) * 0.5f
        val xm = (x012 + x123) * 0.5f
        val ym = (y012 + y123) * 0.5f
        flattenCubic(x0, y0, x01, y01, x012, y012, xm, ym, tol, depth + 1)
        flattenCubic(xm, ym, x123, y123, x23, y23, x3, y3, tol, depth + 1)
    }

    /** 布局完成后预计算标签文本/字号/半宽及按度数排序的节点下标，避免每帧重复测量与排序 */
    private fun prepareDrawCache() {
        val n = nodeList.size
        val maxDegreeValue = nodeList.maxOfOrNull { it.degree }?.coerceAtLeast(1) ?: 1
        var bestIdx = -1
        for (i in 0 until n) {
            if (bestIdx == -1) {
                bestIdx = i
            } else {
                val node = nodeList[i]
                val best = nodeList[bestIdx]
                if (node.degree > best.degree ||
                    (node.degree == best.degree && node.name > best.name)
                ) {
                    bestIdx = i
                }
            }
        }
        hubIndex = bestIdx
        sortedNodeIdx = IntArray(n) { it }.sortedByDescending { nodeList[it].degree }.toIntArray()
        labelTexts = Array(n) { fitLabel(nodeList[it]) }
        labelSizes = FloatArray(n) { nameTextSize(nodeList[it], maxDegreeValue) }
        labelHalfWidths = FloatArray(n)
        for (i in 0 until n) {
            namePaint.textSize = labelSizes[i]
            labelHalfWidths[i] = namePaint.measureText(labelTexts[i]) / 2f + 3.5f * density
        }
        nodeScreenX = FloatArray(n)
        nodeScreenY = FloatArray(n)
        nodeScreenR = FloatArray(n)
        visibleNodeIdx = IntArray(n)
        visibleNodeCount = 0
    }

    /** 估算簇占据半径（px 经验值），用于外环排布与簇内种子半径 */
    private fun estimatedGroupRadius(size: Int): Float =
        if (size <= 1) 34f * density else (22f + 24f * sqrt(size.toFloat())) * density

    /** 关系语义优先级：同一对人物有多条不同关系时取最有辨识度的一条绘制 */
    private fun relationPriority(type: String): Int {
        val mask = categoryMask(type)
        return when {
            mask and CAT_FAMILY != 0 -> 5
            mask and CAT_ENEMY != 0 -> 4
            mask and CAT_MASTER != 0 -> 3
            mask and CAT_FRIEND != 0 -> 2
            mask and CAT_FACTION != 0 -> 1
            else -> 0
        }
    }

    /** 半径为 radius 的簇在外环上所占的角宽 */
    private fun arcWidth(radius: Float, ringRadius: Float, gap: Float): Float =
        2f * asin(min(1f, (radius + gap / 2f) / ringRadius))

    /**
     * 将其余阵营（含无归属组）排到以中心阵营为圆心的外环上：
     * 先用贪心确定初始环绕顺序，再以两两交换爬山，使簇间连线交叉、弦长
     * 与跨越的中心辐条数最少
     */
    private fun placeFactionsOnRing(
        outerKeys: List<String>,
        factionGroups: Map<String, List<Node>>,
        pairEndpoints: List<IntArray>,
        centerFaction: String,
        cx: Float,
        cy: Float,
        factionAnchorX: HashMap<String, Float>,
        factionAnchorY: HashMap<String, Float>
    ) {
        val count = outerKeys.size
        val outerIndex = HashMap<String, Int>()
        outerKeys.forEachIndexed { index, key -> outerIndex[key] = index }
        val radii = FloatArray(count) {
            estimatedGroupRadius(factionGroups[outerKeys[it]]?.size ?: 1)
        }
        val weights = Array(count) { IntArray(count) }
        val centerWeights = IntArray(count)
        pairEndpoints.forEach { pair ->
            val fa = nodeList[pair[0]].faction
            val fb = nodeList[pair[1]].faction
            if (fa == fb) return@forEach
            if (fa == centerFaction) {
                outerIndex[fb]?.let { centerWeights[it]++ }
            } else if (fb == centerFaction) {
                outerIndex[fa]?.let { centerWeights[it]++ }
            } else {
                val ia = outerIndex[fa]
                val ib = outerIndex[fb]
                if (ia != null && ib != null) {
                    weights[ia][ib]++
                    weights[ib][ia]++
                }
            }
        }
        val pairA = ArrayList<Int>()
        val pairB = ArrayList<Int>()
        val pairW = ArrayList<Int>()
        for (i in 0 until count) {
            for (j in i + 1 until count) {
                val weight = weights[i][j]
                if (weight > 0) {
                    pairA.add(i)
                    pairB.add(j)
                    pairW.add(weight)
                }
            }
        }
        // 初始顺序：从成员最多的簇出发，依次选与末尾簇及已放置簇连接最紧密的簇
        val order = IntArray(count)
        val placed = BooleanArray(count)
        val connectionSum = IntArray(count)
        var firstIndex = 0
        var largestSize = -1
        for (i in 0 until count) {
            val size = factionGroups[outerKeys[i]]?.size ?: 0
            if (size > largestSize) {
                largestSize = size
                firstIndex = i
            }
        }
        order[0] = firstIndex
        placed[firstIndex] = true
        for (cand in 0 until count) connectionSum[cand] = weights[cand][firstIndex]
        var lastPlaced = firstIndex
        for (pos in 1 until count) {
            var best = 0
            var bestScore = -1f
            for (cand in 0 until count) {
                if (placed[cand]) continue
                val score = weights[cand][lastPlaced] * 3f + connectionSum[cand] * 0.5f
                if (score > bestScore) {
                    bestScore = score
                    best = cand
                }
            }
            order[pos] = best
            placed[best] = true
            for (cand in 0 until count) {
                if (!placed[cand]) connectionSum[cand] += weights[cand][best]
            }
            lastPlaced = best
        }
        if (count in 3..64 && pairA.isNotEmpty()) {
            val pairCount = pairA.size
            // 簇对很多的大图跳过 O(簇对²) 的交叉项，只保留弦长与辐条代价，避免布局耗时失控
            val withCrossing = pairCount <= 90
            var currentCost = orderCost(order, pairA, pairB, pairW, centerWeights, withCrossing)
            var passes = 0
            var improved = true
            val costUnits = pairCount.toLong() * (if (withCrossing) pairCount + count else count)
            val unitBudget = if (withCrossing) 8_000_000L else 2_500_000L
            var unitsUsed = costUnits
            var budgetHit = false
            while (improved && passes < 24 && !budgetHit) {
                improved = false
                for (i in 0 until count) {
                    for (j in i + 1 until count) {
                        if (unitsUsed + costUnits > unitBudget) {
                            budgetHit = true
                            break
                        }
                        val tmp = order[i]
                        order[i] = order[j]
                        order[j] = tmp
                        val cost =
                            orderCost(order, pairA, pairB, pairW, centerWeights, withCrossing)
                        unitsUsed += costUnits
                        if (cost < currentCost - 1e-3f) {
                            currentCost = cost
                            improved = true
                        } else {
                            order[j] = order[i]
                            order[i] = tmp
                        }
                    }
                    if (budgetHit) break
                }
                passes++
            }
        }
        // 外环半径：相邻簇之间留出 gap，且所有簇的角宽之和不超过整圈
        val gap = 12f * density
        val centerRadius = estimatedGroupRadius(factionGroups[centerFaction]?.size ?: 1)
        var maxRadius = 0f
        radii.forEach { if (it > maxRadius) maxRadius = it }
        var ringRadius = maxRadius + centerRadius + gap
        val fullAngle = (2.0 * Math.PI).toFloat()
        var guard = 0
        while (guard < 100) {
            var sum = 0f
            for (i in 0 until count) sum += arcWidth(radii[i], ringRadius, gap)
            if (sum <= fullAngle) break
            ringRadius *= 1.04f
            guard++
        }
        var sum = 0f
        for (i in 0 until count) sum += arcWidth(radii[i], ringRadius, gap)
        var acc = 0f
        for (pos in 0 until count) {
            val key = outerKeys[order[pos]]
            val width = arcWidth(radii[order[pos]], ringRadius, gap) / sum * fullAngle
            val angle = (-Math.PI / 2 + acc + width / 2f).toFloat()
            acc += width
            val ax = cx + (ringRadius * cos(angle)).toFloat()
            val ay = cy + (ringRadius * sin(angle)).toFloat()
            factionAnchorX[key] = ax
            factionAnchorY[key] = ay
            factionGroups[key]?.forEach { node ->
                node.anchorX = ax
                node.anchorY = ay
            }
        }
    }

    /** 环绕顺序代价：簇间弦长 + 跨越的中心辐条数 + 弦与弦交叉（端点交错） */
    private fun orderCost(
        order: IntArray,
        pairA: List<Int>,
        pairB: List<Int>,
        pairW: List<Int>,
        centerWeights: IntArray,
        withCrossing: Boolean = true
    ): Float {
        val count = order.size
        val pos = IntArray(count)
        for (index in 0 until count) pos[order[index]] = index
        var cost = 0f
        val pairCount = pairA.size
        for (p in 0 until pairCount) {
            val i = pairA[p]
            val j = pairB[p]
            val weight = pairW[p].toFloat()
            var pi = pos[i]
            var pj = pos[j]
            var d = abs(pi - pj)
            if (d > count / 2) d = count - d
            cost += weight * d
            if (pi > pj) {
                val t = pi
                pi = pj
                pj = t
            }
            var spokes = 0
            if (pj - pi <= count / 2) {
                for (k in pi + 1 until pj) spokes += centerWeights[order[k]]
            } else {
                for (k in pj + 1 until count) spokes += centerWeights[order[k]]
                for (k in 0 until pi) spokes += centerWeights[order[k]]
            }
            cost += weight * spokes * 0.5f
        }
        if (!withCrossing) return cost
        for (a in 0 until pairCount) {
            val i = pairA[a]
            val j = pairB[a]
            var ia = pos[i]
            var ja = pos[j]
            if (ia > ja) {
                val t = ia
                ia = ja
                ja = t
            }
            val w1 = pairW[a]
            for (b in a + 1 until pairCount) {
                val k = pairA[b]
                val l = pairB[b]
                if (k == i || k == j || l == i || l == j) continue
                val ik = pos[k]
                val jl = pos[l]
                val insideK = ik > ia && ik < ja
                val insideL = jl > ia && jl < ja
                if (insideK != insideL) cost += sqrt(w1.toFloat() * pairW[b]) * 2f
            }
        }
        return cost
    }

    /**
     * 交叉后优化：同阵营内两两交换节点位置（中心人物不参与），
     * 只重算受影响关系线的交叉差值，总交叉数下降则接受，爬山若干轮
     */
    private fun optimizeCrossingsBySwaps(
        pairEndpoints: List<IntArray>,
        centerHub: Node?
    ) {
        val nodeCount = nodeList.size
        val edgeCount = pairEndpoints.size
        if (edgeCount < 2 || edgeCount > 550 || nodeCount > 260) return
        val incident = Array(nodeCount) { ArrayList<Int>() }
        for (e in 0 until edgeCount) {
            incident[pairEndpoints[e][0]].add(e)
            incident[pairEndpoints[e][1]].add(e)
        }
        val hubIndex = if (centerHub == null) -1 else nodeList.indexOfFirst { it === centerHub }
        val byFaction = LinkedHashMap<String, MutableList<Int>>()
        for (index in 0 until nodeCount) {
            if (index == hubIndex) continue
            byFaction.getOrPut(nodeList[index].faction) { mutableListOf() }.add(index)
        }
        fun xAfter(k: Int, i: Int, j: Int): Float = when (k) {
            i -> nodeList[j].x
            j -> nodeList[i].x
            else -> nodeList[k].x
        }
        fun yAfter(k: Int, i: Int, j: Int): Float = when (k) {
            i -> nodeList[j].y
            j -> nodeList[i].y
            else -> nodeList[k].y
        }
        fun cross(
            ax: Float, ay: Float, bx: Float, by: Float,
            cx: Float, cy: Float, dx: Float, dy: Float
        ): Boolean {
            val d1 = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax)
            val d2 = (bx - ax) * (dy - ay) - (by - ay) * (dx - ax)
            val d3 = (dx - cx) * (ay - cy) - (dy - cy) * (ax - cx)
            val d4 = (dx - cx) * (by - cy) - (dy - cy) * (bx - cx)
            return (d1 * d2 < 0f) && (d3 * d4 < 0f)
        }
        val flag = BooleanArray(edgeCount)
        val affected = ArrayList<Int>()
        // 操作量预算（约等于逐对线段求交次数），避免人物/关系多时在主线程长时间卡顿
        var workDone = 0L
        val workBudget = 600_000L
        fun deltaSwap(i: Int, j: Int): Int? {
            affected.clear()
            for (e in incident[i]) if (!flag[e]) {
                flag[e] = true
                affected.add(e)
            }
            for (e in incident[j]) if (!flag[e]) {
                flag[e] = true
                affected.add(e)
            }
            val work = affected.size.toLong() * edgeCount
            if (workDone + work > workBudget) {
                for (e in affected) flag[e] = false
                return null
            }
            workDone += work
            var delta = 0
            for (e in affected) {
                val a = pairEndpoints[e][0]
                val b = pairEndpoints[e][1]
                val na = nodeList[a]
                val nb = nodeList[b]
                val aAfterX = xAfter(a, i, j)
                val aAfterY = yAfter(a, i, j)
                val bAfterX = xAfter(b, i, j)
                val bAfterY = yAfter(b, i, j)
                for (f in 0 until edgeCount) {
                    if (f == e) continue
                    if (flag[f] && f < e) continue
                    val c = pairEndpoints[f][0]
                    val d = pairEndpoints[f][1]
                    if (a == c || a == d || b == c || b == d) continue
                    val nc = nodeList[c]
                    val nd = nodeList[d]
                    val before = cross(na.x, na.y, nb.x, nb.y, nc.x, nc.y, nd.x, nd.y)
                    val after = cross(
                        aAfterX, aAfterY, bAfterX, bAfterY,
                        xAfter(c, i, j), yAfter(c, i, j),
                        xAfter(d, i, j), yAfter(d, i, j)
                    )
                    if (before != after) delta += if (after) 1 else -1
                }
            }
            for (e in affected) flag[e] = false
            return delta
        }
        var evalCount = 0
        var passes = 0
        var improved = true
        search@ while (improved && passes < 3 && evalCount < 4000) {
            improved = false
            for ((_, ids) in byFaction) {
                if (ids.size < 2) continue
                for (ai in 0 until ids.size) {
                    for (bi in ai + 1 until ids.size) {
                        if (evalCount >= 4000) break
                        val i = ids[ai]
                        val j = ids[bi]
                        evalCount++
                        val delta = deltaSwap(i, j) ?: break@search
                        if (delta < 0) {
                            val tx = nodeList[i].x
                            val ty = nodeList[i].y
                            nodeList[i].x = nodeList[j].x
                            nodeList[i].y = nodeList[j].y
                            nodeList[j].x = tx
                            nodeList[j].y = ty
                            improved = true
                        }
                    }
                }
            }
            passes++
        }
    }

    /** 阵营簇包围圈：按成员分布取最小覆盖圆；label 为空表示未标注阵营的成员组 */
    private fun buildClusters(maxDegree: Int): List<Cluster> =
        nodeList.groupBy { it.faction }
            .filter { (_, members) -> members.size >= 2 }
            .map { (faction, members) ->
                val mx = (members.sumOf { it.x.toDouble() } / members.size).toFloat()
                val my = (members.sumOf { it.y.toDouble() } / members.size).toFloat()
                var radius = 0f
                members.forEach { node ->
                    val d = hypot(node.x - mx, node.y - my) + rawRadius(node, maxDegree)
                    if (d > radius) radius = d
                }
                Cluster(
                    faction,
                    factionColorMap[faction] ?: lineColor,
                    mx,
                    my,
                    radius + 12f * density
                )
            }

    /** 簇内阵营名：大号字体沉底，作为簇的背景水印（随缩放变化） */
    private fun drawClusterName(canvas: Canvas, cluster: Cluster) {
        val text = if (cluster.label.length <= 8) cluster.label else cluster.label.take(8) + "…"
        val r = cluster.radius
        clusterLabelPaint.textSize = min(22f * density, r * 0.5f)
        val width = clusterLabelPaint.measureText(text)
        val maxWidth = r * 1.45f
        if (width > maxWidth) {
            clusterLabelPaint.textSize *= maxWidth / width
        }
        clusterLabelPaint.color = (cluster.color and 0x00FFFFFF) or (0x70 shl 24)
        val baseline = cluster.y + r * 0.84f - clusterLabelPaint.descent()
        canvas.drawText(text, cluster.x, baseline, clusterLabelPaint)
    }

    private fun edgeLabelText(type: String): String =
        if (type.length > 4) type.substring(0, 4) else type

    private fun setChipRect(
        centerX: Float,
        baselineY: Float,
        halfWidth: Float,
        textSize: Float
    ): RectF {
        val padV = 1.5f * density
        chipRect.set(
            centerX - halfWidth,
            baselineY - textSize - padV,
            centerX + halfWidth,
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
        val chip = chipBitmap(text, textPaint, fillColor, borderColor)
        val dx = floor(centerX + chip.offsetX + 0.5f)
        val dy = floor(baselineY + chip.offsetY + 0.5f)
        canvas.drawBitmap(chip.bitmap, dx, dy, chipDrawPaint)
    }

    private fun chipBitmap(
        text: String,
        textPaint: Paint,
        fillColor: Int,
        borderColor: Int
    ): ChipBitmap {
        val key = "$text|${textPaint.textSize}|${textPaint.color}|${textPaint.isFakeBoldText}|$fillColor|$borderColor"
        chipCache[key]?.let { return it }
        val textWidth = textPaint.measureText(text)
        val padH = 3.5f * density
        val padV = 1.5f * density
        val left = -textWidth / 2f - padH
        val right = textWidth / 2f + padH
        val top = -textPaint.textSize - padV
        val bottom = padV
        val margin = 2
        val bmpW = ceil(right - left).toInt() + margin * 2
        val bmpH = ceil(bottom - top).toInt() + margin * 2
        val bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        val c = Canvas(bitmap)
        c.translate(margin - left, margin - top)
        val rect = RectF(left, top, right, bottom)
        val radius = 3.5f * density
        chipPaint.color = fillColor
        chipStrokePaint.color = borderColor
        c.drawRoundRect(rect, radius, radius, chipPaint)
        c.drawRoundRect(rect, radius, radius, chipStrokePaint)
        c.drawText(text, 0f, 0f, textPaint)
        val chip = ChipBitmap(bitmap, left - margin, top - margin)
        chipCache[key] = chip
        return chip
    }

    private fun resetSpatialGrids() {
        val cell = 56f * density
        val cols = (width / cell).toInt() + 1
        val rows = (height / cell).toInt() + 1
        if (cols != gridCols || rows != gridRows) {
            gridCols = cols
            gridRows = rows
            nodeGridHeads = IntArray(cols * rows)
            labelGridHeads = IntArray(cols * rows)
        }
        nodeGridHeads.fill(-1)
        labelGridHeads.fill(-1)
        nodeGridCount = 0
        labelGridCount = 0
        val need = nodeList.size * 4 + 16
        if (nodeGridItem.size < need) {
            nodeGridItem = IntArray(need)
            nodeGridLink = IntArray(need)
        }
        if (labelGridItem.size < 256) {
            labelGridItem = IntArray(256)
            labelGridLink = IntArray(256)
        }
    }

    private fun buildNodeGrid() {
        val cell = 56f * density
        for (k in 0 until visibleNodeCount) {
            val idx = visibleNodeIdx[k]
            val x = nodeScreenX[idx]
            val y = nodeScreenY[idx]
            val r = nodeScreenR[idx]
            val c0 = ((x - r) / cell).toInt().coerceIn(0, gridCols - 1)
            val c1 = ((x + r) / cell).toInt().coerceIn(0, gridCols - 1)
            val r0 = ((y - r) / cell).toInt().coerceIn(0, gridRows - 1)
            val r1 = ((y + r) / cell).toInt().coerceIn(0, gridRows - 1)
            for (rr in r0..r1) {
                val base = rr * gridCols
                for (cc in c0..c1) {
                    val ci = base + cc
                    val e = nodeGridCount
                    if (e >= nodeGridItem.size) {
                        nodeGridItem = nodeGridItem.copyOf(nodeGridItem.size * 2)
                        nodeGridLink = nodeGridLink.copyOf(nodeGridLink.size * 2)
                    }
                    nodeGridItem[e] = k
                    nodeGridLink[e] = nodeGridHeads[ci]
                    nodeGridHeads[ci] = e
                    nodeGridCount = e + 1
                }
            }
        }
    }

    private fun addLabelRect() {
        val index = labelRects.size
        labelRects.add(RectF(chipRect))
        val cell = 56f * density
        val c0 = (chipRect.left / cell).toInt().coerceIn(0, gridCols - 1)
        val c1 = (chipRect.right / cell).toInt().coerceIn(0, gridCols - 1)
        val r0 = (chipRect.top / cell).toInt().coerceIn(0, gridRows - 1)
        val r1 = (chipRect.bottom / cell).toInt().coerceIn(0, gridRows - 1)
        for (rr in r0..r1) {
            val base = rr * gridCols
            for (cc in c0..c1) {
                val ci = base + cc
                val e = labelGridCount
                if (e >= labelGridItem.size) {
                    labelGridItem = labelGridItem.copyOf(labelGridItem.size * 2)
                    labelGridLink = labelGridLink.copyOf(labelGridLink.size * 2)
                }
                labelGridItem[e] = index
                labelGridLink[e] = labelGridHeads[ci]
                labelGridHeads[ci] = e
                labelGridCount = e + 1
            }
        }
    }

    private fun intersectsAnyLabel(rect: RectF): Boolean {
        val cell = 56f * density
        val c0 = (rect.left / cell).toInt().coerceIn(0, gridCols - 1)
        val c1 = (rect.right / cell).toInt().coerceIn(0, gridCols - 1)
        val r0 = (rect.top / cell).toInt().coerceIn(0, gridRows - 1)
        val r1 = (rect.bottom / cell).toInt().coerceIn(0, gridRows - 1)
        for (rr in r0..r1) {
            val base = rr * gridCols
            for (cc in c0..c1) {
                var e = labelGridHeads[base + cc]
                while (e != -1) {
                    if (RectF.intersects(labelRects[labelGridItem[e]], rect)) return true
                    e = labelGridLink[e]
                }
            }
        }
        return false
    }

    private fun intersectsAnyVisibleNode(rect: RectF): Boolean {
        if (visibleNodeCount == 0) return false
        val cell = 56f * density
        val c0 = (rect.left / cell).toInt().coerceIn(0, gridCols - 1)
        val c1 = (rect.right / cell).toInt().coerceIn(0, gridCols - 1)
        val r0 = (rect.top / cell).toInt().coerceIn(0, gridRows - 1)
        val r1 = (rect.bottom / cell).toInt().coerceIn(0, gridRows - 1)
        for (rr in r0..r1) {
            val base = rr * gridCols
            for (cc in c0..c1) {
                var e = nodeGridHeads[base + cc]
                while (e != -1) {
                    val idx = visibleNodeIdx[nodeGridItem[e]]
                    val x = nodeScreenX[idx]
                    val y = nodeScreenY[idx]
                    val r = nodeScreenR[idx]
                    val nearestX = x.coerceIn(rect.left, rect.right)
                    val nearestY = y.coerceIn(rect.top, rect.bottom)
                    val dx = x - nearestX
                    val dy = y - nearestY
                    if (dx * dx + dy * dy < r * r) return true
                    e = nodeGridLink[e]
                }
            }
        }
        return false
    }

    private fun fitLabel(node: Node): String {
        if (node.name.length <= 6) return node.name
        return node.name.substring(0, 6) + "…"
    }

    /** 标签与已绘标签/节点的冲突计数，用于在无处可放时挑选遮挡最少的候选 */
    private fun labelOverlapScore(rect: RectF): Int {
        var score = 0
        if (rect.left < 0f || rect.right > width || rect.top < 0f || rect.bottom > height) {
            score += 100
        }
        for (i in labelRects.indices) {
            if (RectF.intersects(labelRects[i], rect)) score += 4
        }
        for (k in 0 until visibleNodeCount) {
            val idx = visibleNodeIdx[k]
            val x = nodeScreenX[idx]
            val y = nodeScreenY[idx]
            val r = nodeScreenR[idx]
            val nearestX = x.coerceIn(rect.left, rect.right)
            val nearestY = y.coerceIn(rect.top, rect.bottom)
            val dx = x - nearestX
            val dy = y - nearestY
            if (dx * dx + dy * dy < r * r) score++
        }
        return score
    }

    /** 优先标签（聚焦人物/关系最多的枢纽）：下→上→右→左择优，全被遮挡时也强制显示 */
    private fun drawPriorityLabel(canvas: Canvas, nodeIdx: Int) {
        val x = nodeScreenX[nodeIdx]
        val y = nodeScreenY[nodeIdx]
        val r = nodeScreenR[nodeIdx]
        val text = labelTexts[nodeIdx]
        val textSize = labelSizes[nodeIdx]
        val halfW = labelHalfWidths[nodeIdx]
        namePaint.textSize = textSize
        val minCx = min(halfW + 2f * density, width / 2f)
        val maxCx = max(width - halfW - 2f * density, width / 2f)
        val gap = 2.5f * density
        val sideGap = 6f * density
        val below = y + r + gap + textSize
        val above = y - r - gap - 1.5f * density
        val midY = y + textSize / 3f
        var bestX = x.coerceIn(minCx, maxCx)
        var bestY = below
        var bestScore = Int.MAX_VALUE
        for (candidate in 0 until 4) {
            val cx: Float
            val baseline: Float
            when (candidate) {
                0 -> {
                    cx = x
                    baseline = below
                }
                1 -> {
                    cx = x
                    baseline = above
                }
                2 -> {
                    cx = x + r + sideGap + halfW
                    baseline = midY
                }
                else -> {
                    cx = x - r - sideGap - halfW
                    baseline = midY
                }
            }
            val clampedX = cx.coerceIn(minCx, maxCx)
            val rect = RectF(setChipRect(clampedX, baseline, halfW, textSize))
            val score = labelOverlapScore(rect)
            if (score < bestScore) {
                bestScore = score
                bestX = clampedX
                bestY = baseline
            }
        }
        setChipRect(bestX, bestY, halfW, textSize)
        addLabelRect()
        drawChip(canvas, text, bestX, bestY, namePaint)
    }

    private fun nodeCenterVisible(idx: Int): Boolean {
        val x = nodeScreenX[idx]
        val y = nodeScreenY[idx]
        return x >= 0f && x <= width && y >= 0f && y <= height
    }

    private companion object {
        /** 关系分类位掩码 */
        const val CAT_FAMILY = 1
        const val CAT_ENEMY = 2
        const val CAT_MASTER = 4
        const val CAT_FRIEND = 8
        const val CAT_FACTION = 16

        /** 分类关键字（子串匹配）：家族/亲属 */
        val FAMILY_KEYWORDS = arrayOf(
            "父子", "父女", "父母", "父亲", "岳父", "继父", "亚父", "养父", "嗣父", "生父",
            "母", "儿子", "长子", "幼子", "子女", "养子", "嗣子", "嫡子", "庶子", "世子",
            "堂兄", "族兄", "长兄", "表兄", "义兄", "胞兄", "皇兄",
            "姐妹", "姐弟", "皇姐", "义姐", "长姐", "表姐", "堂姐", "族姐", "胞姐",
            "异父妹", "义妹", "表妹", "堂妹", "族妹", "胞妹", "兄弟", "兄妹",
            "族弟", "从弟", "堂弟", "义弟", "亲弟", "幼弟",
            "夫妻", "夫妇", "夫君", "丈夫", "亡夫", "妻", "妾", "妃",
            "嫂", "姑", "姨", "舅", "甥", "侄", "祖", "孙", "婿", "媳", "婆", "岳",
            "嫡", "庶", "嗣", "表", "族", "室", "戚", "姻", "亲族", "亲属", "宗亲",
            "连襟", "妯娌", "女眷", "婚约"
        )

        /** 分类关键字：敌对/冲突 */
        val ENEMY_KEYWORDS = arrayOf(
            "敌", "仇", "对手", "对头", "怨", "嫌隙", "猜忌", "忌惮", "俘"
        )

        /** 分类关键字：师承 */
        val MASTER_KEYWORDS = arrayOf(
            "师父", "弟子", "师徒", "师生", "师长", "师尊", "师从", "恩师", "拜师",
            "师承", "师门", "门派", "宗门", "掌门", "长老", "门人", "门下", "门生",
            "同门", "徒弟", "教徒", "教主", "传人", "授业", "学艺", "帮主", "学生",
            "武学", "启蒙", "授艺", "师兄", "师姐", "师弟", "师妹"
        )

        /** 分类关键字：盟友/友人 */
        val FRIEND_KEYWORDS = arrayOf(
            "友", "盟", "伙伴", "同伴", "同袍", "战友", "知己", "闺蜜",
            "故交", "旧交", "至交", "私交", "交好", "交情", "外援"
        )

        /** 分类关键字：阵营/政治从属（君臣、同僚、部属等） */
        val FACTION_KEYWORDS = arrayOf(
            "君", "臣", "僚", "部", "朝", "幕", "党", "将", "帅",
            "属吏", "属官", "属员", "旧属", "下属", "上司", "上级", "下级", "上下",
            "从属", "主从", "主仆", "随从", "侍从", "仆从",
            "主公", "主君", "旧主", "故主", "前主", "宗主", "少主", "亲信",
            "同朝", "军师", "谋士", "谋主", "谋臣", "策士",
            "举主", "举荐", "拥立", "同阵营", "阵营"
        )

        /** 全览时每个节点保留的跨阵营主线数量上限；其余跨阵营关系线放大后显示 */
        const val CORE_CROSS_LIMIT = 1
        /** 关系线透明度：跨阵营长线更淡，避免压过簇内关系；放大到该比例后显示全部关系线与类型标签 */
        const val EDGE_ALPHA = 112
        const val CROSS_EDGE_ALPHA = 86
        const val LOD_FULL_EDGES_SCALE = 1.3f
        /** 单个折线批次的边数上限：越小包围盒越紧凑、放大剔除越有效，越大 drawPath 调用越少 */
        const val EDGE_BATCH_MAX_EDGES = 48
        /** 贝塞尔拍扁容差（布局坐标 px）与递归深度上限（最大 16 段），保证路径数据量有界 */
        const val EDGE_FLATTEN_TOL = 0.9f
        const val EDGE_FLATTEN_MAX_DEPTH = 4
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (nodeList.isEmpty()) return
        val centerX = width / 2f
        val centerY = height / 2f
        val scaleNow = scale
        val inverseScale = 1f / scaleNow
        val offX = offsetX
        val offY = offsetY
        val n = nodeList.size
        val viewW = width.toFloat()
        val viewH = height.toFloat()
        val focusedNode = focusedName?.let { nodeMap[it] }
        // 屏幕坐标与可见节点：仅绘制与视口相交的节点，离屏节点不再把标签钉在屏幕边缘
        var visCount = 0
        var focusedIdx = -1
        for (i in 0 until n) {
            val node = nodeList[i]
            val sx = (node.x - centerX) * scaleNow + centerX + offX
            val sy = (node.y - centerY) * scaleNow + centerY + offY
            val sr = screenRadius(node)
            nodeScreenX[i] = sx
            nodeScreenY[i] = sy
            nodeScreenR[i] = sr
            if (node === focusedNode) focusedIdx = i
            if (sx + sr >= 0f && sx - sr <= viewW && sy + sr >= 0f && sy - sr <= viewH) {
                visibleNodeIdx[visCount++] = i
            }
        }
        visibleNodeCount = visCount
        resetSpatialGrids()
        buildNodeGrid()
        canvas.save()
        canvas.translate(offX, offY)
        canvas.scale(scaleNow, scaleNow, centerX, centerY)
        // 视口在布局坐标系下的范围，用于裁剪簇底圈
        val viewLeft = (0f - centerX - offX) * inverseScale + centerX
        val viewTop = (0f - centerY - offY) * inverseScale + centerY
        val viewRight = (viewW - centerX - offX) * inverseScale + centerX
        val viewBottom = (viewH - centerY - offY) * inverseScale + centerY
        // 阵营底圈与簇内大号阵营名：先于关系线与节点绘制（沉底）
        clusterList.forEach { cluster ->
            if (cluster.label.isEmpty()) return@forEach
            if (cluster.x + cluster.radius < viewLeft || cluster.x - cluster.radius > viewRight ||
                cluster.y + cluster.radius < viewTop || cluster.y - cluster.radius > viewBottom
            ) return@forEach
            clusterFillPaint.color = (cluster.color and 0x00FFFFFF) or (0x14 shl 24)
            canvas.drawCircle(cluster.x, cluster.y, cluster.radius, clusterFillPaint)
            clusterStrokePaint.color = (cluster.color and 0x00FFFFFF) or (0x38 shl 24)
            clusterStrokePaint.strokeWidth = 1.1f * density * inverseScale
            canvas.drawCircle(cluster.x, cluster.y, cluster.radius, clusterStrokePaint)
        }
        clusterList.forEach { cluster ->
            if (cluster.label.isEmpty()) return@forEach
            if (cluster.x + cluster.radius < viewLeft || cluster.x - cluster.radius > viewRight ||
                cluster.y + cluster.radius < viewTop || cluster.y - cluster.radius > viewBottom
            ) return@forEach
            drawClusterName(canvas, cluster)
        }
        // 关系线：折线 Path 按批次绘制，屏幕宽度恒定；仅绘制包围盒与视口相交的批次。
        // 全览只画主干（簇内关系 + 每节点一条最强跨阵营线），放大后显示全部关系线；
        // 放大后走非抗锯齿描边：Skia 在放大状态下细分抗锯齿描边极慢（约 20ms/帧），
        // 非抗锯齿在 1.9px 线宽下观感差别很小；全览时抗锯齿开销低且 GPU 更省
        val edgeStroke = 0.7f * density * inverseScale
        val edgeCullPad = edgeStroke * 2f
        val showAllEdges = scaleNow >= LOD_FULL_EDGES_SCALE
        val edgeAA = !showAllEdges
        for (batch in edgeBatches) {
            if (!batch.core && !showAllEdges) continue
            if (batch.maxX < viewLeft - edgeCullPad || batch.minX > viewRight + edgeCullPad ||
                batch.maxY < viewTop - edgeCullPad || batch.minY > viewBottom + edgeCullPad
            ) continue
            val paintKey = (batch.color.toLong() shl 32) or (batch.alpha.toLong() and 0xFFFFFFFFL)
            val paint = edgePaintCache.getOrPut(paintKey) {
                Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
            }
            paint.color = (batch.color and 0x00FFFFFF) or (batch.alpha shl 24)
            paint.strokeWidth = edgeStroke
            paint.isAntiAlias = edgeAA
            canvas.drawPath(batch.path, paint)
        }
        nodeStrokePaint.strokeWidth = 1.1f * density * inverseScale
        focusedNode?.let { node ->
            if (focusedIdx >= 0) {
                val r = nodeScreenR[focusedIdx] * inverseScale
                nodeFillPaint.color = node.tintColor
                nodeStrokePaint.color = factionColorMap[node.faction] ?: accentColor
                canvas.drawCircle(node.x, node.y, r, nodeFillPaint)
                canvas.drawCircle(node.x, node.y, r, nodeStrokePaint)
                focusRingPaint.strokeWidth = 2.5f * density * inverseScale
                canvas.drawCircle(
                    node.x, node.y, r + 3.5f * density * inverseScale, focusRingPaint
                )
            }
        }
        for (k in 0 until visCount) {
            val idx = visibleNodeIdx[k]
            if (idx == focusedIdx) continue
            val node = nodeList[idx]
            val r = nodeScreenR[idx] * inverseScale
            nodeFillPaint.color = node.tintColor
            nodeStrokePaint.color = factionColorMap[node.faction] ?: accentColor
            canvas.drawCircle(node.x, node.y, r, nodeFillPaint)
            canvas.drawCircle(node.x, node.y, r, nodeStrokePaint)
        }
        canvas.restore()

        labelRects.clear()
        // 优先标签：聚焦人物与关系最多的枢纽，离屏时不绘制
        if (focusedIdx >= 0) {
            if (nodeCenterVisible(focusedIdx)) drawPriorityLabel(canvas, focusedIdx)
            if (hubIndex >= 0 && hubIndex != focusedIdx && nodeCenterVisible(hubIndex)) {
                drawPriorityLabel(canvas, hubIndex)
            }
        } else if (hubIndex >= 0 && nodeCenterVisible(hubIndex)) {
            drawPriorityLabel(canvas, hubIndex)
        }
        // 节点名称：屏幕空间固定字号，按度数优先放置，碰撞则跳过（放大后逐一显现）
        for (order in sortedNodeIdx) {
            if (order == focusedIdx || order == hubIndex) continue
            val sx = nodeScreenX[order]
            val sy = nodeScreenY[order]
            if (sx < 0f || sx > viewW || sy < 0f || sy > viewH) continue
            val text = labelTexts[order]
            val textSize = labelSizes[order]
            val halfW = labelHalfWidths[order]
            namePaint.textSize = textSize
            val minCx = min(halfW + 2f * density, viewW / 2f)
            val maxCx = max(viewW - halfW - 2f * density, viewW / 2f)
            val labelX = sx.coerceIn(minCx, maxCx)
            val sr = nodeScreenR[order]
            val below = sy + sr + 2.5f * density + textSize
            val above = sy - sr - 4f * density
            val baseline = when {
                below + 1.5f * density <= viewH - 2f * density -> below
                above - textSize - 1.5f * density >= 2f * density -> above
                else -> continue
            }
            setChipRect(labelX, baseline, halfW, textSize)
            if (intersectsAnyLabel(chipRect)) continue
            if (intersectsAnyVisibleNode(chipRect)) continue
            addLabelRect()
            drawChip(canvas, text, labelX, baseline, namePaint)
        }

        // 关系类型标签：放大后（与全部关系线同时出现）显示，且避开已绘标签与节点；仅处理视口内的锚点
        if (scaleNow >= LOD_FULL_EDGES_SCALE) {
            val edgeTextSize = edgeLabelPaint.textSize
            for (index in drawEdges.indices) {
                val edge = drawEdges[index]
                if (edge.label.isEmpty()) continue
                val fromIdx = edge.from
                val toIdx = edge.to
                val mx: Float
                val my: Float
                if (edge.curved) {
                    mx = (edge.midX - centerX) * scaleNow + centerX + offX
                    my = (edge.midY - centerY) * scaleNow + centerY + offY
                } else {
                    val fromX = nodeScreenX[fromIdx]
                    val fromY = nodeScreenY[fromIdx]
                    val toX = nodeScreenX[toIdx]
                    val toY = nodeScreenY[toIdx]
                    val dx = toX - fromX
                    val dy = toY - fromY
                    val dist = hypot(dx, dy)
                    if (dist < (nodeScreenR[fromIdx] + nodeScreenR[toIdx]) * 1.8f + 18f * density) {
                        continue
                    }
                    val jitter = ((index % 3) - 1) * 7f * density
                    mx = (fromX + toX) / 2f - dy / dist * jitter
                    my = (fromY + toY) / 2f + dx / dist * jitter
                }
                if (mx < 0f || mx > viewW || my < 0f || my > viewH) continue
                if (edge.curved) {
                    val dx = nodeScreenX[toIdx] - nodeScreenX[fromIdx]
                    val dy = nodeScreenY[toIdx] - nodeScreenY[fromIdx]
                    val dist = hypot(dx, dy)
                    if (dist < (nodeScreenR[fromIdx] + nodeScreenR[toIdx]) * 1.8f + 18f * density) {
                        continue
                    }
                }
                val baseline = my + edgeTextSize / 3f
                val text = edge.label
                setChipRect(mx, baseline, edge.labelHalfW, edgeTextSize)
                if (intersectsAnyLabel(chipRect)) continue
                if (intersectsAnyVisibleNode(chipRect)) continue
                addLabelRect()
                // 关系文案：语义色文字 + 同色系浅底，与中性色的名称卡区分
                val typeColor = edge.color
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
