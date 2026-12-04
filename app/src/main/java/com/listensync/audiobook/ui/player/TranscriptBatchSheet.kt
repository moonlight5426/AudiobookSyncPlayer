package com.listensync.audiobook.ui.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.listensync.audiobook.data.asr.BatchScope
import com.listensync.audiobook.data.asr.BatchTranscriptMode
import com.listensync.audiobook.data.asr.BatchTranscriptionState
import com.listensync.audiobook.data.asr.TranscriptBatchPlanner
import com.listensync.audiobook.data.db.Chapter
import com.listensync.audiobook.data.prefs.AsrSettings
import com.listensync.audiobook.data.prefs.AutoTranscriptMode
import com.listensync.audiobook.ui.theme.ListenSyncSheet

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TranscriptBatchSheet(
    chapters: List<Chapter>,
    currentChapterId: String?,
    hasNovel: Boolean,
    asrSettings: AsrSettings?,
    batchState: BatchTranscriptionState?,
    onAutoOptionsChange: (AutoTranscriptMode?, Boolean?, Boolean?, Boolean?) -> Unit,
    onStartBatch: (BatchScope, BatchTranscriptMode, Boolean) -> Unit,
    onCancelBatch: () -> Unit,
    onDismissBatch: () -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedScope by rememberSaveable { mutableStateOf(BatchScope.FROM_CURRENT) }
    var skipExisting by rememberSaveable { mutableStateOf(true) }
    val selectedChapters = remember(chapters, currentChapterId, selectedScope) {
        TranscriptBatchPlanner.selectChapters(chapters, currentChapterId, selectedScope)
    }
    val currentMode = asrSettings?.autoMode ?: AutoTranscriptMode.OFF
    val preloadNext = asrSettings?.autoPreloadNext == true
    val batchRunning = batchState?.running == true

    ListenSyncSheet(onDismiss) {
        LazyColumn(
            Modifier.fillMaxWidth().heightIn(max = 620.dp),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Text("批量与自动文稿", style = MaterialTheme.typography.titleLarge)
                Text(
                    "可设置在播放时自动生成或对齐文稿，或对多个章节批量处理。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            item {
                HorizontalDivider()
                Text("播放时自动处理", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 6.dp))
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    for (mode in AutoTranscriptMode.entries) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable(enabled = asrSettings != null) {
                                    onAutoOptionsChange(mode, null, null, null)
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = currentMode == mode,
                                enabled = asrSettings != null,
                                onClick = { onAutoOptionsChange(mode, null, null, null) },
                            )
                            Column(Modifier.weight(1f).padding(start = 4.dp)) {
                                Text(mode.label, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    mode.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    AutoVoiceMatchOptions(
                        enabled = asrSettings != null,
                        voiceMatch = asrSettings?.autoVoiceMatchChapter == true,
                        cascade = asrSettings?.autoVoiceMatchCascade ?: true,
                        engine = asrSettings?.engine,
                        onVoiceMatchChange = { onAutoOptionsChange(null, null, it, null) },
                        onCascadeChange = { onAutoOptionsChange(null, null, null, it) },
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("同时预生成下一集文稿", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "在播放当前集时提前处理下一集，切集即可同步查看",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = preloadNext,
                            enabled = asrSettings != null && currentMode != AutoTranscriptMode.OFF,
                            onCheckedChange = { onAutoOptionsChange(null, it, null, null) },
                        )
                    }
                }
            }

            item {
                HorizontalDivider()
                Text("批量处理章节", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 6.dp))
                FlowRow(
                    Modifier.fillMaxWidth().padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for (scope in BatchScope.entries) {
                        FilterChip(
                            selected = selectedScope == scope,
                            onClick = { selectedScope = scope },
                            enabled = !batchRunning,
                            label = { Text(scope.label) },
                        )
                    }
                }
                Text(
                    "已选范围：共 ${selectedChapters.size} 集",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("跳过已有同类文稿", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "关闭后将重新生成或重新对齐所选范围内的全部章节",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = skipExisting,
                        enabled = !batchRunning,
                        onCheckedChange = { skipExisting = it },
                    )
                }
            }

            if (batchState != null) {
                item {
                    BatchProgressCard(
                        state = batchState,
                        onCancel = onCancelBatch,
                        onDismiss = onDismissBatch,
                    )
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            onStartBatch(selectedScope, BatchTranscriptMode.ASR_GENERATE, skipExisting)
                        },
                        enabled = !batchRunning && selectedChapters.isNotEmpty() && asrSettings != null,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("批量语音生成文稿（${asrSettings?.engine?.label ?: "未配置"}）")
                    }
                    Button(
                        onClick = {
                            onStartBatch(selectedScope, BatchTranscriptMode.NOVEL_PRECISE, skipExisting)
                        },
                        enabled = !batchRunning && hasNovel && selectedChapters.isNotEmpty() && asrSettings != null,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("批量语音精准对齐（小说原文）")
                    }
                    OutlinedButton(
                        onClick = {
                            onStartBatch(selectedScope, BatchTranscriptMode.NOVEL_ESTIMATE, skipExisting)
                        },
                        enabled = !batchRunning && hasNovel && selectedChapters.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("批量快速估算同步（小说原文）")
                    }
                    if (!hasNovel) {
                        Text(
                            "提示：导入对应小说后，可批量进行「语音精准对齐」或「快速估算同步」。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun BatchProgressCard(
    state: BatchTranscriptionState,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val progress = if (state.total > 0) state.processed.toFloat() / state.total else 0f
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (state.running) "批量${state.mode.label} · ${state.processed}/${state.total}"
                    else "批量${state.mode.label}已结束",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                if (state.running) {
                    TextButton(onClick = onCancel) { Text("取消") }
                } else {
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }
            }
            if (state.running) {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                state.currentChapterTitle?.let {
                    Text(
                        "正在处理：$it",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
            Text(
                "完成 ${state.completed} · 跳过 ${state.skipped} · 失败 ${state.failed}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            state.lastError?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
