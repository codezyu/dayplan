package com.codezyu.dayplan

import java.time.LocalDateTime
import org.json.*
import org.junit.Assert.*
import org.junit.Test

class CoverageTest {
    private val context=AnalysisContext(
        JSONObject().put("requiredDomains",JSONObject(AI_DOMAINS)).put("mealIds",JSONArray().put("M0")),
        mapOf("DAY" to "日程","M0" to "食物","DRINK" to "饮水开关"),setOf("DAY","M0","DRINK"),
        emptyMap(),"test",LocalDateTime.of(2025,7,3,11,7))
    private fun fact(id:String,ref:String="DAY")=JSONObject()
        .put("id",id).put("state","分项$id").put("reason","依据").put("suggestion","行动")
        .put("basis",JSONArray().put(ref))
    @Test fun repairRequestsMissingDomainsAndUnpricedMealsOnly(){
        val first=JSONObject("""{"action":{"text":"安排休息","kind":"REST","basis":["DAY"]},"delivery":"IN_APP","reminders":[{"kind":"WATER","inMinutes":37,"text":"带上杯子","basis":["DRINK"]}],"nextReviewInMinutes":49}""")
        first.put("assessments",JSONArray(AI_DOMAINS.keys.map{fact(it,if(it=="FUEL")"FAKE" else "DAY")}))
        val cover=Coverage(context)
        cover.add(first)
        val patch=cover.repair()!!
        assertEquals(listOf("FUEL"),patch.getJSONObject("requiredDomains").keys().asSequence().toList())
        assertEquals(listOf("M0"),patch.getJSONArray("mealIds").strings())
        cover.add(JSONObject().put("assessments",JSONArray().put(fact("FUEL","M0"))).put("mealEstimates",JSONArray().put(JSONObject("""{"id":"M0","low":210,"high":380,"basis":"参考份量"}"""))))
        assertNull(cover.repair())
        val review=AnalysisResult.parse(cover.merge(first),context)!!
        assertTrue(review.missing.isEmpty())
        val stored=AnalysisResult.decode(review.encode())
        assertEquals(10,stored.findings.size)
        assertEquals(210,stored.mealEstimates.single().amount!!.low)
        val alerts=NoticeState(context.time.toLocalDate())
        alerts.adopt(stored,667)
        val saved=NoticeState.read(alerts.date,alerts.encode())
        assertEquals(704,saved.queue.single().due)
        assertEquals(716,saved.reviewAt)
        assertEquals("带上杯子",saved.queue.single().text)
    }
}
