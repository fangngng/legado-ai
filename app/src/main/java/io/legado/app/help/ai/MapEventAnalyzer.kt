package io.legado.app.help.ai

import androidx.annotation.Keep
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.legado.app.data.appDb
import io.legado.app.help.book.BookHelp
import kotlin.math.roundToInt

/**
 * 地图推演：把最近若干章的正文概括成 fftdsh.com/map 的战事图层数据。
 * 事件里的地名经 [PlaceGazetteer] 解析为经纬度，日期按章节进度推算。
 */
object MapEventAnalyzer {

    const val RECENT_CHAPTERS = 10
    const val ATLAS_PROJECT = "builtin-northwei-atlas"

    private const val MAX_CORPUS_CHARS = 50000
    private const val MAX_ROUTES = 25
    private const val MAX_MARKERS = 30

    private data class Sheet(
        val id: String,
        val lon0: Double,
        val lon1: Double,
        val lat0: Double,
        val lat1: Double
    ) {
        fun contains(lon: Double, lat: Double): Boolean =
            lon >= lon0 - 0.05 && lon <= lon1 + 0.05 && lat >= lat0 - 0.05 && lat <= lat1 + 0.05

        fun area(): Double = (lon1 - lon0) * (lat1 - lat0)
    }

    private val SHEETS = listOf(
        Sheet("builtin-northwei", 109.086, 117.799, 31.917, 37.0),
        Sheet("builtin-northwei-yongzhou", 102.29, 111.832, 31.425, 42.101),
        Sheet("builtin-northwei-bingzhou", 109.729, 114.783, 35.342, 41.329),
        Sheet("builtin-northwei-wuchuan", 110.272, 117.57, 40.749, 44.193),
        Sheet("builtin-northwei-xiangzhou", 113.36, 120.01, 35.1, 42.53),
        Sheet("builtin-northwei-yanzhou", 114.266, 123.411, 32.756, 38.022),
    )

    private val FACTION_COLORS = listOf(
        "#d4553f", "#5f8fb5", "#6f9e7a", "#b0719c",
        "#c9a227", "#6f8f92", "#9c6b4c", "#8f7ab0"
    )

    @Keep
    data class MapLayer(
        val projectId: String = "",
        val layerName: String = "",
        val summary: String = "",
        val campaignJson: String = "",
        val startChapterIndex: Int = 0,
        val endChapterIndex: Int = 0
    )

    private const val SYSTEM_PROMPT = """你是一名历史小说地图推演助手。用户会给出小说最近若干章（均已读）的正文。请概括其中涉及地理方位的军事行动与人物动向，整理成地图战事数据。
要求：
1. 只依据给出的章节正文，不要脑补未读剧情，不剧透当前进度之后的内容；
2. 地名必须照抄原文用字（州郡县城、关隘、渡口、山川等），不要改写；优先选用用户列出的「可定位地名」；
3. 每条事件给出章节号（取正文每段开头「第X章 …」里的数字 X，是绝对章节号，不是标题里的中文序号），以及公元年月；
   若原文只有月份，沿用上下文最近的年份；无法判断时省略 date 字段，由程序按章节进度推算；
4. faction 从 factions 中选取，用统一名称；
5. note 用一句话说明行动或战果，不要出现章节号。
输出严格 JSON（不要 markdown 代码块，不要多余文字）：
{"summary":"两句话概括最近章节的行动主线","factions":[{"name":"阵营名","short":"1-2字简称"}],"events":[
{"kind":"person|force|battle|camp","faction":"阵营名","name":"人物或部队或战斗名","place":"发生地","chapter":920,"date":"309-04","note":"一句话","outcome":"victory|defeat|standoff"},
{"kind":"route-attack|route-defend|route-retreat","faction":"阵营名","name":"行动名","from":"出发地","to":"目的地","via":["途经地"],"chapter":920,"date":"309-04","note":"一句话"}
]}
规则补充：每章 0~3 条，总数不超过 25 条；优先选择行军、攻城、驻营、交战、撤退等有明确地点的行动；place/from/to 必须能在正文或「可定位地名」中找到；outcome 仅战斗类可填。"""

