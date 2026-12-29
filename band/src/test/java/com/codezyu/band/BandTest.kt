package com.codezyu.band

import com.codezyu.band.ble.*
import com.codezyu.band.data.Snapshot
import com.codezyu.band.wire.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry

class BandTest {
    @Test fun onlyBand8(){
        assertTrue(isBand8("HUAWEI Band 8-123"))
        assertTrue(isBand8("Huawei Band 8"))
        assertFalse(isBand8("HUAWEI Band 8 Pro"))
        assertFalse(isBand8("HUAWEI Band 9-123"))
        assertFalse(isBand8("HUAWEI Band 80"))
    }
    private fun battery(level:Int):ByteArray {
        val params=HuaweiPacket.ParamsProvider()
        return HuaweiPacket(params).apply {
            serviceId=1
            commandId=8
            setEncryption(false)
            setTlv(HuaweiTLV().put(1,level.toByte()))
        }.serialize().single()
    }
    @Test fun fragmentedAndCoalesced() {
        val decoder=Frames(HuaweiPacket.ParamsProvider())
        val raw=battery(77)+battery(90)
        assertTrue(decoder.accept(raw.copyOfRange(0,1)).isEmpty())
        assertTrue(decoder.accept(raw.copyOfRange(1,4)).isEmpty())
        val parsed=decoder.accept(raw.copyOfRange(4,raw.size)).map {
            it.parseTlv()
            (it as DeviceConfig.BatteryLevel.Response).level.toInt()
        }
        assertEquals(listOf(77,90),parsed)
    }
    @Test fun crcError(){
        val raw=battery(50)
        raw[raw.lastIndex]=(raw.last().toInt() xor 1).toByte()
        assertThrows(HuaweiPacket.ChecksumIncorrectException::class.java) {
            Frames(HuaweiPacket.ParamsProvider()).accept(raw)
        }
    }
    @Test fun requestWaitsForMatchingReply() = runBlocking {
        val raw=battery(42)
        val received=ArrayDeque(listOf(raw.copyOfRange(0,4),raw.copyOfRange(4,raw.size)))
        val io=object:BandLink{
            override suspend fun read()=received.removeFirst()
            override suspend fun send(bytes:ByteArray,maxBlock:Int){}
            override fun close(){}
        }
        val session=Session(io,PairIdentity("00:00:00:00:00:00","FF:FF:FF:01:02:03","TEST",null)){}
        val reply=session.receive(1,8) as DeviceConfig.BatteryLevel.Response
        assertEquals(42,reply.level.toInt())
    }
    private fun archive(file:String,bytes:ByteArray):ByteArray {
        val buf=ByteArrayOutputStream()
        ZipOutputStream(buf).use { it.putNextEntry(ZipEntry(file));it.write(bytes);it.closeEntry() }
        return buf.toByteArray()
    }
    @Test fun hwtNestedAndDirect(){
        val data=byteArrayOf(1,2,3,4)
        for(item in listOf(data,archive("watchface.bin",data))){
            assertArrayEquals(data,watchfaceBytes(archive("com.huawei.watchface",item).inputStream()))
        }
        assertThrows(BandError::class.java){watchfaceBytes(archive("other",data).inputStream())}
    }
    @Test fun ambiguousSleepIsNotSharedAsExact(){
        val record=Snapshot.read("""{"days":[{"start":86400,"metrics":{"steps":0},"nights":3600,"nap":0}],"sessions":[{"start":84000,"end":87600,"recorded":3600,"awake":0,"unspecified":3600,"nap":false,"phases":[[84000,87600,0,0]]}],"points":[]}""")
        assertNull(record.mainSleep!!.exactMinutes)
        assertEquals(0,record.day.metrics["steps"])
        assertNull(record.day.metrics["hr"])
    }
}
