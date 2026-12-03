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

    private const val SYSTEM_PROMPT = """你是一名小说阅读助手，负责整理人物档案。
用户会提供书名、当前阅读进度、选中的文本，以及从第一章到当前章节的已读正文节选（可能较长且不连续）。
请先在上下文中定位「选中文本」所指的具体人物——选中文本可能是本名、姓氏称谓、字号、别称或职务称谓，需结合上下文判断具体是谁，再通读全部已读内容，综合整理该人物的完整档案。
只依据提供的节选内容分析，未被收录的章节不要臆测。
必须严格区分以下类别，不得混淆：
- name：姓名，本名全名
- surname：姓氏
- courtesyName：字号，即表字、号、道号等
- aliases：别称，即绰号、昵称、他人称呼等（不含字号）
- title：职务，即职位、头衔、官衔、门派职务等
- clan：家族，即家族、门派、势力归属
- identity：身份概述与阵营
若原文中某类别未出现，对应字段输出空字符串或空数组，不要编造，也不要把某一类的内容填到另一类。
绝不剧透当前进度之后的情节，只依据已读内容分析。
输出严格的 JSON（不要 markdown 代码块，不要多余文字），格式：
{"name":"","surname":"","courtesyName":"","aliases":[""],"title":"","clan":"","identity":"","personality":"性格一句话","status":"截至当前进度的处境与状态","relations":[{"target":"对方姓名","type":"关系类型","note":"关系说明"}]}"""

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
- identity：身份概述与阵营
3. status 为该人物截至当前进度的处境与状态；不得剧透当前进度之后的情节；
4. 同一人物的不同称呼合并为一个条目，不要重复列出；
5. 某个类别原文未出现则留空，不要编造，也不要把某一类的内容填到另一类。
只依据提供的节选内容分析，未被收录的章节不要臆测。
输出严格的 JSON（不要 markdown 代码块，不要多余文字），格式：
{"characters":[{"name":"","surname":"","courtesyName":"","aliases":[""],"title":"","clan":"","identity":"","personality":"性格一句话","status":"","relations":[{"target":"对方姓名","type":"关系类型","note":"关系说明"}]}]}"""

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
- identity：身份概述与阵营
4. status 为该人物截至当前进度的处境与状态；不得剧透当前进度之后的情节；
5. relations 要具体（如 师徒/父子/兄弟/主从/敌对/盟友/同僚），尽量指向名单其他人物的 name；
6. 某个类别原文未出现则留空，不要编造，也不要把某一类的内容填到另一类。
只依据提供的摘录内容分析，未被收录的段落不要臆测。
最多输出 20 人，精选关系最密切、出场最重要的人物。
输出严格的 JSON（不要 markdown 代码块，不要多余文字），格式：
{"characters":[{"name":"","surname":"","courtesyName":"","aliases":[""],"title":"","clan":"","identity":"","personality":"性格一句话","status":"","relations":[{"target":"对方姓名","type":"关系类型","note":"关系说明"}]}]}"""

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

    fun analyze(context: Context): CharacterCard {
        val userPrompt = buildString {
            if (context.bookName.isNotEmpty()) append("书名：《${context.bookName}》")
            if (context.author.isNotEmpty()) append(" 作者：${context.author}")
            append("\n当前进度：第${context.chapterIndex + 1}章")
            if (context.chapterCount > 0) append(" / 共${context.chapterCount}章")
            if (context.chapterTitle.isNotEmpty()) append("「${context.chapterTitle}」")
            append("\n选中文本：${context.selectedText}")
            val corpus = context.corpus.ifEmpty { context.pageText }
            if (corpus.isNotEmpty()) {
                append("\n已读内容节选（第1章至第${context.chapterIndex + 1}章，部分章节可能未收录）：\n")
                append(corpus)
            }
        }
        val content = AiClient.chat(SYSTEM_PROMPT, userPrompt)
        return parse(content, context)
    }

    data class BatchContext(
        val bookName: String = "",
        val author: String = "",
        val chapterIndex: Int = 0,
        val chapterCount: Int = 0,
        val chapterTitle: String = "",
        val corpus: String = ""
    )

    fun analyzeBatch(context: BatchContext): List<CharacterCard> {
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
        val content = AiClient.chat(BATCH_SYSTEM_PROMPT, userPrompt)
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

    fun analyzeNamed(context: NamedContext): List<CharacterCard> {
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
        val content = AiClient.chat(NAMED_SYSTEM_PROMPT, userPrompt)
        return parseCharacters(content, context.chapterIndex, context.chapterTitle)
    }

    internal fun parse(content: String, context: Context): CharacterCard {
        val json = extractJson(content)
        val obj = runCatching {
            gson.fromJson(json, com.google.gson.JsonObject::class.java)
        }.getOrNull() ?: throw IllegalStateException("AI 返回无法解析：${content.take(200)}")
        return parseCard(obj, context.selectedText, context.chapterIndex, context.chapterTitle)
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
            identity = str("identity"),
            personality = str("personality"),
            status = str("status"),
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
