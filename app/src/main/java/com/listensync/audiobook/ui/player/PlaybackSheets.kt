package com.listensync.audiobook.ui.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.listensync.audiobook.R
import com.listensync.audiobook.data.db.Chapter
import com.listensync.audiobook.player.PlaybackMath
import com.listensync.audiobook.ui.theme.ListenSyncSheet

@Composable
internal fun SpeedDialog(speed: Float, onChange: (Float) -> Unit, onDismiss: () -> Unit) {
    var selected by remember { mutableFloatStateOf(speed) }
    LaunchedEffect(speed) { selected = speed }
    fun apply(value: Float) {
        selected = value
        onChange(value)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("播放倍速") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = { apply(PlaybackMath.stepSpeed(selected, -1)) },
                        enabled = selected > PlaybackMath.MIN_SPEED,
                    ) { Text("−0.05") }
                    Text(PlaybackMath.formatSpeed(selected), style = MaterialTheme.typography.titleLarge)
                    TextButton(
                        onClick = { apply(PlaybackMath.stepSpeed(selected, 1)) },
                        enabled = selected < PlaybackMath.MAX_SPEED,
                    ) { Text("+0.05") }
                }
                for (row in PlaybackMath.speedPresets.chunked(3)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (preset in row) {
                            FilterChip(
                                selected = selected == preset,
                                onClick = { apply(preset) },
                                label = { Text(PlaybackMath.formatSpeed(preset)) },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChapterSheet(
    chapters: List<Chapter>,
    currentChapter: String?,
    canSelect: Boolean,
    onDismiss: () -> Unit,
    onSelect: (Int) -> Unit,
) {
    val nearCurrent = remember(chapters, currentChapter) {
        (chapters.indexOfFirst { it.id == currentChapter } - 1).coerceAtLeast(0)
    }
    val list = rememberLazyListState(nearCurrent)
    LaunchedEffect(nearCurrent) { list.scrollToItem(nearCurrent) }
    ListenSyncSheet(onDismiss) {
        Text("章节 · ${chapters.size}", Modifier.padding(horizontal = 24.dp, vertical = 6.dp), style = MaterialTheme.typography.titleLarge)
        LazyColumn(
            Modifier.fillMaxWidth().heightIn(max = 560.dp),
            state = list,
            contentPadding = PaddingValues(bottom = 20.dp),
        ) {
            items(chapters, key = Chapter::id) { chapter ->
                val current = chapter.id == currentChapter
                ListItem(
                    headlineContent = { Text(chapter.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        val time = chapter.durationMs.takeIf { it > 0 }?.let(PlaybackMath::formatTime)
                        Text("第 ${chapter.ordinal + 1} 章" + (time?.let { " · $it" } ?: ""),
                            style = MaterialTheme.typography.bodySmall)
                    },
                    trailingContent = {
                        if (current) Icon(painterResource(R.drawable.ic_check), "当前章节")
                    },
                    colors = ListItemDefaults.colors(
                        containerColor = if (current) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceContainer,
                    ),
                    modifier = Modifier.clickable(enabled = canSelect) { onSelect(chapter.ordinal) },
                )
            }
        }
    }
}
