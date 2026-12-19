package io.legado.app.help.ai

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import io.legado.app.data.entities.CharacterCard

data class CharacterRelation(
    val target: String = "",
    val type: String = "",
    val note: String = ""
)

/**
 * 人物卡分析：负责提示词与结果解析
 */
object CharacterAnalyzer {

    private val gson = Gson()
    private val relationListType = object : TypeToken<List<CharacterRelation>>() {}.type

    /** 全量分析顺带收录的其他人物数量上限 */
    private const val MAX_OTHERS = 5

    private const val SYSTEM_PROMPT = """你是一名小说阅读助手，负责整理人物档案。
用户会提供书名、当前阅读进度、选中的文本，以及从第一章到当前章节的已读正文节选（按时间顺序排列，围绕该人物出现位置截取，可能较长且不连续）。
请先在上下文中定位「选中文本」所指的具体人物——选中文本可能是本名、姓氏称谓、字号、别称或职务称谓，需结合上下文判断具体是谁，再通读全部已读内容，综合整理该人物的完整档案。
节选可能存在缺漏：人物早期或中段的部分经历可能未被收录，按已有材料整理即可，不要臆测未提供的内容。
必须严格区分以下类别，不得混淆：
- name：姓名，本名全名
- surname：姓氏
- courtesyName：字号，即表字、号、道号等
- aliases：别称，即绰号、昵称、他人称呼等（不含字号）
- title：职务，即职位、头衔、官衔、门派职务等
- clan：家族，即家族、门派、势力归属
- regime：所属国家或政权（如西晋、东晋、汉赵、后赵、前燕、前秦、后秦、代国、成汉、前凉等），以当前进度为准，使用简短规范的名称，同一政权统一用词；无明确国家或政权归属时留空
- identity：身份概述与阵营
- status：近期处境。仅总结最近 200 章（即用户给出的「最近200章范围」）内该人物的经历与当前处境，不超过 150 字；范围之外的节选不要写入 status；若该范围内没有该人物的内容，则以节选中最近一次出现的情况简述并注明「近200章未出场」
- resume：履历。从出场到当前的经历，按时间顺序精炼叙述（出身、投奔、任职、升迁、战事、结盟、伤病等关键节点），通常 300～800 字，不要只写近期，也不要冗长铺陈
- relations：人际关系。列出与该人物关系密切的主要人物（通常 5～12 人），target 用本名或文中常见称呼，note 用一句短语说明（不超过 20 字）；除非节选中确实没有其他人物，不要留空
- others：顺带整理节选中出现的其他重要人物（2～5 人，不含主人物本人）。每人使用与主档相同的字段，但省略 resume；status 不超过 60 字，relations 列出 3～5 名关系密切人物、note 不超过 15 字；只收录节选中明确出场并有关系描写的人物，没有则输出空数组
若原文中某类别未出现，对应字段输出空字符串或空数组，不要编造，也不要把某一类的内容填到另一类。
绝不剧透当前进度之后的情节，只依据已读内容分析。
输出严格的 JSON（不要 markdown 代码块，不要多余文字），格式：
{"name":"","surname":"","courtesyName":"","aliases":[""],"title":"","clan":"","regime":"","identity":"","personality":"性格一句话","status":"最近200章内的处境与近况","resume":"从出场到当前按时间顺序的完整履历","relations":[{"target":"对方姓名","type":"关系类型","note":"关系说明"}],"others":[{"name":"","surname":"","courtesyName":"","aliases":[""],"title":"","clan":"","regime":"","identity":"","personality":"","status":"","relations":[{"target":"对方姓名","type":"关系类型","note":"关系说明"}]}]}"""

