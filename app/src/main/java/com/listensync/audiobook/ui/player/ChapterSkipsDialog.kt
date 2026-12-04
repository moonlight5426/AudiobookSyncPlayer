package com.listensync.audiobook.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.listensync.audiobook.player.ChapterSkips

@Composable
internal fun ChapterSkipsDialog(current: ChapterSkips, onSave: (ChapterSkips) -> Unit, onDismiss: () -> Unit) {
    var intro by rememberSaveable { mutableStateOf(current.introSeconds.toString()) }
    var outro by rememberSaveable { mutableStateOf(current.outroSeconds.toString()) }
    val introSeconds = intro.toIntOrNull()?.takeIf { it in 0..ChapterSkips.MAX_SECONDS }
    val outroSeconds = outro.toIntOrNull()?.takeIf { it in 0..ChapterSkips.MAX_SECONDS }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("跳过片头 / 片尾") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SkipField("片头秒数（0–180）", intro, introSeconds == null) { intro = it }
                SkipField("片尾秒数（0–180）", outro, outroSeconds == null) { outro = it }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (introSeconds != null && outroSeconds != null) onSave(ChapterSkips(introSeconds, outroSeconds))
                    onDismiss()
                },
                enabled = introSeconds != null && outroSeconds != null,
            ) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SkipField(label: String, value: String, isError: Boolean, onChange: (String) -> Unit) {
    Column {
        OutlinedTextField(
            value = value,
            onValueChange = { onChange(it.filter(Char::isDigit).take(3)) },
            label = { Text(label) },
            isError = isError && value.isNotEmpty(),
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
        )
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (seconds in listOf(0, 10, 15, 30)) {
                FilterChip(
                    selected = value.toIntOrNull() == seconds,
                    onClick = { onChange(seconds.toString()) },
                    label = { Text("$seconds 秒") },
                )
            }
        }
    }
}
