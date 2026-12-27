package com.codezyu.dayplan

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import kotlinx.coroutines.launch

/** Band sends only an invalidation. Health data travels under the existing read grant. */
class BandChangeProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        if (callingPackage != "com.codezyu.band") throw SecurityException("仅接受 Band 的同步通知")
        val app = requireNotNull(context).applicationContext as DayApp
        val identity = Binder.clearCallingIdentity()
        try {
            // Commit the batch before releasing the caller. No service or periodic poll.
            val ok =
                when (method) {
                    "revoked" -> {
                        app.band.revoke()
                        true
                    }
                    "changed",
                    "replaced" -> {
                        if (!app.store.bandTimelineGranted) return Bundle.EMPTY
                        app.band.sync(full = method == "replaced")
                    }
                    else -> return Bundle.EMPTY
                }
            app.scope.launch { app.engine.refresh() }
            return Bundle().apply { putBoolean("ok", ok) }
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    override fun getType(uri: Uri): String? = null

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor = throw UnsupportedOperationException()

    override fun insert(uri: Uri, values: ContentValues?): Uri =
        throw UnsupportedOperationException()

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = throw UnsupportedOperationException()
}