    private const val INCREMENTAL_SYSTEM_PROMPT = """你是一名小说阅读助手，负责在已有的人物档案上做增量更新。
用户会提供书名、当前阅读进度、该人物的已有档案（JSON），以及上次分析之后新增章节的节选（按时间顺序，围绕该人物出现位置截取）。
请对照已有档案与新增节选，只输出发生变化的字段：
- resumeAdd：新增经历。只叙述上次分析之后的新进展，按时间顺序，语言精炼；不要重复、改写或概括已有履历中已写过的内容；直接叙述经历，不要出现章节编号或「第X章」之类的范围说明；
- 新增节选开头约 10 章是上次分析点之前的衔接内容（已有履历已覆盖），仅用于理解上下文，不要写入 resumeAdd；
- status：近期处境。结合已有 status 与新增节选，更新为该人物最近 200 章范围内的处境与近况；
- aliases：新增节选中出现的新别称、绰号、他人称呼（不含已有项）；
- relations：新增或变化的人际关系（target 优先用已有档案中的称呼），note 用一句短语说明（不超过 20 字）；
- surname/courtesyName/title/clan/regime/identity/personality：仅当新增节选提供了更完整或更准确的信息时输出新值，否则留空字符串；regime 为国家或政权（如西晋、汉赵、后赵等简短规范名称，无明确归属留空）。
若新增节选中没有该人物，所有字段留空，不要编造。
绝不剧透当前进度之后的情节，也不要把某一类的内容填到另一类。
输出严格的 JSON（不要 markdown 代码块，不要多余文字），格式：
{"resumeAdd":"新增经历","status":"更新后的近期处境","aliases":[],"relations":[{"target":"对方姓名","type":"关系类型","note":"关系说明"}],"surname":"","courtesyName":"","title":"","clan":"","regime":"","identity":"","personality":""}"""

    private const val BATCH_SYSTEM_PROMPT = """你是一名小说阅读助手，负责主动梳理人物档案与人物关系。
用户会提供书名、当前阅读进度，以及从第一章到当前章节的已读正文节选（可能较长且不连续）。
请通读节选并完成：
1. 主动识别文中出现的重要人物（优先出场多、有关系事件的人物），最多 20 人；
2. 严格区分以下类别，不得混淆：
- name：姓名，本名全名（关系 target 也优先用本名；本名未知再用文中称谓）
- surname：姓氏
- courtesyName：字号，即表字、号、道号等
- aliases：别称，即绰号、昵称、他人称呼等（不含字号），尽量收录，便于以后识别同一人物
- title：职务，即职位、头衔、官衔、门派职务等
- clan：家族，即家族、门派、势力归属
- regime：所属国家或政权（如西晋、东晋、汉赵、后赵、前燕、前秦、后秦、代国、成汉、前凉等），以当前进度为准，使用简短规范的名称，同一政权统一用词；无明确国家或政权归属时留空
- identity：身份概述与阵营
3. status 为该人物截至当前进度的处境与状态，不超过 80 字；不得剧透当前进度之后的情节；
4. 同一人物的不同称呼合并为一个条目，不要重复列出；
5. relations 列出 3～8 名关系密切人物，note 用一句短语说明（不超过 15 字）；
6. 某个类别原文未出现则留空，不要编造，也不要把某一类的内容填到另一类。
只依据提供的节选内容分析，未被收录的章节不要臆测。
输出严格的 JSON（不要 markdown 代码块，不要多余文字），格式：
{"characters":[{"name":"","surname":"","courtesyName":"","aliases":[""],"title":"","clan":"","regime":"","identity":"","personality":"性格一句话","status":"","relations":[{"target":"对方姓名","type":"关系类型","note":"关系说明"}]}]}"""

    private const val NAMED_SYSTEM_PROMPT = """你是一名小说阅读助手，负责整理人物档案与人物关系。
用户已用代码从全文中预提取一份候选人物名单（按出现频率排序，可能混入地名、家族名、职务称谓等误判），并提供了书中相关内容的摘录。
请完成：
1. 校验名单：只保留真实存在的人物，剔除明显不是人名的候选；摘录中明显重要但名单遗漏的人物可少量补充；
2. 同一人物的不同称呼合并为一条（本名优先作为 name，其余收进 aliases 或 courtesyName），不要重复列出；
3. 严格区分以下类别，不得混淆：
- name：姓名，本名全名（关系 target 也优先用本名或名单中的称呼）
- surname：姓氏
- courtesyName：字号，即表字、号、道号等
- aliases：别称，即绰号、昵称、他人称呼等（不含字号），尽量收录，便于以后识别同一人物
- title：职务，即职位、头衔、官衔、门派职务等
- clan：家族，即家族、门派、势力归属
- regime：所属国家或政权（如西晋、东晋、汉赵、后赵、前燕、前秦、后秦、代国、成汉、前凉等），以当前进度为准，使用简短规范的名称，同一政权统一用词；无明确国家或政权归属时留空
- identity：身份概述与阵营
4. status 为该人物截至当前进度的处境与状态，不超过 80 字；不得剧透当前进度之后的情节；
5. relations 要具体（如 师徒/父子/兄弟/主从/敌对/盟友/同僚），列出 3～8 名关系密切人物，尽量指向名单其他人物的 name，note 用一句短语说明（不超过 15 字）；
6. 某个类别原文未出现则留空，不要编造，也不要把某一类的内容填到另一类。
只依据提供的摘录内容分析，未被收录的段落不要臆测。
最多输出 20 人，精选关系最密切、出场最重要的人物。
输出严格的 JSON（不要 markdown 代码块，不要多余文字），格式：
{"characters":[{"name":"","surname":"","courtesyName":"","aliases":[""],"title":"","clan":"","regime":"","identity":"","personality":"性格一句话","status":"","relations":[{"target":"对方姓名","type":"关系类型","note":"关系说明"}]}]}"""

