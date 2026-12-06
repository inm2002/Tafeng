package cn.roadmeter

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.IconButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Drag mutations are synchronous. Only release/anchor selection starts an animation coroutine. */
private class HistorySheetMotion(initialGeometry:HistorySheetGeometry,initial:HistorySheetAnchor,
    private val scope:CoroutineScope,private val onSettled:(HistorySheetAnchor)->Unit) {
    var geometry=initialGeometry
        private set
    var offset by mutableFloatStateOf(initialGeometry.offset(initial))
        private set
    var anchor by mutableStateOf(initial)
        private set
    private var motion:Job?=null
    fun stop() {motion?.cancel();motion=null}
    fun resize(next:HistorySheetGeometry) {
        if(next==geometry)return
        stop();geometry=next;offset=next.offset(anchor)
    }
    fun drag(delta:Float):Float {
        if(delta==0f)return 0f
        stop()
        val consumed=geometry.consume(offset,delta)
        offset=geometry.clamp(offset+consumed)
        // Nested scrolling can reach an exact boundary and hand the remaining fling to the list.
        // Commit that anchor now; otherwise no settle animation runs to save it or update map insets.
        val boundary=when(offset) {
            0f->HistorySheetAnchor.DATA
            geometry.maximumOffset->HistorySheetAnchor.MAP
            else->null
        }
        if(boundary!=null && anchor!=boundary) {anchor=boundary;onSettled(boundary)}
        return consumed
    }
    fun moveTo(target:HistorySheetAnchor):Job {
        stop()
        return scope.launch {
            animate(offset,geometry.offset(target),animationSpec=tween(RoadMotion.settle,easing=FastOutSlowInEasing)) {value,_->
                offset=geometry.clamp(value)
            }
            anchor=target;onSettled(target)
        }.also {motion=it}
    }
    suspend fun settle(velocity:Float,threshold:Float) {
        moveTo(geometry.target(offset,velocity,threshold)).join()
    }
}

