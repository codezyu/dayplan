package com.codezyu.dayplan

import java.time.LocalDate

data class Edit(val date: LocalDate, val changes: Changes, val summary: String)

/** Only the recognized schedule fields are kept. The input string never leaves the phone. */
object IntentParser {
    private const val digits = "0-9零〇一二两三四五六七八九十"
    private val time =
        Regex(
            """(凌晨|早上|上午|中午|下午|傍晚|晚上|晚)?([$digits]{1,3})(?:[:：]([0-9]{1,2})|[点时](半|[$digits]{1,3}分?)?)"""
        )
    private val duration = Regex("""([$digits]+(?:[.]5)?)(?:个)?(半)?(小时|分钟)(半|[$digits]+分(?:钟)?)?""")

    fun number(text: String): Int? {
        text.toIntOrNull()?.let {
            return it
        }
        if (text.isBlank()) return null
        val cn = text.replace('两', '二').replace('〇', '零')
        val ten = cn.indexOf('十')
        if (ten != -1) {
            val high = if (ten == 0) 1 else number(cn.take(ten)) ?: return null
            val low = if (ten == cn.lastIndex) 0 else number(cn.drop(ten + 1)) ?: return null
            return high * 10 + low
        }
        return cn.map { "零一二三四五六七八九".indexOf(it) }
            .joinToString("")
            .toIntOrNull()
            ?.takeIf { it >= 0 }
    }

    fun parse(input: String, today: LocalDate, p: Profile, old: Changes): Edit? {
        val s =
            input
                .replace(" ", "")
                .replace("明日", "明天")
                .replace("明晚", "明天晚上")
                .replace(Regex("(?<![个$digits])半小时"), "30分钟")
        val date = if ("明天" in s) today.plusDays(1) else today
        fun edit(c: Changes, message: String) = Edit(date, c, message)
        if ("恢复默认" in s || "恢复原计划" in s) return edit(Changes(), "恢复当天的常规安排")
        if ("不加班" in s || "取消加班" in s)
            return edit(old.copy(overtimeEnd = null, extraWork = 0, shift = null), "取消加班安排")
        if ("加班" !in s && ("放假" in s || "休假" in s || "不上班" in s || "请假" in s || "休息日" in s))
            return edit(old.withMode(DayMode.LEAVE), "按休息日安排")
        if ("照常上班" in s || "工作日" in s || "要上班" in s || "补班" in s)
            return edit(old.withMode(DayMode.OFFICE), "按工作日安排")
        if (Regex("不.*(运动|健身|散步|锻炼)").containsMatchIn(s) || "取消运动" in s)
            return edit(old.copy(noExercise = true), "不安排运动")
        val times = time.findAll(s).toList()
        fun clock(m: MatchResult, reference: Int? = null): Int? {
            val (whenWord, h, m1, m2) = m.destructured
            var hour = number(h) ?: return null
            if (hour !in 0..23) return null
            val minute =
                when {
                    m1.isNotEmpty() -> number(m1) ?: return null
                    m2 == "半" -> 30
                    m2.isNotEmpty() -> number(m2.removeSuffix("分")) ?: return null
                    else -> 0
                }
            if (minute !in 0..59) return null
            if (
                hour in 1..11 &&
                    (whenWord in listOf("下午", "晚上", "晚", "傍晚") ||
                        whenWord == "中午" && hour <= 3 ||
                        whenWord.isEmpty() &&
                            (reference != null && reference >= 720 ||
                                "今晚" in s ||
                                "明晚" in s ||
                                "加班到" in s))
            )
                hour += 12
            if (hour == 12 && whenWord == "凌晨") hour = 0
            val value = hour * 60 + minute
            return if (value < p.wake && p.night >= DAY) value + DAY else value
        }
        if (times.size == 2) {
            val from = clock(times[0]) ?: return null
            val to = clock(times[1], from) ?: return null
            if (to <= from) return null
            if ("加班" in s && ("假" in s || "周末" in s || old.workday == false || old.shift != null))
                return edit(
                    old.withMode(DayMode.SHIFT, Shift(from, to)),
                    "加班 ${from.clock()} – ${to.clock()}",
                )
            val meeting = "会议" in s || "开会" in s
            val active = meeting || "工作" in s || "加班" in s
            val name =
                when {
                    meeting -> "会议"
                    active -> "工作"
                    else -> "预留时间"
                }
            val e = Appointment(from, to, name, active)
            return edit(old.copy(events = old.events + e), "${from.clock()} – ${to.clock()}  $name")
        }
        if ("加班" in s && times.size == 1) {
            val end = clock(times.first()) ?: return null
            if (old.shift != null)
                return edit(old.copy(shift = old.shift.copy(end = end)), "加班到 ${end.clock()}")
            return edit(old.copy(overtimeEnd = end, extraWork = 0), "加班到 ${end.clock()}")
        }
        val match = duration.find(s)
        if (match != null && ("加班" in s || "工作" in s)) {
            val (n, before, unit, after) = match.destructured
            val amount = n.toDoubleOrNull() ?: number(n)?.toDouble() ?: return null
            val extra =
                when {
                    before == "半" || after == "半" -> 30
                    after.isNotEmpty() -> number(after.substringBefore("分")) ?: return null
                    else -> 0
                }
            val minutes = (amount * if (unit == "小时") 60 else 1).toInt() + extra
            if (minutes !in 1..DAY) return null
            if ("加班" in s || "额外" in s || "晚上" in s || "今晚" in s || "明晚" in s)
                return edit(
                    old.copy(extraWork = minutes, overtimeEnd = null),
                    "另留 ${minutes.duration()} 工作时间",
                )
            return edit(old.copy(netMinutes = minutes), "保证净工作 ${minutes.duration()}")
        }
        if (Regex("很累|困了|想睡|有点累|疲惫|疲劳|睡得不好|没睡好|没精神|比较累").containsMatchIn(s))
            return edit(old.copy(energy = Energy.TIRED), "放缓节奏")
        if (Regex("精神好|精力好|精神不错|状态好").containsMatchIn(s))
            return edit(old.copy(energy = Energy.GOOD), "今天精力好")
        if ("正常" in s) return edit(old.copy(energy = Energy.NORMAL), "今天状态正常")
        return null
    }
}
