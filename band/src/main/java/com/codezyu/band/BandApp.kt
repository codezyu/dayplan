package com.codezyu.band

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.codezyu.band.alerts.BandConnection
import com.codezyu.band.ble.*
import com.codezyu.band.data.HealthStore
import com.codezyu.band.data.FaceLibrary
import com.codezyu.band.data.preview
import com.codezyu.band.weather.WeatherSync
import com.codezyu.band.wire.GB
import com.codezyu.band.wire.HuaweiCrypto
import com.codezyu.band.wire.HuaweiStressParser
import com.codezyu.band.wire.PairIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.TimeUnit

interface BandHost {
    val wrist:Band
    fun onBandHealthChanged()
    fun watchWeather():String?
    fun watchActivityGoal():Int?=null
    fun protectBandOwner(value:String):String
    fun readBandOwner(value:String):String
}

class SyncWorker(ctx:Context,params:WorkerParameters):CoroutineWorker(ctx,params) {
    override suspend fun doWork():Result {
        val band=(applicationContext as BandHost).wrist
        if(band.state.value.period==0 || !applicationContext.permitted(false)) return Result.success()
        band.sync(background=true, reason=HealthRefresh.SCHEDULED)
        return Result.success()
    }
}

data class FaceInstallation(
    val title:String, val progress:FaceTransfer=FaceTransfer(TransferStage.PREPARING,0),
    val installed:Face?=null, val previewSaved:Boolean=true
)

data class BandState(
    val address:String?=null, val name:String="HUAWEI Band 8",
    val power:Int?=null, val firmware:String?=null, val synced:Long=0,
    val busy:Boolean=false, val connected:Boolean=false, val scanning:Boolean=false,
    val message:String="", val failed:Boolean=false, val found:List<Peripheral> = emptyList(),
    val features:Set<Int> = emptySet(),val find:Boolean=false,
    val controls:Map<Setting,SettingValue> = emptyMap(),
    val edits:DeviceEdits=DeviceEdits(),val holdingLink:Boolean=false,
    val alarms:List<AlarmSlot>?=null, val faces:List<Face>?=null,
    val period:Int=2, val onOpen:Boolean=true, val goal:Int=480, val revision:Int=0,
    val healthIncomplete:Boolean=false,
    val ownerSaved:Boolean=false, val controlError:String?=null, val verification:String?=null,
    val verifying:Boolean=false, val installation:FaceInstallation?=null
){
    val occupied get()=busy || edits.pending.isNotEmpty()
    val needsControlAccess get()=controlError!=null || edits.failures.values.any { it.isControlDenial() }
    fun has(service:Int,cmd:Int)=features.contains(service*256+cmd)
    fun has(key:Setting)=has(key.service,key.command)
    val acceptsOwner get()=features.isEmpty() || (has(0x1a,5) && has(0x1a,6))
}

