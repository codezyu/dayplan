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

    private fun water(at: Int) = ActionCheck(ActionKind.WATER, at, 120, "喝水")

    private fun next(
        minute: Int,
        checks: List<ActionCheck>,
        state: NoticeState = NoticeState(date),
    ) = ActionTiming.next(schedule, checks, state, minute, schedule.cues(Profile(), emptyMap()))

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
            910,
            next(
                    850,
                    listOf(water(845)),
                    NoticeState(date).apply { sent[ActionKind.WATER] = 790 },
                )!!
                .at,
        )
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
        assertEquals(840, next(710, listOf(water(700)), restored)?.at)
        assertNull(NoticeState.read(date.plusDays(1), st.encode()).confirmedDrink)
    }

    @Test
    fun joinIndependentNeedsAndRespectTheTenMinuteDelay() {
        val st = NoticeState(date)
        val common =
            listOf(
                ActionCheck(ActionKind.QUIET, 721, 60, "已播放"),
                ActionCheck(ActionKind.SCREEN, 721, 50, "持续用屏"),
            )
        val at = next(721, common, st)!!
        assertEquals(setOf(ActionKind.SCREEN, ActionKind.QUIET), at.kinds)
        assertTrue(at.text.contains("安静"))
        val id = st.delivered(at, 721)
        assertTrue(st.answer(id, Response.LATER, 723))
        assertEquals(733, next(723, common, st)!!.at)
        val updated = next(730, listOf(common.last()), st)!!
        assertEquals(setOf(ActionKind.SCREEN), updated.kinds)
        st.answer(st.delivered(updated, 733), Response.SKIP, 733)
        assertEquals(840, next(733, listOf(common.last()), st)!!.at)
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
                listOf(water(810), ActionCheck(ActionKind.SCREEN, 770, 50, "用屏")),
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
                model = ModelNotice(ActionKind.WATER, 700, 725)
                paused = setOf(ActionKind.SCREEN)
            }
        val restored = NoticeState.read(date, state.encode())
        val earlier = ActionTiming.checks(board, restored, p).single()
        assertEquals(725, earlier.at)
        val after =
            board.copy(lastDrinkMinute = 713, body = assessment.copy(checks = listOf(water(833))))
        assertEquals(833, ActionTiming.checks(after, restored, p).single().at)
        assertNull(restored.model)
        restored.model = ModelNotice(ActionKind.QUIET, 720, 770)
        assertEquals(ActionKind.WATER, ActionTiming.checks(board, restored, p).single().kind)
        assertNull(restored.model)
        assertTrue(ActionTiming.checks(board, restored, p.copy(reminders = false)).isEmpty())
    }
}
