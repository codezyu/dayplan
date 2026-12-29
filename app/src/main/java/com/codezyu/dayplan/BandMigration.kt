package com.codezyu.dayplan

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.AtomicFile
import androidx.core.content.FileProvider
import com.codezyu.band.data.BandCore
import com.codezyu.band.data.HealthStore
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import org.json.JSONObject

class BandImportFiles : FileProvider()

internal enum class BandTransfer {
    ABSENT,
    UPDATE,
    READY,
    UNTRUSTED,
    RESUME,
    DONE,
}

/** One explicitly authorized transfer. The two apps do not share a UID or a signing key. */
internal class BandMigration(private val context: Context) {
    private val incoming
        get() = File(context.filesDir, "band-transfer/band.zip")

    private val status
        get() = context.getSharedPreferences("band-handoff", Context.MODE_PRIVATE)

    private val authority
        get() = context.packageName + ".band.import"

    private val source = "com.codezyu.band"

    fun state(): BandTransfer {
        if (status.getBoolean("done", false)) return BandTransfer.DONE
        if (
            incoming.isFile &&
                runCatching { ZipFile(incoming).use { it.getEntry("complete") != null } }
                    .getOrDefault(false)
        )
            return BandTransfer.RESUME
        return sourceState()
    }

    @Suppress("DEPRECATION")
    private fun sourceState(): BandTransfer {
        val pm = context.packageManager
        val info =
            try {
                pm.getPackageInfo(
                    source,
                    if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
                    else PackageManager.GET_SIGNATURES,
                )
            } catch (_: PackageManager.NameNotFoundException) {
                return BandTransfer.ABSENT
            }
        val signers =
            if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners
            else info.signatures
        val signature = signers?.singleOrNull() ?: return BandTransfer.UNTRUSTED
        val hash =
            MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") {
                (it.toInt() and 255).toString(16).padStart(2, '0')
            }
        val development =
            BuildConfig.DEBUG &&
                pm.checkSignatures(context.packageName, source) == PackageManager.SIGNATURE_MATCH
        if (
            hash != "a79566c5dfdc5ec8fc9fddd1a6eeef3c2d0d2333c52adeb074ee3ba2f3381573" &&
                !development
        )
            return BandTransfer.UNTRUSTED
        return if (info.versionCode >= 10013) BandTransfer.READY else BandTransfer.UPDATE
    }

    fun request(): Intent {
        check(sourceState() == BandTransfer.READY)
        incoming.parentFile!!.mkdirs()
        val destination = FileProvider.getUriForFile(context, authority, incoming)
        return Intent()
            .setClassName(source, "$source.transfer.DayplanTransferActivity")
            .setData(destination)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }

    fun releaseFile() {
        val uri = FileProvider.getUriForFile(context, authority, incoming)
        context.revokeUriPermission(uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }

    private fun restoreSettings(group: String, values: JSONObject) {
        val edit = context.getSharedPreferences(group, Context.MODE_PRIVATE).edit()
        for (key in values.keys()) {
            val value = values.getJSONArray(key)
            when (value.getString(0)) {
                "boolean" -> edit.putBoolean(key, value.getBoolean(1))
                "int" -> edit.putInt(key, value.getInt(1))
                "long" -> edit.putLong(key, value.getLong(1))
                "float" -> edit.putFloat(key, value.getDouble(1).toFloat())
                "string" -> edit.putString(key, value.getString(1))
                "set" -> edit.putStringSet(key, value.getJSONArray(1).strings().toSet())
                else -> error("不支持的迁移格式")
            }
        }
        check(edit.commit())
    }

    /** A failed import can resume from the private archive. Install the pairing last. */
    @Synchronized
    fun importInto(health: HealthStore, legacy: BandReader) {
        if (status.getBoolean("done", false)) return
        legacy.adoptCache()
        val snapshot = File.createTempFile("incoming-", ".db", context.noBackupFilesDir)
        try {
            ZipFile(incoming).use { zip ->
                fun input(name: String) = zip.getInputStream(checkNotNull(zip.getEntry(name)))
                check(input("complete").bufferedReader().use { it.readText() } == "band-1")
                val prefs =
                    JSONObject(input("settings.json").bufferedReader().use { it.readText() })
                val groups = listOf("preferences", "history", "face-titles", "forwarding", "device")
                groups.forEach { prefs.getJSONObject(it) }
                val settings = prefs.getJSONObject("device")
                if (settings.has("address"))
                    check(listOf("key", "client", "identity").all { settings.has(it) })
                input("band.db").use { from ->
                    snapshot.outputStream().use { to -> from.copyTo(to) }
                }
                synchronized(BandCore) {
                    val oldSync = health.lastSync
                    val oldCheck = health.lastActivityCheck
                    BandCore.run(health.file, "merge", snapshot.path)
                    for (item in zip.entries().asSequence()) {
                        val path = item.name.split('/')
                        if (path.size != 2 || path[0] !in listOf("face-photos", "face-covers"))
                            continue
                        check(path[1].endsWith(".png") && '\\' !in path[1])
                        val dir = File(context.noBackupFilesDir, path[0]).apply { mkdirs() }
                        val file = AtomicFile(File(dir, path[1]))
                        val out = file.startWrite()
                        try {
                            zip.getInputStream(item).use { it.copyTo(out) }
                            file.finishWrite(out)
                        } catch (e: Exception) {
                            file.failWrite(out)
                            throw e
                        }
                    }
                    for (group in groups) restoreSettings(group, prefs.getJSONObject(group))
                    health.rememberHistory(oldSync, oldCheck, System.currentTimeMillis())
                    check(status.edit().putBoolean("done", true).commit())
                }
            }
            incoming.delete()
            legacy.invalidate()
        } finally {
            snapshot.delete()
        }
    }
}
