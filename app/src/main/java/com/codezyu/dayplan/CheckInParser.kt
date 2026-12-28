package com.codezyu.dayplan

import kotlin.math.roundToInt

/** Converts a draft into food fragments, numeric entries and explicit observations. */
internal object CheckInParser {
    private val symptoms =
        listOf(
                Feeling.NAUSEA to "恶心|反胃|想吐|作呕|干呕|犯恶心|呕吐",
                Feeling.STOMACH to "胃不舒服|胃不适|胃难受|胃痛|胃疼|胃胀|肚子疼|肚子痛|肚子不舒服|腹痛|腹胀|拉肚子|腹泻",
                Feeling.DIZZY to "头晕|头昏|眩晕|晕乎乎|晕眩|头有点晕",
                Feeling.HEAD to "头痛|头疼|偏头痛|头有点疼",
                Feeling.SLEEPY to "犯困|想睡觉|困了|有点困|好困|很困|困倦",
                Feeling.ALERT to "挺清醒|很清醒|状态清醒|精神很好|精力充沛|我不困|现在不困",
                Feeling.DISTRACTED to "难以集中|很难集中|集中不了|没法集中|无法集中|分心|注意力不集中",
                Feeling.SWEAT to "出了很多汗|出了一身汗|出汗很多|大汗淋漓|满头大汗",
                Feeling.TIRED to "乏力|疲惫|疲劳|没精神|没力气|有点累|很累|好累|累了|累得慌",
                Feeling.TENSE to "压力大|压力很大|心烦|焦虑|紧张|烦躁",
                Feeling.EYES to
                    "(?:眼睛?|双眼)(?:也|还是|现在)?(?:有点|有些|很|好|特别)?(?:干涩|酸涩|酸痛|干|疼|痛|酸|累|涩|胀|不舒服|疲劳)",
                Feeling.EARS to "耳鸣|耳朵?(?:也|还是)?(?:有点|有些|很|好)?(?:累|疼|痛|胀|不舒服|难受)",
                Feeling.NECK to "(?:肩颈|颈椎|颈部|肩膀|脖子|肩背)(?:有点|有些|很|发)?(?:疼|痛|酸|累|僵|紧|不舒服|难受)",
                Feeling.MUSCLE to "(?:腰|后背|腿|肌肉|浑身)(?:有点|有些|很)?(?:疼|痛|酸|累|僵|紧|不舒服|难受)",
                Feeling.PALPITATIONS to "心悸|心慌|心跳很快|心跳好快",
                Feeling.CHEST to "胸痛|胸口疼|胸口痛|胸闷|胸口发紧",
                Feeling.BREATH to "喘不过气|呼吸困难|呼吸急促|气短",
                Feeling.HUNGER to "饥饿|饿",
                Feeling.THIRST to "口渴|有点渴|很渴|渴了|渴",
                Feeling.FULL to "吃撑|好撑|还撑|还饱|很饱|吃饱了",
                Feeling.OTHER to "身体不适|不舒服|不太舒服|不舒适|不太对劲|难受|不适|发冷|发热",
            )
            .map { it.first to Regex(it.second) }
    private val negated =
        Regex("""(?:不是|没有|没|无|并不|不再|不|不觉得|没有感觉|没有觉得|没有感到|没感觉到|不怎么)(?:太|再|感到|感觉|觉得|明显|那么|一点也)?$""")
    private val resolved = Regex("""^(?:感)?(?:已经|现在|好像)?(?:没了|消失了?|好了|缓解了?|恢复了?|不见了|过去了)""")
    private val allBetter =
        Regex(
            """^(?:我|现在|已经|感觉|身体|目前|都|完全|这会儿|症状|不适)*(?:好了|恢复了|舒服了|没事了|没不舒服了|都缓解了|缓解了|没事啦|恢复正常了)$"""
        )
    private val otherPerson = Regex("""(?:他|她|朋友|同事|爸爸|妈妈|家人|孩子|别人)(?:说|感觉|觉得|有|最近|现在|很|也|身体|在)""")
    private val past = Regex("""昨晚|昨天|前天|上周|去年|上次|以前""")
    private val planned =
        Regex(
            """(?:想|准备|打算|计划|还没|没|不想|不能|没有|要不要|如果|假如|将要|待会|等下|明天|明晚|下次|要)(?:再|去|好|了|先|过|晚上|中午|晚饭|午饭|早餐|吃点|多|少)*(?:吃|喝)|明天|明晚|计划|打算|准备|如果|假如|要是"""
        )
    private val mild = Regex("""有点|有些|稍微|轻微|一点|微微|有一点|有些许""")
    private val strong = Regex("""很|严重|剧烈|厉害|明显|特别|非常|强烈""")
    private val kcal = Regex("""(?i)(\d+(?:\.\d+)?)\s*(?:千卡|大卡|kcal|卡路里)""")
    private val water =
        Regex(
            """(?i)(?:喝(?:了|掉|过)?(?:约|大概)?|饮水|补水|喝水|水)(?:了|约|大概)?\s*(\d+(?:\.\d+)?)\s*(毫升|ml|升|l)\s*(?:的)?(?:矿泉水|白开水|温水|水)?"""
        )
    private val foodLead =
        Regex(
            """(?:吃(?:过|完|下|掉)?(?:了|的是|的|过)?|喝(?:过|完|下|掉)?(?:了|的是|的|过)?|晚餐|晚饭|早餐|早饭|午餐|午饭|夜宵|加餐|食物)(?:是|有|了|为|:|：)?"""
        )
    private val stopFood =
        Regex(
            """(?:吃完|喝完|洗完澡|洗过澡|洗了澡|洗澡|以后|然后|之后|现在|刚才|目前|我感|感觉|觉得|身体|有点|有些|肚子|我的|不舒服|每份|一共|总共|共计|合计|热量|摄入|大约含|含有|大概有)"""
        )
    private val nonMeal =
        Regex(
            """药片|吃药|胃药|吃不下|没吃|没喝|不吃|不喝|未吃|未喝|还没|没有吃|没有喝|不想吃|不想喝|没胃口|打算|今晚要|明天|明晚|不打算|运动消耗|消耗了?"""
        )
    private val personal =
        Regex(
            """我|你|他|她|家人|同事|同学|朋友|自己|电话|手机|地址|公司|学校|医院|微信|邮箱|先生|女士|[A-Za-z]{4,}|[0-9]{6,}|[@/<>:：=]|在|家里|请|告诉|医[生院]|药|治疗|后觉得|过敏"""
        )
    private val foodEnd =
        Regex(
            """(?:面|粉|饭|饺|饺子|馄饨|包子|肉|鸡|排|鱼|虾|蟹|蛋|菜|蔬菜|豆腐|汤|羹|饼|麻辣烫|火锅|烧烤|披萨|汉堡|薯条|包|吐司|糕|寿司|粥|奶|豆浆|茶|汁|咖啡|可乐|酒|水果|果|橙子|梨|瓜|蕉|莓|葡萄|馒头|玉米|麦片|酸奶|红薯|土豆|沙拉|串|牛排|水煮蛋|花生|米线|吐司|奶酪|车厘子|樱桃|豆干|鸡扒|花椰菜|酸辣粉)(?:洗完澡|洗过澡|洗了澡|洗澡)?$"""
        )
    private val separators =
        Regex("""[，,、；;。！？!?\n]+|(?:然后|而且|但是|还有|以及|另外|配了|又吃了|又喝了|再加|加上|和|跟|配|又(?=喝|吃))""")

