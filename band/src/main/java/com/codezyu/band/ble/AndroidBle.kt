@file:Suppress("DEPRECATION")
package com.codezyu.band.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

fun requiredPermissions(scanning: Boolean): Array<String> = when {
    Build.VERSION.SDK_INT >= 31 -> if (scanning)
        arrayOf(Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.BLUETOOTH_CONNECT)
    scanning -> arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    else -> emptyArray()
}
fun Context.permitted(scan:Boolean) = requiredPermissions(scan).all { checkSelfPermission(it)==PackageManager.PERMISSION_GRANTED }

@SuppressLint("MissingPermission")
class AndroidBle(private val context:Context) {
    private fun adapter(scan:Boolean):BluetoothAdapter {
        if (!context.permitted(scan)) throw IOException("请先允许访问附近设备")
        val adapter=context.getSystemService(BluetoothManager::class.java)?.adapter
            ?: throw IOException("当前设备没有可用的蓝牙适配器")
        if (!adapter.isEnabled) throw IOException("蓝牙已关闭，请先打开蓝牙")
        return adapter
    }

    suspend fun discover(emit:(Peripheral)->Unit) {
        val bluetooth=adapter(true)
        val scanner=bluetooth.bluetoothLeScanner ?: throw IOException("无法启动低功耗蓝牙扫描")
        bluetooth.bondedDevices.forEach { d ->
            if (isBand8(d.name)) emit(Peripheral(d.name,d.address,null))
        }
        val failure=CompletableDeferred<Int>()
        val callback=object:ScanCallback(){
            override fun onScanFailed(errorCode:Int) { failure.complete(errorCode) }
            override fun onScanResult(callbackType:Int,result:ScanResult) {
                val name=result.scanRecord?.deviceName ?: result.device.name
                if (name!=null && isBand8(name)) emit(Peripheral(name,result.device.address,result.rssi))
            }
        }
        try {
            scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),callback)
            val code=withTimeoutOrNull(12_000) { failure.await() }
            if(code!=null) throw IOException("蓝牙扫描失败（$code），请稍后再试")
        } finally { runCatching { scanner.stopScan(callback) } }
    }

    suspend fun connect(address:String): BandLink {
        val remote=adapter(false).getRemoteDevice(address)
        return GattLink().apply {
            try { open(context,remote) } catch (e:Throwable) { close(); throw e }
        }
    }
}

private fun uuid4(hex:String)=UUID.fromString("0000$hex-0000-1000-8000-00805f9b34fb")
private val serviceId=uuid4("fe86")
private val writeId=uuid4("fe01")
private val notifyId=uuid4("fe02")
private val cccd=uuid4("2902")

// On Android 14 the stack can negotiate 517 even when this app requested 247. Keep file
// fragments within the requested ATT payload, and within the two reported limits.
internal fun fileWriteSize(payload:Int,peer:Int) = minOf(244,payload,peer).coerceAtLeast(1)

/** Keep just one GATT operation outstanding, even for a write command. A repeated range
 * after a complete pass selects acknowledged writes if the characteristic supports them.
 * A command-only band gets more spacing instead. This is reset for each installation. */
internal data class FileWriteMode(val type:Int,val spacingMillis:Long)

internal fun fileWriteMode(properties:Int,retry:Boolean):FileWriteMode {
    val acknowledged=properties and BluetoothGattCharacteristic.PROPERTY_WRITE!=0
    val command=properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE!=0
    return if(command && (!retry || !acknowledged))
        FileWriteMode(BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE,if(retry) 10L else 5L)
    else FileWriteMode(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT,0L)
}

/** Huawei framing and Android characteristic writes are two different boundaries.
 * Never change the on-wire file offset or sequence when splitting a frame for ATT. */
