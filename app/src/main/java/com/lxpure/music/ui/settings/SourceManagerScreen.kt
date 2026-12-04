package com.lxpure.music.ui.settings

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lxpure.music.core.userapi.ExportedScriptBundle
import com.lxpure.music.core.userapi.LxScriptParser
import com.lxpure.music.core.userapi.SourceUrlUtils
import com.lxpure.music.core.userapi.UserApiManager
import com.lxpure.music.domain.model.UserApiRuntimeStatus
import com.lxpure.music.domain.model.UserApiSource
import com.lxpure.music.ui.components.GlassCard
import com.lxpure.music.ui.components.SimpleTextInputDialog
import com.lxpure.music.ui.components.SmallPillBadge
import com.lxpure.music.ui.theme.LocalLxColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

private const val MAX_LOCAL_IMPORT_BYTES = LxScriptParser.MAX_BUNDLE_PAYLOAD_BYTES

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SourceManagerScreen(
    sources: List<UserApiSource>,
    userApiManager: UserApiManager,
    bottomPadding: Dp,
    onBack: () -> Unit,
    onMessage: (String) -> Unit
) {
    val lxColors = LocalLxColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var showUrlDialog by remember { mutableStateOf(false) }
    var showPasteDialog by remember { mutableStateOf(false) }
    var isImporting by remember { mutableStateOf(false) }
    var isUpdatingAll by remember { mutableStateOf(false) }
    var isExportMode by remember { mutableStateOf(false) }
    var isExporting by remember { mutableStateOf(false) }
    var selectedExportIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pendingExportBundle by remember { mutableStateOf<ExportedScriptBundle?>(null) }
    var testingIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var updatingIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pendingDeleteSource by remember { mutableStateOf<UserApiSource?>(null) }

    LaunchedEffect(sources, isExportMode) {
        if (!isExportMode) return@LaunchedEffect
        val validIds = sources.mapTo(HashSet()) { it.id }
        if (validIds.isEmpty()) {
            isExportMode = false
            selectedExportIds = emptySet()
            pendingExportBundle = null
        } else {
            val pruned = selectedExportIds.intersect(validIds)
            if (pruned.size != selectedExportIds.size) {
                selectedExportIds = pruned
            }
        }
    }

    BackHandler(enabled = isExportMode || isExporting) {
        if (!isExporting) {
            isExportMode = false
            selectedExportIds = emptySet()
            pendingExportBundle = null
        }
    }

    val exportFileCreator = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        val bundle = pendingExportBundle
        pendingExportBundle = null
        if (uri == null || bundle == null || isExporting) return@rememberLauncherForActivityResult
        scope.launch {
            isExporting = true
            try {
                val writeResult = withContext(Dispatchers.IO) {
                    runCatching {
                        val bytes = bundle.json.toByteArray(StandardCharsets.UTF_8)
                        val stream = runCatching {
                            context.contentResolver.openOutputStream(uri, "wt")
                        }.getOrNull() ?: context.contentResolver.openOutputStream(uri)
                            ?: error("无法写入目标文件")
                        stream.use { out ->
                            out.write(bytes)
                            out.flush()
                        }
                    }
                }
                writeResult.onSuccess {
                    isExportMode = false
                    selectedExportIds = emptySet()
                    val msg = if (bundle.skippedCount > 0) {
                        "已导出 ${bundle.exportedCount} 个音源（跳过 ${bundle.skippedCount} 个无效项）"
                    } else {
                        "已导出 ${bundle.exportedCount} 个音源"
                    }
                    onMessage(msg)
                }.onFailure { err ->
                    onMessage("导出失败：${err.message ?: "无法写入文件"}")
                }
            } finally {
                isExporting = false
            }
        }
    }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isEmpty() || isImporting) return@rememberLauncherForActivityResult
        scope.launch {
            isImporting = true
            try {
                val cappedUris = uris.take(LxScriptParser.MAX_BUNDLE_SCRIPT_COUNT)
                val overflowSkipped = (uris.size - cappedUris.size).coerceAtLeast(0)
                val batchMessage = withContext(Dispatchers.IO) {
                    val importedById = LinkedHashMap<String, UserApiSource>()
                    var skippedTotal = overflowSkipped
                    var firstError: String? = null

                    for (uri in cappedUris) {
                        val fileRes = try {
                            val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                                val out = ByteArrayOutputStream()
                                val buf = ByteArray(16 * 1024)
                                var total = 0
                                while (true) {
                                    val n = input.read(buf)
                                    if (n == -1) break
                                    total += n
                                    if (total > MAX_LOCAL_IMPORT_BYTES) {
                                        error("文件过大（上限 4 MB），请选择标准 .js 脚本或 .json 音源包")
                                    }
                                    out.write(buf, 0, n)
                                }
                                out.toByteArray()
                            } ?: error("无法读取该文件")
                            if (bytes.any { it == 0.toByte() }) {
                                error("该文件是二进制文件，不是有效的 JS 音源脚本或音源包")
                            }
                            val content = String(bytes, StandardCharsets.UTF_8)
                            Result.success(userApiManager.importRawPayload(content).getOrThrow())
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            Result.failure(t)
                        }
                        fileRes.onSuccess { batch ->
                            batch.imported.forEach { importedById[it.id] = it }
                            skippedTotal += batch.skippedCount
                        }.onFailure { err ->
                            skippedTotal++
                            if (firstError == null) {
                                firstError = err.message
                            }
                        }
                    }

                    if (importedById.isNotEmpty()) {
                        com.lxpure.music.core.userapi.SourceImportBatchResult(
                            imported = importedById.values.toList(),
                            skippedCount = skippedTotal
                        ).formatUserMessage()
                    } else {
                        "导入失败：${firstError ?: "未找到有效的音源脚本"}"
                    }
                }
                onMessage(batchMessage)
            } finally {
                isImporting = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
    ) {
        // Header
        val activeSelectedCount = sources.count { it.id in selectedExportIds }
        val allSelectedForExport = sources.isNotEmpty() && activeSelectedCount == sources.size

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isExportMode) {
                IconButton(
                    onClick = {
                        if (isExporting) return@IconButton
                        isExportMode = false
                        selectedExportIds = emptySet()
                        pendingExportBundle = null
                    },
                    enabled = !isExporting
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "取消", tint = lxColors.textPrimary)
                }
                Text(
                    text = "已选 $activeSelectedCount/${sources.size}",
                    style = MaterialTheme.typography.titleLarge,
                    color = lxColors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                )
                if (isExporting) {
                    CircularProgressIndicator(
                        modifier = Modifier.padding(end = 14.dp).size(20.dp),
                        strokeWidth = 2.dp,
                        color = lxColors.accent
                    )
                } else {
                    TextButton(
                        onClick = {
                            selectedExportIds = if (allSelectedForExport) {
                                emptySet()
                            } else {
                                sources.mapTo(LinkedHashSet()) { it.id }
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = if (allSelectedForExport) "全不选" else "全选",
                            style = MaterialTheme.typography.labelMedium,
                            color = lxColors.textSecondary
                        )
                    }
                    TextButton(
                        onClick = {
                            if (isExporting || pendingExportBundle != null) return@TextButton
                            val chosen = sources.filter { it.id in selectedExportIds }
                            LxScriptParser.buildExportBundle(chosen)
                                .onSuccess { bundle ->
                                    pendingExportBundle = bundle
                                    runCatching {
                                        exportFileCreator.launch(LxScriptParser.defaultExportFileName())
                                    }.onFailure {
                                        pendingExportBundle = null
                                        onMessage("无法打开系统保存窗口")
                                    }
                                }
                                .onFailure { err ->
                                    onMessage(err.message ?: "导出失败")
                                }
                        },
                        enabled = activeSelectedCount > 0,
                        modifier = Modifier.padding(end = 4.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "导出",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = if (activeSelectedCount > 0) lxColors.accent else lxColors.textTertiary
                        )
                    }
                }
            } else {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = lxColors.textPrimary)
                }
                Text(
                    text = "自定义音源管理",
                    style = MaterialTheme.typography.titleLarge,
                    color = lxColors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 4.dp)
                )
                if (isImporting || isUpdatingAll) {
                    CircularProgressIndicator(
                        modifier = Modifier.padding(end = 14.dp).size(20.dp),
                        strokeWidth = 2.dp,
                        color = lxColors.accent
                    )
                } else if (sources.isNotEmpty()) {
                    IconButton(
                        onClick = {
                            if (isUpdatingAll || isImporting || updatingIds.isNotEmpty() || testingIds.isNotEmpty()) {
                                return@IconButton
                            }
                            selectedExportIds = sources.mapTo(LinkedHashSet()) { it.id }
                            isExportMode = true
                        },
                        enabled = updatingIds.isEmpty() && testingIds.isEmpty()
                    ) {
                        Icon(
                            Icons.Rounded.IosShare,
                            contentDescription = "导出音源",
                            tint = lxColors.textSecondary,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    TextButton(
                        onClick = {
                            if (isUpdatingAll || updatingIds.isNotEmpty() || testingIds.isNotEmpty()) return@TextButton
                            scope.launch {
                                isUpdatingAll = true
                                try {
                                    val summary = userApiManager.updateAllSources()
                                    onMessage(summary.formatUserMessage())
                                } finally {
                                    isUpdatingAll = false
                                }
                            }
                        },
                        enabled = updatingIds.isEmpty() && testingIds.isEmpty(),
                        modifier = Modifier.padding(end = 4.dp)
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, tint = lxColors.accent, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("更新音源", style = MaterialTheme.typography.labelMedium, color = lxColors.accent)
                    }
                }
            }
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 10.dp, bottom = bottomPadding),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 3 Quick Import Methods
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ImportActionTile(
                        icon = Icons.Rounded.Link,
                        title = "在线链接",
                        subtitle = "粘贴 .js / .json",
                        enabled = !isImporting && !isExportMode,
                        onClick = { showUrlDialog = true },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .heightIn(min = 88.dp)
                    )
                    ImportActionTile(
                        icon = Icons.Rounded.FolderOpen,
                        title = "本地文件",
                        subtitle = "选择 .js / .json",
                        enabled = !isImporting && !isExportMode,
                        onClick = {
                            runCatching {
                                filePicker.launch(arrayOf("*/*"))
                            }.onFailure {
                                onMessage("无法打开系统文件选择器")
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .heightIn(min = 88.dp)
                    )
                    ImportActionTile(
                        icon = Icons.Rounded.Code,
                        title = "粘贴脚本",
                        subtitle = "源码 / 音源包",
                        enabled = !isImporting && !isExportMode,
                        onClick = { showPasteDialog = true },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .heightIn(min = 88.dp)
                    )
                }
            }

            if (sources.isEmpty()) {
                item {
                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 28.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "尚未添加任何音源",
                                style = MaterialTheme.typography.titleMedium,
                                color = lxColors.textPrimary,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            } else {
                itemsIndexed(sources, key = { _, s -> s.id }) { index, source ->
                    val canUpdateOnline = remember(source.sourceUrl) {
                        SourceUrlUtils.buildUpdateCandidateUrls(source.sourceUrl).isNotEmpty()
                    }
                    val isSelectedForExport = source.id in selectedExportIds
                    SourceItemCard(
                        source = source,
                        isTopPriority = index == 0,
                        isTesting = source.id in testingIds,
                        isUpdating = isUpdatingAll || source.id in updatingIds,
                        canUpdateOnline = canUpdateOnline,
                        isSelectionMode = isExportMode,
                        isSelected = isSelectedForExport,
                        onToggleSelect = {
                            if (isExporting) return@SourceItemCard
                            selectedExportIds = if (isSelectedForExport) {
                                selectedExportIds - source.id
                            } else {
                                selectedExportIds + source.id
                            }
                        },
                        onToggleEnabled = { enabled ->
                            scope.launch { userApiManager.toggleEnabled(source.id, enabled) }
                        },
                        onMoveUp = {
                            scope.launch { userApiManager.movePriorityUp(source.id) }
                        },
                        onTestHealth = {
                            if (source.id in testingIds) return@SourceItemCard
                            scope.launch {
                                testingIds = testingIds + source.id
                                try {
                                    userApiManager.testSourceHealth(source.id)
                                        .onSuccess { ms -> onMessage("${source.name} 解析可用 (${ms}ms)") }
                                        .onFailure { err -> onMessage("${source.name} 测试失败：${err.message}") }
                                } finally {
                                    testingIds = testingIds - source.id
                                }
                            }
                        },
                        onUpdateSource = {
                            if (source.id in updatingIds || isUpdatingAll) return@SourceItemCard
                            scope.launch {
                                updatingIds = updatingIds + source.id
                                try {
                                    val res = userApiManager.updateSingleSource(source.id)
                                    when {
                                        res.updated -> onMessage(
                                            "${res.sourceName} 已更新：${LxScriptParser.formatVersionBadge(res.oldVersion)} → ${LxScriptParser.formatVersionBadge(res.newVersion)}"
                                        )
                                        res.alreadyLatest -> onMessage(
                                            "${res.sourceName} 已是最新 (${LxScriptParser.formatVersionBadge(res.newVersion)})"
                                        )
                                        else -> onMessage("${res.sourceName} 更新失败：${res.errorMessage ?: "请稍后重试"}")
                                    }
                                } finally {
                                    updatingIds = updatingIds - source.id
                                }
                            }
                        },
                        onDelete = {
                            pendingDeleteSource = source
                        }
                    )
                }
            }
        }
    }

    pendingDeleteSource?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeleteSource = null },
            title = { Text("移除自定义音源", style = MaterialTheme.typography.titleLarge) },
            text = { Text("确定要移除音源「${target.name}」吗？", style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteSource = null
                        scope.launch {
                            userApiManager.removeSource(target.id)
                            onMessage("已移除音源：${target.name}")
                        }
                    }
                ) {
                    Text("移除", color = lxColors.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteSource = null }) { Text("取消") }
            }
        )
    }

    if (showUrlDialog) {
        SimpleTextInputDialog(
            title = "在线导入音源",
            placeholder = "https://.../lx-source.js",
            supportingText = "支持 GitHub Raw、CDN 或任意 HTTPS 直链托管的洛雪 .js 音源脚本与 Melora .json 音源包。",
            confirmLabel = "下载并启用",
            onDismiss = { showUrlDialog = false },
            onConfirm = { url ->
                showUrlDialog = false
                if (isImporting) return@SimpleTextInputDialog
                scope.launch {
                    isImporting = true
                    try {
                        userApiManager.importFromUrlPayload(url)
                            .onSuccess { onMessage(it.formatUserMessage()) }
                            .onFailure { onMessage("导入失败：${it.message}") }
                    } finally {
                        isImporting = false
                    }
                }
            }
        )
    }

    if (showPasteDialog) {
        SimpleTextInputDialog(
            title = "粘贴音源脚本或音源包",
            placeholder = "粘贴完整的洛雪 .js 脚本或 Melora JSON 音源包…",
            confirmLabel = "保存并启用",
            singleLine = false,
            onDismiss = { showPasteDialog = false },
            onConfirm = { code ->
                showPasteDialog = false
                if (isImporting) return@SimpleTextInputDialog
                scope.launch {
                    isImporting = true
                    try {
                        userApiManager.importRawPayload(code)
                            .onSuccess { onMessage(it.formatUserMessage()) }
                            .onFailure { onMessage("导入失败：${it.message}") }
                    } finally {
                        isImporting = false
                    }
                }
            }
        )
    }
}

