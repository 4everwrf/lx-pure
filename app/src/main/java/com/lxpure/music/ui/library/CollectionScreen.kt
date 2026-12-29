package com.lxpure.music.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lxpure.music.core.musicsdk.FormatUtils
import com.lxpure.music.domain.model.DownloadRecord
import com.lxpure.music.domain.model.DownloadStatus
import com.lxpure.music.domain.model.Track
import com.lxpure.music.ui.components.AlbumArtwork
import com.lxpure.music.ui.components.SyncDialogSystemBars
import com.lxpure.music.ui.components.TrackListFastScroller
import com.lxpure.music.ui.components.TrackListItem
import com.lxpure.music.ui.theme.LocalLxColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CollectionDetailScreen(
    title: String,
    subtitle: String,
    tracks: List<Track>,
    currentTrackId: String?,
    isPlaying: Boolean,
    bottomPadding: Dp,
    isLoading: Boolean = false,
    showScanAction: Boolean = false,
    showClearAction: Boolean = false,
    showDeletePlaylistAction: Boolean = false,
    enableExportAction: Boolean = false,
    shareableSourceUrl: String? = null,
    enableTrackSearch: Boolean = false,
    searchScopeKey: String = "",
    allowBackToExitSearch: Boolean = true,
    emptyHint: String = "暂无歌曲",
    onBack: () -> Unit,
    onPlayAll: () -> Unit,
    onPlayTrackAt: (Int) -> Unit,
    onTrackMore: (Track) -> Unit,
    onShufflePlay: (() -> Unit)? = null,
    onScanLocal: (() -> Unit)? = null,
    onClearAction: (() -> Unit)? = null,
    onDeletePlaylist: (() -> Unit)? = null,
    onCopyTracksPlainText: (() -> Unit)? = null,
    onExportPlainTextFile: (() -> Unit)? = null,
    onExportLxJsonFile: (() -> Unit)? = null,
    onCopySourceUrl: ((String) -> Unit)? = null
) {
    val lxColors = LocalLxColors.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val searchFocusRequester = remember { FocusRequester() }

    var isSearchActive by remember(searchScopeKey) { mutableStateOf(false) }
    var searchQuery by remember(searchScopeKey) { mutableStateOf("") }
    var showExportSheet by remember(searchScopeKey) { mutableStateOf(false) }
    val canShowExportAction = enableExportAction && (tracks.isNotEmpty() || shareableSourceUrl != null)

    val normalizedQuery = remember(searchQuery) {
        PlaylistTrackSearchHelper.normalizeQuery(searchQuery)
    }
    val displayedTracks = remember(tracks, enableTrackSearch, normalizedQuery) {
        if (enableTrackSearch) {
            PlaylistTrackSearchHelper.filterTracks(tracks, normalizedQuery)
        } else {
            tracks.mapIndexed { idx, track -> IndexedPlaylistTrack(originalIndex = idx, track = track) }
        }
    }

    fun exitSearch() {
        searchQuery = ""
        isSearchActive = false
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
    }

    LaunchedEffect(tracks.isEmpty()) {
        if (tracks.isEmpty()) {
            isSearchActive = false
            searchQuery = ""
            if (enableTrackSearch) {
                focusManager.clearFocus(force = true)
                keyboardController?.hide()
            }
        }
    }

    BackHandler(enabled = enableTrackSearch && isSearchActive && allowBackToExitSearch) {
        exitSearch()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
    ) {
        // Minimalist Top App Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = lxColors.textPrimary)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = lxColors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = lxColors.textSecondary
                )
            }
            if (showScanAction && onScanLocal != null) {
                IconButton(onClick = onScanLocal) {
                    if (isLoading) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Refresh, contentDescription = "扫描本地音频", tint = lxColors.accent)
                    }
                }
            }
            if (showClearAction && onClearAction != null && tracks.isNotEmpty()) {
                IconButton(onClick = onClearAction) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "清空", tint = lxColors.textSecondary)
                }
            }
            if (enableTrackSearch && tracks.isNotEmpty()) {
                IconButton(
                    onClick = {
                        if (isSearchActive) {
                            exitSearch()
                        } else {
                            isSearchActive = true
                        }
                    }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = "搜索歌单内歌曲",
                        tint = if (isSearchActive) lxColors.accent else lxColors.textPrimary
                    )
                }
            }
            if (canShowExportAction) {
                IconButton(
                    onClick = {
                        focusManager.clearFocus(force = true)
                        keyboardController?.hide()
                        showExportSheet = true
                    }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.IosShare,
                        contentDescription = "导出或分享歌单",
                        tint = lxColors.textPrimary
                    )
                }
            }
            var showDeleteConfirm by remember { mutableStateOf(false) }
            var isDeleting by remember { mutableStateOf(false) }
            if (showDeletePlaylistAction && onDeletePlaylist != null) {
                IconButton(
                    onClick = { if (!isDeleting) showDeleteConfirm = true },
                    enabled = !isDeleting
                ) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除歌单", tint = lxColors.danger)
                }
            }
            if (showDeleteConfirm && onDeletePlaylist != null) {
                AlertDialog(
                    onDismissRequest = { showDeleteConfirm = false },
                    title = { Text("删除歌单", style = MaterialTheme.typography.titleLarge) },
                    text = { Text("确定要删除歌单「$title」吗？此操作不可撤销。", style = MaterialTheme.typography.bodyMedium) },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                if (!isDeleting) {
                                    isDeleting = true
                                    showDeleteConfirm = false
                                    onDeletePlaylist()
                                }
                            }
                        ) {
                            Text("删除", color = lxColors.danger)
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showDeleteConfirm = false }) { Text("取消") }
                    }
                )
            }
        }

        if (enableTrackSearch && isSearchActive && tracks.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = lxColors.surfaceElevated,
                    modifier = Modifier.weight(1f)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            tint = lxColors.textTertiary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Box(modifier = Modifier.weight(1f)) {
                            if (searchQuery.isEmpty()) {
                                Text(
                                    text = "搜索歌单内歌曲、歌手或专辑",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = lxColors.textTertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            BasicTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyLarge.copy(color = lxColors.textPrimary),
                                cursorBrush = SolidColor(lxColors.accent),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(
                                    onSearch = {
                                        focusManager.clearFocus(force = true)
                                        keyboardController?.hide()
                                    }
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(searchFocusRequester)
                            )
                        }
                        if (searchQuery.isNotEmpty()) {
                            Spacer(Modifier.width(6.dp))
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "清除",
                                tint = lxColors.textTertiary,
                                modifier = Modifier
                                    .size(20.dp)
                                    .clickable { searchQuery = "" }
                            )
                        }
                    }
                }
                TextButton(
                    onClick = { exitSearch() },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "取消",
                        style = MaterialTheme.typography.bodyLarge,
                        color = lxColors.accent
                    )
                }
            }
            LaunchedEffect(Unit) {
                searchFocusRequester.requestFocus()
                keyboardController?.show()
            }
        }

        if (tracks.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 32.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(emptyHint, style = MaterialTheme.typography.bodyLarge, color = lxColors.textSecondary)
                    if (showScanAction && onScanLocal != null) {
                        Spacer(Modifier.height(16.dp))
                        Button(
                            onClick = onScanLocal,
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = lxColors.accent,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            )
                        ) {
                            Text("扫描设备本地音乐")
                        }
                    }
                }
            }
        } else {
            val listState = rememberLazyListState()
            LaunchedEffect(normalizedQuery) {
                listState.scrollToItem(0)
            }
            val displayedCurrentTrackIndex = remember(displayedTracks, currentTrackId) {
                currentTrackId?.let { id -> displayedTracks.indexOfFirst { it.track.id == id } } ?: -1
            }
            val extraDockClearance = when {
                displayedTracks.size < 15 -> 0.dp
                displayedCurrentTrackIndex >= 0 -> 114.dp
                else -> 74.dp
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .then(if (enableTrackSearch && isSearchActive) Modifier.imePadding() else Modifier)
            ) {
                if (displayedTracks.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "未找到匹配的歌曲",
                                style = MaterialTheme.typography.titleMedium,
                                color = lxColors.textPrimary
                            )
                            Text(
                                text = "可尝试更换歌名、歌手或专辑关键词",
                                style = MaterialTheme.typography.bodyMedium,
                                color = lxColors.textSecondary
                            )
                            Spacer(Modifier.height(6.dp))
                            Button(
                                onClick = { searchQuery = "" },
                                shape = RoundedCornerShape(50),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = lxColors.accent,
                                    contentColor = MaterialTheme.colorScheme.onPrimary
                                ),
                                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp)
                            ) {
                                Text("清空搜索")
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = bottomPadding + extraDockClearance)
                    ) {
                        item {
                            if (normalizedQuery.isEmpty()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 18.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    PlaylistPlaybackActionButton(
                                        text = "播放全部",
                                        icon = Icons.Rounded.PlayArrow,
                                        onClick = onPlayAll,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (onShufflePlay != null) {
                                        PlaylistPlaybackActionButton(
                                            text = "随机播放",
                                            icon = Icons.Rounded.Shuffle,
                                            onClick = onShufflePlay,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                            } else {
                                Text(
                                    text = "找到 ${displayedTracks.size} 首匹配歌曲 · 点击播放将保留完整歌单队列",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = lxColors.textSecondary,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 18.dp, vertical = 10.dp)
                                )
                            }
                        }

                        items(displayedTracks, key = { "${it.track.id}_${it.originalIndex}" }) { item ->
                            TrackListItem(
                                track = item.track,
                                isCurrent = item.track.id == currentTrackId,
                                isPlaying = isPlaying && item.track.id == currentTrackId,
                                onClick = {
                                    if (isSearchActive) {
                                        focusManager.clearFocus(force = true)
                                        keyboardController?.hide()
                                    }
                                    onPlayTrackAt(item.originalIndex)
                                },
                                onMoreClick = { onTrackMore(item.track) }
                            )
                        }
                    }

                    TrackListFastScroller(
                        listState = listState,
                        trackCount = displayedTracks.size,
                        headerItemCount = 1,
                        currentTrackIndex = displayedCurrentTrackIndex,
                        bottomPadding = bottomPadding,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    }

    if (showExportSheet && canShowExportAction) {
        ModalBottomSheet(
            onDismissRequest = { showExportSheet = false },
            containerColor = lxColors.surfaceElevated,
            contentColor = lxColors.textPrimary
        ) {
            SyncDialogSystemBars(useLightSystemBars = !lxColors.isDark)
            Column(modifier = Modifier.padding(bottom = 28.dp)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 22.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = "导出歌单",
                        style = MaterialTheme.typography.titleLarge,
                        color = lxColors.textPrimary
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "$title · ${tracks.size} 首歌曲",
                        style = MaterialTheme.typography.bodyMedium,
                        color = lxColors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 8.dp),
                    color = lxColors.hairline
                )

                if (tracks.isNotEmpty()) {
                    if (onCopyTracksPlainText != null) {
                        ExportActionSheetRow(
                            icon = Icons.Rounded.ContentCopy,
                            title = "复制曲目文本（歌名 - 歌手）",
                            subtitle = "可直接粘贴至网易云 / QQ / 汽水音乐「文字导歌」",
                            onClick = {
                                showExportSheet = false
                                onCopyTracksPlainText()
                            }
                        )
                    }
                    if (onExportPlainTextFile != null) {
                        ExportActionSheetRow(
                            icon = Icons.Rounded.Description,
                            title = "导出纯文本文件 (.txt)",
                            subtitle = "保存每行一首的歌名与歌手列表",
                            onClick = {
                                showExportSheet = false
                                onExportPlainTextFile()
                            }
                        )
                    }
                    if (onExportLxJsonFile != null) {
                        ExportActionSheetRow(
                            icon = Icons.Rounded.Code,
                            title = "导出洛雪兼容歌单 (.json)",
                            subtitle = "兼容轻雪与原版洛雪音乐 (LX Music) 单列表导入",
                            onClick = {
                                showExportSheet = false
                                onExportLxJsonFile()
                            }
                        )
                    }
                }

                if (shareableSourceUrl != null && onCopySourceUrl != null) {
                    ExportActionSheetRow(
                        icon = Icons.Rounded.Link,
                        title = "复制原歌单链接",
                        subtitle = shareableSourceUrl,
                        onClick = {
                            showExportSheet = false
                            onCopySourceUrl(shareableSourceUrl)
                        }
                    )
                }
            }
        }
    }
}

