package com.codezyu.dayplan

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import com.codezyu.band.ble.permitted
import com.codezyu.band.ble.requiredPermissions
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest

class MainActivity : ComponentActivity() {
    private val vm by viewModels<Assistant>()
    private val transfer =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            vm.app.migration.releaseFile()
            vm.refreshSources()
            if (result.resultCode == Activity.RESULT_OK) finishMigration()
            else vm.say("已取消迁移，原记录保持不变")
        }
    private var syncOnGrant = false
    private val bluetooth =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            vm.refreshSources()
            if (permitted(false)) connectWrist(syncOnGrant) else vm.say("记录已保留。连接手环需要允许附近设备。")
        }
    private val permission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
            vm.notifications = allowed
            if (!allowed) vm.say("通知未开启，仍可在应用内查看日程")
        }

    private val coarse =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
            if (allowed) setOutdoor(true) else vm.say("未授权大致位置，室外环境已关闭")
        }

    fun setOutdoor(enabled: Boolean) {
        if (enabled && !vm.app.outside.permitted()) {
            coarse.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
            return
        }
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { vm.app.outside.enable(enabled) }
            vm.outdoorRevision++
            if (enabled) refreshOutdoor(true)
        }
    }

    private var outsideJob: Job? = null

    fun refreshOutdoor(force: Boolean = true) {
        if (
            !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) ||
                outsideJob?.isActive == true
        )
            return
        outsideJob =
            lifecycleScope.launch {
                val old = vm.app.outside.state.value.report
                vm.app.outside.refresh(force)
                if (old !== vm.app.outside.state.value.report) vm.outdoorRevision++
            }
    }

    override fun onStop() {
        outsideJob?.cancel()
        outsideJob = null
        super.onStop()
    }

    private val healthPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            vm.refreshSources()
        }

    fun askHealth() {
        if (Build.VERSION.SDK_INT >= 34 && HealthPlatform.available(this)) {
            runCatching { healthPermissions.launch(HealthPlatform.permissions()) }
                .onFailure { vm.say("系统健康平台暂不可用") }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) enter(intent)
        setContent { DayTheme { DayScreen(vm, this@MainActivity) } }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                vm.load()
                while (isActive) {
                    vm.tick()
                    refreshOutdoor(false)
                    delay(60_000L - System.currentTimeMillis() % 60_000L + 50)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (vm.panel == Panel.BAND) vm.refreshSources()
        vm.notifications = vm.app.alarms.available()
        vm.precise = vm.app.alarms.precise()
        vm.tick()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        enter(intent)
    }

    private fun enter(intent: Intent) {
        if (intent.action == WATER_ENTRY) {
            val day =
                runCatching { LocalDate.parse(intent.getStringExtra("date")) }.getOrNull() ?: return
            val id =
                intent.getStringExtra("id")?.takeIf { it.startsWith("care-") && "WATER" in it }
                    ?: return
            vm.drinkPrompt = DrinkPrompt(day, id)
            intent.action = null
            return
        }
        intent.getStringExtra("apps")?.let {
            vm.selectTab(0)
            vm.show(null)
            vm.show(privatePanel(it))
        }
    }

    fun migrateBand() {
        runCatching { transfer.launch(vm.app.migration.request()) }
            .onFailure { vm.say("请先将原 Band 覆盖升级到 1.0.13 或更新版") }
    }

    fun finishMigration() {
        vm.run(
            close = false,
            onSaved = {
                vm.app.wrist.afterImport()
                vm.load()
                vm.refreshSources()
                connectWrist(true)
            },
        ) {
            runCatching {
                    vm.app.migration.importInto(vm.app.wrist.store, vm.app.band)
                    Outcome(summary = "迁移完成，手环记录已保存在日序")
                }
                .getOrElse { Outcome("迁移未完成，请点「继续迁移」或重新交接。原 Band 中的数据已保留。") }
        }
    }

    fun connectWrist(sync: Boolean) {
        val band = vm.app.wrist
        if (band.state.value.address == null) return
        if (!permitted(false)) {
            syncOnGrant = sync
            bluetooth.launch(requiredPermissions(false))
            return
        }
        band.connection.refresh()
        if (sync) {
            vm.app.scope.launch { if (!band.state.value.occupied) band.sync(background = true) }
        }
    }

    fun wristPage(page: String) {
        open(Intent(this, com.codezyu.band.MainActivity::class.java).putExtra("page", page))
    }

    fun askNotices(initial: Boolean = false) {
        if (
            Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED &&
                (initial ||
                    shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))
        ) {
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else if (!initial) {
            open(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            )
        }
    }

    fun open(i: Intent) = runCatching { startActivity(i) }.onFailure { vm.say("无法打开，请检查应用是否可用") }

    fun privateAction(target: Panel) {
        val p = vm.data?.profile ?: return
        val direct = singlePrivateIntent(target, p)
        if (direct != null) open(direct)
        else vm.show(if (p.privateApps.isEmpty()) Panel.APPS else target)
    }

    fun openApp(pkg: String, stop: Boolean) {
        if (pkg !in (vm.data?.profile?.privateApps ?: emptySet())) return
        privateIntent(pkg, stop)?.let { open(it) } ?: vm.say("未找到应用")
    }
}

