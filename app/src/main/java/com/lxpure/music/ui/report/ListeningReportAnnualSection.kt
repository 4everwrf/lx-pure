package com.lxpure.music.ui.report

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lxpure.music.domain.model.AnnualMomentItem
import com.lxpure.music.domain.model.ListeningReport
import com.lxpure.music.domain.model.RankedTrackStat
import com.lxpure.music.domain.model.SeasonalTrackStat
import com.lxpure.music.domain.model.Track
import com.lxpure.music.ui.components.AlbumArtwork
import com.lxpure.music.ui.components.MiniEqualizerIndicator
import java.time.LocalDate
import java.util.Locale
import kotlin.math.roundToInt

// ─────────────────────────────────────────────────────────────────────────────
// ANNUAL REPLAY — VIRAL V2 POP YEARBOOK (撞色年鉴)
// 8 full-bleed bands: PASS · MOMENTS · CALENDAR · SEASONS · SONG · FESTIVAL ·
// AWARDS · EPILOGUE. Pure tokens live in AnnualReportSkin.kt; poster in
// AnnualPosterPainter.kt.
// ─────────────────────────────────────────────────────────────────────────────

private val PopInk = Color(0xFF111111)
private val CreamPaper = Color(0xFFFFFDF5)
private val PopYellow = Color(0xFFFFD23F)
private val PopPink = Color(0xFFFF5FA2)
private val PopGreen = Color(0xFF3DDC97)
private val PopBlue = Color(0xFF2340FF)
private val PopOrange = Color(0xFFFF4B2B)

@Composable
internal fun AnnualReplayBody(
    report: ListeningReport,
    currentTrackId: String?,
    isPlaying: Boolean,
    isExportingPoster: Boolean,
    onPlayTrack: (Track) -> Unit,
    onSavePoster: () -> Unit,
    onSharePoster: () -> Unit,
    scrollState: ScrollState = rememberScrollState()
) {
    val skin = AnnualPopSkin
    val bands = remember(report) { annualVisibleBands(report) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(skin.hero.bg))
            .verticalScroll(scrollState)
    ) {
        bands.forEachIndexed { idx, band ->
            AnnualBandSurface(skin = skin, band = band, previous = bands.getOrNull(idx - 1)) { p ->
                when (band) {
                    AnnualBand.PASS -> AnnualPassBand(
                        report = report,
                        skin = skin,
                        p = p,
                        currentTrackId = currentTrackId,
                        isPlaying = isPlaying,
                        onPlayTrack = onPlayTrack
                    )
                    AnnualBand.MOMENTS -> AnnualMomentsBand(
                        report = report,
                        skin = skin,
                        p = p,
                        currentTrackId = currentTrackId,
                        isPlaying = isPlaying,
                        onPlayTrack = onPlayTrack
                    )
                    AnnualBand.CALENDAR -> AnnualCalendarBand(report, skin, p)
                    AnnualBand.SEASONS -> AnnualSeasonsBand(
                        report = report,
                        skin = skin,
                        p = p,
                        currentTrackId = currentTrackId,
                        isPlaying = isPlaying,
                        onPlayTrack = onPlayTrack
                    )
                    AnnualBand.SONG -> AnnualSongBand(report, skin, p, currentTrackId, isPlaying, onPlayTrack)
                    AnnualBand.FESTIVAL -> AnnualFestivalBand(report, skin, p)
                    AnnualBand.AWARDS -> AnnualAwardsBand(report, skin, p)
                    AnnualBand.EPILOGUE -> AnnualEpilogueBand(
                        report = report,
                        skin = skin,
                        p = p,
                        isExportingPoster = isExportingPoster,
                        onSavePoster = onSavePoster,
                        onSharePoster = onSharePoster
                    )
                }
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// TYPOGRAPHY & COLOR HELPERS
// ─────────────────────────────────────────────────────────────────────────────

private fun argb(c: Int): Color = Color(c)

private fun Int.alpha(a: Float): Color = Color(this).copy(alpha = a)

private fun contentOn(bg: Int): Color =
    if (argbRelativeLuminance(bg) > 0.30) PopInk else Color.White

private fun AnnualSkin.displayStyle(size: TextUnit, lineHeightMul: Float = 1.15f): TextStyle = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = FontWeight.Black,
    fontSize = size,
    lineHeight = size * lineHeightMul,
    letterSpacing = displayLetterSpacingSp.sp
)

private fun AnnualSkin.bodyStyle(
    size: TextUnit,
    weight: FontWeight = FontWeight.Medium,
    lineHeightMul: Float = 1.48f
): TextStyle = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = weight,
    fontSize = size,
    lineHeight = size * lineHeightMul
)

private fun AnnualSkin.monoStyle(
    size: TextUnit,
    weight: FontWeight = FontWeight.ExtraBold,
    spacing: TextUnit = 0.4.sp
): TextStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = weight,
    fontSize = size,
    letterSpacing = spacing
)

private fun AnnualSkin.rankStyle(size: TextUnit): TextStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Black,
    fontSize = size
)

// ─────────────────────────────────────────────────────────────────────────────
// BAND SURFACE + DECORATION + KICKER
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun AnnualBandSurface(
    skin: AnnualSkin,
    band: AnnualBand,
    previous: AnnualBand?,
    content: @Composable ColumnScope.(AnnualBandPalette) -> Unit
) {
    val p = skin.palette(band)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(argb(p.bg))
    ) {
        if (previous != null) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(2.5.dp)
                    .background(PopInk)
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clipToBounds()
        ) {
            BandDecoration(band, p)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = if (band == AnnualBand.PASS) 18.dp else 20.dp,
                        end = if (band == AnnualBand.PASS) 18.dp else 20.dp,
                        top = if (band == AnnualBand.PASS) 16.dp else 30.dp,
                        bottom = if (band == AnnualBand.EPILOGUE) 22.dp else 32.dp
                    )
            ) {
                content(p)
            }
        }
    }
}

@Composable
private fun BoxScope.BandDecoration(band: AnnualBand, p: AnnualBandPalette) {
    when (band) {
        AnnualBand.MOMENTS, AnnualBand.FESTIVAL -> Unit
        else -> return
    }
    Canvas(modifier = Modifier.matchParentSize()) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        when (band) {
            AnnualBand.MOMENTS -> {
                val c = Offset(size.width - 6.dp.toPx(), 6.dp.toPx())
                val r = 46.dp.toPx().coerceAtLeast(1f)
                drawCircle(color = argb(p.accent2), radius = r, center = c)
                drawCircle(color = PopInk, radius = r, center = c, style = Stroke(width = 2.5.dp.toPx()))
                drawCircle(color = PopInk, radius = (r * 0.54f).coerceAtLeast(1f), center = c, style = Stroke(width = 2.dp.toPx()))
            }
            AnnualBand.FESTIVAL -> {
                val stripe = 10.dp.toPx()
                val startX = size.width - 130.dp.toPx()
                for (i in 0 until 6) {
                    val x = startX + i * stripe * 2.2f
                    drawLine(
                        color = PopInk.copy(alpha = 0.14f),
                        start = Offset(x, size.height),
                        end = Offset(x + 96.dp.toPx(), size.height - 96.dp.toPx()),
                        strokeWidth = stripe * 0.55f
                    )
                }
            }
            else -> Unit
        }
    }
}

