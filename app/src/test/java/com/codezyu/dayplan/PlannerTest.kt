package com.codezyu.dayplan

import java.time.LocalDate
import java.time.LocalDateTime
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PlannerTest {
    private val date = LocalDate.of(2026, 12, 28)
    private val p = Profile()
    private val pause =
        Block(
            "break-am-0",
            Kind.PAUSE,
            595,
            600,
            note = "起身",
            notify = true,
            evidence = listOf("W01"),
        )
    private val work = Block("work-540", Kind.WORK, 540, 595, work = true, fixed = true)
    private val next = Block("work-600", Kind.WORK, 600, 720, work = true, fixed = true)
    private val plan = Plan(date, listOf(work, pause, next), Pace.USUAL)

    private fun parse(s: String) = IntentParser.parse(s, date, p, Changes())

    @Test
    fun naturalInput() {
        assertEquals(1290, parse("今晚加班到九点半")!!.changes.overtimeEnd)
        assertEquals(1290, parse("今天加班到21:30")!!.changes.overtimeEnd)
        assertEquals(60, parse("晚上工作 1 小时")!!.changes.extraWork)
        assertEquals(90, parse("加班一个小时半")!!.changes.extraWork)
        assertEquals(90, parse("今晚加班一个半小时")!!.changes.extraWork)
        assertEquals(30, parse("额外工作半小时")!!.changes.extraWork)
        assertEquals(80, parse("晚上工作一小时二十分钟")!!.changes.extraWork)
        assertEquals(390, parse("工作6.5小时")!!.changes.netMinutes)
        assertEquals(Energy.TIRED, parse("我今天有点累")!!.changes.energy)
        assertTrue(parse("我不想运动了")!!.changes.noExercise)
        assertEquals(false, parse("明天休假")!!.changes.workday)
        assertEquals(date.plusDays(1), parse("明天休假")!!.date)
        assertEquals(
            Appointment(900, 960, "会议", true),
            parse("下午三点到四点开会")!!.changes.events.single(),
        )
        assertEquals(
            Appointment(900, 960, "预留时间", false),
            parse("15:00-16:00 王先生有事")!!.changes.events.single(),
        )
        assertNull(parse("下午三点到两点开会"))
        assertNull(parse("加班到25:10"))
        assertNull(parse("暂时未知"))
    }

    @Test
    fun lunchAndRestAreIndependentAndKeepLegacyWorkHours() {
        val updated = p.copy(lunch = 701, restStart = 762, resume = 823)
        assertNull(updated.issue())
        assertEquals(updated, profileFrom(updated.json()))
        assertEquals(updated.totalWindow, updated.copy(restStart = 772).totalWindow)
        assertNotNull(updated.copy(restStart = 701).issue())
        assertNotNull(updated.copy(restStart = 823).issue())

        val old = updated.json().apply { remove("restStart") }
        val restored = profileFrom(old)
        assertEquals(701, restored.lunch)
        assertEquals(823, restored.resume)
        assertTrue(restored.restStart in 702..822)
        assertEquals(780, profileFrom(p.json().apply { remove("restStart") }).restStart)
        assertEquals(745, defaultRestStart(730, 760))
    }

    @Test
    fun regularMealsRoundTripAndReduceOnlyTheirWorkingMinutes() {
        val p =
            Profile(
                wake = 480,
                office = 630,
                lunch = 780,
                restStart = 810,
                resume = 840,
                leave = 1260,
                bed = 1410,
            )
        assertEquals(510, p.breakfast)
        assertEquals(1110, p.dinner)
        assertEquals(535, p.totalWindow)
        assertEquals(
            p,
            profileFrom(
                p.json().apply {
                    remove("breakfast")
                    remove("dinner")
                }
            ),
        )
        val custom = p.copy(breakfast = 505, dinner = 1105)
        assertEquals(custom, profileFrom(custom.json()))
        assertEquals(535, custom.totalWindow)
        assertEquals(570, p.copy(dinner = 1300).totalWindow)
        assertNotNull(p.copy(netMinutes = 536).issue())
        assertNotNull(p.copy(breakfast = 800).issue())
        assertNotNull(p.copy(dinner = 785).issue())
    }

    @Test
    fun storageRoundTrip() {
        val profile =
            p.copy(
                workDays = setOf(1, 2, 5),
                netMinutes = 375,
                personalGoal = "练琴",
                managed = setOf("game", "mail"),
                officeApps = setOf("mail"),
            )
        assertEquals(profile.copy(managed = setOf("game")), profileFrom(profile.json()))
        val c =
            Changes(
                Energy.GOOD,
                false,
                extraWork = 65,
                events = listOf(Appointment(600, 610, "会议", true)),
                skipped = setOf("wind"),
                deferred = mapOf("move" to 1120),
            )
        assertEquals(c, changesFrom(c.json()))
        assertEquals(plan, planFrom(JSONObject(plan.json().toString())))
    }

    @Test
    fun insufficientHistoryStaysUnknown() {
        val data =
            BandResult(
                BandAccess.CONNECTED,
                listOf(
                    BandDay(
                        date,
                        5,
                        6,
                        null,
                        0,
                        null,
                        123456789,
                        restingHr = 63,
                        energyKcal = 12345,
                    ),
                    BandDay(date.minusDays(1), sleepMinutes = 420),
                    BandDay(date.minusDays(2), sleepMinutes = 430),
                    BandDay(date.minusDays(3), sleepMinutes = 425),
                    BandDay(date.minusDays(8), sleepMinutes = 300),
                    BandDay(date.plusDays(1), sleepMinutes = 510),
                ),
            )
        val estimator = DailyEstimator { payload ->
            val request = JSONObject(payload)
            assertEquals("estimate", request.getString("op"))
            val today = request.getJSONObject("today")
            assertTrue(today.isNull("sleepMinutes"))
            assertEquals(0, today.getInt("steps"))
            assertEquals(63, today.getInt("restingHr"))
            assertEquals(4, request.getJSONArray("history").length())
            assertEquals(
                420,
                request.getJSONArray("history").getJSONObject(0).getInt("sleepMinutes"),
            )
            """{"status":"UNKNOWN","signals":[],"sleepMedian":425,"sleepCount":3,"sleepDelta":null}"""
        }
        val info = estimator.estimate(data, date)
        assertNull(info.delta)
        assertEquals(Status.UNKNOWN, info.status)
        assertEquals(0, info.today!!.steps)
        assertEquals(425, info.baselineMinutes)
        assertEquals(3, info.baselineCount)
        assertEquals(
            Insight(laterBreaks = 2),
            estimator.estimate(BandResult(BandAccess.READY), date, later = 2),
        )
    }

    @Test
    fun dayAndMidnight() {
        val at = LocalDateTime.of(2026, 12, 29, 1, 0)
        assertEquals(date, planDate(at, p))
        assertEquals(1500, at.offsetFrom(date))
        assertEquals(at, date.atMinute(1500))
        assertEquals(1500, p.copy(bed = 60).night)
        assertNotNull(p.copy(bed = 420).issue())
        assertNull(p.issue())
    }

    @Test
    fun privateApplicationsShareOneStartAndEndCueWithTheTimeline() {
        val messages = Block("inbox", Kind.INBOX, 740, 750, notify = true)
        val next = Block("lunch", Kind.LUNCH, 750, 780, notify = true)
        val current = Plan(date, listOf(messages, next), Pace.USUAL)
        val selected = p.copy(managed = setOf("one", "office"), officeApps = setOf("office"))
        assertEquals(setOf("one"), selected.privateApps)
        val list = current.cues(selected, emptyMap())
        assertEquals(listOf(740, 750), list.map { it.at })
        assertEquals(listOf("open", "stop"), list.map { it.apps })
        assertTrue(list.first().title.contains("打开"))
        assertTrue(list.last().title.contains("关闭"))
        assertTrue(list.last().body.contains("午餐"))
        assertEquals(Panel.STOP, privatePanel(list.last().apps))
        assertEquals(Panel.OPEN, privatePanel(list.first().apps))
        assertEquals(1, current.cues(selected, mapOf("inbox" to Response.SKIP)).size)
        assertTrue(
            current.cues(selected.copy(officeApps = selected.managed), emptyMap()).none {
                it.apps.isNotEmpty()
            }
        )
    }

    @Test
    fun quickDrinkTakesOnlyTheEnteredMillilitres() {
        assertEquals(175, drinkMillilitres(" 175 "))
        listOf("", "0", "-30", "25.5", "100 250").forEach { assertNull(drinkMillilitres(it)) }
    }

    @Test
    fun oldPreferencesAskOnceAndDoNotSupplyAnInventedDrink() {
        val original = p.json().apply { remove("quickWaterMl") }
        assertNull(profileFrom(original).quickWaterMl)
        val next = profileFrom(p.copy(quickWaterMl = 175).json())
        assertEquals(175, next.quickWaterMl)
        assertEquals("已喝 175 ml", drinkButton(next.quickWaterMl))
        assertEquals(
            "已喝水",
            drinkButton(profileFrom(next.copy(quickWaterMl = null).json()).quickWaterMl),
        )
    }

    @Test
    fun notificationRules() {
        assertNull(plan.due(p, emptyMap(), 601, pause.id))
        assertNotNull(plan.due(p, emptyMap(), 595, pause.id))
        assertNull(plan.due(p, mapOf(pause.id to Response.DONE), 595, pause.id))
        assertFalse(
            plan.cues(p.copy(managed = setOf("mail"), officeApps = setOf("mail")), emptyMap()).any {
                it.apps == "stop"
            }
        )
        assertEquals(535, plan.cues(p.copy(managed = setOf("personal")), emptyMap()).first().at)
    }

    @Test
    fun choicesPassStateAndPreviousPlanWithoutAppNames() {
        val planner = Planner { payload ->
            val request = JSONObject(payload)
            assertEquals("choices", request.getString("op"))
            assertEquals("EASE", request.getString("state"))
            assertEquals(640, request.getInt("offset"))
            assertEquals(plan, planFrom(request.getJSONObject("previous")))
            assertTrue(request.getJSONObject("profile").getBoolean("hasMessages"))
            assertFalse(payload.contains("private.chat"))
            assertFalse(payload.contains("office.chat"))
            JSONObject()
                .put("local", plan.json())
                .put("choices", org.json.JSONArray().put(plan.json()))
                .toString()
        }
        val profile = p.copy(managed = setOf("private.chat"), officeApps = setOf("office.chat"))
        val options =
            planner.candidates(date, profile, Changes(), Insight(status = Status.EASE), plan, 640)
        assertEquals(plan, options.local)
        assertEquals(listOf(plan), options.choices)
    }
}
