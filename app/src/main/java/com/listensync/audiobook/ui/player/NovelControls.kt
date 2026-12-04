package com.listensync.audiobook.ui.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.listensync.audiobook.R
import com.listensync.audiobook.data.asr.VoiceMatchMode
import com.listensync.audiobook.data.asr.VoiceMatchTaskState
import com.listensync.audiobook.data.db.LinkedNovel
import com.listensync.audiobook.data.db.NovelChapterSummary
import com.listensync.audiobook.data.novel.ChapterMatcher
import com.listensync.audiobook.data.prefs.AsrEngineChoice
import com.listensync.audiobook.ui.theme.ListenSyncSheet
import com.listensync.audiobook.ui.theme.surfaceBorder

@Composable
fun NovelControls(
    link: LinkedNovel?,
    audioId: String,
    durationMs: Long,
    busy: Boolean,
    identifying: Boolean,
    transcriptLabel: String?,
    autoEnabled: Boolean,
    onOpenBatch: () -> Unit,
    onGenerate: (() -> Unit)?,
    onClear: (() -> Unit)?,
    asrEngine: AsrEngineChoice?,
    voiceMatchState: VoiceMatchTaskState?,
    onImport: () -> Unit,
    onBind: (String, Boolean) -> Unit,
    onRematch: () -> Unit,
    onVoiceMatch: (VoiceMatchMode, Boolean) -> Unit,
    onCancelVoiceMatch: () -> Unit,
    onDismissVoiceMatch: () -> Unit,
    onAsrSettings: () -> Unit,
    onRemove: () -> Unit,
    onAlign: (Boolean) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    var picker by rememberSaveable { mutableStateOf(false) }
    var smartMatch by rememberSaveable { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<NovelChange?>(null) }

    var confirmClear by remember { mutableStateOf(false) }
    val bound = remember(link, audioId) { link?.chapters?.firstOrNull { it.mappedAudioChapterId == audioId } }
    val matchingVoice = voiceMatchState?.running == true
    val manualMatchingVoice = matchingVoice && voiceMatchState?.automatic == false
    val alignmentReady = bound != null && !busy && !identifying && !matchingVoice
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = surfaceBorder(),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(
                Modifier.weight(1f).clickable(enabled = !busy && !matchingVoice, role = Role.Button) {
                    if (link == null) onImport() else picker = true
                }.padding(horizontal = 8.dp, vertical = 5.dp),
            ) {
                Text(
                    bound?.title ?: when {
                        busy -> "正在读取小说…"
                        link != null -> "未绑定小说章节"
                        else -> "导入对应小说"
                    },
                    style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    transcriptLabel ?: link?.novel?.title ?: "TXT / EPUB",
                    style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onOpenBatch, contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text(if (autoEnabled) "批量·自动" else "批量 / 自动", maxLines = 1)
            }
            Box {
                IconButton(onClick = { menu = true }, enabled = !busy) {
                    Icon(painterResource(R.drawable.ic_more), "文稿与小说选项")
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (link != null) {
                        DropdownMenuItem(
                            text = { Text("切换小说章节") }, enabled = !matchingVoice,
                            onClick = { menu = false; picker = true },
                        )
                        DropdownMenuItem(
                            text = { Text("智能匹配章节") }, enabled = !manualMatchingVoice,
                            onClick = { menu = false; smartMatch = true },
                        )
                        if (bound != null) {
                            DropdownMenuItem(
                                text = { Text("语音精准对齐") }, enabled = alignmentReady,
                                onClick = { menu = false; onAlign(true) },
                            )
                            DropdownMenuItem(
                                text = { Text("快速估算同步") }, enabled = alignmentReady && durationMs > 0,
                                onClick = { menu = false; onAlign(false) },
                            )
                        }
                        HorizontalDivider()
                    }
                    if (transcriptLabel != null) {
                        DropdownMenuItem(
                            text = { Text(if (asrEngine == AsrEngineChoice.CLOUD) "用云端识别生成文稿" else "用语音识别生成文稿") },
                            enabled = !identifying && !matchingVoice && onGenerate != null,
                            onClick = { menu = false; onGenerate?.invoke() },
                        )
                        DropdownMenuItem(
                            text = { Text("清空本章文稿") },
                            enabled = !identifying && !matchingVoice && onClear != null,
                            onClick = { menu = false; confirmClear = true },
                        )
                    }
                    DropdownMenuItem(text = { Text("识别引擎 / 模型") }, onClick = {
                        menu = false
                        onAsrSettings()
                    })
                    if (link != null) {
                        DropdownMenuItem(text = { Text("重新导入小说") }, enabled = !matchingVoice, onClick = {
                            menu = false
                            confirm = NovelChange.REPLACE
                        })
                        DropdownMenuItem(text = { Text("移除小说") }, enabled = !matchingVoice, onClick = {
                            menu = false
                            confirm = NovelChange.REMOVE
                        })
                    }
                }
            }
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空本章文稿？") },
            confirmButton = { TextButton(onClick = { confirmClear = false; onClear?.invoke() }) { Text("清空") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } },
        )
    }
    if (voiceMatchState != null) {
        VoiceMatchProgressCard(
            state = voiceMatchState,
            onCancel = onCancelVoiceMatch,
            onDismiss = onDismissVoiceMatch,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
        )
    }
    if (link != null && smartMatch) {
        NovelSmartMatchSheet(
            asrEngine = asrEngine,
            busy = busy || manualMatchingVoice,
            onQuickMatch = {
                smartMatch = false
                onRematch()
            },
            onVoiceMatch = { mode, cascade ->
                smartMatch = false
                onVoiceMatch(mode, cascade)
            },
            onAsrSettings = {
                smartMatch = false
                onAsrSettings()
            },
            onDismiss = { smartMatch = false },
        )
    }
    if (link != null && picker) {
        NovelChapterPicker(link.chapters, audioId, onDismiss = { picker = false }, onPick = { selected, cascade ->
            picker = false
            onBind(selected.id, cascade)
        })
    }
    if (link != null) confirm?.let { change ->
        val replace = change == NovelChange.REPLACE
        val action = if (replace) "重新导入" else "移除"
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("$action《${link.novel.title}》？") },
            text = {
                Text(if (replace) "新小说导入成功后将替换当前章节绑定和小说文稿。"
                    else "小说关联和由它生成的文稿将被移除。")
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    if (replace) onImport() else onRemove()
                }) { Text(action) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("取消") } },
        )
    }
}