internal class FileWriteStream(
    private val properties:Int,
    private val clock:()->Long={SystemClock.elapsedRealtime()},
    private val wait:suspend (Long)->Unit={delay(it)}
) {
    var mode=fileWriteMode(properties,false)
        private set
    var limit=0
        private set
    private var lastStart:Long?=null

    fun retry() { mode=fileWriteMode(properties,true) }

    suspend fun send(frame:ByteArray,peer:Int,payload:()->Int,
                     write:suspend (ByteArray,Int)->Unit) {
        var offset=0
        while(offset<frame.size) {
            val previous=lastStart
            if(previous!=null && mode.spacingMillis>0) {
                val gap=mode.spacingMillis-(clock()-previous)
                if(gap>0) wait(gap)
            }
            limit=fileWriteSize(payload(),peer)
            val end=minOf(offset+limit,frame.size)
            val part=if(offset==0 && end==frame.size) frame else frame.copyOfRange(offset,end)
            lastStart=clock()
            write(part,mode.type)
            offset=end
        }
    }
}

@SuppressLint("MissingPermission")
private class GattLink : BluetoothGattCallback(),BandLink {
    private lateinit var gatt:BluetoothGatt
    private lateinit var writer:BluetoothGattCharacteristic
    @Volatile private var maxWrite=20
    private val connected=CompletableDeferred<Unit>()
    private val disconnected=CompletableDeferred<Unit>()
    private val discovered=CompletableDeferred<Unit>()
    private val subscribed=CompletableDeferred<Unit>()
    private val mtu=CompletableDeferred<Int>()
    private val writes=AtomicReference<CompletableDeferred<Unit>?>(null)
    private val inbox=Channel<ByteArray>(Channel.UNLIMITED)
    private var priorityRaised=false
    private var file:FileWriteStream?=null

    private fun fail(e:IOException){
        connected.completeExceptionally(e)
        discovered.completeExceptionally(e)
        subscribed.completeExceptionally(e)
        mtu.completeExceptionally(e)
        writes.getAndSet(null)?.completeExceptionally(e)
        inbox.close(e)
    }
    private fun finish(task:CompletableDeferred<Unit>,status:Int) {
        if(status==BluetoothGatt.GATT_SUCCESS) task.complete(Unit)
        else task.completeExceptionally(IOException("手环通信失败（GATT $status）"))
    }
    override fun onConnectionStateChange(g:BluetoothGatt,status:Int,newState:Int) {
        if(newState==BluetoothProfile.STATE_DISCONNECTED) disconnected.complete(Unit)
        if (newState==BluetoothProfile.STATE_DISCONNECTED || status!=BluetoothGatt.GATT_SUCCESS)
            fail(IOException("手环已断开（GATT $status）"))
        else if(newState==BluetoothProfile.STATE_CONNECTED) connected.complete(Unit)
    }
    override fun onServicesDiscovered(g:BluetoothGatt,status:Int) = finish(discovered,status)
    override fun onMtuChanged(g:BluetoothGatt,size:Int,status:Int) {
        // A late callback must still update the write ceiling after the initial wait.
        if(status==BluetoothGatt.GATT_SUCCESS) maxWrite=size-3
        mtu.complete(maxWrite)
    }
    override fun onDescriptorWrite(g:BluetoothGatt,d:BluetoothGattDescriptor,status:Int) = finish(subscribed,status)
    override fun onCharacteristicWrite(g:BluetoothGatt,c:BluetoothGattCharacteristic,status:Int) {
        if(c.uuid==writeId) writes.getAndSet(null)?.let { finish(it,status) }
    }
    @Deprecated("Pre-Android 13")
    override fun onCharacteristicChanged(g:BluetoothGatt,c:BluetoothGattCharacteristic) {
        if(Build.VERSION.SDK_INT<33 && c.uuid==notifyId) c.value?.let { inbox.trySend(it.copyOf()) }
    }
    override fun onCharacteristicChanged(g:BluetoothGatt,c:BluetoothGattCharacteristic,value:ByteArray) {
        if (c.uuid==notifyId) inbox.trySend(value.copyOf())
    }