@Composable
private fun ImportActionTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val lxColors = LocalLxColors.current
    GlassCard(modifier = modifier, cornerRadius = 16.dp, onClick = if (enabled) onClick else null) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) lxColors.accent else lxColors.textTertiary,
                modifier = Modifier.size(22.dp)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = if (enabled) lxColors.textPrimary else lxColors.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelMedium,
                color = lxColors.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourceItemCard(
    source: UserApiSource,
    isTopPriority: Boolean,
    isTesting: Boolean,
    isUpdating: Boolean,
    canUpdateOnline: Boolean,
    isSelectionMode: Boolean = false,
    isSelected: Boolean = false,
    onToggleSelect: () -> Unit = {},
    onToggleEnabled: (Boolean) -> Unit,
    onMoveUp: () -> Unit,
    onTestHealth: () -> Unit,
    onUpdateSource: () -> Unit,
    onDelete: () -> Unit
) {
    val lxColors = LocalLxColors.current
    val statusColor = when (source.status) {
        UserApiRuntimeStatus.READY -> lxColors.success
        UserApiRuntimeStatus.INITIALIZING -> lxColors.warning
        UserApiRuntimeStatus.ERROR -> lxColors.danger
        UserApiRuntimeStatus.IDLE -> lxColors.textTertiary
    }
    val statusText = when (source.status) {
        UserApiRuntimeStatus.READY -> source.errorMessage ?: source.latencyMs?.let { "就绪 · ${it}ms" } ?: "已就绪"
        UserApiRuntimeStatus.INITIALIZING -> "初始化中…"
        UserApiRuntimeStatus.ERROR -> source.errorMessage ?: "初始化失败"
        UserApiRuntimeStatus.IDLE -> "已停用"
    }

    GlassCard(
        cornerRadius = 18.dp,
        onClick = if (isSelectionMode) onToggleSelect else null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isSelectionMode) {
                    Icon(
                        imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                        contentDescription = if (isSelected) "已选择" else "未选择",
                        tint = if (isSelected) lxColors.accent else lxColors.textTertiary,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.width(12.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(statusColor)
                        )
                        Text(
                            text = source.name,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = lxColors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        SmallPillBadge(
                            text = LxScriptParser.formatVersionBadge(source.version),
                            background = lxColors.hairline,
                            contentColor = lxColors.textSecondary
                        )
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = "$statusText · 作者 ${source.author}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (source.status == UserApiRuntimeStatus.ERROR) lxColors.danger else lxColors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (!isSelectionMode) {
                    Spacer(Modifier.width(8.dp))

                    Switch(
                        checked = source.enabled,
                        onCheckedChange = onToggleEnabled,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                            checkedTrackColor = lxColors.accent
                        )
                    )
                }
            }

            if (source.supportedPlatforms.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    source.supportedPlatforms.forEach { (platform, qualities) ->
                        val maxQ = qualities.lastOrNull()?.uppercase().orEmpty()
                        SmallPillBadge(
                            text = "${platform.uppercase()} ${if (maxQ.isNotEmpty()) "· $maxQ" else ""}".trim(),
                            background = lxColors.accentSoft,
                            contentColor = lxColors.accent
                        )
                    }
                }
            }

            if (!isSelectionMode) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (!isTopPriority) {
                        TextButton(
                            onClick = onMoveUp,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Icon(Icons.Rounded.ArrowUpward, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(3.dp))
                            Text("上移", maxLines = 1)
                        }
                    }
                    TextButton(
                        onClick = onTestHealth,
                        enabled = source.enabled && !isTesting && !isUpdating,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        if (isTesting) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Rounded.Speed, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                        Spacer(Modifier.width(3.dp))
                        Text("测速", maxLines = 1)
                    }
                    if (canUpdateOnline) {
                        TextButton(
                            onClick = onUpdateSource,
                            enabled = !isUpdating && !isTesting,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            if (isUpdating) {
                                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                            Spacer(Modifier.width(3.dp))
                            Text("更新", maxLines = 1)
                        }
                    }
                    IconButton(onClick = onDelete) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除", tint = lxColors.danger, modifier = Modifier.size(19.dp))
                    }
                }
            }
        }
    }
}