class Band(private val app:Context, private val wakeEdits:()->Unit={DeviceEditWorker.schedule(app)}){
    private val prefs=app.getSharedPreferences("preferences",Context.MODE_PRIVATE)
    private val pair=app.getSharedPreferences("device",Context.MODE_PRIVATE)
    val store=HealthStore(app)
    internal val faceLibrary by lazy { FaceLibrary(app) }
    internal val weather by lazy { WeatherSync(app) }
    private val ble=AndroidBle(app)
    private val refreshes=HealthSyncCoordinator()
    val connection by lazy { BandConnection(app,this) }
    private val current=MutableStateFlow(readState())
    private val sessions=SessionGate<Session>(reusable={ it.reusable() }) { session->
        current.update { it.copy(connected=false) }
        session.link.disconnect()
    }
    val state=current.asStateFlow()
    init {
        if (state.value.edits.pending.isNotEmpty()) wakeEdits()
    }
    private fun readState()=BandState(
        address=pair.getString("address",null), name=pair.getString("name",null) ?: "HUAWEI Band 8",
        power=pair.getInt("power",-1).takeIf { it>=0 }, firmware=pair.getString("firmware",null),
        synced=store.lastSync,features=pair.getStringSet("features",null).orEmpty().map { it.toInt() }.toSet(),
        find=pair.getBoolean("find",false),
        ownerSaved=hasOwner(pair.getString("address",null)),
        edits=DeviceEdits.decode(pair.getString("edits",null)),
        controls=Setting.entries.mapNotNull { key -> pair.getString(key.name,null)?.let { key to SettingValue.parse(it) } }.toMap(),
        period=prefs.getInt("period",2),onOpen=prefs.getBoolean("open",true),goal=prefs.getInt("goal",480)
    )
    private fun report(text:String) {current.update { it.copy(message=text) }}
    fun feedback(text:String,failed:Boolean=false) {
        current.update { it.copy(message=text,failed=failed,revision=it.revision+1,synced=store.lastSync,
            controlError=if(failed && text.isControlDenial()) text else it.controlError) }
    }
    internal fun controlDenied(message:String) {
        current.update { it.copy(controlError=message) }
    }
    fun options(period:Int=state.value.period, onOpen:Boolean=state.value.onOpen,goal:Int=state.value.goal) {
        prefs.edit().putInt("period",period).putBoolean("open",onOpen).putInt("goal",goal).apply()
        current.update { it.copy(period=period,onOpen=onOpen,goal=goal) }
        schedule()
    }
    private fun schedule() {
        val work=WorkManager.getInstance(app)
        val s=state.value
        if (s.period==0 || s.address==null) work.cancelUniqueWork("sync")
        else work.enqueueUniquePeriodicWork("sync",ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<SyncWorker>(s.period.toLong(),TimeUnit.HOURS)
                .setInitialDelay(s.period.toLong(),TimeUnit.HOURS).build())
    }

    /** The imported device is now local. Refresh the previously created UI and link objects. */
    fun afterImport() {
        store.resetChecks()
        current.value=readState().copy(revision=current.value.revision+1)
        connection.reload()
        weather.enable(prefs.getBoolean("weather",false))
        schedule()
        connection.refresh()
    }

    suspend fun scan(){
        current.update {it.copy(scanning=true,found=emptyList(),message="正在寻找华为手环 8…",failed=false)}
        try{
            ble.discover { d ->
                current.update { s -> s.copy(found=(s.found.filterNot { it.address==d.address }+d).sortedByDescending {it.rssi}) }
            }
            report(if(state.value.found.isEmpty()) "没找到手环。请点亮手环，确认已进入配对界面。" else "选择要配对的手环")
        }catch(e:CancellationException){ report("");throw e }
        catch(e:Exception){feedback(e.message ?: "无法扫描，请检查蓝牙权限",true)}
        finally {current.update {it.copy(scanning=false)}}
    }

    private fun identity(address:String):PairIdentity {
        val client=pair.getString("client",null) ?: "FF:FF:FF:"+GB.hexdump(HuaweiCrypto.generateNonce().copyOf(3)).chunked(2).joinToString(":")
        val androidId=pair.getString("identity",null) ?: GB.hexdump(HuaweiCrypto.generateNonce())
        pair.edit().putString("client",client).putString("identity",androidId).apply()
        return PairIdentity(address,client,androidId,pair.getString("key",null)?.let(GB::hexStringToByteArray))
    }

    private fun hasOwner(address:String?) =
        address!=null && pair.getString("ownerDevice",null)==address && pair.contains("ownerNumber")

    private fun storedOwner(address:String):BandOwner? {
        if(!hasOwner(address)) return null
        val sealed=pair.getString("ownerNumber",null) ?: return null
        val value=runCatching { (app.applicationContext as BandHost).readBandOwner(sealed) }
            .getOrNull()?.takeIf(BandOwner::valid) ?: return null
        return BandOwner(value,pair.getBoolean("ownerAgreements",false))
    }