    data class Context(
        val bookName: String = "",
        val author: String = "",
        val chapterIndex: Int = 0,
        val chapterCount: Int = 0,
        val chapterTitle: String = "",
        val selectedText: String = "",
        val pageText: String = "",
        val corpus: String = ""
    )

    /** 全量分析结果：主人物卡 + 同一份大语料里顺带识别出的其他人物（紧凑档案） */
    data class AnalyzeResult(val card: CharacterCard, val others: List<CharacterCard>)

    suspend fun analyze(context: Context, onProgress: ((Int) -> Unit)? = null): AnalyzeResult {
        val userPrompt = buildString {
            if (context.bookName.isNotEmpty()) append("书名：《${context.bookName}》")
            if (context.author.isNotEmpty()) append(" 作者：${context.author}")
            append("\n当前进度：第${context.chapterIndex + 1}章")
            if (context.chapterCount > 0) append(" / 共${context.chapterCount}章")
            if (context.chapterTitle.isNotEmpty()) append("「${context.chapterTitle}」")
            append("\n选中文本：${context.selectedText}")
            val recentStart = (context.chapterIndex + 1 - 200).coerceAtLeast(1)
            append("\n最近200章范围：第${recentStart}章至第${context.chapterIndex + 1}章（status 仅依据该范围内的节选总结）")
            val corpus = context.corpus.ifEmpty { context.pageText }
            if (corpus.isNotEmpty()) {
                append("\n已读内容节选（第1章至第${context.chapterIndex + 1}章，按时间顺序，围绕该人物出现位置截取，部分章节未收录）：\n")
                append(corpus)
            }
        }
        val content = AiClient.chatStream(SYSTEM_PROMPT, userPrompt, onProgress)
        return parseResult(content, context)
    }

    /**
     * 增量分析：只分析上次分析之后的新增章节；resume 由代码把模型返回的新增经历续接到旧履历，
     * 避免模型改写导致旧内容丢失
     */
    suspend fun analyzeIncremental(
        context: Context,
        oldCard: CharacterCard,
        onProgress: ((Int) -> Unit)? = null
    ): CharacterCard {
        val userPrompt = buildString {
            if (context.bookName.isNotEmpty()) append("书名：《${context.bookName}》")
            if (context.author.isNotEmpty()) append(" 作者：${context.author}")
            append("\n当前进度：第${context.chapterIndex + 1}章")
            if (context.chapterCount > 0) append(" / 共${context.chapterCount}章")
            if (context.chapterTitle.isNotEmpty()) append("「${context.chapterTitle}」")
            append("\n选中文本：${context.selectedText}")
            val recentStart = (context.chapterIndex + 1 - 200).coerceAtLeast(1)
            append("\n最近200章范围：第${recentStart}章至第${context.chapterIndex + 1}章（status 结合已有状态与新增节选更新）")
            val analyzedIndex = oldCard.spoilerChapterIndex + 1
            append("\n上次分析进度：第${analyzedIndex}章")
            if (oldCard.spoilerChapterTitle.isNotEmpty()) {
                append("「${oldCard.spoilerChapterTitle}」")
            }
            append("\n已有档案（JSON）：\n")
            append(cardJson(oldCard))
            val corpus = context.corpus.ifEmpty { context.pageText }
            if (corpus.isNotEmpty()) {
                val overlapStart = (oldCard.spoilerChapterIndex - 10).coerceAtLeast(0) + 1
                append("\n新增节选（第${overlapStart}章至第${context.chapterIndex + 1}章，按时间顺序，围绕该人物出现位置截取；第${analyzedIndex}章及之前为衔接内容）：\n")
                append(corpus)
            }
        }
        val content = AiClient.chatStream(INCREMENTAL_SYSTEM_PROMPT, userPrompt, onProgress)
        val json = extractJson(content)
        val obj = runCatching {
            gson.fromJson(json, com.google.gson.JsonObject::class.java)
        }.getOrNull() ?: throw IllegalStateException("AI 返回无法解析：${content.take(200)}")
        val card = parseCard(obj, context.selectedText, context.chapterIndex, context.chapterTitle)
        val resumeAdd = obj.get("resumeAdd")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
        card.resume = joinResume(oldCard.resume, resumeAdd)
        return card
    }

