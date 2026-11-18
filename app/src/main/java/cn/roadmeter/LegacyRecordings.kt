package cn.roadmeter

import android.app.Application
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal class LegacyRecordingsModel(application:Application):AndroidViewModel(application) {
    private val store=CustomVoiceStore(application)
    private val resolver=application.contentResolver
    private val saved=MutableStateFlow(emptyList<CustomVoiceProfile>())
    val profiles=saved.asStateFlow()
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf("")
        private set

    init { viewModelScope.launch { saved.value=withContext(Dispatchers.IO) {store.list()} } }

    fun export(uri:Uri) = perform {
        val items=store.list()
        check(items.isNotEmpty())
        val output=checkNotNull(resolver.openOutputStream(uri,"wt"))
        exportRecordingArchive(items,store::audioFile,output)
        "已导出 ${items.size} 段录音和原文"
    }

    fun remove(id:String) = perform {
        store.delete(id)
        saved.value=store.list()
        "已删除录音"
    }

    private fun perform(action:()->String) {
        if(busy)return
        busy=true
        message=""
        viewModelScope.launch {
            try { message=withContext(Dispatchers.IO) {action()} }
            catch(e:CancellationException) {throw e}
            catch(_:Exception) {message="操作未完成，请检查文件位置和可用空间后重试。"}
            finally {busy=false}
        }
    }
}

internal fun exportRecordingArchive(items:List<CustomVoiceProfile>,audioFile:(String)->File,output:OutputStream) {
    ZipOutputStream(output.buffered()).use { zip ->
        items.forEachIndexed { index,profile ->
            // Numbered folders preserve duplicate names and titles containing path separators.
            val folder="录音-${index+1}"
            zip.putNextEntry(ZipEntry("$folder/参考录音.wav"))
            audioFile(profile.id).inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
            for ((name,value) in listOf("原文" to profile.transcript,"名称" to profile.name)) {
                zip.putNextEntry(ZipEntry("$folder/$name.txt"))
                zip.write(value.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
    }
}

@Composable internal fun LegacyRecordingsPage(model:LegacyRecordingsModel) {
    val profiles by model.profiles.collectAsState()
    var removeId by rememberSaveable {mutableStateOf<String?>(null)}
    val exporter=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) {uri->
        uri?.let(model::export)
    }
    Panel {
        Section("原录音")
        if(profiles.isEmpty()) Label("原录音已清空。")
        else {
            Label("导出后在电脑上解压，将录音和原文放入语音工作室即可制作语音包。")
            Button(onClick={exporter.launch("踏风-原录音.zip")},enabled=!model.busy,
                modifier=Modifier.fillMaxWidth().heightIn(min=48.dp),shape=RoadShape.control) {
                Text("导出全部录音与原文")
            }
            profiles.forEach {profile->
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text(profile.name,Modifier.weight(1f),color=rc.ink)
                    TextButton(onClick={removeId=profile.id},enabled=!model.busy) {Text("删除")}
                }
            }
        }
        if(model.message.isNotBlank())Label(model.message)
    }
    profiles.firstOrNull {it.id==removeId}?.let {profile->
        AlertDialog(onDismissRequest={removeId=null},title={Text("删除「${profile.name}」？")},
            text={Text("这段原录音和原文将从手机移除。")},
            confirmButton={TextButton(onClick={removeId=null;model.remove(profile.id)}) {Text("删除")}},
            dismissButton={TextButton(onClick={removeId=null}) {Text("保留")}})
    }
}
