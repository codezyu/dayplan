package com.codezyu.band

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.*
import androidx.lifecycle.*
import androidx.lifecycle.compose.*
import com.codezyu.band.ble.*
import com.codezyu.band.data.*
import com.codezyu.band.ui.*
import kotlinx.coroutines.*
import java.time.LocalDate

class MainActivity:ComponentActivity(){
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val band=(application as BandHost).wrist
        setContent { BandTheme { BandRoot(band, intent.getStringExtra("page"), ::finish) } }
    }
}

private val sections=listOf(Page.HEALTH,Page.SLEEP,Page.DEVICE)
private val symbols=listOf(Icons.Rounded.Favorite,Icons.Rounded.Bedtime,Icons.Rounded.Watch)

@Composable private fun BandRoot(band:Band, initial:String?, close:()->Unit) {
    val ctx=androidx.compose.ui.platform.LocalContext.current
    val s by band.state.collectAsStateWithLifecycle()
    val scope=rememberCoroutineScope()
    var page by rememberSaveable{ mutableStateOf(sections.firstOrNull { it.name==initial } ?: Page.DEVICE) }
    var dayNumber by rememberSaveable{mutableLongStateOf(LocalDate.now().toEpochDay())}
    var metric by rememberSaveable{mutableStateOf("hr")}
    val day=LocalDate.ofEpochDay(dayNumber)
    val currentMetric=metrics.first { it.id==metric }
    val main=page in sections
    var job by remember {mutableStateOf<Job?>(null)}
    var scanJob by remember {mutableStateOf<Job?>(null)}
    fun go(p:Page){
        if (page==Page.PAIR && p!=page) scanJob?.cancel()
        page=p
    }
    fun back() { if(page in sections) close() else go(if(page==Page.METRIC) Page.HEALTH else Page.DEVICE) }
    BackHandler{ back() }
    val snapshot by produceState<Snapshot?>(null,dayNumber,s.revision){
        value=withContext(Dispatchers.IO){band.store.load(day,365)}
    }
    fun runScan(){
        scanJob=scope.launch{band.scan()}
    }
    fun runSync(){
        job=scope.launch {band.sync()}
    }
    var scanIntent by rememberSaveable {mutableStateOf(false)}
    val grant=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){
        if(ctx.permitted(scanIntent)){
            band.connection.refresh()
            if(scanIntent)runScan() else runSync()
        }
        else band.feedback("未获得蓝牙权限。可在系统应用设置中允许附近设备。",true)
    }
    fun connect(scan:Boolean){
        if(ctx.permitted(scan)){ if(scan)runScan() else runSync() }
        else {scanIntent=scan;grant.launch(requiredPermissions(scan))}
    }
    var previousToday by rememberSaveable {mutableLongStateOf(LocalDate.now().toEpochDay())}
    val lifecycle=LocalLifecycleOwner.current
    DisposableEffect(lifecycle) {
        val observer=LifecycleEventObserver { _,event->
            if(event==Lifecycle.Event.ON_RESUME) band.connection.refresh()
            if(event==Lifecycle.Event.ON_START){
                band.connection.refresh()
                val today=LocalDate.now().toEpochDay()
                if(dayNumber==previousToday) dayNumber=today
                previousToday=today
                if(band.state.value.onOpen && ctx.permitted(false) && band.needsRefresh() && page in sections)runSync()
            }
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose {lifecycle.lifecycle.removeObserver(observer)}
    }
    Scaffold(containerColor=scheme.background,bottomBar={
        if(main) Column(Modifier.background(scheme.surface)){
            HorizontalDivider(color=scheme.outlineVariant,thickness=.6.dp)
            NavigationBar(containerColor=scheme.surface,tonalElevation=0.dp){
                sections.forEachIndexed { i,item->
                    NavigationBarItem(page==item,{go(item)},icon={Icon(symbols[i],null)},label={Text(item.title)},
                        colors=NavigationBarItemDefaults.colors(selectedTextColor=accent,selectedIconColor=accent,
                            indicatorColor=accent.copy(alpha=.1f),unselectedTextColor=soft,unselectedIconColor=soft))
                }
            }
        }
    }){insets->
        Box(Modifier.fillMaxSize().padding(insets),contentAlignment=Alignment.TopCenter){
            Column(Modifier.widthIn(max=650.dp).fillMaxSize().padding(horizontal=17.dp)) {
                Row(Modifier.fillMaxWidth().padding(top=12.dp,bottom=6.dp).heightIn(min=46.dp),verticalAlignment=Alignment.CenterVertically){
                    IconButton({back()}){Icon(Icons.AutoMirrored.Rounded.ArrowBack,if(main)"返回日序" else "返回",tint=ink)}
                    Title(if(page==Page.METRIC)currentMetric.name else page.title,Modifier.weight(1f))
                    if(main && page!=Page.DEVICE){
                        if(day!=LocalDate.now())TextButton({dayNumber=LocalDate.now().toEpochDay()}){Text("今天")}
                        if(s.address!=null) {
                            if(s.power!=null)Caption("${s.power}%  ")
                            IconButton({connect(false)},Modifier.size(42.dp).background(scheme.surface,CircleShape),enabled=!s.occupied){
                                if(s.occupied) CircularProgressIndicator(Modifier.size(18.dp),strokeWidth=2.dp)
                                else Icon(Icons.Rounded.Sync,"立即同步",tint=accent)
                            }
                        }else IconButton({go(Page.PAIR)},Modifier.size(42.dp).background(scheme.surface,CircleShape)){
                            Icon(Icons.Rounded.Add,"添加手环",tint=accent)
                        }
                    }
                }
                key(page,metric){
                    if(page==Page.FORWARD) ForwardingPage(band)
                    else Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom=24.dp),
                        verticalArrangement=Arrangement.spacedBy(12.dp)){
                        if(page in listOf(Page.HEALTH,Page.SLEEP,Page.METRIC)){
                            DayBar(day){dayNumber=it.toEpochDay()}
                            if(s.busy || s.failed)Status(s)
                            val snap=snapshot
                            if(snap==null || snap.day.date!=day){
                                Box(Modifier.fillMaxWidth().height(180.dp),contentAlignment=Alignment.Center){CircularProgressIndicator()}
                            }else when(page){
                                Page.HEALTH->Health(s,snap,{go(Page.PAIR)},{metric=it.id;go(Page.METRIC)},{go(Page.SLEEP)})
                                Page.SLEEP->SleepPage(s,snap,{go(Page.PAIR)}){band.options(goal=it)}
                                else->MetricDetail(snap,currentMetric)
                            }
                        }else when(page){
                            Page.DEVICE->Device(band,s,::go){connect(false)}
                            Page.PAIR->PairPage(s,{connect(true)}){d->
                                job=scope.launch {
                                    scanJob?.cancelAndJoin()
                                    band.sync(d)
                                    if(band.state.value.address!=null && page==Page.PAIR)go(Page.DEVICE)
                                }
                            }
                            Page.MONITOR,Page.WEAR->Controls(band,s,page==Page.MONITOR)
                            Page.ALARMS->AlarmPage(band,s)
                            Page.FACES->FacesPage(band,s)
                            Page.WEATHER->WeatherPage(band,s){scope.launch { band.updateWeather() }}
                            Page.DATA->DataPage(band,s)
                            Page.SYNC->SyncPage(band,s)
                            Page.ABOUT->AboutPage()
                            else->Unit
                        }
                        if(s.busy && job?.isActive==true) TextButton({job?.cancel()},Modifier.fillMaxWidth()){Text("停止本次连接")}
                    }
                }
            }
        }
    }
}
