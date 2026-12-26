package cn.roadmeter

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Host reserves its slot outside the primary data cells. Message updates never open another app. */
@Composable internal fun RideMessageStrip(modifier:Modifier=Modifier,locked:Boolean=false) {
    val current by RideMessages.current.collectAsState()
    AnimatedContent(targetState = current, contentKey = { it != null }, modifier = modifier,
        transitionSpec = { (fadeIn(tween(RoadMotion.feedback)) togetherWith fadeOut(tween(RoadMotion.exit))).using(null) },
        label = "骑行消息") { message ->
        if (message != null) {
            Row(Modifier.fillMaxWidth().height(48.dp).clip(RoadShape.control).background(rc.surface).padding(start=12.dp,end=if(locked)12.dp else 0.dp),
                verticalAlignment=Alignment.CenterVertically) {
                val heading=message.appName + if(message.count>1) "（${message.count}）" else ""
                Text(listOf(heading,message.title,message.text).filter {it.isNotBlank()}.joinToString(" · "),
                    modifier=Modifier.weight(1f),color=rc.ink,fontSize=14.sp,fontWeight=FontWeight.Medium,
                    maxLines=1,overflow=TextOverflow.Ellipsis)
                if(!locked) IconButton(onClick={RideMessages.clear()},modifier=Modifier.size(48.dp)) {
                    RoadSymbol(RoadIcon.Close,rc.muted,Modifier.size(18.dp),contentDescription="收起消息提示")
                }
            }
        }
    }
}
