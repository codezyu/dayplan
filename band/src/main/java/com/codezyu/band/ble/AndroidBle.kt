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

@SuppressLint("MissingPermission")
private class GattLink : BluetoothGattCallback(),BandLink {
    private lateinit var gatt:BluetoothGatt
    private lateinit var writer:BluetoothGattCharacteristic
    private var maxWrite=20
    private val connected=CompletableDeferred<Unit>()
    private val disconnected=CompletableDeferred<Unit>()
    private val discovered=CompletableDeferred<Unit>()
    private val subscribed=CompletableDeferred<Unit>()
    private val mtu=CompletableDeferred<Int>()
    private val writes=AtomicReference<CompletableDeferred<Unit>?>(null)
    private val inbox=Channel<ByteArray>(Channel.UNLIMITED)
    private var priorityRaised=false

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
        mtu.complete(if(status==BluetoothGatt.GATT_SUCCESS) size else 23)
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
        if(gatt.requestMtu(247)) maxWrite=(withTimeoutOrNull(3_000){ mtu.await() } ?: 23)-3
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
    override suspend fun send(bytes:ByteArray,maxBlock:Int)=write(bytes,maxBlock,false)
    override suspend fun sendFile(bytes:ByteArray,maxBlock:Int)=write(bytes,maxBlock,true)
    override fun fileTransfer(active:Boolean) {
        if(active==priorityRaised) return
        val priority=if(active) BluetoothGatt.CONNECTION_PRIORITY_HIGH
                     else BluetoothGatt.CONNECTION_PRIORITY_BALANCED
        val accepted=runCatching { gatt.requestConnectionPriority(priority) }.getOrDefault(false)
        priorityRaised=active && accepted
    }
    private suspend fun write(bytes:ByteArray,maxBlock:Int,file:Boolean) {
        val size=if(file) fileWriteSize(maxWrite,maxBlock) else minOf(maxWrite,maxBlock).coerceAtLeast(1)
        // A long file burst can outrun the peripheral when Android only confirms local queuing.
        val acknowledged=file && writer.properties and BluetoothGattCharacteristic.PROPERTY_WRITE!=0
        val mode=if(!acknowledged && writer.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE!=0)
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        for (i in bytes.indices step size) {
            val part=bytes.copyOfRange(i,minOf(i+size,bytes.size))
            val done=CompletableDeferred<Unit>()
            writes.set(done)
            val ok=if(Build.VERSION.SDK_INT>=33) gatt.writeCharacteristic(writer,part,mode)==BluetoothStatusCodes.SUCCESS
                else { writer.writeType=mode; writer.value=part;gatt.writeCharacteristic(writer) }
            if (!ok || withTimeoutOrNull(8_000){ done.await() }==null) throw IOException("写入手环失败")
            // Without an ATT response this callback can be immediate. Pace each physical
            // fragment, including those inside a single multi-fragment 28/06 unit.
            if(file && mode==BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) delay(5)
        }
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