    fun generate(bookUrl: String, currentChapter: Int): MapLayer {
        if (bookUrl.isEmpty() || currentChapter < 0) throw IllegalStateException("书籍信息缺失")
        val book = appDb.bookDao.getBook(bookUrl) ?: throw IllegalStateException("未找到书籍")
        val chapters = appDb.bookChapterDao.getChapterList(bookUrl, 0, currentChapter)
            .filter { it.index <= currentChapter }
            .takeLast(RECENT_CHAPTERS)
        if (chapters.isEmpty()) throw IllegalStateException("没有可用的已读章节")

        val corpusBudget = (AiClient.contextChars - 12000).coerceIn(4000, MAX_CORPUS_CHARS)
        val picked = ArrayList<Pair<io.legado.app.data.entities.BookChapter, String>>()
        var used = 0
        for (chapter in chapters.asReversed()) {
            val text = runCatching { BookHelp.getContent(book, chapter) }
                .getOrNull()?.trim().orEmpty()
            if (text.isEmpty()) continue
            if (picked.isNotEmpty() && used + text.length > corpusBudget) break
            picked.add(chapter to text)
            used += text.length
        }
        if (picked.size < 2) throw IllegalStateException("最近章节正文不足，无法概括")
        val ordered = picked.asReversed()
        val startChapter = ordered.first().first.index
        val endChapter = ordered.last().first.index

        val corpus = buildString {
            ordered.forEach { (chapter, text) ->
                append("【第").append(chapter.index + 1).append("章 ")
                    .append(chapter.title).append("】\n")
                append(text).append("\n\n")
            }
        }
        val candidates = PlaceGazetteer.all()
            .filter { it.rank <= 3 && it.name.length >= 2 && corpus.contains(it.name) }
            .map { it.name }
            .distinct()
            .take(300)

        val userPrompt = buildString {
            append("书名：《").append(book.name).append('》')
            append("\n当前进度：第").append(currentChapter + 1).append("章")
            append("\n概括范围：第").append(startChapter + 1).append("章至第")
                .append(endChapter + 1).append("章（最近 ").append(ordered.size).append(" 章）")
            append("\n纪年锚点：本书纪年与史实不同，第619–643章约为公元319年3–12月；")
            append("请以此为锚，结合文中纪年与章节先后，推算各事件的公元年月。\n")
            if (candidates.isNotEmpty()) {
                append("\n可定位地名（优先选用，名称与原文一致）：\n")
                append(candidates.joinToString("、")).append('\n')
            }
            append("\n章节正文：\n").append(corpus)
        }

        val content = AiClient.chat(SYSTEM_PROMPT, userPrompt)
        return parseAndBuild(content, book.name, startChapter, endChapter)
    }

    private class PendingEvent(
        var chapter: Int,
        var date: String?,
        val kind: String,
        val faction: String,
        val name: String,
        val note: String,
        var placeName: String? = null,
        var fromName: String? = null,
        var toName: String? = null,
        val viaNames: MutableList<String> = ArrayList(),
        val outcome: String? = null
    )

