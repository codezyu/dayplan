package com.codezyu.band

import com.codezyu.band.ble.*
import com.codezyu.band.wire.*
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LinkRecoveryTest {
    private val identity=PairIdentity("00:00:00:00:00:00","FF:FF:FF:01:02:03","fixture",null)
    private val log=mutableListOf<String>()
    private fun link(silent:Boolean) = object:BandLink {
        override suspend fun send(bytes:ByteArray,maxBlock:Int) {
            log.add("send ${bytes[4]}/${bytes[5]}")
        }
        override suspend fun read():ByteArray{
            if(silent) throw LinkTimeout()
            return HuaweiPacket(HuaweiPacket.ParamsProvider()).apply{
                serviceId=1
                commandId=1
                setEncryption(false)
                setTlv(HuaweiTLV().put(3,20.toShort()).put(5,ByteArray(18)))
            }.serialize().single()
        }
        override fun close(){log.add("close")}
    }

    @Test fun aSilentProbeReleasesTheOldLinkBeforeOneReconnect()=runBlocking {
        var opens=0
        val result=openBandLink(identity,{link(opens++==0)},{},true){_,params->
            log.add("action")
            assertEquals(20,params.mtu.toInt())
        }
        assertEquals(listOf("send 1/1","close","send 1/1","action"),log)
        result.link.disconnect()
        assertEquals(listOf("send 1/1","close","send 1/1","action","close"),log)
    }
    @Test fun neverRetryAfterControlBegan(){
        assertThrows(LinkTimeout::class.java) {
            runBlocking {
                openBandLink(identity,{link(false)},{},true){_,_->
                    log.add("action")
                    throw LinkTimeout()
                }
            }
        }
        assertEquals(listOf("send 1/1","action","close"),log)
    }
    @Test fun twoMissedProbesDoNotProduceAWrite(){
        assertThrows(LinkTimeout::class.java) {
            runBlocking { openBandLink(identity,{link(true)},{},true){_,_->log.add("action")} }
        }
        assertEquals(listOf("send 1/1","close","send 1/1","close"),log)
    }
    @Test fun firstPairingRemainsOneAttempt(){
        assertThrows(LinkTimeout::class.java) {
            runBlocking { openBandLink(identity,{link(true)},{},false){_,_->log.add("action")} }
        }
        assertEquals(listOf("send 1/1","close"),log)
    }
    @Test fun onlyLinkParamsTimeoutIsRetriable() {
        val silent=object:BandLink{
            override suspend fun read():ByteArray=awaitCancellation()
            override suspend fun send(bytes:ByteArray,maxBlock:Int){}
            override fun close(){}
        }
        val s=Session(silent,identity){}
        val linkError=assertThrows(LinkTimeout::class.java){runBlocking{s.receive(1,1,5)}}
        assertTrue(linkError.message!!.contains("01/01"))
        val controlError=assertThrows(BandError::class.java){runBlocking{s.receive(7,22,5)}}
        assertFalse(controlError is LinkTimeout)
        assertTrue(controlError.message!!.contains("07/16"))
    }
}
