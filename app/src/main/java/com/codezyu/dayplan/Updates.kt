package com.codezyu.dayplan

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

internal data class UpdateState(
    val release: Release? = null,
    val checking: Boolean = false,
    val progress: Int? = null,
    val source: DownloadSource? = null,
    val ready: Boolean = false,
    val error: String? = null,
)

@Suppress("DEPRECATION")
internal fun verifyInstaller(context: Context, file: File, release: Release) {
    val pm = context.packageManager
    val flags =
        if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
        else PackageManager.GET_SIGNATURES
    val current = pm.getPackageInfo(context.packageName, flags)
    val candidate =
        pm.getPackageArchiveInfo(file.absolutePath, flags) ?: throw IOException("安装包无法解析")
    fun PackageInfo.keys() =
        if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures
    val keys = current.keys()
    if (
        candidate.packageName != context.packageName ||
            candidate.versionName != release.version ||
            candidate.versionCode != release.code ||
            candidate.versionCode <= current.versionCode ||
            keys.isNullOrEmpty() ||
            !keys.contentEquals(candidate.keys())
    )
        throw IOException("安装包与当前日序的版本或签名不匹配")
}

class Updates(private val app: Context, private val scope: CoroutineScope) {
    internal val state = MutableStateFlow(UpdateState())
    private val apk
        get() = File(app.cacheDir, "updates/Dayplan.apk")

    // Keep the download alive while Android displays installation permission settings.
    private var job: Job? = null

    fun check() {
        if (job?.isActive == true) return
        state.value = UpdateState(checking = true)
        job =
            scope.launch(Dispatchers.IO) {
                state.value =
                    try {
                        val latest = GitHub.latest(BuildConfig.VERSION_CODE)
                        val ready = latest != null && GitHub.matches(apk, latest)
                        if (ready) verifyInstaller(app, apk, latest)
                        UpdateState(release = latest, ready = ready)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        UpdateState(error = "无法检查更新，请确认能访问 GitHub 后重试。")
                    }
            }
    }

    internal fun download(release: Release) {
        if (job?.isActive == true) return
        val item = UpdateState(release)
        state.value = item.copy(progress = 0, source = release.downloads.first().source)
        job =
            scope.launch(Dispatchers.IO) {
                try {
                    GitHub.download(release, apk) { source, percent ->
                        ensureActive()
                        state.value = item.copy(progress = percent, source = source)
                    }
                    verifyInstaller(app, apk, release)
                    state.value = state.value.copy(progress = null, ready = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    state.value = item.copy(error = "下载或校验失败，请检查网络后重新下载。")
                }
            }
    }

    internal suspend fun installer(release: Release): Intent? =
        withContext(Dispatchers.IO) {
            try {
                if (!GitHub.matches(apk, release)) throw IOException("文件已失效")
                verifyInstaller(app, apk, release)
                val uri = FileProvider.getUriForFile(app, app.packageName + ".updates", apk)
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                state.value = UpdateState(release, error = "安装包已失效或签名不匹配，请重新下载。")
                null
            }
        }
}

@Composable
fun UpdateScreen(vm: Assistant, activity: MainActivity) {
    val state by vm.updates.state.collectAsState()
    val release = state.release
    val progress = state.progress
    val source = state.source
    val scope = rememberCoroutineScope()
    fun install() {
        if (release == null) return
        scope.launch { vm.updates.installer(release)?.let { activity.open(it) } }
    }
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (activity.packageManager.canRequestPackageInstalls()) install()
            else vm.say("尚未允许安装，已保留下载的安装包")
        }
    PanelPage("检查更新", vm) {
        Tile {
            Item(
                "日序  ${BuildConfig.VERSION_NAME} 测试版",
                "当前版本",
                ImageVector.vectorResource(R.drawable.ic_notice),
            )
        }
        when {
            state.checking -> {
                Label("正在检查 GitHub 上的最新测试版…")
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            release == null -> {
                SectionTitle(if (state.error == null) "已是最新版本" else "检查未完成")
                state.error?.let { Label(it, color = palette.error) }
                WideButton("重新检查") { vm.updates.check() }
            }
            else -> {
                SectionTitle("发现新版本  ${release.version} 测试版") {
                    Label(String.format(Locale.ROOT, "%.1f MB", release.bytes / 1048576.0))
                }
                if (release.notes.isNotBlank()) {
                    Tile {
                        Text(
                            release.notes,
                            Modifier.padding(16.dp),
                            fontSize = 15.sp,
                            lineHeight = 24.sp,
                        )
                    }
                }
                state.error?.let { Label(it, color = palette.error) }
                when {
                    progress != null && source != null -> {
                        Label(
                            if (progress == 100) "正在校验安装包…" else "${source.label} · 下载中  $progress%"
                        )
                        LinearProgressIndicator(
                            progress = { progress / 100f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    state.ready -> {
                        val prefix = source?.let { "${it.label} · " }.orEmpty()
                        Label("${prefix}安装包已校验。请在系统安装界面确认更新。")
                        WideButton("安装更新") {
                            if (activity.packageManager.canRequestPackageInstalls()) install()
                            else
                                runCatching {
                                        permission.launch(
                                            Intent(
                                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                                Uri.parse("package:${activity.packageName}"),
                                            )
                                        )
                                    }
                                    .onFailure { vm.say("请在系统设置中允许日序安装应用") }
                        }
                    }
                    else ->
                        WideButton(if (state.error == null) "加速下载更新" else "重新下载") {
                            vm.updates.download(release)
                        }
                }
            }
        }
        Label("检查更新只访问 GitHub。下载优先使用 gh-proxy.org 加速，失败时自动切换到 GitHub。更新请求不包含日程、健康记录或 AI 密钥。")
    }
}
