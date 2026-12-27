package com.lxpure.music.ui.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import coil.ImageLoader
import coil.imageLoader
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lxpure.music.core.player.PlaybackProgress
import com.lxpure.music.core.player.PlayerState
import com.lxpure.music.domain.model.ArtistParser
import com.lxpure.music.domain.model.ArtistRowLayoutPlanner
import com.lxpure.music.domain.model.AudioQuality
import kotlin.math.ceil
import com.lxpure.music.domain.model.DownloadRecord
import com.lxpure.music.domain.model.DownloadStatus
import com.lxpure.music.domain.model.PlaybackQueueSource
import com.lxpure.music.domain.model.QueueSourceType
import com.lxpure.music.domain.model.RepeatMode
import com.lxpure.music.domain.model.Track
import com.lxpure.music.domain.model.UserApiSource
import com.lxpure.music.ui.components.AlbumArtwork
import com.lxpure.music.ui.components.MiniEqualizerIndicator
import com.lxpure.music.ui.components.SyncDialogSystemBars
import com.lxpure.music.ui.theme.FluidAmbientBackground
import com.lxpure.music.ui.theme.LocalLxColors

@Immutable
private data class ArtistPickerData(
    val trackTitle: String,
    val album: String,
    val artists: List<String>
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FullPlayerScreen(
    state: PlayerState,
    progressFlow: StateFlow<PlaybackProgress>,
    isFavorite: Boolean,
    downloadRecord: DownloadRecord?,
    preferredQuality: AudioQuality,
    fluidAmbientEnabled: Boolean,
    showTranslationDefault: Boolean,
    onCollapse: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onSeek: (Long) -> Unit,
    onCycleRepeat: () -> Unit,
    onToggleFavorite: (Track) -> Unit,
    onAddToPlaylist: (Track) -> Unit,
    onDownload: (Track) -> Unit,
    onOpenQueue: () -> Unit,
    onSelectQuality: (AudioQuality) -> Unit,
    onSetSleepTimer: (Int?) -> Unit,
    readySources: List<UserApiSource> = emptyList(),
    onSelectSource: (String) -> Unit = {},
    onSwitchAlternateSource: () -> Unit = {},
    isExpanded: Boolean = true,
    onArtistClick: (String) -> Unit = {},
    imageLoader: ImageLoader? = null,
    onShareMessage: (String) -> Unit = {}
) {
    val track = state.currentTrack ?: return
    val liveProgress by progressFlow.collectAsState()
    val effectiveDurationMs = liveProgress.durationMs.takeIf { it > 0L } ?: state.durationMs
    val activeLyricIndex = remember(state.lyrics, liveProgress.positionMs) {
        state.lyrics.activeIndexAt(liveProgress.positionMs)
    }
    var showLyrics by remember { mutableStateOf(false) }
    var showTranslation by remember(showTranslationDefault) { mutableStateOf(showTranslationDefault) }
    var showQualitySheet by remember { mutableStateOf(false) }
    var showSleepSheet by remember { mutableStateOf(false) }
    var showShareSheet by remember { mutableStateOf(false) }
    var artistPickerData by remember { mutableStateOf<ArtistPickerData?>(null) }

    LaunchedEffect(isExpanded) {
        if (!isExpanded) {
            artistPickerData = null
            showQualitySheet = false
            showSleepSheet = false
            showShareSheet = false
        }
    }

    var isDraggingSlider by remember { mutableStateOf(false) }
    var sliderDragMs by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(track.id) {
        isDraggingSlider = false
        sliderDragMs = 0f
    }

    val currentOnCollapse by rememberUpdatedState(onCollapse)

    val artworkScale by animateFloatAsState(
        targetValue = if (state.isPlaying) 1.0f else 0.89f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 300f),
        label = "artworkScale"
    )

    // Non-clickable Surface + pointerInput blocks all unhandled taps/drags (e.g. on song title,
    // artist/album lines, or margins) from passing through to underlying track lists behind the overlay.
    Surface(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {},
        color = Color(0xFF090B10)
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            FluidAmbientBackground(
                palette = state.ambientPalette,
                enabled = fluidAmbientEnabled,
                immersive = true
            )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Drag-to-collapse top header
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .pointerInput(Unit) {
                        var totalDrag = 0f
                        detectVerticalDragGestures(
                            onDragEnd = {
                                if (totalDrag > 90f) currentOnCollapse()
                                totalDrag = 0f
                            },
                            onDragCancel = {
                                totalDrag = 0f
                            },
                            onVerticalDrag = { _, delta ->
                                totalDrag = (totalDrag + delta).coerceAtLeast(0f)
                            }
                        )
                    }
                    .padding(top = 8.dp, bottom = 6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .width(38.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.28f))
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    IconButton(onClick = onCollapse) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = "收起播放页",
                            tint = Color.White.copy(alpha = 0.85f),
                            modifier = Modifier.size(30.dp)
                        )
                    }

                    // Minimalist source & quality badge pill
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = Color.White.copy(alpha = 0.12f),
                        modifier = Modifier.clickable {
                            if (!track.isLocal) showQualitySheet = true
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = buildString {
                                    append(state.activeProviderName ?: track.source.displayName)
                                    state.activeQualityBadge?.let { append(" · $it") }
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White.copy(alpha = 0.9f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    IconButton(onClick = { showSleepSheet = true }) {
                        Icon(
                            imageVector = Icons.Rounded.Bedtime,
                            contentDescription = "睡眠定时",
                            tint = if (liveProgress.sleepTimerRemainingMs != null) {
                                Color(0xFF38BDF8)
                            } else {
                                Color.White.copy(alpha = 0.72f)
                            },
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }

            // Center Stage: Seamless toggle between Floating Cover & Immersive Lyrics
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                AnimatedContent(
                    targetState = showLyrics,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    label = "coverLyricSwitch"
                ) { lyricsVisible ->
                    if (!lyricsVisible) {
                        BoxWithConstraints(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            val artSize = minOf(
                                maxWidth * 0.84f,
                                (maxHeight - 54.dp).coerceAtLeast(110.dp)
                            )
                            val teaserGap = if (maxHeight < 280.dp) 12.dp else 24.dp
                            Column(
                                modifier = Modifier.fillMaxSize(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(artSize)
                                        .scale(artworkScale)
                                        .shadow(
                                            elevation = 32.dp,
                                            shape = RoundedCornerShape(26.dp),
                                            ambientColor = Color.Black.copy(alpha = 0.65f),
                                            spotColor = Color.Black.copy(alpha = 0.65f)
                                        )
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null
                                        ) { showLyrics = true }
                                ) {
                                    AlbumArtwork(
                                        url = track.coverUrl,
                                        contentDescription = track.title,
                                        size = 340.dp,
                                        cornerRadius = 26.dp,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }

                                Spacer(Modifier.height(teaserGap))

                                // Live single-line lyric teaser right under the cover
                                val currentLine = state.lyrics.lines.getOrNull(activeLyricIndex)?.text
                                Text(
                                    text = currentLine ?: if (state.isLoadingLyrics) "正在匹配歌词…" else "轻点封面查看沉浸歌词",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color.White.copy(alpha = if (currentLine != null) 0.84f else 0.50f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { showLyrics = true }
                                        .padding(horizontal = 8.dp)
                                )
                            }
                        }
                    } else {
                        ImmersiveLyricsView(
                            state = state,
                            activeIdx = activeLyricIndex,
                            showTranslation = showTranslation,
                            onSeekTo = onSeek,
                            onTapEmpty = { showLyrics = false },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }

            // Track Meta + Favorite Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.headlineMedium.copy(fontSize = 22.sp),
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(4.dp))
                    val handleOpenArtistPicker = remember(track.title, track.album, isExpanded) {
                        { parsedArtists: List<String> ->
                            if (isExpanded) {
                                artistPickerData = ArtistPickerData(
                                    trackTitle = track.title,
                                    album = track.album.replace(Regex("[\\r\\n]+"), " ").trim(),
                                    artists = parsedArtists
                                )
                            }
                        }
                    }
                    PlayerArtistAlbumRow(
                        rawArtist = track.artist,
                        structuredArtists = track.artistNames,
                        album = track.album,
                        onArtistClick = onArtistClick,
                        onOpenArtistPicker = handleOpenArtistPicker
                    )
                }

                IconButton(onClick = { onToggleFavorite(track) }) {
                    Icon(
                        imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = "喜欢",
                        tint = if (isFavorite) Color(0xFFFB7185) else Color.White.copy(alpha = 0.78f),
                        modifier = Modifier.size(26.dp)
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // Minimalist Capsule Progress Scrubber (replaces heavy default M3 Slider)
            val duration = effectiveDurationMs.coerceAtLeast(1L)
            val displayPos = if (isDraggingSlider) sliderDragMs.toLong() else liveProgress.positionMs
            val progressFraction = (displayPos.toFloat() / duration.toFloat()).coerceIn(0f, 1f)

            MinimalCapsuleProgressBar(
                trackKey = track.id,
                progress = progressFraction,
                isDragging = isDraggingSlider,
                onScrubStart = { fraction ->
                    isDraggingSlider = true
                    sliderDragMs = (fraction * duration).coerceIn(0f, duration.toFloat())
                },
                onScrub = { fraction ->
                    isDraggingSlider = true
                    sliderDragMs = (fraction * duration).coerceIn(0f, duration.toFloat())
                },
                onScrubEnd = { fraction ->
                    val target = (fraction * duration).toLong().coerceIn(0L, duration)
                    isDraggingSlider = false
                    if (effectiveDurationMs > 0L) {
                        onSeek(target)
                    }
                },
                onScrubCancel = {
                    isDraggingSlider = false
                },
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = formatTime(displayPos),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.72f)
                )
                liveProgress.sleepTimerRemainingMs?.let { remaining ->
                    Text(
                        text = "定时 ${formatTime(remaining)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFF38BDF8)
                    )
                }
                Text(
                    text = formatTime(effectiveDurationMs),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.72f)
                )
            }

            Spacer(Modifier.height(14.dp))

            // Core Transport Controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val nextA11yLabel = if (state.canSkipNext) "下一首" else "下一首（重新播放当前曲目）"

                IconButton(onClick = onCycleRepeat) {
                    val modeIcon = when (state.repeatMode) {
                        RepeatMode.LIST_LOOP -> Icons.Rounded.Repeat
                        RepeatMode.SEQUENTIAL -> Icons.AutoMirrored.Rounded.PlaylistPlay
                        RepeatMode.SHUFFLE -> Icons.Rounded.Shuffle
                        RepeatMode.SINGLE_LOOP -> Icons.Rounded.RepeatOne
                    }
                    Icon(
                        imageVector = modeIcon,
                        contentDescription = state.repeatMode.label,
                        tint = Color.White.copy(alpha = 0.82f),
                        modifier = Modifier.size(24.dp)
                    )
                }

                IconButton(onClick = onPrevious, modifier = Modifier.size(50.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.SkipPrevious,
                        contentDescription = if (state.canSkipPrevious) "上一首" else "上一首（重新播放当前曲目）",
                        tint = if (state.canSkipPrevious) Color.White else Color.White.copy(alpha = 0.44f),
                        modifier = Modifier.size(36.dp)
                    )
                }

                Surface(
                    onClick = onTogglePlayPause,
                    shape = CircleShape,
                    color = Color.White,
                    contentColor = Color(0xFF0A0B0F),
                    modifier = Modifier
                        .size(66.dp)
                        .semantics {
                            contentDescription = when {
                                state.isBuffering -> "正在缓冲，点击暂停"
                                state.isPlaying -> "暂停"
                                else -> "播放"
                            }
                        },
                    shadowElevation = 10.dp
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (state.isBuffering) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(28.dp),
                                strokeWidth = 2.6.dp,
                                color = Color(0xFF0A0B0F)
                            )
                        } else {
                            Icon(
                                imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(36.dp)
                            )
                        }
                    }
                }

                IconButton(onClick = onNext, modifier = Modifier.size(50.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = nextA11yLabel,
                        tint = if (state.canSkipNext) Color.White else Color.White.copy(alpha = 0.44f),
                        modifier = Modifier.size(36.dp)
                    )
                }

                IconButton(onClick = onOpenQueue) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                        contentDescription = "播放队列",
                        tint = Color.White.copy(alpha = 0.82f),
                        modifier = Modifier.size(25.dp)
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            // Minimalist Bottom Utility Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 14.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { showLyrics = !showLyrics }) {
                    Icon(
                        imageVector = Icons.Rounded.Lyrics,
                        contentDescription = "歌词",
                        tint = if (showLyrics) Color.White else Color.White.copy(alpha = 0.55f),
                        modifier = Modifier.size(22.dp)
                    )
                }
                if (state.lyrics.hasTranslation) {
                    IconButton(onClick = { showTranslation = !showTranslation }) {
                        Icon(
                            imageVector = Icons.Rounded.Translate,
                            contentDescription = "翻译歌词",
                            tint = if (showTranslation) Color.White else Color.White.copy(alpha = 0.45f),
                            modifier = Modifier.size(21.dp)
                        )
                    }
                }
                IconButton(onClick = { onAddToPlaylist(track) }) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.PlaylistAdd,
                        contentDescription = "添加到歌单",
                        tint = Color.White.copy(alpha = 0.72f),
                        modifier = Modifier.size(24.dp)
                    )
                }
                IconButton(onClick = { showShareSheet = true }) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = "分享歌曲",
                        tint = Color.White.copy(alpha = 0.70f),
                        modifier = Modifier.size(22.dp)
                    )
                }
                if (!track.isLocal) {
                    IconButton(onClick = { onDownload(track) }) {
                        when (downloadRecord?.status) {
                            DownloadStatus.QUEUED -> {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                    color = Color.White.copy(alpha = 0.85f)
                                )
                            }
                            DownloadStatus.DOWNLOADING -> {
                                if (downloadRecord.progress > 0.02f) {
                                    CircularProgressIndicator(
                                        progress = { downloadRecord.progress.coerceIn(0f, 1f) },
                                        modifier = Modifier.size(20.dp),
                                        strokeWidth = 2.2.dp,
                                        color = Color(0xFF34D399),
                                        trackColor = Color.White.copy(alpha = 0.22f)
                                    )
                                } else {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(20.dp),
                                        strokeWidth = 2.dp,
                                        color = Color.White.copy(alpha = 0.85f)
                                    )
                                }
                            }
                            DownloadStatus.COMPLETED -> {
                                Icon(
                                    imageVector = Icons.Rounded.DownloadDone,
                                    contentDescription = "已离线下载",
                                    tint = Color(0xFF34D399),
                                    modifier = Modifier.size(23.dp)
                                )
                            }
                            else -> {
                                Icon(
                                    imageVector = Icons.Rounded.Download,
                                    contentDescription = "离线下载",
                                    tint = Color.White.copy(alpha = 0.65f),
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    }

    if (showQualitySheet) {
        val lxColors = LocalLxColors.current
        ModalBottomSheet(
            onDismissRequest = { showQualitySheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = lxColors.surfaceElevated
        ) {
            SyncDialogSystemBars(
                useLightStatusBars = false,
                useLightNavigationBars = !lxColors.isDark
            )
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 10.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text("切换音质", style = MaterialTheme.typography.titleLarge, color = lxColors.textPrimary)
                Spacer(Modifier.height(6.dp))
                AudioQuality.entries.reversed().forEach { q ->
                    val normalizedBadge = state.activeQualityBadge?.substringBefore(" · ")?.trim()
                    val isCurrent = when {
                        normalizedBadge != null && AudioQuality.entries.any { it.badge.equals(normalizedBadge, ignoreCase = true) } ->
                            q.badge.equals(normalizedBadge, ignoreCase = true)
                        else -> q == preferredQuality
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (isCurrent) lxColors.accentSoft else Color.Transparent)
                            .clickable {
                                onSelectQuality(q)
                                showQualitySheet = false
                            }
                            .padding(horizontal = 14.dp, vertical = 13.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = q.label,
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal
                            ),
                            color = if (isCurrent) lxColors.accent else lxColors.textPrimary
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = q.badge,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = if (isCurrent) lxColors.accent else lxColors.textSecondary
                            )
                            if (isCurrent) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = "当前音质",
                                    tint = lxColors.accent,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }

                if (!track.isLocal && readySources.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider(color = lxColors.hairline)
                    Spacer(Modifier.height(10.dp))
                    Text("切换音源", style = MaterialTheme.typography.titleMedium, color = lxColors.textPrimary)
                    Spacer(Modifier.height(4.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(lxColors.hairline.copy(alpha = 0.45f))
                            .clickable {
                                onSwitchAlternateSource()
                                showQualitySheet = false
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SwapHoriz,
                                contentDescription = null,
                                tint = lxColors.accent,
                                modifier = Modifier.size(19.dp)
                            )
                            Text(
                                text = "自动换源重试（切换其他音源/平台）",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                color = lxColors.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = lxColors.textTertiary,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    Spacer(Modifier.height(4.dp))

                    readySources.forEach { src ->
                        val isActiveSource = state.activeStreamSourceId == src.id ||
                            (state.activeStreamSourceId == null && state.activeProviderName == src.name)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isActiveSource) lxColors.accentSoft else Color.Transparent)
                                .clickable {
                                    onSelectSource(src.id)
                                    showQualitySheet = false
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = src.name,
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    fontWeight = if (isActiveSource) FontWeight.SemiBold else FontWeight.Normal
                                ),
                                color = if (isActiveSource) lxColors.accent else lxColors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                src.latencyMs?.let { ms ->
                                    Text(
                                        text = "${ms}ms",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (isActiveSource) lxColors.accent else lxColors.textTertiary
                                    )
                                }
                                if (isActiveSource) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = "当前音源",
                                        tint = lxColors.accent,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSleepSheet) {
        val lxColors = LocalLxColors.current
        val sleepRemaining = liveProgress.sleepTimerRemainingMs
        val isSleepActive = sleepRemaining != null
        ModalBottomSheet(
            onDismissRequest = { showSleepSheet = false },
            containerColor = lxColors.surfaceElevated
        ) {
            SyncDialogSystemBars(
                useLightStatusBars = false,
                useLightNavigationBars = !lxColors.isDark
            )
            Column(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp).padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("睡眠定时", style = MaterialTheme.typography.titleLarge, color = lxColors.textPrimary)
                    if (sleepRemaining != null) {
                        Text(
                            text = "剩余 ${formatTime(sleepRemaining)}",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = lxColors.accent
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                listOf(null to "关闭定时", 15 to "15 分钟后暂停", 30 to "30 分钟后暂停", 45 to "45 分钟后暂停", 60 to "60 分钟后暂停")
                    .forEach { (mins, label) ->
                        val isSelected = mins == null && !isSleepActive
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isSelected) lxColors.accentSoft else Color.Transparent)
                                .clickable {
                                    onSetSleepTimer(mins)
                                    showSleepSheet = false
                                }
                                .padding(horizontal = 12.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                label,
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (isSelected) lxColors.accent else lxColors.textPrimary
                            )
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = lxColors.accent,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
            }
        }
    }

    artistPickerData?.let { picker ->
        ArtistPickerBottomSheet(
            data = picker,
            onDismiss = { artistPickerData = null },
            onSelectArtist = { selectedArtist ->
                artistPickerData = null
                onArtistClick(selectedArtist)
            }
        )
    }

    if (showShareSheet) {
        val resolvedImageLoader = imageLoader ?: LocalContext.current.imageLoader
        TrackShareBottomSheet(
            track = track,
            lyrics = state.lyrics,
            activeLyricIndex = activeLyricIndex,
            ambientPalette = state.ambientPalette,
            imageLoader = resolvedImageLoader,
            positionMs = liveProgress.positionMs,
            durationMs = effectiveDurationMs,
            onDismiss = { showShareSheet = false },
            onMessage = onShareMessage
        )
    }
}

@Composable
private fun PlayerArtistAlbumRow(
    rawArtist: String,
    structuredArtists: List<String>,
    album: String,
    onArtistClick: (String) -> Unit,
    onOpenArtistPicker: (List<String>) -> Unit,
    modifier: Modifier = Modifier
) {
    val artists = remember(rawArtist, structuredArtists) {
        ArtistParser.extractArtists(rawArtist = rawArtist, structuredArtists = structuredArtists)
    }
    val trimmedAlbum = remember(album) {
        album.replace(Regex("[\\r\\n]+"), " ").trim()
    }

    if (artists.isEmpty()) {
        val fallbackArtist = remember(rawArtist) { ArtistParser.fallbackDisplayName(rawArtist) }
        Box(
            modifier = modifier
                .fillMaxWidth()
                .heightIn(min = 30.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            Text(
                text = if (trimmedAlbum.isNotEmpty()) "$fallbackArtist · $trimmedAlbum" else fallbackArtist,
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White.copy(alpha = 0.62f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        return
    }

    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val artistStyle = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium)
    val chipTextStyle = MaterialTheme.typography.bodyMedium.copy(
        fontSize = 14.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.Medium
    )
    val albumStyle = MaterialTheme.typography.bodyLarge
    val badgeStyle = MaterialTheme.typography.labelMedium.copy(
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold
    )

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 30.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        val maxWidthPx = constraints.maxWidth.toFloat()
        val singleChevronPx = with(density) { (16.dp + 4.dp).toPx() } + 2f
        val chipChromePx = with(density) { 16.dp.toPx() } + 2f
        val minChipPx = with(density) { 34.dp.toPx() }
        val chipGapPx = with(density) { 6.dp.toPx() }
        val badgeChromePx = with(density) { (6.dp + 10.dp + 14.dp + 6.dp).toPx() } + 4f

        val albumFullWidthPx = remember(trimmedAlbum, albumStyle, textMeasurer, density.density, density.fontScale) {
            if (trimmedAlbum.isEmpty()) {
                0f
            } else {
                ceil(
                    textMeasurer.measure(
                        text = " · $trimmedAlbum",
                        style = albumStyle,
                        maxLines = 1,
                        softWrap = false
                    ).size.width.toFloat()
                ) + 2f
            }
        }
        val minAlbumDisplayPx = remember(albumStyle, textMeasurer, density.density, density.fontScale) {
            maxOf(
                ceil(
                    textMeasurer.measure(
                        text = " · 专辑…",
                        style = albumStyle,
                        maxLines = 1,
                        softWrap = false
                    ).size.width.toFloat()
                ) + 2f,
                with(density) { 56.dp.toPx() }
            )
        }
        val minTruncatedArtistPx = remember(artists.size, artistStyle, chipTextStyle, textMeasurer, density.density, density.fontScale) {
            if (artists.size == 1) {
                maxOf(
                    ceil(
                        textMeasurer.measure(
                            text = "歌手…",
                            style = artistStyle,
                            maxLines = 1,
                            softWrap = false
                        ).size.width.toFloat()
                    ) + 2f,
                    with(density) { 56.dp.toPx() }
                )
            } else {
                maxOf(
                    ceil(
                        textMeasurer.measure(
                            text = "歌手…",
                            style = chipTextStyle,
                            maxLines = 1,
                            softWrap = false
                        ).size.width.toFloat()
                    ) + chipChromePx,
                    with(density) { 64.dp.toPx() }
                )
            }
        }

        val plan = remember(
            artists,
            albumFullWidthPx,
            minAlbumDisplayPx,
            minTruncatedArtistPx,
            maxWidthPx,
            textMeasurer,
            density.density,
            density.fontScale,
            artistStyle,
            chipTextStyle,
            badgeStyle
        ) {
            ArtistRowLayoutPlanner.plan(
                artistCount = artists.size,
                maxWidth = maxWidthPx,
                artistWidthAt = { index ->
                    val name = artists[index]
                    if (artists.size == 1) {
                        ceil(
                            textMeasurer.measure(
                                text = name,
                                style = artistStyle,
                                maxLines = 1,
                                softWrap = false
                            ).size.width.toFloat()
                        ) + 2f
                    } else {
                        val textW = ceil(
                            textMeasurer.measure(
                                text = name,
                                style = chipTextStyle,
                                maxLines = 1,
                                softWrap = false
                            ).size.width.toFloat()
                        )
                        maxOf(textW + chipChromePx, minChipPx)
                    }
                },
                separatorWidth = chipGapPx,
                singleArtistChevronWidth = singleChevronPx,
                overflowBadgeWidthForHidden = { hidden ->
                    val badgeW = ceil(
                        textMeasurer.measure(
                            text = "+$hidden",
                            style = badgeStyle,
                            maxLines = 1,
                            softWrap = false
                        ).size.width.toFloat()
                    )
                    badgeW + badgeChromePx
                },
                albumFullWidth = albumFullWidthPx,
                minAlbumDisplayWidth = minAlbumDisplayPx,
                minTruncatedArtistWidth = minTruncatedArtistPx
            )
        }

        if (plan.visibleCount == 0 && !plan.showCompactSummaryOnly) {
            return@BoxWithConstraints
        }

        if (artists.size == 1) {
            val singleArtist = artists[0]
            val artistMaxWidthModifier = plan.singleArtistMaxWidth?.let { capPx ->
                Modifier.widthIn(max = with(density) { capPx.toDp() })
            } ?: Modifier.widthIn(max = maxWidth)

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = artistMaxWidthModifier
                        .defaultMinSize(minWidth = 36.dp, minHeight = 30.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clearAndSetSemantics {
                            contentDescription = "搜索歌手 $singleArtist"
                            role = Role.Button
                        }
                        .clickable(role = Role.Button) { onArtistClick(singleArtist) }
                        .padding(end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = singleArtist,
                        style = artistStyle,
                        color = Color.White.copy(alpha = 0.88f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.58f),
                        modifier = Modifier.size(16.dp)
                    )
                }

                if (plan.showAlbum && trimmedAlbum.isNotEmpty()) {
                    Text(
                        text = " · $trimmedAlbum",
                        style = albumStyle,
                        color = Color.White.copy(alpha = 0.52f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
            }
        } else if (plan.showCompactSummaryOnly) {
            Surface(
                shape = RoundedCornerShape(50),
                color = Color.White.copy(alpha = 0.16f),
                modifier = Modifier
                    .heightIn(min = 28.dp)
                    .clip(RoundedCornerShape(50))
                    .clearAndSetSemantics {
                        contentDescription = "查看全部 ${artists.size} 位歌手"
                        role = Role.Button
                    }
                    .clickable(role = Role.Button) { onOpenArtistPicker(artists) }
            ) {
                Row(
                    modifier = Modifier.padding(start = 10.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "共 ${artists.size} 位歌手",
                        style = badgeStyle,
                        color = Color.White.copy(alpha = 0.92f),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.72f),
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val visibleArtists = artists.take(plan.visibleCount)
                visibleArtists.forEachIndexed { idx, artistName ->
                    if (idx > 0) Spacer(Modifier.width(6.dp))
                    val chipWeightMod = if (plan.truncateSingleVisibleArtist && idx == 0) {
                        Modifier.weight(1f, fill = false)
                    } else {
                        Modifier
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color.White.copy(alpha = 0.10f),
                        modifier = chipWeightMod
                            .defaultMinSize(minWidth = 34.dp, minHeight = 28.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clearAndSetSemantics {
                                contentDescription = "搜索歌手 $artistName"
                                role = Role.Button
                            }
                            .clickable(role = Role.Button) { onArtistClick(artistName) }
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = artistName,
                                style = chipTextStyle,
                                color = Color.White.copy(alpha = 0.90f),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                if (plan.hiddenCount > 0) {
                    Spacer(Modifier.width(6.dp))
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = Color.White.copy(alpha = 0.17f),
                        modifier = Modifier
                            .heightIn(min = 28.dp)
                            .clip(RoundedCornerShape(50))
                            .clearAndSetSemantics {
                                contentDescription = "展开查看全部 ${artists.size} 位歌手"
                                role = Role.Button
                            }
                            .clickable(role = Role.Button) { onOpenArtistPicker(artists) }
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 10.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "+${plan.hiddenCount}",
                                style = badgeStyle,
                                color = Color.White.copy(alpha = 0.92f),
                                maxLines = 1,
                                softWrap = false
                            )
                            Icon(
                                imageVector = Icons.Rounded.ChevronRight,
                                contentDescription = null,
                                tint = Color.White.copy(alpha = 0.72f),
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                } else if (plan.showAlbum && trimmedAlbum.isNotEmpty()) {
                    Text(
                        text = " · $trimmedAlbum",
                        style = albumStyle,
                        color = Color.White.copy(alpha = 0.52f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ArtistPickerBottomSheet(
    data: ArtistPickerData,
    onDismiss: () -> Unit,
    onSelectArtist: (String) -> Unit
) {
    val lxColors = LocalLxColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = lxColors.surfaceElevated,
        contentColor = lxColors.textPrimary
    ) {
        SyncDialogSystemBars(
            useLightStatusBars = false,
            useLightNavigationBars = !lxColors.isDark
        )
        Column(modifier = Modifier.padding(bottom = 28.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "选择歌手搜索",
                        style = MaterialTheme.typography.titleLarge,
                        color = lxColors.textPrimary
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = buildString {
                            append("《${data.trackTitle}》")
                            if (data.album.isNotEmpty()) append(" · ${data.album}")
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = lxColors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(10.dp))
                Surface(
                    shape = RoundedCornerShape(50),
                    color = lxColors.accentSoft
                ) {
                    Text(
                        text = "共 ${data.artists.size} 位",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = lxColors.accent,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(top = 6.dp),
                color = lxColors.hairline
            )

            LazyColumn(
                modifier = Modifier.heightIn(max = 420.dp)
            ) {
                itemsIndexed(
                    items = data.artists,
                    key = { idx, artist -> "${idx}_$artist" }
                ) { _, artistName ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 54.dp)
                            .clearAndSetSemantics {
                                contentDescription = "搜索歌手 $artistName"
                                role = Role.Button
                            }
                            .clickable(role = Role.Button) { onSelectArtist(artistName) }
                            .padding(horizontal = 20.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(lxColors.accentSoft),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Person,
                                contentDescription = null,
                                tint = lxColors.accent,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                        Spacer(Modifier.width(13.dp))
                        Text(
                            text = artistName,
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                            color = lxColors.textPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(10.dp))
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            tint = lxColors.textTertiary,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Apple Music-inspired minimalist capsule scrubber:
 * 4dp hair-thin track at rest, smoothly expands to 8dp when scrubbed, zero bulky thumb bar.
 */
@Composable
private fun MinimalCapsuleProgressBar(
    trackKey: String,
    progress: Float,
    isDragging: Boolean,
    onScrubStart: (Float) -> Unit,
    onScrub: (Float) -> Unit,
    onScrubEnd: (Float) -> Unit,
    onScrubCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    var widthPx by remember { mutableFloatStateOf(1f) }
    var lastFraction by remember(trackKey) { mutableFloatStateOf(progress) }
    val currentOnScrubStart by rememberUpdatedState(onScrubStart)
    val currentOnScrub by rememberUpdatedState(onScrub)
    val currentOnScrubEnd by rememberUpdatedState(onScrubEnd)
    val currentOnScrubCancel by rememberUpdatedState(onScrubCancel)

    val trackHeight by animateDpAsState(
        targetValue = if (isDragging) 8.dp else 4.dp,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 420f),
        label = "capsuleTrackHeight"
    )

    Box(
        modifier = modifier
            .height(28.dp)
            .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(trackKey) {
                detectTapGestures { offset ->
                    val f = (offset.x / widthPx).coerceIn(0f, 1f)
                    lastFraction = f
                    currentOnScrubEnd(f)
                }
            }
            .pointerInput(trackKey) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        val f = (offset.x / widthPx).coerceIn(0f, 1f)
                        lastFraction = f
                        currentOnScrubStart(f)
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val f = (change.position.x / widthPx).coerceIn(0f, 1f)
                        lastFraction = f
                        currentOnScrub(f)
                    },
                    onDragEnd = { currentOnScrubEnd(lastFraction) },
                    onDragCancel = { currentOnScrubCancel() }
                )
            },
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(trackHeight)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = if (isDragging) 0.28f else 0.20f))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(progress.coerceIn(0f, 1f))
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = if (isDragging) 1.0f else 0.92f))
            )
        }
    }
}

@Composable
private fun ImmersiveLyricsView(
    state: PlayerState,
    activeIdx: Int,
    showTranslation: Boolean,
    onSeekTo: (Long) -> Unit,
    onTapEmpty: () -> Unit,
    modifier: Modifier = Modifier
) {
    val lines = state.lyrics.lines
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val isDragged by listState.interactionSource.collectIsDraggedAsState()
    var userScrollCooldown by remember { mutableStateOf(false) }

    LaunchedEffect(state.currentTrack?.id) {
        userScrollCooldown = false
        listState.scrollToItem(0)
    }

    LaunchedEffect(isDragged) {
        if (isDragged) {
            userScrollCooldown = true
        } else if (userScrollCooldown) {
            delay(3_500L)
            userScrollCooldown = false
        }
    }

    if (lines.isEmpty()) {
        Box(
            modifier = modifier.clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onTapEmpty
            ),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = if (state.isLoadingLyrics) "正在加载歌词…" else "暂无歌词\n轻点返回封面",
                style = MaterialTheme.typography.titleMedium,
                color = Color.White.copy(alpha = 0.62f),
                textAlign = TextAlign.Center
            )
        }
        return
    }

    BoxWithConstraints(modifier = modifier) {
        val viewportHeightPx = with(density) { maxHeight.toPx() }
        val anchorOffsetPx = -(viewportHeightPx * 0.34f).toInt()

        LaunchedEffect(activeIdx, anchorOffsetPx, isDragged, userScrollCooldown) {
            if (isDragged || userScrollCooldown) return@LaunchedEffect
            if (activeIdx in lines.indices) {
                listState.animateScrollToItem(
                    index = activeIdx,
                    scrollOffset = anchorOffsetPx
                )
            } else if (activeIdx < 0 && lines.isNotEmpty()) {
                listState.animateScrollToItem(index = 0)
            }
        }

        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(top = 120.dp, bottom = 240.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                .drawWithContent {
                    drawContent()
                    drawRect(
                        brush = Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.12f to Color.Black,
                            0.85f to Color.Black,
                            1f to Color.Transparent
                        ),
                        blendMode = BlendMode.DstIn
                    )
                }
        ) {
            itemsIndexed(lines) { index, line ->
                val isActive = index == activeIdx
                val scale by animateFloatAsState(
                    targetValue = if (isActive) 1.04f else 0.96f,
                    animationSpec = spring(stiffness = 380f),
                    label = "lrcScale"
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            userScrollCooldown = false
                            onSeekTo(line.timeMs)
                        }
                        .padding(start = 4.dp, end = 14.dp, top = 4.dp, bottom = 4.dp)
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            transformOrigin = TransformOrigin(0f, 0.5f)
                        }
                ) {
                    Text(
                        text = line.text,
                        fontSize = if (isActive) 22.sp else 18.sp,
                        lineHeight = if (isActive) 30.sp else 25.sp,
                        fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                        color = if (isActive) Color.White else Color.White.copy(alpha = 0.52f)
                    )
                    if (showTranslation && !line.translation.isNullOrBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = line.translation,
                            fontSize = if (isActive) 15.sp else 13.sp,
                            lineHeight = 20.sp,
                            color = if (isActive) Color.White.copy(alpha = 0.86f) else Color.White.copy(alpha = 0.40f)
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueBottomSheet(
    state: PlayerState,
    forceDarkStatusBar: Boolean = false,
    onDismiss: () -> Unit,
    onSelectIndex: (Int) -> Unit,
    onRemoveIndex: (Int) -> Unit,
    onClearQueue: () -> Unit,
    onCycleRepeat: (() -> Unit)? = null,
    onOpenQueueSource: ((PlaybackQueueSource) -> Unit)? = null
) {
    val lxColors = LocalLxColors.current
    val queueSource = state.queueSource
    val canJumpToSource = onOpenQueueSource != null &&
        queueSource != null &&
        queueSource.type != QueueSourceType.UNKNOWN &&
        queueSource.type != QueueSourceType.SEARCH
    val listState = rememberLazyListState()

    // Auto-center only on initial open so removing rows never snaps the user away from their scroll position
    LaunchedEffect(Unit) {
        if (state.currentIndex in state.queue.indices) {
            listState.scrollToItem((state.currentIndex - 2).coerceAtLeast(0))
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = lxColors.surfaceElevated,
        contentColor = lxColors.textPrimary
    ) {
        SyncDialogSystemBars(
            useLightStatusBars = !lxColors.isDark && !forceDarkStatusBar,
            useLightNavigationBars = !lxColors.isDark
        )
        Column(modifier = Modifier.padding(bottom = 24.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "当前播放队列",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f)
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (canJumpToSource) {
                        val targetSource = queueSource!!
                        TextButton(onClick = {
                            onDismiss()
                            onOpenQueueSource?.invoke(targetSource)
                        }) {
                            Text("原歌单", color = lxColors.accent)
                        }
                    }
                    if (state.queue.isNotEmpty()) {
                        TextButton(onClick = {
                            onClearQueue()
                            onDismiss()
                        }) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("清空")
                        }
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                val modeIcon = when (state.repeatMode) {
                    RepeatMode.LIST_LOOP -> Icons.Rounded.Repeat
                    RepeatMode.SEQUENTIAL -> Icons.AutoMirrored.Rounded.PlaylistPlay
                    RepeatMode.SHUFFLE -> Icons.Rounded.Shuffle
                    RepeatMode.SINGLE_LOOP -> Icons.Rounded.RepeatOne
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = lxColors.accentSoft,
                    modifier = Modifier
                        .heightIn(min = 34.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .semantics {
                            contentDescription = "播放模式：${state.repeatMode.label}，共 ${state.queue.size} 首，点击切换"
                        }
                        .then(
                            if (onCycleRepeat != null) {
                                Modifier.clickable(role = Role.Button, onClick = onCycleRepeat)
                            } else {
                                Modifier
                            }
                        )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = modeIcon,
                            contentDescription = null,
                            tint = lxColors.accent,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "${state.repeatMode.label} (${state.queue.size})",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = lxColors.textPrimary,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
                if (!queueSource?.title.isNullOrBlank()) {
                    Text(
                        text = "来自「${queueSource!!.title}」",
                        style = MaterialTheme.typography.bodySmall,
                        color = lxColors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            HorizontalDivider(color = lxColors.hairline)

            if (state.queue.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(40.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("队列空空如也", color = lxColors.textSecondary)
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.height(380.dp)
                ) {
                    itemsIndexed(state.queue, key = { idx, t -> "${t.id}_$idx" }) { index, track ->
                        val isCurrent = index == state.currentIndex
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectIndex(index) }
                                .padding(horizontal = 20.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (isCurrent) {
                                MiniEqualizerIndicator(isPlaying = state.isPlaying, color = lxColors.accent)
                                Spacer(Modifier.width(10.dp))
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = track.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = if (isCurrent) lxColors.accent else lxColors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = track.artist,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = lxColors.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(onClick = { onRemoveIndex(index) }) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "移出队列",
                                    tint = lxColors.textTertiary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatTime(ms: Long): String {
    if (ms <= 0L) return "00:00"
    val totalSec = ms / 1000
    val m = totalSec / 60
    val s = totalSec % 60
    return "%02d:%02d".format(m, s)
}
