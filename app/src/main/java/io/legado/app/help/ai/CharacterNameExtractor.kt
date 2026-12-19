package io.legado.app.help.ai

/**
 * 本地人名候选提取：常见姓氏 + 相邻汉字组合 + 词频/上下文评分。
 * 目标是高召回，把“从全文里找人名”从模型里挪到代码里；少量误判交给模型校验剔除。
 */
object CharacterNameExtractor {

    private val compoundSurnames = listOf(
        "欧阳", "司马", "上官", "诸葛", "慕容", "宇文", "长孙", "尉迟", "独孤", "南宫",
        "东方", "皇甫", "公孙", "令狐", "夏侯", "申屠", "呼延", "端木", "百里", "东郭",
        "西门", "轩辕", "司徒", "司空", "太史", "澹台", "淳于", "拓跋", "梁丘", "左丘",
        "濮阳", "宗政", "公良", "谷梁", "段干", "闻人", "微生", "羊舌", "归海", "南门",
        "东门", "万俟", "赫连", "钟离", "闾丘", "鲜于", "子车", "颛孙", "巫马", "公西",
        "漆雕", "乐正", "壤驷", "夹谷", "宰父", "第五", "乞伏", "秃发", "沮渠", "北宫"
    )

    private val compoundFirstFlags = BooleanArray(0x10000).also { flags ->
        compoundSurnames.forEach { flags[it[0].code] = true }
    }

    private val singleSurnames = (
        "赵钱孙李周吴郑王冯陈褚卫蒋沈韩杨朱秦尤许何吕施张孔曹严华金魏陶姜" +
            "戚谢邹喻柏水窦章云苏潘葛奚范彭郎鲁韦昌马苗凤花方俞任袁柳鲍史唐" +
            "费廉岑薛雷贺倪汤滕殷罗毕郝邬安常乐于时傅皮卞齐康伍余元卜顾孟平" +
            "黄和穆萧尹姚邵湛汪祁毛禹狄米贝明臧计伏成戴谈宋茅庞熊纪舒屈项祝" +
            "董梁杜阮蓝闵席季麻强贾路娄危江童颜郭梅盛林刁钟徐邱骆高夏蔡田樊" +
            "胡凌霍虞万支柯昝管卢莫经房裘缪干解应宗丁宣邓郁单杭洪包左石崔吉" +
            "钮龚程嵇邢滑裴陆荣翁荀羊惠甄曲封芮储靳汲糜松井富巫乌焦巴弓牧隗" +
            "山谷车侯班仰秋仲伊宫宁仇栾暴甘厉戎祖武符刘景詹束龙叶幸司韶郜黎" +
            "蓟薄印宿白怀蒲从鄂索咸籍赖卓蔺屠蒙池乔阴胥苍双闻莘党翟谭贡劳逄" +
            "姬申扶堵冉宰郦雍桑桂濮牛寿通边扈燕冀浦尚农温别庄晏柴瞿阎慕连茹" +
            "习艾鱼容向古易慎戈廖庾终暨居衡步耿满弘匡国文寇广禄沃利蔚越隆师" +
            "巩聂晁融冷辛简饶曾沙鞠丰巢关蒯相查后荆红游竺权盖益桓苻"
        ).toHashSet()

    private val singleSurnameFlags = BooleanArray(0x10000).also { flags ->
        singleSurnames.forEach { flags[it.code] = true }
    }

    /** 不宜作为名字（后两字）的常见功能字/虚词，避免「刘舆是」「唐剑则」这类截断 */
    private val blockedGivenChars = (
        "的了着过是在不没未别被把对向从于为以之其此该各每请让使得很太更最" +
            "却只才再还便且因而所能会要可应须等们这那哪谁何什怎吗呢吧啊呀哦嗯" +
            "我你他她它咱您一二三四五六七八九十百千万两几又已都将刚正上下前后" +
            "里外中大小老新者室府家氏军城州县郡朝代殿堂楼阁园庄寨门路街巷爷兄" +
            "臣民官兵宫"
        ).toHashSet()