    private suspend fun openSession(chosen:Peripheral?,reconnect:Boolean,requestedOwner:BandOwner?=null):Session {
        val address=chosen?.address ?: state.value.address ?: throw BandError("请先连接手环")
        val identity=identity(address)
        val first=chosen!=null && pair.getString("address",null)!=address
        val onProgress:(String)->Unit={ if(state.value.busy) report(it) }
        return openBandLink(identity,{ble.connect(address)},onProgress,reconnect && !first) { session,params ->
            session.pair(first,android.os.Build.MODEL,params)
            val token=identity.secretKey ?: throw BandError("配对未完成，请在手环上确认")
            synchronized(this@Band) {
                if(chosen==null && state.value.address!=address) throw CancellationException("配对已移除")
                pair.edit().putString("address",address).putString("key",GB.hexdump(token))
                    .apply { if(chosen!=null) putString("name",chosen.name) }.commit()
                current.update { it.copy(address=address, name=chosen?.name?:it.name) }
            }
            if(chosen!=null) {
                schedule()
                withContext(Dispatchers.Main.immediate) { connection.refresh() }
            }
            val owner=requestedOwner ?: storedOwner(address)
            val prior=state.value
            session.identify(owner,chosen?.name ?: prior.name,
                expandFirst=first || prior.features.isEmpty() || prior.has(1,0x37))
            val features=session.commands.flatMap { (s,commands)->commands.map { s*256+it } }.toSet()
            synchronized(this@Band) {
                if(state.value.address!=address) throw CancellationException("配对已移除")
                pair.edit().putStringSet("features",features.map { it.toString() }.toSet())
                    .putInt("power",session.power ?: -1).putString("firmware",session.firmware)
                    .putBoolean("find",session.hasExtension(79)).apply()
                current.update {it.copy(power=session.power,firmware=session.firmware,features=features,
                    ownerSaved=hasOwner(address),
                    controlError=session.ownerError ?: it.controlError,
                    find=session.hasExtension(79),connected=true)}
            }
        }
    }

    /** One user-initiated check on the existing pairing. No pairing record or queued write
     * is erased. Only a successful protected read allows a new owner ID to be remembered. */
    internal suspend fun verifyControls(owner:BandOwner?=null) = withContext(Dispatchers.IO) {
        val address=state.value.address ?: return@withContext
        sessions.access(keep={connection.keepLink}) {
            if(state.value.address!=address || state.value.occupied) return@access
            current.update { it.copy(busy=true,verifying=true,message="正在检查手环控制权限…",
                failed=false,verification=null) }
            try {
                if(owner!=null || live?.ownerError!=null || state.value.needsControlAccess) discard()
                val session=acquire { openSession(null,true,owner) }
                session.ownerError?.let { throw BandError(it) }
                val check=session.checkControls()
                val protected=if(owner!=null && check.verified && !check.denied)
                    (app.applicationContext as BandHost).protectBandOwner(owner.number) else null
                synchronized(this@Band) {
                    if(state.value.address!=address) return@synchronized
                    // The new per-command result supersedes the old rejection, even on timeout.
                    val next=state.value.edits.checked(alarms=true,faces=true)
                    pair.edit().putString("edits",next.encode()).apply {
                        if(protected!=null && owner!=null) putString("ownerDevice",address)
                            .putString("ownerNumber",protected).putBoolean("ownerAgreements",owner.agreements)
                    }.apply()
                    current.update { it.copy(edits=next,alarms=check.alarms ?: it.alarms,
                        faces=check.faces ?: it.faces,ownerSaved=protected!=null || it.ownerSaved,
                        controlError=if(check.denied) CONTROL_DENIED else null,
                        verification=check.description + if(protected!=null)"，已在本机保存原账号 ID" else "",
                        message="",failed=false) }
                }
            } catch(e:CancellationException) {
                discard()
                report("")
                throw e
            } catch(e:Exception) {
                discard()
                current.update { it.copy(message="",verification=when(e) {
                    is BandError -> e.message
                    is SecurityException -> "请在系统设置允许日序访问附近设备"
                    else -> "暂未连上手环，请靠近后再检查"
                }) }
            } finally {
                current.update { it.copy(busy=false,verifying=false) }
            }
        }
    }

