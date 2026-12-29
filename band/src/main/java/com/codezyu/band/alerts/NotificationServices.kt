package com.codezyu.band.alerts

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import com.codezyu.band.BandHost
import com.codezyu.band.R
import kotlinx.coroutines.*

internal fun ForwardingOptions.capture(sbn:StatusBarNotification,label:()->String):BandNotice? {
    if(!allows(sbn.packageName) || sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY!=0) return null
    return capture(sbn.packageName,label()) {
        val extras=sbn.notification.extras
        val title=extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val body=extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)
            ?: extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.lastOrNull()
        title to body?.toString().orEmpty()
    }
}

class BandListener:NotificationListenerService() {
    private val relay get()=(application as BandHost).wrist.connection

    override fun onNotificationPosted(sbn:StatusBarNotification) {
        val source=sbn.packageName
        if(source==packageName || !relay.state.value.forwarding) return
        val notice=relay.state.value.options.capture(sbn) {
            runCatching {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(source,0)).toString()
            }.getOrDefault(source)
        }
        if(notice!=null) relay.accept(notice)
    }

    override fun onListenerDisconnected(){
        super.onListenerDisconnected()
        relay.checkRevocation()
    }
}

/** Keeps the authenticated BLE link for the selected connection mode. */
class BandConnectionService:Service() {
    private val relay get()=(application as BandHost).wrist.connection
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var job:Job?=null
    override fun onBind(intent:Intent?)=null

    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        if(!relay.shouldRun()){
            stopSelf()
            return START_NOT_STICKY
        }
        val channel="band-link"
        val manager=getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(channel,"手环蓝牙连接",NotificationManager.IMPORTANCE_LOW))
        val open=android.app.PendingIntent.getActivity(this,0,
            Intent(this,com.codezyu.band.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        val status=NotificationCompat.Builder(this,channel)
            .setSmallIcon(R.drawable.brand_monochrome)
            .setContentTitle("日序 · 华为手环 8")
            .setContentText("正在保持蓝牙连接，点按管理手环")
            .setContentIntent(open).setOngoing(true).setSilent(true).build()
        if(Build.VERSION.SDK_INT>=29) startForeground(8,status,ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(8,status)
        relay.serviceStarted()
        if(job?.isActive!=true) job=scope.launch {
            withContext(Dispatchers.IO){ relay.listen() }
            stopSelf()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        relay.serviceStopped()
        super.onDestroy()
    }
}