    private fun mealName(s: String) =
        when {
            Regex("今晚|晚餐|晚饭|晚上").containsMatchIn(s) -> "晚餐"
            Regex("早上|早饭|早餐|今早").containsMatchIn(s) -> "早餐"
            Regex("中午|午饭|午餐").containsMatchIn(s) -> "午餐"
            "夜宵" in s -> "夜宵"
            "加餐" in s || "下午茶" in s -> "加餐"
            else -> ""
        }

    private val unknownDrink =
        Regex(
            """(?:刚|已经|我|才|又|现在|刚刚|刚才)*(?:喝过(?:了)?(?:水)?|喝水了|喝(?:了|完了)(?:一杯|半杯|一些|一口|口|一瓶|点|几口)?(?:白开水|温水|水))$"""
        )
    private val previousCup =
        Regex(
            """(?:刚才|刚刚|之前|上次)?(?:那|这)(?:一)?(?:杯|瓶|次)(?:喝的)?(?:水)?(?:其实|大约|有|是|喝了|约|为)*(\d+)(?:毫升|ml)""",
            RegexOption.IGNORE_CASE,
        )
    private val clock = Regex("""(?<!\d)([01]?\d|2[0-3])[:：]([0-5]\d)(?!\d)""")

    private fun times(s: String) =
        clock.findAll(s).map { it.groupValues[1].toInt() * 60 + it.groupValues[2].toInt() }.toList()

    private val halfBottle =
        Regex("""喝(?:掉|完|了)?半瓶(\d+)(?:ml|毫升)(?:的)?(?:矿泉水|纯净水|水)""", RegexOption.IGNORE_CASE)
    private val awayDuration = Regex("""([0-9一二两三四五六七八九十]+)(分钟|小时)""")
    private val noComputer = Regex("""线下会|线下开会|(?:没|没有|未|没在|没碰|不用|不在)(?:看|用|使用)?电脑|离开电脑""")

