package cn.roadmeter

import android.app.Application
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal data class VoicePackLibraryState(val packs:List<VoicePackInfo> = emptyList(),val busy:Boolean=false,
    val progress:VoicePackImportProgress?=null,val preview:VoicePackInfo?=null,val newlyImported:Boolean=false,
    val message:String="",val error:String?=null)

/** Import survives rotation; only application context and the temporary SAF grant are held. */
internal class VoicePackLibraryViewModel(application:Application):AndroidViewModel(application) {
    private val store=VoicePackStore(application)
    private val prefs=application.getSharedPreferences("settings",Application.MODE_PRIVATE)
    private val mutable=MutableStateFlow(VoicePackLibraryState())
    private var listing:kotlinx.coroutines.Job?=null
    val state=mutable.asStateFlow()
    init {reload()}
    fun reload() {
        if(mutable.value.busy)return
        mutable.value=mutable.value.copy(busy=true,error=null,message="")
        listing=viewModelScope.launch {
            try {
                val items=store.list()
                mutable.value=mutable.value.copy(packs=items,error=null)
            } catch(e:CancellationException) {throw e}
            catch(_:Exception) {
                mutable.value=mutable.value.copy(error="暂时无法读取语音包")
            } finally {mutable.value=mutable.value.copy(busy=false)}
        }
    }
    fun importPack(uri:Uri,expectedId:String?=null) {
        viewModelScope.launch {
            // A restored document picker can return before the library has been read.
            listing?.join()
            if(mutable.value.busy)return@launch
            mutable.value=mutable.value.copy(busy=true,progress=null,error=null,message="正在读取语音包")
            try {
                val imported=store.importPack(uri,expectedId,onProgress={progress ->
                    mutable.value=mutable.value.copy(progress=progress)
                })
                val items=store.list()
                mutable.value=mutable.value.copy(packs=items,preview=imported,newlyImported=true,busy=false,progress=null,message="",error=null)
            } catch(e:CancellationException) {throw e}
            catch(e:Exception) {
                mutable.value=if(e is VoicePackException && e.reason=="pack_duplicate")
                    mutable.value.copy(busy=false,progress=null,message="这个版本已在声音库中",error=null)
                else mutable.value.copy(busy=false,progress=null,message="",error=e.message ?: "导入失败，请检查语音包文件")
            }
        }
    }
    fun showDetails(pack:VoicePackInfo) {
        if(!mutable.value.busy)mutable.value=mutable.value.copy(preview=pack,newlyImported=false,error=null,message="")
    }
    fun dismissPreview() {
        val candidate=mutable.value.preview?.takeIf {it.updateFor!=null}
        if(candidate!=null)viewModelScope.launch {store.discardUpdate(candidate.id)}
        mutable.value=mutable.value.copy(preview=null,
            message=when {candidate!=null -> "已保留原来的声音";mutable.value.newlyImported -> "语音包已保存在声音库，可随时启用";else -> ""},newlyImported=false)
    }
    override fun onCleared() {
        mutable.value.preview?.takeIf {it.updateFor!=null}?.let {preview ->
            CoroutineScope(Dispatchers.IO).launch {store.discardUpdate(preview.id)}
        }
        super.onCleared()
    }
    fun update(id:String) = operation {
        store.acceptUpdate(id)
        mutable.value=mutable.value.copy(packs=store.list(),preview=null,newlyImported=false,message="语音包已更新",error=null)
    }
    fun select(id:String) {
        if(mutable.value.busy)return
        val request=RideVoiceSelection.begin()
        viewModelScope.launch {
            try {
                if(store.select(id,request) && RideVoiceSelection.current(request)) {
                    mutable.value=mutable.value.copy(preview=null,newlyImported=false,message="",error=null)
                }
            } catch(e:CancellationException) {throw e}
            catch(e:Exception) {
                if(RideVoiceSelection.current(request))mutable.value=mutable.value.copy(error=e.message ?: "这个语音包暂时无法使用")
            }
        }
    }
    fun rename(id:String,name:String) = operation {
        store.rename(id,name)
        mutable.value=mutable.value.copy(packs=store.list(),message="名称已更新",error=null)
    }
    fun delete(id:String) = operation {
        val active=prefs.getString("voiceBackend","system")=="pack" && prefs.getString("voicePackId",null)==id
        store.delete(id)
        mutable.value=mutable.value.copy(packs=store.list(),message=if(active) "语音包已删除，已改用系统声音" else "语音包已删除",error=null)
    }
    private fun operation(block:suspend ()->Unit) {
        if(mutable.value.busy)return
        mutable.value=mutable.value.copy(busy=true,error=null)
        viewModelScope.launch {
            try {block()}
            catch(e:CancellationException) {throw e}
            catch(e:Exception) {mutable.value=mutable.value.copy(error=e.message ?: "操作失败，请重试")}
            finally {mutable.value=mutable.value.copy(busy=false)}
        }
    }
}

