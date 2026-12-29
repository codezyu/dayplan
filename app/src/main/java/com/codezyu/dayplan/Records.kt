package com.codezyu.dayplan

import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

private fun JSONObject.number(k: String) = if (isNull(k)) null else getInt(k)

private fun JSONArray.strings() = (0 until length()).map { getString(it) }

private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

fun Profile.json() =
    JSONObject().apply {
        put("wake", wake)
        put("breakfast", breakfast)
        put("dinner", dinner)
        put("office", office)
        put("lunch", lunch)
        put("restStart", restStart)
        put("resume", resume)
        put("leave", leave)
        put("bed", bed)
        put("days", JSONArray(workDays))
        put("commute", commute)
        put("short", shortBreaks)
        put("net", netMinutes)
        put("age", age.name)
        put("water", waterAllowed)
        put("quickWaterMl", quickWaterMl)
        put("movement", movement)
        put("nap", nap)
        put("outdoor", outdoor)
        put("coffee", caffeine)
        put("minutes", activityMinutes)
        put("activeKcalGoal", activeKcalGoal)
        if (measurements != Measurements()) put("measurements", measurements.json())
        put("waterGoalMl", waterGoalMl)
        put("foodLimitKcal", foodLimitKcal)
        put("personal", personalMinutes)
        put("goal", personalGoal)
        put("managed", JSONArray(privateApps))
        put("officeApps", JSONArray(officeApps))
        put("reminders", reminders)
    }

fun profileFrom(json: JSONObject) =
    with(json) {
        val days = getJSONArray("days")
        val wake = getInt("wake")
        val bed = getInt("bed")
        val lunch = getInt("lunch")
        val resume = getInt("resume")
        Profile(
            wake,
            getInt("office"),
            lunch,
            resume,
            getInt("leave"),
            bed,
            (0 until days.length()).map { days.getInt(it) }.toSet(),
            getInt("commute"),
            getBoolean("short"),
            number("net"),
            Age.valueOf(getString("age")),
            getBoolean("water"),
            getBoolean("movement"),
            getBoolean("nap"),
            getBoolean("outdoor"),
            getBoolean("coffee"),
            getInt("minutes"),
            getInt("personal"),
            getString("goal"),
            getJSONArray("managed").strings().toSet(),
            getJSONArray("officeApps").strings().toSet(),
            getBoolean("reminders"),
            restStart = number("restStart") ?: defaultRestStart(lunch, resume),
            breakfast = number("breakfast") ?: defaultBreakfast(wake, lunch),
            dinner = number("dinner") ?: defaultDinner(wake, resume, bed),
            activeKcalGoal = number("activeKcalGoal"),
            quickWaterMl = number("quickWaterMl")?.takeIf { it > 0 },
            measurements = Measurements.read(optJSONObject("measurements")),
            waterGoalMl = number("waterGoalMl"),
            foodLimitKcal = number("foodLimitKcal"),
        )
    }

fun Changes.json() =
    JSONObject().apply {
        put("energy", energy.name)
        put("workday", workday)
        shift?.let { put("shift", JSONObject().put("start", it.start).put("end", it.end)) }
        put("overtime", overtimeEnd)
        put("extra", extraWork)
        put("net", netMinutes)
        put("noExercise", noExercise)
        put(
            "events",
            JSONArray(
                events.map {
                    JSONObject()
                        .put("start", it.start)
                        .put("end", it.end)
                        .put("name", it.name)
                        .put("working", it.working)
                }
            ),
        )
        put("skipped", JSONArray(skipped))
        put("deferred", JSONObject(deferred))
    }

fun changesFrom(json: JSONObject) =
    with(json) {
        val moved = getJSONObject("deferred")
        Changes(
            Energy.valueOf(getString("energy")),
            if (isNull("workday")) null else getBoolean("workday"),
            number("overtime"),
            getInt("extra"),
            number("net"),
            getBoolean("noExercise"),
            getJSONArray("events").objects().map {
                Appointment(
                    it.getInt("start"),
                    it.getInt("end"),
                    it.getString("name"),
                    it.getBoolean("working"),
                )
            },
            getJSONArray("skipped").strings().toSet(),
            moved.keys().asSequence().associateWith { moved.getInt(it) },
            optJSONObject("shift")?.let { Shift(it.getInt("start"), it.getInt("end")) },
        )
    }

fun Plan.json() =
    JSONObject().apply {
        put("date", date.toString())
        put("dayLabel", dayLabel)
        put("pace", pace.name)
        put("ai", ai)
        put("issues", JSONArray(conflicts))
        put("notes", JSONArray(observations))
        put(
            "items",
            JSONArray(
                blocks.map {
                    JSONObject()
                        .put("id", it.id)
                        .put("kind", it.kind.name)
                        .put("start", it.start)
                        .put("end", it.end)
                        .put("title", it.title)
                        .put("note", it.note)
                        .put("why", it.why)
                        .put("ids", JSONArray(it.evidence))
                        .put("fixed", it.fixed)
                        .put("work", it.work)
                        .put("notify", it.notify)
                }
            ),
        )
    }

fun planFrom(json: JSONObject) =
    with(json) {
        Plan(
            LocalDate.parse(getString("date")),
            getJSONArray("items").objects().map {
                Block(
                    it.getString("id"),
                    Kind.valueOf(it.getString("kind")),
                    it.getInt("start"),
                    it.getInt("end"),
                    it.getString("title"),
                    it.getString("note"),
                    it.getString("why"),
                    it.getJSONArray("ids").strings(),
                    it.getBoolean("fixed"),
                    it.getBoolean("work"),
                    it.getBoolean("notify"),
                )
            },
            Pace.valueOf(getString("pace")),
            getJSONArray("issues").strings(),
            getJSONArray("notes").strings(),
            getBoolean("ai"),
            optString("dayLabel", ""),
        )
    }
