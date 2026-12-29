package com.codezyu.dayplan

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

const val DAY = 1440
private val clockFormat = DateTimeFormatter.ofPattern("HH:mm")

fun Int.clock(): String =
    LocalTime.ofSecondOfDay(Math.floorMod(this, DAY) * 60L).format(clockFormat)

fun Int.duration(): String =
    when {
        this < 60 -> "$this 分钟"
        this % 60 == 0 -> "${this / 60} 小时"
        else -> "${this / 60} 小时 ${this % 60} 分钟"
    }

fun LocalTime.minuteOfDay() = hour * 60 + minute

fun LocalDate.atMinute(minute: Int): LocalDateTime = atStartOfDay().plusMinutes(minute.toLong())

enum class Pace(val label: String) {
    USUAL("常规"),
    LIGHT("舒缓"),
    LONG("长段专注"),
}

enum class Energy(val label: String) {
    AUTO("自动"),
    TIRED("有点累"),
    NORMAL("正常"),
    GOOD("精力好"),
}

enum class Age(val label: String) {
    UNKNOWN("未设置"),
    ADULT("18–60 岁"),
    MATURE("61–64 岁"),
    SENIOR("65 岁以上"),
}

// Older profiles have only the two endpoints of the midday window.
fun defaultRestStart(lunch: Int, resume: Int) = lunch + minOf(60, (resume - lunch) / 2)

fun defaultBreakfast(wake: Int, lunch: Int) = minOf(wake + 30, maxOf(wake, lunch - 25))

fun defaultDinner(wake: Int, resume: Int, bed: Int): Int {
    val night = if (bed <= wake) bed + DAY else bed
    return (18 * 60 + 30).coerceIn(resume, maxOf(resume, night - 35))
}

data class Profile(
    val wake: Int = 420,
    val office: Int = 540,
    val lunch: Int = 720,
    val resume: Int = 840,
    val leave: Int = 1080,
    val bed: Int = 1380,
    val workDays: Set<Int> = (1..5).toSet(),
    val commute: Int = 30,
    val shortBreaks: Boolean = true,
    val netMinutes: Int? = null,
    val age: Age = Age.UNKNOWN,
    val waterAllowed: Boolean = false,
    val movement: Boolean = true,
    val nap: Boolean = false,
    val outdoor: Boolean = true,
    val caffeine: Boolean = false,
    val activityMinutes: Int = 25,
    val personalMinutes: Int = 0,
    val personalGoal: String = "个人计划",
    val managed: Set<String> = emptySet(),
    val officeApps: Set<String> = emptySet(),
    val reminders: Boolean = true,
    val restStart: Int = defaultRestStart(lunch, resume),
    val breakfast: Int = defaultBreakfast(wake, lunch),
    val dinner: Int = defaultDinner(wake, resume, bed),
    val activeKcalGoal: Int? = null,
    val quickWaterMl: Int? = null,
    val measurements: Measurements = Measurements(),
    val waterGoalMl: Int? = null,
    val foodLimitKcal: Int? = null,
) {
    val night
        get() = if (bed <= wake) bed + DAY else bed

    val privateApps
        get() = managed - officeApps

    val totalWindow: Int
        get() {
            val morning =
                if (commute > 0 && breakfast < office && breakfast + 10 > office - commute) office
                else breakfast
            val breakfastWork =
                (minOf(morning + 25, lunch) - maxOf(morning, office)).coerceAtLeast(0)
            val dinnerWork = (minOf(dinner + 35, leave) - maxOf(dinner, resume)).coerceAtLeast(0)
            return lunch - office + leave - resume - breakfastWork - dinnerWork
        }

    fun issue(): String? =
        when {
            listOf(wake, breakfast, office, lunch, restStart, resume, dinner, leave, bed).any {
                it !in 0 until DAY
            } -> "请使用 24 小时制"
            wake == bed -> "起床和就寝时间需要分开"
            breakfast !in wake until lunch -> "早餐应在起床后、午餐前"
            lunch >= restStart || restStart >= resume -> "午餐要早于午休，午休要早于复工"
            dinner !in resume until night -> "晚餐应在午休结束后、就寝前"
            !(wake <= office - commute &&
                office < lunch &&
                resume < leave &&
                leave + commute <= night) -> "请按起床、通勤、上班、午餐、午休、复工、下班和就寝的顺序设置"
            netMinutes != null && netMinutes !in 1..totalWindow ->
                "扣除用餐和午休后，最多可安排 ${totalWindow.duration()} 工作"
            personalMinutes > 0 && personalGoal.isBlank() -> "请为个人计划填写名称"
            activeKcalGoal != null && activeKcalGoal <= 0 -> "活动目标请输入正整数，留空可取消"
            waterGoalMl != null && waterGoalMl <= 0 -> "饮水目标请输入正整数"
            foodLimitKcal != null && foodLimitKcal <= 0 -> "摄入上限请输入正整数"
            else -> null
        }
}

data class Appointment(
    val start: Int,
    val end: Int,
    val name: String,
    val working: Boolean = false,
)

data class Shift(val start: Int, val end: Int)

data class Changes(
    val energy: Energy = Energy.AUTO,
    val workday: Boolean? = null,
    val overtimeEnd: Int? = null,
    val extraWork: Int = 0,
    val netMinutes: Int? = null,
    val noExercise: Boolean = false,
    val events: List<Appointment> = emptyList(),
    val skipped: Set<String> = emptySet(),
    val deferred: Map<String, Int> = emptyMap(),
    val shift: Shift? = null,
)

enum class Kind(val label: String) {
    START("起床洗漱"),
    BREAKFAST("早餐"),
    GO("上班路上"),
    WORK("专注工作"),
    PAUSE("离屏休息"),
    LUNCH("午餐"),
    INBOX("集中看消息"),
    NAP("午睡"),
    HOME("下班路上"),
    DINNER("晚餐"),
    MOVE("轻松活动"),
    GOAL("个人计划"),
    FREE("自由时间"),
    WIND("睡前收尾"),
    SLEEP("睡觉"),
    EVENT("临时安排"),
    EXTRA("加班"),
    QUIET("放松一下"),
}

data class Block(
    val id: String,
    val kind: Kind,
    val start: Int,
    val end: Int,
    val title: String = kind.label,
    val note: String = "",
    val why: String = "",
    val evidence: List<String> = emptyList(),
    val fixed: Boolean = false,
    val work: Boolean = false,
    val notify: Boolean = false,
) {
    val length
        get() = end - start

    val range
        get() = "${start.clock()} – ${end.clock()}"

    fun covers(minute: Int) = minute in start until end
}

data class Plan(
    val date: LocalDate,
    val blocks: List<Block>,
    val pace: Pace,
    val conflicts: List<String> = emptyList(),
    val observations: List<String> = emptyList(),
    val ai: Boolean = false,
    val dayLabel: String = "",
) {
    val workMinutes
        get() = blocks.filter { it.work }.sumOf { it.length }

    val restMinutes
        get() = blocks.filter { it.kind == Kind.PAUSE }.sumOf { it.length }

    fun current(minute: Int) = blocks.firstOrNull { it.covers(minute) }

    fun next(minute: Int) = blocks.firstOrNull { it.start > minute }
}

fun planDate(now: LocalDateTime, profile: Profile): LocalDate =
    if (now.toLocalTime().minuteOfDay() < profile.wake) now.toLocalDate().minusDays(1)
    else now.toLocalDate()

fun LocalDateTime.offsetFrom(date: LocalDate): Int =
    ((toLocalDate().toEpochDay() - date.toEpochDay()) * DAY + toLocalTime().minuteOfDay()).toInt()
