package com.listensync.audiobook.ui.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.listensync.audiobook.data.comments.CommentLoadState
import com.listensync.audiobook.data.comments.CommentQuery
import com.listensync.audiobook.data.comments.CommentSourceInfo
import com.listensync.audiobook.data.db.ChapterComment
import com.listensync.audiobook.data.db.ChapterCommentCache
import com.listensync.audiobook.data.prefs.CommentSearchOverride
import com.listensync.audiobook.ui.theme.surfaceBorder
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun CommentsPane(
    query: CommentQuery,
    sources: List<CommentSourceInfo>,
    cache: ChapterCommentCache?,
    loadState: CommentLoadState?,
    ready: Boolean,
    onRefresh: () -> Unit,
    onCancel: () -> Unit,
    onManage: () -> Unit,
    onSaveQuery: suspend (CommentSearchOverride) -> Unit,
    onClear: suspend () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var sourceFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var relatedOnly by rememberSaveable { mutableStateOf(false) }
    var editQuery by rememberSaveable { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    var clearError by remember { mutableStateOf(false) }
    val current = loadState?.takeIf { it.query == query }
    val loading = current?.loading == true
    val fetches = remember(cache, sources, query) {
        val keys = sources.associate { it.id to it.queryKey(query) }
        cache?.fetches?.filter { keys[it.sourceId] == it.queryKey }.orEmpty()
    }
    val visibleIds = remember(fetches) { fetches.map { it.sourceId }.toSet() }
    val availableSources = remember(sources, visibleIds) { sources.filter { it.id in visibleIds } }
    val filteredSource = sourceFilter?.takeIf { it in visibleIds }
    val allComments = remember(cache, visibleIds) {
        cache?.comments.orEmpty().filter { it.sourceId in visibleIds }.sortedWith(
            compareByDescending<ChapterComment> { it.chapterMatched }.thenByDescending { it.likes }.thenBy { it.ordinal },
        )
    }
    val list = remember(allComments, filteredSource, relatedOnly) {
        allComments.filter { (filteredSource == null || it.sourceId == filteredSource) && (!relatedOnly || it.chapterMatched) }
    }

    Column(modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable(enabled = ready) { editQuery = true }.padding(vertical = 5.dp)) {
                Text(
                    query.bookTitleForSearch, style = MaterialTheme.typography.titleSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    query.chapterTitleForSearch, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (loading) TextButton(onClick = onCancel) { Text("取消") }
            else TextButton(onClick = onRefresh, enabled = ready && sources.isNotEmpty() && !clearing) { Text("刷新") }
            TextButton(onClick = onManage) { Text("评论源") }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (availableSources.isNotEmpty() || allComments.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                item {
                    FilterChip(selected = filteredSource == null && !relatedOnly, onClick = {
                        sourceFilter = null
                        relatedOnly = false
                    }, label = { Text("全部") })
                }
                item {
                    FilterChip(selected = relatedOnly, onClick = { relatedOnly = !relatedOnly }, label = { Text("本章相关") })
                }
                items(availableSources, key = CommentSourceInfo::id) { info ->
                    FilterChip(selected = filteredSource == info.id, onClick = {
                        sourceFilter = if (filteredSource == info.id) null else info.id
                    }, label = { Text(info.name) })
                }
            }
        }

        LazyColumn(
            Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            current?.issues?.takeIf(List<*>::isNotEmpty)?.let { issues ->
                item {
                    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp)) {
                            for (issue in issues) {
                                Text(
                                    "${issue.sourceName} · ${issue.message}", style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                            }
                        }
                    }
                }
            }
            if (list.isEmpty()) {
                item {
                    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        val message = when {
                            loading -> "正在查找评论…"
                            !ready -> "正在读取评论缓存…"
                            sources.isEmpty() -> "暂无已启用的评论源"
                            allComments.isNotEmpty() -> "当前筛选没有评论"
                            current?.issues?.size == sources.size && fetches.isEmpty() -> "当前暂无可用评论"
                            fetches.isNotEmpty() -> "缓存中暂无评论"
                            else -> "本章暂无评论"
                        }
                        Text(message, style = MaterialTheme.typography.titleMedium)
                        if (ready && !loading && allComments.isEmpty()) {
                            Row(horizontalArrangement = Arrangement.Center) {
                                TextButton(onClick = { editQuery = true }) { Text("修改搜索词") }
                                TextButton(onClick = onRefresh, enabled = sources.isNotEmpty() && !clearing) { Text("重试") }
                            }
                            TextButton(onClick = onManage) { Text("配置或添加评论源") }
                        }
                    }
                }
            }
            items(list, key = { "${it.sourceId}:${it.externalId}" }) { comment ->
                CommentCard(comment)
            }
            if (!cache?.fetches.isNullOrEmpty() || clearError) {
                item {
                    val latest = fetches.maxOfOrNull { it.fetchedAtMs }
                    val updated = remember(latest) { latest?.let { DateFormat.getDateTimeInstance().format(Date(it)) } }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (clearError) "清空缓存失败" else updated?.let { "缓存更新 · $it" } ?: "有其他检索条件的缓存",
                            Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(onClick = { confirmClear = true }, enabled = !clearing) { Text("清空本章缓存") }
                    }
                }
            }
        }
    }

    if (editQuery) SearchOverrideDialog(query, onDismiss = { editQuery = false }, onSave = onSaveQuery)
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("清空本章评论缓存？") },
        text = { Text("本章的离线评论和抓取时间将被移除。") },
        confirmButton = {
            TextButton(onClick = {
                confirmClear = false
                clearing = true
                clearError = false
                scope.launch {
                    try {
                        onClear()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        clearError = true
                    } finally {
                        clearing = false
                    }
                }
            }) { Text("清空") }
        },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CommentCard(comment: ChapterComment) {
    var expanded by rememberSaveable(comment.content) { mutableStateOf(false) }
    var clipped by remember(comment.content) { mutableStateOf(false) }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        shape = MaterialTheme.shapes.medium,
        border = surfaceBorder(),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.fillMaxWidth().clickable(enabled = expanded || clipped) { expanded = !expanded }
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(comment.author, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                CommentBadge(comment.sourceName, false)
                if (comment.chapterMatched) CommentBadge("本章相关", true)
            }
            Text(
                comment.content,
                maxLines = if (expanded) Int.MAX_VALUE else 6,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (!expanded) clipped = it.hasVisualOverflow },
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val meta = listOfNotNull(comment.publishedAtText, comment.likes.takeIf { it > 0 }?.let { "$it 赞" })
                if (meta.isNotEmpty()) {
                    Text(
                        meta.joinToString(" · "), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (expanded || clipped) {
                    Text(
                        if (expanded) "收起" else "展开",
                        Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

@Composable
private fun CommentBadge(text: String, relevant: Boolean) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (relevant) colors.primaryContainer else colors.surfaceContainerHigh,
        contentColor = if (relevant) colors.onPrimaryContainer else colors.onSurfaceVariant,
    ) {
        Text(
            text, Modifier.widthIn(max = 116.dp).padding(horizontal = 6.dp, vertical = 2.dp),
            maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall,
        )
    }
}

@Composable
private fun SearchOverrideDialog(
    query: CommentQuery, onDismiss: () -> Unit, onSave: suspend (CommentSearchOverride) -> Unit,
) {
    var title by rememberSaveable { mutableStateOf(query.customSearchOverride.orEmpty()) }
    var chapter by rememberSaveable { mutableStateOf(query.customChapterSearchOverride.orEmpty()) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text("调整评论搜索词") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    title, { title = it.take(160) }, label = { Text("搜索书名 · 全书") },
                    placeholder = { Text(query.cleanedBookTitle, maxLines = 1) }, singleLine = true,
                )
                OutlinedTextField(
                    chapter, { chapter = it.take(160) }, label = { Text("章节搜索词 · 本章") },
                    placeholder = { Text(query.novelChapterTitle ?: query.chapterTitle, maxLines = 1) },
                    singleLine = true,
                )
                Text(
                    if (error) "无法保存搜索词，请重试" else "留空使用自动识别的名称。",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(enabled = !saving, onClick = {
                saving = true
                error = false
                scope.launch {
                    try {
                        onSave(CommentSearchOverride(title.trim(), chapter.trim()))
                        onDismiss()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        error = true
                    } finally {
                        saving = false
                    }
                }
            }) { Text("保存并刷新") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !saving) { Text("取消") } },
    )
}