    private fun parseAndBuild(
        content: String,
        bookName: String,
        startChapter: Int,
        endChapter: Int
    ): MapLayer {
        val json = extractJson(content)
        val root = runCatching { JsonParser.parseString(json).asJsonObject }
            .getOrNull() ?: throw IllegalStateException("AI 返回无法解析：${content.take(200)}")
        val summary = root.get("summary")?.takeIf { !it.isJsonNull }?.asString.orEmpty().trim()

        val factionMeta = LinkedHashMap<String, String>()
        root.getAsJsonArray("factions")?.forEach { element ->
            runCatching {
                val obj = element.asJsonObject
                val name = obj.get("name")?.asString?.trim().orEmpty()
                if (name.isNotEmpty()) {
                    factionMeta.putIfAbsent(
                        name,
                        obj.get("short")?.asString?.trim().orEmpty()
                    )
                }
            }
        }

        val pending = ArrayList<PendingEvent>()
        val events = root.getAsJsonArray("events") ?: JsonArray()
        events.forEach { element ->
            runCatching {
                val obj = element.asJsonObject
                fun str(key: String) = obj.get(key)?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                val kind = str("kind").lowercase()
                val isRoute = kind.startsWith("route-")
                if (!isRoute && kind !in setOf("person", "force", "battle", "camp")) return@runCatching
                if (isRoute && kind !in setOf("route-attack", "route-defend", "route-retreat")) {
                    return@runCatching
                }
                val name = str("name")
                if (name.isEmpty()) return@runCatching
                val faction = str("faction").ifEmpty { factionMeta.keys.firstOrNull() ?: "其他" }
                factionMeta.putIfAbsent(faction, "")
                val chapterNo = obj.get("chapter")?.takeIf { !it.isJsonNull }?.asInt
                    ?: (startChapter + 1)
                val chapter = (chapterNo - 1).coerceIn(startChapter, endChapter)
                val event = PendingEvent(
                    chapter = chapter,
                    date = normalizeMonth(str("date")),
                    kind = kind,
                    faction = faction,
                    name = name,
                    note = str("note"),
                    outcome = str("outcome").takeIf {
                        it in setOf("victory", "defeat", "standoff")
                    }
                )
                if (isRoute) {
                    event.fromName = str("from")
                    event.toName = str("to")
                    obj.getAsJsonArray("via")?.forEach { via ->
                        runCatching { via.asString.trim() }.getOrNull()
                            ?.takeIf { it.length >= 2 }?.let { event.viaNames.add(it) }
                    }
                } else {
                    event.placeName = str("place")
                }
                pending.add(event)
            }
        }

        pending.sortBy { it.chapter }
        var previousDate: String? = pending.firstNotNullOfOrNull { it.date }
        pending.forEach { event ->
            if (event.date == null) {
                event.date = previousDate ?: fallbackMonth(event.chapter)
            } else {
                previousDate = event.date
            }
        }

        val unresolved = LinkedHashSet<String>()
        val factions = LinkedHashMap<String, String>()
        val markers = JsonArray()
        val routes = JsonArray()
        val coords = ArrayList<Pair<Double, Double>>()

        fun factionId(name: String): String =
            factions.getOrPut(name) { "f" + (factions.size + 1) }

        pending.forEach { event ->
            if (event.kind.startsWith("route-")) {
                val from = event.fromName?.let { PlaceGazetteer.resolve(it) }
                    ?: run {
                        event.fromName?.let { unresolved.add(it) }
                        null
                    }
                val to = event.toName?.let { PlaceGazetteer.resolve(it) }
                    ?: run {
                        event.toName?.let { unresolved.add(it) }
                        null
                    }
                if (from == null || to == null || routes.size() >= MAX_ROUTES) return@forEach
                val via = JsonArray()
                event.viaNames.forEach { viaName ->
                    PlaceGazetteer.resolve(viaName)?.let { point ->
                        via.add(pointJson(point))
                    }
                }
                routes.add(JsonObject().apply {
                    addProperty("id", "r-${routes.size() + 1}")
                    addProperty("kind", event.kind.removePrefix("route-"))
                    addProperty("faction", factionId(event.faction))
                    addProperty("name", event.name)
                    add("from", pointJson(from))
                    add("to", pointJson(to))
                    if (via.size() > 0) add("via", via)
                    addProperty("date", event.date)
                    addProperty("note", event.note)
                })
                coords.add(from.lon to from.lat)
                coords.add(to.lon to to.lat)
            } else {
                val place = event.placeName?.let { PlaceGazetteer.resolve(it) }
                if (place == null) {
                    event.placeName?.let { unresolved.add(it) }
                    return@forEach
                }
                if (markers.size() >= MAX_MARKERS) return@forEach
                markers.add(JsonObject().apply {
                    addProperty("id", "m-${markers.size() + 1}")
                    addProperty("kind", event.kind)
                    addProperty("faction", factionId(event.faction))
                    addProperty("name", event.name)
                    addProperty("lon", place.lon)
                    addProperty("lat", place.lat)
                    addProperty("date", event.date)
                    addProperty("note", event.note)
                    event.outcome?.let { addProperty("outcome", it) }
                })
                coords.add(place.lon to place.lat)
            }
        }

        if (markers.size() == 0 && routes.size() == 0) {
            val hint = if (unresolved.isEmpty()) "" else "（未定位地名：${unresolved.take(6).joinToString("、")}）"
            throw IllegalStateException("未从最近章节中概括出可定位的战事行动$hint")
        }

        val facetsJson = JsonArray()
        factions.keys.forEachIndexed { index, name ->
            facetsJson.add(JsonObject().apply {
                addProperty("id", "f" + (index + 1))
                addProperty("name", name)
                addProperty("short", factionMeta[name]?.takeIf { it.isNotEmpty() }
                    ?: name.take(1))
                addProperty("color", FACTION_COLORS[index % FACTION_COLORS.size])
            })
        }

        val dates = pending.mapNotNull { it.date }.sorted()
        val start = dates.firstOrNull() ?: fallbackMonth(startChapter)
        val end = dates.lastOrNull() ?: fallbackMonth(endChapter)
        val layerName = "$bookName · 第${startChapter + 1}–${endChapter + 1}章"
        val note = buildString {
            if (summary.isNotEmpty()) append(summary)
            if (unresolved.isNotEmpty()) {
                if (isNotEmpty()) append('；')
                append("未定位地名：").append(unresolved.take(8).joinToString("、"))
            }
            if (isNotEmpty()) append('；')
            append("月份按章节进度推算，仅用于时间轴排序")
        }
        val campaign = JsonObject().apply {
            add("meta", JsonObject().apply {
                addProperty("title", layerName)
                addProperty("note", note)
                addProperty("start", minOf(start, end))
                addProperty("end", maxOf(start, end))
                addProperty("demo", false)
            })
            add("factions", facetsJson)
            add("markers", markers)
            add("routes", routes)
        }

        val projectId = pickProject(coords)
        return MapLayer(
            projectId = projectId,
            layerName = layerName,
            summary = summary.ifEmpty { "第${startChapter + 1}–${endChapter + 1}章战事" },
            campaignJson = campaign.toString(),
            startChapterIndex = startChapter,
            endChapterIndex = endChapter
        )
    }