@Composable
internal fun PlaylistPlaybackActionButton(
    text: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val lxColors = LocalLxColors.current
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 42.dp),
        shape = RoundedCornerShape(50),
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = lxColors.accentSoft,
            contentColor = lxColors.accent,
            disabledContainerColor = lxColors.accentSoft.copy(alpha = 0.45f),
            disabledContentColor = lxColors.accent.copy(alpha = 0.45f)
        ),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ExportActionSheetRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    val lxColors = LocalLxColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = lxColors.accent,
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = lxColors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = lxColors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun DownloadsDetailScreen(
    records: List<DownloadRecord>,
    currentTrackId: String?,
    isPlaying: Boolean,
    bottomPadding: Dp,
    onBack: () -> Unit,
    onPlayTrack: (Track) -> Unit,
    onPlayAllCompleted: ((List<Track>) -> Unit)? = null,
    onShufflePlayCompleted: ((List<Track>) -> Unit)? = null,
    onRetryDownload: ((Track) -> Unit)? = null,
    onDeleteDownload: (String) -> Unit
) {
    val lxColors = LocalLxColors.current
    val completedTracks = remember(records) {
        records.filter { it.status == DownloadStatus.COMPLETED }.map { it.track }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = lxColors.textPrimary)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text("离线下载", style = MaterialTheme.typography.titleLarge, color = lxColors.textPrimary)
                Text("已完成 ${completedTracks.size} 首 · 离线播放零流量", style = MaterialTheme.typography.bodyMedium, color = lxColors.textSecondary)
            }
        }

        if (records.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("暂无离线下载曲目", color = lxColors.textSecondary)
            }
        } else {
            LazyColumn(contentPadding = PaddingValues(bottom = bottomPadding)) {
                if (completedTracks.isNotEmpty() && (onPlayAllCompleted != null || onShufflePlayCompleted != null)) {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (onPlayAllCompleted != null) {
                                PlaylistPlaybackActionButton(
                                    text = "播放全部",
                                    icon = Icons.Rounded.PlayArrow,
                                    onClick = { onPlayAllCompleted(completedTracks) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (onShufflePlayCompleted != null) {
                                PlaylistPlaybackActionButton(
                                    text = "随机播放",
                                    icon = Icons.Rounded.Shuffle,
                                    onClick = { onShufflePlayCompleted(completedTracks) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
                itemsIndexed(records, key = { _, r -> r.trackId }) { _, record ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = record.status == DownloadStatus.COMPLETED || (record.status == DownloadStatus.FAILED && onRetryDownload != null)) {
                                if (record.status == DownloadStatus.COMPLETED) {
                                    onPlayTrack(record.track)
                                } else if (record.status == DownloadStatus.FAILED) {
                                    onRetryDownload?.invoke(record.track)
                                }
                            }
                            .padding(horizontal = 18.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AlbumArtwork(url = record.track.coverUrl, contentDescription = null, size = 48.dp, cornerRadius = 11.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = record.track.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = if (record.trackId == currentTrackId) lxColors.accent else lxColors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(3.dp))
                            val statusText = when (record.status) {
                                DownloadStatus.QUEUED -> "等待中…"
                                DownloadStatus.DOWNLOADING -> "下载中 ${(record.progress * 100).toInt()}%"
                                DownloadStatus.COMPLETED -> "${record.track.artist} · ${record.quality.badge} · ${FormatUtils.formatSize(record.totalBytes)}"
                                DownloadStatus.FAILED -> "失败：${record.errorMessage ?: "点击重试"}"
                            }
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (record.status == DownloadStatus.FAILED) lxColors.danger else lxColors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (record.status == DownloadStatus.DOWNLOADING) {
                                Spacer(Modifier.height(6.dp))
                                LinearProgressIndicator(
                                    progress = { record.progress },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(3.dp)
                                        .clip(RoundedCornerShape(50)),
                                    color = lxColors.accent,
                                    trackColor = lxColors.hairline
                                )
                            }
                        }
                        if (record.status == DownloadStatus.FAILED && onRetryDownload != null) {
                            IconButton(onClick = { onRetryDownload(record.track) }) {
                                Icon(Icons.Rounded.Refresh, contentDescription = "重试下载", tint = lxColors.accent)
                            }
                        }
                        IconButton(onClick = { onDeleteDownload(record.trackId) }) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除下载", tint = lxColors.textTertiary)
                        }
                    }
                }
            }
        }
    }
}
