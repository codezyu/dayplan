package com.codezyu.dayplan

import java.time.LocalDate
import org.json.JSONObject

internal object NativePlan {
    init {
        System.loadLibrary("dayplan")
    }

    external fun generate(request: String): String
}

class Planner {
    fun build(date: LocalDate, p: Profile, c: Changes, info: Insight, pace: Pace? = null): Plan {
        val schedule =
            p.json().apply {
                remove("officeApps")
                remove("managed")
                put("hasMessages", p.privateApps.isNotEmpty())
            }
        val request =
            JSONObject()
                .put("profile", schedule)
                .put("changes", c.json())
                .put("date", date.toString())
                .put("weekday", date.dayOfWeek.value)
                .put("pace", pace?.name)
                .put("delta", info.delta)
                .put("later", info.laterBreaks)
                .put("done", info.completedBreaks)
        return planFrom(JSONObject(NativePlan.generate(request.toString())))
    }
}
