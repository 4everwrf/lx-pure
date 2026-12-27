package com.lxpure.music.ui.player

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import coil.ImageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.lxpure.music.core.player.AmbientPalette
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.ParsedLyrics
import com.lxpure.music.domain.model.Track
import com.lxpure.music.ui.components.AlbumArtwork
import com.lxpure.music.ui.components.SyncDialogSystemBars
import com.lxpure.music.ui.components.optimizeCoverUrlForSize
import com.lxpure.music.ui.report.QrCodeMatrix
import com.lxpure.music.ui.theme.LocalLxColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.ceil

enum class TrackShareTheme(
    val label: String,
    val isDark: Boolean
) {
    DARK_AMBIENT(
        label = "暗夜氛围",
        isDark = true
    ),
    IVORY_PAPER(
        label = "象牙暖纸",
        isDark = false
    )
}

object TrackShareFormatter {
    const val PROJECT_BRAND_TITLE = "轻雪音乐 · LX Pure"
    const val PROJECT_TAGLINE = "开源纯净双端原生音乐播放器 · Android & iOS"
    const val APP_DOWNLOAD_URL = "https://github.com/4everwrf/lx-pure/releases"
    const val APP_DOWNLOAD_DISPLAY_URL = "github.com/4everwrf/lx-pure/releases"
    const val QR_CAPTION = "扫码下载"
    const val SHARE_FILE_PREFIX = "LXPure_Share_"
    const val CARD_WIDTH = 1080
    const val CARD_HEIGHT_WITH_LYRICS = 1760
    const val CARD_HEIGHT_COMPACT = 1420
    const val MAX_DYNAMIC_CARD_HEIGHT = 8192
    const val DEFAULT_SELECTED_LYRIC_LINES = 3

    private val instrumentalMarkers = listOf(
        "纯音乐",
        "没有填词",
        "无歌词",
        "暂无歌词",
        "instrumental"
    )

    fun buildOfficialTrackUrl(track: Track): String? {
        if (track.isLocal) return null
        val mid = track.songmid.trim()
        if (mid.isEmpty()) return null
        return when (track.source) {
            MusicSource.WY -> "https://music.163.com/#/song?id=$mid"
            MusicSource.TX -> "https://y.qq.com/n/ryqq/songDetail/$mid"
            MusicSource.KW -> "https://www.kuwo.cn/play_detail/$mid"
            MusicSource.SODA -> "https://music.douyin.com/qishui/share/track?track_id=$mid"
            MusicSource.KG, MusicSource.MG, MusicSource.LOCAL -> null
        }
    }

    fun extractSelectableLyricLines(lyrics: ParsedLyrics): List<Pair<Int, String>> {
        if (lyrics.isEmpty) return emptyList()
        return lyrics.lines.mapIndexedNotNull { idx, line ->
            val cleaned = line.text.replace(Regex("[\\r\\n]+"), " ").trim()
            if (cleaned.isEmpty() || isInstrumentalNotice(cleaned)) null else (idx to cleaned)
        }
    }

    fun defaultSelectedLyricIndices(
        lyrics: ParsedLyrics,
        activeIndex: Int,
        maxLines: Int = DEFAULT_SELECTED_LYRIC_LINES
    ): Set<Int> {
        if (maxLines <= 0) return emptySet()
        val selectable = extractSelectableLyricLines(lyrics)
        if (selectable.isEmpty()) return emptySet()

        if (activeIndex !in lyrics.lines.indices) {
            return selectable.take(maxLines).map { it.first }.toCollection(LinkedHashSet())
        }

        val anchorPos = selectable.indexOfFirst { it.first >= activeIndex }.let { found ->
            when {
                found >= 0 && selectable[found].first == activeIndex -> found
                found > 0 -> found - 1
                found == 0 -> 0
                else -> selectable.lastIndex
            }
        }

        val start = when {
            selectable.size <= maxLines -> 0
            anchorPos <= 0 -> 0
            anchorPos >= selectable.lastIndex -> selectable.size - maxLines
            else -> (anchorPos - (maxLines / 2)).coerceIn(0, selectable.size - maxLines)
        }
        val endExclusive = minOf(start + maxLines, selectable.size)
        return selectable.subList(start, endExclusive).map { it.first }.toCollection(LinkedHashSet())
    }

    fun toggleLyricSelection(
        selectedIndices: Set<Int>,
        targetIndex: Int,
        maxLines: Int? = null
    ): Set<Int> {
        if (targetIndex in selectedIndices) {
            return selectedIndices - targetIndex
        }
        if (maxLines != null && (maxLines <= 0 || selectedIndices.size >= maxLines)) {
            return selectedIndices
        }
        return selectedIndices + targetIndex
    }

    fun resolveSelectedLyricLines(
        selectableLines: List<Pair<Int, String>>,
        selectedIndices: Set<Int>
    ): List<String> {
        if (selectableLines.isEmpty() || selectedIndices.isEmpty()) return emptyList()
        return selectableLines
            .asSequence()
            .filter { (index, _) -> index in selectedIndices }
            .sortedBy { (index, _) -> index }
            .map { (_, text) -> text }
            .toList()
    }

    fun resolveEffectiveLyricLines(
        showLyrics: Boolean,
        selectedLines: List<String>
    ): List<String> {
        if (!showLyrics) return emptyList()
        return selectedLines
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
    }

    fun resolveEffectiveLyricLines(
        selectableLines: List<Pair<Int, String>>,
        selectedIndices: Set<Int>,
        showLyrics: Boolean
    ): List<String> = resolveEffectiveLyricLines(
        showLyrics = showLyrics,
        selectedLines = resolveSelectedLyricLines(selectableLines, selectedIndices)
    )

    fun buildLyricsCopyText(lyricLines: List<String>): String = lyricLines
        .asSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .joinToString("\n")

    fun extractLyricExcerpt(lyrics: ParsedLyrics, activeIndex: Int): List<String> {
        val selectable = extractSelectableLyricLines(lyrics)
        if (selectable.isEmpty()) return emptyList()
        val selected = defaultSelectedLyricIndices(lyrics, activeIndex, maxLines = DEFAULT_SELECTED_LYRIC_LINES)
        return resolveSelectedLyricLines(selectable, selected)
    }

    fun formatProgressTimestamp(ms: Long): String {
        if (ms <= 0L) return "00:00"
        val totalSeconds = ms / 1000L
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale.ROOT, "%02d:%02d", minutes, seconds)
    }

    fun formatHeaderTimestamp(
        positionMs: Long,
        durationMs: Long,
        isCompact: Boolean
    ): String {
        if (durationMs <= 0L) return ""
        val clampedPos = positionMs.coerceIn(0L, durationMs)
        val durText = formatProgressTimestamp(durationMs)
        return if (isCompact || clampedPos <= 0L) {
            durText
        } else {
            "${formatProgressTimestamp(clampedPos)} / $durText"
        }
    }

    fun computeProgressFraction(positionMs: Long, durationMs: Long): Float {
        if (durationMs <= 0L || positionMs <= 0L) return 0f
        if (positionMs >= durationMs) return 1f
        return (positionMs.toDouble() / durationMs.toDouble()).toFloat().coerceIn(0f, 1f)
    }

    fun resolveDynamicCardHeight(
        hasLyrics: Boolean,
        lyricTopY: Float,
        lyricBlockHeight: Float,
        bottomLyricGap: Float = 48f,
        footerHeight: Float = 246f
    ): Int {
        if (!hasLyrics) return CARD_HEIGHT_COMPACT
        val required = ceil((lyricTopY + lyricBlockHeight + bottomLyricGap + footerHeight).toDouble()).toInt()
        return maxOf(CARD_HEIGHT_WITH_LYRICS, required).coerceAtMost(MAX_DYNAMIC_CARD_HEIGHT)
    }

    fun resolveUnifiedCardHeight(lyricLines: List<String>): Int {
        val cleanLines = lyricLines
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
        if (cleanLines.isEmpty()) return CARD_HEIGHT_COMPACT

        val fontSize = computeUnifiedLyricFontSize(cleanLines)
        val lyricColumnWidthPx = 878f
        val lineHeightPx = fontSize * 1.62f * 1.16f
        val estimatedWrappedLines = cleanLines.sumOf { line ->
            val lineWidthPx = (weightedCharUnits(line) / 10f) * fontSize
            maxOf(1, ceil((lineWidthPx / lyricColumnWidthPx).toDouble()).toInt())
        }
        val estimatedLyricHeight = estimatedWrappedLines * lineHeightPx
        return resolveDynamicCardHeight(
            hasLyrics = true,
            lyricTopY = 1138f,
            lyricBlockHeight = estimatedLyricHeight
        )
    }

    fun computeUnifiedLyricFontSize(lyricLines: List<String>): Float {
        val count = lyricLines.count { it.isNotBlank() }
        return when {
            count <= 2 -> 42f
            count == 3 -> 38f
            count <= 6 -> 35f
            else -> 32f
        }
    }

    private fun weightedCharUnits(line: String): Int {
        var units = 0
        for (ch in line) {
            units += if (ch.code > 127) 10 else 6
        }
        return units
    }

    fun buildShareImageFileName(
        trackTitle: String,
        timestampMs: Long
    ): String {
        val safeName = trackTitle
            .replace(Regex("[^\\p{L}\\p{N}_-]+"), "_")
            .trim('_')
            .take(24)
            .ifBlank { "Track" }
        return "$SHARE_FILE_PREFIX${safeName}_$timestampMs.png"
    }

    fun buildShareText(track: Track, lyricExcerpt: String? = null): String = buildString {
        val cleanTitle = track.title.trim().ifEmpty { "未知曲目" }
        val cleanArtist = track.artist.trim().ifEmpty { "未知歌手" }
        append("《$cleanTitle》- $cleanArtist")
        val cleanExcerpt = lyricExcerpt
            ?.lines()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.joinToString(" / ")
            ?.takeIf { it.isNotEmpty() }
        if (cleanExcerpt != null) {
            append("\n「$cleanExcerpt」")
        }
        val officialUrl = buildOfficialTrackUrl(track)
        if (officialUrl != null) {
            append("\n$officialUrl")
        }
        append("\n轻雪音乐 (LX Pure) 下载：$APP_DOWNLOAD_URL")
    }

    private fun isInstrumentalNotice(line: String): Boolean {
        val lower = line.lowercase(Locale.ROOT).trim()
        if (lower.isEmpty()) return true
        if (lower == "music" || lower == "纯音乐") return true
        return instrumentalMarkers.any { marker ->
            lower.contains(marker) && lower.length <= 28
        }
    }
}