@Composable
private fun AnnualKicker(band: AnnualBand, skin: AnnualSkin, p: AnnualBandPalette) {
    val (cn, en) = annualBandTitle(band)
    val index = annualBandIndex(band)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(3.dp))
                .background(argb(p.ink))
                .padding(horizontal = 6.dp, vertical = 2.dp)
        ) {
            Text(
                text = index,
                style = skin.rankStyle(11.sp),
                color = argb(p.bg),
                maxLines = 1
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = "// $cn / $en",
            style = skin.monoStyle(11.sp, spacing = skin.kickerLetterSpacingSp.sp),
            color = argb(p.ink),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// BAND 00 — SOUND PASS TICKET STUB (#FFD23F)
// ─────────────────────────────────────────────────────────────────────────────

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AnnualPassBand(
    report: ListeningReport,
    skin: AnnualSkin,
    p: AnnualBandPalette,
    currentTrackId: String?,
    isPlaying: Boolean,
    onPlayTrack: (Track) -> Unit
) {
    val leadTrack = report.topTracks.firstOrNull()?.track
    val (heroNum, heroUnit) = remember(report.totalListenedMs) {
        formatHeroDurationNumberAndUnit(report.totalListenedMs)
    }
    val metaphor = remember(report.totalListenedMs) { annualPoeticTimeMetaphor(report.totalListenedMs) }
    val serial = remember(report.year, report.totalListenedMs, report.totalPlayCount) {
        formatAnnualTicketSerial(report)
    }
    val screenWidthDp = LocalConfiguration.current.screenWidthDp.toFloat().coerceAtLeast(320f)
    val density = LocalDensity.current
    val yearDp = ((screenWidthDp - 96f) / 3.15f).coerceIn(56f, 92f)
    val yearSp = with(density) { yearDp.dp.toSp() }
    val yearLetterSp = with(density) { (-2.5f * (yearDp / 92f)).dp.toSp() }

    // Physical concert ticket stub with hard offset drop shadow & semicircular punch-out notches
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(end = 6.dp, bottom = 6.dp)
            .drawBehind {
                if (size.width <= 0f || size.height <= 0f) return@drawBehind
                val offset = 6.dp.toPx()
                drawRect(
                    color = PopInk,
                    topLeft = Offset(offset, offset),
                    size = size
                )
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    if (size.width <= 0f || size.height <= 0f) return@drawBehind
                    drawRect(color = CreamPaper)
                    val bw = 2.dp.toPx()
                    drawRect(
                        color = PopInk,
                        topLeft = Offset(bw / 2f, bw / 2f),
                        size = Size((size.width - bw).coerceAtLeast(1f), (size.height - bw).coerceAtLeast(1f)),
                        style = Stroke(width = bw)
                    )
                }
        ) {
            // Top Ticket Header Strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(PopInk)
                    .padding(horizontal = 14.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "LX PURE · ${report.year} SOUND PASS",
                    style = skin.monoStyle(10.5.sp, spacing = 1.1.sp),
                    color = PopYellow,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = serial,
                    style = skin.monoStyle(10.5.sp, spacing = 0.6.sp),
                    color = Color.White,
                    maxLines = 1
                )
            }

            // Upper Stub: Giant Year + Annual Persona + Tag Blocks
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    Text(
                        text = "${report.year}",
                        style = skin.displayStyle(yearSp, lineHeightMul = 0.94f)
                            .copy(letterSpacing = yearLetterSp),
                        color = PopInk,
                        maxLines = 1,
                        softWrap = false
                    )
                    Box(
                        modifier = Modifier
                            .padding(top = 6.dp)
                            .rotate(6f)
                            .background(PopOrange)
                            .border(1.5.dp, PopInk)
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "ADMIT ONE",
                            style = skin.monoStyle(9.5.sp, spacing = 1.sp),
                            color = Color.White,
                            maxLines = 1
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))

                Text(
                    text = "SOUND ARCHETYPE // 年度听觉人格",
                    style = skin.monoStyle(10.sp, spacing = 0.8.sp),
                    color = PopOrange,
                    maxLines = 1
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = report.persona.title,
                    style = skin.displayStyle(27.sp, lineHeightMul = 1.18f),
                    color = PopInk
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = report.persona.subtitle,
                    style = skin.bodyStyle(13.sp, lineHeightMul = 1.48f),
                    color = Color(0xFF3A3000)
                )

                if (report.persona.tags.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        report.persona.tags.forEach { tag ->
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(PopInk)
                                    .padding(horizontal = 9.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "#",
                                    style = skin.monoStyle(11.sp),
                                    color = PopYellow,
                                    maxLines = 1
                                )
                                Spacer(Modifier.width(2.dp))
                                Text(
                                    text = tag,
                                    style = skin.bodyStyle(12.sp, weight = FontWeight.Bold, lineHeightMul = 1.25f),
                                    color = Color.White,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }

            // Tear Perforation Row with Left & Right Semicircular Punch-Out Notches
            TicketPerforationRow(outerBg = argb(p.bg))

            // Lower Stub: Top-1 Cover + Duration Hero + Barcode + 4-Col Stat Ledger
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    if (leadTrack != null) {
                        val isLeadPlaying = currentTrackId == leadTrack.id && isPlaying
                        Box(
                            modifier = Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) { onPlayTrack(leadTrack) }
                        ) {
                            TicketMiniCoverStage(
                                track = leadTrack,
                                coverSize = 102.dp,
                                isPlayingThis = isLeadPlaying
                            )
                        }
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "TOTAL LISTENING · 年度时长",
                            style = skin.monoStyle(9.5.sp, spacing = 0.8.sp),
                            color = Color(0xFF5A5146),
                            maxLines = 1
                        )
                        Row(
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val numSize = when {
                                heroNum.length >= 5 -> 38.sp
                                heroNum.length == 4 -> 44.sp
                                else -> 50.sp
                            }
                            Text(
                                text = heroNum,
                                style = skin.displayStyle(numSize, lineHeightMul = 0.98f)
                                    .copy(letterSpacing = (-1.5).sp),
                                color = PopInk,
                                maxLines = 1,
                                softWrap = false
                            )
                            Box(
                                modifier = Modifier
                                    .padding(bottom = 7.dp)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(PopInk)
                                    .padding(horizontal = 7.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = heroUnit,
                                    style = skin.displayStyle(13.sp, lineHeightMul = 1.2f),
                                    color = PopYellow,
                                    maxLines = 1
                                )
                            }
                        }
                        Text(
                            text = metaphor,
                            style = skin.bodyStyle(12.sp, lineHeightMul = 1.38f),
                            color = Color(0xFF3A3000),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (leadTrack != null) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(PopYellow.copy(alpha = 0.42f))
                            .border(1.5.dp, PopInk)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) { onPlayTrack(leadTrack) }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "♪  年度主打：${leadTrack.title} — ${leadTrack.artist}",
                            style = skin.bodyStyle(12.sp, weight = FontWeight.Bold, lineHeightMul = 1.25f),
                            color = PopInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))

                // Crisp Decorative Barcode Strip
                TicketBarcodeStrip(
                    seed = report.year * 31 + report.totalPlayCount + report.uniqueTrackCount * 7,
                    label = "LX-PURE-${report.year} · VERIFIED AUDIO PASS",
                    skin = skin
                )

                Spacer(Modifier.height(14.dp))

                // 4-Column Stat Ledger
                AnnualStatRow(
                    skin = skin,
                    p = p.copy(bg = 0xFFFFFDF5.toInt(), ink = 0xFF111111.toInt(), sub = 0xFF5A5146.toInt()),
                    items = listOf(
                        formatAnnualCount(report.totalPlayCount) to "累计播放",
                        formatAnnualCount(report.uniqueTrackCount) to "年度曲目",
                        formatAnnualCount(report.uniqueArtistCount) to "相遇歌手",
                        formatAnnualCount(report.activeDays) to "活跃天数"
                    ),
                    highlightIndex = -1
                )
            }
        }
    }
}

