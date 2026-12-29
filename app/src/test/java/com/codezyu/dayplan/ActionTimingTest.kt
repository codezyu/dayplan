package com.codezyu.dayplan

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class ActionTimingTest {
    val date = LocalDate.of(2026, 12, 27)
    private val schedule =
        Plan(
            date,
            listOf(
                Block("am", Kind.WORK, 480, 600),
                Block("event", Kind.EVENT, 600, 695, fixed = true),
                Block("rest", Kind.PAUSE, 695, 700, notify = true),
                Block("free", Kind.FREE, 700, 780),
                Block("lunch", Kind.LUNCH, 780, 810, notify = true),
                Block("nap", Kind.NAP, 810, 830),
                Block("quiet", Kind.QUIET, 830, 840),
                Block("pm", Kind.WORK, 840, 1080),
                Block("home", Kind.HOME, 1080, 1110),
                Block("eve", Kind.FREE, 1110, 1380),
                Block("night", Kind.SLEEP, 1380, 1920),
            ),
            Pace.USUAL,
        )

    private fun water(at: Int) = ActionCheck(ActionKind.WATER, at, "喝水")

    private fun next(
        minute: Int,
        checks: List<ActionCheck>,
        state: NoticeState = NoticeState(date),
    ) =
        ActionTiming.schedule(schedule, checks, state, minute, schedule.cues(Profile(), emptyMap()))
            .firstOrNull()

    @Test
    fun schedulesFreeTimeAndPostponesBusyOrProtectedTimes() {
        for ((at, target) in
            listOf(
                555 to 555,
                598 to 598,
                600 to 695,
                670 to 695,
                777 to 780,
                817 to 840,
                836 to 840,
                1090 to 1110,
            )) {
            assertEquals("due at $at", target, next(500, listOf(water(at)))?.at)
        }
        assertNull(next(1300, listOf(water(1390))))
        assertEquals(
            850,
            next(
                    850,
                    listOf(water(845)),
                    NoticeState(date).apply { sent[ActionKind.WATER] = 790 },
                )!!
                .at,
        )
    }

    @Test
    fun customNoticeExpiresInAMeetingAndMergingCannotMoveItPastItsWindow() {
        val check = ActionCheck(ActionKind.ROUTINE, 620, "准备一下", until = 670)
        assertNull(next(610, listOf(check)))
        assertNull(next(710, listOf(check)))
        val lunch = ActionCheck(ActionKind.MEAL, 778, "选择午餐", until = 780)
        assertEquals(778, next(750, listOf(lunch))!!.at)
        val state = NoticeState(date)
        state.queue =
            listOf(ModelNotice(check.kind, 550, check.at, check.text, until = check.until))
        assertEquals(670, NoticeState.read(date, state.encode()).queue.single().until)
    }

    @Test
    fun confirmWaterDoesNotSetVolumeAndAnOldButtonCannotReissueAnAction() {
        val st = NoticeState(date)
        val ready = next(705, listOf(water(700)), st)!!
        val id = st.delivered(ready, 705)
        assertTrue(st.answer(id, Response.DONE, 709))
        assertFalse(st.answer(id, Response.SKIP, 710))
        val restored = NoticeState.read(date, st.encode())
        assertEquals(709, restored.confirmedDrink)
        assertTrue(restored.queue.isEmpty())
        assertNull(NoticeState.read(date.plusDays(1), st.encode()).confirmedDrink)
    }

    @Test
    fun joinIndependentNeedsAndRespectTheTenMinuteDelay() {
        val st = NoticeState(date)
        val common =
            listOf(
                ActionCheck(ActionKind.QUIET, 721, "安静一会儿"),
                ActionCheck(ActionKind.SCREEN, 721, "离屏"),
            )
        st.queue = common.map { ModelNotice(it.kind, 700, it.at, it.text) }
        val at = next(721, common, st)!!
        assertEquals(setOf(ActionKind.SCREEN, ActionKind.QUIET), at.kinds)
        assertTrue(at.text.contains("安静"))
        val id = st.delivered(at, 721)
        assertTrue(st.answer(id, Response.LATER, 723))
        assertEquals(733, next(723, common, st)!!.at)
        st.queue = st.queue.filter { it.kind == ActionKind.SCREEN }
        val updated = next(730, listOf(common.last()), st)!!
        assertEquals(setOf(ActionKind.SCREEN), updated.kinds)
        st.answer(st.delivered(updated, 733), Response.SKIP, 733)
        assertTrue(st.queue.isEmpty())
        assertNull(next(733, emptyList(), st))
    }

    @Test
    fun aModelCheckReusesActualObservationsAndHonoursACorrection() {
        val amount = Amount(null, null, 0, false, "未记录")
        val assessment =
            BodyAssessment(
                emptyList(),
                BodyPolicy("""{"light":false,"offscreen":false}"""),
                null,
                "",
                listOf(water(810), ActionCheck(ActionKind.SCREEN, 770, "用屏")),
            )
        val board =
            DailyBoard(
                schedule,
                amount,
                amount,
                0,
                0,
                null,
                null,
                null,
                null,
                0,
                0,
                0,
                null,
                0,
                emptyList(),
                emptyList(),
                ScreenUse(),
                MusicTime(false, false, null, null),
                PlatformTotals(),
                assessment,
                Journal(emptyList(), date, java.time.ZoneId.of("Asia/Shanghai")),
            )
        val p = Profile(age = Age.ADULT, waterAllowed = true)
        val state =
            NoticeState(date).apply {
                queue = listOf(ModelNotice(ActionKind.WATER, 700, 725, "AI 提示喝水"))
                paused = setOf(ActionKind.SCREEN)
            }
        val restored = NoticeState.read(date, state.encode())
        val earlier = ActionTiming.checks(board, restored, p).single()
        assertEquals(725, earlier.at)
        val after =
            board.copy(lastDrinkMinute = 713, body = assessment.copy(checks = listOf(water(833))))
        assertTrue(ActionTiming.checks(after, restored, p).isEmpty())
        assertTrue(ActionTiming.checks(board, restored, p.copy(waterAllowed = false)).isEmpty())
        assertTrue(ActionTiming.checks(board, restored, p.copy(reminders = false)).isEmpty())
    }

    @Test
    fun keepTheModelsTimesAndMergeOnlyRealCollisions() {
        val state = NoticeState(date)
        val items =
            listOf(
                water(824),
                ActionCheck(ActionKind.SCREEN, 823, "歇一下眼睛"),
                water(904),
                water(1172),
            )
        val actions =
            ActionTiming.schedule(schedule, items, state, 710, schedule.cues(Profile(), emptyMap()))
        assertEquals(listOf(840, 904, 1172), actions.map { it.at })
        assertTrue(actions.first().text.contains("歇一下眼睛"))
        assertEquals(setOf(ActionKind.SCREEN, ActionKind.WATER), actions.first().kinds)
        assertEquals("喝水", actions[1].text)
    }

    @Test
    fun networkLatencyCannotPostponeRemindersOrReplayAnAlreadyDeliveredAction() {
        val plan =
            AnalysisResult(
                emptyList(),
                Finding("看看远处", "", listOf("DAY")),
                ActionKind.SCREEN,
                emptyList(),
                Delivery.NOTIFY,
                null,
                emptyList(),
                emptyMap(),
                remindInMinutes = 1,
                nextReview = 25,
                reminders = listOf(PlannedNotice(ActionKind.WATER, 19, "喝点水", listOf("DAY"))),
            )
        val state = NoticeState(date)
        state.sent[ActionKind.SCREEN] = 541
        state.adopt(plan, minute = 542, requestedAt = 540)
        assertEquals(ActionKind.WATER, state.queue.single().kind)
        assertEquals(559, state.queue.single().due)
        assertEquals(565, state.reviewAt)
        val id = state.delivered(TimedAction(559, setOf(ActionKind.WATER), "喝点水"), 559)
        assertTrue(state.answer(id, Response.LATER, 560))
        val postponed = NoticeState.read(date, state.encode())
        postponed.adopt(plan, minute = 563, requestedAt = 562)
        assertEquals(570, postponed.queue.single { it.kind == ActionKind.WATER }.due)
    }

    @Test
    fun aNewDrinkEvenInTheSameMinuteSupersedesTheOldWaterDecisionOnly() {
        val state = NoticeState(date)
        val plan =
            AnalysisResult(
                emptyList(),
                Finding("行动", "", emptyList()),
                ActionKind.REST,
                emptyList(),
                Delivery.IN_APP,
                null,
                emptyList(),
                emptyMap(),
                reminders =
                    listOf(
                        PlannedNotice(ActionKind.WATER, 32, "喝口水", listOf("DAY")),
                        PlannedNotice(ActionKind.SCREEN, 50, "看远处", listOf("DAY")),
                    ),
            )
        state.adopt(plan, 510, null)
        val first = NoticeState.read(date, state.encode()).queue
        assertEquals(2, first.size)
        assertTrue(first.first().satisfiedByWater(510))
        assertTrue(first.first().satisfiedByWater(490))
        assertFalse(first.last().satisfiedByWater(510))
        state.adopt(plan, 510, 510)
        assertFalse(state.queue.first().satisfiedByWater(510))
        assertTrue(state.queue.first().satisfiedByWater(511))
    }
}