enum class Panel {
    PROFILE,
    CALENDAR,
    RULES,
    APPS,
    STOP,
    OPEN,
    BAND,
    ASK,
    AI,
    ADVICE,
    ADVICE_EDIT,
    TODAY_RECORDS,
    CHECKIN,
    CLEAR,
    HISTORY,
    UPDATE,
    SOURCES,
    REMINDERS,
}

class Assistant(application: Application) : AndroidViewModel(application) {
    val app = application as DayApp
    val updates = Updates(app, viewModelScope)
    var data by mutableStateOf<Dashboard?>(null)
    var ready by mutableStateOf(false)
    var tab by mutableIntStateOf(0)
    var panel by mutableStateOf<Panel?>(null)
    internal var followUp by mutableStateOf<String?>(null)
        private set

    var detail by mutableStateOf<Block?>(null)
    var preview by mutableStateOf(false)
    var now by mutableStateOf(LocalDateTime.now())
    var notifications by mutableStateOf(false)
    var precise by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var toast by mutableStateOf<String?>(null)
    internal var ai by mutableStateOf(app.engine.analysis.state.value)
    internal var board by mutableStateOf<DailyBoard?>(null)
    internal var drinkPrompt by mutableStateOf<DrinkPrompt?>(null)
    internal var editingAdvice: Int? = null

    internal fun quickWater(ml: Int, prompt: DrinkPrompt? = null) {
        run(
            close = false,
            onSaved = {
                drinkPrompt = null
                refreshSources()
            },
        ) {
            app.engine.quickWater(ml, prompt)
        }
    }

    internal var outdoorRevision by mutableIntStateOf(0)
    internal var sourceRevision by mutableIntStateOf(0)
        private set

    private data class HealthCache(
        val revision: Int,
        val at: LocalDateTime,
        val data: PlatformTotals,
    )

    private var cachedHealth: HealthCache? = null

    fun refreshSources() {
        sourceRevision++
    }

    fun selectTab(index: Int) {
        tab = index
        preview = false
        if (index == 2) refreshSources()
    }

    private suspend fun sense(stamp: LocalDateTime, previous: PlatformTotals?): BodySources {
        val zone = ZoneId.systemDefault()
        val today = stamp.toLocalDate()
        val health =
            previous
                ?: try {
                    HealthPlatform.read(app, today, stamp.atZone(zone).toInstant(), zone)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: RuntimeException) {
                    PlatformTotals(available = HealthPlatform.available(app))
                }
        return app.body.collect(stamp, health)
    }

