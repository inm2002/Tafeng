package cn.roadmeter

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

@Composable internal fun RideContours(m:Modifier) {
    Canvas(m) {
        val w=size.width;val h=size.height
        for(i in -6..8) {
            val d=i*0.047f
            val p=Path().apply {
                moveTo(w*(.39f+d),h*(-.12f))
                cubicTo(w*(.24f+d),h*.14f,w*(.60f+d),h*.16f,w*(.62f+d),h*.36f)
                cubicTo(w*(.65f+d),h*.61f,w*(.97f+d),h*.48f,w*(.92f+d),h*1.12f)
            }
            drawPath(p,Color(0xFFA6B8C3).copy(alpha=if(i%4==0).29f else .13f),style=Stroke(1.dp.toPx()))
        }
        val road=Path().apply {
            moveTo(w*.77f,-h*.03f)
            cubicTo(w*.81f,h*.03f,w*.68f,h*.12f,w*.73f,h*.19f)
            cubicTo(w*.78f,h*.25f,w*.89f,h*.14f,w*.91f,h*.21f)
            cubicTo(w*.93f,h*.29f,w*.74f,h*.28f,w*.75f,h*.36f)
            cubicTo(w*.75f,h*.45f,w*.94f,h*.42f,w*1.03f,h*.55f)
        }
        drawPath(road,Color(0xFFFF875D).copy(alpha=.9f),style=Stroke(2.5.dp.toPx(),cap=StrokeCap.Round))
    }
}
@Composable internal fun NavIcon(index:Int,active:Boolean) {
    val selection=animateFloatAsState(if(active)1f else 0f,tween(145),label="底栏选中")
    val highlight=rc.green.copy(alpha=if(rc.dark).17f else .10f)
    Box(Modifier.size(52.dp,28.dp).drawBehind {
        val amount=selection.value
        val width=size.width*(.62f+.38f*amount)
        if(amount>0f)drawRoundRect(highlight,Offset((size.width-width)/2,0f),Size(width,size.height),
            CornerRadius(size.height/2),alpha=amount)
    },contentAlignment=Alignment.Center) {
        RoadSymbol(when(index) {
            0 -> RoadIcon.Speed
            1 -> RoadIcon.Bluetooth
            2 -> RoadIcon.History
            else -> RoadIcon.Settings
        },color=if(active) rc.green else rc.muted)
    }
}
@Composable internal fun Sparkline(values:List<Double>,m:Modifier) {
    val color=rc.green
    Canvas(m) {
        val low=values.minOrNull() ?: return@Canvas
        val high=values.maxOrNull() ?: return@Canvas
        val path=Path()
        for((i,v) in values.withIndex()) {
            val x=size.width*i/(values.size-1).coerceAtLeast(1)
            val y=if(high==low) size.height/2 else (size.height*(1-(v-low)/(high-low))).toFloat()
            if(i==0)path.moveTo(x,y) else path.lineTo(x,y)
        }
        drawPath(path,color,style=Stroke(2.dp.toPx(),cap=StrokeCap.Round))
    }
}

