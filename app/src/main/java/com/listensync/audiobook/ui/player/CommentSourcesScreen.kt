package com.listensync.audiobook.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.listensync.audiobook.R
import com.listensync.audiobook.data.comments.BuiltInCommentSources
import com.listensync.audiobook.data.comments.CommentRule
import com.listensync.audiobook.data.db.CustomCommentSource
import com.listensync.audiobook.data.prefs.CommentSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun CommentSourcesScreen(
    settings: CommentSettings?,
    sources: List<CustomCommentSource>,
    onBack: () -> Unit,
    onAutoFetch: (Boolean) -> Unit,
    onBuiltInEnabled: (String, Boolean) -> Unit,
    onCustomEnabled: (String, Boolean) -> Unit,
    onDelete: (String) -> Unit,
    onSave: suspend (CustomCommentSource?, String, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var edit by remember { mutableStateOf(false) }
    var target by remember { mutableStateOf<CustomCommentSource?>(null) }
    var delete by remember { mutableStateOf<CustomCommentSource?>(null) }

    Column(modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.widthIn(max = 650.dp).fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_back), "返回播放页") }
            Text("评论源管理", Modifier.padding(start = 6.dp), style = MaterialTheme.typography.titleLarge)
        }
        if (settings == null) {
            CircularProgressIndicator(Modifier.padding(24.dp))
        } else LazyColumn(
            Modifier.widthIn(max = 650.dp).fillMaxSize(),
            contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SourceSwitch("打开评论或切章时自动抓取", settings.autoFetchEnabled, onAutoFetch)
                Text("缓存有效期 ${settings.cacheTtlHours} 小时", style = MaterialTheme.typography.bodySmall)
                HorizontalDivider(Modifier.padding(top = 10.dp))
            }
            item { Text("内置公开源", style = MaterialTheme.typography.titleMedium) }
            items(BuiltInCommentSources.all, key = { it.id }) { source ->
                SourceSwitch(source.name, source.id in settings.enabledBuiltInIds, { onBuiltInEnabled(source.id, it) }, source.description)
            }
            item {
                HorizontalDivider()
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("自定义规则源", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    Button(onClick = { target = null; edit = true }) { Text("新建规则源") }
                }
                if (sources.isEmpty()) {
                    Text("可添加返回 JSON 或可用 CSS 选择器提取评论的接口。", style = MaterialTheme.typography.bodySmall)
                }
            }
            items(sources, key = CustomCommentSource::id) { source ->
                Column {
                    SourceSwitch(source.name, source.enabled, { onCustomEnabled(source.id, it) })
                    Row {
                        TextButton(onClick = { target = source; edit = true }) { Text("编辑规则") }
                        TextButton(onClick = { delete = source }) { Text("删除") }
                    }
                }
            }
        }
    }
    if (edit) EditRuleDialog(target, onDismiss = { edit = false }, onSave = onSave)
    delete?.let { source ->
        AlertDialog(
            onDismissRequest = { delete = null },
            title = { Text("删除「${source.name}」？") },
            text = { Text("此规则及其缓存评论将被移除。") },
            confirmButton = { TextButton(onClick = { delete = null; onDelete(source.id) }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { delete = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun SourceSwitch(title: String, checked: Boolean, onChange: (Boolean) -> Unit, description: String? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            description?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Switch(checked, onChange, modifier = Modifier.padding(vertical = 2.dp))
    }
}

@Composable
private fun EditRuleDialog(
    existing: CustomCommentSource?,
    onDismiss: () -> Unit,
    onSave: suspend (CustomCommentSource?, String, String) -> Unit,
) {
    var name by remember(existing) { mutableStateOf(existing?.name.orEmpty()) }
    var rule by remember(existing) { mutableStateOf(existing?.ruleJson.orEmpty()) }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val validation = remember(rule) { if (rule.isBlank()) null else runCatching { CommentRule.parse(rule) } }
    val failure = validation?.exceptionOrNull()?.message

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(if (existing == null) "新建评论源" else "编辑评论源") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    name, { name = it.take(64) }, label = { Text("来源名称") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row {
                    TextButton(onClick = { rule = JSON_EXAMPLE }) { Text("填入 JSON 示例") }
                    TextButton(onClick = { rule = HTML_EXAMPLE }) { Text("填入 HTML 示例") }
                }
                OutlinedTextField(
                    rule, { rule = it.take(24_001); saveError = null }, label = { Text("规则 JSON") },
                    minLines = 6, maxLines = 9, isError = failure != null,
                    modifier = Modifier.fillMaxWidth(),
                )
                val message = saveError ?: failure ?: if (validation?.getOrNull()?.usesHttp == true) {
                    "HTTP 会明文传输搜索词及自定义请求头。"
                } else "请求地址可使用书名、章节名、章节号和目录序号占位符。"
                Text(
                    message, style = MaterialTheme.typography.bodySmall,
                    color = if (failure != null || saveError != null) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = !saving && name.isNotBlank() && validation?.isSuccess == true,
                onClick = {
                    saving = true
                    saveError = null
                    scope.launch {
                        try {
                            onSave(existing, name, rule)
                            onDismiss()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: IllegalArgumentException) {
                            saveError = error.message ?: "评论源规则无效"
                        } catch (_: Exception) {
                            saveError = "无法保存评论源"
                        } finally {
                            saving = false
                        }
                    }
                },
            ) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !saving) { Text("取消") } },
    )
}

private const val JSON_EXAMPLE = """{
  "requestUrlTemplate": "https://example.com/api/comments?book={bookTitle}&chapter={chapterNumber}",
  "mode": "JSON",
  "itemsPath": "data.comments",
  "authorField": "user.name",
  "contentField": "content",
  "timeField": "createdAt",
  "likesField": "likes"
}"""

private const val HTML_EXAMPLE = """{
  "requestUrlTemplate": "https://example.com/reviews?book={bookTitle}&chapter={chapterTitle}",
  "mode": "HTML",
  "itemSelector": ".comment",
  "authorSelector": ".author",
  "contentSelector": ".body",
  "timeSelector": "time",
  "likesSelector": ".likes"
}"""
