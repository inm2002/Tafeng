package cn.roadmeter

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.io.File
import java.io.IOException

private fun BackupSummary.details()="$rides 次骑行 · $routes 条路书 · $segments 个赛段"

/** Keep the transfer alive across rotation. The worker owns only the application context. */
internal object BackupTransfers {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    var busy by mutableStateOf<String?>(null)
        private set
    var preview by mutableStateOf<BackupSummary?>(null)
        private set
    var notice by mutableStateOf<String?>(null)
        private set
    var restored by mutableIntStateOf(0)
        private set
    var repairRequired by mutableStateOf(false)
        private set
    private var checkedStaging=false

    // A live transfer owns its journal through rotation. After process death the
    // launcher and service must both wait until it has been reconciled.
    fun needsRepair(app:Context)=repairRequired ||
        (busy==null && !checkedStaging && LocalBackup.hasStage(app))

    private fun refresh(app:Context) {
        val segments=Engine.get(app).course.segments
        segments.resultsSaved()
        segments.refresh()
        restored++
    }

    suspend fun repair(app:Context) {
        withContext(Dispatchers.IO) { LocalBackup.reconcile(app) }
        if(repairRequired)refresh(app)
        checkedStaging=true
        repairRequired=false
    }

    private fun temporary(app:Context)=File(app.cacheDir,"local-transfer.tmp")

    private fun run(app:Context,label:String,work:suspend (LocalBackup,File)->Unit) {
        if(busy!=null || repairRequired)return
        notice=null
        val engine=Engine.get(app)
        if(engine.live.state!="idle" || engine.preparingRide) {
            notice="请先结束或处理待恢复的骑行。"
            return
        }
        busy=label
        val file=temporary(app)
        scope.launch {
            try {
                work(LocalBackup(app,engine.store),file)
            } catch(e:BackupUnavailable) {
                notice=e.message
            } catch(_:SecurityException) {
                notice="无法访问所选文件，请重新选择。"
            } catch(_:android.database.sqlite.SQLiteFullException) {
                notice="手机空间不足，请腾出空间后重试。"
            } catch(e:CancellationException) {
                throw e
            } catch(_:Exception) {
                notice="未能完成操作。请检查文件是否完整，以及手机和所选位置的剩余空间。"
            } finally {
                repairRequired=LocalBackup.hasPending(app)
                if(preview==null)file.delete()
                busy=null
            }
        }
    }

    fun save(app:Context,uri:Uri)=run(app,"正在创建备份") { backup,file ->
        val summary=withContext(Dispatchers.IO) {
            checkBackup(uri.scheme=="content")
            val info=backup.archive(file)
            val output=app.contentResolver.openOutputStream(uri,"wt") ?: throw IOException()
            output.use { out -> file.inputStream().use { it.copyTo(out,65536) } }
            info
        }
        notice="备份已保存\n"+summary.details()
    }

    fun inspect(app:Context,uri:Uri)=run(app,"正在校验备份") { backup,file ->
        preview=withContext(Dispatchers.IO) {
            backup.requireEmpty()
            checkBackup(uri.scheme=="content")
            val source=app.contentResolver.openInputStream(uri) ?: throw IOException()
            source.use { BackupArchive.receive(it,file) }
        }
    }

    fun restore(app:Context) {
        val expected=preview ?: return
        preview=null
        run(app,"正在恢复骑行数据") { backup,file ->
            withContext(Dispatchers.IO) { backup.restore(file,expected) }
            refresh(app)
            notice="恢复完成\n"+expected.details()
        }
    }

    fun cancel(app:Context) {
        preview=null
        temporary(app).delete()
    }

    fun missingPicker() { notice="无法打开系统文件选择器，请检查手机的文件管理应用。" }
}

/** An interrupted publication is resolved before the regular app can accept new writes. */
@Composable internal fun BackupRepairScreen(activity:MainActivity) {
    val app=activity.applicationContext
    var failed by remember {mutableStateOf(false)}
    LaunchedEffect(failed) {
        if(failed)return@LaunchedEffect
        try {
            BackupTransfers.repair(app)
            activity.recreate()
        } catch(e:CancellationException) {
            throw e
        } catch(_:Exception) {
            failed=true
        }
    }
    val colors=RoadColors(isSystemInDarkTheme())
    CompositionLocalProvider(LocalRoadColors provides colors) {
        Surface(Modifier.fillMaxSize(),color=colors.bg,contentColor=colors.ink) {
            Column(Modifier.safeDrawingPadding().padding(24.dp),
                verticalArrangement=Arrangement.spacedBy(16.dp,Alignment.CenterVertically)) {
                if(failed) {
                    Section("换机恢复尚未完成")
                    Label("请检查手机剩余空间后重试。恢复完成前，暂时无法开始骑行。")
                    Action("重试",{failed=false},Modifier.fillMaxWidth(),primary=true)
                    Action("退出",{activity.finish()},Modifier.fillMaxWidth())
                } else {
                    CircularProgressIndicator(color=colors.green)
                    Section("正在检查上次恢复的数据")
                }
            }
        }
    }
}

@Composable internal fun LocalBackupScreen(back:()->Unit) {
    val app=LocalContext.current.applicationContext
    val model=BackupTransfers
    val save=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {
        if(it!=null)model.save(app,it)
    }
    val restore=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if(it!=null)model.inspect(app,it)
    }
    fun pick(open:()->Unit) {
        if(model.busy!=null || model.preview!=null)return
        try { open() }
        catch(_:ActivityNotFoundException) { model.missingPicker() }
        catch(_:SecurityException) { model.missingPicker() }
    }
    SettingsFrame("备份与恢复",back) {
        Page {
            Panel {
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    RoadSymbol(RoadIcon.History,rc.green)
                    Section("保存骑行数据")
                }
                Label("包括骑行与传感器记录、路书、赛段和成绩，以及骑手资料、车辆参数、码表布局和常用设置。")
                Label("备份含精确轨迹和身体数据，文件未加密。请存到自己的私密位置。",color=rc.warning)
                Action("创建备份",{ pick {
                    save.launch("踏风-"+dateText(System.currentTimeMillis(),"yyyyMMdd-HHmmss")+".tfbackup")
                } },Modifier.fillMaxWidth(),primary=true)
            }
            Panel {
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    RoadSymbol(RoadIcon.Swap,rc.green)
                    Section("换机恢复")
                }
                Label("在没有骑行记录、路书和赛段的新设备上，选择自己保存的 .tfbackup 文件。确认前可先核对数量。")
                Action("选择备份文件",{pick {restore.launch(arrayOf("*/*"))}},Modifier.fillMaxWidth())
            }
            model.notice?.let { Text(it,color=rc.ink) }
            Label("离线地图和语音包需重新下载或导入。蓝牙配对、权限、密钥和诊断日志留在原机。")
        }
    }
    model.busy?.let { label ->
        AlertDialog(onDismissRequest={},confirmButton={},containerColor=rc.bg,
            text={Row(horizontalArrangement=Arrangement.spacedBy(16.dp),verticalAlignment=Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(24.dp),color=rc.green)
                Text(label,color=rc.ink)
            }})
    }
    model.preview?.let { info ->
        RoadConfirmation("恢复这份备份？",
            dateText(info.createdMs,"yyyy年M月d日 HH:mm")+"\n"+info.details()+
                "\n\n将使用备份中的骑手资料、码表布局和常用设置替换本机对应设置。只恢复自己创建的文件。",
            "确认恢复",onDismiss={model.cancel(app)},onConfirm={model.restore(app)})
    }
}
