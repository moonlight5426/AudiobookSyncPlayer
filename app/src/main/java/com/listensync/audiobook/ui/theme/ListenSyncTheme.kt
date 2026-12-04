package com.listensync.audiobook.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Shapes
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight

private val LightColors = lightColorScheme(
    primary = Color(0xFF246456),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCCE9DE),
    onPrimaryContainer = Color(0xFF123D34),
    secondaryContainer = Color(0xFFF1E5C8),
    onSecondaryContainer = Color(0xFF493910),
    background = Color(0xFFF6F5F0),
    onBackground = Color(0xFF1A2320),
    surface = Color(0xFFF6F5F0),
    onSurface = Color(0xFF1A2320),
    surfaceContainer = Color(0xFFEEEEE6),
    surfaceContainerHigh = Color(0xFFE7EAE1),
    onSurfaceVariant = Color(0xFF465650),
    outlineVariant = Color(0xFFCCD3C9),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFA5D6C6),
    onPrimary = Color(0xFF0C372E),
    primaryContainer = Color(0xFF214E43),
    onPrimaryContainer = Color(0xFFCCF0E4),
    secondaryContainer = Color(0xFF574922),
    onSecondaryContainer = Color(0xFFF6E5B4),
    background = Color(0xFF151B19),
    onBackground = Color(0xFFE6EBE4),
    surface = Color(0xFF151B19),
    onSurface = Color(0xFFE6EBE4),
    surfaceContainer = Color(0xFF202824),
    surfaceContainerHigh = Color(0xFF29332E),
    onSurfaceVariant = Color(0xFFB7C7BF),
    outlineVariant = Color(0xFF3E4D46),
)

private val DefaultType = Typography()
private val ListenSyncType = Typography(
    headlineLarge = DefaultType.headlineLarge.copy(fontWeight = FontWeight.Bold),
    headlineMedium = DefaultType.headlineMedium.copy(fontWeight = FontWeight.Bold),
    titleLarge = DefaultType.titleLarge.copy(fontWeight = FontWeight.SemiBold),
    titleMedium = DefaultType.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
    titleSmall = DefaultType.titleSmall.copy(fontFeatureSettings = "tnum"),
    labelLarge = DefaultType.labelLarge.copy(fontFeatureSettings = "tnum"),
    labelMedium = DefaultType.labelMedium.copy(fontFeatureSettings = "tnum"),
    labelSmall = DefaultType.labelSmall.copy(fontFeatureSettings = "tnum"),
    bodySmall = DefaultType.bodySmall.copy(fontFeatureSettings = "tnum"),
)

@Composable
fun ListenSyncTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        typography = ListenSyncType,
        shapes = Shapes(
            small = RoundedCornerShape(10.dp),
            medium = RoundedCornerShape(14.dp),
            large = RoundedCornerShape(20.dp),
            extraLarge = RoundedCornerShape(26.dp),
        ),
        content = content,
    )
}


@Composable
internal fun surfaceBorder(emphasized: Boolean = false): BorderStroke {
    val colors = MaterialTheme.colorScheme
    return BorderStroke(1.dp, if (emphasized) colors.primary.copy(alpha = .55f) else colors.outlineVariant)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ListenSyncSheet(
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
    ) {
        Column(Modifier.navigationBarsPadding(), content = content)
    }
}
