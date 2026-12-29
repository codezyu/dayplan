package com.codezyu.band

import android.bluetooth.BluetoothGattCharacteristic as Gatt
import com.codezyu.band.ble.FileWriteStream
import com.codezyu.band.ble.fileWriteMode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException

class FileWriteStreamTest {
    @Test fun onlyUseSupportedWriteModes() {
        val both=Gatt.PROPERTY_WRITE or Gatt.PROPERTY_WRITE_NO_RESPONSE
        assertEquals(Gatt.WRITE_TYPE_NO_RESPONSE,fileWriteMode(both,false).type)
        assertEquals(Gatt.WRITE_TYPE_DEFAULT,fileWriteMode(both,true).type)
        for(retry in listOf(false,true)){
            assertEquals(Gatt.WRITE_TYPE_DEFAULT,fileWriteMode(Gatt.PROPERTY_WRITE,retry).type)
            assertEquals(Gatt.WRITE_TYPE_NO_RESPONSE,fileWriteMode(Gatt.PROPERTY_WRITE_NO_RESPONSE,retry).type)
        }
    }

    @Test fun lateMtuCallbackAndChangingPeerLimitPreserveAllBytes()=runBlocking {
        var now=0L
        val stream=FileWriteStream(Gatt.PROPERTY_WRITE_NO_RESPONSE,{now},{now+=it})
        val original=ByteArray(65536){it.toByte()}
        val received=ByteArrayOutputStream()
        val sizes=mutableListOf<Int>()
        val times=mutableListOf<Long>()
        var capacity=20
        suspend fun send(from:Int,to:Int,peer:Int) {
            stream.send(original.copyOfRange(from,to),peer,{capacity}) { bytes,mode ->
                assertEquals(Gatt.WRITE_TYPE_NO_RESPONSE,mode)
                assertTrue(bytes.size<=minOf(capacity,peer,244))
                times+=now
                sizes+=bytes.size
                received.write(bytes)
                // A slow callback already provides spacing; don't add a second full delay.
                now+=if(sizes.size==2)15 else 1
                capacity=if(sizes.size==1)182 else 514
            }
        }
        send(0,4096,512)
        assertEquals(listOf(20,182,244),sizes.take(3))
        assertEquals(listOf(0L,5L,20L),times.take(3))
        val prior=times.lastIndex
        stream.retry()
        send(4096,original.size,182)
        assertTrue(times.drop(prior).zipWithNext().all { (a,b) -> b-a==10L })
        assertArrayEquals(original,received.toByteArray())
    }

    @Test fun anAcceptedWriteFailureNeverResendsOrAdvances()=runBlocking {
        val stream=FileWriteStream(Gatt.PROPERTY_WRITE,{0L},{fail("Unexpected delay")})
        var writes=0
        val thrown=runCatching {
            stream.send(ByteArray(244),244,{20}) { _,_ ->
                writes++
                if(writes==2)throw IOException("disconnected")
            }
        }.exceptionOrNull()
        assertTrue(thrown is IOException)
        assertEquals(2,writes)
    }
}
