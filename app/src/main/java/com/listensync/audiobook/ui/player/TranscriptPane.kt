package com.listensync.audiobook.ui.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.listensync.audiobook.data.asr.BatchTranscriptionState
import com.listensync.audiobook.data.asr.TranscriptionState
import com.listensync.audiobook.data.db.TranscriptSegment
import com.listensync.audiobook.data.db.TranscriptSource
import com.listensync.audiobook.data.db.TranscriptWithSegments
import com.listensync.audiobook.data.novel.NovelTextAligner
import com.listensync.audiobook.data.prefs.AsrEngineChoice
import com.listensync.audiobook.player.PlaybackMath
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

@Composable
fun TranscriptPane(
    transcript: TranscriptWithSegments?,
    state: TranscriptionState?,
    engine: AsrEngineChoice?,
    batchState: BatchTranscriptionState?,
    positionMs: StateFlow<Long>,
    isPlaying: Boolean,
    canSeek: Boolean,
    onGenerate: () -> Unit,
    generatingEnabled: Boolean,
    onCancel: () -> Unit,
    onSettings: () -> Unit,
    onCancelBatch: () -> Unit,
    onDismissBatch: () -> Unit,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val running = (state as? TranscriptionState.Running)?.progress

    Column(modifier.fillMaxSize()) {
        if (batchState != null) {
            BatchProgressCard(
                state = batchState,
                onCancel = onCancelBatch,
                onDismiss = onDismissBatch,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
            )
        }
        if (running != null) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${running.stage} · ${(running.fraction * 100).roundToInt()}%",
                        Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                    )
                    TextButton(onClick = onCancel, enabled = running.stage != "正在取消") { Text("取消") }
                }
                LinearProgressIndicator(progress = { running.fraction }, modifier = Modifier.fillMaxWidth())
            }
        }
        if (state is TranscriptionState.Failed) {
            Text(
                state.message, Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
            )
        }
        if (transcript == null) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (running == null) {
                    Text("本章暂无文稿", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                    if (engine != null) {
                        Text(engine.label, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (engine == AsrEngineChoice.CLOUD) {
                            Text("生成时将本章音频发送到已配置的 API", style = MaterialTheme.typography.bodySmall)
                        }
                        Button(onClick = onGenerate, enabled = generatingEnabled) { Text("生成本章文稿") }
                    }
                    TextButton(onClick = onSettings) { Text("配置识别引擎 / 模型") }
                }
            }
        } else {
            val metadata = transcript.transcript
            if (metadata.sourceType == TranscriptSource.NOVEL_ALIGNED &&
                metadata.alignmentMatchedRatio?.let { it < NovelTextAligner.LOW_MATCH_RATIO } == true
            ) {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "语音匹配度较低，可切换对应小说章节后重新对齐。",
                        Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            TranscriptList(transcript, positionMs, isPlaying, canSeek, onSeek, Modifier.weight(1f))
        }
    }

}

@Composable
private fun TranscriptList(
    transcript: TranscriptWithSegments,
    positionMs: StateFlow<Long>,
    isPlaying: Boolean,
    canSeek: Boolean,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val segments = transcript.segments
    val position = positionMs.collectAsStateWithLifecycle()
    val active by remember(segments, position) {
        derivedStateOf(structuralEqualityPolicy()) { TranscriptSyncMath.activeSegmentIndex(segments, position.value) }
    }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = TranscriptSyncMath.followTargetIndex(active))
    var touching by remember { mutableStateOf(false) }
    var manualScrollToken by remember { mutableIntStateOf(0) }
    var following by rememberSaveable { mutableStateOf(true) }
    val manualScroll = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) {
                    following = false
                    manualScrollToken++
                }
                return Offset.Zero
            }
        }
    }
    // Sentence changes during playback must not restart the idle timer.
    val canReturn = TranscriptSyncMath.shouldAutoReturn(following, isPlaying, active, list.isScrollInProgress)
    LaunchedEffect(canReturn, touching, manualScrollToken) {
        if (canReturn && !touching) {
            delay(TranscriptSyncMath.AUTO_RETURN_IDLE_MS)
            following = true
        }
    }
    LaunchedEffect(active, following, transcript.transcript.updatedAtMs) {
        if (following && active >= 0) {
            val target = TranscriptSyncMath.followTargetIndex(active)
            if (list.firstVisibleItemIndex != target || list.firstVisibleItemScrollOffset != 0) {
                list.animateScrollToItem(target)
            }
        }
    }

    Box(modifier.fillMaxWidth()) {
        LazyColumn(
            Modifier.fillMaxSize().nestedScroll(manualScroll).pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    touching = true
                    try {
                        while (awaitPointerEvent().changes.any { it.pressed }) Unit
                    } finally {
                        touching = false
                    }
                }
            }, state = list,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = if (following) 16.dp else 78.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            itemsIndexed(segments, key = { _, segment -> segment.id }) { index, segment ->
                TranscriptLine(segment, index == active, canSeek) {
                    onSeek(segment.startMs)
                    following = true
                }
            }
        }
        if (!following && active >= 0) {
            ExtendedFloatingActionButton(
                onClick = { following = true },
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 14.dp, bottom = 10.dp),
            ) { Text("回到当前句") }
        }
    }
}


@Composable
private fun TranscriptLine(
    segment: TranscriptSegment,
    highlighted: Boolean,
    canSeek: Boolean,
    onSeek: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val background by animateColorAsState(
        if (highlighted) colors.primaryContainer else colors.surface, label = "文稿当前句背景",
    )
    val foreground by animateColorAsState(
        if (highlighted) colors.onPrimaryContainer else colors.onSurface, label = "文稿当前句文字",
    )
    val timestampColor by animateColorAsState(
        if (highlighted) colors.onPrimaryContainer else colors.onSurfaceVariant, label = "文稿时间戳",
    )
    Surface(
        modifier = Modifier.fillMaxWidth().clickable(enabled = canSeek, onClick = onSeek),
        shape = MaterialTheme.shapes.small,
        color = background,
        contentColor = foreground,
    ) {
        val time = remember(segment.startMs) { PlaybackMath.formatTime(segment.startMs) }
        val padding = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
        if (LocalDensity.current.fontScale >= 1.4f) {
            Column(padding, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(time, style = MaterialTheme.typography.labelMedium, color = timestampColor)
                Text(segment.text, style = MaterialTheme.typography.bodyLarge, lineHeight = 25.sp)
            }
        } else {
            Row(padding, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    time, Modifier.padding(top = 4.dp),
                    style = MaterialTheme.typography.labelMedium, color = timestampColor,
                )
                Text(segment.text, style = MaterialTheme.typography.bodyLarge, lineHeight = 25.sp)
            }
        }
    }
}
