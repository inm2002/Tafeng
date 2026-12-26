package cn.roadmeter

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal val LocalProjectUpdate=staticCompositionLocalOf<ProjectUpdateModel> { error("Missing update model") }

@Suppress("DEPRECATION")
private fun PackageInfo.signers():Set<String> {
    val certificates=if(Build.VERSION.SDK_INT>=28) signingInfo?.apkContentsSigners else signatures
    return certificates.orEmpty().map { it.toCharsString() }.toSet()
}
@Suppress("DEPRECATION")
internal fun verifyUpdate(context:Context,file:File,release:ProjectUpdates.Release) {
    val asset=requireNotNull(release.apk)
    ProjectUpdates.verifyBytes(file,asset)
    val flags=if(Build.VERSION.SDK_INT>=28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
    val pm=context.packageManager
    val local=pm.getPackageInfo(context.packageName,flags)
    val apk=pm.getPackageArchiveInfo(file.absolutePath,flags) ?: throw IOException("无法读取安装包。")
    fun PackageInfo.identity()=ProjectUpdates.PackageIdentity(packageName,versionName.orEmpty(),
        if(Build.VERSION.SDK_INT>=28)longVersionCode else versionCode.toLong(),signers())
    ProjectUpdates.verifyIdentity(local.identity(),apk.identity(),release.tag)
}

internal class ProjectUpdateModel(application:Application):AndroidViewModel(application) {
    private val app=application
    val preview=app.packageName=="cn.roadmeter.preview"
    private val prefs=app.getSharedPreferences("app_updates",Context.MODE_PRIVATE)
    val installed=app.packageManager.getPackageInfo(app.packageName,0).versionName.orEmpty()
    var checking by mutableStateOf(false); private set
    var visible by mutableStateOf(false); private set
    var release by mutableStateOf<ProjectUpdates.Release?>(null); private set
    var error by mutableStateOf<String?>(null); private set
    var progress by mutableIntStateOf(-1); private set
    var file by mutableStateOf<File?>(null); private set
    private var manualCheck=false
    private var transfer:Job?=null
    private var downloadAttempt=0L
    var verifying by mutableStateOf(false);private set
    val available get()=release?.let { ProjectUpdates.compare(installed,it.tag)==ProjectUpdates.Status.AVAILABLE }==true

    fun check(manual:Boolean) {
        if (preview && !manual) return
        if(checking) { manualCheck=manualCheck || manual;return }
        if(transfer?.isActive==true) { if(manual)visible=true;return }
        val now=System.currentTimeMillis()
        if(!ProjectUpdates.shouldCheck(now,prefs.getLong("checked",0),prefs.getBoolean("checkedOk",true),manual))return
        prefs.edit().putLong("checked",now).putBoolean("checkedOk",false).apply()
        checking=true;manualCheck=manual;error=null
        viewModelScope.launch {
            try {
                val result=withContext(Dispatchers.IO){ProjectUpdates.check()}
                if(result!=release)file=null
                release=result
                prefs.edit().putBoolean("checkedOk",true).apply()
                visible=manualCheck || (available && ProjectUpdates.shouldNotify(result.tag,prefs.getString("laterTag",""),prefs.getLong("laterUntil",0),now))
            } catch(e:CancellationException){throw e}
            catch(e:Exception){
                if (file?.isFile==true && available) {
                    error="暂时无法检查最新版本，已下载的安装包可继续安装。"
                } else {
                    release=null
                    file=null
                    error=message(e,"暂时连不上 GitHub，请检查网络后重试。")
                }
                visible=manualCheck
            }
            finally {checking=false}
        }
    }
    fun dismiss() {
        if(progress>=0) {cancelDownload();visible=false;return}
        release?.takeIf {available}?.let {
            prefs.edit().putString("laterTag",it.tag).putLong("laterUntil",ProjectUpdates.remindAfter(System.currentTimeMillis())).apply()
        }
        visible=false
    }
    private fun message(e:Exception,fallback:String)=e.localizedMessage?.takeIf { s->s.any { it in '一'..'龥' } } ?: fallback
    fun cancelDownload() {
        downloadAttempt++;transfer?.cancel();transfer=null;progress=-1
        error="下载已取消。"
    }

    fun download() {
        val target=release ?: return
        val asset=target.apk ?: return
        if(transfer?.isActive==true)return
        val attempt=++downloadAttempt
        error=null;progress=0;file=null
        transfer=viewModelScope.launch {
            try {
                file=withContext(Dispatchers.IO) {
                    val dir=File(app.cacheDir,"verified-update").apply { mkdirs() }
                    val verified=File(dir,"Tafeng.apk")
                    if(verified.isFile) try {
                        verifyUpdate(app,verified,target)
                        return@withContext verified
                    } catch(_:IOException) { /* The previous release stays intact until the replacement is verified. */ }
                    val request=URL(asset.url).openConnection() as HttpURLConnection
                    coroutineScope {
                        val closer=launch(start=CoroutineStart.UNDISPATCHED) {
                            try { awaitCancellation() } finally { request.disconnect() }
                        }
                        try {
                            request.connectTimeout=12000;request.readTimeout=15000
                            if(request.responseCode!=200 || request.url.protocol!="https")throw IOException("安装包下载失败，请重试。")
                            request.inputStream.buffered().use { input ->
                                ProjectUpdates.receiveApk(dir,asset,input,{verifyUpdate(app,it,target)}) { percent ->
                                    withContext(Dispatchers.Main) {if(downloadAttempt==attempt)progress=percent}
                                }
                            }
                        } finally {closer.cancel()}
                    }
                }
            } catch(e:CancellationException){throw e}
            catch(e:Exception){if(downloadAttempt==attempt)error=message(e,"下载未完成，请检查网络和存储空间后重试。")}
            finally {if(downloadAttempt==attempt)progress=-1}
        }
    }

    fun install(context:Context) {
        val apk=file ?: return
        val selected=release ?: return
        if(verifying)return
        verifying=true
        viewModelScope.launch {
        try {
            try { withContext(Dispatchers.IO){verifyUpdate(app,apk,selected)} }
            catch(e:IOException){file=null;error=message(e,"安装包已失效，请重新下载。");return@launch}
            if(file!=apk || release!=selected || !visible)return@launch
            if(!context.packageManager.canRequestPackageInstalls()) {
                context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+context.packageName)))
                error="允许踏风安装更新后，返回此页点「安装」。"
                return@launch
            }
            val uri=FileProvider.getUriForFile(context,context.packageName+".coursefiles",apk)
            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            error=null
        } catch(e:CancellationException){throw e}
        catch(_:Exception){error="此设备无法打开系统安装程序。"}
        finally{verifying=false}
        }
    }
}

