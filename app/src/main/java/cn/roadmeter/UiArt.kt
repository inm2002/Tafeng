package cn.roadmeter

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

@Composable internal fun BikeIllustration(modifier:Modifier) {
    Image(painterResource(R.drawable.bike_profile),contentDescription=null,modifier=modifier,
        colorFilter=if(rc.dark)ColorFilter.tint(rc.ink.copy(alpha=.24f),BlendMode.SrcAtop) else null)
}

@Composable internal fun NavIcon(index:Int,active:Boolean) {
    val selection=animateFloatAsState(if(active)1f else 0f,tween(RoadMotion.feedback),label="底栏选中")
    val highlight=rc.accent
    Box(Modifier.size(52.dp,28.dp).drawBehind {
        val amount=selection.value
        val width=15.dp.toPx()*amount
        if(amount>0f)drawRoundRect(highlight,Offset((size.width-width)/2,0f),Size(width,2.dp.toPx()),
            CornerRadius(1.dp.toPx()),alpha=amount)
    },contentAlignment=Alignment.BottomCenter) {
        RoadSymbol(when(index) {
            0 -> RoadIcon.Speed
            1 -> RoadIcon.Bluetooth
            2 -> RoadIcon.History
            else -> RoadIcon.Settings
        },color=if(active) rc.ink else rc.muted,modifier=Modifier.size(21.dp))
    }
}
@Composable internal fun Sparkline(values:List<Double>,modifier:Modifier) {
    val color=rc.green
    Canvas(modifier) {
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