    internal suspend fun measure(view: Dashboard, revision: Int) {
        val stamp = LocalDateTime.now()
        val day = stamp.toLocalDate()
        if (view.calendarToday.plan.date != day) return
        val previous =
            cachedHealth?.takeIf {
                it.revision == revision &&
                    it.at.toLocalDate() == day &&
                    stamp >= it.at &&
                    stamp < it.at.plusMinutes(15)
            }
        val result =
            withContext(Dispatchers.IO) {
                val sources = sense(stamp, previous?.data)
                ensureActive()
                app.engine.refresh(stamp, readBand = false, observations = sources)
            }
        if (result != null && previous == null)
            cachedHealth = HealthCache(revision, stamp, result.platform)
        board = result
    }

    internal fun log(kind: IntakeKind, amount: Int) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { app.engine.changeFacts { logIntake(kind, amount) } }
            refreshSources()
        }
    }

    internal fun undoLog(id: Long) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { app.engine.changeFacts { removeIntake(id) } }
            refreshSources()
        }
    }

    internal fun saveReport(data: CheckIn, closePanel: Boolean = true) {
        run(
            close = closePanel,
            onSaved = {
                refreshSources()
                if (closePanel) tab = 2
            },
        ) {
            app.engine.changeFacts { recordCheckIn(data) }
            Outcome(summary = if (data.replacesMeal == null) "已记下" else "已更正这一餐")
        }
    }

    internal fun undoReport(id: Long) {
        run(close = false, onSaved = { refreshSources() }) {
            app.engine.changeFacts { removeCheckIn(id) }
            Outcome(summary = "已撤销本次记录")
        }
    }

    internal fun rateAnalysis(review: Review, effect: ActionEffect) {
        run(close = false, onSaved = { refreshSources() }) {
            app.engine.changeFacts { rate(review.id, effect) }
            Outcome(summary = "已记录效果")
        }
    }

    init {
        viewModelScope.launch { app.engine.analysis.state.collectLatest { ai = it } }
        viewModelScope.launch {
            app.engine.versions.collectLatest {
                val view = withContext(Dispatchers.IO) { app.engine.snapshot() }
                data = view
                if (view != null) ready = true
            }
        }
    }

    fun tick() {
        val before = now.toLocalDate()
        now = LocalDateTime.now()
        val saved = data ?: return
        if (now.toLocalDate() != before || planDate(now, saved.profile) != saved.today.plan.date)
            load()
    }

    fun load() {
        viewModelScope.launch {
            val stamp = LocalDateTime.now()
            val (updated, view) =
                withContext(Dispatchers.IO) {
                    val inputs = if (app.store.profile() != null) sense(stamp, null) else null
                    ensureActive()
                    app.engine.refresh(stamp, observations = inputs) to app.engine.snapshot(stamp)
                }
            cachedHealth = updated?.let { HealthCache(sourceRevision, stamp, it.platform) }
            board = updated
            data = view
            ready = true
        }
    }

    fun say(message: String) {
        toast = message
    }

    private val backStack = ArrayDeque<Panel>()

    fun closePanel() {
        panel = backStack.removeLastOrNull()
        error = null
        followUp = null
    }

    fun show(target: Panel?, question: String? = null) {
        if (target == null) backStack.clear()
        else if (target in backStack) {
            while (backStack.removeLast() != target) {}
        } else panel?.takeIf { it != target }?.let(backStack::addLast)
        followUp = question
        error = null
        panel = target
    }

    fun run(close: Boolean = true, onSaved: () -> Unit = {}, work: () -> Outcome) {
        if (busy) return
        error = null
        busy = true
        viewModelScope.launch {
            val result =
                withContext(Dispatchers.IO) {
                    runCatching { work() }.getOrElse { Outcome("这次调整未能保存，请重试。") }
                }
            data = withContext(Dispatchers.IO) { app.engine.snapshot() }
            busy = false
            if (result.error != null) {
                if (panel == null && data != null) say(result.error) else error = result.error
            } else {
                if (close) closePanel()
                onSaved()
                result.summary?.let { say(it) }
            }
        }
    }
}