@Composable internal fun VoicePackLibrary(model:VoicePackLibraryViewModel,state:VoicePackLibraryState,selectedId:String?,
    onBeforeAction:()->Unit,onPreview:(String)->Unit,previewId:String?,previewFeedback:String,preparing:Boolean) {
    var updateTarget by rememberSaveable { mutableStateOf<String?>(null) }
    val updateFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target = updateTarget
        updateTarget = null
        if (uri != null && target != null) model.importPack(uri, target)
    }
    var renameId by rememberSaveable {mutableStateOf<String?>(null)}
    var deleteId by rememberSaveable {mutableStateOf<String?>(null)}
    var lastPreviewId by remember {mutableStateOf<String?>(null)}
    var language by rememberSaveable {mutableStateOf<String?>(null)}
    var languageMenu by remember {mutableStateOf(false)}
    val languages=remember(state.packs) {state.packs.map {it.locale}.distinct().sorted()}
    val feedbackModifier=Modifier.semantics {liveRegion=LiveRegionMode.Polite}
    fun preview(id:String) {
        lastPreviewId=id
        onPreview(id)
    }
    LaunchedEffect(languages) {if(language !in languages)language=null}
    LaunchedEffect(state.newlyImported,state.preview?.id) {
        if(state.newlyImported && language!=null && language!=state.preview?.locale) {
            language=null
        }
    }
    if(languages.size>1) Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Label("筛选语音包",Modifier.weight(1f))
        Box {
            TextButton(onClick={languageMenu=true},shape=RoadShape.control) {
                Text(language?.let(::voicePackLanguageName) ?: "全部语言")
                Spacer(Modifier.width(6.dp));RoadSymbol(RoadIcon.ChevronDown,rc.green,Modifier.size(16.dp))
            }
            DropdownMenu(expanded=languageMenu,onDismissRequest={languageMenu=false}) {
                DropdownMenuItem(text={Text("全部语言")},onClick={if(language!=null)onBeforeAction();language=null;languageMenu=false})
                languages.forEach {locale -> DropdownMenuItem(text={Text(voicePackLanguageName(locale))},
                    onClick={if(language!=locale) onBeforeAction();language=locale;languageMenu=false})}
            }
        }
    }
    state.packs.filter {language==null || it.locale==language}.forEach {pack ->
        key(pack.id) {
            val active=selectedId==pack.id
            val playing=previewId==pack.id
            val locale=voicePackLanguageName(pack.locale,includeRegion=false)
            VoiceLibraryRow(title=pack.name,subtitle="$locale · ${voicePackSize(pack.audioBytes)}",selected=active,
                enabled=!state.busy,previewing=playing,onSelect={onBeforeAction();model.select(pack.id)},
                onPreview={preview(pack.id)},preparing=preparing) {
                LibraryItemMenu("${pack.name}的更多选项",enabled=!state.busy) { dismiss ->
                    DropdownMenuItem(text={Text("从文件更新")},onClick={
                        dismiss();onBeforeAction();updateTarget=pack.id;updateFile.launch(arrayOf("*/*"))
                    })
                    DropdownMenuItem(text={Text("重命名")},onClick={dismiss();onBeforeAction();renameId=pack.id})
                    DropdownMenuItem(text={Text("语音包详情")},onClick={dismiss();onBeforeAction();model.showDetails(pack)})
                    HorizontalDivider(color=rc.line)
                    DropdownMenuItem(text={Text("删除语音包",color=MaterialTheme.colorScheme.error)},onClick={dismiss();onBeforeAction();deleteId=pack.id})
                }
            }
            if(state.preview==null && lastPreviewId==pack.id && previewFeedback.isNotBlank())
                Label(previewFeedback,feedbackModifier,color=rc.warning)
        }
    }
    if(state.busy) {
        val progress=state.progress
        val fraction=progress?.let {p ->p.totalBytes?.takeIf {it>0}?.let {(p.bytesRead.toFloat()/it).coerceIn(0f,1f)}}
        if(fraction!=null) LinearProgressIndicator(progress={fraction},modifier=Modifier.fillMaxWidth())
        else LinearProgressIndicator(Modifier.fillMaxWidth())
        Label(when(progress?.phase) {
            VoicePackImportPhase.Reading -> "正在读取语音包"
            VoicePackImportPhase.Validating -> "正在检查声音文件"
            VoicePackImportPhase.Installing -> "正在保存语音包"
            else -> "正在处理"
        })
    }
    if(state.preview==null) state.error?.let {
        Label(it,feedbackModifier,color=rc.warning)
        if(!state.busy && state.packs.isEmpty()) TextButton(onClick=model::reload) {Text("重新读取声音库")}
    }
    if(state.message.isNotBlank() && !state.busy)Label(state.message,feedbackModifier)
    state.preview?.let {pack ->
        val previewPlaying=previewId==pack.id
        val updating=pack.updateFor!=null
        AlertDialog(onDismissRequest={if(!state.busy) {onBeforeAction();model.dismissPreview()}},shape=RoadShape.sheet,
            title={Text(when {pack.updateFor!=null -> "更新语音包？";state.newlyImported -> "语音包已导入";else -> "语音包详情"})},text={
                Column(Modifier.fillMaxWidth().heightIn(max=LocalConfiguration.current.screenHeightDp.dp*.6f)
                    .verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    Text(pack.name,color=rc.ink,fontSize=21.sp,fontWeight=FontWeight.SemiBold)
                    if(updating) {
                        val previous=state.packs.firstOrNull {it.id==pack.updateFor}
                        Label("当前 v${previous?.revision?.coerceAtLeast(1) ?: 1} → 更新文件 v${pack.revision.coerceAtLeast(1)}")
                        Label("更新后会保留名称和使用状态。")
                    } else if(pack.revision>0) ValueRow("语音包版本","v${pack.revision}")
                    if(pack.description.isNotBlank())Label(pack.description)
                    OutlinedButton(onClick={preview(pack.id)},enabled=!state.busy,
                        shape=RoadShape.control,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) {
                        Text(if(previewPlaying) "停止试听" else if(pack.previewKind=="recorded") "试听整句样音" else "试听骑行播报")
                    }
                    if(lastPreviewId==pack.id && previewFeedback.isNotBlank()) Label(previewFeedback,feedbackModifier,color=rc.warning)
                    state.error?.let {Label(it,feedbackModifier,color=rc.warning)}
                    ValueRow("语言",voicePackLanguageName(pack.locale))
                    Section("支持的播报")
                    Label(pack.coverage)
                    Label(if(!pack.locale.substringBefore('-').equals("zh",ignoreCase=true))
                        "遇到未收录的读数时，优先使用手机上的同语言声音；未安装时使用中文。"
                        else "未收录的读数会整句改用系统声音。")
                    ValueRow("声音文件","${pack.clipCount} 段 · ${voicePackSize(pack.audioBytes)}")
                    if(pack.source.isNotBlank())ValueRow("制作来源",pack.source)
                }
            },confirmButton={
                TextButton(enabled=!state.busy,onClick={
                    onBeforeAction()
                    when {updating -> model.update(pack.id);selectedId==pack.id -> model.dismissPreview();else -> model.select(pack.id)}
                }) {Text(when {updating -> "确认更新";selectedId==pack.id -> "完成";else -> "使用此声音"})}
            },dismissButton={
                if(updating || selectedId!=pack.id) TextButton(enabled=!state.busy,onClick={onBeforeAction();model.dismissPreview()}) {
                    Text(when {updating -> "保留原版";state.newlyImported -> "稍后使用";else -> "关闭"})
                }
            })
    }
    state.packs.firstOrNull {it.id==renameId}?.let {pack ->
        VoiceNameDialog(pack.name,onDismiss={renameId=null},onSave={model.rename(pack.id,it);renameId=null},maxLength=40)
    }
    state.packs.firstOrNull {it.id==deleteId}?.let {pack ->
        AlertDialog(onDismissRequest={deleteId=null},shape=RoadShape.sheet,title={Text("删除语音包？")},text={
            Text(if(selectedId==pack.id) "删除「${pack.name}」后将改用系统声音。需要时可以重新导入。"
                else "将删除「${pack.name}」的本地声音文件。需要时可以重新导入。")
        },confirmButton={TextButton(onClick={onBeforeAction();model.delete(pack.id);deleteId=null}) {Text("删除",color=MaterialTheme.colorScheme.error)}},
            dismissButton={TextButton(onClick={deleteId=null}) {Text("保留")}})
    }
}

private fun voicePackSize(bytes:Long):String=when {
    bytes>=1_000_000_000L -> "${decimal(bytes/1_000_000_000.0)} GB"
    bytes>=1_000_000L -> "${decimal(bytes/1_000_000.0)} MB"
    else -> "${(bytes/1000L).coerceAtLeast(1)} KB"
}
