package com.lxpure.music.ui.library

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lxpure.music.data.repository.LibraryRepository
import com.lxpure.music.domain.model.Track
import com.lxpure.music.domain.model.UserPlaylist
import com.lxpure.music.ui.components.AlbumArtwork
import com.lxpure.music.ui.components.GlassCard
import com.lxpure.music.ui.components.SimpleTextInputDialog
import com.lxpure.music.ui.components.SyncDialogSystemBars
import com.lxpure.music.ui.theme.LocalLxColors

enum class LibraryCollectionType {
    FAVORITES,
    LOCAL,
    DOWNLOADS,
    HISTORY
}

private enum class PlaylistImportMode(val label: String, val icon: ImageVector) {
    LINK("歌单链接", Icons.Rounded.Link),
    BACKUP_FILE("备份文件", Icons.Rounded.FolderOpen)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen(
    hasReadySource: Boolean,
    favoritesCount: Int,
    localCount: Int,
    downloadsCount: Int,
    recentHistory: List<Track>,
    playlists: List<UserPlaylist>,
    isImportingPlaylist: Boolean,
    bottomPadding: androidx.compose.ui.unit.Dp,
    onOpenSettings: () -> Unit,
    onOpenSourceManager: () -> Unit,
    onOpenCollection: (LibraryCollectionType) -> Unit,
    onOpenPlaylist: (UserPlaylist) -> Unit,
    onPlayTrack: (Track) -> Unit,
    onCreatePlaylist: (String) -> Unit,
    onImportExternalPlaylist: (String) -> Unit,
    onImportBackupFile: () -> Unit = {},
    onOpenListeningReport: () -> Unit = {},
    onRenamePlaylist: (UserPlaylist, String) -> Unit = { _, _ -> },
    onDeletePlaylist: (UserPlaylist) -> Unit = {}
) {
    val lxColors = LocalLxColors.current
    val haptics = LocalHapticFeedback.current
    var showCreateDialog by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var actionMenuPlaylist by remember { mutableStateOf<UserPlaylist?>(null) }
    var renamingPlaylist by remember { mutableStateOf<UserPlaylist?>(null) }
    var deletingPlaylist by remember { mutableStateOf<UserPlaylist?>(null) }

    LaunchedEffect(playlists) {
        val liveIds = playlists.mapTo(HashSet(playlists.size)) { it.id }
        actionMenuPlaylist?.let { target ->
            if (target.id !in liveIds) actionMenuPlaylist = null
        }
        renamingPlaylist?.let { target ->
            if (target.id !in liveIds) renamingPlaylist = null
        }
        deletingPlaylist?.let { target ->
            if (target.id !in liveIds) deletingPlaylist = null
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
        contentPadding = PaddingValues(top = 12.dp, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        // Minimalist Header
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "音乐库",
                    style = MaterialTheme.typography.headlineLarge,
                    color = lxColors.textPrimary
                )

                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconButton(onClick = onOpenListeningReport) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = "聆听报告",
                            tint = lxColors.textPrimary
                        )
                    }
                    IconButton(
                        onClick = { if (!isImportingPlaylist) showImportDialog = true },
                        enabled = !isImportingPlaylist
                    ) {
                        if (isImportingPlaylist) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Link,
                                contentDescription = "导入歌单",
                                tint = lxColors.textPrimary
                            )
                        }
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = "设置",
                            tint = lxColors.textPrimary
                        )
                    }
                }
            }
        }

        // Gentle Cold-Start Source Onboarding Banner (disappears automatically once a source is ready!)
        if (!hasReadySource) {
            item {
                Box(modifier = Modifier.padding(horizontal = 18.dp)) {
                    GlassCard(
                        onClick = onOpenSourceManager,
                        cornerRadius = 20.dp
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    Brush.horizontalGradient(
                                        listOf(
                                            lxColors.accent.copy(alpha = 0.16f),
                                            Color(0xFF818CF8).copy(alpha = 0.10f)
                                        )
                                    )
                                )
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(lxColors.accent.copy(alpha = 0.2f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Rounded.Bolt, contentDescription = null, tint = lxColors.accent)
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "导入洛雪自定义源 (.js)",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = lxColors.textPrimary
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = "兼容洛雪 .js 自定义源协议，导入本地文件、脚本代码或自定义链接即可使用",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = lxColors.textSecondary
                                )
                            }
                            Icon(
                                imageVector = Icons.Rounded.ChevronRight,
                                contentDescription = null,
                                tint = lxColors.textTertiary
                            )
                        }
                    }
                }
            }
        }

        // 2x2 Minimalist Bento Grid
        item {
            Column(
                modifier = Modifier.padding(horizontal = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    BentoCollectionCard(
                        title = "我喜欢的",
                        subtitle = "$favoritesCount 首歌曲",
                        icon = Icons.Rounded.Favorite,
                        accentColor = Color(0xFFFB7185),
                        onClick = { onOpenCollection(LibraryCollectionType.FAVORITES) },
                        modifier = Modifier.weight(1f)
                    )
                    BentoCollectionCard(
                        title = "本地音乐",
                        subtitle = "$localCount 首音频",
                        icon = Icons.Rounded.FolderOpen,
                        accentColor = Color(0xFF38BDF8),
                        onClick = { onOpenCollection(LibraryCollectionType.LOCAL) },
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    BentoCollectionCard(
                        title = "离线下载",
                        subtitle = "$downloadsCount 首离线",
                        icon = Icons.Rounded.DownloadDone,
                        accentColor = Color(0xFF34D399),
                        onClick = { onOpenCollection(LibraryCollectionType.DOWNLOADS) },
                        modifier = Modifier.weight(1f)
                    )
                    BentoCollectionCard(
                        title = "最近播放",
                        subtitle = "${recentHistory.size} 条记录",
                        icon = Icons.Rounded.History,
                        accentColor = Color(0xFFA78BFA),
                        onClick = { onOpenCollection(LibraryCollectionType.HISTORY) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Continue Listening Strip
        if (recentHistory.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = "继续聆听",
                        style = MaterialTheme.typography.titleLarge,
                        color = lxColors.textPrimary,
                        modifier = Modifier.padding(horizontal = 20.dp)
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 18.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(recentHistory.take(10), key = { it.id }) { track ->
                            Column(
                                modifier = Modifier
                                    .width(124.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable { onPlayTrack(track) }
                            ) {
                                AlbumArtwork(
                                    url = track.coverUrl,
                                    contentDescription = track.title,
                                    size = 124.dp,
                                    cornerRadius = 16.dp
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = track.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = lxColors.textPrimary,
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
                        }
                    }
                }
            }
        }

        // User & Imported Playlists Section
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "我的歌单",
                    style = MaterialTheme.typography.titleLarge,
                    color = lxColors.textPrimary
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallActionPill(
                        icon = Icons.Rounded.Link,
                        label = if (isImportingPlaylist) "导入中" else "导入",
                        onClick = { if (!isImportingPlaylist) showImportDialog = true }
                    )
                    SmallActionPill(
                        icon = Icons.Rounded.Add,
                        label = "新建",
                        onClick = { showCreateDialog = true }
                    )
                }
            }
        }

        if (playlists.isEmpty()) {
            item {
                Box(modifier = Modifier.padding(horizontal = 18.dp)) {
                    GlassCard(onClick = { if (!isImportingPlaylist) showImportDialog = true }) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 28.dp, horizontal = 20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "还没有歌单",
                                style = MaterialTheme.typography.titleMedium,
                                color = lxColors.textPrimary
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "支持粘贴网易云 / QQ / 酷我歌单链接，或导入 .json / .lxmc 备份",
                                style = MaterialTheme.typography.bodyMedium,
                                color = lxColors.textSecondary,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }
        } else {
            items(playlists, key = { it.id }) { playlist ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .combinedClickable(
                            onClick = { onOpenPlaylist(playlist) },
                            onLongClickLabel = "歌单操作菜单",
                            onLongClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                actionMenuPlaylist = playlist
                            }
                        )
                        .padding(horizontal = 20.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AlbumArtwork(
                        url = playlist.coverUrl,
                        contentDescription = playlist.name,
                        size = 56.dp,
                        cornerRadius = 14.dp
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = playlist.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = lxColors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "${playlist.trackCount} 首歌曲" + if (!playlist.sourceUrl.isNullOrBlank()) " · 外部导入" else "",
                            style = MaterialTheme.typography.bodyMedium,
                            color = lxColors.textSecondary
                        )
                    }
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        tint = lxColors.textTertiary
                    )
                }
            }
        }
    }

    if (showCreateDialog) {
        SimpleTextInputDialog(
            title = "新建歌单",
            placeholder = "例如：深夜独处、通勤节奏",
            confirmLabel = "创建",
            onDismiss = { showCreateDialog = false },
            onConfirm = { name ->
                onCreatePlaylist(name)
                showCreateDialog = false
            }
        )
    }

    if (showImportDialog) {
        PlaylistImportSheet(
            onDismiss = { showImportDialog = false },
            onImportLink = { raw ->
                showImportDialog = false
                onImportExternalPlaylist(raw)
            },
            onImportBackupFile = {
                showImportDialog = false
                onImportBackupFile()
            }
        )
    }

    actionMenuPlaylist?.let { target ->
        val liveTarget = playlists.firstOrNull { it.id == target.id } ?: target
        ModalBottomSheet(
            onDismissRequest = { actionMenuPlaylist = null },
            containerColor = lxColors.surfaceElevated,
            contentColor = lxColors.textPrimary
        ) {
            SyncDialogSystemBars(useLightSystemBars = !lxColors.isDark)
            Column(modifier = Modifier.padding(bottom = 28.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AlbumArtwork(
                        url = liveTarget.coverUrl,
                        contentDescription = null,
                        size = 48.dp,
                        cornerRadius = 11.dp
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = liveTarget.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = lxColors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "${liveTarget.trackCount} 首歌曲" + if (!liveTarget.sourceUrl.isNullOrBlank()) " · 外部导入" else "",
                            style = MaterialTheme.typography.bodyMedium,
                            color = lxColors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 8.dp),
                    color = lxColors.hairline
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            actionMenuPlaylist = null
                            deletingPlaylist = null
                            renamingPlaylist = liveTarget
                        }
                        .padding(horizontal = 22.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = null,
                        tint = lxColors.accent,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.width(16.dp))
                    Text(
                        text = "重命名歌单",
                        style = MaterialTheme.typography.bodyLarge,
                        color = lxColors.textPrimary
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            actionMenuPlaylist = null
                            renamingPlaylist = null
                            deletingPlaylist = liveTarget
                        }
                        .padding(horizontal = 22.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = null,
                        tint = lxColors.danger,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.width(16.dp))
                    Text(
                        text = "删除歌单",
                        style = MaterialTheme.typography.bodyLarge,
                        color = lxColors.danger
                    )
                }
            }
        }
    }

    renamingPlaylist?.let { target ->
        SimpleTextInputDialog(
            title = "重命名歌单",
            placeholder = "输入新的歌单名称",
            confirmLabel = "保存",
            initialValue = target.name,
            maxLength = LibraryRepository.MAX_PLAYLIST_NAME_LENGTH,
            onDismiss = { renamingPlaylist = null },
            onConfirm = { newName ->
                renamingPlaylist = null
                onRenamePlaylist(target, newName)
            }
        )
    }

    deletingPlaylist?.let { target ->
        var isDeleting by remember(target.id) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!isDeleting) deletingPlaylist = null },
            title = { Text("删除歌单", style = MaterialTheme.typography.titleLarge) },
            text = {
                Text(
                    text = "确定要删除歌单「${target.name}」吗？此操作不可撤销。",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !isDeleting,
                    onClick = {
                        if (!isDeleting) {
                            isDeleting = true
                            deletingPlaylist = null
                            onDeletePlaylist(target)
                        }
                    }
                ) {
                    Text("删除", color = lxColors.danger)
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isDeleting,
                    onClick = { deletingPlaylist = null }
                ) {
                    Text("取消")
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaylistImportSheet(
    onDismiss: () -> Unit,
    onImportLink: (String) -> Unit,
    onImportBackupFile: () -> Unit
) {
    val lxColors = LocalLxColors.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var selectedMode by remember { mutableStateOf(PlaylistImportMode.LINK) }
    var rawUrlInput by remember { mutableStateOf("") }
    var submitted by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = lxColors.surfaceElevated,
        contentColor = lxColors.textPrimary
    ) {
        SyncDialogSystemBars(useLightSystemBars = !lxColors.isDark)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Sheet Title & Subtitle (matches Export Sheet visual hierarchy)
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = "导入歌单",
                    style = MaterialTheme.typography.titleLarge,
                    color = lxColors.textPrimary
                )
                Text(
                    text = "从外部平台链接或本地备份文件导入到音乐库",
                    style = MaterialTheme.typography.bodyMedium,
                    color = lxColors.textSecondary
                )
            }

            // Unified Segmented Mode Switcher (matches Settings quality/theme segmented pills)
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = lxColors.background,
                border = BorderStroke(0.8.dp, lxColors.hairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    PlaylistImportMode.entries.forEach { mode ->
                        val active = selectedMode == mode
                        Surface(
                            onClick = {
                                if (selectedMode != mode) {
                                    selectedMode = mode
                                    if (mode == PlaylistImportMode.BACKUP_FILE) {
                                        focusManager.clearFocus(force = true)
                                        keyboardController?.hide()
                                    }
                                }
                            },
                            shape = RoundedCornerShape(10.dp),
                            color = if (active) lxColors.accent else Color.Transparent,
                            modifier = Modifier.weight(1f)
                        ) {
                            Row(
                                modifier = Modifier.padding(vertical = 9.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = mode.icon,
                                    contentDescription = null,
                                    tint = if (active) MaterialTheme.colorScheme.onPrimary else lxColors.textSecondary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = mode.label,
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                                    ),
                                    color = if (active) MaterialTheme.colorScheme.onPrimary else lxColors.textSecondary
                                )
                            }
                        }
                    }
                }
            }

            // Equal-Height Unified Content Box (zero layout jump between tabs)
            when (selectedMode) {
                PlaylistImportMode.LINK -> {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = lxColors.background,
                        border = BorderStroke(0.8.dp, lxColors.hairline),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(132.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 14.dp, vertical = 12.dp)
                        ) {
                            if (rawUrlInput.isEmpty()) {
                                Text(
                                    text = "粘贴网易云 / QQ 音乐 / 酷我歌单链接或完整分享文案",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = lxColors.textTertiary,
                                    modifier = Modifier.padding(end = 24.dp)
                                )
                            }
                            val inputScrollState = rememberScrollState()
                            BasicTextField(
                                value = rawUrlInput,
                                onValueChange = { rawUrlInput = it },
                                textStyle = MaterialTheme.typography.bodyLarge.copy(color = lxColors.textPrimary),
                                cursorBrush = SolidColor(lxColors.accent),
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(end = if (rawUrlInput.isNotEmpty()) 26.dp else 0.dp)
                                    .verticalScroll(inputScrollState)
                            )
                            if (rawUrlInput.isNotEmpty()) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "清空",
                                    tint = lxColors.textTertiary,
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .size(18.dp)
                                        .clickable { rawUrlInput = "" }
                                )
                            }
                        }
                    }

                    Text(
                        text = "支持直接粘贴完整的 App 分享文本，自动识别短链并拉取全部曲目",
                        style = MaterialTheme.typography.bodySmall,
                        color = lxColors.textTertiary
                    )

                    val canSubmitLink = !submitted && rawUrlInput.isNotBlank()
                    Button(
                        onClick = {
                            val trimmed = rawUrlInput.trim()
                            if (!submitted && trimmed.isNotEmpty()) {
                                submitted = true
                                focusManager.clearFocus(force = true)
                                keyboardController?.hide()
                                onImportLink(trimmed)
                            }
                        },
                        enabled = canSubmitLink,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = lxColors.accent,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            disabledContainerColor = lxColors.accent.copy(alpha = 0.30f),
                            disabledContentColor = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.65f)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                    ) {
                        Text(
                            text = "立即导入歌单",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                        )
                    }
                }

                PlaylistImportMode.BACKUP_FILE -> {
                    Surface(
                        onClick = {
                            if (!submitted) {
                                submitted = true
                                onImportBackupFile()
                            }
                        },
                        shape = RoundedCornerShape(16.dp),
                        color = lxColors.background,
                        border = BorderStroke(0.8.dp, lxColors.hairline),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(132.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(lxColors.accentSoft),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.FolderOpen,
                                    contentDescription = null,
                                    tint = lxColors.accent,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                            Text(
                                text = "选择 .json / .lxmc 备份文件",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = lxColors.textPrimary
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = "兼容轻雪与原版洛雪音乐（LX Music）单歌单及全量备份",
                                style = MaterialTheme.typography.bodySmall,
                                color = lxColors.textSecondary,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Text(
                        text = "非破坏性合并恢复：保留已有曲目，自动去重合并收藏与同名歌单",
                        style = MaterialTheme.typography.bodySmall,
                        color = lxColors.textTertiary
                    )

                    Button(
                        onClick = {
                            if (!submitted) {
                                submitted = true
                                onImportBackupFile()
                            }
                        },
                        enabled = !submitted,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = lxColors.accent,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                    ) {
                        Text(
                            text = "选择备份文件",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BentoCollectionCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val lxColors = LocalLxColors.current
    GlassCard(
        modifier = modifier,
        cornerRadius = 18.dp,
        onClick = onClick
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(accentColor.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = accentColor, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.height(14.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = lxColors.textPrimary
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = lxColors.textSecondary
            )
        }
    }
}

@Composable
private fun SmallActionPill(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    val lxColors = LocalLxColors.current
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = lxColors.surfaceElevated
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(icon, contentDescription = null, tint = lxColors.accent, modifier = Modifier.size(15.dp))
            Text(label, style = MaterialTheme.typography.labelMedium, color = lxColors.textPrimary)
        }
    }
}