@Composable internal fun ProjectUpdateDialog(model:ProjectUpdateModel) {
    if(!model.visible)return
    val context=LocalContext.current
    val notesHeight = minOf(480.dp, LocalConfiguration.current.screenHeightDp.dp * 0.54f)
    val release=model.release
    val title=when {
        model.progress==100 -> "正在校验安装包"
        model.progress>=0 -> "正在下载更新"
        model.file!=null -> "更新已就绪"
        model.preview && release!=null -> "正式版信息"
        model.available -> "发现新版本"
        release==null -> "未能检查更新"
        ProjectUpdates.compare(model.installed,release.tag)==ProjectUpdates.Status.AHEAD -> "当前版本较新"
        ProjectUpdates.compare(model.installed,release.tag)==ProjectUpdates.Status.CURRENT -> "已是最新正式版"
        else -> "无法比较当前版本"
    }
    AlertDialog(onDismissRequest=model::dismiss,title={Text(title)},text={
        Column(Modifier.heightIn(max=notesHeight).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text("当前版本 "+model.installed)
            if(release!=null) {
                Text("最新正式版 "+release.tag)
                if(model.preview)Text("正式版需单独安装，骑行记录与内测版分开保存。")
                if(release.notes.isNotBlank()) {
                    HorizontalDivider(color=rc.line)
                    ReleaseNotes(release.notes, release.tag)
                }
            }
            if(model.progress>=0)Text("已下载 "+model.progress+"%")
            model.error?.let { Text(it) }
        }
    },confirmButton={
        when {
            model.progress>=0 -> Unit
            model.file!=null -> TextButton(onClick={model.install(context)},enabled=!model.verifying) {Text(if(model.verifying)"正在校验" else "安装")}
            release==null -> TextButton(onClick={model.check(true)},enabled=!model.checking) {Text("重试")}
            !model.preview && model.available && release.apk!=null -> TextButton(onClick=model::download){Text(if(model.error==null)"下载更新" else "重新下载")}
            model.preview || model.available -> TextButton(onClick={
                try {context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(ProjectUpdates.releases+"/tag/"+Uri.encode(release.tag))))}
                catch(_:android.content.ActivityNotFoundException){android.widget.Toast.makeText(context,"没有可用的浏览器",android.widget.Toast.LENGTH_SHORT).show()}
            }){Text("查看发布页")}
            else -> TextButton(onClick=model::dismiss){Text("完成")}
        }
    },dismissButton={
        if(model.preview || model.available || release==null)TextButton(onClick={if(model.progress>=0) model.cancelDownload() else model.dismiss()}){Text(if(model.progress>=0)"取消下载" else if(!model.preview && model.available)"稍后提醒" else "关闭")}
    })
}