private enum class NovelChange { REPLACE, REMOVE }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NovelSmartMatchSheet(
    asrEngine: AsrEngineChoice?,
    busy: Boolean,
    onQuickMatch: () -> Unit,
    onVoiceMatch: (VoiceMatchMode, Boolean) -> Unit,
    onAsrSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedMode by rememberSaveable { mutableStateOf(VoiceMatchMode.ANCHOR_BOOK) }
    var cascadeCurrent by rememberSaveable { mutableStateOf(true) }

    ListenSyncSheet(onDismiss) {
        LazyColumn(
            Modifier.fillMaxWidth().heightIn(max = 580.dp),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Text("智能匹配小说章节", style = MaterialTheme.typography.titleLarge)
                Text(
                    "可按章节标题快速匹配，或通过语音识别实际朗读内容进行精准匹配。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                HorizontalDivider()
                Text("快速匹配（按标题与章号）", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 6.dp))
                Text(
                    "即时生效，适合音频文件名与小说章节标题一致或存在规律偏移的情况。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = onQuickMatch,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                ) {
                    Text("立即按标题与章号匹配")
                }
            }
            item {
                HorizontalDivider()
                Text("语音识别精准匹配（较慢但更精准）", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 6.dp))
                Text(
                    "截取前约 75 秒语音通过识别引擎（${asrEngine?.label ?: "未配置"}）转写后在小说正文中比对定位，可无视文件名差异与前置目录。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    for (mode in VoiceMatchMode.entries) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { selectedMode = mode }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = selectedMode == mode,
                                onClick = { selectedMode = mode },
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
                    if (selectedMode == VoiceMatchMode.CURRENT_CHAPTER) {
                        Row(
                            Modifier.fillMaxWidth().padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("匹配后顺延绑定后续章节", style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    "当前集定位成功后，自动按顺序匹配之后的小说章节",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(checked = cascadeCurrent, onCheckedChange = { cascadeCurrent = it })
                        }
                    }
                }
            }
            item {
                Button(
                    onClick = { onVoiceMatch(selectedMode, cascadeCurrent) },
                    enabled = !busy && asrEngine != null,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("开始语音精准匹配")
                }
                TextButton(
                    onClick = onAsrSettings,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("配置识别引擎 / 模型")
                }
            }
        }
    }
}