    suspend fun open(ctx:Context,remote:BluetoothDevice) {
        gatt=remote.connectGatt(ctx,false,this,BluetoothDevice.TRANSPORT_LE)
            ?: throw IOException("无法创建蓝牙连接")
        withTimeoutOrNull(16_000){ connected.await() } ?: throw IOException("未连接到手环，请靠近手机并断开其他运动应用")
        if(gatt.requestMtu(247)) withTimeoutOrNull(3_000){ mtu.await() }
        if(!gatt.discoverServices() || withTimeoutOrNull(10_000){ discovered.await() }==null)
            throw IOException("读取手环蓝牙服务超时")
        val service = gatt.getService(serviceId) ?: throw IOException("未找到华为手环服务 FE86")
        writer=service.getCharacteristic(writeId) ?: throw IOException("手环缺少写入通道")
        val reader=service.getCharacteristic(notifyId) ?: throw IOException("手环缺少读取通道")
        val descriptor=reader.getDescriptor(cccd) ?: throw IOException("手环未提供通知订阅")
        if(!gatt.setCharacteristicNotification(reader,true)) throw IOException("无法订阅手环数据")
        val payload=if(reader.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY!=0)
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        val ok=if(Build.VERSION.SDK_INT>=33) gatt.writeDescriptor(descriptor,payload)==BluetoothStatusCodes.SUCCESS
            else { descriptor.value=payload;gatt.writeDescriptor(descriptor) }
        if(!ok || withTimeoutOrNull(8_000){subscribed.await()}==null) throw IOException("订阅手环数据失败")
    }
    override suspend fun send(bytes:ByteArray,maxBlock:Int) {
        val mode=if(writer.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE!=0)
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        val size=minOf(maxWrite,maxBlock).coerceAtLeast(1)
        for(i in bytes.indices step size)
            writePart(bytes.copyOfRange(i,minOf(i+size,bytes.size)),mode,false)
    }
    override suspend fun sendFile(bytes:ByteArray,maxBlock:Int) {
        checkNotNull(file).send(bytes,maxBlock,{maxWrite}) { part,type-> writePart(part,type,true) }
    }
    override fun fileTransfer(active:Boolean) {
        file=if(active) FileWriteStream(writer.properties) else null
        if(active==priorityRaised) return
        val priority=if(active) BluetoothGatt.CONNECTION_PRIORITY_HIGH
                     else BluetoothGatt.CONNECTION_PRIORITY_BALANCED
        val accepted=runCatching { gatt.requestConnectionPriority(priority) }.getOrDefault(false)
        priorityRaised=active && accepted
    }
    override fun retryFileWrites() {
        file?.retry()
    }
    override fun fileWriteInfo():String {
        val stream=file ?: return ""
        val style=if(stream.mode.type==BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) "逐包回执" else "连续写入"
        return "蓝牙 ${stream.limit} B · $style"
    }
    private suspend fun writePart(part:ByteArray,mode:Int,bulk:Boolean) {
        val completed=withTimeoutOrNull(8_000) {
            while(true) {
                val done=CompletableDeferred<Unit>()
                writes.set(done)
                try {
                    if(Build.VERSION.SDK_INT>=33) {
                        val status=gatt.writeCharacteristic(writer,part,mode)
                        // BUSY explicitly means this part was not submitted. Never retry
                        // an accepted write on a missing callback or a device error.
                        if(bulk && status==BluetoothStatusCodes.ERROR_GATT_WRITE_REQUEST_BUSY) {
                            writes.compareAndSet(done,null)
                            delay(10)
                            continue
                        }
                        if(status!=BluetoothStatusCodes.SUCCESS) throw IOException("蓝牙写入未提交（$status）")
                    } else {
                        writer.writeType=mode
                        writer.value=part
                        if(!gatt.writeCharacteristic(writer)) throw IOException("写入手环失败")
                    }
                    done.await()
                    break
                } finally { writes.compareAndSet(done,null) }
            }
        }
        if(completed==null) throw IOException("蓝牙写入超时")
    }

    override fun poll()=inbox.tryReceive().getOrNull()
    override suspend fun read()=inbox.receive()

    override suspend fun awaitDisconnect() = disconnected.await()

    override suspend fun disconnect() {
        try {
            if(!disconnected.isCompleted && runCatching { gatt.disconnect() }.isSuccess) {
                // The next session must not overlap a disconnect still in flight on Android.
                withTimeoutOrNull(1200) { disconnected.await() }
            }
        } finally {
            runCatching { gatt.close() }
            // A timed-out disconnect need not produce another Android callback.
            disconnected.complete(Unit)
            inbox.close()
        }
    }
    override fun close() {
        if (::gatt.isInitialized) {
            runCatching { gatt.disconnect() }
            runCatching { gatt.close() }
        }
        inbox.close()
    }
}