    internal suspend fun removeOwner() = withContext(Dispatchers.IO) {
        sessions.access(keep={connection.keepLink}) {
            pair.edit().remove("ownerDevice").remove("ownerNumber").remove("ownerAgreements").apply()
            current.update { it.copy(ownerSaved=false,verification="已移除本机账号 ID，配对和记录已保留") }
            discard()
        }
    }

    internal fun dismissVerification() { current.update { it.copy(verification=null) } }

    internal suspend fun maintainConnection(connected:suspend (Session)->Unit) {
        sessions.maintain(enabled=connection::shouldRun,open={
            connection.connecting()
            openSession(null,true)
        },waiting=connection::waiting,connected=connected)
    }

    internal suspend fun <T> onSession(session:Session,action:suspend Session.()->T):T? =
        sessions.onSession(session,action)

    private suspend fun perform(chosen:Peripheral?=null, editing:Boolean=false, refresh:HealthRefresh?=null,
                                action:suspend Session.(SyncReport?)->String) =
        withContext(Dispatchers.IO) { sessions.access(keep={connection.keepLink}) {
        val health=refresh!=null
        if(chosen==null && state.value.address==null) return@access
        current.update {it.copy(busy=true,failed=false,message=if(live!=null)"正在处理…" else "正在连接手环…",found=emptyList())}
        try {
            val session=acquire { openSession(chosen,editing || connection.keepLink) }
            val result=if(health) session.fetchHealth(store,refresh==HealthRefresh.SLEEP) {
                discard()
                acquire { openSession(null,true) }
            } else null
            if(result!=null && result.checkedSleep) current.update { it.copy(healthIncomplete=result.sleepIncomplete) }
            val active=live
            if(active==null) feedback("${result?.description.orEmpty()}。重新连接未成功。",true)
            else feedback(active.action(result))
        } catch(e:CancellationException) {
            if(health) discard()
            if(editing) resetActive()
            report("已停止本次连接")
            throw e
        } catch(e:Exception) {
            if(health) current.update { it.copy(healthIncomplete=true) }
            val text=when {
                e is SecurityException -> "请在系统设置中允许访问附近设备"
                e is CommandRejected && e.service==0x28 && e.status==NO_PERMISSION && state.value.faces!=null ->
                    "可以读取列表，但手环拒绝了本次安装（100004，28/%02X）。请刷新已安装表盘核对。".format(e.command)
                e is IOException && (e is BandError || e.message?.any { it.code>255 }==true) -> e.message!!
                !state.value.connected -> "配对验证失败。请确认设备未被其他应用占用，并在手环端确认连接。"
                editing -> "连接中断，手环未确认操作"
                else -> "读取失败，${state.value.message}。已保留本地记录。"
            }
            if(health || e is ResponseTimeout || (e is IOException && e !is BandError)) discard()
            if(editing) completeEdit(text)
            feedback(text,true)
        } finally {
            if(live?.unfinishedUpload==true) discard()
            current.update {it.copy(busy=false,holdingLink=false)}
        }
    } }

    suspend fun sync(chosen:Peripheral?=null,background:Boolean=false,
                     reason:HealthRefresh=HealthRefresh.MANUAL) {
        val request=if(chosen!=null) HealthRefresh.PAIR else reason
        refreshes.run(request,{state.value},{store.lastActivityCheck}) {
            if(chosen!=null && chosen.address!=state.value.address) store.resetChecks()
            syncHealth(chosen,background,request)
        }
    }