    private fun joinResume(old: String, add: String): String {
        val addition = add.trim()
        if (addition.isEmpty()) return old
        val base = old.trim()
        if (base.isEmpty()) return addition
        return base + "\n" + addition
    }

    private fun cardJson(card: CharacterCard): String =
        gson.toJson(com.google.gson.JsonObject().apply {
            addProperty("name", card.name)
            addProperty("surname", card.surname)
            addProperty("courtesyName", card.courtesyName)
            add("aliases", gson.toJsonTree(parseAliases(card)))
            addProperty("title", card.title)
            addProperty("clan", card.clan)
            addProperty("regime", card.regime)
            addProperty("identity", card.identity)
            addProperty("personality", card.personality)
            addProperty("status", card.status)
            addProperty("resume", card.resume)
            add("relations", gson.toJsonTree(parseRelations(card)))
        })

    data class BatchContext(
        val bookName: String = "",
        val author: String = "",
        val chapterIndex: Int = 0,
        val chapterCount: Int = 0,
        val chapterTitle: String = "",
        val corpus: String = ""
    )

    suspend fun analyzeBatch(
        context: BatchContext,
        onProgress: ((Int) -> Unit)? = null
    ): List<CharacterCard> {
        val userPrompt = buildString {
            if (context.bookName.isNotEmpty()) append("书名：《${context.bookName}》")
            if (context.author.isNotEmpty()) append(" 作者：${context.author}")
            append("\n当前进度：第${context.chapterIndex + 1}章")
            if (context.chapterCount > 0) append(" / 共${context.chapterCount}章")
            if (context.chapterTitle.isNotEmpty()) append("「${context.chapterTitle}」")
            if (context.corpus.isNotEmpty()) {
                append("\n已读内容节选（第1章至第${context.chapterIndex + 1}章，部分章节可能未收录）：\n")
                append(context.corpus)
            }
        }
        val content = AiClient.chatStream(BATCH_SYSTEM_PROMPT, userPrompt, onProgress)
        return parseCharacters(content, context.chapterIndex, context.chapterTitle)
    }

    data class NamedContext(
        val bookName: String = "",
        val author: String = "",
        val chapterIndex: Int = 0,
        val chapterCount: Int = 0,
        val chapterTitle: String = "",
        val namesText: String = "",
        val corpus: String = ""
    )

    suspend fun analyzeNamed(
        context: NamedContext,
        onProgress: ((Int) -> Unit)? = null
    ): List<CharacterCard> {
        val userPrompt = buildString {
            if (context.bookName.isNotEmpty()) append("书名：《${context.bookName}》")
            if (context.author.isNotEmpty()) append(" 作者：${context.author}")
            append("\n当前进度：第${context.chapterIndex + 1}章")
            if (context.chapterCount > 0) append(" / 共${context.chapterCount}章")
            if (context.chapterTitle.isNotEmpty()) append("「${context.chapterTitle}」")
            append("\n预提取的候选人物名单（按文中出现频率排序，可能混入非人名）：\n")
            append(context.namesText)
            if (context.corpus.isNotEmpty()) {
                append("\n已读内容摘录（候选人物出现位置附近的内容，章节可能不连续）：\n")
                append(context.corpus)
            }
        }
        val content = AiClient.chatStream(NAMED_SYSTEM_PROMPT, userPrompt, onProgress)
        return parseCharacters(content, context.chapterIndex, context.chapterTitle)
    }

    internal fun parse(content: String, context: Context): CharacterCard =
        parseResult(content, context).card

