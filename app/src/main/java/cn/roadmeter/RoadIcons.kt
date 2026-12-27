package cn.roadmeter

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path

/** Original, optically centred symbols on a 24-unit grid. Geometry is built once per symbol. */
internal enum class RoadIcon {
    Speed, Bluetooth, History, Settings, Heart, Power, Location, Flag, Pause, Play, Stop, Check,
    Cadence, Route, OffRoute, Grade, Ascent, Mountain, ChevronLeft, ChevronRight, ChevronUp, ChevronDown,
    ArrowRight, Straight, TurnLeft, TurnRight, SharpLeft, SharpRight, BendLeft, BendRight, UTurn, ForkLeft, ForkRight, Roundabout, LeaveRoundabout,
    Calendar, Layers, Expand, Collapse, More, Close, Plus, Minus, Info, Diagnostics, Battery, Search,
    Trophy, Stopwatch, Shop, Basket, Water, Bicycle, Swap, Edit, Trash,
    Temperature, Pressure, Wind, Sun, Cloud, Rain, Lock, Unlock, Download, Share, Refresh, Speaker, Microphone;

    internal val vector:ImageVector by lazy(LazyThreadSafetyMode.PUBLICATION) { buildRoadIcon(this) }
}

/** Pass null for decorative icons next to text; standalone controls supply an accessible label. */
@Composable internal fun RoadSymbol(
    icon:RoadIcon,
    modifier:Modifier=Modifier,
    contentDescription:String?=null
) = RoadSymbol(icon,rc.ink,modifier,contentDescription)

@Composable internal fun RoadSymbol(
    icon:RoadIcon,
    color:Color,
    modifier:Modifier=Modifier,
    contentDescription:String?=null
) {
    Icon(icon.vector,contentDescription,modifier.size(RoadIconStyle.standard),tint=color)
}

private fun ImageVector.Builder.outline(block:PathBuilder.()->Unit) = path(
    fill=null,
    stroke=SolidColor(Color.Black),
    strokeLineWidth=RoadIconStyle.stroke,
    strokeLineCap=StrokeCap.Round,
    strokeLineJoin=StrokeJoin.Round,
    pathBuilder=block
)

private fun ImageVector.Builder.solid(block:PathBuilder.()->Unit) =
    path(fill=SolidColor(Color.Black),pathBuilder=block)

private fun PathBuilder.circle(cx:Float,cy:Float,r:Float) {
    moveTo(cx+r,cy)
    arcTo(r,r,0f,true,true,cx-r,cy)
    arcTo(r,r,0f,true,true,cx+r,cy)
    close()
}

private fun PathBuilder.cloud() {
    moveTo(7f,18f)
    curveTo(4.6f,18f,3f,16.4f,3f,14.3f)
    curveTo(3f,12.2f,4.5f,10.7f,6.6f,10.5f)
    curveTo(7.1f,7.8f,9.2f,6f,11.8f,6f)
    curveTo(14.6f,6f,16.8f,8f,17.1f,10.7f)
    curveTo(19.5f,10.7f,21f,12.2f,21f,14.4f)
    curveTo(21f,16.5f,19.5f,18f,17.2f,18f)
    close()
}