internal object TrackShareCardRenderer {
    const val CARD_WIDTH = TrackShareFormatter.CARD_WIDTH
    const val CARD_HEIGHT_WITH_LYRICS = TrackShareFormatter.CARD_HEIGHT_WITH_LYRICS
    const val CARD_HEIGHT_COMPACT = TrackShareFormatter.CARD_HEIGHT_COMPACT
    const val MAX_DYNAMIC_CARD_HEIGHT = TrackShareFormatter.MAX_DYNAMIC_CARD_HEIGHT
    private const val FOOTER_HEIGHT = 246f
    private const val LYRIC_TOP_GAP = 38f
    private const val LYRIC_BOTTOM_GAP = 48f
    private const val LYRIC_LINE_SPACING_MULT = 1.62f
    private const val MAX_CACHED_SHARE_CARDS = 5

    private val cachedDownloadQrMatrix: QrCodeMatrix by lazy {
        QrCodeMatrix.encode(TrackShareFormatter.APP_DOWNLOAD_URL)
    }

    data class SaveResult(
        val savedToGallery: Boolean,
        val displayMessage: String,
        val fallbackFile: File? = null
    )

    suspend fun saveCardToGallery(
        context: Context,
        imageLoader: ImageLoader,
        track: Track,
        lyricLines: List<String>,
        ambientPalette: AmbientPalette,
        theme: TrackShareTheme = TrackShareTheme.DARK_AMBIENT,
        positionMs: Long = 0L,
        durationMs: Long = track.durationMs
    ): Result<SaveResult> = withContext(Dispatchers.IO) {
        try {
            val pngBytes = renderCardPngBytes(
                context = context,
                imageLoader = imageLoader,
                track = track,
                lyricLines = lyricLines,
                ambientPalette = ambientPalette,
                theme = theme,
                positionMs = positionMs,
                durationMs = durationMs
            )
            val fileName = TrackShareFormatter.buildShareImageFileName(
                trackTitle = track.title,
                timestampMs = System.currentTimeMillis()
            )

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/LXPure")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: error("无法创建相册图片条目")
                try {
                    resolver.openOutputStream(uri)?.use { out ->
                        out.write(pngBytes)
                        out.flush()
                    } ?: error("无法写入相册图片")
                    val complete = ContentValues().apply {
                        put(MediaStore.Images.Media.IS_PENDING, 0)
                    }
                    resolver.update(uri, complete, null, null)
                } catch (t: Throwable) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw t
                }
                Result.success(
                    SaveResult(
                        savedToGallery = true,
                        displayMessage = "歌曲分享海报已保存至相册 Pictures/LXPure"
                    )
                )
            } else {
                val file = writeCardToCache(context, fileName, pngBytes)
                Result.success(
                    SaveResult(
                        savedToGallery = false,
                        displayMessage = "已生成歌曲分享海报，请选择保存或分享",
                        fallbackFile = file
                    )
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun buildShareCardIntent(
        context: Context,
        imageLoader: ImageLoader,
        track: Track,
        lyricLines: List<String>,
        ambientPalette: AmbientPalette,
        theme: TrackShareTheme = TrackShareTheme.DARK_AMBIENT,
        positionMs: Long = 0L,
        durationMs: Long = track.durationMs
    ): Result<Intent> = withContext(Dispatchers.IO) {
        try {
            val pngBytes = renderCardPngBytes(
                context = context,
                imageLoader = imageLoader,
                track = track,
                lyricLines = lyricLines,
                ambientPalette = ambientPalette,
                theme = theme,
                positionMs = positionMs,
                durationMs = durationMs
            )
            val fileName = "${TrackShareFormatter.SHARE_FILE_PREFIX}${System.currentTimeMillis()}.png"
            val file = writeCardToCache(context, fileName, pngBytes)
            Result.success(buildShareIntentForFile(context, file))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    fun buildShareIntentForFile(
        context: Context,
        file: File
    ): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("LX Pure 歌曲海报", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(shareIntent, "分享海报图片").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun writeCardToCache(context: Context, fileName: String, pngBytes: ByteArray): File {
        val dir = File(context.cacheDir, "share_posters").apply { mkdirs() }
        pruneOldCards(dir)
        val outFile = File(dir, fileName)
        FileOutputStream(outFile).use { fos ->
            fos.write(pngBytes)
            fos.flush()
        }
        return outFile
    }

    private fun pruneOldCards(dir: File) {
        val existing = dir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: return
        if (existing.size >= MAX_CACHED_SHARE_CARDS) {
            existing.drop(MAX_CACHED_SHARE_CARDS - 1).forEach { runCatching { it.delete() } }
        }
    }

    private data class MeasuredPosterLayout(
        val cardHeight: Int,
        val marginX: Float,
        val contentRight: Float,
        val contentW: Float,
        val hasLyrics: Boolean,
        val isCompact: Boolean,
        val effectiveDurationMs: Long,
        val hasProgress: Boolean,
        val clampedPositionMs: Long,
        val progressFraction: Float,
        val inkColor: Int,
        val mutedColor: Int,
        val accentColor: Int,
        val dividerColor: Int,
        val trackBgColor: Int,
        val coverBorderColor: Int,
        val serifBold: Typeface,
        val serifRegular: Typeface,
        val sansMedium: Typeface,
        val sansRegular: Typeface,
        val monoBold: Typeface,
        val monoRegular: Typeface,
        val discTop: Float,
        val discPeek: Float,
        val discRadius: Float,
        val discCx: Float,
        val discCy: Float,
        val coverRect: RectF,
        val titleTopY: Float,
        val titleLayout: StaticLayout,
        val artistPaint: TextPaint,
        val artistTopY: Float,
        val artistH: Float,
        val compactTimePaint: TextPaint,
        val progressBarCy: Float,
        val lyricTextLeft: Float,
        val lyricTextW: Int,
        val lyricTopY: Float,
        val lyricLayout: StaticLayout?,
        val footerDividerY: Float,
        val lyricStageBottom: Float
    )

    private fun measureGalleryPosterLayout(
        track: Track,
        lyricLines: List<String>,
        theme: TrackShareTheme,
        positionMs: Long,
        durationMs: Long
    ): MeasuredPosterLayout {
        val w = CARD_WIDTH.toFloat()
        val marginX = 84f
        val contentRight = w - marginX
        val contentW = contentRight - marginX

        val hasLyrics = lyricLines.isNotEmpty()
        val isCompact = !hasLyrics
        val effectiveDurationMs = durationMs.takeIf { it > 0L } ?: track.durationMs.coerceAtLeast(0L)
        val hasProgress = effectiveDurationMs > 0L
        val clampedPositionMs = if (hasProgress) positionMs.coerceIn(0L, effectiveDurationMs) else 0L
        val progressFraction = TrackShareFormatter.computeProgressFraction(clampedPositionMs, effectiveDurationMs)

        // V2 Gallery Edition Theme Tokens
        val inkColor = if (theme.isDark) 0xFFF4F0E8.toInt() else 0xFF191D24.toInt()
        val mutedColor = if (theme.isDark) 0xFF9DA8B8.toInt() else 0xFF5B6472.toInt()
        val accentColor = if (theme.isDark) 0xFFE6B980.toInt() else 0xFF9B5938.toInt()
        val dividerColor = if (theme.isDark) 0x1AFFFFFF else 0x1F000000
        val trackBgColor = if (theme.isDark) 0x24FFFFFF else 0x1F000000
        val coverBorderColor = if (theme.isDark) 0x2EFFFFFF else 0x1C191D24

        val serifBold = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        val serifRegular = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
        val sansMedium = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        val sansRegular = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        val monoBold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        val monoRegular = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)

        val coverSize = when {
            hasLyrics -> 640f
            hasProgress -> 600f
            else -> 640f
        }
        val discTop = when {
            hasLyrics -> 124f
            hasProgress -> 116f
            else -> 126f
        }
        val discPeek = if (isCompact) 92f else 96f
        val discRadius = (coverSize * 0.445f).coerceAtLeast(1f)
        val discCx = w / 2f
        val discCy = discTop + discRadius

        val coverLeft = (w - coverSize) / 2f
        val coverTop = discTop + discPeek
        val coverRect = RectF(coverLeft, coverTop, coverLeft + coverSize, coverTop + coverSize)

        val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = mutedColor
            textSize = 26f
            typeface = sansMedium
            textAlign = Paint.Align.CENTER
        }
        val artistFm = artistPaint.fontMetrics
        val artistH = artistFm.descent - artistFm.ascent
        val compactTimePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = withAlpha(mutedColor, 215)
            textSize = 20f
            typeface = monoRegular
            letterSpacing = 0.04f
        }
        val compactProgressBlockH = if (isCompact && hasProgress) {
            26f + 6f + 30f + compactTimePaint.fontMetrics.descent
        } else {
            0f
        }

        val titleTopY = coverRect.bottom + if (isCompact && hasProgress) 34f else 38f
        val cleanTitle = track.title.trim().ifEmpty { "未知曲目" }
        var titleSize = if (isCompact) 66f else 58f
        val wrappedTitleSize = if (isCompact) 48f else 46f

        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = inkColor
            textSize = titleSize
            typeface = serifBold
        }
        var titleLayout = buildStaticLayout(
            text = cleanTitle,
            paint = titlePaint,
            width = contentW.toInt(),
            alignment = Layout.Alignment.ALIGN_CENTER,
            lineSpacingMult = 1.15f,
            maxLines = 2
        )
        if (titleLayout.lineCount > 1) {
            titleSize = wrappedTitleSize
            titlePaint.textSize = titleSize
            titleLayout = buildStaticLayout(
                text = cleanTitle,
                paint = titlePaint,
                width = contentW.toInt(),
                alignment = Layout.Alignment.ALIGN_CENTER,
                lineSpacingMult = 1.15f,
                maxLines = 2
            )
        }
        if (isCompact) {
            val compactFooterDividerY = CARD_HEIGHT_COMPACT.toFloat() - FOOTER_HEIGHT
            val maxCompactTitleHeight = (compactFooterDividerY - 30f - titleTopY - 14f - artistH - compactProgressBlockH)
                .coerceAtLeast(64f)
            while (titleLayout.height > maxCompactTitleHeight && titleSize > 34f) {
                titleSize = (titleSize - 2f).coerceAtLeast(34f)
                titlePaint.textSize = titleSize
                titleLayout = buildStaticLayout(
                    text = cleanTitle,
                    paint = titlePaint,
                    width = contentW.toInt(),
                    alignment = Layout.Alignment.ALIGN_CENTER,
                    lineSpacingMult = 1.15f,
                    maxLines = 2
                )
            }
            if (titleLayout.height > maxCompactTitleHeight) {
                titleLayout = buildStaticLayout(
                    text = cleanTitle,
                    paint = titlePaint,
                    width = contentW.toInt(),
                    alignment = Layout.Alignment.ALIGN_CENTER,
                    lineSpacingMult = 1.15f,
                    maxLines = 1
                )
            }
        }

        val artistTopY = titleTopY + titleLayout.height.toFloat() + 14f
        var y = artistTopY + artistH

        var progressBarCy = y
        if (hasProgress) {
            y += if (isCompact) 26f else 28f
            progressBarCy = y + 6f
            y = if (isCompact) {
                progressBarCy + 30f + compactTimePaint.fontMetrics.descent
            } else {
                progressBarCy + 10f
            }
        }

        val lyricTextLeft = marginX + 34f
        val lyricTextW = (contentRight - lyricTextLeft).toInt().coerceAtLeast(120)
        val lyricTopY = y + LYRIC_TOP_GAP

        var lyricLayout: StaticLayout? = null
        val cardHeight: Int
        if (hasLyrics) {
            val displayLyric = lyricLines.joinToString("\n")
            val lyricFontSize = TrackShareFormatter.computeUnifiedLyricFontSize(lyricLines)
            val lyricPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = inkColor
                textSize = lyricFontSize
                typeface = serifRegular
            }
            var measured = buildStaticLayout(
                text = displayLyric,
                paint = lyricPaint,
                width = lyricTextW,
                alignment = Layout.Alignment.ALIGN_NORMAL,
                lineSpacingMult = LYRIC_LINE_SPACING_MULT,
                maxLines = null
            )
            cardHeight = TrackShareFormatter.resolveDynamicCardHeight(
                hasLyrics = true,
                lyricTopY = lyricTopY,
                lyricBlockHeight = measured.height.toFloat(),
                bottomLyricGap = LYRIC_BOTTOM_GAP,
                footerHeight = FOOTER_HEIGHT
            )
            val maxLyricHeight = (cardHeight - FOOTER_HEIGHT - LYRIC_BOTTOM_GAP - lyricTopY).coerceAtLeast(120f)
            if (measured.height > maxLyricHeight) {
                var fittingLines = measured.lineCount
                while (fittingLines > 1 && measured.getLineBottom(fittingLines - 1) > maxLyricHeight) {
                    fittingLines -= 1
                }
                measured = buildStaticLayout(
                    text = displayLyric,
                    paint = lyricPaint,
                    width = lyricTextW,
                    alignment = Layout.Alignment.ALIGN_NORMAL,
                    lineSpacingMult = LYRIC_LINE_SPACING_MULT,
                    maxLines = fittingLines.coerceAtLeast(1)
                )
                while (measured.height > maxLyricHeight && fittingLines > 1) {
                    fittingLines -= 1
                    measured = buildStaticLayout(
                        text = displayLyric,
                        paint = lyricPaint,
                        width = lyricTextW,
                        alignment = Layout.Alignment.ALIGN_NORMAL,
                        lineSpacingMult = LYRIC_LINE_SPACING_MULT,
                        maxLines = fittingLines
                    )
                }
            }
            lyricLayout = measured
        } else {
            cardHeight = CARD_HEIGHT_COMPACT
        }

        val footerDividerY = cardHeight.toFloat() - FOOTER_HEIGHT
        val lyricStageBottom = footerDividerY - LYRIC_BOTTOM_GAP

        return MeasuredPosterLayout(
            cardHeight = cardHeight,
            marginX = marginX,
            contentRight = contentRight,
            contentW = contentW,
            hasLyrics = hasLyrics,
            isCompact = isCompact,
            effectiveDurationMs = effectiveDurationMs,
            hasProgress = hasProgress,
            clampedPositionMs = clampedPositionMs,
            progressFraction = progressFraction,
            inkColor = inkColor,
            mutedColor = mutedColor,
            accentColor = accentColor,
            dividerColor = dividerColor,
            trackBgColor = trackBgColor,
            coverBorderColor = coverBorderColor,
            serifBold = serifBold,
            serifRegular = serifRegular,
            sansMedium = sansMedium,
            sansRegular = sansRegular,
            monoBold = monoBold,
            monoRegular = monoRegular,
            discTop = discTop,
            discPeek = discPeek,
            discRadius = discRadius,
            discCx = discCx,
            discCy = discCy,
            coverRect = coverRect,
            titleTopY = titleTopY,
            titleLayout = titleLayout,
            artistPaint = artistPaint,
            artistTopY = artistTopY,
            artistH = artistH,
            compactTimePaint = compactTimePaint,
            progressBarCy = progressBarCy,
            lyricTextLeft = lyricTextLeft,
            lyricTextW = lyricTextW,
            lyricTopY = lyricTopY,
            lyricLayout = lyricLayout,
            footerDividerY = footerDividerY,
            lyricStageBottom = lyricStageBottom
        )
    }