    fun parse(text: String, active: Set<Feeling> = emptySet(), lastDrink: Long? = null): CheckIn {
        val base = extract(text, active, lastDrink)
        val parts = mealParts(text, base.meal)
        if (parts.isEmpty()) return base
        val names = parts.flatMap { it.items }
        return base.copy(
            foods = names,
            meal = parts.map { it.name }.filter(String::isNotBlank).distinct().joinToString("、"),
            energy = base.energy,
            parts = parts.takeIf { it.size > 1 || it.first().minute != null }.orEmpty(),
        )
    }

    internal fun mealParts(text: String, fallback: String): List<MealPart> {
        val s = text.replace(Regex("""[ \t]+"""), "")
        val sections = MealText.sections(s)
        return sections.mapNotNull { portion ->
            val section = portion.trim('，', '、', ',', '。', '；', ' ', '\n')
            if (section.isEmpty()) return@mapNotNull null
            val pieces = separators.split(section)
            val cleaned =
                pieces.joinToString("、") { chunk ->
                    if (
                        planned.containsMatchIn(chunk) ||
                            nonMeal.containsMatchIn(chunk) ||
                            past.containsMatchIn(chunk) ||
                            otherPerson.containsMatchIn(chunk) ||
                            water.containsMatchIn(chunk) ||
                            noComputer.containsMatchIn(chunk)
                    )
                        chunk
                    else MealText.cleanPrefix(chunk)
                }
            val event = extract(cleaned, emptySet(), null)
            if (event.foods.isEmpty()) return@mapNotNull null
            val name =
                event.meal.ifBlank {
                    mealName(section).ifBlank { if (sections.size == 1) fallback else "" }
                }
            MealPart(name, event.foods, MealText.minute(pieces.first()))
        }
    }

