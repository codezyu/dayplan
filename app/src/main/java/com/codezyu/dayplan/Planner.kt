package com.codezyu.dayplan

import java.time.LocalDate
import org.json.JSONObject

internal object NativePlan {
    init {
        System.loadLibrary("dayplan")
    }

    external fun generate(request: String): String
}

data class Options(val local: Plan, val choices: List<Plan>)

data class Revision(val plan: Plan, val changes: Changes)

data class Holiday(
    val name: String,
    val first: LocalDate,
    val last: LocalDate,
    val working: Boolean,
)

internal fun Profile.forScheduler(year: Int = LocalDate.now().year) =
    json().apply {
        put("age", measurements.ageGroup(year, age).name)
        remove("measurements")
        remove("waterGoalMl")
        remove("foodLimitKcal")
        remove("officeApps")
        remove("managed")
        remove("activeKcalGoal")
        put("hasMessages", privateApps.isNotEmpty())
    }

/** Android-to-engine adapter. The scheduler never receives app names or a model key. */
class Planner(private val run: (String) -> String = NativePlan::generate) {
    private fun request(date: LocalDate, p: Profile, c: Changes, info: Insight): JSONObject {
        val schedule = p.forScheduler(date.year)
        return JSONObject()
            .put("profile", schedule)
            .put("changes", c.json())
            .put("date", date.toString())
            .put("weekday", date.dayOfWeek.value)
            .put("state", info.status.name)
            .put("regulation", info.regulation?.let { JSONObject(it.encoded) })
            .put("later", info.laterBreaks)
            .put("done", info.completedBreaks)
    }

    private fun evaluate(payload: JSONObject) = JSONObject(run(payload.toString()))

    fun dayLabel(date: LocalDate, p: Profile, changes: Changes = Changes()): String =
        evaluate(request(date, p, changes, Insight()).put("op", "calendar")).getString("label")

    fun upcoming(date: LocalDate, p: Profile): List<Holiday> {
        val data =
            evaluate(request(date, p, Changes(), Insight()).put("op", "calendar"))
                .getJSONArray("upcoming")
        return List(data.length()) { i ->
            with(data.getJSONObject(i)) {
                Holiday(
                    getString("name"),
                    LocalDate.parse(getString("first")),
                    LocalDate.parse(getString("last")),
                    getBoolean("working"),
                )
            }
        }
    }

    fun build(date: LocalDate, p: Profile, c: Changes, info: Insight, pace: Pace? = null): Plan =
        planFrom(evaluate(request(date, p, c, info).put("pace", pace?.name)))

    fun candidates(
        date: LocalDate,
        p: Profile,
        c: Changes,
        info: Insight,
        previous: Plan?,
        offset: Int,
    ): Options {
        val answer =
            evaluate(
                request(date, p, c, info)
                    .put("op", "choices")
                    .put("previous", previous?.json())
                    .put("offset", offset)
            )
        val choices = answer.getJSONArray("choices")
        return Options(
            planFrom(answer.getJSONObject("local")),
            List(choices.length()) { planFrom(choices.getJSONObject(it)) },
        )
    }

    internal fun relocate(plan: Plan, id: String, now: Int, at: Int): Plan? {
        val response =
            run(
                JSONObject()
                    .put("op", "relocate")
                    .put("plan", plan.json())
                    .put("itemId", id)
                    .put("offset", now)
                    .put("at", at)
                    .toString()
            )
        return if (response == "null") null else planFrom(JSONObject(response))
    }

    fun merge(plan: Plan, previous: Plan, now: Int): Plan =
        planFrom(
            evaluate(
                JSONObject()
                    .put("op", "merge")
                    .put("plan", plan.json())
                    .put("previous", previous.json())
                    .put("offset", now)
            )
        )

    fun respond(
        p: Profile,
        saved: DayRecord,
        info: Insight,
        id: String,
        response: Response,
        offset: Int,
    ): Result<Revision> {
        val data =
            evaluate(
                request(saved.plan.date, p, saved.changes, info)
                    .put("op", "respond")
                    .put("previous", saved.plan.json())
                    .put("itemId", id)
                    .put("response", response.name)
                    .put("offset", offset)
            )
        if (data.has("error"))
            return Result.failure(IllegalArgumentException(data.getString("error")))
        return Result.success(
            Revision(
                planFrom(data.getJSONObject("plan")),
                changesFrom(data.getJSONObject("changes")),
            )
        )
    }
}