    private suspend fun renderCardPngBytes(
        context: Context,
        imageLoader: ImageLoader,
        track: Track,
        lyricLines: List<String>,
        ambientPalette: AmbientPalette,
        theme: TrackShareTheme,
        positionMs: Long,
        durationMs: Long
    ): ByteArray {
        val coverBitmap = loadCoverBitmapSafely(context, imageLoader, track.coverUrl)
        val cleanLyricLines = lyricLines
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()

        return withContext(Dispatchers.Default) {
            val layout = measureGalleryPosterLayout(
                track = track,
                lyricLines = cleanLyricLines,
                theme = theme,
                positionMs = positionMs,
                durationMs = durationMs
            )
            val bitmap = Bitmap.createBitmap(CARD_WIDTH, layout.cardHeight, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(bitmap)
                drawGallerySongSharePoster(
                    canvas = canvas,
                    layout = layout,
                    track = track,
                    palette = ambientPalette,
                    theme = theme,
                    coverBitmap = coverBitmap
                )
                val out = ByteArrayOutputStream(256 * 1024)
                bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
                out.toByteArray()
            } finally {
                bitmap.recycle()
            }
        }
    }

    private suspend fun loadCoverBitmapSafely(
        context: Context,
        imageLoader: ImageLoader,
        coverUrl: String?
    ): Bitmap? {
        val optimized = optimizeCoverUrlForSize(coverUrl, isThumbnail = false) ?: return null
        return withTimeoutOrNull(3_200L) {
            try {
                val request = ImageRequest.Builder(context)
                    .data(optimized)
                    .allowHardware(false)
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .size(720, 720)
                    .build()
                val res = imageLoader.execute(request) as? SuccessResult
                (res?.drawable as? BitmapDrawable)?.bitmap
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
        }
    }

    private fun drawGallerySongSharePoster(
        canvas: Canvas,
        layout: MeasuredPosterLayout,
        track: Track,
        palette: AmbientPalette,
        theme: TrackShareTheme,
        coverBitmap: Bitmap?
    ) {
        val w = CARD_WIDTH.toFloat()
        val h = layout.cardHeight.toFloat()
        val haloAnchorH = minOf(h, CARD_HEIGHT_WITH_LYRICS.toFloat())
        val marginX = layout.marginX
        val contentRight = layout.contentRight
        val contentW = layout.contentW

        val hasLyrics = layout.hasLyrics
        val isCompact = layout.isCompact
        val effectiveDurationMs = layout.effectiveDurationMs
        val hasProgress = layout.hasProgress
        val clampedPositionMs = layout.clampedPositionMs
        val progressFraction = layout.progressFraction

        val inkColor = layout.inkColor
        val mutedColor = layout.mutedColor
        val accentColor = layout.accentColor
        val dividerColor = layout.dividerColor
        val trackBgColor = layout.trackBgColor
        val coverBorderColor = layout.coverBorderColor

        val serifBold = layout.serifBold
        val sansRegular = layout.sansRegular
        val monoBold = layout.monoBold
        val monoRegular = layout.monoRegular

        // 1. Theme Backdrop + Soft Top-Center Elliptical Halo / Warm Wash
        val bgColors = if (theme.isDark) {
            intArrayOf(0xFF13151C.toInt(), 0xFF0D1016.toInt(), 0xFF090B10.toInt())
        } else {
            intArrayOf(0xFFF8F4EC.toInt(), 0xFFF3EEE4.toInt(), 0xFFEDE7DA.toInt())
        }
        canvas.drawRect(
            0f, 0f, w, h,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, 0f, h,
                    bgColors,
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        )

        if (theme.isDark) {
            val albumHaloPrimary = blendColor(palette.primary.toArgb(), 0xFF3A4458.toInt(), 0.25f)
            val albumHaloAccent = blendColor(palette.accent.toArgb(), accentColor, 0.45f)
            val haloCx = w * 0.5f
            val haloCy = haloAnchorH * 0.22f
            val haloRadius = (w * 0.58f).coerceAtLeast(1f)
            canvas.save()
            canvas.scale(1.36f, 0.74f, haloCx, haloCy)
            canvas.drawCircle(
                haloCx,
                haloCy,
                haloRadius,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        haloCx, haloCy, haloRadius,
                        intArrayOf(
                            withAlpha(albumHaloPrimary, 86),
                            withAlpha(albumHaloAccent, 30),
                            AndroidColor.TRANSPARENT
                        ),
                        floatArrayOf(0f, 0.52f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
            )
            canvas.restore()

            val goldMistRadius = (w * 0.44f).coerceAtLeast(1f)
            canvas.drawCircle(
                w * 0.5f,
                haloAnchorH * 0.14f,
                goldMistRadius,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        w * 0.5f, haloAnchorH * 0.14f, goldMistRadius,
                        intArrayOf(withAlpha(accentColor, 26), AndroidColor.TRANSPARENT),
                        floatArrayOf(0f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
            )
        } else {
            val washCx = w * 0.5f
            val washCy = haloAnchorH * 0.20f
            val washRadius = (w * 0.62f).coerceAtLeast(1f)
            val warmAlbumKiss = blendColor(0xFFEBD9C0.toInt(), palette.accent.toArgb(), 0.10f)
            canvas.save()
            canvas.scale(1.34f, 0.76f, washCx, washCy)
            canvas.drawCircle(
                washCx,
                washCy,
                washRadius,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        washCx, washCy, washRadius,
                        intArrayOf(withAlpha(warmAlbumKiss, 128), AndroidColor.TRANSPARENT),
                        floatArrayOf(0f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
            )
            canvas.restore()

            val paperShadowRadius = (w * 0.54f).coerceAtLeast(1f)
            val paperShadowCy = (h - 246f).coerceAtLeast(h * 0.86f)
            canvas.drawCircle(
                w * 0.85f,
                paperShadowCy,
                paperShadowRadius,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        w * 0.85f, paperShadowCy, paperShadowRadius,
                        intArrayOf(withAlpha(0xFFDFCEB6.toInt(), 74), AndroidColor.TRANSPARENT),
                        floatArrayOf(0f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
            )
        }

        // 2. Ultra-Minimal Gallery Header: accent dot + LX PURE on left; timestamp on right
        val headerBaseline = 86f
        canvas.drawCircle(
            marginX + 6f,
            headerBaseline - 7f,
            5.5f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentColor }
        )
        val headerBrandPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = withAlpha(inkColor, if (theme.isDark) 200 else 190)
            textSize = 21f
            typeface = monoBold
            letterSpacing = 0.22f
        }
        canvas.drawText("LX PURE", marginX + 24f, headerBaseline, headerBrandPaint)

        val headerStamp = TrackShareFormatter.formatHeaderTimestamp(
            positionMs = clampedPositionMs,
            durationMs = effectiveDurationMs,
            isCompact = isCompact
        )
        if (headerStamp.isNotEmpty()) {
            val stampPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = mutedColor
                textSize = 21f
                typeface = monoRegular
                textAlign = Paint.Align.RIGHT
                letterSpacing = 0.06f
            }
            canvas.drawText(headerStamp, contentRight, headerBaseline, stampPaint)
        }

        // 3. Centered LP Sleeve + Top-Peeking Vinyl Disc
        val discTop = layout.discTop
        val discPeek = layout.discPeek
        val discRadius = layout.discRadius
        val discCx = layout.discCx
        val discCy = layout.discCy
        val coverRect = layout.coverRect
        val coverTop = coverRect.top

        // Vinyl ambient drop shadow
        val vinylShadowRadius = (discRadius + 18f).coerceAtLeast(1f)
        canvas.drawCircle(
            discCx,
            discCy + 8f,
            vinylShadowRadius,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    discCx, discCy + 8f, vinylShadowRadius,
                    intArrayOf(
                        if (theme.isDark) 0x6E000000.toInt() else 0x38191D24,
                        AndroidColor.TRANSPARENT
                    ),
                    floatArrayOf(0.78f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        )

        // Vinyl LP body
        canvas.drawCircle(
            discCx,
            discCy,
            discRadius,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    discCx - discRadius * 0.16f,
                    discCy - discRadius * 0.32f,
                    discRadius,
                    intArrayOf(0xFF2B303B.toInt(), 0xFF14171F.toInt(), 0xFF0A0C11.toInt()),
                    floatArrayOf(0f, 0.56f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        )

        // Subtle metallic specular sheen across upper vinyl disc
        val vinylClip = Path().apply { addCircle(discCx, discCy, discRadius, Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(vinylClip)
        canvas.drawRect(
            discCx - discRadius,
            discTop,
            discCx + discRadius,
            coverTop + 20f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    discCx - discRadius * 0.72f, discTop,
                    discCx + discRadius * 0.72f, discTop + discPeek * 1.4f,
                    intArrayOf(
                        AndroidColor.TRANSPARENT,
                        withAlpha(AndroidColor.WHITE, 42),
                        withAlpha(accentColor, 34),
                        AndroidColor.TRANSPARENT
                    ),
                    floatArrayOf(0f, 0.38f, 0.62f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        )
        canvas.restore()

        // Microgrooves on top-peeking vinyl
        val groovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.3f
        }
        var gr = discRadius * 0.48f
        var grooveIdx = 0
        while (gr < discRadius - 10f) {
            groovePaint.color = withAlpha(AndroidColor.WHITE, if (grooveIdx % 3 == 0) 32 else 14)
            canvas.drawCircle(discCx, discCy, gr.coerceAtLeast(1f), groovePaint)
            gr += 10f
            grooveIdx += 1
        }

        // Crisp outer bevel highlight on LP edge
        canvas.drawCircle(
            discCx,
            discCy,
            (discRadius - 1.5f).coerceAtLeast(1f),
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1.8f
                color = withAlpha(accentColor, if (theme.isDark) 84 else 96)
            }
        )

        // Multi-layered soft elevation shadow under centered album sleeve
        val outerShadowRect = RectF(
            coverRect.left - 8f,
            coverRect.top + 16f,
            coverRect.right + 8f,
            coverRect.bottom + 34f
        )
        canvas.drawRoundRect(
            outerShadowRect, 30f, 30f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (theme.isDark) 0x52000000.toInt() else 0x22191D24
            }
        )
        val innerShadowRect = RectF(
            coverRect.left - 2f,
            coverRect.top - 4f,
            coverRect.right + 2f,
            coverRect.bottom + 14f
        )
        canvas.drawRoundRect(
            innerShadowRect, 26f, 26f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (theme.isDark) 0x6E000000.toInt() else 0x2C191D24
            }
        )

        drawAlbumCoverOrFallback(
            canvas = canvas,
            coverRect = coverRect,
            cornerRadius = 24f,
            coverBitmap = coverBitmap,
            accentColor = accentColor,
            inkColor = inkColor,
            borderColor = coverBorderColor,
            isDark = theme.isDark
        )

        // 4. Centered Serif Bold Track Title + Muted Artist · Album
        val footerDividerY = layout.footerDividerY
        val artistPaint = layout.artistPaint
        val artistFm = artistPaint.fontMetrics
        val compactTimePaint = layout.compactTimePaint

        canvas.save()
        canvas.translate(marginX, layout.titleTopY)
        layout.titleLayout.draw(canvas)
        canvas.restore()

        val artistLine = buildString {
            append(track.artist.trim().ifEmpty { "未知歌手" })
            val cleanAlbum = track.album.trim()
            if (cleanAlbum.isNotEmpty()) {
                append("  ·  ")
                append(cleanAlbum)
            }
        }
        canvas.drawText(
            ellipsize(artistLine, artistPaint, contentW),
            w / 2f,
            layout.artistTopY - artistFm.ascent,
            artistPaint
        )

        // 5. Hair-Thin Progress Horizon Line (when effectiveDurationMs > 0L)
        if (hasProgress) {
            val barLeft = coverRect.left
            val barRight = coverRect.right
            val barW = (barRight - barLeft).coerceAtLeast(1f)
            val barH = 4f
            val barCy = layout.progressBarCy
            val barTop = barCy - barH / 2f
            val barBottom = barCy + barH / 2f

            canvas.drawRoundRect(
                RectF(barLeft, barTop, barRight, barBottom),
                2f, 2f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply { color = trackBgColor }
            )

            val knobX = (barLeft + barW * progressFraction).coerceIn(barLeft, barRight)
            if (knobX > barLeft + 1f) {
                canvas.drawRoundRect(
                    RectF(barLeft, barTop, knobX, barBottom),
                    2f, 2f,
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        shader = LinearGradient(
                            barLeft, barCy, knobX.coerceAtLeast(barLeft + 1f), barCy,
                            intArrayOf(withAlpha(accentColor, 200), accentColor),
                            null,
                            Shader.TileMode.CLAMP
                        )
                    }
                )
            }

            // Crisp indicator dot with quiet halo
            val haloR = 13f
            canvas.drawCircle(
                knobX, barCy, haloR,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        knobX, barCy, haloR,
                        intArrayOf(withAlpha(accentColor, if (theme.isDark) 115 else 72), AndroidColor.TRANSPARENT),
                        floatArrayOf(0f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
            )
            canvas.drawCircle(
                knobX, barCy, 5.5f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentColor }
            )
            if (theme.isDark) {
                canvas.drawCircle(
                    knobX, barCy, 2.2f,
                    Paint(Paint.ANTI_ALIAS_FLAG).apply { color = inkColor }
                )
            }

            if (isCompact) {
                val timeBaseline = barCy + 30f
                compactTimePaint.textAlign = Paint.Align.LEFT
                canvas.drawText(TrackShareFormatter.formatProgressTimestamp(clampedPositionMs), barLeft, timeBaseline, compactTimePaint)
                compactTimePaint.textAlign = Paint.Align.RIGHT
                canvas.drawText(TrackShareFormatter.formatProgressTimestamp(effectiveDurationMs), barRight, timeBaseline, compactTimePaint)
            }
        }

        // 6. Borderless Editorial Lyrics (ONLY when lyricLines is non-empty; dynamic tall height, NO box!)
        val lyricLayout = layout.lyricLayout
        if (hasLyrics && lyricLayout != null) {
            val stageTop = layout.lyricTopY
            val stageBottom = layout.lyricStageBottom
            val maxLyricHeight = (stageBottom - stageTop).coerceAtLeast(120f)

            val barX = marginX + 6f
            val barWidth = 5f
            val lyricTextLeft = layout.lyricTextLeft
            val lyricTextW = layout.lyricTextW

            val drawnLyricHeight = lyricLayout.height.toFloat().coerceAtMost(maxLyricHeight)
            val blockTop = stageTop + ((maxLyricHeight - drawnLyricHeight) * 0.46f).coerceAtLeast(0f)

            // Giant delicate translucent opening quote watermark (~18% alpha in accent)
            val watermarkPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = withAlpha(accentColor, 46)
                textSize = 186f
                typeface = serifBold
            }
            val quoteBounds = Rect()
            watermarkPaint.getTextBounds("“", 0, 1, quoteBounds)
            val watermarkTop = (blockTop - 36f).coerceAtLeast(stageTop - 24f)
            canvas.drawText(
                "“",
                lyricTextLeft - 14f - quoteBounds.left.coerceAtLeast(0),
                watermarkTop - quoteBounds.top,
                watermarkPaint
            )

            // Hair-thin 5px vertical gradient accent bar beside lyrics
            val barTopY = (blockTop + 4f).coerceAtMost(stageBottom - 12f)
            val barBottomY = (blockTop + drawnLyricHeight - 4f).coerceIn(barTopY + 12f, stageBottom)
            canvas.drawRoundRect(
                RectF(barX, barTopY, barX + barWidth, barBottomY),
                barWidth / 2f,
                barWidth / 2f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = LinearGradient(
                        barX, barTopY, barX, barBottomY.coerceAtLeast(barTopY + 1f),
                        intArrayOf(accentColor, withAlpha(accentColor, 42)),
                        null,
                        Shader.TileMode.CLAMP
                    )
                }
            )

            // Left-aligned luminous serif lyrics with clipRect protection strictly bounded at stageBottom
            val clipHeight = (stageBottom - blockTop).coerceAtLeast(1f)
            canvas.save()
            canvas.translate(lyricTextLeft, blockTop)
            canvas.clipRect(0f, 0f, lyricTextW.toFloat(), clipHeight)
            lyricLayout.draw(canvas)
            canvas.restore()
        }

        // 7. Quiet 2-Line Colophon + Minimal Scannable QR Footer
        canvas.drawLine(
            marginX, footerDividerY, contentRight, footerDividerY,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = dividerColor
                strokeWidth = 1.4f
            }
        )

