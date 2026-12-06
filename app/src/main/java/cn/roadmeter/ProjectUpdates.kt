package cn.roadmeter

import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal object ProjectUpdates {
    const val repository = "https://github.com/inm2002/Tafeng"
    const val releases = "$repository/releases"
    private const val latest = "https://api.github.com/repos/inm2002/Tafeng/releases/latest"
    private val versionPattern = Regex("""[vV]?(\d+)\.(\d+)\.(\d+)(?:-([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?(?:\+[0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*)?""")

    data class Asset(val url:String,val size:Long,val sha256:String?)
    data class Release(val tag:String,val notes:String,val apk:Asset?=null)

    data class PackageIdentity(val name:String,val version:String,val code:Long,val signers:Set<String>)
    fun verifyIdentity(installed:PackageIdentity, candidate:PackageIdentity, tag:String) {
        if(installed.name!=candidate.name || installed.signers.isEmpty() || candidate.signers!=installed.signers)
            throw IOException("安装包与当前应用的包名或签名不匹配。")
        if(candidate.code<=installed.code || candidate.version!=tag.trimStart('v','V') ||
            compare(installed.version,tag)!=Status.AVAILABLE)
            throw IOException("安装包版本与发布信息不匹配。")
    }

    private const val day=86_400_000L
    fun shouldCheck(now:Long, last:Long, succeeded:Boolean, manual:Boolean) =
        manual || last<=0 || now<last || now-last >= if(succeeded) day else day/24
    fun shouldNotify(tag:String,laterTag:String?,until:Long,now:Long) =
        tag!=laterTag || until-now !in 1..7*day
    fun remindAfter(now:Long)=now+7*day

    fun verifyBytes(file:File,asset:Asset) {
        if(!file.isFile || file.length()!=asset.size)throw IOException("下载不完整，请重新下载。")
        val expected=asset.sha256 ?: return
        val hash=MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer=ByteArray(65536)
            while(true) { val n=input.read(buffer); if(n<0)break; hash.update(buffer,0,n) }
        }
        if(hash.digest().joinToString("") { "%02x".format(it) }!=expected)
            throw IOException("安装包校验失败，请重新下载。")
    }

    /** Publish only a complete verified candidate; an interrupted retry cannot replace the previous APK. */
    suspend fun receiveApk(dir:File, asset:Asset, input:InputStream, verify:(File)->Unit, progress:suspend (Int)->Unit):File {
        if(!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory)throw IOException("无法创建更新目录，请检查可用空间。")
        val pending=File.createTempFile("update-",".apk",dir)
        try {
            var bytes=0L
            var previous=-1
            pending.outputStream().use { out ->
                val buffer=ByteArray(65_536)
                while(true){
                    currentCoroutineContext().ensureActive()
                    val n=input.read(buffer)
                    if(n<0)break
                    bytes+=n
                    if(bytes>asset.size)throw IOException("安装包大小与发布信息不符。")
                    out.write(buffer,0,n)
                    val percent=(bytes*100/asset.size).toInt()
                    if(percent!=previous){progress(percent);previous=percent}
                }
                if(bytes!=asset.size)throw IOException("下载不完整，请重新下载。")
                out.fd.sync()
            }
            currentCoroutineContext().ensureActive()
            verify(pending)
            currentCoroutineContext().ensureActive()
            val verified=File(dir,"Tafeng.apk")
            Files.move(pending.toPath(),verified.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            return verified
        }finally{pending.delete()}
    }

    internal fun apkAsset(tag:String,name:String,url:String,size:Long,digest:String?):Asset? {
        if(compare(tag,tag)!=Status.CURRENT || !name.endsWith(".apk",ignoreCase=true)) return null
        val uri=runCatching { java.net.URI(url) }.getOrNull() ?: return null
        if(uri.scheme!="https" || uri.rawAuthority!="github.com" || uri.query!=null || uri.fragment!=null ||
            '/' in name || '\\' in name || uri.path!="/inm2002/Tafeng/releases/download/$tag/$name" ||
            size !in 1L..(300L*1024*1024)) return null
        val hash=digest?.takeIf { it.isNotBlank() }?.let {
            if(!it.matches(Regex("sha256:[0-9a-fA-F]{64}")))return null
            it.substringAfter(":").lowercase()
        }
        return Asset(url,size,hash)
    }
    enum class Status { AVAILABLE, CURRENT, AHEAD }

    // The remote channel only publishes stable releases. Any prerelease of the same core is older.
    fun compare(installed: String, published: String): Status? {
        val local = versionPattern.matchEntire(installed) ?: return null
        val remote = versionPattern.matchEntire(published) ?: return null
        if (remote.groupValues[4].isNotEmpty()) return null
        for (i in 1..3) {
            val a = local.groupValues[i].toLongOrNull() ?: return null
            val b = remote.groupValues[i].toLongOrNull() ?: return null
            if (a < b) return Status.AVAILABLE
            if (a > b) return Status.AHEAD
        }
        return if (local.groupValues[4].isEmpty()) Status.CURRENT else Status.AVAILABLE
    }

    fun check(): Release {
        val request = URL(latest).openConnection() as HttpURLConnection
        try {
            request.connectTimeout = 7000
            request.readTimeout = 8000
            request.setRequestProperty("Accept", "application/vnd.github+json")
            request.setRequestProperty("User-Agent", "Tafeng-Android")
            when (request.responseCode) {
                200 -> Unit
                403, 429 -> throw IOException("GitHub 暂时限制了查询次数，请稍后再试。")
                else -> throw IOException("未能读取 GitHub 发布信息，请稍后重试。")
            }
            val body = request.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val result = StringBuilder()
                val chunk = CharArray(4096)
                while (true) {
                    val n = reader.read(chunk)
                    if (n < 0) break
                    if (result.length + n > 512 * 1024) throw IOException("发布信息过长，请打开版本发布页查看。")
                    result.append(chunk, 0, n)
                }
                result.toString()
            }
            val release = JSONObject(body)
            val tag = release.getString("tag_name")
            if (release.getBoolean("draft") || release.getBoolean("prerelease") || compare(tag, tag) != Status.CURRENT)
                throw IOException("暂时无法识别最新正式版，请查看版本发布页。")
            val files=release.optJSONArray("assets")
            val apks=buildList {
                for(i in 0 until (files?.length() ?: 0)) {
                    val item=files?.optJSONObject(i) ?: continue
                    val name=item.optString("name")
                    if(name.contains("debug",true) || name.contains("showcase",true)) continue
                    val asset=apkAsset(tag,name,item.optString("browser_download_url"),item.optLong("size"),
                        if(item.isNull("digest")) null else item.optString("digest"))
                    if(asset!=null)add(name to asset)
                }
            }
            val asset=(apks.singleOrNull() ?: apks.singleOrNull { it.first.contains("universal",true) })?.second
            return Release(tag, if (release.isNull("body")) "" else release.optString("body").trim(),asset)
        } catch (e: JSONException) {
            throw IOException("无法读取版本信息，请打开版本发布页查看。", e)
        } finally {
            request.disconnect()
        }
    }
}
