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
private val layoutExample = Live(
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
    hasClimbData = true, estimate3 = 211.0, estimate30 = 202.0, estimatedPowerW = 203.0, weatherApplicable = true,
    weather = WeatherSnapshot(30.0, 120.0, 0,
        WeatherHour(0, 22.0, 985.4, 3.2, 45.0, 2), emptyList())
)

// Public Longjing cycling route, simplified to two metres. Data © OpenStreetMap contributors (ODbL).
private val exampleRoute = listOf(listOf(
    RoutePoint(30.240612, 120.118609), RoutePoint(30.240620, 120.118458),
    RoutePoint(30.240835, 120.118500), RoutePoint(30.240767, 120.119049),
    RoutePoint(30.240860, 120.119754), RoutePoint(30.240512, 120.119834),
    RoutePoint(30.240165, 120.119860), RoutePoint(30.239595, 120.119824),
    RoutePoint(30.239362, 120.119919), RoutePoint(30.239247, 120.120005),
    RoutePoint(30.239109, 120.120183), RoutePoint(30.238831, 120.120643),
    RoutePoint(30.238234, 120.121520), RoutePoint(30.237218, 120.121274),
    RoutePoint(30.236921, 120.121136), RoutePoint(30.236781, 120.121033),
    RoutePoint(30.236447, 120.120588), RoutePoint(30.236173, 120.120277),
    RoutePoint(30.235946, 120.120073), RoutePoint(30.235672, 120.119883),
    RoutePoint(30.234596, 120.119469), RoutePoint(30.234383, 120.119282),
    RoutePoint(30.233509, 120.118365), RoutePoint(30.233345, 120.118234),
    RoutePoint(30.233129, 120.118122), RoutePoint(30.232532, 120.117981),
    RoutePoint(30.232253, 120.117833)
))

private val exampleClimb by lazy {
    val profile = analyzeTerrain(List(81) { i ->
        TerrainSample(distanceM = i * 30.0, elevationM = 200.0 + 1.4 * i + 2.0 * sin(i / 6.0), segment = 0)
    })
    plannedClimb(profile, CourseProgress(state = CourseState.ON_ROUTE, remainingM = 1_350.0))
}

@Composable
internal fun DashboardPreview(page: DashboardPage, fields: List<String>, ftp: Int, wide: Boolean, selected: Int?, onSlotClick: (Int) -> Unit) {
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
    val minHeight = if (page == DashboardPage.Map) (144 + 130 * fontScale).dp
        else rideDataMinimumHeight(virtualWidth, fontScale, wide, page.readoutCount(fields.size))
    val virtualHeight = maxOf(minHeight,
        (if (wide) shortEdge else longEdge) - systemHeight - controls)
    val scroll = rememberScrollState()

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth().clip(RoadShape.inset)
            .background(rc.surface).border(1.dp, rc.line, RoadShape.inset).padding(6.dp)) {
            val fit = (maxWidth / virtualWidth).coerceAtMost(1f)
            // Preserve a usable tap target when a landscape dashboard is shown on a narrow phone.
            val minScale = (48.dp / rideReadoutRowHeight(fontScale)).coerceAtMost(1f)
            val scale = if (wide) maxOf(fit, minScale) else fit
            val scrolls = virtualWidth * scale > maxWidth
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth().horizontalScroll(scroll), contentAlignment = Alignment.TopCenter) {
                    Layout(content = {
                        if (page == DashboardPage.Map) {
                            RideMapPage(layoutExample, locked = false, wide = wide, active = true, example = true) { browsing ->
                                MapSurface(if (browsing) "full" else "preview", exampleRoute, Modifier.fillMaxSize(), interactive = browsing)
                            }
                        } else RideDataPage(layoutExample, ftp, page = page.ordinal, overview = fields, wide = wide,
                            modifier = Modifier.fillMaxSize(), onReadoutClick = onSlotClick.takeIf { page == DashboardPage.Overview },
                            selectedReadout = selected.takeIf { page == DashboardPage.Overview }, scrollEnabled = false,
                            planned = if (page == DashboardPage.Climb) exampleClimb else null)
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
                if (scrolls) Text("左右滑动查看完整布局", Modifier.padding(top = 7.dp),
                    color = rc.muted, fontSize = 12.sp)
            }
            LaunchedEffect(page, wide, scroll.maxValue) {
                // Start with all editable cells in view; the main instrument remains reachable to the left.
                scroll.scrollTo(if (wide && page == DashboardPage.Overview) scroll.maxValue else 0)
            }
        }
    }
}