        drawProjectQrFooter(
            canvas = canvas,
            left = marginX,
            right = contentRight,
            topY = footerDividerY + 24f,
            titleColor = inkColor,
            urlColor = accentColor,
            stampColor = mutedColor,
            qrBorderColor = dividerColor,
            serifBold = serifBold,
            sansRegular = sansRegular,
            monoBold = monoBold
        )
    }

    private fun drawAlbumCoverOrFallback(
        canvas: Canvas,
        coverRect: RectF,
        cornerRadius: Float,
        coverBitmap: Bitmap?,
        accentColor: Int,
        inkColor: Int,
        borderColor: Int,
        isDark: Boolean
    ) {
        val clipPath = Path().apply { addRoundRect(coverRect, cornerRadius, cornerRadius, Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(clipPath)
        if (coverBitmap != null && !coverBitmap.isRecycled) {
            canvas.drawBitmap(
                coverBitmap,
                centerCropRect(coverBitmap.width, coverBitmap.height),
                coverRect,
                Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            )
        } else {
            canvas.drawRect(
                coverRect,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = LinearGradient(
                        coverRect.left, coverRect.top, coverRect.right, coverRect.bottom,
                        if (isDark) {
                            intArrayOf(0xFF1F2430.toInt(), 0xFF11141C.toInt())
                        } else {
                            intArrayOf(0xFFE7DFD1.toInt(), 0xFFD9CEBC.toInt())
                        },
                        null,
                        Shader.TileMode.CLAMP
                    )
                }
            )
            val size = coverRect.width().coerceAtLeast(1f)
            val fallbackStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.0056f).coerceIn(1.6f, 3f)
                color = withAlpha(accentColor, 150)
            }
            canvas.drawCircle(coverRect.centerX(), coverRect.centerY(), (size * 0.204f).coerceAtLeast(1f), fallbackStroke)
            canvas.drawCircle(coverRect.centerX(), coverRect.centerY(), (size * 0.119f).coerceAtLeast(1f), fallbackStroke)
            canvas.drawCircle(
                coverRect.centerX(), coverRect.centerY(), (size * 0.030f).coerceAtLeast(3f),
                Paint(Paint.ANTI_ALIAS_FLAG).apply { color = withAlpha(inkColor, 175) }
            )
        }
        canvas.restore()

        canvas.drawRoundRect(
            coverRect, cornerRadius, cornerRadius,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1.6f
                color = borderColor
            }
        )
    }

    private fun drawProjectQrFooter(
        canvas: Canvas,
        left: Float,
        right: Float,
        topY: Float,
        titleColor: Int,
        urlColor: Int,
        stampColor: Int,
        qrBorderColor: Int,
        serifBold: Typeface,
        sansRegular: Typeface,
        monoBold: Typeface
    ) {
        val qr = cachedDownloadQrMatrix
        val modulePx = (132 / qr.size).coerceAtLeast(1)
        val qrDrawPx = modulePx * qr.size
        val quietMargin = (modulePx * 4).toFloat()
        val qrBoxSize = qrDrawPx + quietMargin * 2f

        val qrBoxLeft = right - qrBoxSize
        val qrBoxRect = RectF(qrBoxLeft, topY, right, topY + qrBoxSize)

        // Pure white ISO 4-module quiet zone
        canvas.drawRoundRect(
            qrBoxRect, 12f, 12f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AndroidColor.WHITE }
        )

        // Crisp integer-aligned black QR modules (anti-alias OFF)
        val modulePaint = Paint().apply {
            isAntiAlias = false
            color = 0xFF0A0C10.toInt()
            style = Paint.Style.FILL
        }
        val qrOriginX = (qrBoxLeft + (qrBoxSize - qrDrawPx) / 2f).toInt()
        val qrOriginY = (topY + (qrBoxSize - qrDrawPx) / 2f).toInt()
        for (my in 0 until qr.size) {
            val py = (qrOriginY + my * modulePx).toFloat()
            for (mx in 0 until qr.size) {
                if (qr.isDark(mx, my)) {
                    val px = (qrOriginX + mx * modulePx).toFloat()
                    canvas.drawRect(px, py, px + modulePx, py + modulePx, modulePaint)
                }
            }
        }

        canvas.drawRoundRect(
            qrBoxRect, 12f, 12f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = qrBorderColor
                style = Paint.Style.STROKE
                strokeWidth = 1.4f
            }
        )

        val qrCapPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = stampColor
            textSize = 17f
            typeface = sansRegular
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(TrackShareFormatter.QR_CAPTION, qrBoxRect.centerX(), qrBoxRect.bottom + 22f, qrCapPaint)

        val leftMaxW = (qrBoxLeft - left - 28f).coerceAtLeast(240f)
        val brandPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = titleColor
            textSize = 32f
            typeface = serifBold
        }
        val urlPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = urlColor
            textSize = 21f
            typeface = monoBold
            letterSpacing = 0.02f
        }

        val brandFm = brandPaint.fontMetrics
        val urlFm = urlPaint.fontMetrics
        val line1Height = brandFm.descent - brandFm.ascent
        val line2Height = urlFm.descent - urlFm.ascent
        val lineGap = 15f
        val blockTop = qrBoxRect.centerY() - (line1Height + lineGap + line2Height) / 2f
        val line1Baseline = blockTop - brandFm.ascent
        val line2Baseline = blockTop + line1Height + lineGap - urlFm.ascent

        canvas.drawText(
            ellipsize(TrackShareFormatter.PROJECT_BRAND_TITLE, brandPaint, leftMaxW),
            left,
            line1Baseline,
            brandPaint
        )
        canvas.drawText(
            ellipsize(TrackShareFormatter.APP_DOWNLOAD_DISPLAY_URL, urlPaint, leftMaxW),
            left,
            line2Baseline,
            urlPaint
        )
    }

    private fun buildStaticLayout(
        text: String,
        paint: TextPaint,
        width: Int,
        alignment: Layout.Alignment,
        lineSpacingMult: Float,
        maxLines: Int? = null
    ): StaticLayout {
        val safeW = width.coerceAtLeast(100)
        val builder = StaticLayout.Builder
            .obtain(text, 0, text.length, paint, safeW)
            .setAlignment(alignment)
            .setLineSpacing(0f, lineSpacingMult)
            .setIncludePad(false)
        if (maxLines != null) {
            builder.setMaxLines(maxLines)
            builder.setEllipsize(TextUtils.TruncateAt.END)
        }
        return builder.build()
    }

    private fun centerCropRect(srcW: Int, srcH: Int): Rect {
        val size = minOf(srcW, srcH)
        val left = (srcW - size) / 2
        val top = (srcH - size) / 2
        return Rect(left, top, left + size, top + size)
    }

    private fun ellipsize(text: String, paint: TextPaint, maxWidth: Float): String =
        TextUtils.ellipsize(text, paint, maxWidth.coerceAtLeast(60f), TextUtils.TruncateAt.END).toString()

    private fun withAlpha(color: Int, alpha: Int): Int =
        AndroidColor.argb(alpha.coerceIn(0, 255), AndroidColor.red(color), AndroidColor.green(color), AndroidColor.blue(color))

    private fun blendColor(source: Int, target: Int, ratio: Float): Int {
        val t = ratio.coerceIn(0f, 1f)
        val r = (AndroidColor.red(source) * (1f - t) + AndroidColor.red(target) * t).toInt().coerceIn(0, 255)
        val g = (AndroidColor.green(source) * (1f - t) + AndroidColor.green(target) * t).toInt().coerceIn(0, 255)
        val b = (AndroidColor.blue(source) * (1f - t) + AndroidColor.blue(target) * t).toInt().coerceIn(0, 255)
        return AndroidColor.rgb(r, g, b)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackShareBottomSheet(
    track: Track,
    lyrics: ParsedLyrics,
    activeLyricIndex: Int,
    ambientPalette: AmbientPalette,
    imageLoader: ImageLoader,
    positionMs: Long = 0L,
    durationMs: Long = track.durationMs,
    onDismiss: () -> Unit,
    onMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lxColors = LocalLxColors.current

    // Snapshot playback progress once when sheet opens so live ticks do not flicker the preview
    val snapshotDurationMs = remember(track.id) {
        durationMs.takeIf { it > 0L } ?: track.durationMs.coerceAtLeast(0L)
    }
    val snapshotPositionMs = remember(track.id) {
        val clamped = positionMs.coerceAtLeast(0L)
        if (snapshotDurationMs > 0L) clamped.coerceAtMost(snapshotDurationMs) else clamped
    }

    val selectableLines = remember(lyrics) {
        TrackShareFormatter.extractSelectableLyricLines(lyrics)
    }
    var selectedTheme by remember(track.id) { mutableStateOf(TrackShareTheme.DARK_AMBIENT) }
    var selectedIndices by remember(track.id, lyrics) {
        mutableStateOf(
            TrackShareFormatter.defaultSelectedLyricIndices(
                lyrics = lyrics,
                activeIndex = activeLyricIndex,
                maxLines = TrackShareFormatter.DEFAULT_SELECTED_LYRIC_LINES
            )
        )
    }
    var showLyrics by remember(track.id, lyrics) {
        mutableStateOf(selectableLines.isNotEmpty())
    }
    var isLyricPickerExpanded by remember(track.id, lyrics) { mutableStateOf(false) }

    val effectiveLyricLines = remember(selectableLines, selectedIndices, showLyrics) {
        TrackShareFormatter.resolveEffectiveLyricLines(
            selectableLines = selectableLines,
            selectedIndices = selectedIndices,
            showLyrics = showLyrics
        )
    }
    var isExporting by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = { if (!isExporting) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = lxColors.surfaceElevated
    ) {
        SyncDialogSystemBars(
            useLightStatusBars = false,
            useLightNavigationBars = !lxColors.isDark
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header: 分享这首歌 + right-aligned 底色 ● ○ swatches (or exporting indicator)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "分享这首歌",
                    style = MaterialTheme.typography.titleLarge,
                    color = lxColors.textPrimary
                )
                if (isExporting) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = lxColors.accent
                        )
                        Text(
                            text = "生成高清海报…",
                            style = MaterialTheme.typography.labelMedium,
                            color = lxColors.textSecondary
                        )
                    }
                } else {
                    TrackShareThemeSwatches(
                        selectedTheme = selectedTheme,
                        enabled = !isExporting,
                        onSelectTheme = { selectedTheme = it }
                    )
                }
            }

            // Live Gallery Mini Preview Card reflecting active theme
            TrackShareMiniPreviewCard(
                track = track,
                lyricLines = effectiveLyricLines,
                ambientPalette = ambientPalette,
                theme = selectedTheme,
                positionMs = snapshotPositionMs,
                durationMs = snapshotDurationMs
            )

            // Inline Lyric Control Bar right inside THIS sheet
            if (selectableLines.isNotEmpty()) {
                TrackShareLyricPickerSection(
                    selectableLines = selectableLines,
                    selectedIndices = selectedIndices,
                    showLyrics = showLyrics,
                    expanded = showLyrics && isLyricPickerExpanded,
                    enabled = !isExporting,
                    onToggleShowLyrics = { checked ->
                        showLyrics = checked
                        if (!checked) {
                            isLyricPickerExpanded = false
                        } else if (selectedIndices.isEmpty()) {
                            selectedIndices = TrackShareFormatter.defaultSelectedLyricIndices(
                                lyrics = lyrics,
                                activeIndex = activeLyricIndex,
                                maxLines = TrackShareFormatter.DEFAULT_SELECTED_LYRIC_LINES
                            )
                        }
                    },
                    onToggleExpanded = {
                        if (showLyrics) {
                            isLyricPickerExpanded = !isLyricPickerExpanded
                        }
                    },
                    onToggleLine = { targetIdx ->
                        selectedIndices = TrackShareFormatter.toggleLyricSelection(
                            selectedIndices = selectedIndices,
                            targetIndex = targetIdx
                        )
                    },
                    onResetCurrent = {
                        val reset = TrackShareFormatter.defaultSelectedLyricIndices(
                            lyrics = lyrics,
                            activeIndex = activeLyricIndex,
                            maxLines = TrackShareFormatter.DEFAULT_SELECTED_LYRIC_LINES
                        )
                        selectedIndices = reset
                        reset
                    }
                )
            }

            // V2 Action Hierarchy: Full-width Primary CTA + 2 Balanced Secondary Buttons
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                val primaryBg = if (lxColors.isDark) Color(0xFFE6B980) else Color(0xFF9B5938)
                val primaryFg = if (lxColors.isDark) Color(0xFF15120E) else Color.White

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (isExporting) primaryBg.copy(alpha = 0.55f) else primaryBg,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(enabled = !isExporting) {
                            if (isExporting) return@clickable
                            val lyricsSnapshot = effectiveLyricLines
                            val themeSnapshot = selectedTheme
                            isExporting = true
                            try {
                                val job = scope.launch {
                                    try {
                                        TrackShareCardRenderer.buildShareCardIntent(
                                            context = context,
                                            imageLoader = imageLoader,
                                            track = track,
                                            lyricLines = lyricsSnapshot,
                                            ambientPalette = ambientPalette,
                                            theme = themeSnapshot,
                                            positionMs = snapshotPositionMs,
                                            durationMs = snapshotDurationMs
                                        ).onSuccess { intent ->
                                            onDismiss()
                                            runCatching { context.startActivity(intent) }
                                                .onFailure { onMessage("未找到可分享的应用") }
                                        }.onFailure { err ->
                                            onMessage("歌曲分享海报生成失败：${err.message ?: "请稍后重试"}")
                                        }
                                    } finally {
                                        isExporting = false
                                    }
                                }
                                if (job.isCancelled) {
                                    isExporting = false
                                }
                            } catch (t: Throwable) {
                                isExporting = false
                                throw t
                            }
                        }
                ) {
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Image,
                            contentDescription = null,
                            tint = primaryFg,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "分享海报图片",
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.3.sp
                            ),
                            color = primaryFg
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ShareSecondaryActionButton(
                        icon = Icons.Rounded.Download,
                        label = "保存相册",
                        enabled = !isExporting,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            if (isExporting) return@ShareSecondaryActionButton
                            val lyricsSnapshot = effectiveLyricLines
                            val themeSnapshot = selectedTheme
                            isExporting = true
                            try {
                                val job = scope.launch {
                                    try {
                                        TrackShareCardRenderer.saveCardToGallery(
                                            context = context,
                                            imageLoader = imageLoader,
                                            track = track,
                                            lyricLines = lyricsSnapshot,
                                            ambientPalette = ambientPalette,
                                            theme = themeSnapshot,
                                            positionMs = snapshotPositionMs,
                                            durationMs = snapshotDurationMs
                                        ).onSuccess { res ->
                                            onDismiss()
                                            onMessage(res.displayMessage)
                                            if (!res.savedToGallery && res.fallbackFile != null) {
                                                runCatching {
                                                    context.startActivity(
                                                        TrackShareCardRenderer.buildShareIntentForFile(
                                                            context = context,
                                                            file = res.fallbackFile
                                                        )
                                                    )
                                                }
                                            }
                                        }.onFailure { err ->
                                            onMessage("保存歌曲分享海报失败：${err.message ?: "请稍后重试"}")
                                        }
                                    } finally {
                                        isExporting = false
                                    }
                                }
                                if (job.isCancelled) {
                                    isExporting = false
                                }
                            } catch (t: Throwable) {
                                isExporting = false
                                throw t
                            }
                        }
                    )

                    ShareSecondaryActionButton(
                        icon = Icons.Rounded.ContentCopy,
                        label = "复制文案",
                        enabled = !isExporting,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            if (isExporting) return@ShareSecondaryActionButton
                            val copyText = TrackShareFormatter.buildLyricsCopyText(effectiveLyricLines)
                            if (copyText.isEmpty()) {
                                onMessage("暂无可复制的歌词")
                            } else {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText("LX Pure Lyrics", copyText))
                                onDismiss()
                                onMessage("已复制歌词")
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun TrackShareThemeSwatches(
    selectedTheme: TrackShareTheme,
    enabled: Boolean,
    onSelectTheme: (TrackShareTheme) -> Unit
) {
    val lxColors = LocalLxColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "底色",
            style = MaterialTheme.typography.labelMedium,
            color = lxColors.textSecondary
        )
        TrackShareTheme.entries.forEach { theme ->
            val isSelected = theme == selectedTheme
            val swatchFill = if (theme.isDark) Color(0xFF151821) else Color(0xFFF5EFE4)
            val ringColor = when {
                isSelected && theme.isDark -> Color(0xFFE6B980)
                isSelected -> Color(0xFF9B5938)
                else -> lxColors.hairline
            }
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .border(
                        width = if (isSelected) 1.8.dp else 1.dp,
                        color = ringColor,
                        shape = CircleShape
                    )
                    .semantics {
                        contentDescription = "${theme.label}底色"
                        role = Role.RadioButton
                        selected = isSelected
                    }
                    .clickable(enabled = enabled && !isSelected) { onSelectTheme(theme) }
                    .padding(3.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(swatchFill)
                        .border(
                            width = 0.6.dp,
                            color = if (theme.isDark) Color.White.copy(alpha = 0.22f) else Color.Black.copy(alpha = 0.14f),
                            shape = CircleShape
                        )
                )
            }
        }
    }
}

