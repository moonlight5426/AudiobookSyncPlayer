package com.listensync.audiobook.ui.player

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.listensync.audiobook.R
import com.listensync.audiobook.ui.theme.ListenSyncSheet
import java.util.Locale
import java.util.UUID

internal sealed interface ScreenAwakeMode {
    data object Off : ScreenAwakeMode
    data object AlwaysOn : ScreenAwakeMode
    data class Timed(val endsAtElapsedMs: Long) : ScreenAwakeMode
    data class UntilChapterEnd(val chapterId: String) : ScreenAwakeMode

    fun remainingMs(now: Long): Long = if (this is Timed) (endsAtElapsedMs - now).coerceAtLeast(0) else 0

    fun isEnabled(now: Long): Boolean = this != Off && (this !is Timed || remainingMs(now) > 0)

    fun resolve(now: Long, chapterId: String?): ScreenAwakeMode = when {
        !isEnabled(now) -> Off
        this is UntilChapterEnd && chapterId != null && chapterId != this.chapterId -> Off
        else -> this
    }

    fun label(now: Long): String? = when (this) {
        Off -> null
        AlwaysOn -> "常亮"
        is UntilChapterEnd -> "本章常亮"
        is Timed -> remainingMs(now).takeIf { it > 0 }?.let {
            val seconds = (it + 999) / 1_000
            String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60)
        }
    }
}

// A restored navigation stack may outlive the process that started the timer.
private val awakeSession = UUID.randomUUID().toString()
internal val ScreenAwakeSaver = listSaver<ScreenAwakeMode, String>(
    save = {
        when (it) {
            ScreenAwakeMode.Off -> listOf(awakeSession, "off")
            ScreenAwakeMode.AlwaysOn -> listOf(awakeSession, "always")
            is ScreenAwakeMode.Timed -> listOf(awakeSession, "timed", it.endsAtElapsedMs.toString())
            is ScreenAwakeMode.UntilChapterEnd -> listOf(awakeSession, "chapter", it.chapterId)
        }
    },
    restore = {
        if (it.first() != awakeSession) ScreenAwakeMode.Off else when (it[1]) {
            "always" -> ScreenAwakeMode.AlwaysOn
            "timed" -> ScreenAwakeMode.Timed(it[2].toLong())
            "chapter" -> ScreenAwakeMode.UntilChapterEnd(it[2])
            else -> ScreenAwakeMode.Off
        }
    },
)

@Composable
internal fun ScreenAwakeControl(label: String?, onClick: () -> Unit) {
    val icon = painterResource(R.drawable.ic_screen_awake)
    if (label == null) {
        IconButton(onClick = onClick) { Icon(icon, "屏幕亮屏设置") }
    } else {
        val shortLabel = if (label == "本章常亮") "本章" else label
        val style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum")
        TextButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 4.dp)) {
            if (LocalDensity.current.fontScale >= 1.4f) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(icon, "屏幕亮屏设置", Modifier.size(18.dp))
                    Text(shortLabel, style = style, fontSize = 11.sp, maxLines = 1)
                }
            } else {
                Icon(icon, "屏幕亮屏设置", Modifier.size(18.dp))
                Text(shortLabel, Modifier.padding(start = 4.dp), style = style, maxLines = 1)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ScreenAwakeSheet(
    label: String?,
    chapterId: String?,
    onSet: (ScreenAwakeMode) -> Unit,
    onDismiss: () -> Unit,
) {
    var custom by rememberSaveable { mutableStateOf("") }
    val minutes = custom.toIntOrNull()?.takeIf { it in 1..180 }
    fun select(mode: ScreenAwakeMode) {
        onSet(mode)
        onDismiss()
    }
    fun timed(value: Int) = select(ScreenAwakeMode.Timed(SystemClock.elapsedRealtime() + value * 60_000L))

    ListenSyncSheet(onDismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("屏幕亮屏设置", style = MaterialTheme.typography.titleLarge)
            Text("在播放页内临时保持屏幕常亮，到期或离开播放页后恢复按系统默认时间熄屏。")
            if (label != null) Text(label, style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"), color = MaterialTheme.colorScheme.primary)
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (preset in listOf(5, 10, 15, 30, 45, 60)) {
                    TextButton(onClick = { timed(preset) }) { Text("$preset 分钟") }
                }
            }
            TextButton(onClick = { chapterId?.let { select(ScreenAwakeMode.UntilChapterEnd(it)) } }, enabled = chapterId != null) {
                Text("播完本章前保持亮屏")
            }
            TextButton(onClick = { select(ScreenAwakeMode.AlwaysOn) }) {
                Text("保持常亮（播放页内）")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = custom,
                    onValueChange = { if (it.all(Char::isDigit)) custom = it },
                    label = { Text("自定义（1–180 分钟）") },
                    isError = custom.isNotEmpty() && minutes == null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = { minutes?.let(::timed) }, enabled = minutes != null) { Text("设置") }
            }
            TextButton(onClick = { select(ScreenAwakeMode.Off) }, enabled = label != null) {
                Text("恢复跟随系统")
            }
        }
    }
}
