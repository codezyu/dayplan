package com.codezyu.band

import com.codezyu.band.ble.syncWindows
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SyncWindowsTest {
    private val end=1_800_000_000

    @Test fun firstReadKeepsTheThreeDayLimit() {
        val w=syncWindows(end,JSONObject(),0,0)
        assertEquals(end-3*86400,w.activity)
        assertEquals(w.activity,w.sleep)
        assertEquals(w.activity,w.stress)
    }

    @Test fun anInterruptedRunResumesFromTheLastSavedMinute(){
        val heads=JSONObject().put("activity",end-425).put("sleep",end-6300)
            .put("sleepFile",end-27000).put("stress",end-605)
        val w=syncWindows(end,heads,(end-410)*1000L,0)
        assertEquals(end-480,w.activity)
        assertEquals(end-6300,w.sleep)
        assertEquals(end-27000,w.sleepFile)
        assertEquals(end-605,w.stress)
    }

    @Test fun recheckLegacyOrRestoredActivityOnceEvenWithALateHeartRate(){
        val heads=JSONObject().put("activity",end-50).put("sleep",end-6300)
        val repair=syncWindows(end,heads,0,(end-1800)*1000L)
        assertEquals(end-3*86400,repair.activity)
        assertEquals(end-6300,repair.sleep)
        assertEquals(end-60,syncWindows(end,heads,end*1000L,end*1000L).activity)
    }

    @Test fun anEmptyActivityPageDoesNotRequireThreeMoreDaysIfSleepFailed(){
        val w=syncWindows(end,JSONObject(),(end-370)*1000L,0)
        assertEquals(end-420,w.activity)
        assertEquals(end-3*86400,w.sleep)
    }

    @Test fun existingSyncTimestampMigratesWithoutARestart(){
        val w=syncWindows(end,JSONObject(),(end-600)*1000L,(end-600)*1000L)
        assertEquals(end-600,w.activity)
        assertEquals(end-36*3600,w.sleepFile)
    }
}