    /** 常见非人名词，避免地名/称谓/日常词占用候选名额 */
    private val commonWords = setOf(
        "高兴", "方向", "方面", "方法", "白天", "黄金", "石头", "马上", "马车", "江湖",
        "何时", "何必", "何况", "于是", "平安", "王道", "唐宋", "汉唐", "刘宋", "曹魏",
        "萧梁", "长安", "洛阳", "金陵", "江南", "江北", "江东", "江西", "山东", "山西",
        "河南", "河北", "黄河", "长江", "云南", "东西", "东北", "东南", "西南", "西北",
        "万里", "万岁", "文明", "文化", "成为", "平时", "时代", "时间", "时候", "方程",
        "关于", "关系", "相关", "相对", "相同", "如何", "何处", "何人", "何事", "何等",
        "老大", "老头", "老家", "老夫", "老爷", "老婆", "少年", "少爷", "小姐", "大人",
        "将军", "都尉", "刺史", "太守", "从事", "从来", "从此", "从而", "从前", "从未",
        "王子", "公子", "君子", "弟子", "小子", "父子", "母子", "妻子", "男子", "女子",
        "才子", "世子", "夫子", "大王", "王爷", "王室", "王法", "王国", "周礼", "晋书",
        "汉书", "史记", "春秋", "尚书", "诗经", "易经", "周书", "王室", "宗室"
    )

    private val speechChars = "道说曰问答喊叫笑喝骂叹嚷吼劝怒哼".toSet()

    private val titleWords = listOf(
        "将军", "大人", "老爷", "公子", "姑娘", "夫人", "先生", "都尉", "刺史",
        "太守", "尚书", "主公", "令君", "殿下", "阁下", "军师", "兄"
    )

    data class Candidate(val name: String, val score: Int)

    fun extract(texts: List<String>, limit: Int = 50): List<String> {
        val counts = HashMap<String, Int>()
        val chapterHits = HashMap<String, Int>()
        val boosts = HashMap<String, Int>()
        for (text in texts) {
            val seen = HashSet<String>()
            var i = 0
            val n = text.length
            while (i < n) {
                val c = text[i]
                var surnameLen = 0
                if (compoundFirstFlags[c.code]) {
                    for (s in compoundSurnames) {
                        if (s[0] == c && text.startsWith(s, i)) {
                            surnameLen = s.length
                            break
                        }
                    }
                }
                if (surnameLen == 0 && singleSurnameFlags[c.code]) surnameLen = 1
                if (surnameLen == 0) {
                    i++
                    continue
                }
                for (givenLen in 1..2) {
                    val end = i + surnameLen + givenLen
                    if (end > n) break
                    val givenChar = text[end - 1]
                    if (givenChar in blockedGivenChars) break
                    if (!isHan(givenChar)) break
                    val name = text.substring(i, end)
                    if (name in commonWords) continue
                    counts.merge(name, 1, Int::plus)
                    if (seen.add(name)) chapterHits.merge(name, 1, Int::plus)
                    if (end < n) {
                        val next = text[end]
                        if (next in speechChars) {
                            boosts.merge(name, 1, Int::plus)
                        } else {
                            for (w in titleWords) {
                                if (text.startsWith(w, end)) {
                                    boosts.merge(name, 1, Int::plus)
                                    break
                                }
                            }
                        }
                    }
                }
                i++
            }
        }
        if (counts.isEmpty()) return emptyList()
        val minHits = if (texts.size >= 3) 2 else 1
        val scored = counts.mapNotNull { (name, count) ->
            val hits = chapterHits[name] ?: 0
            val boost = boosts[name] ?: 0
            val keep = when (name.length) {
                2 -> count >= 2 && hits >= minHits && (boost > 0 || count >= 4)
                else -> count >= 2 && hits >= 1
            }
            if (!keep) null else Candidate(name, count + hits * 2 + boost * 3)
        }.sortedWith(
            compareByDescending<Candidate> { it.name.length }
                .thenByDescending { it.score }
        )
        val kept = ArrayList<Candidate>()
        for (cand in scored) {
            val contained = kept.any { longer ->
                cand.name.length < longer.name.length &&
                    longer.name.contains(cand.name) &&
                    (counts[cand.name] ?: 0) <= (counts[longer.name] ?: 0) + 2
            }
            if (!contained) kept.add(cand)
        }
        return kept.sortedByDescending { it.score }
            .take(limit)
            .map { it.name }
    }

    private fun isHan(c: Char): Boolean = c in '\u4E00'..'\u9FFF'
}
