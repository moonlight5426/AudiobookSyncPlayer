package com.listensync.audiobook.ui.player

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.clickable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.listensync.audiobook.R
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import com.listensync.audiobook.data.asr.ModelMirror
import com.listensync.audiobook.data.asr.modelUrl
import com.listensync.audiobook.data.asr.OfflineModelRepository
import com.listensync.audiobook.data.prefs.AsrEngineChoice
import com.listensync.audiobook.data.prefs.AsrSettings
import com.listensync.audiobook.data.prefs.AutoTranscriptMode
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun AsrSettingsScreen(
    initial: AsrSettings?,
    models: OfflineModelRepository,
    onSave: suspend (AsrSettings) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_back), "返回播放页") }
            Text("文稿识别设置", Modifier.padding(start = 6.dp), style = MaterialTheme.typography.titleLarge)
        }
        if (initial == null) {
            CircularProgressIndicator(Modifier.padding(24.dp))
        } else {
            SettingsForm(initial, models, onSave, onBack)
        }
    }
}

@Composable
private fun SettingsForm(
    initial: AsrSettings, models: OfflineModelRepository,
    onSave: suspend (AsrSettings) -> Unit, onBack: () -> Unit,
) {
    var engine by rememberSaveable { mutableStateOf(initial.engine) }
    var baseUrl by rememberSaveable { mutableStateOf(initial.baseUrl) }
    var key by remember { mutableStateOf(initial.apiKey) }
    var cloudModel by rememberSaveable { mutableStateOf(initial.model) }
    var language by rememberSaveable { mutableStateOf(initial.language) }
    var autoMode by rememberSaveable { mutableStateOf(initial.autoMode) }
    var autoPreloadNext by rememberSaveable { mutableStateOf(initial.autoPreloadNext) }
    var autoVoiceMatchChapter by rememberSaveable { mutableStateOf(initial.autoVoiceMatchChapter) }
    var autoVoiceMatchCascade by rememberSaveable { mutableStateOf(initial.autoVoiceMatchCascade) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val status by models.status.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var mirror by rememberSaveable { mutableStateOf(initial.mirror) }
    var expanded by remember { mutableStateOf(false) }
    var showLink by remember { mutableStateOf(false) }
    var link by remember { mutableStateOf("") }
    var restore by remember { mutableStateOf(false) }
    val idle = status.progress == null
    val archive = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) models.importArchive(it)
    }
    if (restore) {
        AlertDialog(
            onDismissRequest = { restore = false },
            title = { Text("恢复内置模型？") },
            text = { Text("将移除应用内安装的外部模型副本，保留原始文件。") },
            confirmButton = {
                TextButton(onClick = { restore = false; models.restoreBundled() }) { Text("恢复") }
            },
            dismissButton = { TextButton(onClick = { restore = false }) { Text("取消") } },
        )
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        if (it != null) models.import(it)
    }

    LazyColumn(
        Modifier.widthIn(max = 640.dp).fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("识别引擎", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (choice in AsrEngineChoice.entries) {
                    FilterChip(selected = engine == choice, onClick = { engine = choice; error = null }, label = {
                        Text(choice.label)
                    })
                }
            }
        }
        if (engine == AsrEngineChoice.OFFLINE) {
            item { HorizontalDivider() }
            item {
                Text("离线模型", style = MaterialTheme.typography.titleMedium)
                Text(status.label ?: "尚未安装。可下载推荐模型或导入本地压缩包或文件夹。")
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box {
                        TextButton(onClick = { expanded = true }, enabled = idle) {
                            Text("下载来源：${mirror.label} ▾")
                        }
                        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                            ModelMirror.entries.forEach { option ->
                                DropdownMenuItem(text = { Text(option.label) }, onClick = {
                                    mirror = option
                                    expanded = false
                                })
                            }
                        }
                    }
                    OutlinedButton(onClick = { models.download(mirror) }, enabled = idle) {
                        Text("下载推荐模型（SenseVoice）")
                    }
                    OutlinedButton(onClick = { archive.launch(arrayOf("*/*")) }, enabled = idle) {
                        Text("导入模型压缩包（.tar.bz2）")
                    }
                    OutlinedButton(onClick = { picker.launch(null) }, enabled = status.progress == null) {
                        Text("导入模型文件夹")
                    }
                    TextButton(onClick = { showLink = !showLink }) {
                        Text(if (showLink) "收起自定义直链" else "自定义直链下载")
                    }
                    if (showLink) {
                        val url = modelUrl(link)
                        OutlinedTextField(
                            value = link, onValueChange = { link = it }, singleLine = true,
                            label = { Text("模型压缩包直链（.tar.bz2）") },
                            modifier = Modifier.fillMaxWidth(), isError = link.isNotBlank() && url == null,
                        )
                        if (link.isNotBlank() && url == null) Text("请输入不含用户名和密码的 HTTP(S) 链接")
                        if (url?.scheme == "http") Text("HTTP 明文传输可能被篡改，建议使用 HTTPS。", color = MaterialTheme.colorScheme.error)
                        Button(onClick = { models.downloadCustom(link) }, enabled = idle && url != null) { Text("下载并安装") }
                    }
                    if (status.canRestore) {
                        TextButton(onClick = { restore = true }, enabled = idle) { Text("恢复内置模型") }
                    }
                }
            }
            status.progress?.let { progress ->
                item {
                    val fraction = progress.fraction
                    Text(if (fraction == null) progress.stage else "${progress.stage} · ${(100 * fraction).roundToInt()}%")
                    if (fraction != null) LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                    TextButton(onClick = models::cancelInstallation) { Text("取消") }
                }
            }
            status.error?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
        } else {
            item {
                Text("使用云端生成时，本章音频会分片发送到下方配置的服务。", style = MaterialTheme.typography.bodyMedium)
            }
            item {
                OutlinedTextField(
                    value = baseUrl, onValueChange = { baseUrl = it }, label = { Text("Base URL") },
                    supportingText = {
                        Text(
                            if (baseUrl.trimStart().startsWith("http://", ignoreCase = true)) "HTTP 会明文传输音频与 API Key"
                            else "接口前缀，例如 https://api.openai.com/v1",
                        )
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
            }
            item {
                OutlinedTextField(
                    value = key, onValueChange = { key = it }, label = { Text("API Key") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    supportingText = { Text("免认证服务可留空") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
            }
            item {
                OutlinedTextField(
                    value = cloudModel, onValueChange = { cloudModel = it }, label = { Text("Model") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
            }
            item {
                OutlinedTextField(
                    value = language, onValueChange = { language = it }, label = { Text("Language") },
                    supportingText = { Text("例如 zh，填 auto 可由服务判断语言") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        error?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
        item {
            HorizontalDivider()
            Text("播放时自动处理", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
            for (choice in AutoTranscriptMode.entries) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { autoMode = choice }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = autoMode == choice, onClick = { autoMode = choice })
                    Column(Modifier.weight(1f).padding(start = 4.dp)) {
                        Text(choice.label, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            choice.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            AutoVoiceMatchOptions(
                enabled = true,
                voiceMatch = autoVoiceMatchChapter,
                cascade = autoVoiceMatchCascade,
                engine = engine,
                onVoiceMatchChange = { autoVoiceMatchChapter = it },
                onCascadeChange = { autoVoiceMatchCascade = it },
            )
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("同时预生成下一集文稿", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "播放当前集时提前处理下一集",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = autoPreloadNext,
                    enabled = autoMode != AutoTranscriptMode.OFF,
                    onCheckedChange = { autoPreloadNext = it },
                )
            }
        }
        item {
            Button(
                enabled = !saving,
                onClick = {
                    saving = true
                    error = null
                    scope.launch {
                        try {
                            onSave(
                                AsrSettings(
                                    engine = engine,
                                    mirror = mirror,
                                    baseUrl = baseUrl.trim(),
                                    apiKey = key.trim(),
                                    model = cloudModel.trim(),
                                    language = language.trim(),
                                    autoMode = autoMode,
                                    autoPreloadNext = autoPreloadNext,
                                    autoVoiceMatchChapter = autoVoiceMatchChapter,
                                    autoVoiceMatchCascade = autoVoiceMatchCascade,
                                ),
                            )
                            onBack()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: IllegalArgumentException) {
                            error = failure.message ?: "设置无效"
                        } catch (_: Exception) {
                            error = "无法保存识别设置"
                        } finally {
                            saving = false
                        }
                    }
                },
            ) { Text("保存设置") }
        }
    }
}


@Composable
internal fun AutoVoiceMatchOptions(
    enabled: Boolean,
    voiceMatch: Boolean,
    cascade: Boolean,
    engine: AsrEngineChoice?,
    onVoiceMatchChange: (Boolean) -> Unit,
    onCascadeChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text("播放时自动语音匹配小说章节", style = MaterialTheme.typography.bodyLarge)
            Text(
                "当前集未绑定小说章节或语音匹配度过低时，识别语音片段定位章节。处理较慢，定位更精准。" +
                    if (engine == AsrEngineChoice.CLOUD) " 语音片段会发送到已配置的 API。" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = voiceMatch, enabled = enabled, onCheckedChange = onVoiceMatchChange)
    }
    Row(
        Modifier.fillMaxWidth().padding(start = 12.dp, top = 2.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "命中后顺延绑定后续章节",
            Modifier.weight(1f).padding(end = 12.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = if (voiceMatch) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Switch(checked = cascade, enabled = enabled && voiceMatch, onCheckedChange = onCascadeChange)
    }
}