    private fun pointJson(place: PlaceGazetteer.Place): JsonObject = JsonObject().apply {
        addProperty("lon", place.lon)
        addProperty("lat", place.lat)
    }

    private fun pickProject(coords: List<Pair<Double, Double>>): String {
        if (coords.isEmpty()) return ATLAS_PROJECT
        val sheet = SHEETS
            .filter { sheet -> coords.all { (lon, lat) -> sheet.contains(lon, lat) } }
            .minByOrNull { it.area() }
        return sheet?.id ?: ATLAS_PROJECT
    }

    /** 本书第619–643章约为公元319年3–12月，按每章约0.4个月推算 */
    private fun fallbackMonth(chapter: Int): String {
        val offset = ((chapter - 619) * 2.0 / 5.0).roundToInt()
        val index = (319 * 12 + 2 + offset).coerceAtLeast(0)
        return String.format("%d-%02d", index / 12, index % 12 + 1)
    }

    private fun normalizeMonth(raw: String): String? {
        val match = Regex("""^(\d{3,4})[-/.](\d{1,2})$""").find(raw.trim()) ?: return null
        val year = match.groupValues[1].toIntOrNull() ?: return null
        val month = match.groupValues[2].toIntOrNull() ?: return null
        if (year <= 0 || month !in 1..12) return null
        return String.format("%d-%02d", year, month)
    }

    private fun extractJson(content: String): String {
        val start = content.indexOf('{')
        val end = content.lastIndexOf('}')
        if (start < 0 || end <= start) throw IllegalStateException("AI 返回不含 JSON：${content.take(200)}")
        return content.substring(start, end + 1)
    }
}
