// SPDX-License-Identifier: AGPL-3.0-or-later
package com.codezyu.band.data

import android.net.Uri
import com.codezyu.band.ble.BandError
import com.codezyu.band.ble.FacePackage
import com.codezyu.band.ble.readFacePackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.net.ssl.HttpsURLConnection

private const val ROOT="https://raw.githubusercontent.com/codezyu/dayplan/main/watchfaces"
private const val INDEX_API="https://api.github.com/repos/codezyu/dayplan/contents/watchfaces/catalog.json"
private val keyPattern=Regex("[A-Za-z0-9_-]+")
private val digestPattern=Regex("[a-f0-9]{64}")

internal fun ByteArray.faceDigest()=MessageDigest.getInstance("SHA-256").digest(this)
    .joinToString("") { "%02x".format(it) }

/** The catalogue describes each face, including optional phone-only preview resources. */
internal class FaceTheme(private val item:JSONObject) {
    val metadata=item.toString()
    val id=item.getString("id").also { require(it.matches(keyPattern)) }
    val title=item.getString("title")
    val version=item.getString("version")
    val digest=item.getString("sha256").also { require(it.matches(digestPattern)) }
    val bytes=item.getLong("bytes")
    val cover=item.optString("cover").takeIf { it.matches(digestPattern) }
    val base get()="Band-$id"
    val url=item.optString("url").ifBlank { "$ROOT/$base.hwt" }
    val uri:Uri get()=Uri.parse("face:$id")
    val editable=item.optString("feature")=="photo"
    val fixedEdition=id=="Frost500" || digest=="bc2ee57b7b24ef5d75f7ba2140358279df2198f8f5a591d67ff665c3720add59"
    val supportsGoal=item.optString("feature")=="goal" || digest=="7a901e734200da03e8d8f02214881a59407c2dee4b4013e1cb26ca6979b63fad"
    val about=when {
        fixedEdition -> "旧版固定目标。下载「雪雾工厂」后可以跟随日序目标。"
        supportsGoal -> "桥灯、厂房、塔窗逐级点亮，达标亮塔顶。"
        else -> item.optString("about")
    }
    private fun labels(key:String)=item.optJSONArray(key)?.let { list-> List(list.length()){list.getString(it)} }.orEmpty()
    val stages=labels("stages")
    val hints=labels("hints")
    val initialStage=item.optInt("initial",0)
    val extras=item.optJSONObject("extras")?.let { map->
        map.keys().asSequence().associateWith { key->map.getString(key) }
    }.orEmpty()
    fun differsFrom(other:FaceTheme)=digest!=other.digest || extras!=other.extras || version!=other.version
}

internal fun parseCatalog(text:String):List<FaceTheme> {
    val array=JSONArray(text)
    return List(array.length()){FaceTheme(array.getJSONObject(it))}.filterNot { it.fixedEdition }.also { faces->
        require(faces.isNotEmpty() && faces.map { it.id }.distinct().size==faces.size)
    }
}

internal fun directFaceUrl(input:String):String {
    val url=runCatching { URL(input.trim()) }.getOrNull()
    if(url==null || url.protocol!="https" || url.host.isBlank())
        throw BandError("请粘贴以 https:// 开头的 .hwt 下载链接")
    if(url.host.equals("github.com",true)){
        val file=Regex("/([^/]+)/([^/]+)/(?:blob|raw)/(.+)").matchEntire(url.path)
        if(file!=null) return "https://raw.githubusercontent.com/"+file.groupValues.drop(1).joinToString("/")
    }
    return url.toExternalForm()
}

private fun fetchFace(url:String):ByteArray {
    val http=URL(url).openConnection() as HttpsURLConnection
    try {
        http.connectTimeout=8_000
        http.readTimeout=15_000
        http.useCaches=false
        http.setRequestProperty("User-Agent","Dayplan-Android")
        if(url==INDEX_API) http.setRequestProperty("Accept","application/vnd.github.raw+json")
        if(http.responseCode!=200) throw IOException("HTTP "+http.responseCode)
        return http.inputStream.use { it.readBytes() }
    } finally { http.disconnect() }
}