    private suspend fun syncHealth(chosen:Peripheral?,background:Boolean,request:HealthRefresh)=coroutineScope {
        val forecast=if(weather.enabled) async { weather.load(background) } else null
        var retained:Session?=null
        try {
            perform(chosen,refresh=request) { result->
                val health=requireNotNull(result).description
                if(forecast!=null){
                    // Do not hold the shared BLE session while waiting for a slow location/network fix.
                    if(connection.keepLink && !forecast.isCompleted) retained=this
                    else {
                        if(!forecast.isCompleted) report("健康记录已保存，正在更新天气…")
                        forecast.await()?.let { weather.push(this,it) }
                    }
                }
                health
            }
            retained?.let { session->
                forecast?.await()?.let { data->
                    onSession(session){ weather.push(this,data) }
                        ?: weather.status("手机天气已更新，手环连接已断开")
                }
            }
        } finally { forecast?.cancel() }
    }

    suspend fun updateWeather(){
        val data=weather.load(background=false) ?: return
        if(state.value.address==null){
            weather.status("手机天气已更新，配对后随手环同步")
            return
        }
        if(weather.enabled) perform { weather.push(this,data) }
    }
    @Synchronized fun enqueue(edit:DeviceEdit) {
        val old=current.value
        if(old.address==null) return
        val next=old.edits.enqueue(edit)
        pair.edit().putString("edits",next.encode()).apply()
        current.update { it.copy(edits=next,failed=false,
            installation=if(edit is DeviceEdit.Install || edit is DeviceEdit.ChangeFace || edit==DeviceEdit.ReadFaces)
                null else it.installation) }
        if(old.edits.pending.isEmpty()) wakeEdits()
    }

    @Synchronized private fun beginEdit():DeviceEdit? {
        val head=current.value.edits.pending.firstOrNull() ?: return null
        val started=current.value.edits.copy(running=true)
        if(started.needsReceipt) pair.edit().putString("edits",started.encode()).apply()
        current.update { it.copy(edits=started,message="正在处理：${head.label}",holdingLink=false) }
        return head
    }

    @Synchronized private fun resetActive() {
        val queue=current.value.edits
        if(queue.needsReceipt) completeEdit("操作中断，请重新读取手环确认")
        else {
            val recovered=queue.recovered()
            pair.edit().putString("edits",recovered.encode()).apply()
            current.update { it.copy(edits=recovered) }
        }
    }