@Composable
private fun TicketPerforationRow(outerBg: Color) {
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(26.dp)
    ) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        val midY = size.height / 2f
        val notchR = 11.dp.toPx().coerceAtLeast(1f)
        val borderW = 2.dp.toPx()

        // Dashed tear line
        drawLine(
            color = PopInk.copy(alpha = 0.50f),
            start = Offset(notchR + 8.dp.toPx(), midY),
            end = Offset((size.width - notchR - 8.dp.toPx()).coerceAtLeast(notchR + 8.dp.toPx()), midY),
            strokeWidth = 1.6.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f)
        )

        // Left semicircular punch-out notch matching outer #FFD23F yellow background
        drawCircle(color = outerBg, radius = notchR + 1.5.dp.toPx(), center = Offset(0f, midY))
        drawArc(
            color = PopInk,
            startAngle = -90f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(-notchR, midY - notchR),
            size = Size(notchR * 2f, notchR * 2f),
            style = Stroke(width = borderW)
        )

        // Right semicircular punch-out notch matching outer #FFD23F yellow background
        drawCircle(color = outerBg, radius = notchR + 1.5.dp.toPx(), center = Offset(size.width, midY))
        drawArc(
            color = PopInk,
            startAngle = 90f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(size.width - notchR, midY - notchR),
            size = Size(notchR * 2f, notchR * 2f),
            style = Stroke(width = borderW)
        )
    }
}

