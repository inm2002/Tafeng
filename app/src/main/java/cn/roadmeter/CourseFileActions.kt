package cn.roadmeter

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class CourseShareProvider : FileProvider()

private const val gpxMimeType = "application/gpx+xml"
private val unsafeFileChars = Regex("[^\\p{L}\\p{N} _.-]")

internal fun gpxFileName(title: String): String =
    title.replace(unsafeFileChars, "_").trim().take(72).ifBlank { "骑行路书" } + ".gpx"

private fun courseFileName(context: Context, uri: Uri): String = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0)?.substringBeforeLast('.') else null
    }
}.getOrNull() ?: "导入的路书"

internal fun readCourseFile(context: Context, uri: Uri): BikeCourse {
    val stream = checkNotNull(context.contentResolver.openInputStream(uri)) { "无法打开文件" }
    val course = stream.use { CourseGpx.read(it, courseFileName(context, uri)) }
    return derivedStoredCourse(context, course)
}

internal inline fun launchGpxPicker(context: Context, launch: () -> Unit) {
    try {
        launch()
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "未找到系统文件选择器，请启用系统「文件」应用后重试。", Toast.LENGTH_LONG).show()
    } catch (_: SecurityException) {
        Toast.makeText(context, "无法打开文件选择器，请检查系统文件访问设置。", Toast.LENGTH_LONG).show()
    }
}

@Composable internal fun rememberCourseExporter(make: suspend () -> BikeCourse): (String) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentMaker by rememberUpdatedState(make)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(gpxMimeType)) { uri ->
        if (uri != null) scope.launch {
            val text = try {
                withContext(Dispatchers.IO) {
                    val course = currentMaker()
                    val out = checkNotNull(context.contentResolver.openOutputStream(uri, "wt")) { "这个位置不能写入" }
                    out.use { CourseGpx.writeWithElevations(course, it) }
                }
                "GPX 路书已保存"
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: SecurityException) {
                "无法写入所选位置，请换一个文件夹。"
            } catch (e: IllegalArgumentException) {
                e.message?.takeIf { it.any { c -> c in '一'..'龥' } } ?: "无法导出这条路线。"
            } catch (_: Exception) {
                "未能导出路书，请检查保存位置和可用空间。"
            }
            Toast.makeText(context, text, Toast.LENGTH_LONG).show()
        }
    }
    return { name -> launchGpxPicker(context) { picker.launch(gpxFileName(name)) } }
}

internal fun sharedCourseUri(intent: Intent): Uri? {
    return try {
        val uri = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> {
                val clip = intent.clipData
                if (clip != null && clip.itemCount != 1) return null
                val stream = if (intent.hasExtra(Intent.EXTRA_STREAM)) {
                    IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) ?: return null
                } else null
                // File managers can supply the same file via several fields. Never
                // silently import the first of multiple, possibly unrelated files.
                listOfNotNull(stream, clip?.getItemAt(0)?.uri, intent.data).distinct().singleOrNull()
            }
            else -> null
        }
        uri?.takeIf { it.scheme == "content" && !it.authority.isNullOrEmpty() }
    } catch (_: RuntimeException) {
        // Unmarshalling an external app's extras can throw before the preview opens.
        null
    }
}

private fun shareableCourse(context: Context, course: BikeCourse): Uri {
    val root = File(context.cacheDir, "shared-courses")
    check(root.isDirectory || root.mkdirs())
    val expires = System.currentTimeMillis() - 24 * 60 * 60_000L
    root.listFiles()?.filter { it.isFile && it.lastModified() < expires }?.forEach { it.delete() }
    val file = File.createTempFile("route-", ".gpx", root)
    try {
        file.outputStream().buffered().use { CourseGpx.write(course, it) }
        return FileProvider.getUriForFile(context, "${context.packageName}.coursefiles", file, gpxFileName(course.name))
    } catch (failure: Exception) {
        file.delete()
        throw failure
    }
}

@Composable internal fun rememberCourseShare(preview: BikeCourse?, onLaunched: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sharing by remember { mutableStateOf(false) }
    return {
        if (preview != null && !sharing) {
            sharing = true
            scope.launch {
                try {
                    val uri = withContext(Dispatchers.IO) { shareableCourse(context, preview) }
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = gpxMimeType
                        putExtra(Intent.EXTRA_STREAM, uri)
                        clipData = ClipData.newRawUri(preview.name, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(send, "分享 GPX 路书"))
                    onLaunched()
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    Toast.makeText(context, "分享失败，请稍后重试。", Toast.LENGTH_LONG).show()
                } finally {
                    sharing = false
                }
            }
        }
    }
}

@Composable internal fun CourseFileMenu(course: BikeCourse, save: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    var preview by rememberSaveable { mutableStateOf(false) }
    if (preview) ShareRouteDialog(remember(course) { lazyOf(course) }) { preview = false }
    Box {
        TextButton(onClick = { expanded = true }, modifier = Modifier.heightIn(min = 48.dp)) {
            RoadSymbol(RoadIcon.Share, rc.ink, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("导出路线", color = rc.ink)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text("导出 GPX 文件") }, onClick = { expanded = false; save(course.name) })
            DropdownMenuItem(text = { Text("分享 GPX 路书") }, onClick = { expanded = false; preview = true })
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
                ?: "无法读取这个文件。请在路线库重新导入 GPX 文件。"
        }
    }
    fun save(select: Boolean) {
        val route = course ?: return
        if (saving) return
        saving = true
        scope.launch {
            try {
                val library = guidance.library
                if (select) {
                    val (entry, selected) = withContext(Dispatchers.IO) {
                        library.saveForNavigation(route) { id -> library.loadForNavigation(context, id) }
                    }
                    guidance.select(entry, selected)
                } else {
                    withContext(Dispatchers.IO) { library.save(route) }
                }
                Toast.makeText(context, if (select) "已选为本次路书" else "已存入路线库", Toast.LENGTH_SHORT).show()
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
        title = { Text(course?.name ?: "导入 GPX 路书", maxLines = 2, overflow = TextOverflow.Ellipsis) },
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