    @Synchronized private fun completeEdit(error:String?) {
        val queue=current.value.edits
        val head=queue.pending.firstOrNull() ?: return
        val next=queue.finished(error)
        val confirmed=(head as? DeviceEdit.Write)?.takeIf { error==null }
        pair.edit().apply {
            putString("edits",next.encode())
            if(confirmed!=null) putString(confirmed.key.name,confirmed.value.encode())
        }.apply()
        current.update { state ->
            state.copy(edits=next,controls=if(confirmed==null) state.controls
                else state.controls+(confirmed.key to confirmed.value))
        }
        if(head is DeviceEdit.Install && Uri.parse(head.uri).scheme=="content") runCatching {
            app.contentResolver.releasePersistableUriPermission(Uri.parse(head.uri),Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    internal suspend fun applyPending() {
        while(state.value.address!=null && state.value.edits.pending.isNotEmpty()) {
            perform(editing=true) { sendPending(this,idleMillis=if(connection.keepLink) 0 else 5000L) }
        }
    }

    internal suspend fun sendPending(session:Session,idleMillis:Long=0):String {
        var message="手环设置已更新"
        while(true) {
            val edit=beginEdit() ?: return message
            message=with(session) {
                when(edit) {
                    is DeviceEdit.Write -> {
                        val calibration=store.calibration?.let(HuaweiStressParser::stressDataFromJsonStr)
                        setting(edit.key,edit.value,calibration)
                        "已设置${edit.label}"
                    }
                    DeviceEdit.ReadAlarms -> {
                        val list=alarms()
                        current.update { it.copy(alarms=list) }
                        "已读取闹钟"
                    }
                    is DeviceEdit.Alarm -> changeAlarm(edit.before,edit.after)
                    DeviceEdit.ReadFaces -> {
                        val list=faces()
                        current.update { it.copy(faces=list) }
                        "已读取表盘"
                    }
                    is DeviceEdit.ChangeFace -> applyFace(edit.face,edit.delete)
                    is DeviceEdit.Install -> install(Uri.parse(edit.uri),edit.goalKcal)
                }
            }
            completeEdit(null)
            // Keep only this worker's link briefly so adjacent changes share one handshake.
            if(idleMillis>0 && current.value.edits.pending.isEmpty()) {
                current.update { it.copy(holdingLink=true,message=message) }
                withTimeoutOrNull(idleMillis) { current.first { it.edits.pending.isNotEmpty() } }
            }
        }
    }

    private suspend fun Session.changeAlarm(before:AlarmSlot?,after:AlarmSlot?):String {
        val fresh=alarms()
        val id=before?.id ?: (1..5).firstOrNull { n->fresh.none { it.id==n } } ?: throw BandError("手环闹钟已满")
        if(before!=null && before !in fresh) {
            current.update {it.copy(alarms=fresh)}
            throw BandError("手环上的闹钟已变化，已重新读取")
        }
        val next=fresh.filterNot { it.id==id }+listOfNotNull(after?.copy(id=id))
        writeAlarms(next.sortedBy { it.id })
        val confirmed=alarms()
        current.update {it.copy(alarms=confirmed)}
        val actual=confirmed.firstOrNull { it.id==id }
        if(actual!=after?.copy(id=id)) throw BandError("已刷新，请核对手环上的闹钟")
        return "闹钟已同步"
    }
    suspend fun findBand()=perform {
        report("正在查找手环")
        locate()
    }
    private suspend fun Session.applyFace(face:Face,delete:Boolean):String {
        report(if(delete) "正在删除表盘" else "正在切换表盘")
        selectFace(face,delete)
        val list=faces()
        current.update {it.copy(faces=list)}
        val target=list.firstOrNull { it.name==face.name }
        if(if(delete) target!=null else target?.current!=true) throw BandError("手环尚未确认，请稍后刷新")
        if(delete) faceLibrary.remove(face)
        return "表盘已更新"
    }
    fun queueInstall(uri:Uri,goalKcal:Int?=null) {
        if(uri.scheme=="content") runCatching {
            app.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        enqueue(DeviceEdit.Install(uri.toString(),goalKcal))
    }
    internal fun dismissInstallation(value:FaceInstallation){
        current.update { if(it.installation===value) it.copy(installation=null) else it }
    }
    private suspend fun Session.install(uri:Uri,goalKcal:Int?):String {
        report("正在检查本地表盘")
        val pack=faceLibrary.read(uri,goalKcal)
        val cover=pack.preview(uri.lastPathSegment?.substringAfterLast('/')?.removeSuffix(".hwt") ?: "本地表盘")
        val preview=if(goalKcal==null) cover else cover.copy(title="${cover.title} · $goalKcal 千卡")
        val result=installFace(pack.data){ progress->
            current.update { it.copy(installation=FaceInstallation(preview.title,progress)) }
        }
        val saved=runCatching { faceLibrary.save(result.face,preview) }.isSuccess
        current.update {it.copy(faces=result.list,installation=it.installation?.copy(
            installed=result.face,previewSaved=saved))}
        return "已安装「${preview.title}」"
    }
    @Synchronized fun forget(){
        if(current.value.occupied) return
        connection.clearReminders()
        store.resetChecks()
        pair.edit().clear().apply()
        store.calibration=null
        current.value=readState()
        weather.enable(false)
        connection.disableForwarding()
        schedule()
    }
}
