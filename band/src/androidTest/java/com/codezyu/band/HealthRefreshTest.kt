package com.codezyu.band

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.codezyu.band.ble.*
import com.codezyu.band.wire.*
import java.nio.ByteBuffer
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HealthRefreshTest {
    private val end=1_800_000_000
    private val messages=mutableListOf<String>()
    private val sent=mutableListOf<HuaweiPacket>()
    private val peer=HuaweiPacket.ParamsProvider().apply { secretKey=ByteArray(16){it.toByte()} }
    private val frames=Frames(peer)
    private var sleepPage=false
    private var denySleep=false
    private val link=object:BandLink {
        override suspend fun send(bytes:ByteArray,maxBlock:Int) { sent.addAll(frames.accept(bytes)) }
        override suspend fun read():ByteArray {
            val command=sent.last()
            val tlv=when(command.serviceId.toInt() to command.commandId.toInt()){
                7 to 10 -> HuaweiTLV().put(0x81,HuaweiTLV().put(2,0.toShort()))
                7 to 3 -> HuaweiTLV().put(0x81,HuaweiTLV().put(0x83,HuaweiTLV().put(5,320)))
                7 to 12 -> if(denySleep) HuaweiTLV().put(127,100004)
                    else HuaweiTLV().put(0x81,HuaweiTLV().put(2,if(sleepPage)1.toShort() else 0.toShort()))
                7 to 13 -> HuaweiTLV().put(0x81,HuaweiTLV().put(2,0.toShort())
                    .put(0x83,HuaweiTLV().put(4,6.toByte()).put(5,ByteBuffer.allocate(6)
                        .putInt(end-1200).putShort(15.toShort()).array())))
                10 to 1 -> HuaweiTLV().put(1,"")
                else -> error("unexpected request ${command.serviceId}/${command.commandId}")
            }
            return HuaweiPacket(peer).apply {
                serviceId=command.serviceId;commandId=command.commandId;setTlv(tlv)
            }.serialize().single()
        }
        override fun close()=Unit
    }
    private fun session()=Session(link,PairIdentity("00:00:00:00:00:01","FF:FF:FF:01:02:03","fixture",null)
        .apply { params.secretKey=peer.secretKey }){ messages+=it }.apply {
        commands[7]=setOf(0x16)
        commands[0x20]=setOf(9)
    }
    private fun commands()=sent.map { it.serviceId.toInt() to it.commandId.toInt() }

    @Test fun firstReadThenQuickManualOnlyRefreshesActivityAndTotals()=runBlocking {
        val s=session()
        val first=s.readHealth(syncWindows(end,JSONObject(),0,0),end)
        assertTrue(first.complete)
        assertEquals(listOf(7 to 10,7 to 3,7 to 12,10 to 1,10 to 1),commands())
        assertFalse(messages.any { "睡眠" in it })
        assertEquals(HealthChecks(end*1000L,end*1000L,end*1000L),first.checks)
        sent.clear()
        val next=syncWindows(end+30,JSONObject(),end*1000L,end*1000L,first.checks)
        val quick=s.readHealth(next,end+30,first.checks)
        assertEquals(listOf(7 to 10,7 to 3),commands())
        assertFalse(quick.checkedSleep)
        assertEquals(first.checks,quick.checks)
        assertTrue(quick.complete)
        assertTrue(quick.missing.isEmpty())
        sent.clear()
        sleepPage=true
        val force=syncWindows(end+60,JSONObject(),end*1000L,end*1000L,quick.checks,true)
        val corrected=s.readHealth(force,end+60,quick.checks)
        assertEquals(listOf(7 to 10,7 to 3,7 to 12,7 to 13,10 to 1),commands())
        assertEquals(1,corrected.batch.getJSONArray("legacy").length())
        assertTrue(messages.any { "睡眠 · 1 / 1" in it })
    }

    @Test fun interruptedSleepReadsAloneAreResumed()=runBlocking {
        val s=session().apply { commands.remove(7) }
        denySleep=true
        var dials=0
        val result=s.readHealth(SyncWindows(end-60,end-1800,null,null),end) {
            denySleep=false
            dials++
            session()
        }
        assertEquals(1,dials)
        assertEquals(listOf(7 to 10,7 to 3,7 to 12,7 to 12),commands())
        assertTrue(result.complete)
        assertEquals(end*1000L,result.checks.sleep)
    }
}
