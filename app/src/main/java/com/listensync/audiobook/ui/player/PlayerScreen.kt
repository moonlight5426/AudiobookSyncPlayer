package com.listensync.audiobook.ui.player

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.media3.session.R as Media3Resources
import com.listensync.audiobook.R
import com.listensync.audiobook.data.db.BookContents
import com.listensync.audiobook.data.db.Chapter
import com.listensync.audiobook.data.prefs.PlaybackSettings
import com.listensync.audiobook.player.ChapterSkips
import com.listensync.audiobook.player.PlaybackMath
import com.listensync.audiobook.player.PlaybackState
import com.listensync.audiobook.player.SleepTimer
import com.listensync.audiobook.ui.CoverArt
import com.listensync.audiobook.ui.theme.surfaceBorder
import java.io.File
import kotlin.math.roundToLong
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(
    contents: BookContents,
    playback: PlaybackState,
    positionMs: StateFlow<Long>,
    sleepTimer: SleepTimer,
    chapterSkips: ChapterSkips,
    settings: PlaybackSettings,
    artworkFile: File?,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onSeek: (Long) -> Unit,
    onSkip: (Boolean) -> Unit,
    onSpeed: (Float) -> Unit,
    onChapter: (Int) -> Unit,
    onStepChapter: (Int) -> Unit,
    onReload: () -> Unit,
    onAsrSettings: () -> Unit,
    onSleepTimer: (Int) -> Unit,
    onChapterSkips: (ChapterSkips) -> Unit,
    onPlaybackGuide: () -> Unit,
    transcriptPane: @Composable (Chapter, StateFlow<Long>, Long, Boolean, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showSpeed by rememberSaveable { mutableStateOf(false) }
    var showChapters by rememberSaveable { mutableStateOf(false) }
    var showTimer by rememberSaveable { mutableStateOf(false) }
    var showSkips by rememberSaveable { mutableStateOf(false) }
    var showMenu by rememberSaveable { mutableStateOf(false) }
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { 2 })
    val scope = rememberCoroutineScope()
    var showAwake by rememberSaveable { mutableStateOf(false) }
    var awake by rememberSaveable(stateSaver = ScreenAwakeSaver) { mutableStateOf<ScreenAwakeMode>(ScreenAwakeMode.Off) }

    val active = playback.bookId == contents.book.id
    val chapterId = if (active) playback.chapterId else contents.progress?.chapterId
    val currentIndex = remember(contents.chapters, chapterId) {
        contents.chapters.indexOfFirst { it.id == chapterId }.coerceAtLeast(0)
    }
    val chapter = contents.chapters.getOrNull(currentIndex)
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val visible = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    var now by remember(awake, visible) { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val mode = awake.resolve(now, chapter?.id)
    LaunchedEffect(awake, chapter?.id, visible) {
        now = SystemClock.elapsedRealtime()
        awake = awake.resolve(now, chapter?.id)
        while (visible && awake is ScreenAwakeMode.Timed) {
            delay((awake.remainingMs(now) - 1) % 1_000 + 1)
            now = SystemClock.elapsedRealtime()
            awake = awake.resolve(now, chapter?.id)
        }
    }
    val view = LocalView.current
    val keepScreenOn = visible && mode.isEnabled(now)
    DisposableEffect(view, keepScreenOn) {
        view.keepScreenOn = keepScreenOn
        onDispose { view.keepScreenOn = false }
    }
    val awakeLabel = mode.label(now)
    val hasPrev = active && currentIndex > 0
    val hasNext = active && currentIndex in 0 until contents.chapters.lastIndex
    val speed = if (active) playback.speed else settings.speed
    val playing = active && playback.playRequested
    val savedPosition = remember(contents.progress?.positionMs) {
        MutableStateFlow(contents.progress?.positionMs ?: 0L)
    }
    val position = if (active) positionMs else savedPosition
    val duration = (if (active) playback.durationMs else null) ?: chapter?.durationMs ?: 0
    val seekable = active && playback.seekable

    Column(
        modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 680.dp).fillMaxWidth().weight(1f)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_back), "返回书架") }
                Text(
                    contents.book.title, Modifier.weight(1f).padding(horizontal = 4.dp),
                    style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                ScreenAwakeControl(awakeLabel) { showAwake = true }
                TimerControl(sleepTimer, active) { showTimer = true }
                Box {
                    IconButton(onClick = { showMenu = true }) {
                        Icon(painterResource(R.drawable.ic_more), "更多播放设置")
                    }
                    DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                        DropdownMenuItem(text = { Text("跳过片头 / 片尾") }, onClick = {
                            showMenu = false
                            showSkips = true
                        })
                        DropdownMenuItem(text = { Text(PLAYBACK_GUIDE) }, onClick = {
                            showMenu = false
                            onPlaybackGuide()
                        })
                        DropdownMenuItem(text = { Text("屏幕常亮 / 亮屏定时") }, onClick = {
                            showMenu = false
                            showAwake = true
                        })
                        DropdownMenuItem(text = { Text("ASR 设置") }, onClick = {
                            showMenu = false
                            onAsrSettings()
                        })
                    }
                }
            }

            SecondaryTabRow(selectedTabIndex = pagerState.currentPage) {
                listOf("封面", "文稿同步").forEachIndexed { index, label ->
                    Tab(
                        selected = pagerState.currentPage == index,
                        onClick = { scope.launch { pagerState.animateScrollToPage(index) } },
                        text = { Text(label, textAlign = TextAlign.Center) },
                    )
                }
            }
            HorizontalPager(
                state = pagerState, beyondViewportPageCount = 1,
                modifier = Modifier.fillMaxWidth().weight(1f),
            ) { page ->
                when (page) {
                    0 -> CoverPage(
                        chapter, contents.chapters.size, artworkFile, speed, sleepTimer, chapterSkips, active,
                        awakeLabel = awakeLabel, onAwake = { showAwake = true },
                        onSpeed = { showSpeed = true }, onTimer = { showTimer = true }, onSkips = { showSkips = true },
                    )
                    else -> chapter?.let { transcriptPane(it, position, duration, seekable, playing) }
                }
            }
        }

        HorizontalDivider()
        Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(
                    Modifier.widthIn(max = 600.dp).fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    ChapterSeekBar(chapter?.id, position, duration, seekable, onSeek)
                    if (active && playback.hasError) {
                        Text(
                            "无法播放此章节。请检查源文件或切换章节。",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (!active) {
                        Button(onClick = onReload) { Text("载入播放") }
                    } else {
                        Row(
                            Modifier.fillMaxWidth().defaultMinSize(minHeight = 52.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(onClick = { onStepChapter(-1) }, enabled = hasPrev, modifier = Modifier.size(48.dp)) {
                                Icon(painterResource(R.drawable.ic_skip_previous), "上一集", Modifier.size(28.dp))
                            }
                            SeekButton(false, settings.backSeconds, seekable) { onSkip(false) }
                            FilledIconButton(onClick = onToggle, modifier = Modifier.size(54.dp), shape = MaterialTheme.shapes.large) {
                                Icon(
                                    painterResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play),
                                    stringResource(if (playing) R.string.pause else R.string.play),
                                    Modifier.size(27.dp),
                                )
                            }
                            SeekButton(true, settings.forwardSeconds, seekable) { onSkip(true) }
                            IconButton(onClick = { onStepChapter(1) }, enabled = hasNext, modifier = Modifier.size(48.dp)) {
                                Icon(painterResource(R.drawable.ic_skip_next), "下一集", Modifier.size(28.dp))
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().defaultMinSize(minHeight = 40.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(onClick = { showSpeed = true }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                                Text(PlaybackMath.formatSpeed(speed), style = MaterialTheme.typography.labelLarge)
                            }
                            TextButton(onClick = { showChapters = true }, modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 4.dp)) {
                                Text(
                                    "第 ${currentIndex + 1} / ${contents.chapters.size} 集",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                            }
                            IconButton(onClick = { showChapters = true }) {
                                Icon(painterResource(R.drawable.ic_chapters), "章节列表")
                            }
                        }
                        if (playback.isBuffering) Text("正在读取音频…", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }

    if (showSpeed) SpeedDialog(speed = speed, onChange = onSpeed, onDismiss = { showSpeed = false })
    if (showAwake) {
        ScreenAwakeSheet(awakeLabel, chapter?.id?.takeIf { active }, { awake = it }) { showAwake = false }
    }
    if (showTimer) {
        SleepTimerSheet(sleepTimer, active && playback.chapterId != null, onSleepTimer) { showTimer = false }
    }
    if (showSkips) ChapterSkipsDialog(chapterSkips, onChapterSkips) { showSkips = false }
    if (showChapters) {
        ChapterSheet(contents.chapters, chapter?.id, active, onDismiss = { showChapters = false }) {
            onChapter(it)
            showChapters = false
        }
    }
}

@Composable
private fun TimerControl(timer: SleepTimer, enabled: Boolean, onClick: () -> Unit) {
    val label = sleepTimerLabel(timer)
    if (label == null) {
        IconButton(onClick = onClick, enabled = enabled) {
            Icon(painterResource(R.drawable.ic_sleep_timer), "睡眠定时")
        }
    } else {
        TextButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 6.dp)) {
            Icon(painterResource(R.drawable.ic_sleep_timer), "睡眠定时", Modifier.size(18.dp))
            Text(label, Modifier.padding(start = 4.dp), style = MaterialTheme.typography.labelLarge)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CoverPage(
    chapter: Chapter?,
    chapterCount: Int,
    artworkFile: File?,
    speed: Float,
    sleepTimer: SleepTimer,
    skips: ChapterSkips,
    active: Boolean,
    onSpeed: () -> Unit,
    awakeLabel: String?,
    onAwake: () -> Unit,
    onTimer: () -> Unit,
    onSkips: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        val fontScale = LocalDensity.current.fontScale
        val side = minOf(256.dp, maxWidth, (maxHeight - 132.dp * fontScale).coerceAtLeast(104.dp))
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight)
                .padding(vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        ) {
            val shape = MaterialTheme.shapes.large
            CoverArt(artworkFile, Modifier.size(side).shadow(8.dp, shape), decodeSize = side, shape = shape)
            Text(
                chapter?.title.orEmpty(),
                style = MaterialTheme.typography.headlineMedium,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "第 ${(chapter?.ordinal ?: 0) + 1} 章 / $chapterCount 章",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
                SuggestionChip(
                    onClick = onSpeed, enabled = active, border = surfaceBorder(),
                    label = { Text("倍速 ${PlaybackMath.formatSpeed(speed)}") },
                )
                SleepStatusChip(sleepTimer, active, onTimer)
                SuggestionChip(
                    onClick = onAwake, border = surfaceBorder(),
                    label = { Text(awakeLabel ?: "熄屏跟随系统", style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum")) },
                )
                SuggestionChip(
                    onClick = onSkips, border = surfaceBorder(),
                    label = {
                        Text(if (skips.introSeconds > 0 || skips.outroSeconds > 0) {
                            "跳过 ${skips.introSeconds}s / ${skips.outroSeconds}s"
                        } else "跳过关闭")
                    },
                )
            }
        }
    }
}

@Composable
private fun SleepStatusChip(timer: SleepTimer, enabled: Boolean, onClick: () -> Unit) {
    val label = sleepTimerLabel(timer)
    SuggestionChip(
        onClick = onClick, enabled = enabled, border = surfaceBorder(),
        label = { Text(label ?: "定时关闭") },
        icon = { Icon(painterResource(R.drawable.ic_sleep_timer), null, Modifier.size(16.dp)) },
    )
}

@Composable
private fun ChapterSeekBar(
    chapterId: String?,
    positionMs: StateFlow<Long>,
    duration: Long,
    seekable: Boolean,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val position by positionMs.collectAsStateWithLifecycle()
    var dragFraction by rememberSaveable(chapterId) { mutableStateOf<Float?>(null) }
    val progress = dragFraction ?: if (duration > 0) {
        (position.toDouble() / duration).toFloat().coerceIn(0f, 1f)
    } else {
        0f
    }
    val displayed = dragFraction?.let { (it.toDouble() * duration).roundToLong() } ?: position
    Column(modifier.fillMaxWidth()) {
        Slider(
            value = progress,
            enabled = seekable && duration > 0,
            onValueChange = { dragFraction = it },
            onValueChangeFinished = {
                dragFraction?.let { onSeek((it.toDouble() * duration).roundToLong()) }
                dragFraction = null
            },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(PlaybackMath.formatTime(displayed), style = MaterialTheme.typography.labelMedium)
            Text(
                if (duration > 0) PlaybackMath.formatTime(duration) else "—:—",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SeekButton(forward: Boolean, seconds: Int, enabled: Boolean, onClick: () -> Unit) {
    val icon = if (forward) {
        if (seconds == 15) Media3Resources.drawable.media3_icon_skip_forward_15
        else Media3Resources.drawable.media3_icon_skip_forward
    } else {
        if (seconds == 15) Media3Resources.drawable.media3_icon_skip_back_15
        else Media3Resources.drawable.media3_icon_skip_back
    }
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(50.dp)) {
        Icon(
            painterResource(icon),
            if (forward) "快进 $seconds 秒" else "快退 $seconds 秒",
            Modifier.size(32.dp),
        )
    }
}
