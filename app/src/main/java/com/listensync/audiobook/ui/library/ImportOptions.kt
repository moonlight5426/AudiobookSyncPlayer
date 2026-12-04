package com.listensync.audiobook.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.listensync.audiobook.ui.theme.ListenSyncSheet

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportOptions(
    onDismiss: () -> Unit,
    onFolder: () -> Unit,
    onSingleFile: () -> Unit,
    onMultipleFiles: () -> Unit,
) {
    ListenSyncSheet(onDismiss) {
        Column(Modifier.padding(bottom = 16.dp)) {
            Text("导入有声书", Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.titleLarge)
            ImportOption("选择文件夹", "递归扫描其中的音频", onFolder)
            ImportOption("选择单个音频", "从音频标题或专辑名创建书籍", onSingleFile)
            ImportOption("选择多个音频", "将所选文件按文件名排序并合为一本书", onMultipleFiles)
        }
    }
}

@Composable
private fun ImportOption(title: String, description: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(description) },
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    )
}
