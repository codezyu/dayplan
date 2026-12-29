package com.codezyu.band.alerts

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import com.codezyu.band.Band
import com.codezyu.band.ble.CommandRejected
import com.codezyu.band.ble.NO_PERMISSION
import com.codezyu.band.ble.ResponseTimeout
import com.codezyu.band.wire.HuaweiConstants
import com.codezyu.band.wire.HuaweiPacket
import com.codezyu.band.ble.permitted
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.isActive
import kotlinx.coroutines.selects.select

data class ConnectionState(
    val options:ForwardingOptions=ForwardingOptions(),
    val access:Boolean=false,
    val keepConnected:Boolean=true,
    val linkStatus:String="",
    val forwarding:Boolean=false,
    val noticeError:String="",
    val localReminders:Boolean=false,
    val localBody:Boolean=true,
    val delivery:String=""
) {
    val wantsNotices get()=localReminders || (options.enabled && access && options.packages.isNotEmpty())
    val localStatus get()=when{
        !localReminders -> "已关闭"
        noticeError.isNotBlank() -> noticeError
        forwarding -> "已连接 · 蓝牙直发"
        else -> linkStatus.ifBlank { "等待连接" }
    }
    internal fun eligible(notice:BandNotice,ownPackage:String):BandNotice? =
        if(notice.source==ownPackage) {
            if(!localReminders) null else if(localBody) notice else notice.copy(title="",text="")
        }
        else if(access) notice.forDelivery(options) else null
    val maintain get()=keepConnected || wantsNotices
    val description:String get()=when {
        !options.enabled -> "已关闭"
        !access -> "等待通知使用权"
        options.packages.isEmpty() -> "请选择应用"
        noticeError.isNotEmpty() -> noticeError
        forwarding -> "手环已连接"
        linkStatus.isNotEmpty() -> linkStatus
        else -> "等待连接"
    }
}

internal fun Context.listenerAllowed():Boolean =
    if(Build.VERSION.SDK_INT>=27) getSystemService(NotificationManager::class.java)
        .isNotificationListenerAccessGranted(ComponentName(this,BandListener::class.java))
    else packageName in NotificationManagerCompat.getEnabledListenerPackages(this)

class BandConnection(private val app:Context,private val band:Band) {
    private val prefs=app.getSharedPreferences("forwarding",Context.MODE_PRIVATE)
    private fun readState():ConnectionState {
        val packages=prefs.getStringSet("packages",null)?.toSet().orEmpty()
        val enabled=prefs.getBoolean("enabled",false)
        val external=packages-app.packageName
        val options=ForwardingOptions(enabled && (app.packageName !in packages || external.isNotEmpty()),
            external,prefs.getBoolean("showContent",false))
        return ConnectionState(options,app.listenerAllowed(),
            keepConnected=prefs.getBoolean("keepConnected",true),
            localBody=prefs.getBoolean("localBody",app.packageName !in packages || options.showContent),
            localReminders=prefs.getBoolean("localReminders", enabled && app.packageName in packages))
    }
    private val current=MutableStateFlow(readState())
    private val reminders=LocalReminders()
    val state=current.asStateFlow()
    @Volatile private var inbox:Channel<BandNotice>?=null
    @Volatile private var started=false
    internal val keepLink get()=started && shouldRun()

    internal fun reload(){
        reminders.clear()
        current.value=readState()
    }

    fun setLocalReminders(enabled:Boolean){
        prefs.edit().putBoolean("localReminders",enabled).apply()
        current.update { it.copy(localReminders=enabled,delivery="") }
        if(!enabled) reminders.clear()
        refresh()
    }

    fun setLocalBody(enabled:Boolean) {
        prefs.edit().putBoolean("localBody",enabled).apply()
        current.update { it.copy(localBody=enabled) }
    }

    /** From the scheduler directly. No access to any other app's notifications is needed. */
    fun offerReminder(title:String,text:String,slot:Int,posted:Long,lifetime:Long):Boolean {
        if(!state.value.localReminders || band.state.value.address==null) return false
        val notice=BandNotice(app.packageName,"日序",title,text)
        current.update { it.copy(delivery=if(it.forwarding)"正在发送到手环" else "连接恢复后补发有效提醒") }
        reminders.offer(LocalReminders.Entry(slot,posted,posted+lifetime,notice))
        return true
    }

    fun cancelReminder(slot:Int) = reminders.cancel(slot)
    internal fun clearReminders() {
        reminders.clear()
        current.update { it.copy(delivery="") }
    }

    private fun isVisible(entry:LocalReminders.Entry):Boolean {
        // notify() is asynchronous. For delayed delivery confirm this exact notification is
        // still present, even if it was swiped away while the band was out of range.
        if(System.currentTimeMillis()-entry.posted<1000) return true
        return app.getSystemService(NotificationManager::class.java).activeNotifications.any {
            it.id==entry.slot && it.notification.`when`==entry.posted
        }
    }

    private fun rejected(e:CommandRejected) {
        if(e.status==NO_PERMISSION) band.controlDenied(e.message.orEmpty())
        val reason=if(e.status==NO_PERMISSION) "手环控制受限" else "手环拒绝了提醒"
        current.update { it.copy(noticeError=reason,delivery="") }
    }

