package com.codezyu.band.ble

import com.codezyu.band.BandState
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

enum class HealthRefresh { OPEN, SCHEDULED, MANUAL, SLEEP, PAIR }

private const val FRESH_MS=15*60_000L
private fun recent(now:Long,at:Long)=at>0 && now-at in 0L until FRESH_MS

/** Every entry point, including the afternoon review, joins an in-flight read.
 * A failed attempt only suppresses automatic retries; it never changes the saved cursors. */
internal class HealthSyncCoordinator(private val clock:()->Long=System::currentTimeMillis) {
    private val gate=Mutex()
    @Volatile private var generation=0L
    private var attemptedAt=0L
    private var device:String?=null

    suspend fun run(reason:HealthRefresh, state:()->BandState, lastActivity:()->Long,
                    read:suspend ()->Unit) {
        val requested=generation
        gate.withLock {
            val current=state()
            val now=clock()
            if(reason!=HealthRefresh.PAIR){
                if(current.address==null) return
                if(requested!=generation && device==current.address) return
                if(reason==HealthRefresh.OPEN && !current.onOpen) return
                if(reason==HealthRefresh.SCHEDULED && current.period==0) return
                if(reason==HealthRefresh.OPEN || reason==HealthRefresh.SCHEDULED){
                    if(current.occupied || recent(now,lastActivity()) ||
                        (device==current.address && recent(now,attemptedAt))) return
                }
            }
            read()
            device=state().address
            attemptedAt=clock()
            generation++
        }
    }
}

/** Successful checks are independent of actual record times. Empty responses can suppress a
 * repeated query briefly, but cannot move a sleep cursor past a late record. */
internal data class HealthChecks(val sleep:Long=0,val sleepFile:Long=0,val stress:Long=0)

internal data class SyncWindows(val activity:Int,val sleep:Int?,val sleepFile:Int?,val stress:Int?)

internal fun syncWindows(
    end:Int, heads:JSONObject, checkedActivity:Long, lastComplete:Long,
    checks:HealthChecks=HealthChecks(), recheckSleep:Boolean=false, zone:ZoneId=ZoneId.systemDefault()
):SyncWindows {
    val initial=end-3*86400
    val oldest=end-7*86400
    fun resume(value:Int, fallback:Int):Int=if(value in 1..end) maxOf(oldest,value) else fallback
    val checked=resume((checkedActivity/1000).toInt(),initial)
    val complete=resume((lastComplete/1000).toInt(),initial)
    val minute=resume(heads.optInt("activity"),checked)
    val activity=if(checkedActivity==0L) minOf(minute,initial) else minute
    val overlap=end-36*3600
    val midnight=Instant.ofEpochSecond(end.toLong()).atZone(zone).toLocalDate()
        .atStartOfDay(zone).toInstant().toEpochMilli()
    fun sleepWindow(key:String,last:Long):Int? {
        val cursor=resume(heads.optInt(key),minOf(complete,overlap))
        // A new day or a deliberate refresh on the sleep screen reconciles late/corrected
        // stages across midnight. No new alarm, daytime naps are eligible on every new window.
        if(recheckSleep || last in 1L until midnight) return minOf(cursor,overlap)
        if(recent(end*1000L,last)) return null
        return cursor
    }
    return SyncWindows(
        activity=activity-activity%60,
        sleep=sleepWindow("sleep",checks.sleep),
        sleepFile=sleepWindow("sleepFile",checks.sleepFile),
        stress=if(recent(end*1000L,checks.stress)) null else resume(heads.optInt("stress"),complete)
    )
}
