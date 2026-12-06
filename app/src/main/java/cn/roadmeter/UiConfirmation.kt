package cn.roadmeter

import androidx.compose.animation.*
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog

/** Finish the exit before dispatching an action that removes this screen. */
@Composable internal fun RoadConfirmation(
    title: String, message: String, confirm: String, cancel: String = "取消",
    destructive: Boolean = false, onDismiss: () -> Unit, onConfirm: () -> Unit
) {
    val visibility = remember { MutableTransitionState(false).apply { targetState = true } }
    var pending by remember { mutableStateOf<Boolean?>(null) }
    val confirmAction by rememberUpdatedState(onConfirm)
    val cancelAction by rememberUpdatedState(onDismiss)
    fun close(accepted: Boolean) {
        if (pending != null) return
        pending = accepted
        visibility.targetState = false
    }
    LaunchedEffect(visibility.isIdle, visibility.currentState, pending) {
        if (visibility.isIdle && !visibility.currentState) {
            when (pending) { true -> confirmAction(); false -> cancelAction(); null -> Unit }
        }
    }
    Dialog(onDismissRequest = { close(false) }) {
        AnimatedVisibility(visibleState = visibility,
            enter = fadeIn(tween(RoadMotion.page)) + scaleIn(tween(RoadMotion.settle), initialScale = .97f),
            exit = fadeOut(tween(RoadMotion.exit)) + scaleOut(tween(RoadMotion.exit), targetScale = .985f)) {
            Surface(modifier = Modifier.widthIn(max = 400.dp).fillMaxWidth().semantics { paneTitle = title },
                shape = RoadShape.card, color = rc.surface) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(22.dp)) {
                    Text(title, color = rc.ink, fontSize = 21.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    Text(message, color = rc.muted, fontSize = 15.sp, lineHeight = 22.sp)
                    Spacer(Modifier.height(18.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { close(false) }, modifier = Modifier.weight(1f).heightIn(min=48.dp),
                            shape = RoadShape.control) { Text(cancel, color = rc.ink) }
                        Button(onClick = { close(true) }, modifier = Modifier.weight(1f).heightIn(min=48.dp),
                            shape = RoadShape.control, colors = if (destructive) ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer) else ButtonDefaults.buttonColors()) {
                            Text(confirm)
                        }
                    }
                }
            }
        }
    }
}
