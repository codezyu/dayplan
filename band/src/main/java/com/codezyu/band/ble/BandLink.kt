package com.codezyu.band.ble

import com.codezyu.band.wire.HuaweiPacket
import java.io.IOException

data class Peripheral(val name: String, val address: String, val rssi: Int?)
fun isBand8(name: String?) = name?.let {
    it.equals("HUAWEI Band 8",true) || it.startsWith("HUAWEI Band 8-",true)
} == true

/** One transaction at a time. The channel may also contain unsolicited frames. */
interface BandLink : AutoCloseable {
    suspend fun send(bytes: ByteArray, maxBlock: Int)
    suspend fun sendFile(bytes:ByteArray,maxBlock:Int) = send(bytes,maxBlock)
    /** The file writer has exclusive use of the link until it restores normal operation. */
    fun fileTransfer(active:Boolean) {}
    /** Only a new request for bytes already sent can change how this transfer is written. */
    fun retryFileWrites() {}
    fun fileWriteInfo():String = ""
    fun poll():ByteArray? = null
    suspend fun read(): ByteArray
    suspend fun disconnect() = close()
    suspend fun awaitDisconnect():Unit = kotlinx.coroutines.awaitCancellation()
}

/** GATT notifications may split frames, or combine the end of one frame and the start of the next.
 * Wire-level slices are reassembled by HuaweiPacket after individual CRC checks.
 */
class Frames(private val params: HuaweiPacket.ParamsProvider) {
    private var pending=byteArrayOf()
    private var packet=HuaweiPacket(params)
    fun accept(bytes: ByteArray): List<HuaweiPacket> {
        pending += bytes
        val complete = mutableListOf<HuaweiPacket>()
        while (pending.size>=3) {
            if (pending[0].toInt()!=0x5a) throw IOException("无法识别手环数据帧")
            val size = ((pending[1].toInt() and 255) shl 8) + (pending[2].toInt() and 255) + 5
            if (pending.size<size) break
            val frame=pending.copyOfRange(0,size)
            pending=pending.copyOfRange(size,pending.size)
            val message=packet.parse(frame)
            if (message.complete) {
                complete.add(message)
                packet=HuaweiPacket(params)
            }
        }
        return complete
    }
}
