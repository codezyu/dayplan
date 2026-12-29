package com.codezyu.band

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import com.codezyu.band.data.*
import java.io.File

internal fun fixtureFile(name:String):ByteArray =
    InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { it.readBytes() }

internal fun fixtureThemes() = parseCatalog(fixtureFile("catalog.json").decodeToString())
    .filter { it.url.contains("/codezyu/dayplan/") }

internal fun testLibrary(context:Context):FaceLibrary {
    val catalog=FaceCatalog(File(context.noBackupFilesDir,"watchfaces")){
        fixtureFile(it.substringAfter("/watchfaces/"))
    }
    fixtureThemes().forEach(catalog::download)
    return FaceLibrary(context,catalog)
}