    fun keepConnected(enabled:Boolean){
        prefs.edit().putBoolean("keepConnected",enabled).apply()
        current.update { it.copy(keepConnected=enabled) }
        refresh()
    }

    fun configure(options:ForwardingOptions){
        prefs.edit().putBoolean("enabled",options.enabled)
            .putBoolean("localReminders",state.value.localReminders)
            .putBoolean("localBody",state.value.localBody)
            .putStringSet("packages",options.packages)
            .putBoolean("showContent",options.showContent).apply()
        current.update { it.copy(options=options) }
        refresh()
    }
    fun disableForwarding()=configure(current.value.options.copy(enabled=false))

    internal fun shouldRun()=state.value.maintain && band.state.value.address!=null && app.permitted(false)

    /** Only a visible activity or an explicit pairing action starts the companion service. */
    fun refresh() {
        val access=app.listenerAllowed()
        current.update { it.copy(access=access) }
        val intent=Intent(app,BandConnectionService::class.java)
        if(!shouldRun()){
            if(started) app.stopService(intent)
            serviceStopped()
        }else if(!started){
            try {
                app.startForegroundService(intent)
                started=true
            } catch (_:IllegalStateException) {
                current.update { it.copy(linkStatus="请回到日序重新开启连接") }
            }
        }
    }

    fun checkRevocation() {
        if(!app.listenerAllowed()){
            current.update { it.copy(access=false) }
            if(!shouldRun() && started) app.stopService(Intent(app,BandConnectionService::class.java))
        }
    }

    internal fun serviceStarted(){started=true}
    internal fun serviceStopped(){
        started=false
        inbox?.cancel()
        inbox=null
        val status=if(!app.permitted(false)) "请先允许 Band 访问附近设备" else ""
        current.update { it.copy(forwarding=false,linkStatus=status,noticeError="") }
    }

    internal fun connecting() { current.update {it.copy(linkStatus="正在连接手环…")} }
    internal fun waiting() { current.update {it.copy(linkStatus="连接中断，等待重连")} }

    internal fun accept(notice:BandNotice){
        notice.forDelivery(state.value.options)?.let { inbox?.trySend(it) }
    }

    /** The link stays idle until it disconnects, a user opts into notifications or a message arrives.
     * Configuring or disabling forwarding never needs another pairing handshake.
     */
    internal suspend fun listen() {
        var sequence=0
        band.maintainConnection { session->
            current.update {it.copy(linkStatus="已连接")}
            coroutineScope {
                val closed=async { session.link.awaitDisconnect() }
                val modes=state.map { it.wantsNotices }.distinctUntilChanged().produceIn(this)
                var limit=0
                var queue:Channel<BandNotice>?=null
                suspend fun sendNotice(external:BandNotice?=null) {
                    band.onSession(session){
                        val local=if(external==null) reminders.next(System.currentTimeMillis(),::isVisible) else null
                        val next=external ?: local?.notice ?: return@onSession
                        val content=state.value.eligible(next,app.packageName)
                        if(content==null || (external!=null && !app.listenerAllowed())){
                            local?.let(reminders::finish)
                            return@onSession
                        }
                        sequence=sequence%255+1
                        val packet=content.asPacket(params,sequence.toShort(),limit,
                            hasExtension(77),hasExtension(94)||hasExtension(120))
                        send(packet.serialize())
                        // A completed Bluetooth write must not be replayed for a missing receipt.
                        local?.let(reminders::finish)
                        val ack=try { receive(2,1,600) }
                            catch(e:CommandRejected){ rejected(e);return@onSession }
                            catch(_:ResponseTimeout){ null }
                            catch(_:HuaweiPacket.ParseException){ null }
                        if(local!=null) {
                            val confirmed=ack?.tlv?.getAsInteger(0x7f,-1)==HuaweiConstants.RESULT_SUCCESS_INT
                            val result=if(confirmed)"手环已回执" else "已通过蓝牙发送，手环未回执"
                            current.update { it.copy(delivery=result,noticeError="") }
                        }
                    }
                }
                try {
                    while(isActive && shouldRun()) {
                        val stay=select<Boolean> {
                            closed.onAwait { false }
                            modes.onReceive { enabled->
                                inbox=null
                                queue?.cancel()
                                queue=null
                                current.update {it.copy(forwarding=false,noticeError="")}
                                if(enabled) {
                                    try {
                                        limit=band.onSession(session){configureNotices()} ?: return@onReceive false
                                        queue=Channel(32,onBufferOverflow=BufferOverflow.DROP_OLDEST)
                                        inbox=queue
                                        current.update {it.copy(forwarding=true)}
                                        reminders.signal()
                                    } catch(e:CommandRejected){
                                        rejected(e)
                                    } catch(e:NotificationsUnavailable){
                                        current.update {it.copy(noticeError=e.message.orEmpty())}
                                    }
                                }
                                true
                            }
                            if(queue!=null) reminders.ready.onReceive {
                                sendNotice()
                                true
                            }
                            queue?.onReceiveCatching { result->
                                val next=result.getOrNull() ?: return@onReceiveCatching false
                                sendNotice(next)
                                true
                            }
                        }
                        if(!stay) break
                    }
                } finally {
                    closed.cancel()
                    modes.cancel()
                    if(inbox===queue) inbox=null
                    queue?.cancel()
                    current.update {it.copy(forwarding=false,noticeError="")}
                }
            }
        }
    }
}