    private fun parseResult(content: String, context: Context): AnalyzeResult {
        val json = extractJson(content)
        val obj = runCatching {
            gson.fromJson(json, com.google.gson.JsonObject::class.java)
        }.getOrNull() ?: throw IllegalStateException("AI 返回无法解析：${content.take(200)}")
        val card = parseCard(obj, context.selectedText, context.chapterIndex, context.chapterTitle)
        val corpus = context.corpus.ifEmpty { context.pageText }
        val mainNames = (listOf(card.name, context.selectedText.trim()) + parseAliases(card))
            .filter { it.isNotBlank() }
            .toSet()
        val others = obj.getAsJsonArray("others")?.mapNotNull { item ->
            runCatching {
                parseCard(item.asJsonObject, "", context.chapterIndex, context.chapterTitle)
            }.getOrNull()
        }?.filter { other ->
            if (other.name.isBlank() || other.name in mainNames) return@filter false
            // 防幻觉：名字或别称必须真的在语料里出现过
            corpus.isEmpty() || corpus.contains(other.name) ||
                parseAliases(other).any { it.length >= 2 && corpus.contains(it) }
        }?.distinctBy { it.name }?.take(MAX_OTHERS) ?: emptyList()
        return AnalyzeResult(card, others)
    }

    private fun parseCharacters(
        content: String,
        chapterIndex: Int,
        chapterTitle: String
    ): List<CharacterCard> {
        val json = extractJson(content)
        val obj = runCatching {
            gson.fromJson(json, com.google.gson.JsonObject::class.java)
        }.getOrNull() ?: throw IllegalStateException("AI 返回无法解析：${content.take(200)}")
        val array = obj.getAsJsonArray("characters") ?: return emptyList()
        return array.mapNotNull { item ->
            runCatching {
                parseCard(item.asJsonObject, "", chapterIndex, chapterTitle)
            }.getOrNull()?.takeIf { it.name.isNotBlank() }
        }
    }

    private fun parseCard(
        obj: com.google.gson.JsonObject,
        fallbackName: String,
        chapterIndex: Int,
        chapterTitle: String
    ): CharacterCard {
        fun str(key: String) = obj.get(key)?.takeIf { !it.isJsonNull }?.asString ?: ""
        val aliases = obj.getAsJsonArray("aliases")
            ?.mapNotNull { it.takeIf { a -> !a.isJsonNull }?.asString } ?: emptyList()
        val relations = obj.getAsJsonArray("relations")?.mapNotNull {
            runCatching {
                val o = it.asJsonObject
                CharacterRelation(
                    target = o.get("target")?.takeIf { t -> !t.isJsonNull }?.asString ?: "",
                    type = o.get("type")?.takeIf { t -> !t.isJsonNull }?.asString ?: "",
                    note = o.get("note")?.takeIf { t -> !t.isJsonNull }?.asString ?: ""
                )
            }.getOrNull()
        } ?: emptyList()
        val name = str("name").ifEmpty { fallbackName }
        return CharacterCard(
            name = name,
            surname = str("surname"),
            courtesyName = str("courtesyName"),
            aliases = gson.toJson(aliases),
            title = str("title"),
            clan = str("clan"),
            regime = str("regime"),
            identity = str("identity"),
            personality = str("personality"),
            status = str("status"),
            resume = str("resume"),
            relationsJson = gson.toJson(relations),
            spoilerChapterIndex = chapterIndex,
            spoilerChapterTitle = chapterTitle,
            updatedAt = System.currentTimeMillis()
        )
    }

    fun parseAliases(card: CharacterCard): List<String> = runCatching {
        gson.fromJson<List<String>>(card.aliases, relationListTypeAlias)
    }.getOrNull() ?: emptyList()

    fun parseRelations(card: CharacterCard): List<CharacterRelation> = runCatching {
        gson.fromJson<List<CharacterRelation>>(card.relationsJson, relationListType)
    }.getOrNull() ?: emptyList()

    private val relationListTypeAlias = object : TypeToken<List<String>>() {}.type

    private fun extractJson(content: String): String {
        val start = content.indexOf('{')
        val end = content.lastIndexOf('}')
        if (start < 0 || end <= start) throw IllegalStateException("AI 返回不含 JSON：${content.take(200)}")
        return content.substring(start, end + 1)
    }
}
