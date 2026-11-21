package cn.roadmeter

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlin.math.sin

/** A local, immutable illustration. It never reaches Engine, Store, or a sensor API. */
internal val layoutExample = Live(
    state = "recording", elapsedSec = 3720, movingSec = 3570,
    distanceM = 28_650.0, ascentM = 386.0, speedKmh = 31.4, grade = 3.6, altitudeM = 248.0,
    power = 216, power3s = 212, cadence = 89, hr = 152, lapNumber = 2,
    altitudeSource = "气压·平均海平面", lapMovingSec = 752, lapDistanceM = 6_320.0,
    lapAvgPower = 198.0, lapAvgHr = 145.0, rideAvgSpeedKmh = 28.9,
    rideAvgPower = 184.0, rideAvgHr = 142.0, powerMax = 643, speedMax = 48.6,
    recentSpeedSeries = List(60) { 29.0 + 2.2 * sin(it / 8.0) },
    recentPowerSeries = List(60) { (195.0 + 24.0 * sin(it / 7.0)).roundToInt() },
    recentAltitude = List(60) { 230.0 + it * 0.3 },
    pressureHpa = 985.4, hasBarometer = true, headwindMps = 1.4,
    estimatedPowerW = 203.0, weatherApplicable = true,
    weather = WeatherSnapshot(30.0, 120.0, 0,
        WeatherHour(0, 22.0, 985.4, 3.2, 45.0, 2), emptyList())
)

@Composable
internal fun DashboardPreview(fields: List<String>, wide: Boolean, selected: Int?, onSlotClick: (Int) -> Unit) {
    val config = LocalConfiguration.current
    val density = LocalDensity.current
    val fontScale = density.fontScale
    val shortEdge = minOf(config.screenWidthDp, config.screenHeightDp).coerceAtLeast(280).dp
    val longEdge = maxOf(config.screenWidthDp, config.screenHeightDp).dp
    val insets = WindowInsets.safeDrawing.asPaddingValues()
    val systemHeight = insets.calculateTopPadding() + insets.calculateBottomPadding()
    val virtualWidth = (if (wide) longEdge - 24.dp else shortEdge - 28.dp).coerceAtLeast(252.dp)
    val footer = maxOf(56.dp, (36 + 20 * fontScale).dp) + 8.dp
    val timing = if (virtualWidth.value / fontScale < 300) (30 * fontScale + 8).dp else 19.dp
    val controls = if (wide) 48.dp + footer else 96.dp + footer + timing
    val virtualHeight = maxOf(rideDataMinimumHeight(virtualWidth, fontScale, wide, fields.size),
        (if (wide) shortEdge else longEdge) - systemHeight - controls)
    val scroll = rememberScrollState()

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("总览数据区 · " + if (wide) "横屏" else "竖屏", color = rc.muted, fontSize = 12.sp)
        BoxWithConstraints(Modifier.fillMaxWidth().clip(RoadShape.inset)
            .background(rc.surface).border(1.dp, rc.line, RoadShape.inset).padding(6.dp)) {
            val fit = (maxWidth / virtualWidth).coerceAtMost(1f)
            // Preserve a usable tap target when a landscape dashboard is shown on a narrow phone.
            val minScale = (48.dp / rideReadoutRowHeight(fontScale)).coerceAtMost(1f)
            val scale = if (wide) maxOf(fit, minScale) else fit
            val scrolls = virtualWidth * scale > maxWidth
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth().horizontalScroll(scroll)) {
                    Layout(content = {
                        RideDataPage(layoutExample, 250, page = 0, overview = fields, wide = wide,
                            modifier = Modifier.fillMaxSize(), onReadoutClick = onSlotClick,
                            selectedReadout = selected, scrollEnabled = false)
                    }) { measurables, _ ->
                        val w = virtualWidth.roundToPx()
                        val h = virtualHeight.roundToPx()
                        val content = measurables.single().measure(Constraints.fixed(w, h))
                        layout((w * scale).roundToInt(), (h * scale).roundToInt()) {
                            content.placeWithLayer(0, 0) {
                                scaleX = scale
                                scaleY = scale
                                transformOrigin = TransformOrigin(0f, 0f)
                            }
                        }
                    }
                }
                if (scrolls) Text("左右滑动预览 · 点读数格更换指标", Modifier.padding(top = 7.dp),
                    color = rc.muted, fontSize = 12.sp)
            }
            LaunchedEffect(wide, scroll.maxValue) {
                // Start with all editable cells in view; the main instrument remains reachable to the left.
                scroll.scrollTo(if (wide) scroll.maxValue else 0)
            }
        }
    }
}