@Composable
private fun TrackShareMiniPreviewCard(
    track: Track,
    lyricLines: List<String>,
    ambientPalette: AmbientPalette,
    theme: TrackShareTheme,
    positionMs: Long,
    durationMs: Long
) {
    val isDark = theme.isDark
    val inkColor = if (isDark) Color(0xFFF4F0E8) else Color(0xFF191D24)
    val mutedColor = if (isDark) Color(0xFF9DA8B8) else Color(0xFF5B6472)
    val accentColor = if (isDark) Color(0xFFE6B980) else Color(0xFF9B5938)
    val dividerColor = if (isDark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.12f)
    val trackBgColor = if (isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.12f)

    val bgBrush = remember(theme, ambientPalette) {
        if (isDark) {
            Brush.verticalGradient(
                colors = listOf(
                    Color(0xFF13151C),
                    Color(0xFF0D1016),
                    Color(0xFF090B10)
                )
            )
        } else {
            Brush.verticalGradient(
                colors = listOf(
                    Color(0xFFF8F4EC),
                    Color(0xFFF3EEE4),
                    Color(0xFFEDE7DA)
                )
            )
        }
    }

    val hasProgress = durationMs > 0L
    val progressFraction = remember(positionMs, durationMs) {
        TrackShareFormatter.computeProgressFraction(positionMs, durationMs)
    }
    val headerTimestamp = remember(positionMs, durationMs, lyricLines.isEmpty()) {
        TrackShareFormatter.formatHeaderTimestamp(
            positionMs = positionMs,
            durationMs = durationMs,
            isCompact = lyricLines.isEmpty()
        )
    }
    var animatedLyricSnapshot by remember(track.id) { mutableStateOf(lyricLines) }
    if (lyricLines.isNotEmpty()) {
        animatedLyricSnapshot = lyricLines
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(bgBrush)
            .border(1.dp, dividerColor, RoundedCornerShape(20.dp))
    ) {
        // Soft top-center ambient halo / warm paper wash matching full gallery poster
        ComposeCanvas(modifier = Modifier.matchParentSize()) {
            if (size.width <= 0f || size.height <= 0f) return@ComposeCanvas
            val haloR = (size.width * 0.62f).coerceAtLeast(1f)
            val center = Offset(size.width * 0.5f, size.height * 0.14f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = if (isDark) {
                        listOf(
                            ambientPalette.primary.copy(alpha = 0.24f),
                            accentColor.copy(alpha = 0.08f),
                            Color.Transparent
                        )
                    } else {
                        listOf(
                            Color(0xFFEBD9C0).copy(alpha = 0.42f),
                            Color.Transparent
                        )
                    },
                    center = center,
                    radius = haloR
                ),
                radius = haloR,
                center = center
            )
        }
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Top-peeking mini vinyl disc + rounded square cover
                Box(
                    modifier = Modifier.size(width = 68.dp, height = 78.dp),
                    contentAlignment = Alignment.BottomCenter
                ) {
                    ComposeCanvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(18.dp)
                            .align(Alignment.TopCenter)
                            .clipToBounds()
                    ) {
                        if (size.width <= 0f || size.height <= 0f) return@ComposeCanvas
                        val radius = (size.width * 0.43f).coerceAtLeast(1f)
                        val center = Offset(size.width / 2f, radius + 1f)
                        drawCircle(color = Color(0xFF14171F), radius = radius, center = center)
                        drawCircle(
                            color = Color.White.copy(alpha = 0.16f),
                            radius = (radius * 0.80f).coerceAtLeast(1f),
                            center = center,
                            style = Stroke(width = 1f)
                        )
                        drawCircle(
                            color = accentColor.copy(alpha = 0.45f),
                            radius = (radius - 0.8f).coerceAtLeast(1f),
                            center = center,
                            style = Stroke(width = 1.1f)
                        )
                    }
                    AlbumArtwork(
                        url = track.coverUrl,
                        contentDescription = track.title,
                        size = 68.dp,
                        cornerRadius = 11.dp
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(5.dp)
                                    .clip(CircleShape)
                                    .background(accentColor)
                            )
                            Text(
                                text = "LX PURE",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    letterSpacing = 1.2.sp,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = inkColor.copy(alpha = 0.72f),
                                maxLines = 1
                            )
                        }
                        if (headerTimestamp.isNotEmpty()) {
                            Text(
                                text = headerTimestamp,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp
                                ),
                                color = mutedColor,
                                maxLines = 1
                            )
                        }
                    }

                    Text(
                        text = track.title.ifBlank { "未知曲目" },
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontFamily = FontFamily.Serif,
                            fontWeight = FontWeight.Bold,
                            fontSize = 17.sp
                        ),
                        color = inkColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = buildString {
                            append(track.artist.ifBlank { "未知歌手" })
                            if (track.album.isNotBlank()) append(" · ${track.album}")
                        },
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                        color = mutedColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    if (hasProgress) {
                        Spacer(modifier = Modifier.height(2.dp))
                        ComposeCanvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(10.dp)
                        ) {
                            if (size.width <= 0f || size.height <= 0f) return@ComposeCanvas
                            val cy = size.height / 2f
                            val trackH = 1.8.dp.toPx().coerceAtLeast(1f)
                            val trackTop = cy - trackH / 2f
                            val radius = CornerRadius(trackH / 2f, trackH / 2f)

                            drawRoundRect(
                                color = trackBgColor,
                                topLeft = Offset(0f, trackTop),
                                size = Size(size.width, trackH),
                                cornerRadius = radius
                            )
                            val fillW = (size.width * progressFraction).coerceIn(0f, size.width)
                            if (fillW > 0.5f) {
                                drawRoundRect(
                                    color = accentColor,
                                    topLeft = Offset(0f, trackTop),
                                    size = Size(fillW, trackH),
                                    cornerRadius = radius
                                )
                            }
                            val dotR = 2.6.dp.toPx().coerceAtLeast(1f)
                            val knobX = fillW.coerceIn(dotR, (size.width - dotR).coerceAtLeast(dotR))
                            drawCircle(
                                color = accentColor.copy(alpha = 0.28f),
                                radius = (dotR * 2f).coerceAtLeast(1f),
                                center = Offset(knobX, cy)
                            )
                            drawCircle(
                                color = accentColor,
                                radius = dotR,
                                center = Offset(knobX, cy)
                            )
                        }
                    }
                }
            }

            // Borderless Editorial Lyric Strip (vertical accent hairline, NO rounded box!)
            AnimatedVisibility(visible = lyricLines.isNotEmpty()) {
                Column {
                    Spacer(modifier = Modifier.height(12.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(0.8.dp)
                            .background(dividerColor)
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .width(2.5.dp)
                                .fillMaxHeight()
                                .clip(CircleShape)
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(accentColor, accentColor.copy(alpha = 0.22f))
                                    )
                                )
                        )
                        val excerptText = remember(animatedLyricSnapshot) {
                            animatedLyricSnapshot.joinToString("\n")
                        }
                        Text(
                            text = excerptText,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontFamily = FontFamily.Serif,
                                fontSize = 13.5.sp,
                                lineHeight = 20.sp
                            ),
                            color = inkColor.copy(alpha = 0.92f),
                            maxLines = 6,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackShareLyricPickerSection(
    selectableLines: List<Pair<Int, String>>,
    selectedIndices: Set<Int>,
    showLyrics: Boolean,
    expanded: Boolean,
    enabled: Boolean,
    onToggleShowLyrics: (Boolean) -> Unit,
    onToggleExpanded: () -> Unit,
    onToggleLine: (Int) -> Unit,
    onResetCurrent: () -> Set<Int>
) {
    val lxColors = LocalLxColors.current
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    LaunchedEffect(expanded) {
        if (expanded) {
            val firstSelectedPos = selectableLines.indexOfFirst { (idx, _) -> idx in selectedIndices }
            if (firstSelectedPos >= 0) {
                listState.scrollToItem((firstSelectedPos - 1).coerceAtLeast(0))
            }
        }
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = lxColors.surface,
        border = BorderStroke(0.8.dp, lxColors.hairline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "携带歌词",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                        color = lxColors.textPrimary
                    )
                    Switch(
                        checked = showLyrics,
                        onCheckedChange = onToggleShowLyrics,
                        enabled = enabled,
                        modifier = Modifier.scale(0.82f),
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = lxColors.accent,
                            uncheckedThumbColor = lxColors.textSecondary,
                            uncheckedTrackColor = lxColors.surfaceElevated,
                            uncheckedBorderColor = lxColors.hairline
                        )
                    )
                }

                if (showLyrics) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (expanded) lxColors.accentSoft else lxColors.surfaceElevated,
                        border = BorderStroke(
                            0.8.dp,
                            if (expanded) lxColors.accent.copy(alpha = 0.45f) else lxColors.hairline
                        ),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(enabled = enabled, onClick = onToggleExpanded)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = if (expanded) "完成选词" else "更换歌词",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                                color = if (expanded) lxColors.accent else lxColors.textSecondary
                            )
                            Icon(
                                imageVector = if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                                contentDescription = if (expanded) "收起歌词选择" else "展开歌词选择",
                                tint = if (expanded) lxColors.accent else lxColors.textSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "自由勾选要展示的歌词",
                            style = MaterialTheme.typography.labelSmall,
                            color = lxColors.textTertiary
                        )
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = lxColors.surfaceElevated,
                            border = BorderStroke(0.8.dp, lxColors.hairline),
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .clickable(enabled = enabled) {
                                    val resetIndices = onResetCurrent()
                                    val firstPos = selectableLines.indexOfFirst { (idx, _) -> idx in resetIndices }
                                    if (firstPos >= 0) {
                                        scope.launch {
                                            listState.animateScrollToItem((firstPos - 1).coerceAtLeast(0))
                                        }
                                    }
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = "恢复当前句",
                                    tint = lxColors.textSecondary,
                                    modifier = Modifier.size(13.dp)
                                )
                                Text(
                                    text = "恢复当前句",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                                    color = lxColors.textSecondary
                                )
                            }
                        }
                    }

                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(216.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(
                            items = selectableLines,
                            key = { (originalIndex, _) -> originalIndex }
                        ) { (originalIndex, text) ->
                            val isSelected = originalIndex in selectedIndices
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (isSelected) lxColors.accentSoft else Color.Transparent
                                    )
                                    .clickable(enabled = enabled) { onToggleLine(originalIndex) }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(18.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (isSelected) lxColors.accent else Color.Transparent
                                        )
                                        .border(
                                            width = 1.4.dp,
                                            color = if (isSelected) {
                                                lxColors.accent
                                            } else {
                                                lxColors.textTertiary.copy(alpha = 0.65f)
                                            },
                                            shape = CircleShape
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (isSelected) {
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = "已选中",
                                            tint = Color.White,
                                            modifier = Modifier.size(12.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = text,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal
                                    ),
                                    color = if (isSelected) lxColors.textPrimary else lxColors.textSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShareSecondaryActionButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val lxColors = LocalLxColors.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = lxColors.surface,
        border = BorderStroke(0.8.dp, lxColors.hairline),
        modifier = modifier
            .height(46.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) lxColors.textPrimary else lxColors.textTertiary,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                color = if (enabled) lxColors.textPrimary else lxColors.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
