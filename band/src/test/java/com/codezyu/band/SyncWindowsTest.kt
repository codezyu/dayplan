package com.codezyu.band

import com.codezyu.band.ble.syncWindows
import com.codezyu.band.ble.HealthChecks
import com.codezyu.band.ble.HealthRefresh
import com.codezyu.band.ble.HealthSyncCoordinator
import java.time.ZoneOffset
import kotlinx.coroutines.*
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

    @Test fun repeatedPressesReuseSlowStreamsAndCanExplicitlyReconcileSleep(){
        val noon=1_800_014_400
        val last=(noon-20)*1000L
        val heads=JSONObject().put("sleep",noon-14000).put("sleepFile",noon-14100)
        val recent=HealthChecks(last,last,last)
        val rapid=syncWindows(noon,heads,last,last,recent,false,ZoneOffset.UTC)
        assertNull(rapid.sleep)
        assertNull(rapid.sleepFile)
        assertNull(rapid.stress)
        val force=syncWindows(noon,heads,last,last,recent,true,ZoneOffset.UTC)
        assertEquals(noon-36*3600,force.sleepFile)
        assertEquals(noon-36*3600,force.sleep)
        val later=syncWindows(noon+900,heads,last,last,recent,false,ZoneOffset.UTC)
        assertEquals(noon-14000,later.sleep)
        assertEquals(noon-14100,later.sleepFile)
        val partial=syncWindows(noon,heads,last,last,recent.copy(sleepFile=0),false,ZoneOffset.UTC)
        assertNull(partial.sleep)
        assertNotNull(partial.sleepFile)
    }

    @Test fun overnightBackfillDoesNotDropLateDataOrAdvanceToWallClock(){
        val afterMidnight=1_800_000_000/86400*86400+30
        val last=(afterMidnight-90)*1000L
        val heads=JSONObject().put("sleep",afterMidnight-3800).put("sleepFile",afterMidnight-2200)
        val w=syncWindows(afterMidnight,heads,last,last,HealthChecks(last,last),false,ZoneOffset.UTC)
        assertEquals(afterMidnight-36*3600,w.sleep)
        assertEquals(afterMidnight-36*3600,w.sleepFile)
    }

    @Test fun requestsFromDifferentScreensShareOneReadAndRespectsExplicitRefresh()=runBlocking {
        var now=1_800_000_000_000L
        val scheduler=HealthSyncCoordinator { now }
        var state=BandState(address="fixture")
        val finished=CompletableDeferred<Unit>()
        var runs=0
        suspend fun sync(reason:HealthRefresh)=scheduler.run(reason,{state},{0L}){
            runs++
            finished.await()
        }
        val jobs=listOf(HealthRefresh.OPEN,HealthRefresh.SCHEDULED,HealthRefresh.MANUAL).map {
            launch(start=CoroutineStart.UNDISPATCHED){sync(it)}
        }
        assertEquals(1,runs)
        finished.complete(Unit)
        jobs.joinAll()
        sync(HealthRefresh.OPEN)
        assertEquals(1,runs)
        sync(HealthRefresh.MANUAL)
        assertEquals(2,runs)
        now+=15*60000
        sync(HealthRefresh.SCHEDULED)
        assertEquals(3,runs)
        state=state.copy(period=0,onOpen=false)
        now+=60*60000
        sync(HealthRefresh.OPEN)
        sync(HealthRefresh.SCHEDULED)
        assertEquals(3,runs)
    }
}