    private fun extract(text: String, active: Set<Feeling>, lastDrink: Long?): CheckIn {
        val s = text.trim().replace(Regex("""[ \t]+"""), "").replace('．', '.')
        val period = times(s)
        val explicit =
            if (period.size == 2 && period[1] > period[0]) period[1] - period[0] else null
        val away =
            if (
                noComputer.containsMatchIn(s) &&
                    !otherPerson.containsMatchIn(s) &&
                    !past.containsMatchIn(s) &&
                    !planned.containsMatchIn(s) &&
                    "明天" !in s
            )
                explicit
                    ?: awayDuration
                        .find(s)
                        ?.let { m ->
                            IntentParser.number(m.groupValues[1])?.let { v ->
                                if (m.groupValues[2] == "小时") v * 60 else v
                            }
                        }
                        ?.takeIf { it in 1..DAY }
            else null
        var drinkMinute: Int? = null
        var drank = false
        var revision: Long? = null
        val marks = linkedMapOf<Feeling, FeelingChange>()
        val names = mutableListOf<String>()
        val wants = mutableListOf<String>()
        var calories = 0
        var ml = 0
        var meal = ""
        var foodList = false
        fun mark(kind: Feeling, degree: Degree) {
            marks[kind] = FeelingChange(kind, degree)
        }
        for (chunk in separators.split(s).filter { it.isNotEmpty() }) {
            val part = chunk.substringAfterLast("但现在").substringAfterLast("不过现在")
            if (!otherPerson.containsMatchIn(part) && !past.containsMatchIn(part)) {
                when {
                    Regex("可以等|能等|愿意等|等到晚饭").containsMatchIn(part) -> wants.add("可以等到用餐")
                    Regex("想提前吃|想早点吃|想现在吃").containsMatchIn(part) -> wants.add("希望提前用餐")
                    Regex("想吃甜|想吃点甜").containsMatchIn(part) -> wants.add("想吃甜食")
                }
            }
            if (
                otherPerson.containsMatchIn(part) ||
                    past.containsMatchIn(part) ||
                    planned.containsMatchIn(part) ||
                    Regex("例如|比如|可能会|能不能|是不是|会不会|要不要|假设").containsMatchIn(part)
            ) {
                foodList = false
                continue
            }
            val improved = Regex("好一些了?|好些了?|好一点了?|好点了|缓解一些|轻了些").containsMatchIn(part)
            if (
                improved || resolved.containsMatchIn(part.substringAfter("眼睛").substringAfter("耳朵"))
            ) {
                val target =
                    when {
                        "眼睛" in part -> Feeling.EYES
                        "耳朵" in part -> Feeling.EARS
                        else -> if (improved) active.singleOrNull() else null
                    }
                if (target != null && target in active) {
                    mark(target, if (improved) Degree.EASING else Degree.CLEARED)
                    continue
                }
            }
            if (unknownDrink.matches(clock.replace(part, ""))) {
                drank = true
                drinkMinute = times(part).singleOrNull()
            }
            val half = halfBottle.find(part)?.groupValues?.get(1)?.toIntOrNull()
            if (half != null) {
                ml += (half / 2.0).roundToInt()
                drinkMinute = times(part).singleOrNull()
                continue
            }
            if (lastDrink != null) {
                val correction = previousCup.find(part)?.groupValues?.get(1)?.toIntOrNull()
                if (correction != null && correction > 0) {
                    revision = lastDrink
                    ml = correction
                    continue
                }
            }
            if (allBetter.matches(part)) {
                val existing = active + marks.keys
                if (existing.size == 1 || "都" in part) existing.forEach { mark(it, Degree.CLEARED) }
                continue
            }
            val found = mutableListOf<Pair<Feeling, MatchResult>>()
            for ((tag, re) in symptoms) {
                for (hit in re.findAll(part)) {
                    if (
                        found.any {
                            it.second.range.first <= hit.range.first &&
                                it.second.range.last >= hit.range.last
                        }
                    )
                        continue
                    found.add(tag to hit)
                }
            }
            for ((tag, hit) in found.sortedBy { it.second.range.first }) {
                val before = part.take(hit.range.first)
                val after = part.drop(hit.range.last + 1)
                if (improved && tag in active) {
                    mark(tag, Degree.EASING)
                    continue
                }
                if (negated.containsMatchIn(before) || resolved.containsMatchIn(after)) {
                    if (tag in active || marks[tag]?.resolved == false) mark(tag, Degree.CLEARED)
                    continue
                }
                if ("会不会" in before || "担心" in before || "怕" in before || "比如" in before) continue
                val degree =
                    when {
                        strong.containsMatchIn(before.takeLast(4) + hit.value + after.take(3)) ->
                            Degree.STRONG
                        mild.containsMatchIn(before.takeLast(5) + hit.value + after.take(3)) ->
                            Degree.MILD
                        else -> Degree.PRESENT
                    }
                mark(tag, degree)
            }
            if (nonMeal.containsMatchIn(part)) {
                foodList = false
                continue
            }
            val prefix = part.take(found.minOfOrNull { it.second.range.first } ?: part.length)
            val lead = foodLead.findAll(prefix).lastOrNull()
            val mentionsMeal = lead != null || foodList || foodEnd.containsMatchIn(prefix)
            if (meal.isBlank() && mentionsMeal) meal = mealName(prefix)
            if (!Regex("每100|每份|每克|目标|还差|剩余|消耗|预计|需要|计划").containsMatchIn(part)) {
                for (m in kcal.findAll(prefix)) calories +=
                    m.groupValues[1].toDoubleOrNull()?.roundToInt() ?: 0
            }
            val w = water.find(prefix)
            if (
                w != null &&
                    ("水" in w.value ||
                        "水" in prefix.substringBefore(w.value) ||
                        prefix.endsWith("水"))
            ) {
                drinkMinute = times(part).singleOrNull()
                val q = w.groupValues[1].toDoubleOrNull() ?: 0.0
                ml +=
                    (if (w.groupValues[2].lowercase() in listOf("l", "升")) q * 1000 else q)
                        .roundToInt()
            }
            if (
                !mentionsMeal ||
                    w != null ||
                    Regex("能等|等到|没吃|吃撑|吃饱|暂时不|等会|还没|提前|吃什么").containsMatchIn(prefix)
            ) {
                foodList = false
                continue
            }
            val start = lead?.range?.last?.plus(1) ?: 0
            val raw = prefix.drop(start).trimStart('了', '是', '有', '：', ':')
            val phrase =
                stopFood
                    .split(raw, limit = 2)
                    .first()
                    .let { kcal.replace(it, "") }
                    .trim('了', '的', '和', '约', '，')
            if (phrase.isEmpty()) {
                foodList = lead != null
                continue
            }
            if (
                phrase.endsWith("水") ||
                    phrase == "饭" ||
                    phrase in listOf("什么", "东西", "点东西", "点", "一些", "饱", "好", "完", "过") ||
                    personal.containsMatchIn(phrase) ||
                    !phrase.matches(Regex("""[\p{IsHan}0-9.a-zA-Z]+"""))
            )
                continue
            if (
                foodEnd.containsMatchIn(phrase) ||
                    lead != null &&
                        Regex("^(?:[一二两三四五六七八九十半0-9]+)(?:份|碗|斤|克|个|块|杯|片|瓶|包)")
                            .containsMatchIn(phrase)
            ) {
                names.addAll(MealText.separate(phrase))
                foodList = found.isEmpty()
            }
        }
        val energy = if (calories > 0) MealEnergy(calories, calories, AmountOrigin.USER) else null
        return CheckIn(
            names,
            energy,
            ml.takeIf { it > 0 },
            marks.values.toList(),
            meal,
            wants.distinct(),
            drinkUnknown = drank && ml == 0,
            replacesDrink = revision,
            offlineMinutes = away,
            offlineEnd = if (explicit != null && away != null) period.last() else null,
            drinkMinute = if (revision == null) drinkMinute else null,
        )
    }
}