private fun buildRoadIcon(icon:RoadIcon):ImageVector {
    val b=ImageVector.Builder(
        name="Road${icon.name}",defaultWidth=RoadIconStyle.standard,defaultHeight=RoadIconStyle.standard,
        viewportWidth=24f,viewportHeight=24f
    )
    when(icon) {
        RoadIcon.Trophy -> {
            b.outline {
                moveTo(6f,3.5f);lineTo(18f,3.5f);lineTo(18f,8f)
                curveTo(18f,12.1f,15.7f,15f,12f,15f)
                curveTo(8.3f,15f,6f,12.1f,6f,8f);close()
                moveTo(6f,5.5f);lineTo(2.5f,5.5f);quadTo(2.5f,12f,7.3f,12f)
                moveTo(18f,5.5f);lineTo(21.5f,5.5f);quadTo(21.5f,12f,16.7f,12f)
                moveTo(12f,15.2f);lineTo(12f,18.5f)
                moveTo(7.5f,20.5f);lineTo(9.4f,18.8f);lineTo(14.6f,18.8f);lineTo(16.5f,20.5f);close()
            }
            b.solid {
                moveTo(12f,5.6f);lineTo(13.1f,7.7f);lineTo(15.4f,8.1f);lineTo(13.7f,9.8f)
                lineTo(14.1f,12f);lineTo(12f,10.9f);lineTo(9.9f,12f);lineTo(10.3f,9.8f)
                lineTo(8.6f,8.1f);lineTo(10.9f,7.7f);close()
            }
        }
        RoadIcon.Stopwatch -> b.outline {
            circle(12f,13.5f,8f)
            moveTo(9.8f,2.5f);lineTo(14.2f,2.5f)
            moveTo(12f,2.5f);lineTo(12f,5.5f)
            moveTo(18f,7.8f);lineTo(19.8f,5.8f)
            moveTo(12f,13.5f);lineTo(15.2f,10.2f)
        }
        RoadIcon.Shop -> b.outline {
            moveTo(2.8f,9.5f);lineTo(5f,4f);lineTo(19f,4f);lineTo(21.2f,9.5f)
            for (x in listOf(18.1f,12f,5.9f)) {
                quadTo(x+3f,12f,x,12f);quadTo(x-3f,12f,x-3.05f,9.5f)
            }
            moveTo(4.5f,12f);lineTo(4.5f,20f);lineTo(19.5f,20f);lineTo(19.5f,12f)
            moveTo(10f,20f);lineTo(10f,15f);lineTo(14f,15f);lineTo(14f,20f)
        }
        RoadIcon.Basket -> b.outline {
            moveTo(2.5f,9f);lineTo(21.5f,9f);lineTo(19f,19f);quadTo(18.8f,20f,17.5f,20f)
            lineTo(6.5f,20f);quadTo(5.2f,20f,5f,19f);close()
            moveTo(6.5f,9f);lineTo(10f,3.8f);moveTo(17.5f,9f);lineTo(14f,3.8f)
            moveTo(9.5f,13f);lineTo(10f,16.5f);moveTo(14.5f,13f);lineTo(14f,16.5f)
        }
        RoadIcon.Water -> b.outline {
            moveTo(12f,2.6f);curveTo(9.8f,5.8f,5.2f,10.1f,5.2f,14.3f)
            arcTo(6.8f,6.8f,0f,false,false,18.8f,14.3f)
            curveTo(18.8f,10.1f,14.2f,5.8f,12f,2.6f);close()
            moveTo(8.7f,14.3f);quadTo(8.9f,17.1f,11.4f,17.6f)
        }
        RoadIcon.Bicycle -> b.outline {
            circle(5.4f,15.9f,3.8f);circle(18.6f,15.9f,3.8f)
            moveTo(5.4f,15.9f);lineTo(9f,9f);lineTo(16f,9f);lineTo(11.3f,15.9f);close()
            moveTo(11.3f,15.9f);lineTo(8.4f,6.7f);moveTo(6.6f,6.7f);lineTo(10f,6.7f)
            moveTo(18.6f,15.9f);lineTo(14.7f,4.5f);lineTo(18.5f,4.5f)
        }
        RoadIcon.Swap -> b.outline {
            moveTo(3.5f,8f);lineTo(20.5f,8f);lineTo(16.5f,4f)
            moveTo(20.5f,16f);lineTo(3.5f,16f);lineTo(7.5f,20f)
        }
        RoadIcon.Edit -> b.outline {
            moveTo(3.5f,20.5f);lineTo(4.7f,15.2f);lineTo(16.2f,3.7f)
            quadTo(17.5f,2.4f,18.8f,3.7f);lineTo(20.3f,5.2f);quadTo(21.6f,6.5f,20.3f,7.8f)
            lineTo(8.8f,19.3f);close();moveTo(13.9f,6f);lineTo(18f,10.1f)
        }
        RoadIcon.Trash -> b.outline {
            moveTo(3.5f,6f);lineTo(20.5f,6f);moveTo(9f,6f);lineTo(9f,3f);lineTo(15f,3f);lineTo(15f,6f)
            moveTo(5.5f,6f);lineTo(6.5f,19f);quadTo(6.6f,21f,8.5f,21f)
            lineTo(15.5f,21f);quadTo(17.4f,21f,17.5f,19f);lineTo(18.5f,6f)
            moveTo(10f,10.5f);lineTo(10.4f,16.5f);moveTo(14f,10.5f);lineTo(13.6f,16.5f)
        }
        RoadIcon.Speaker -> b.outline {
            moveTo(3.5f,9f);lineTo(7.5f,9f);lineTo(13f,4.5f);lineTo(13f,19.5f)
            lineTo(7.5f,15f);lineTo(3.5f,15f);close()
            moveTo(16f,8.7f);quadTo(19f,12f,16f,15.3f)
            moveTo(18.5f,5.8f);quadTo(24f,12f,18.5f,18.2f)
        }
        RoadIcon.Microphone -> b.outline {
            moveTo(8.5f,6f);quadTo(8.5f,2.5f,12f,2.5f);quadTo(15.5f,2.5f,15.5f,6f)
            lineTo(15.5f,11f);quadTo(15.5f,14.5f,12f,14.5f);quadTo(8.5f,14.5f,8.5f,11f);close()
            moveTo(5.5f,10.5f);quadTo(5.5f,17.5f,12f,17.5f);quadTo(18.5f,17.5f,18.5f,10.5f)
            moveTo(12f,17.5f);lineTo(12f,21f);moveTo(9f,21f);lineTo(15f,21f)
        }
        RoadIcon.Speed -> {
            b.outline {
                moveTo(4.1f,18.5f)
                curveTo(2.8f,16.9f,2.2f,15f,2.5f,12.8f)
                curveTo(3f,8f,6.9f,4.5f,12f,4.5f)
                curveTo(17.1f,4.5f,21f,8f,21.5f,12.8f)
                curveTo(21.8f,15f,21.2f,16.9f,19.9f,18.5f)
                close()
                moveTo(12f,14f);lineTo(16.5f,9.5f)
            }
            b.solid {circle(12f,14f,1.3f)}
        }
        RoadIcon.Bluetooth -> b.outline {
            moveTo(7f,6.5f);lineTo(17f,16.4f);lineTo(11.5f,21f);lineTo(11.5f,3f)
            lineTo(17f,7.6f);lineTo(7f,17.5f)
        }
        RoadIcon.History -> b.outline {
            moveTo(4f,4f);lineTo(4f,20f);lineTo(21f,20f)
            moveTo(8f,15.5f);lineTo(8f,11.5f)
            moveTo(13f,15.5f);lineTo(13f,6.5f)
            moveTo(18f,15.5f);lineTo(18f,9f)
        }
        RoadIcon.Diagnostics -> b.outline {
            moveTo(3f,8f);lineTo(3f,6f);quadTo(3f,4f,5f,4f);lineTo(19f,4f)
            quadTo(21f,4f,21f,6f);lineTo(21f,18f);quadTo(21f,20f,19f,20f);lineTo(5f,20f)
            quadTo(3f,20f,3f,18f);lineTo(3f,16f)
            moveTo(2f,12f);lineTo(7f,12f);lineTo(10f,8.5f);lineTo(13f,15.5f);lineTo(16f,12f);lineTo(18f,12f)
        }
        RoadIcon.Settings -> b.outline {
            moveTo(3.5f,7f);lineTo(10.5f,7f);moveTo(15.5f,7f);lineTo(20.5f,7f)
            circle(13f,7f,2.5f)
            moveTo(3.5f,17f);lineTo(8.5f,17f);moveTo(13.5f,17f);lineTo(20.5f,17f)
            circle(11f,17f,2.5f)
        }
        RoadIcon.Heart -> b.outline {
            moveTo(12f,20.3f)
            curveTo(10.4f,18.9f,3f,13.8f,3f,8.7f)
            curveTo(3f,3.8f,9.1f,2.2f,12f,7f)
            curveTo(14.9f,2.2f,21f,3.8f,21f,8.7f)
            curveTo(21f,13.8f,13.6f,18.9f,12f,20.3f);close()
        }
        RoadIcon.Power -> b.outline {
            moveTo(13.9f,2.5f);lineTo(5f,13.5f);lineTo(11.4f,13.5f)
            lineTo(10.1f,21.5f);lineTo(19f,10.5f);lineTo(12.6f,10.5f);close()
        }
        RoadIcon.Location -> {
            b.outline {
                circle(12f,12f,6.5f)
                moveTo(12f,2f);lineTo(12f,5.5f);moveTo(12f,18.5f);lineTo(12f,22f)
                moveTo(2f,12f);lineTo(5.5f,12f);moveTo(18.5f,12f);lineTo(22f,12f)
            }
            b.solid {circle(12f,12f,2f)}
        }
        RoadIcon.Flag -> b.outline {
            moveTo(5f,21f);lineTo(5f,3.5f);lineTo(12f,3.5f);lineTo(14f,6.5f)
            lineTo(20f,6.5f);lineTo(17.5f,13f);lineTo(11.5f,13f);lineTo(9.5f,10f);lineTo(5f,10f)
        }
        RoadIcon.Pause -> b.solid {
            moveTo(6f,4f);lineTo(8f,4f);quadTo(9f,4f,9f,5f);lineTo(9f,19f)
            quadTo(9f,20f,8f,20f);lineTo(6f,20f);quadTo(5f,20f,5f,19f);lineTo(5f,5f);quadTo(5f,4f,6f,4f);close()
            moveTo(16f,4f);lineTo(18f,4f);quadTo(19f,4f,19f,5f);lineTo(19f,19f)
            quadTo(19f,20f,18f,20f);lineTo(16f,20f);quadTo(15f,20f,15f,19f);lineTo(15f,5f);quadTo(15f,4f,16f,4f);close()
        }
        RoadIcon.Play -> b.outline {
            moveTo(7f,4f);lineTo(20f,12f);lineTo(7f,20f);close()
        }
        RoadIcon.Stop -> b.solid {
            moveTo(6.5f,5f);lineTo(17.5f,5f);quadTo(19f,5f,19f,6.5f);lineTo(19f,17.5f)
            quadTo(19f,19f,17.5f,19f);lineTo(6.5f,19f);quadTo(5f,19f,5f,17.5f)
            lineTo(5f,6.5f);quadTo(5f,5f,6.5f,5f);close()
        }
        RoadIcon.Check -> b.outline {moveTo(4f,12f);lineTo(9.2f,17.2f);lineTo(20f,6.5f)}
        RoadIcon.Cadence -> b.outline {
            circle(9f,14.5f,6f);moveTo(9f,14.5f);lineTo(17.2f,5f);lineTo(21f,5f)
        }
        RoadIcon.Route -> b.outline {
            circle(5f,18f,2.2f);circle(19f,6f,2.2f)
            moveTo(7.2f,18f);lineTo(13f,18f);curveTo(17f,18f,17f,12f,13f,12f)
            lineTo(11f,12f);curveTo(7f,12f,7f,6f,11f,6f);lineTo(16.8f,6f)
        }
        RoadIcon.OffRoute -> b.outline {
            moveTo(7f,21f);lineTo(7f,16f);quadTo(7f,13f,10f,11f);lineTo(15.5f,7.4f)
            circle(18f,5.8f,2.6f)
            moveTo(7f,9.7f);lineTo(7f,8.2f)
            moveTo(7f,5.2f);lineTo(7f,3.5f)
        }
        RoadIcon.Grade -> b.outline {
            moveTo(3f,19f);lineTo(21f,5f);lineTo(21f,19f);close()
            moveTo(16f,19f);lineTo(16f,15f);lineTo(21f,15f)
        }
        RoadIcon.Ascent -> b.outline {
            moveTo(3f,18.5f);lineTo(9f,12.5f);lineTo(13f,16.5f);lineTo(21f,6.5f)
            moveTo(15f,6.5f);lineTo(21f,6.5f);lineTo(21f,12.5f)
        }
        RoadIcon.Mountain -> b.outline {
            moveTo(2.5f,20f);lineTo(10f,5f);lineTo(15.2f,15f);lineTo(18.2f,10f);lineTo(22f,20f);close()
            moveTo(7.3f,10.5f);lineTo(10f,12.5f);lineTo(12.8f,10.5f)
        }
        RoadIcon.ChevronLeft -> b.outline {moveTo(14.5f,5.5f);lineTo(8f,12f);lineTo(14.5f,18.5f)}
        RoadIcon.ChevronRight -> b.outline {moveTo(9.5f,5.5f);lineTo(16f,12f);lineTo(9.5f,18.5f)}
        RoadIcon.ChevronUp -> b.outline {moveTo(6f,14.5f);lineTo(12f,8.5f);lineTo(18f,14.5f)}
        RoadIcon.ChevronDown -> b.outline {moveTo(6f,9.5f);lineTo(12f,15.5f);lineTo(18f,9.5f)}
        RoadIcon.TurnLeft -> b.outline {
            moveTo(17f,20f);lineTo(17f,12f);quadTo(17f,8f,13f,8f);lineTo(4f,8f)
            moveTo(9f,3f);lineTo(4f,8f);lineTo(9f,13f)
        }
        RoadIcon.Straight -> b.outline {
            moveTo(12f,21f);lineTo(12f,3.5f)
            moveTo(6f,9.5f);lineTo(12f,3.5f);lineTo(18f,9.5f)
        }
        RoadIcon.SharpLeft -> b.outline {
            moveTo(17f,21f);lineTo(17f,5.5f);quadTo(17f,3.5f,15.5f,5f);lineTo(4.5f,16f)
            moveTo(4.5f,9f);lineTo(4.5f,16f);lineTo(11.5f,16f)
        }
        RoadIcon.SharpRight -> b.outline {
            moveTo(7f,21f);lineTo(7f,5.5f);quadTo(7f,3.5f,8.5f,5f);lineTo(19.5f,16f)
            moveTo(19.5f,9f);lineTo(19.5f,16f);lineTo(12.5f,16f)
        }
        RoadIcon.TurnRight -> b.outline {
            moveTo(7f,20f);lineTo(7f,12f);quadTo(7f,8f,11f,8f);lineTo(20f,8f)
            moveTo(15f,3f);lineTo(20f,8f);lineTo(15f,13f)
        }
        RoadIcon.BendLeft -> b.outline {
            moveTo(18f,21f);quadTo(18f,13f,13f,9f);lineTo(6f,3.5f)
            moveTo(6.5f,11f);lineTo(6f,3.5f);lineTo(13.5f,3.5f)
        }
        RoadIcon.BendRight -> b.outline {
            moveTo(6f,21f);quadTo(6f,13f,11f,9f);lineTo(18f,3.5f)
            moveTo(10.5f,3.5f);lineTo(18f,3.5f);lineTo(17.5f,11f)
        }
        RoadIcon.UTurn -> b.outline {
            moveTo(18f,21f);lineTo(18f,10f);quadTo(18f,4f,12f,4f);quadTo(6f,4f,6f,10f);lineTo(6f,16f)
            moveTo(2f,12f);lineTo(6f,16f);lineTo(10f,12f)
        }
        RoadIcon.ForkLeft -> b.outline {
            moveTo(12f,21f);lineTo(12f,13f);lineTo(4f,5f)
            moveTo(4f,11f);lineTo(4f,5f);lineTo(10f,5f)
            moveTo(15f,10f);lineTo(20f,5f)
        }
        RoadIcon.ForkRight -> b.outline {
            moveTo(12f,21f);lineTo(12f,13f);lineTo(20f,5f)
            moveTo(14f,5f);lineTo(20f,5f);lineTo(20f,11f)
            moveTo(9f,10f);lineTo(4f,5f)
        }
        RoadIcon.Roundabout -> b.outline {
            moveTo(12f,21f);lineTo(12f,16f);quadTo(19f,16f,19f,10f)
            quadTo(19f,4f,12.5f,4f);quadTo(6f,4f,6f,10f);quadTo(6f,12f,7.5f,14f)
            moveTo(3.5f,13.5f);lineTo(7.8f,14.5f);lineTo(8.5f,10.2f)
        }
        RoadIcon.LeaveRoundabout -> b.outline {
            moveTo(5f,20f);quadTo(2.5f,16f,5f,12f);quadTo(7.5f,8f,12f,9f)
            quadTo(14f,9.5f,15f,11f);lineTo(21f,4f)
            moveTo(15f,4f);lineTo(21f,4f);lineTo(21f,10f)
        }
        RoadIcon.ArrowRight -> b.outline {
            moveTo(3.5f,12f);lineTo(20.5f,12f)
            moveTo(14f,5.5f);lineTo(20.5f,12f);lineTo(14f,18.5f)
        }
        RoadIcon.Calendar -> b.outline {
            moveTo(5.5f,5.5f);lineTo(18.5f,5.5f);quadTo(21f,5.5f,21f,8f);lineTo(21f,18.5f)
            quadTo(21f,21f,18.5f,21f);lineTo(5.5f,21f);quadTo(3f,21f,3f,18.5f);lineTo(3f,8f)
            quadTo(3f,5.5f,5.5f,5.5f);close()
            moveTo(3f,10f);lineTo(21f,10f);moveTo(8f,3f);lineTo(8f,7.5f);moveTo(16f,3f);lineTo(16f,7.5f)
            moveTo(8f,14f);lineTo(8f,17f);moveTo(12f,14f);lineTo(16f,14f)
        }
        RoadIcon.Layers -> b.outline {
            moveTo(12f,3f);lineTo(22f,8f);lineTo(12f,13f);lineTo(2f,8f);close()
            moveTo(2f,12.5f);lineTo(12f,17.5f);lineTo(22f,12.5f)
            moveTo(2f,17f);lineTo(12f,22f);lineTo(22f,17f)
        }
        RoadIcon.Expand -> b.outline {
            moveTo(9f,3.5f);lineTo(3.5f,3.5f);lineTo(3.5f,9f)
            moveTo(15f,3.5f);lineTo(20.5f,3.5f);lineTo(20.5f,9f)
            moveTo(3.5f,15f);lineTo(3.5f,20.5f);lineTo(9f,20.5f)
            moveTo(15f,20.5f);lineTo(20.5f,20.5f);lineTo(20.5f,15f)
        }
        RoadIcon.Collapse -> b.outline {
            moveTo(3.5f,9f);lineTo(9f,9f);lineTo(9f,3.5f)
            moveTo(15f,3.5f);lineTo(15f,9f);lineTo(20.5f,9f)
            moveTo(3.5f,15f);lineTo(9f,15f);lineTo(9f,20.5f)
            moveTo(15f,20.5f);lineTo(15f,15f);lineTo(20.5f,15f)
        }
        RoadIcon.More -> b.solid {circle(5f,12f,1.7f);circle(12f,12f,1.7f);circle(19f,12f,1.7f)}
        RoadIcon.Close -> b.outline {moveTo(6f,6f);lineTo(18f,18f);moveTo(18f,6f);lineTo(6f,18f)}
        RoadIcon.Search -> b.outline {circle(10.3f,10.3f,7.1f);moveTo(15.5f,15.5f);lineTo(21f,21f)}
        RoadIcon.Plus -> b.outline {moveTo(5f,12f);lineTo(19f,12f);moveTo(12f,5f);lineTo(12f,19f)}
        RoadIcon.Minus -> b.outline {moveTo(5f,12f);lineTo(19f,12f)}
        RoadIcon.Info -> {
            b.outline {circle(12f,12f,9f);moveTo(12f,11f);lineTo(12f,17f)}
            b.solid {circle(12f,7.5f,1f)}
        }
        RoadIcon.Battery -> b.outline {
            moveTo(4.5f,7f);lineTo(17.5f,7f);quadTo(19.5f,7f,19.5f,9f);lineTo(19.5f,15f)
            quadTo(19.5f,17f,17.5f,17f);lineTo(4.5f,17f);quadTo(2.5f,17f,2.5f,15f)
            lineTo(2.5f,9f);quadTo(2.5f,7f,4.5f,7f);close()
            moveTo(22f,10f);lineTo(22f,14f)
            moveTo(6f,10f);lineTo(6f,14f);moveTo(9f,10f);lineTo(9f,14f);moveTo(12f,10f);lineTo(12f,14f)
        }
        RoadIcon.Pressure -> b.outline {
            circle(12f,12f,9f)
            moveTo(12f,12f);lineTo(17f,8f)
            moveTo(8f,17f);lineTo(16f,17f)
            moveTo(12f,5.5f);lineTo(12f,6.5f)
            moveTo(5.5f,12f);lineTo(6.5f,12f)
        }
        RoadIcon.Temperature -> {
            b.outline {
                moveTo(9f,13.5f);lineTo(9f,5f);curveTo(9f,1f,15f,1f,15f,5f);lineTo(15f,13.5f)
                curveTo(19.8f,17.1f,16.2f,23.1f,11.1f,21.7f)
                curveTo(7.2f,20.7f,6f,16f,9f,13.5f);close()
                moveTo(12f,7.5f);lineTo(12f,16.5f)
                moveTo(18f,6f);lineTo(20f,6f);moveTo(18f,10f);lineTo(20f,10f)
            }
            b.solid {circle(12f,17.5f,1.5f)}
        }
        RoadIcon.Wind -> b.outline {
            moveTo(3f,8f);lineTo(13f,8f);curveTo(17f,8f,17f,3f,13.5f,3f)
            moveTo(3f,12f);lineTo(18f,12f);curveTo(22f,12f,22f,6f,18.5f,6f)
            moveTo(3f,16f);lineTo(14f,16f);curveTo(18f,16f,18f,21f,14.5f,21f)
        }
        RoadIcon.Sun -> b.outline {
            circle(12f,12f,4f)
            moveTo(12f,2f);lineTo(12f,4f);moveTo(12f,20f);lineTo(12f,22f)
            moveTo(2f,12f);lineTo(4f,12f);moveTo(20f,12f);lineTo(22f,12f)
            moveTo(5f,5f);lineTo(6.5f,6.5f);moveTo(17.5f,17.5f);lineTo(19f,19f)
            moveTo(19f,5f);lineTo(17.5f,6.5f);moveTo(6.5f,17.5f);lineTo(5f,19f)
        }
        RoadIcon.Cloud -> b.outline {cloud()}
        RoadIcon.Rain -> b.outline {
            moveTo(6f,15f);curveTo(2f,15f,2f,9f,6f,9f)
            curveTo(6f,2f,16f,1f,17f,8.5f);curveTo(22f,8f,23f,15f,18f,15f)
            moveTo(8f,17f);lineTo(6.5f,20f);moveTo(13f,17f);lineTo(11.5f,20f)
            moveTo(18f,17f);lineTo(16.5f,20f)
        }
        RoadIcon.Lock,RoadIcon.Unlock -> {
            b.outline {
                moveTo(6f,10f);lineTo(18f,10f);quadTo(20f,10f,20f,12f);lineTo(20f,19f)
                quadTo(20f,21f,18f,21f);lineTo(6f,21f);quadTo(4f,21f,4f,19f);lineTo(4f,12f)
                quadTo(4f,10f,6f,10f);close()
                moveTo(8f,10f);lineTo(8f,6.5f);curveTo(8f,1.5f,16f,1.5f,16f,6.5f)
                if(icon==RoadIcon.Lock)lineTo(16f,10f)
                moveTo(12f,14f);lineTo(12f,17f)
            }
        }
        RoadIcon.Download -> b.outline {
            moveTo(12f,3f);lineTo(12f,15f);moveTo(7f,10f);lineTo(12f,15f);lineTo(17f,10f)
            moveTo(4f,15f);lineTo(4f,19f);quadTo(4f,21f,6f,21f);lineTo(18f,21f)
            quadTo(20f,21f,20f,19f);lineTo(20f,15f)
        }
        RoadIcon.Share -> b.outline {
            moveTo(12f,15f);lineTo(12f,3f);moveTo(7f,8f);lineTo(12f,3f);lineTo(17f,8f)
            moveTo(5f,11f);lineTo(4f,11f);lineTo(4f,19f);quadTo(4f,21f,6f,21f)
            lineTo(18f,21f);quadTo(20f,21f,20f,19f);lineTo(20f,11f);lineTo(19f,11f)
        }
        RoadIcon.Refresh -> b.outline {
            moveTo(20f,9f);curveTo(18.2f,4.8f,13.9f,2.7f,9.8f,4f)
            curveTo(6.4f,5f,4f,8.3f,4f,12f);curveTo(4f,16.4f,7.6f,20f,12f,20f)
            curveTo(15.5f,20f,18.4f,17.8f,19.5f,14.7f)
            moveTo(20f,3.5f);lineTo(20f,9f);lineTo(14.5f,9f)
        }
    }
    return b.build()
}