@Composable
private fun TicketMiniCoverStage(
    track: Track,
    coverSize: Dp,
    isPlayingThis: Boolean
) {
    val shadow = 4.dp
    val stickerSize = 38.dp
    Box(
        modifier = Modifier
            .width(coverSize + shadow + 12.dp)
            .height(coverSize + shadow + 8.dp)
    ) {
        Box(
            Modifier
                .offset(x = shadow, y = 8.dp + shadow)
                .size(coverSize)
                .background(PopInk)
        )
        Box(
            modifier = Modifier
                .offset(y = 8.dp)
                .size(coverSize)
                .background(Color.White)
                .border(2.dp, PopInk)
                .padding(2.dp)
        ) {
            AlbumArtwork(
                url = track.coverUrl,
                contentDescription = track.title,
                size = coverSize - 4.dp,
                cornerRadius = 0.dp
            )
            if (isPlayingThis) {
                PlayingBadge(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp),
                    bg = PopInk,
                    fg = PopYellow
                )
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .size(stickerSize)
                .rotate(-10f)
                .clip(CircleShape)
                .background(PopOrange)
                .border(1.8.dp, PopInk, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "NO.1",
                style = TextStyle(
                    fontFamily = FontFamily.SansSerif,
                    fontWeight = FontWeight.Black,
                    fontSize = 11.sp,
                    letterSpacing = (-0.3).sp
                ),
                color = Color.White,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun TicketBarcodeStrip(
    seed: Int,
    label: String,
    skin: AnnualSkin
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(26.dp)
        ) {
            if (size.width <= 0f || size.height <= 0f) return@Canvas
            var x = 0f
            var state = (seed xor 0x5F3759DF).let { if (it == 0) 1337 else it }
            val unit = 2.2.dp.toPx().coerceAtLeast(1.5f)
            while (x < size.width - unit) {
                state = state * 1664525 + 1013904223
                val bars = ((state ushr 24) and 0x3) + 1
                val barW = (bars * unit * 0.65f).coerceAtMost(size.width - x)
                drawRect(
                    color = PopInk,
                    topLeft = Offset(x, 0f),
                    size = Size(barW, size.height)
                )
                state = state * 1664525 + 1013904223
                val gap = (((state ushr 24) and 0x2) + 1) * unit * 0.72f
                x += barW + gap
            }
        }
        Text(
            text = label,
            style = skin.monoStyle(9.sp, weight = FontWeight.Bold, spacing = 1.6.sp),
            color = Color(0xFF5A5146),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// BAND 01 — MEMORY TIMECODES (#FF5FA2 HOT PINK)
// ─────────────────────────────────────────────────────────────────────────────

private data class MomentCardSpec(
    val badgeLabel: String,
    val badgeBg: Color,
    val badgeFg: Color,
    val timecode: String,
    val headline: String,
    val subline: String,
    val story: String,
    val track: Track
)

@Composable
private fun AnnualMomentsBand(
    report: ListeningReport,
    skin: AnnualSkin,
    p: AnnualBandPalette,
    currentTrackId: String?,
    isPlaying: Boolean,
    onPlayTrack: (Track) -> Unit
) {
    val cards = remember(report) { buildMomentCardSpecs(report) }
    if (cards.isEmpty()) return

    AnnualKicker(AnnualBand.MOMENTS, skin, p)
    Spacer(Modifier.height(14.dp))
    Text(
        text = "把一整年，定格成这几个瞬间",
        style = skin.displayStyle(24.sp, lineHeightMul = 1.2f),
        color = argb(p.ink)
    )
    Spacer(Modifier.height(18.dp))

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        cards.forEach { card ->
            val isThisPlaying = currentTrackId == card.track.id && isPlaying
            NeoBrutalistMomentCard(
                card = card,
                skin = skin,
                isPlayingThis = isThisPlaying,
                onClick = { onPlayTrack(card.track) }
            )
        }
    }
}

private fun buildMomentCardSpecs(report: ListeningReport): List<MomentCardSpec> {
    val out = ArrayList<MomentCardSpec>(4)
    report.firstTrackOfYear?.let { m ->
        out.add(
            MomentCardSpec(
                badgeLabel = "年度第一曲",
                badgeBg = PopYellow,
                badgeFg = PopInk,
                timecode = "${formatMonthDay(m.dayKey)} ${formatTimeHm(m.hourOfDay, m.minuteOfHour)}",
                headline = m.track.title,
                subline = m.track.artist,
                story = "${report.year} 年的第一声落针，故事从这里响起",
                track = m.track
            )
        )
    }
    report.busiestDay?.let { m ->
        val weekday = formatWeekdayCn(m.dayKey)
        val dateBadge = listOf(formatMonthDay(m.dayKey), weekday).filter { it.isNotBlank() }.joinToString(" ")
        out.add(
            MomentCardSpec(
                badgeLabel = "年度最疯狂的一天",
                badgeBg = PopGreen,
                badgeFg = PopInk,
                timecode = dateBadge,
                headline = formatBusiestDayHeadline(m.metricValue, m.secondaryCount),
                subline = "当日主打《${m.track.title}》— ${m.track.artist}",
                story = "这一天耳机不曾摘下，沉浸在整日旋律里",
                track = m.track
            )
        )
    }
    report.latestNightMoment?.let { m ->
        out.add(
            MomentCardSpec(
                badgeLabel = "最晚的那个深夜",
                badgeBg = PopBlue,
                badgeFg = Color.White,
                timecode = formatLateNightTimeBadge(m.hourOfDay, m.minuteOfHour),
                headline = m.track.title,
                subline = "${m.track.artist} · ${formatMonthDay(m.dayKey)}",
                story = "整座城市都睡了，这首歌还在陪你醒着",
                track = m.track
            )
        )
    }
    report.singleDayObsession?.let { m ->
        val minsHint = if (m.secondaryCount > 0) " · 累计 ${m.secondaryCount} 分钟" else ""
        out.add(
            MomentCardSpec(
                badgeLabel = "单日魔怔循环纪录",
                badgeBg = PopOrange,
                badgeFg = Color.White,
                timecode = "${formatMonthDay(m.dayKey)} · 单日 ×${m.metricValue}",
                headline = m.track.title,
                subline = m.track.artist,
                story = "那一天单曲循环 ${m.metricValue} 遍$minsHint",
                track = m.track
            )
        )
    }
    return out
}

@Composable
private fun NeoBrutalistMomentCard(
    card: MomentCardSpec,
    skin: AnnualSkin,
    isPlayingThis: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(end = 4.dp, bottom = 4.dp)
            .drawBehind {
                if (size.width <= 0f || size.height <= 0f) return@drawBehind
                val s = 4.dp.toPx()
                drawRect(color = PopInk, topLeft = Offset(s, s), size = size)
            }
            .background(Color.White)
            .border(2.dp, PopInk)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .padding(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .background(card.badgeBg)
                        .border(1.5.dp, PopInk)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = card.badgeLabel,
                        style = skin.bodyStyle(11.sp, weight = FontWeight.Black, lineHeightMul = 1.2f),
                        color = card.badgeFg,
                        maxLines = 1
                    )
                }
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(3.dp))
                        .background(PopInk)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = card.timecode,
                        style = skin.monoStyle(10.5.sp, spacing = 0.4.sp),
                        color = PopYellow,
                        maxLines = 1
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .border(1.8.dp, PopInk)
                        .background(Color(0xFF1A1A1A))
                ) {
                    AlbumArtwork(
                        url = card.track.coverUrl,
                        contentDescription = card.track.title,
                        size = 56.dp,
                        cornerRadius = 0.dp
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = card.headline,
                        style = skin.displayStyle(17.sp, lineHeightMul = 1.2f),
                        color = PopInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = card.subline,
                        style = skin.bodyStyle(12.sp, weight = FontWeight.Bold, lineHeightMul = 1.3f),
                        color = Color(0xFF4A4A4A),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = card.story,
                        style = skin.bodyStyle(11.5.sp, weight = FontWeight.Medium, lineHeightMul = 1.35f),
                        color = Color(0xFF6B6B6B),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(if (isPlayingThis) PopOrange else PopInk),
                    contentAlignment = Alignment.Center
                ) {
                    if (isPlayingThis) {
                        MiniEqualizerIndicator(isPlaying = true, color = Color.White)
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = "播放该瞬间曲目",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// BAND 02 — 365-DAY CALENDAR HEATMAP (#111111 BLACK)
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun AnnualCalendarBand(report: ListeningReport, skin: AnnualSkin, p: AnnualBandPalette) {
    val today = remember { LocalDate.now() }
    val months = remember(report.year, report.activeDayKeys, today) {
        buildAnnualCalendar(report.year, report.activeDayKeys, today)
    }
    val yearDays = annualYearLength(report.year)
    val activeRatePct = (annualActiveRate(report.activeDays, report.year) * 100f).toInt()

    AnnualKicker(AnnualBand.CALENDAR, skin, p)
    Spacer(Modifier.height(16.dp))
    Row(verticalAlignment = Alignment.Bottom) {
        Text(
            text = formatAnnualCount(report.activeDays),
            style = skin.displayStyle(58.sp, lineHeightMul = 1.0f),
            color = argb(p.accent),
            maxLines = 1
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = "天",
            style = skin.displayStyle(22.sp, lineHeightMul = 1.2f),
            color = argb(p.ink),
            modifier = Modifier.padding(bottom = 8.dp)
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = "/ $yearDays",
            style = skin.monoStyle(15.sp),
            color = argb(p.muted),
            modifier = Modifier.padding(bottom = 10.dp)
        )
    }
    Spacer(Modifier.height(6.dp))
    Text(
        text = "最长连听 ${formatAnnualCount(report.longestStreakDays)} 天 · 活跃率 $activeRatePct%",
        style = skin.bodyStyle(13.sp, weight = FontWeight.Medium),
        color = argb(p.sub)
    )
    Spacer(Modifier.height(20.dp))

    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        for (row in 0 until 4) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                for (col in 0 until 3) {
                    val m = months[row * 3 + col]
                    AnnualMiniMonth(m, skin, p, Modifier.weight(1f))
                }
            }
        }
    }

    Spacer(Modifier.height(18.dp))
    Row(
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CalendarLegendItem(skin, p, AnnualDayState.ACTIVE, "听过")
        CalendarLegendItem(skin, p, AnnualDayState.INACTIVE, "未听")
        CalendarLegendItem(skin, p, AnnualDayState.FUTURE, "未到")
    }
    if (report.activeDayKeys.isEmpty() && report.activeDays > 0) {
        Spacer(Modifier.height(10.dp))
        Text(
            text = "历史估算 · 后续聆听逐日点亮",
            style = skin.monoStyle(11.sp),
            color = argb(p.sub)
        )
    }
}

@Composable
private fun AnnualMiniMonth(
    m: AnnualMonthCalendar,
    skin: AnnualSkin,
    p: AnnualBandPalette,
    modifier: Modifier
) {
    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "${m.month}月",
                style = skin.displayStyle(12.sp, lineHeightMul = 1.2f),
                color = argb(p.ink),
                maxLines = 1
            )
            Text(
                text = "${m.activeCount}",
                style = skin.monoStyle(10.sp, weight = FontWeight.Bold),
                color = if (m.activeCount > 0) argb(p.accent) else argb(p.muted),
                maxLines = 1
            )
        }
        Spacer(Modifier.height(5.dp))
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(7f / 6f)
        ) {
            if (size.width <= 0f || size.height <= 0f) return@Canvas
            val cell = size.width / 7f
            val r = (cell * 0.34f).coerceAtLeast(1f)
            val stroke = 1.dp.toPx().coerceAtMost(r)
            m.days.forEachIndexed { i, state ->
                val pos = m.leadingBlanks + i
                val c = Offset((pos % 7) * cell + cell / 2f, (pos / 7) * cell + cell / 2f)
                drawCalendarDot(state, c, r, stroke, skin, p)
            }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawCalendarDot(
    state: AnnualDayState,
    c: Offset,
    r: Float,
    stroke: Float,
    skin: AnnualSkin,
    p: AnnualBandPalette
) {
    val safeR = r.coerceAtLeast(1f)
    when (state) {
        AnnualDayState.ACTIVE -> drawCircle(color = argb(p.accent), radius = safeR, center = c)
        AnnualDayState.INACTIVE -> drawCircle(
            color = p.ink.alpha(skin.calendarInactiveAlpha),
            radius = (safeR - stroke / 2f).coerceAtLeast(1f),
            center = c,
            style = Stroke(width = stroke)
        )
        AnnualDayState.FUTURE -> drawCircle(
            color = p.ink.alpha(skin.calendarFutureAlpha),
            radius = (safeR - stroke / 2f).coerceAtLeast(1f),
            center = c,
            style = Stroke(width = stroke)
        )
    }
}

@Composable
private fun CalendarLegendItem(skin: AnnualSkin, p: AnnualBandPalette, state: AnnualDayState, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(modifier = Modifier.size(10.dp)) {
            if (size.width <= 0f || size.height <= 0f) return@Canvas
            drawCalendarDot(
                state = state,
                c = Offset(size.width / 2f, size.height / 2f),
                r = (size.minDimension / 2f).coerceAtLeast(1f),
                stroke = 1.dp.toPx(),
                skin = skin,
                p = p
            )
        }
        Spacer(Modifier.width(6.dp))
        Text(text = label, style = skin.monoStyle(10.5.sp), color = argb(p.sub))
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// BAND 03 — FOUR SEASONS SOUNDTRACK + 12 MONTHS + PLATFORMS (#2340FF BLUE)
// ─────────────────────────────────────────────────────────────────────────────

private data class SeasonMeta(
    val quarterIndex: Int,
    val cn: String,
    val en: String,
    val accentBg: Color,
    val accentFg: Color
)

private val FOUR_SEASONS_META = listOf(
    SeasonMeta(0, "春", "SPRING", PopGreen, PopInk),
    SeasonMeta(1, "夏", "SUMMER", PopYellow, PopInk),
    SeasonMeta(2, "秋", "AUTUMN", PopOrange, Color.White),
    SeasonMeta(3, "冬", "WINTER", PopPink, PopInk)
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AnnualSeasonsBand(
    report: ListeningReport,
    skin: AnnualSkin,
    p: AnnualBandPalette,
    currentTrackId: String?,
    isPlaying: Boolean,
    onPlayTrack: (Track) -> Unit
) {
    val months = remember(report.monthlyMinutes) { List(12) { report.monthlyMinutes.getOrElse(it) { 0 } } }
    val maxMonth = (months.maxOrNull() ?: 0).coerceAtLeast(1).toFloat()
    val peakMonth = report.peakMonth?.takeIf { it in 1..12 && months[it - 1] > 0 }
    val peakMinutes = peakMonth?.let { months[it - 1] } ?: 0
    val seasonalByQuarter = remember(report.seasonalTracks) {
        report.seasonalTracks.associateBy { it.quarterIndex }
    }

    AnnualKicker(AnnualBand.SEASONS, skin, p)
    Spacer(Modifier.height(14.dp))

    if (report.seasonalTracks.isNotEmpty()) {
        Text(
            text = "春夏秋冬 · 你的四季原声带",
            style = skin.displayStyle(22.sp, lineHeightMul = 1.2f),
            color = argb(p.ink)
        )
        Spacer(Modifier.height(14.dp))

        // 2x2 Four Seasons Soundtrack Vinyl Sleeve Cards
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (row in 0 until 2) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    for (col in 0 until 2) {
                        val meta = FOUR_SEASONS_META[row * 2 + col]
                        val stat = seasonalByQuarter[meta.quarterIndex]
                        SeasonVinylSleeveCard(
                            meta = meta,
                            stat = stat,
                            quarterMinutes = report.quarterlyMinutes.getOrElse(meta.quarterIndex) { 0 },
                            skin = skin,
                            isPlayingThis = stat != null && currentTrackId == stat.track.id && isPlaying,
                            onPlayTrack = onPlayTrack,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(26.dp))
    } else {
        // Compact 4-season duration strip when seasonal track breakdown is unavailable
        val quarters = List(4) { report.quarterlyMinutes.getOrElse(it) { 0 } }
        val maxQuarter = quarters.maxOrNull() ?: 0
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FOUR_SEASONS_META.forEachIndexed { idx, meta ->
                val mins = quarters[idx]
                val lead = mins > 0 && mins == maxQuarter
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(4.dp))
                        .background(if (lead) argb(p.accent2) else Color.Transparent)
                        .border(1.5.dp, if (lead) PopInk else argb(p.ink), RoundedCornerShape(4.dp))
                        .padding(vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = meta.cn,
                        style = skin.bodyStyle(12.sp, weight = FontWeight.Bold, lineHeightMul = 1.2f),
                        color = if (lead) PopInk else argb(p.sub)
                    )
                    Text(
                        text = formatQuarterMinutesLabel(mins),
                        style = skin.displayStyle(15.sp, lineHeightMul = 1.2f),
                        color = if (lead) PopInk else argb(p.ink),
                        maxLines = 1
                    )
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    // Peak Month Headline + 12-Month Soundscape Bars (NO 24H chart!)
    if (peakMonth != null) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = "$peakMonth",
                style = skin.displayStyle(56.sp, lineHeightMul = 1.0f),
                color = argb(p.accent2),
                maxLines = 1
            )
            Text(
                text = "月",
                style = skin.displayStyle(20.sp, lineHeightMul = 1.2f),
                color = argb(p.accent2),
                modifier = Modifier.padding(bottom = 8.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.padding(bottom = 7.dp)) {
                Text(
                    text = "年度高光月份",
                    style = skin.bodyStyle(14.sp, weight = FontWeight.Bold, lineHeightMul = 1.3f),
                    color = argb(p.ink)
                )
                Text(
                    text = "累计聆听 ${formatMonthlyDurationCn(peakMinutes * 60_000L)}",
                    style = skin.bodyStyle(12.sp, lineHeightMul = 1.3f),
                    color = argb(p.sub)
                )
            }
        }
    } else {
        Text(
            text = "十二月声景轨迹 · 等待你的年度高光月份",
            style = skin.bodyStyle(14.sp),
            color = argb(p.sub)
        )
    }

    Spacer(Modifier.height(16.dp))

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(132.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        for (m in 1..12) {
            val mins = months[m - 1]
            val isPeak = m == peakMonth
            val barH = if (mins > 0) ((mins / maxMonth) * 108f).coerceIn(8f, 108f).dp else 4.dp
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Bottom
            ) {
                if (isPeak) {
                    Text(
                        text = formatQuarterMinutesLabel(mins),
                        style = skin.monoStyle(10.sp, weight = FontWeight.Bold),
                        color = argb(p.accent2),
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.wrapContentWidth(unbounded = true)
                    )
                    Spacer(Modifier.height(4.dp))
                }
                val barColor = when {
                    isPeak -> argb(p.accent)
                    mins > 0 -> argb(p.accent2)
                    else -> p.ink.alpha(0.18f)
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.74f)
                        .height(barH)
                        .background(barColor)
                        .then(if (mins > 0) Modifier.border(1.5.dp, PopInk) else Modifier)
                )
            }
        }
    }
    Box(
        Modifier
            .fillMaxWidth()
            .height(2.dp)
            .background(argb(p.ink))
    )
    Spacer(Modifier.height(7.dp))
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        for (m in 1..12) {
            val isPeak = m == peakMonth
            Text(
                text = "$m",
                style = skin.monoStyle(10.sp, weight = if (isPeak) FontWeight.Black else FontWeight.Medium),
                color = if (isPeak) argb(p.accent2) else argb(p.sub),
                textAlign = TextAlign.Center,
                maxLines = 1,
                modifier = Modifier.weight(1f)
            )
        }
    }

    // Platform share bar & legend
    if (report.platformShares.isNotEmpty()) {
        val segColors = listOf(argb(p.accent), argb(p.accent2), PopGreen, p.ink.alpha(0.78f), argb(p.sub))
        Spacer(Modifier.height(24.dp))
        Text(
            text = "跨平台声景版图",
            style = skin.bodyStyle(13.5.sp, weight = FontWeight.Bold, lineHeightMul = 1.3f),
            color = argb(p.ink)
        )
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(11.dp)
                .border(1.5.dp, PopInk)
                .background(p.ink.alpha(0.10f))
        ) {
            report.platformShares.take(5).forEachIndexed { idx, share ->
                Box(
                    Modifier
                        .weight(share.ratio.coerceAtLeast(0.04f))
                        .fillMaxHeight()
                        .background(segColors[idx % segColors.size])
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            report.platformShares.take(5).forEachIndexed { idx, share ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(8.dp)
                            .background(segColors[idx % segColors.size])
                            .border(1.dp, PopInk)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "${share.label} ${(share.ratio * 100f).toInt()}%",
                        style = skin.bodyStyle(11.5.sp, weight = FontWeight.Bold, lineHeightMul = 1.2f),
                        color = argb(p.sub),
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun SeasonVinylSleeveCard(
    meta: SeasonMeta,
    stat: SeasonalTrackStat?,
    quarterMinutes: Int,
    skin: AnnualSkin,
    isPlayingThis: Boolean,
    onPlayTrack: (Track) -> Unit,
    modifier: Modifier = Modifier
) {
    if (stat != null) {
        Box(
            modifier = modifier
                .padding(end = 4.dp, bottom = 4.dp)
                .drawBehind {
                    if (size.width <= 0f || size.height <= 0f) return@drawBehind
                    val s = 4.dp.toPx()
                    drawRect(color = PopInk, topLeft = Offset(s, s), size = size)
                }
                .background(CreamPaper)
                .border(2.dp, PopInk)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { onPlayTrack(stat.track) }
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(meta.accentBg)
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${meta.cn} ${meta.en}",
                        style = skin.monoStyle(9.5.sp, spacing = 0.5.sp),
                        color = meta.accentFg,
                        maxLines = 1
                    )
                    Text(
                        text = formatQuarterMinutesLabel(stat.seasonTotalMinutes.takeIf { it > 0 } ?: quarterMinutes),
                        style = skin.monoStyle(9.5.sp),
                        color = meta.accentFg,
                        maxLines = 1
                    )
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(1.5.dp)
                        .background(PopInk)
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(9.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .border(1.5.dp, PopInk)
                            .background(Color(0xFF1A1A1A))
                    ) {
                        AlbumArtwork(
                            url = stat.track.coverUrl,
                            contentDescription = stat.track.title,
                            size = maxWidth,
                            cornerRadius = 0.dp
                        )
                        if (isPlayingThis) {
                            PlayingBadge(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(6.dp),
                                bg = PopInk,
                                fg = PopYellow
                            )
                        }
                    }
                    Text(
                        text = stat.track.title,
                        style = skin.displayStyle(14.sp, lineHeightMul = 1.2f),
                        color = PopInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${stat.track.artist} · ${formatAnnualCount(stat.playCount)}次",
                        style = skin.bodyStyle(11.sp, weight = FontWeight.Medium, lineHeightMul = 1.2f),
                        color = Color(0xFF5A5146),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    } else {
        // Tasteful dashed standby card when a quarter had no plays
        Box(
            modifier = modifier
                .padding(end = 4.dp, bottom = 4.dp)
                .background(Color.White.copy(alpha = 0.08f))
                .drawBehind {
                    if (size.width <= 0f || size.height <= 0f) return@drawBehind
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.45f),
                        cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                        style = Stroke(
                            width = 1.5.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
                        )
                    )
                }
                .padding(12.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.74f),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Box(
                    modifier = Modifier
                        .background(meta.accentBg)
                        .border(1.5.dp, PopInk)
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = "${meta.cn} ${meta.en}",
                        style = skin.monoStyle(9.5.sp, spacing = 0.5.sp),
                        color = meta.accentFg,
                        maxLines = 1
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = "待点亮",
                        style = skin.displayStyle(16.sp, lineHeightMul = 1.2f),
                        color = Color.White
                    )
                    Text(
                        text = "这一季暂未留下主打曲",
                        style = skin.bodyStyle(11.sp, lineHeightMul = 1.35f),
                        color = Color(0xFFDCE2FF),
                        maxLines = 2
                    )
                }
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// BAND 04 — SONG OF THE YEAR (#FF4B2B VIBRANT ORANGE-RED)
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun AnnualSongBand(
    report: ListeningReport,
    skin: AnnualSkin,
    p: AnnualBandPalette,
    currentTrackId: String?,
    isPlaying: Boolean,
    onPlayTrack: (Track) -> Unit
) {
    val tracks = report.topTracks.take(5)
    val song = tracks.firstOrNull() ?: return
    val isSongPlaying = currentTrackId == song.track.id && isPlaying

    AnnualKicker(AnnualBand.SONG, skin, p)
    Spacer(Modifier.height(22.dp))

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onPlayTrack(song.track) },
        contentAlignment = Alignment.Center
    ) {
        PopCoverStage(
            track = song.track,
            coverSize = 220.dp,
            badgeColor = PopYellow,
            isPlayingThis = isSongPlaying
        )
    }

    Spacer(Modifier.height(22.dp))

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onPlayTrack(song.track) },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = song.track.title,
                style = skin.displayStyle(26.sp, lineHeightMul = 1.2f),
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = song.track.artist,
                style = skin.bodyStyle(14.sp, weight = FontWeight.Bold, lineHeightMul = 1.3f),
                color = argb(p.sub),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(14.dp))
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(PopInk),
            contentAlignment = Alignment.Center
        ) {
            if (isSongPlaying) {
                MiniEqualizerIndicator(isPlaying = true, color = PopYellow)
            } else {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = "播放年度之歌",
                    tint = Color.White,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
    }
    Spacer(Modifier.height(10.dp))
    Text(
        text = "这一年播放 ${formatAnnualCount(song.playCount)} 次 · 陪伴你 ${formatMonthlyDurationCn(song.listenedMs)}",
        style = skin.bodyStyle(13.sp, weight = FontWeight.Bold, lineHeightMul = 1.45f),
        color = PopYellow
    )

    val runners = tracks.drop(1)
    if (runners.isNotEmpty()) {
        Spacer(Modifier.height(18.dp))
        runners.forEachIndexed { idx, stat ->
            AnnualRuleLine(p)
            AnnualTrackRow(
                rank = idx + 2,
                stat = stat,
                skin = skin,
                p = p,
                isCurrent = currentTrackId == stat.track.id,
                isPlaying = isPlaying,
                onClick = { onPlayTrack(stat.track) }
            )
        }
    }
}

@Composable
private fun PopCoverStage(
    track: Track?,
    coverSize: Dp,
    badgeColor: Color?,
    isPlayingThis: Boolean
) {
    val shadow = 6.dp
    val badge = 66.dp
    val extraW = if (badgeColor != null) badge * 0.42f else 0.dp
    Box(
        modifier = Modifier
            .width(coverSize + shadow + extraW)
            .height(coverSize + shadow + if (badgeColor != null) 10.dp else 0.dp)
    ) {
        val top = if (badgeColor != null) 10.dp else 0.dp
        Box(
            Modifier
                .offset(x = shadow, y = top + shadow)
                .size(coverSize)
                .background(PopInk)
        )
        Box(
            modifier = Modifier
                .offset(y = top)
                .size(coverSize)
                .background(Color.White)
                .border(2.dp, PopInk)
                .padding(2.dp)
        ) {
            AlbumArtwork(
                url = track?.coverUrl,
                contentDescription = track?.title,
                size = coverSize - 4.dp,
                cornerRadius = 0.dp
            )
            if (isPlayingThis) {
                PlayingBadge(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(10.dp),
                    bg = PopInk,
                    fg = PopYellow
                )
            }
        }
        if (badgeColor != null) {
            val badgeInk = if (badgeColor == PopYellow) PopInk else Color.White
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(badge)
                    .rotate(-12f)
                    .clip(CircleShape)
                    .background(badgeColor)
                    .border(2.dp, PopInk, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "NO.1",
                        style = TextStyle(
                            fontFamily = FontFamily.SansSerif,
                            fontWeight = FontWeight.Black,
                            fontSize = 17.sp,
                            lineHeight = 18.sp,
                            letterSpacing = (-0.5).sp
                        ),
                        color = badgeInk,
                        maxLines = 1
                    )
                    Text(
                        text = "SONG",
                        style = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 9.sp,
                            letterSpacing = 1.sp
                        ),
                        color = badgeInk,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayingBadge(modifier: Modifier, bg: Color, fg: Color) {
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(bg)
            .padding(7.dp)
    ) {
        MiniEqualizerIndicator(isPlaying = true, color = fg)
    }
}

@Composable
private fun AnnualRuleLine(p: AnnualBandPalette) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(1.5.dp)
            .background(p.ink.alpha(0.45f))
    )
}

@Composable
private fun AnnualTrackRow(
    rank: Int,
    stat: RankedTrackStat,
    skin: AnnualSkin,
    p: AnnualBandPalette,
    isCurrent: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = String.format(Locale.US, "%02d", rank),
            style = skin.rankStyle(15.sp),
            color = Color.White,
            modifier = Modifier.width(30.dp)
        )
        Box(
            modifier = Modifier
                .size(46.dp)
                .border(1.5.dp, PopInk)
        ) {
            AlbumArtwork(
                url = stat.track.coverUrl,
                contentDescription = stat.track.title,
                size = 46.dp,
                cornerRadius = 0.dp
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stat.track.title,
                style = skin.displayStyle(15.sp, lineHeightMul = 1.25f),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = stat.track.artist,
                style = skin.bodyStyle(12.sp, lineHeightMul = 1.3f),
                color = argb(p.sub),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(10.dp))
        if (isCurrent && isPlaying) {
            MiniEqualizerIndicator(isPlaying = true, color = Color.White)
        } else {
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "${formatAnnualCount(stat.playCount)} 次",
                    style = skin.monoStyle(11.5.sp, weight = FontWeight.Bold),
                    color = Color.White,
                    maxLines = 1
                )
                Text(
                    text = formatMonthlyCompactDurationEn(stat.listenedMs),
                    style = skin.monoStyle(10.5.sp),
                    color = argb(p.sub),
                    maxLines = 1
                )
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// BAND 05 — PRIVATE MUSIC FESTIVAL POSTER (#3DDC97 EMERALD GREEN)
// ─────────────────────────────────────────────────────────────────────────────

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AnnualFestivalBand(report: ListeningReport, skin: AnnualSkin, p: AnnualBandPalette) {
    val lineup = remember(report) { annualFestivalArtists(report) }
    val headliner = lineup.firstOrNull() ?: return
    val coHeadliners = lineup.drop(1).take(2)
    val specialGuests = lineup.drop(3).take(7)
    val sharePct = annualLeadArtistSharePct(report)
    val liveSpec = remember(report) { formatFestivalFooterSpec(report) }

    AnnualKicker(AnnualBand.FESTIVAL, skin, p)
    Spacer(Modifier.height(18.dp))

    // Iconic Warm-Cream Music Festival Poster Card with double frame & hard offset shadow
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(end = 6.dp, bottom = 6.dp)
            .drawBehind {
                if (size.width <= 0f || size.height <= 0f) return@drawBehind
                val s = 6.dp.toPx()
                drawRect(color = PopInk, topLeft = Offset(s, s), size = size)
            }
            .background(CreamPaper)
            .border(2.5.dp, PopInk)
            .padding(6.dp)
            .border(1.dp, PopInk)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Festival Top Header Banner
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(PopInk)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "★  LX PURE SOUND FEST ${report.year}  ★",
                    style = skin.monoStyle(11.5.sp, spacing = 1.4.sp),
                    color = PopYellow,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // HEADLINER TIER
                Text(
                    text = "★ HEADLINER · 年度领衔压轴 ★",
                    style = skin.monoStyle(10.sp, spacing = 1.1.sp),
                    color = PopOrange,
                    maxLines = 1
                )
                Spacer(Modifier.height(14.dp))

                Box(modifier = Modifier.size(84.dp)) {
                    Box(
                        Modifier
                            .offset(4.dp, 4.dp)
                            .size(78.dp)
                            .clip(CircleShape)
                            .background(PopInk)
                    )
                    Box(
                        modifier = Modifier
                            .size(78.dp)
                            .clip(CircleShape)
                            .background(PopYellow)
                            .border(2.5.dp, PopInk, CircleShape)
                            .padding(3.dp)
                    ) {
                        AlbumArtwork(
                            url = headliner.coverUrl,
                            contentDescription = headliner.name,
                            size = 72.dp,
                            cornerRadius = 36.dp
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))

                Text(
                    text = headliner.name,
                    style = skin.displayStyle(
                        if (headliner.name.length >= 10) 28.sp else 36.sp,
                        lineHeightMul = 1.08f
                    ),
                    color = PopInk,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(Modifier.height(10.dp))

                Box(
                    modifier = Modifier
                        .background(PopOrange)
                        .border(1.5.dp, PopInk)
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "占全年 ${String.format(Locale.US, "%.1f%%", sharePct)} · 落针 ${formatAnnualCount(headliner.playCount)} 次",
                        style = skin.monoStyle(10.5.sp, spacing = 0.4.sp),
                        color = Color.White,
                        maxLines = 1
                    )
                }

                if (headliner.topTrackTitle.isNotBlank()) {
                    Spacer(Modifier.height(7.dp))
                    Text(
                        text = "压轴安可曲《${headliner.topTrackTitle}》",
                        style = skin.bodyStyle(12.sp, weight = FontWeight.Bold, lineHeightMul = 1.3f),
                        color = Color(0xFF4A4234),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // CO-HEADLINERS TIER (Top 2 · Top 3)
                if (coHeadliners.isNotEmpty()) {
                    Spacer(Modifier.height(18.dp))
                    FestivalDivider()
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = "CO-HEADLINERS · 联合领衔",
                        style = skin.monoStyle(9.5.sp, spacing = 1.2.sp),
                        color = PopBlue,
                        maxLines = 1
                    )
                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        coHeadliners.forEachIndexed { idx, artist ->
                            if (idx > 0) {
                                Text(
                                    text = "  •  ",
                                    style = skin.displayStyle(21.sp, lineHeightMul = 1.2f),
                                    color = PopOrange
                                )
                            }
                            Text(
                                text = artist.name,
                                style = skin.displayStyle(22.sp, lineHeightMul = 1.2f),
                                color = PopInk,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = coHeadliners.joinToString("  ·  ") {
                            "${formatAnnualCount(it.playCount)} 次 (${formatMonthlyCompactDurationEn(it.listenedMs)})"
                        },
                        style = skin.monoStyle(10.sp, weight = FontWeight.Bold),
                        color = Color(0xFF5A5146),
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // SPECIAL GUESTS TIER (Top 4–Top 10)
                if (specialGuests.isNotEmpty()) {
                    Spacer(Modifier.height(16.dp))
                    FestivalDivider()
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = "SPECIAL GUESTS · 特邀阵容",
                        style = skin.monoStyle(9.5.sp, spacing = 1.2.sp),
                        color = Color(0xFF5A5146),
                        maxLines = 1
                    )
                    Spacer(Modifier.height(10.dp))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        specialGuests.forEach { artist ->
                            Box(
                                modifier = Modifier
                                    .background(Color(0xFFFFF4E0))
                                    .border(1.2.dp, PopInk)
                                    .padding(horizontal = 9.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = artist.name,
                                    style = skin.bodyStyle(13.5.sp, weight = FontWeight.Black, lineHeightMul = 1.2f),
                                    color = PopInk,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            // Bottom Festival Spec Footer Strip
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(PopInk)
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = liveSpec,
                    style = skin.monoStyle(10.sp, spacing = 1.1.sp),
                    color = PopYellow,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun FestivalDivider() {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            Modifier
                .weight(1f)
                .height(1.2.dp)
                .background(PopInk.copy(alpha = 0.25f))
        )
        Text(
            text = "✦",
            style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Bold),
            color = PopInk
        )
        Box(
            Modifier
                .weight(1f)
                .height(1.2.dp)
                .background(PopInk.copy(alpha = 0.25f))
        )
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// BAND 06 — AUDIO AWARDS STICKER WALL + ARCHIVE STRIP (#FFF4E0 CREAM)
// ─────────────────────────────────────────────────────────────────────────────

private data class AwardStickerColors(
    val bg: Color,
    val ink: Color,
    val sub: Color,
    val tagBg: Color,
    val tagFg: Color
)

private fun awardStickerColorsFor(slot: Int): AwardStickerColors = when (slot % 4) {
    0 -> AwardStickerColors(PopYellow, PopInk, Color(0xFF3A3000), PopInk, PopYellow)
    1 -> AwardStickerColors(PopPink, PopInk, Color(0xFF3B0A20), PopInk, PopYellow)
    2 -> AwardStickerColors(PopGreen, PopInk, Color(0xFF123C2B), PopInk, PopGreen)
    else -> AwardStickerColors(PopBlue, Color.White, Color(0xFFDCE2FF), PopYellow, PopInk)
}

private val AWARD_TILTS_DEG = floatArrayOf(-1.8f, 1.6f, 1.3f, -1.5f)

@Composable
private fun AnnualAwardsBand(report: ListeningReport, skin: AnnualSkin, p: AnnualBandPalette) {
    val awards = remember(report) { buildAnnualAwards(report) }

    AnnualKicker(AnnualBand.AWARDS, skin, p)
    Spacer(Modifier.height(14.dp))
    Text(
        text = "属于你的 ${report.year} 年度趣味头衔",
        style = skin.displayStyle(23.sp, lineHeightMul = 1.2f),
        color = argb(p.ink)
    )
    Spacer(Modifier.height(18.dp))

    // 2-Column Tilted Sticker Grid
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        val rows = (awards.size + 1) / 2
        for (row in 0 until rows) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                for (col in 0 until 2) {
                    val idx = row * 2 + col
                    val badge = awards.getOrNull(idx)
                    if (badge != null) {
                        AwardStickerCard(
                            badge = badge,
                            tiltDeg = AWARD_TILTS_DEG[idx % AWARD_TILTS_DEG.size],
                            skin = skin,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }

    Spacer(Modifier.height(26.dp))

    // Clean 1-Row Archive Ledger Bar
    Text(
        text = "曲库私藏 · ARCHIVE LEDGER",
        style = skin.monoStyle(10.5.sp, spacing = skin.kickerLetterSpacingSp.sp),
        color = argb(p.sub),
        maxLines = 1
    )
    Spacer(Modifier.height(10.dp))
    AnnualStatRow(
        skin = skin,
        p = p,
        items = listOf(
            formatAnnualCount(report.favoritesCount) to "红心收藏",
            formatAnnualCount(report.playlistsCount) to "我的歌单",
            formatAnnualCount(report.totalPlaylistTracksCount) to "歌单曲目",
            formatAnnualCount(report.downloadsCount) to "离线典藏"
        ),
        highlightIndex = 0
    )
}

@Composable
private fun AwardStickerCard(
    badge: AnnualAwardBadge,
    tiltDeg: Float,
    skin: AnnualSkin,
    modifier: Modifier = Modifier
) {
    val c = awardStickerColorsFor(badge.accentSlot)
    Box(
        modifier = modifier
            .padding(horizontal = 2.dp, vertical = 3.dp)
            .rotate(tiltDeg)
            .padding(end = 4.dp, bottom = 4.dp)
            .drawBehind {
                if (size.width <= 0f || size.height <= 0f) return@drawBehind
                val s = 4.dp.toPx()
                drawRect(color = PopInk, topLeft = Offset(s, s), size = size)
            }
            .background(c.bg)
            .border(2.dp, PopInk)
            .padding(12.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(3.dp))
                    .background(c.tagBg)
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text(
                    text = badge.tag,
                    style = skin.monoStyle(9.5.sp, spacing = 0.8.sp),
                    color = c.tagFg,
                    maxLines = 1
                )
            }
            Text(
                text = badge.title,
                style = skin.displayStyle(17.sp, lineHeightMul = 1.2f),
                color = c.ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = badge.subtitle,
                style = skin.bodyStyle(11.5.sp, weight = FontWeight.Bold, lineHeightMul = 1.38f),
                color = c.sub,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// SHARED 4-COLUMN STAT LEDGER
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun AnnualStatRow(
    skin: AnnualSkin,
    p: AnnualBandPalette,
    items: List<Pair<String, String>>,
    highlightIndex: Int
) {
    val ruleColor = argb(p.ink)
    Column(modifier = Modifier.fillMaxWidth()) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(2.dp)
                .background(ruleColor)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            verticalAlignment = Alignment.CenterVertically
        ) {
            items.forEachIndexed { idx, (value, label) ->
                if (idx > 0) {
                    Box(
                        Modifier
                            .width(1.5.dp)
                            .fillMaxHeight()
                            .background(ruleColor)
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = 12.dp, horizontal = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = value,
                        style = skin.displayStyle(
                            when {
                                value.length >= 7 -> 14.sp
                                value.length >= 5 -> 16.sp
                                else -> 19.sp
                            },
                            lineHeightMul = 1.15f
                        ),
                        color = if (idx == highlightIndex) argb(p.accent) else argb(p.ink),
                        maxLines = 1,
                        softWrap = false
                    )
                    Text(
                        text = label,
                        style = skin.bodyStyle(10.5.sp, weight = FontWeight.Bold, lineHeightMul = 1.2f),
                        color = argb(p.sub),
                        maxLines = 1
                    )
                }
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(2.dp)
                .background(ruleColor)
        )
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// BAND 07 — EPILOGUE + EXPORT (#FFD23F CHROME YELLOW)
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun AnnualEpilogueBand(
    report: ListeningReport,
    skin: AnnualSkin,
    p: AnnualBandPalette,
    isExportingPoster: Boolean,
    onSavePoster: () -> Unit,
    onSharePoster: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier
                .width(44.dp)
                .height(3.dp)
                .background(argb(p.accent))
        )
        Spacer(Modifier.height(20.dp))
        Text(
            text = poeticClosingLineFor(report),
            style = skin.displayStyle(21.sp, lineHeightMul = 1.4f),
            color = argb(p.ink),
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 6.dp)
        )
        Spacer(Modifier.height(20.dp))
        Box(
            Modifier
                .width(44.dp)
                .height(3.dp)
                .background(argb(p.accent))
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = "LX PURE  ·  ${report.year}",
            style = skin.monoStyle(10.5.sp, spacing = 2.8.sp),
            color = argb(p.sub)
        )
        Spacer(Modifier.height(24.dp))

        val corner = 6.dp
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(52.dp)
                    .clip(RoundedCornerShape(corner))
                    .background(argb(skin.ctaBg))
                    .clickable(enabled = !isExportingPoster) { onSavePoster() },
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isExportingPoster) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = argb(skin.ctaText)
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = null,
                        tint = argb(skin.ctaText),
                        modifier = Modifier.size(18.dp)
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (isExportingPoster) "正在镌刻长图…" else "保存年度长图",
                    style = skin.displayStyle(15.sp, lineHeightMul = 1.2f),
                    color = argb(skin.ctaText),
                    maxLines = 1
                )
            }
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(corner))
                    .border(skin.shareStrokeWidthDp.dp, argb(skin.shareStroke), RoundedCornerShape(corner))
                    .clickable(enabled = !isExportingPoster) { onSharePoster() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Share,
                    contentDescription = "分享年度长图",
                    tint = argb(skin.shareStroke),
                    modifier = Modifier.size(19.dp)
                )
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// SHARED ANNUAL HELPERS (used by Page + Poster Painter)
// ─────────────────────────────────────────────────────────────────────────────

internal fun formatAnnualTicketSerial(report: ListeningReport): String {
    val hours = (report.totalListenedMs / 3_600_000.0).roundToInt()
    val code = (if (hours > 0) hours else report.totalPlayCount).coerceIn(0, 9999)
    return String.format(Locale.US, "#%04d-%04d", report.year, code)
}

internal fun formatBusiestDayHeadline(listenedMs: Long, distinctTrackCount: Int): String {
    val safeMs = listenedMs.coerceAtLeast(0L)
    val duration = if (safeMs >= 3_600_000L) {
        "${String.format(Locale.US, "%.1f", safeMs / 3_600_000.0)} 小时"
    } else {
        "${(safeMs / 60_000L).coerceAtLeast(1L)} 分钟"
    }
    return "$duration · ${formatAnnualCount(distinctTrackCount)} 首歌"
}

internal fun formatFestivalFooterSpec(report: ListeningReport): String {
    val safeMs = report.totalListenedMs.coerceAtLeast(0L)
    val liveDuration = if (safeMs >= 3_600_000L) {
        "${(safeMs / 3_600_000.0).roundToInt().coerceAtLeast(1)}H LIVE"
    } else {
        "${(safeMs / 60_000L).coerceAtLeast(1L)}M LIVE"
    }
    return "$liveDuration  ·  ${formatAnnualCount(report.uniqueArtistCount)} ARTISTS  ·  ${annualYearLength(report.year)} DAYS"
}

internal fun annualPoeticTimeMetaphor(totalListenedMs: Long): String {
    val safeMs = totalListenedMs.coerceAtLeast(0L)
    val hours = safeMs / 3_600_000.0
    val minutes = safeMs / 60_000.0
    return when {
        hours >= 24.0 -> String.format(
            Locale.US,
            "这一年，你在轻雪的旋律里度过了 %.1f 个昼夜",
            hours / 24.0
        )
        minutes >= 42.0 -> "足以伴你完整听完 ${maxOf(1, (minutes / 42.0).toInt())} 张黑胶专辑"
        minutes >= 1.0 -> "每一段停驻的旋律，都在为你铭刻年度声音典藏"
        else -> "轻雪已为你留好扉页，等待今年的第一个音符"
    }
}

internal fun formatQuarterMinutesLabel(mins: Int): String = when {
    mins >= 60 -> String.format(Locale.US, "%.1fh", mins / 60.0)
    mins > 0 -> "${mins}m"
    else -> "0m"
}
