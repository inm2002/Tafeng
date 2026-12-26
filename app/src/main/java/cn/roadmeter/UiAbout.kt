package cn.roadmeter

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.util.Patterns
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

private data class CreditDocument(val title: String, val summary: String, val asset: String)

private val credits = listOf(
    CreditDocument("第三方署名", "地图数据、天气服务与软件来源", "licenses/NOTICE.txt"),
    CreditDocument("Android 与 Kotlin", "依赖版本及原生图形组件", "licenses/android-runtime.txt"),
    CreditDocument("Apache License 2.0", "AndroidX、Kotlin、Guava 等", "licenses/Apache-2.0.txt"),
    CreditDocument("Leaflet", "1.9.4 · BSD 2-Clause", "map/LEAFLET-LICENSE.txt"),
    CreditDocument("Mapsforge", "离线矢量地图引擎 · LGPL v3", "licenses/Mapsforge.txt"),
    CreditDocument("GeoNames", "离线城市坐标 · CC BY 4.0", "licenses/GeoNames.txt"),
    CreditDocument("Vant Area Data", "省市区县检索 · MIT", "licenses/VantAreaData.txt"),
    CreditDocument("MapLibre GL JS", "4.7.1 · BSD 3-Clause 及原始声明", "map/MAPLIBRE-LICENSE.txt"),
    CreditDocument("MapLibre 内嵌组件", "地图引擎的第三方库与版权声明", "licenses/maplibre-dependencies.txt"),
    CreditDocument("MapLibre GL Leaflet", "0.1.4 · ISC", "map/MAPLIBRE-LEAFLET-LICENSE.txt"),
    CreditDocument("OpenFreeMap", "样式、字体与图标来源", "map/OPENFREEMAP-STYLES-LICENSE.md"),
    CreditDocument("Positron 地图样式", "CartoDB、MapTiler 与 OpenMapTiles", "map/POSITRON-LICENSE.md"),
    CreditDocument("Barlow Condensed", "码表数字字体 · SIL OFL 1.1", "licenses/BarlowCondensed-OFL.txt")
)

@Composable
internal fun AboutScreen(back: () -> Unit) {
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val pages = rememberSaveableStateHolder()
    val document = credits.find { it.asset == selected }
    if (document != null) {
        BackHandler { selected = null }
        pages.SaveableStateProvider(document.asset) {
            LicensePage(document) {selected=null}
        }
        return
    }
    pages.SaveableStateProvider("index") {
        AboutIndex(back) { selected=it.asset }
    }
}

@Composable private fun LicensePage(document: CreditDocument,back:()->Unit) {
    val context=LocalContext.current
    var attempt by remember { mutableIntStateOf(0) }
    var failed by remember(attempt) { mutableStateOf(false) }
    val paragraphs by produceState<List<String>?>(null,document.asset,attempt) {
        try {
            value = withContext(Dispatchers.IO) {
                context.assets.open(document.asset).bufferedReader().use { reader ->
                    reader.readText().trim().split(Regex("""\r?\n\s*\r?\n"""))
                }
            }
        } catch (_: IOException) {
            failed=true
        }
    }
    SettingsFrame(document.title,back) {
        when {
            failed -> Page {
                Panel {
                    Section("暂时无法读取许可文件")
                    TextButton(onClick={attempt++}) {Text("重试")}
                }
            }
            paragraphs==null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            else -> LazyColumn(Modifier.fillMaxWidth(),contentPadding=PaddingValues(horizontal=18.dp,vertical=10.dp)) {
                items(paragraphs.orEmpty()) { paragraph ->
                    val text = remember(paragraph) {
                        buildAnnotatedString {
                            append(paragraph)
                            val urls = Patterns.WEB_URL.matcher(paragraph)
                            while (urls.find()) {
                                val url = urls.group()
                                if (url.startsWith("https://") || url.startsWith("http://")) {
                                    addLink(LinkAnnotation.Url(url), urls.start(), urls.end())
                                }
                            }
                        }
                    }
                    SelectionContainer { Text(text, Modifier.padding(vertical = 7.dp), color = rc.ink,
                        fontSize = 15.sp, lineHeight = 22.sp) }
                }
            }
        }
    }
}

@Composable private fun AboutIndex(back:()->Unit,open:(CreditDocument)->Unit) {
    val context=LocalContext.current
    @Suppress("DEPRECATION")
    val version = remember(context) {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }
    SettingsFrame("关于踏风", back) {
        Page {
            Panel {
                Section("踏风")
                ValueRow("应用版本", version)
                ValueRow("开发者", "jin inm · Codex")
                UpdateLinks(version)
            }
            Panel {
                Section("第三方许可与署名")
                Column {
                    credits.forEachIndexed { index, entry ->
                        if (index > 0) HorizontalDivider(color = rc.line)
                        SettingLink(entry.title, entry.summary, { open(entry) })
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateLinks(installed:String) {
    val context=LocalContext.current
    val updates=LocalProjectUpdate.current
    HorizontalDivider(color=rc.line)
    SettingLink("项目仓库","GitHub · inm2002/Tafeng",{
        try { context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(ProjectUpdates.repository))) }
        catch(_:ActivityNotFoundException){Toast.makeText(context,"此设备没有可打开链接的浏览器",Toast.LENGTH_SHORT).show()}
    })
    HorizontalDivider(color=rc.line)
    SettingLink("检查更新",if(updates.checking) "正在查询最新正式版…" else "当前版本 $installed",{updates.check(manual=true)})
}
