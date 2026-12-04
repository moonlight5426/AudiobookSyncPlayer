package com.listensync.audiobook.ui.player

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

internal const val PLAYBACK_GUIDE = "后台与原子岛设置"

@Composable
internal fun PlaybackGuideDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var status by remember(context) { mutableStateOf(readPlaybackStatus(context)) }
    var settingsUnavailable by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { status = readPlaybackStatus(context) }

    val appDetails = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(PLAYBACK_GUIDE) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val notifications = if (status.notificationsAllowed) "已开启" else "未开启"
                Text(if (Build.VERSION.SDK_INT >= 33) "通知权限 · $notifications" else "应用通知 · $notifications")
                TextButton(onClick = {
                    val notificationsIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    settingsUnavailable = !context.openSettings(notificationsIntent) && !context.openSettings(appDetails)
                }) { Text("打开通知设置") }

                val battery = if (status.ignoringBatteryOptimizations) "已忽略" else "仍受系统优化"
                Text("电池优化 · $battery")
                TextButton(onClick = { settingsUnavailable = !context.openSettings(appDetails) }) { Text("打开应用详情") }

                Text("vivo OriginOS 7 核对清单", style = MaterialTheme.typography.titleSmall)
                Text("1. 在系统设置中开启原子岛及原子随身听。在随身听大卡的设置中查看「音源管理」，如列表中有 ListenSync，允许使用该音源。")
                Text("2. 在系统设置中搜索「后台高耗电」，允许 ListenSync 在后台播放。")
                Text("3. 在「通知与状态栏」允许 ListenSync 显示锁屏通知，再播放一本书并锁屏检查媒控。")
                Text("菜单名称因机型和固件版本而异。", style = MaterialTheme.typography.bodySmall)
                if (settingsUnavailable) {
                    Text("无法打开设置，请在系统设置中手动搜索「ListenSync」。", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } },
    )
}

private data class PlaybackStatus(val notificationsAllowed: Boolean, val ignoringBatteryOptimizations: Boolean)

private fun readPlaybackStatus(context: Context): PlaybackStatus {
    val permissionGranted = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    return PlaybackStatus(
        notificationsAllowed = permissionGranted && NotificationManagerCompat.from(context).areNotificationsEnabled(),
        ignoringBatteryOptimizations = context.getSystemService(PowerManager::class.java)
            ?.isIgnoringBatteryOptimizations(context.packageName) == true,
    )
}

private fun Context.openSettings(intent: Intent): Boolean = try {
    startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}
