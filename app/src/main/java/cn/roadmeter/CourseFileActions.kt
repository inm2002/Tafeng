package cn.roadmeter

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class CourseShareProvider : FileProvider()

internal fun sharedCourseUri(intent: Intent): Uri? {
    val uri = when (intent.action) {
        Intent.ACTION_VIEW -> intent.data
        Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            ?: intent.clipData?.takeIf { it.itemCount == 1 }?.getItemAt(0)?.uri
        else -> null
    }
    return uri?.takeIf { it.scheme == "content" && !it.authority.isNullOrEmpty() }
}

private fun shareableCourse(context: Context, course: BikeCourse): Uri {
    val root = File(context.cacheDir, "shared-courses")
    check(root.isDirectory || root.mkdirs())
    val expires = System.currentTimeMillis() - 24 * 60 * 60_000L
    root.listFiles()?.filter { it.isFile && it.lastModified() < expires }?.forEach { it.delete() }
    val file = File.createTempFile("route-", ".gpx", root)
    try {
        file.outputStream().buffered().use { CourseGpx.write(course, it) }
        val name = course.name.replace(Regex("[^\\p{L}\\p{N} _.-]"), "_").trim().take(72).ifBlank { "骑行路书" }
        return FileProvider.getUriForFile(context, "${context.packageName}.coursefiles", file, "$name.gpx")
    } catch (failure: Exception) {
        file.delete()
        throw failure
    }
}

@Composable internal fun rememberCourseShare(title: String, make: () -> BikeCourse): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sharing by remember { mutableStateOf(false) }
    return {
        if (!sharing) {
            sharing = true
            scope.launch {
                try {
                    val uri = withContext(Dispatchers.IO) { shareableCourse(context, make()) }
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "application/gpx+xml"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        clipData = ClipData.newRawUri(title, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(send, "分享 GPX 路书"))
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    Toast.makeText(context, "分享失败，请尝试导出 GPX 文件。", Toast.LENGTH_LONG).show()
                } finally {
                    sharing = false
                }
            }
        }
    }
}

@Composable internal fun CourseFileMenu(title: String, save: (String) -> Unit, make: () -> BikeCourse) {
    var expanded by remember { mutableStateOf(false) }
    val share = rememberCourseShare(title, make)
    Box {
        TextButton(onClick = { expanded = true }, modifier = Modifier.heightIn(min = 48.dp)) {
            RoadSymbol(RoadIcon.Share, rc.ink, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("导出路线", color = rc.ink)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text("导出 GPX 文件") }, onClick = { expanded = false; save(title) })
            DropdownMenuItem(text = { Text("分享 GPX 路书") }, onClick = { expanded = false; share() })
        }
    }
}

@Composable internal fun IncomingCourseDialog(uri: Uri, guidance: RideCourse, riding: Boolean, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var course by remember(uri) { mutableStateOf<BikeCourse?>(null) }
    var error by remember(uri) { mutableStateOf<String?>(null) }
    var saving by remember(uri) { mutableStateOf(false) }
    LaunchedEffect(uri) {
        try {
            course = withContext(Dispatchers.IO) { readCourseFile(context, uri).also { it.distanceM } }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (e: Exception) {
            error = e.localizedMessage?.takeIf { msg -> msg.any { it.code in 0x4e00..0x9fff } }
                ?: "无法读取这个文件。请在「我的路书」中重新选择 GPX 文件。"
        }
    }
    fun save(select: Boolean) {
        val route = course ?: return
        if (saving) return
        saving = true
        scope.launch {
            try {
                val entry = withContext(Dispatchers.IO) { guidance.library.save(route) }
                if (select) guidance.select(entry, route)
                Toast.makeText(context, if (select) "已选为本次路书" else "已存入我的路书", Toast.LENGTH_SHORT).show()
                close()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                error = "路书未就绪，请检查可用空间后重试。"
            } finally {
                saving = false
            }
        }
    }
    AlertDialog(onDismissRequest = { if (!saving) close() }, containerColor = rc.surface,
        title = { Text(course?.name ?: "导入 GPX 路书", maxLines = 2) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                course?.let {
                    Text(courseDistanceLabel(it.distanceM) + " · " + it.segments.size + " 段路线")
                    MapSurface("full", it.segments, Modifier.fillMaxWidth().height(180.dp))
                } ?: if (error == null) Text("正在读取路线…") else Unit
                error?.let { Text(it, color = rc.warning) }
            }
        },
        confirmButton = {
            if (course != null) TextButton(enabled = !saving, onClick = { save(true) }) {
                Text(if (saving) "正在保存…" else if (riding) "用此路书导航" else "选为本次路书")
            }
        },
        dismissButton = {
            Row {
                TextButton(enabled = !saving, onClick = close) { Text("关闭") }
                if (course != null) TextButton(enabled = !saving, onClick = { save(false) }) { Text("仅保存") }
            }
        })
}
