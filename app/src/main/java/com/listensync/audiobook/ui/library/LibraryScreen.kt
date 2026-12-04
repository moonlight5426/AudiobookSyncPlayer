package com.listensync.audiobook.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.listensync.audiobook.R
import com.listensync.audiobook.data.db.ShelfBook
import com.listensync.audiobook.player.PlaybackMath
import com.listensync.audiobook.player.PlaybackState
import com.listensync.audiobook.ui.CoverArt
import com.listensync.audiobook.ui.player.PLAYBACK_GUIDE
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.listensync.audiobook.ui.theme.surfaceBorder
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.StateFlow

@Composable
fun LibraryScreen(
    books: List<ShelfBook>?,
    playback: PlaybackState,
    positionMs: StateFlow<Long>,
    busy: Boolean,
    cover: (String) -> File,
    onImport: () -> Unit,
    onOpen: (String) -> Unit,
    onDelete: (String) -> Unit,
    onToggle: (String) -> Unit,
    onPlaybackGuide: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var deleteTarget by remember { mutableStateOf<ShelfBook?>(null) }
    var showMenu by remember { mutableStateOf(false) }
    val currentBook = books?.firstOrNull { it.book.id == playback.bookId }

    Column(modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(
            Modifier.widthIn(max = 720.dp).fillMaxWidth().weight(1f),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(start = 24.dp, end = 20.dp, top = 12.dp, bottom = 20.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("我的书架", Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!books.isNullOrEmpty()) ImportButton(busy, onImport)
                    Box {
                        IconButton(onClick = { showMenu = true }) {
                            Icon(painterResource(R.drawable.ic_more), "书架设置")
                        }
                        DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                            DropdownMenuItem(text = { Text(PLAYBACK_GUIDE) }, onClick = {
                                showMenu = false
                                onPlaybackGuide()
                            })
                        }
                    }
                }
            }

            when {
                books == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.size(32.dp))
                }
                books.isEmpty() -> EmptyLibrary(busy, onImport)
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(books, key = { it.book.id }) { entry ->
                        BookCard(
                            entry = entry,
                            cover = cover(entry.book.id).takeIf { entry.book.hasArtwork },
                            busy = busy,
                            current = entry.book.id == playback.bookId,
                            playing = playback.playRequested,
                            onOpen = { onOpen(entry.book.id) },
                            onDelete = { deleteTarget = entry },
                        )
                    }
                }
            }
        }

        if (currentBook != null) {
            MiniPlayer(
                book = currentBook,
                chapterTitle = playback.chapterTitle ?: currentBook.chapterTitle,
                artwork = cover(currentBook.book.id).takeIf { currentBook.book.hasArtwork },
                playing = playback.playRequested,
                durationMs = playback.durationMs,
                positionMs = positionMs,
                onOpen = { onOpen(currentBook.book.id) },
                onToggle = { onToggle(currentBook.book.id) },
            )
        }
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("移除《${target.book.title}》？") },
            text = { Text("书架中的书籍和收听进度将被移除。") },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    onDelete(target.book.id)
                }) { Text("移除") }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun EmptyLibrary(busy: Boolean, onImport: () -> Unit) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 28.dp, end = 28.dp, top = 28.dp, bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item {
            CoverArt(null, Modifier.size(172.dp), shape = MaterialTheme.shapes.large)
            Spacer(Modifier.height(26.dp))
            Text("导入第一本有声书", style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
            Spacer(Modifier.height(12.dp))
            Text(
                "选择一个文件夹或一组音频。章节按文件名中的数字排序。",
                Modifier.widthIn(max = 300.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(22.dp))
            ImportButton(busy, onImport)
            Spacer(Modifier.height(14.dp))
            Text(
                "MP3 · M4A · M4B · MP4 · FLAC · OGG · WAV",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun ImportButton(busy: Boolean, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = !busy) {
        if (busy) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        } else {
            Icon(painterResource(R.drawable.ic_add), contentDescription = null, modifier = Modifier.size(18.dp))
        }
        Text(if (busy) "处理中" else "导入", Modifier.padding(start = 6.dp))
    }
}

@Composable
private fun BookCard(
    entry: ShelfBook,
    cover: File?,
    busy: Boolean,
    current: Boolean,
    playing: Boolean,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    var showMenu by remember { mutableStateOf(false) }
    Card(
        onClick = onOpen,
        shape = MaterialTheme.shapes.large,
        border = surfaceBorder(emphasized = current),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CoverArt(cover, Modifier.size(64.dp), decodeSize = 64.dp)
            Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    entry.book.title, style = MaterialTheme.typography.titleMedium,
                    overflow = TextOverflow.Ellipsis, maxLines = 2,
                )
                val subtitle = entry.book.artist?.let { "$it · ${entry.book.chapterCount} 章" }
                    ?: "${entry.book.chapterCount} 章"
                Text(
                    subtitle, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                val progress = entry.positionMs?.let {
                    "第 ${(entry.chapterOrdinal ?: 0) + 1} 章 · ${PlaybackMath.formatTime(it)}"
                } ?: "尚未收听"
                Text(progress, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                if (entry.book.durationMs > 0) {
                    val percent = ((entry.bookPositionMs ?: 0L).toDouble() / entry.book.durationMs)
                        .toFloat().coerceIn(0f, 1f)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        LinearProgressIndicator(
                            progress = { percent },
                            modifier = Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(50)),
                        )
                        Text("${(percent * 100).roundToInt()}%", style = MaterialTheme.typography.labelSmall)
                    }
                }
                if (current) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ) {
                        Text(
                            if (playing) "正在收听" else "当前书籍",
                            Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
            Box {
                IconButton(onClick = { showMenu = true }, enabled = !busy) {
                    Icon(painterResource(R.drawable.ic_more), "书籍选项")
                }
                DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                    DropdownMenuItem(text = { Text("从书架移除") }, onClick = {
                        showMenu = false
                        onDelete()
                    })
                }
            }
        }
    }
}

@Composable
private fun MiniPlayer(
    book: ShelfBook,
    chapterTitle: String?,
    artwork: File?,
    playing: Boolean,
    durationMs: Long?,
    positionMs: StateFlow<Long>,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
) {
    Card(
        onClick = onOpen,
        modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        shape = MaterialTheme.shapes.large,
        border = surfaceBorder(emphasized = true),
        elevation = CardDefaults.cardElevation(defaultElevation = 6.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 7.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CoverArt(artwork, Modifier.size(44.dp), decodeSize = 44.dp)
            Column(Modifier.weight(1f)) {
                Text(book.book.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                chapterTitle?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (durationMs != null && durationMs > 0) {
                    MiniPlayerProgress(
                        positionMs, durationMs, Modifier.fillMaxWidth().padding(top = 4.dp).height(3.dp)
                            .clip(RoundedCornerShape(50)),
                    )
                }
            }
            FilledIconButton(onClick = onToggle, modifier = Modifier.size(48.dp)) {
                Icon(
                    painterResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play),
                    stringResource(if (playing) R.string.pause else R.string.play),
                )
            }
        }
    }
}

@Composable
private fun MiniPlayerProgress(positionMs: StateFlow<Long>, durationMs: Long, modifier: Modifier) {
    val position = positionMs.collectAsStateWithLifecycle()
    LinearProgressIndicator(
        progress = { (position.value.toDouble() / durationMs).toFloat().coerceIn(0f, 1f) },
        modifier = modifier,
    )
}