@Composable
private fun VoiceMatchProgressCard(
    state: VoiceMatchTaskState,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (state.automatic) {
        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.secondaryContainer,
        ) {
            Row(Modifier.padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (state.running) "正在自动语音匹配小说章节" else state.lastError.orEmpty(),
                    Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                )
                TextButton(onClick = if (state.running) onCancel else onDismiss) {
                    Text(if (state.running) "取消" else "关闭")
                }
            }
        }
        return
    }
    val progress = if (state.total > 0) state.processed.toFloat() / state.total else 0f
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (state.running) "${state.mode.label} · ${state.processed}/${state.total}"
                    else "${state.mode.label}已结束",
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
                        "正在识别：$it",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
            state.lastMatchedLabel?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NovelChapterPicker(
    chapters: List<NovelChapterSummary>,
    audioId: String,
    onDismiss: () -> Unit,
    onPick: (NovelChapterSummary, Boolean) -> Unit,
) {
    var search by rememberSaveable { mutableStateOf("") }
    var cascadeFollowing by rememberSaveable { mutableStateOf(false) }
    val filtered = remember(chapters, search) {
        if (search.isBlank()) chapters else chapters.filter { ChapterMatcher.matchesQuery(it, search) }
    }
    val selectedIndex = remember(filtered, audioId) {
        filtered.indexOfFirst { it.mappedAudioChapterId == audioId }.let { (it - 1).coerceAtLeast(0) }
    }
    val list = rememberLazyListState(selectedIndex)
    LaunchedEffect(search, selectedIndex) {
        if (filtered.isNotEmpty()) list.scrollToItem(if (search.isBlank()) selectedIndex else 0)
    }
    ListenSyncSheet(onDismiss) {
        Text("选择对应小说章节", Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            label = { Text("按章节号或标题搜索") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text("同时顺延匹配后续章节", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "从本章起按顺序把后续音频一并绑定到后续小说章节",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = cascadeFollowing, onCheckedChange = { cascadeFollowing = it })
        }
        if (filtered.isEmpty()) {
            Text("没有匹配的小说章节", Modifier.padding(horizontal = 20.dp, vertical = 16.dp))
        } else {
            LazyColumn(
                Modifier.fillMaxWidth().heightIn(max = 440.dp),
                state = list,
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                items(filtered, key = NovelChapterSummary::id) { chapter ->
                    val selected = chapter.mappedAudioChapterId == audioId
                    ListItem(
                        headlineContent = { Text(chapter.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        supportingContent = {
                            Text(
                                when {
                                    selected -> "当前绑定"
                                    chapter.mappedAudioChapterId != null -> "已绑定其他音频 · 选择后移到本章"
                                    else -> "小说目录第 ${chapter.ordinal + 1} 项"
                                },
                            )
                        },
                        trailingContent = {
                            if (selected) Icon(painterResource(R.drawable.ic_check), "当前绑定")
                        },
                        colors = ListItemDefaults.colors(
                            containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceContainer,
                        ),
                        modifier = Modifier.clickable { onPick(chapter, cascadeFollowing) },
                    )
                }
            }
        }
    }
}