/** A single interactive map behind a nested-scrolling, three-anchor continuous report. */
@Composable internal fun HistoryMapSheet(rideId:Long,hasRoute:Boolean,listState:LazyListState,
    initialData:Boolean,active:Boolean,title:String,
    map:@Composable (bottomObscuredFraction:Float,active:Boolean)->Unit,
    content:LazyListScope.()->Unit) {
    var savedAnchor by rememberSaveable(rideId) {
        mutableStateOf((if(initialData || !hasRoute)HistorySheetAnchor.DATA else HistorySheetAnchor.OVERVIEW).name)
    }
    val scope=rememberCoroutineScope()
    val density=LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val geometry=with(density) {HistorySheetGeometry(maxHeight.toPx().coerceAtLeast(1f),64.dp.toPx())}
        val initial=HistorySheetAnchor.valueOf(savedAnchor)
        val motion=remember(rideId) {HistorySheetMotion(geometry,initial,scope) {savedAnchor=it.name}}
        SideEffect {motion.resize(geometry)}
        DisposableEffect(motion) {onDispose {motion.stop()}}
        val visible by remember(motion) {derivedStateOf {motion.offset>1f}}
        val atListTop by remember(listState) {derivedStateOf {
            listState.firstVisibleItemIndex==0 && listState.firstVisibleItemScrollOffset==0
        }}
        val currentAtTop=rememberUpdatedState(atListTop)
        val threshold=with(density) {700.dp.toPx()}
        val currentThreshold=rememberUpdatedState(threshold)
        val connection=remember(motion,hasRoute) {object:NestedScrollConnection {
            override fun onPreScroll(available:Offset,source:NestedScrollSource):Offset {
                if(!hasRoute)return Offset.Zero
                val expand=available.y<0f && motion.offset>0f
                val collapse=available.y>0f && currentAtTop.value
                return if(expand || collapse)Offset(0f,motion.drag(available.y)) else Offset.Zero
            }
            override fun onPostScroll(consumed:Offset,available:Offset,source:NestedScrollSource):Offset {
                if(!hasRoute || available.y<=0f)return Offset.Zero
                return Offset(0f,motion.drag(available.y))
            }
            override suspend fun onPreFling(available:Velocity):Velocity {
                if(!hasRoute)return Velocity.Zero
                val between=motion.offset>1f && motion.offset<motion.geometry.maximumOffset-1f
                val canExpand=available.y<0f && motion.offset>1f
                val canCollapse=available.y>0f && currentAtTop.value && motion.offset<motion.geometry.maximumOffset-1f
                return if(between || canExpand || canCollapse) {
                    motion.settle(available.y,currentThreshold.value)
                    Velocity(0f,available.y)
                } else Velocity.Zero
            }
            override suspend fun onPostFling(consumed:Velocity,available:Velocity):Velocity {
                if(!hasRoute)return Velocity.Zero
                if(motion.offset>1f && motion.offset<motion.geometry.maximumOffset-1f) {
                    motion.settle(available.y,currentThreshold.value)
                    return Velocity(0f,available.y)
                }
                return Velocity.Zero
            }
        }}
        var mapCreated by remember(rideId) { mutableStateOf(false) }
        LaunchedEffect(rideId,active,visible,hasRoute) {
            if(!mapCreated && hasRoute && active && visible) {
                // Give the summary its first frame before constructing an interactive WebView.
                withFrameNanos { }
                mapCreated=true
            }
        }
        if(hasRoute && mapCreated) map(geometry.obscuredFraction(motion.anchor),active && visible)
        val sheetShape=remember {RoadShape.sheet.copy(bottomStart=CornerSize(0.dp),bottomEnd=CornerSize(0.dp))}
        // Measure the list to the exposed part of the sheet so its last item stays reachable.
        Surface(Modifier.align(Alignment.BottomCenter).fillMaxWidth().layout { measurable, constraints ->
            val height = (constraints.maxHeight - motion.offset.roundToInt()).coerceIn(0, constraints.maxHeight)
            val sheet = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
            layout(sheet.width, sheet.height) { sheet.placeRelative(0, 0) }
        }
            .nestedScroll(connection),shape=if(visible)sheetShape else RectangleShape,color=rc.bg,shadowElevation=if(hasRoute && visible)4.dp else 0.dp) {
            Column(Modifier.fillMaxSize()) {
                if(hasRoute) {
                    val drag=rememberDraggableState {motion.drag(it)}
                    Column(Modifier.fillMaxWidth().background(rc.surface)
                        .draggable(drag,Orientation.Vertical,onDragStarted={motion.stop()},onDragStopped={motion.settle(it,threshold)})
                        .semantics {
                            contentDescription="上下拖动骑行数据面板"
                            stateDescription=motion.anchor.title
                        },horizontalAlignment=Alignment.CenterHorizontally) {
                        Box(Modifier.fillMaxWidth().height(16.dp),contentAlignment=Alignment.Center) {
                            Box(Modifier.width(30.dp).height(4.dp).clip(RoadShape.small).background(rc.line))
                        }
                        Row(Modifier.fillMaxWidth().height(48.dp).padding(start=18.dp,end=8.dp),
                            verticalAlignment=Alignment.CenterVertically) {
                            Text(title,Modifier.weight(1f),color=rc.ink,fontSize=16.sp,
                                fontWeight=FontWeight.SemiBold,maxLines=2,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            fun moveTo(target:HistorySheetAnchor) {
                                scope.launch {
                                    if(target!=HistorySheetAnchor.DATA)listState.scrollToItem(0)
                                    motion.moveTo(target)
                                }
                            }
                            val above=if(motion.anchor==HistorySheetAnchor.MAP)HistorySheetAnchor.OVERVIEW else HistorySheetAnchor.DATA
                            val below=if(motion.anchor==HistorySheetAnchor.DATA)HistorySheetAnchor.OVERVIEW else HistorySheetAnchor.MAP
                            IconButton(enabled=motion.anchor!=HistorySheetAnchor.DATA,onClick={moveTo(above)}) {
                                RoadSymbol(RoadIcon.ChevronUp,if(motion.anchor==HistorySheetAnchor.DATA)rc.line else rc.green,
                                    Modifier.size(20.dp),contentDescription="展开骑行数据")
                            }
                            IconButton(enabled=motion.anchor!=HistorySheetAnchor.MAP,onClick={moveTo(below)}) {
                                RoadSymbol(RoadIcon.ChevronDown,if(motion.anchor==HistorySheetAnchor.MAP)rc.line else rc.green,
                                    Modifier.size(20.dp),contentDescription="展开骑行地图")
                            }
                        }
                    }
                    androidx.compose.material3.HorizontalDivider(color = rc.line)
                }
                LazyColumn(state=listState,modifier=Modifier.weight(1f).fillMaxWidth(),
                    contentPadding=PaddingValues(start=18.dp,top=12.dp,end=18.dp,bottom=28.dp),
                    verticalArrangement=Arrangement.spacedBy(16.dp),content=content)
            }
        }
    }
}
