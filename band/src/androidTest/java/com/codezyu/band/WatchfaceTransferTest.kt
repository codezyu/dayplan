package com.codezyu.band

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.codezyu.band.data.BuiltInFace
import com.codezyu.band.ble.*
import com.codezyu.band.wire.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class WatchfaceTransferTest {
    private fun spectrum()=InstrumentationRegistry.getInstrumentation().context.assets
        .open("Band-Spectrum.hwt").use(::watchfaceBytes)

    private class UnitPacket(params:HuaweiPacket.ParamsProvider):HuaweiPacket(params) {
        fun body()=payload.copyOfRange(2,payload.size)
    }

    /** A simulated band requests each window, and checks every byte sent back to it. */
    private class Receiver(val data:ByteArray,val encrypted:Boolean=true):BandLink {
        val messages=mutableListOf<String>()
        val received=ByteArray(data.size)
        val ranges=ArrayDeque<Pair<Int,Int>>()
        var reject=false
        var stall=false
        var confirmed=false
        var registrations=0
        var units=0
        private var file=""
        private val id=19.toByte()
        private val peer=HuaweiPacket.ParamsProvider().apply { secretKey=ByteArray(16){it.toByte()} }
        private val outgoing=Frames(peer)
        private val responses=Channel<ByteArray>(Channel.UNLIMITED)
        val session=Session(this,PairIdentity("00:00:00:00:00:01","FF:FF:FF:01:02:03","fixture",null)) { messages+=it }
        private var part=UnitPacket(peer)
        private var offset=0
        private var end=0
        private var sequence=0
        init { session.params.secretKey=peer.secretKey }

        private fun reply(service:Int,command:Int,fields:HuaweiTLV) {
            HuaweiPacket(peer).apply {
                serviceId=service.toByte()
                commandId=command.toByte()
                setTlv(fields)
            }.serialize().forEach { responses.trySend(it).getOrThrow() }
        }

        private fun requestWindow(){
            if(ranges.isEmpty()){
                if(!stall) reply(0x27,5,HuaweiTLV().put(1,file).put(2,"1.0.0"))
                return
            }
            val (start,size)=ranges.removeFirst()
            offset=start
            end=start+size
            sequence=0
            val fields=HuaweiTLV().put(1,id).put(2,start)
            if(size<32768) fields.put(3,size.toShort()) else fields.put(3,size)
            reply(0x28,5,fields)
        }

        override suspend fun send(bytes:ByteArray,maxBlock:Int) {
            for(packet in outgoing.accept(bytes)) when(packet.serviceId.toInt() to packet.commandId.toInt()) {
                0x28 to 2 -> {
                    registrations++
                    file=packet.tlv.getString(5)
                    assertEquals(data.size,packet.tlv.getInteger(2).toInt())
                    reply(0x28,2,HuaweiTLV().put(127,if(reject)100004 else 100000))
                    if(!reject)reply(0x28,3,HuaweiTLV().put(1,id))
                }
                0x28 to 3 -> {
                    assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(data),packet.tlv.getBytes(3))
                    reply(0x28,4,HuaweiTLV().put(1,id).put(2,"1.0").put(3,30).put(4,0)
                        .put(5,240).put(6,60000).put(7,0).put(8,0).put(9,(if(encrypted)0 else 1).toByte()))
                }
                0x28 to 4 -> requestWindow()
                0x27 to 5 -> {
                    assertEquals(file,packet.tlv.getString(1))
                    confirmed=true
                    reply(0x28,7,HuaweiTLV().put(1,id).put(2,0.toByte()))
                }
                0x28 to 7 -> assertEquals(id,packet.tlv.getByte(1))
                0x27 to 2 -> reply(0x27,2,HuaweiTLV().put(0x81,HuaweiTLV().put(0x82,
                    HuaweiTLV().put(3,file).put(4,"1.0.0").put(5,0.toByte()))))
                0x27 to 6 -> reply(0x27,6,HuaweiTLV().put(127,100004))
                else -> error("Unexpected command ${packet.serviceId}/${packet.commandId}")
            }
        }

        override suspend fun sendFile(bytes:ByteArray,maxBlock:Int) {
            if(!part.parse(bytes).complete)return
            val body=part.body()
            part=UnitPacket(peer)
            val unit=ByteBuffer.wrap(if(encrypted)HuaweiTLV().parse(body).decryptRaw(peer) else body)
            assertEquals(id,unit.get())
            assertEquals(sequence++,unit.get().toInt() and 255)
            assertEquals(offset,unit.int)
            val size=minOf(240,end-offset)
            assertEquals(size,unit.remaining())
            unit.get(received,offset,size)
            offset+=size
            units++
            if(offset==end) requestWindow()
        }
        override suspend fun read()=responses.receive()
        override fun close()=Unit
    }

    @Test fun spectrumCrosses47PercentAndHandlesARepeatedWindow()=runBlocking {
        val data=spectrum()
        assertEquals(47,60000*100/data.size)
        val band=Receiver(data)
        band.ranges.addAll(listOf(0 to 60000,59760 to 240,60000 to 60000,120000 to data.size-120000))
        val result=withTimeout(15000){band.session.installFace(data)}
        assertEquals(result.face,result.list.single())
        assertArrayEquals(data,band.received)
        assertTrue(band.confirmed)
        assertEquals(1,band.registrations)
        assertFalse(band.session.unfinishedUpload)
        assertTrue(band.messages.any { it.contains("47%") && it.contains("等待") })
        assertTrue(band.messages.any { it.contains("补发") })
        assertTrue(band.messages.any { it.contains("48%") })
        assertTrue(band.messages.any { it.contains("99%") })
    }

    @Test fun stalledWindowReleasesTheSessionWithoutRegisteringAgain()=runBlocking {
        val band=Receiver(spectrum(),encrypted=false)
        band.ranges.addLast(0 to 60000)
        band.stall=true
        val failure=runCatching { withTimeout(8000){band.session.installFace(band.data,600)} }.exceptionOrNull()
        assertTrue(failure is BandError && failure.message.orEmpty().contains("47%"))
        assertTrue(band.session.unfinishedUpload)
        assertEquals(250,band.units)
        assertEquals(1,band.registrations)
    }

    @Test fun allCurrentTemplatesTransferWithTheirOwnLengths()=runBlocking {
        val assets=InstrumentationRegistry.getInstrumentation().targetContext.assets
        for(item in BuiltInFace.entries){
            val data=assets.open("${item.base}.hwt").use(::watchfaceBytes)
            val band=Receiver(data,encrypted=false)
            for(offset in data.indices step 60000) band.ranges.addLast(offset to minOf(60000,data.size-offset))
            band.session.installFace(data)
            assertTrue(band.confirmed)
            assertArrayEquals(data,band.received)
            assertEquals(1,band.registrations)
        }
    }

    @Test fun registrationRefusalIsDistinctFromAStalledTransfer()=runBlocking {
        val band=Receiver(spectrum())
        band.reject=true
        val failure=runCatching { band.session.installFace(band.data) }.exceptionOrNull()
        assertTrue(failure is BandError && failure.message.orEmpty().contains("28/02 · 100004"))
        assertEquals(0,band.units)
        assertEquals(1,band.registrations)
        assertFalse(band.session.unfinishedUpload)
    }
}