/** One atomic local file per download. Offline installs never consult the network or a newer index. */
internal class FaceCatalog(private val dir:File,private val fetch:(String)->ByteArray=::fetchFace) {
    private val index=File(dir,"catalog.json")
    private fun file(id:String):File {
        require(id.matches(keyPattern))
        return File(dir,"$id.face")
    }
    private fun File.replace(write:(File)->Unit){
        dir.mkdirs()
        val temp=File.createTempFile("face-",".part",dir)
        try {
            write(temp)
            Files.move(temp.toPath(),toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        } finally { temp.delete() }
    }
    fun cached()=runCatching { parseCatalog(index.readText()) }.getOrDefault(emptyList())
    fun refresh():List<FaceTheme> {
        // Read the catalogue (including checksums) directly from GitHub.
        val raw=try { fetch("$ROOT/catalog.json") } catch(_:IOException){ fetch(INDEX_API) }
        val latest=parseCatalog(raw.decodeToString())
        index.replace { it.writeBytes(raw) }
        return latest
    }
    private fun verified(url:String,digest:String):ByteArray {
        fun load(address:String)=fetch(address).also {
            if(it.faceDigest()!=digest) throw BandError("下载的文件与目录不一致，请检查更新后再试。")
        }
        // Only listed public GitHub files may use the accelerator. User URLs go directly to their host.
        if(url.startsWith("$ROOT/") || url.startsWith("https://github.com/")){
            try { return load("https://gh-proxy.org/$url") } catch(_:IOException) { /* retry at source */ }
        }
        return load(url)
    }
    fun thumbnail(face:FaceTheme):ByteArray? {
        val digest=face.cover ?: return null
        val cached=File(dir,face.id+".jpg")
        if(cached.isFile) cached.readBytes().let { if(it.faceDigest()==digest) return it }
        return verified("$ROOT/covers/"+face.id+".jpg",digest).also { bytes->cached.replace { it.writeBytes(bytes) } }
    }
    fun local():List<FaceTheme> = dir.listFiles().orEmpty().filter { it.extension=="face" }
        .sortedByDescending { it.lastModified() }.mapNotNull { file->
            runCatching { ZipFile(file).use { FaceTheme(JSONObject(it.bytes("face.json").decodeToString())) } }.getOrNull()
        }
    private fun ZipFile.bytes(name:String)=getInputStream(getEntry(name)).use { it.readBytes() }
    fun extra(face:FaceTheme,name:String)=ZipFile(file(face.id)).use { it.bytes(name) }
    fun read(id:String):Pair<FaceTheme,FacePackage> {
        val source=file(id)
        if(!source.isFile) throw BandError("请先在「在线表盘」下载，再点安装。")
        return ZipFile(source).use { zip->
            val face=FaceTheme(JSONObject(zip.bytes("face.json").decodeToString()))
            face to readFacePackage(zip.getInputStream(zip.getEntry("face.hwt")))
        }
    }
    private fun inspect(bytes:ByteArray):FaceCover {
        val pack=readFacePackage(bytes.inputStream())
        val cover=pack.preview("本地表盘")
        if(cover.screen!="HWHD07") throw BandError("请选择适配华为手环 8 的 HWHD07 表盘。")
        return cover
    }
    private fun save(face:FaceTheme,data:ByteArray) {
        file(face.id).replace { temp->
            ZipOutputStream(temp.outputStream().buffered()).use { zip->
                zip.setLevel(0)
                fun put(name:String,bytes:ByteArray){
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(bytes)
                    zip.closeEntry()
                }
                put("face.json",face.metadata.encodeToByteArray())
                put("face.hwt",data)
                for((name,hash) in face.extras) put(name,verified("$ROOT/"+face.base+"-"+name,hash))
            }
        }
    }
    fun download(face:FaceTheme) {
        val data=verified(face.url,face.digest)
        inspect(data)
        save(face,data)
    }
    fun importLink(input:String):FaceTheme {
        val url=directFaceUrl(input)
        val data=fetch(url)
        val cover=inspect(data)
        val hash=data.faceDigest()
        val face=FaceTheme(JSONObject().put("id","link-"+hash).put("title",cover.title)
            .put("version",cover.version.orEmpty()).put("sha256",hash).put("bytes",data.size))
        save(face,data)
        return face
    }
}
