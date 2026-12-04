package com.listensync.audiobook.ui.player

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.listensync.audiobook.player.PlaybackMath
import com.listensync.audiobook.player.SleepTimer
import com.listensync.audiobook.player.SleepTimerCommand
import kotlinx.coroutines.delay
import com.listensync.audiobook.ui.theme.ListenSyncSheet

@Composable
internal fun sleepTimerLabel(timer: SleepTimer): String? = when (timer) {
    SleepTimer.Off -> null
    is SleepTimer.ChapterEnd -> "本章结束"
    is SleepTimer.Countdown -> {
        val remaining by produceState(timer.remainingMs(SystemClock.elapsedRealtime()), timer) {
            do {
                val left = timer.remainingMs(SystemClock.elapsedRealtime())
                value = left
                if (left > 0) delay((left - 1) % 1_000 + 1)
            } while (left > 0)
        }
        PlaybackMath.formatTime(remaining + 999)
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun SleepTimerSheet(
    timer: SleepTimer,
    canFinishChapter: Boolean,
    onSet: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val timerLabel = sleepTimerLabel(timer)
    var custom by rememberSaveable { mutableStateOf("") }
    val minutes = custom.toIntOrNull()?.takeIf { it in 1..SleepTimer.MAX_MINUTES }
    fun select(value: Int) {
        onSet(value)
        onDismiss()
    }

    ListenSyncSheet(onDismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("睡眠定时", style = MaterialTheme.typography.titleLarge)
            if (timerLabel != null) Text(timerLabel, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (preset in listOf(15, 30, 45, 60)) {
                    TextButton(onClick = { select(preset) }) { Text("$preset 分钟") }
                }
            }
            TextButton(onClick = { select(SleepTimerCommand.CHAPTER_END) }, enabled = canFinishChapter) {
                Text("播完本章后暂停")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = custom,
                    onValueChange = { custom = it.filter(Char::isDigit).take(3) },
                    label = { Text("自定义（1–180 分钟）") },
                    isError = custom.isNotEmpty() && minutes == null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = { minutes?.let(::select) }, enabled = minutes != null) { Text("设置") }
            }
            TextButton(onClick = { select(SleepTimerCommand.OFF) }, enabled = timerLabel != null) { Text("关闭定时") }
        }
    }
}
