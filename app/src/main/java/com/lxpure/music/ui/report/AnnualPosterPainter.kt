package com.lxpure.music.ui.report

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import com.lxpure.music.domain.model.ListeningReport
import com.lxpure.music.domain.model.RankedTrackStat
import com.lxpure.music.domain.model.SeasonalTrackStat
import com.lxpure.music.domain.model.Track
import java.time.LocalDate
import java.util.Locale
import kotlin.math.ceil

// ─────────────────────────────────────────────────────────────────────────────
// ANNUAL LONG POSTER — VIRAL V2 POP YEARBOOK (撞色年鉴), 1080px wide.
// Paints the exact same 8 bands as ListeningReportAnnualSection.kt.
// All band heights are pure JVM-testable functions of the report so bitmap
// height always matches what is painted without hitting the 8200px cap.
// ─────────────────────────────────────────────────────────────────────────────

internal object AnnualPosterLayout {
    const val WIDTH = 1080f
    const val MARGIN = 64f
    const val PAD_TOP = 56f
    const val PAD_BOTTOM = 56f
    const val KICKER = 54f

    // Band 00 — PASS Ticket Stub
    const val PASS_OUTER_TOP = 48f
    const val PASS_OUTER_BOTTOM = 52f
    const val PASS_HEADER_BAR = 68f
    const val PASS_UPPER_BASE = 416f // topPad(34) + year(190) + personaKicker(30) + title(74) + sub(76) + gap(12)
    const val PASS_TAG_ROW = 50f
    const val PASS_TAG_GAP = 14f
    const val PASS_NOTCH_STRIP = 64f
    const val PASS_LOWER_COVER_ROW = 256f
    const val PASS_LEAD_CAPTION = 58f
    const val PASS_BARCODE = 86f
    const val STAT_ROW = 132f

    // Band 01 — MOMENTS
    const val MOMENTS_HEADLINE = 68f
    const val MOMENT_CARD_H = 260f
    const val MOMENT_GRID_GAP = 22f

    // Band 02 — CALENDAR (6×2 with generous 28f column gap)
    const val CAL_HEADLINE = 114f
    const val CAL_COLS = 6
    const val CAL_COL_GAP = 28f
    const val CAL_ROW_GAP = 26f
    const val CAL_LABEL = 36f
    const val CAL_LEGEND = 30f

    // Band 03 — SEASONS + 12 MONTHS + PLATFORMS
    const val SEASONS_HEADLINE = 58f
    const val SEASON_CARD_H = 192f
    const val SEASON_GRID_GAP = 22f
    const val SEASONS_COMPACT_STRIP = 94f
    const val MONTHS_HEADLINE = 96f
    const val MONTHS_BARS = 208f
    const val MONTHS_AXIS = 42f
    const val MONTHS_PLATFORM = 94f

    // Band 04 — SONG OF THE YEAR
    const val SONG_COVER_ROW = 372f
    const val GRID_GAP = 18f
    const val SONG_CELL = 112f

    // Band 05 — PRIVATE MUSIC FESTIVAL POSTER
    const val FEST_HEADER = 72f
    const val FEST_HEADLINER = 416f
    const val FEST_CO_HEADLINERS = 152f
    const val FEST_SPECIAL_GUESTS = 200f
    const val FEST_FOOTER = 66f

    // Band 06 — AWARDS STICKER WALL + ARCHIVE
    const val AWARDS_HEADLINE = 64f
    const val AWARD_STICKER_H = 204f
    const val AWARD_GRID_GAP = 26f
    const val ARCHIVE_LABEL = 40f

    // Band 07 — EPILOGUE + 2-LINE QR FOOTER
    const val EPILOGUE_QUOTE = 220f
    const val QR_BLOCK = 196f

    val CONTENT_WIDTH: Float get() = WIDTH - MARGIN * 2f

    fun calCellSize(): Float {
        val colW = (CONTENT_WIDTH - CAL_COL_GAP * (CAL_COLS - 1)) / CAL_COLS
        return colW / 7f
    }

    fun calMonthBlock(): Float = CAL_LABEL + calCellSize() * 6f

    fun passTagRows(report: ListeningReport): Int {
        val tags = report.persona.tags
        if (tags.isEmpty()) return 0
        val innerW = CONTENT_WIDTH - 68f
        var rows = 1
        var x = 0f
        for (tag in tags) {
            val w = 22f + tag.length * 30f + 36f
            if (x > 0f && x + w > innerW) {
                rows++
                x = 0f
            }
            x += w + 14f
        }
        return rows.coerceIn(1, 2)
    }

    fun momentsCount(report: ListeningReport): Int {
        var c = 0
        if (report.firstTrackOfYear != null) c++
        if (report.busiestDay != null) c++
        if (report.latestNightMoment != null) c++
        if (report.singleDayObsession != null) c++
        return c
    }

    fun gridRows(count: Int): Int = if (count <= 0) 0 else (count + 1) / 2

    fun gridHeight(rows: Int, cell: Float, gap: Float = GRID_GAP): Float =
        if (rows <= 0) 0f else rows * cell + (rows - 1) * gap

    fun bandHeight(band: AnnualBand, report: ListeningReport): Float = when (band) {
        AnnualBand.PASS -> {
            val tagRows = passTagRows(report)
            val tagsH = if (tagRows == 0) 0f else 18f + tagRows * PASS_TAG_ROW + (tagRows - 1) * PASS_TAG_GAP
            val hasLead = report.topTracks.isNotEmpty()
            val leadCapH = if (hasLead) 20f + PASS_LEAD_CAPTION else 0f
            val upperH = PASS_UPPER_BASE + tagsH + 22f
            val lowerH = 20f + PASS_LOWER_COVER_ROW + leadCapH + 24f + PASS_BARCODE + 24f + STAT_ROW + 30f
            PASS_OUTER_TOP + PASS_HEADER_BAR + upperH + PASS_NOTCH_STRIP + lowerH + 14f + PASS_OUTER_BOTTOM
        }
        AnnualBand.MOMENTS -> {
            val rows = gridRows(momentsCount(report))
            val cardsH = gridHeight(rows, MOMENT_CARD_H, MOMENT_GRID_GAP)
            PAD_TOP + KICKER + 16f + MOMENTS_HEADLINE + 22f + cardsH + PAD_BOTTOM
        }
        AnnualBand.CALENDAR ->
            PAD_TOP + KICKER + CAL_HEADLINE + 24f + (calMonthBlock() * 2f + CAL_ROW_GAP) + 22f + CAL_LEGEND + PAD_BOTTOM
        AnnualBand.SEASONS -> {
            val seasonBlockH = if (report.seasonalTracks.isNotEmpty()) {
                14f + SEASONS_HEADLINE + 20f + (SEASON_CARD_H * 2f + SEASON_GRID_GAP) + 36f
            } else {
                18f + SEASONS_COMPACT_STRIP + 32f
            }
            PAD_TOP + KICKER + seasonBlockH +
                MONTHS_HEADLINE + 18f + MONTHS_BARS + MONTHS_AXIS +
                (if (report.platformShares.isNotEmpty()) MONTHS_PLATFORM else 0f) +
                PAD_BOTTOM
        }
        AnnualBand.SONG -> {
            val runners = (report.topTracks.take(5).size - 1).coerceAtLeast(0)
            val gridH = gridHeight(gridRows(runners), SONG_CELL)
            PAD_TOP + KICKER + 14f + SONG_COVER_ROW + (if (gridH > 0f) 28f + gridH else 0f) + PAD_BOTTOM
        }
        AnnualBand.FESTIVAL -> {
            val lineup = annualFestivalArtists(report)
            val coH = if (lineup.size >= 2) FEST_CO_HEADLINERS else 0f
            val guestsH = if (lineup.size >= 4) FEST_SPECIAL_GUESTS else 0f
            val cardH = 16f + FEST_HEADER + FEST_HEADLINER + coH + guestsH + FEST_FOOTER + 16f + 16f
            PAD_TOP + KICKER + 20f + cardH + PAD_BOTTOM
        }
        AnnualBand.AWARDS -> {
            val awardRows = gridRows(buildAnnualAwards(report).size)
            val stickersH = gridHeight(awardRows, AWARD_STICKER_H, AWARD_GRID_GAP)
            PAD_TOP + KICKER + 14f + AWARDS_HEADLINE + 24f + stickersH + 34f + ARCHIVE_LABEL + STAT_ROW + PAD_BOTTOM
        }
        AnnualBand.EPILOGUE ->
            PAD_TOP + 6f + 26f + EPILOGUE_QUOTE + 26f + 6f + 24f + 28f + 44f + 22f + QR_BLOCK + 48f
    }
}

/** Uncapped sum of all visible band heights (used by tests to prove the 8200px cap is never hit). */
internal fun annualPosterContentHeight(report: ListeningReport): Float =
    annualVisibleBands(report).sumOf { AnnualPosterLayout.bandHeight(it, report).toDouble() }.toFloat()

internal fun computeAnnualPosterHeight(report: ListeningReport): Int =
    ceil(annualPosterContentHeight(report).toDouble()).toInt().coerceIn(
        ListeningReportPosterRenderer.MIN_POSTER_HEIGHT,
        ListeningReportPosterRenderer.MAX_ANNUAL_POSTER_HEIGHT
    )

internal object AnnualPosterPainter {

    private const val POP_INK = 0xFF111111.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()
    private const val CREAM = 0xFFFFFDF5.toInt()
    private const val YELLOW = 0xFFFFD23F.toInt()
    private const val PINK = 0xFFFF5FA2.toInt()
    private const val GREEN = 0xFF3DDC97.toInt()
    private const val BLUE = 0xFF2340FF.toInt()
    private const val ORANGE = 0xFFFF4B2B.toInt()
    private const val SUB_WARM = 0xFF5A5146.toInt()
    private const val SUB_DARK = 0xFF4A4A4A.toInt()

    private class Fonts {
        val display: Typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
        val body: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        val bodyBold: Typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        val mono: Typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        val monoBold: Typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        val sans: Typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }

    private class Ctx(
        val canvas: Canvas,
        val report: ListeningReport,
        val skin: AnnualSkin,
        val fonts: Fonts,
        val covers: Map<String, Bitmap>
    ) {
        val m: Float = AnnualPosterLayout.MARGIN
        val right: Float = AnnualPosterLayout.WIDTH - AnnualPosterLayout.MARGIN
        val cw: Float = AnnualPosterLayout.CONTENT_WIDTH
    }

    fun draw(
        canvas: Canvas,
        canvasHeight: Int,
        report: ListeningReport,
        coverBitmaps: Map<String, Bitmap>
    ) {
        val skin = AnnualPopSkin
        val ctx = Ctx(canvas, report, skin, Fonts(), coverBitmaps)
        val w = AnnualPosterLayout.WIDTH
        canvas.drawColor(skin.palette(AnnualBand.EPILOGUE).bg)

        val bands = annualVisibleBands(report)
        var top = 0f
        bands.forEachIndexed { idx, band ->
            val h = AnnualPosterLayout.bandHeight(band, report)
            val isLast = idx == bands.lastIndex
            val bandH = if (isLast) (canvasHeight - top).coerceAtLeast(h) else h
            val p = skin.palette(band)
            canvas.drawRect(0f, top, w, top + bandH, fill(p.bg))
            if (idx > 0) {
                canvas.drawRect(0f, top, w, top + 7f, fill(POP_INK))
            }
            canvas.save()
            canvas.clipRect(0f, top, w, top + bandH)
            when (band) {
                AnnualBand.PASS -> drawPass(ctx, p, top, bandH)
                AnnualBand.MOMENTS -> drawMoments(ctx, p, top)
                AnnualBand.CALENDAR -> drawCalendar(ctx, p, top)
                AnnualBand.SEASONS -> drawSeasons(ctx, p, top)
                AnnualBand.SONG -> drawSong(ctx, p, top)
                AnnualBand.FESTIVAL -> drawFestival(ctx, p, top, bandH)
                AnnualBand.AWARDS -> drawAwards(ctx, p, top)
                AnnualBand.EPILOGUE -> drawEpilogue(ctx, p, top, top + bandH)
            }
            canvas.restore()
            top += bandH
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // SHARED PRIMITIVES
    // ─────────────────────────────────────────────────────────────────────────

    private fun fill(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }

    private fun stroke(color: Int, width: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = width
    }

    private fun text(
        color: Int,
        size: Float,
        typeface: Typeface,
        align: Paint.Align = Paint.Align.LEFT,
        spacing: Float = 0f
    ) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        textSize = size
        this.typeface = typeface
        textAlign = align
        letterSpacing = spacing
    }

    private fun a(color: Int, alpha: Float): Int = argbWithAlpha(color, alpha)

    private fun ellipsize(text: String, paint: TextPaint, maxWidth: Float): String =
        TextUtils.ellipsize(text, paint, maxWidth.coerceAtLeast(40f), TextUtils.TruncateAt.END).toString()

    private fun fitTextSize(text: String, paint: TextPaint, maxWidth: Float, minSize: Float) {
        while (paint.textSize > minSize && paint.measureText(text) > maxWidth) {
            paint.textSize = (paint.textSize - 2f).coerceAtLeast(minSize)
        }
    }

    private fun layout(
        text: String,
        paint: TextPaint,
        width: Float,
        maxLines: Int,
        spacingMult: Float,
        align: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL
    ): StaticLayout = StaticLayout.Builder
        .obtain(text, 0, text.length, paint, width.toInt().coerceAtLeast(60))
        .setAlignment(align)
        .setLineSpacing(0f, spacingMult)
        .setIncludePad(false)
        .setMaxLines(maxLines)
        .setEllipsize(TextUtils.TruncateAt.END)
        .build()

    private fun drawLayout(canvas: Canvas, layout: StaticLayout, left: Float, top: Float) {
        canvas.save()
        canvas.translate(left, top)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun centerCrop(bmp: Bitmap): Rect {
        val size = minOf(bmp.width, bmp.height)
        val l = (bmp.width - size) / 2
        val t = (bmp.height - size) / 2
        return Rect(l, t, l + size, t + size)
    }

    private fun drawCover(
        ctx: Ctx,
        rect: RectF,
        url: String?,
        radius: Float,
        fallbackBg: Int,
        fallbackInk: Int,
        circle: Boolean = false
    ) {
        val canvas = ctx.canvas
        val clip = Path().apply {
            if (circle) addOval(rect, Path.Direction.CW) else addRoundRect(rect, radius, radius, Path.Direction.CW)
        }
        canvas.save()
        canvas.clipPath(clip)
        val bmp = url?.takeIf { it.isNotBlank() }?.let { ctx.covers[it] }
        if (bmp != null && !bmp.isRecycled) {
            canvas.drawBitmap(bmp, centerCrop(bmp), rect, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        } else {
            canvas.drawRect(rect, fill(fallbackBg))
            val cx = rect.centerX()
            val cy = rect.centerY()
            val r = (minOf(rect.width(), rect.height()) * 0.30f).coerceAtLeast(1f)
            floatArrayOf(1f, 0.72f, 0.44f).forEachIndexed { i, f ->
                canvas.drawCircle(cx, cy, (r * f).coerceAtLeast(1f), stroke(a(fallbackInk, 0.55f - i * 0.12f), 2f))
            }
            canvas.drawCircle(cx, cy, (r * 0.14f).coerceAtLeast(1f), fill(a(fallbackInk, 0.7f)))
        }
        canvas.restore()
    }

    private fun drawKicker(ctx: Ctx, band: AnnualBand, p: AnnualBandPalette, top: Float) {
        val (cn, en) = annualBandTitle(band)
        val index = annualBandIndex(band)
        val canvas = ctx.canvas
        val baseline = top + AnnualPosterLayout.PAD_TOP + 26f
        val idxPaint = text(p.bg, 27f, ctx.fonts.monoBold, Paint.Align.CENTER)
        val boxW = idxPaint.measureText(index) + 26f
        val box = RectF(ctx.m, baseline - 29f, ctx.m + boxW, baseline + 9f)
        canvas.drawRoundRect(box, 6f, 6f, fill(p.ink))
        canvas.drawText(index, box.centerX(), baseline, idxPaint)
        val label = text(p.ink, 27f, ctx.fonts.monoBold, spacing = 0.04f)
        canvas.drawText(ellipsize("// $cn / $en", label, ctx.right - box.right - 20f), box.right + 20f, baseline, label)
    }

    private fun contentTop(top: Float) = top + AnnualPosterLayout.PAD_TOP + AnnualPosterLayout.KICKER

    private fun drawStatRow(
        ctx: Ctx,
        left: Float,
        right: Float,
        top: Float,
        ink: Int,
        sub: Int,
        accent: Int,
        items: List<Pair<String, String>>,
        highlightIndex: Int
    ) {
        val canvas = ctx.canvas
        val h = AnnualPosterLayout.STAT_ROW
        val width = right - left
        canvas.drawRect(left, top, right, top + 5f, fill(ink))
        canvas.drawRect(left, top + h - 5f, right, top + h, fill(ink))
        val colW = width / items.size
        items.forEachIndexed { idx, (value, label) ->
            val cx = left + colW * idx + colW / 2f
            if (idx > 0) {
                val x = left + colW * idx
                canvas.drawRect(x - 2f, top, x + 2f, top + h, fill(ink))
            }
            val vp = text(if (idx == highlightIndex) accent else ink, 48f, ctx.fonts.display, Paint.Align.CENTER)
            fitTextSize(value, vp, colW - 20f, 28f)
            canvas.drawText(value, cx, top + 74f, vp)
            val lp = text(sub, 23f, ctx.fonts.bodyBold, Paint.Align.CENTER)
            canvas.drawText(ellipsize(label, lp, colW - 14f), cx, top + 108f, lp)
        }
    }

    private fun drawPopCover(ctx: Ctx, cover: RectF, url: String?, shadow: Float) {
        val canvas = ctx.canvas
        canvas.drawRect(cover.left + shadow, cover.top + shadow, cover.right + shadow, cover.bottom + shadow, fill(POP_INK))
        canvas.drawRect(cover, fill(WHITE))
        drawCover(ctx, RectF(cover.left + 5f, cover.top + 5f, cover.right - 5f, cover.bottom - 5f), url, 0f, 0xFF222222.toInt(), WHITE)
        canvas.drawRect(cover, stroke(POP_INK, 5f))
    }

    private fun ticketPath(left: Float, top: Float, right: Float, bottom: Float, notchY: Float, r: Float): Path {
        return Path().apply {
            moveTo(left, top)
            lineTo(right, top)
            lineTo(right, notchY - r)
            arcTo(RectF(right - r, notchY - r, right + r, notchY + r), -90f, -180f, false)
            lineTo(right, bottom)
            lineTo(left, bottom)
            lineTo(left, notchY + r)
            arcTo(RectF(left - r, notchY - r, left + r, notchY + r), 90f, -180f, false)
            close()
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // BAND 00 — SOUND PASS TICKET STUB (#FFD23F)
    // ─────────────────────────────────────────────────────────────────────────

    private fun drawPass(ctx: Ctx, p: AnnualBandPalette, top: Float, bandH: Float) {
        val canvas = ctx.canvas
        val report = ctx.report
        val tLeft = ctx.m
        val tRight = ctx.right - 14f
        val tTop = top + AnnualPosterLayout.PASS_OUTER_TOP
        val tBottom = top + bandH - AnnualPosterLayout.PASS_OUTER_BOTTOM - 14f
        val innerL = tLeft + 38f
        val innerR = tRight - 38f
        val innerW = innerR - innerL

        val tagRows = AnnualPosterLayout.passTagRows(report)
        val tagsH = if (tagRows == 0) 0f else 18f + tagRows * AnnualPosterLayout.PASS_TAG_ROW + (tagRows - 1) * AnnualPosterLayout.PASS_TAG_GAP
        val notchY = tTop + AnnualPosterLayout.PASS_HEADER_BAR + AnnualPosterLayout.PASS_UPPER_BASE + tagsH + 22f + AnnualPosterLayout.PASS_NOTCH_STRIP / 2f
        val notchR = 26f

        // 1. Ticket Hard Shadow + Cream Paper Body (exact semicircular notches!)
        val shadowPath = ticketPath(tLeft + 14f, tTop + 14f, tRight + 14f, tBottom + 14f, notchY + 14f, notchR)
        canvas.drawPath(shadowPath, fill(POP_INK))
        val bodyPath = ticketPath(tLeft, tTop, tRight, tBottom, notchY, notchR)
        canvas.drawPath(bodyPath, fill(CREAM))

        // Clip interior content to ticket body
        canvas.save()
        canvas.clipPath(bodyPath)

        // Header black bar
        val hdrBottom = tTop + AnnualPosterLayout.PASS_HEADER_BAR
        canvas.drawRect(tLeft, tTop, tRight, hdrBottom, fill(POP_INK))
        canvas.drawText(
            "LX PURE · ${report.year} SOUND PASS",
            innerL,
            tTop + 44f,
            text(YELLOW, 25f, ctx.fonts.monoBold, spacing = 0.08f)
        )
        canvas.drawText(
            formatAnnualTicketSerial(report),
            innerR,
            tTop + 44f,
            text(WHITE, 25f, ctx.fonts.monoBold, Paint.Align.RIGHT, 0.06f)
        )

        // Giant 2026 + ADMIT ONE stamp
        var y = hdrBottom + 34f
        val yearStr = "${report.year}"
        val yp = text(POP_INK, 200f, ctx.fonts.display, spacing = -0.03f)
        fitTextSize(yearStr, yp, innerW - 220f, 128f)
        canvas.drawText(yearStr, innerL - 6f, y + yp.textSize * 0.78f, yp)

        canvas.save()
        val stampRect = RectF(innerR - 208f, y + 22f, innerR, y + 84f)
        canvas.rotate(6f, stampRect.centerX(), stampRect.centerY())
        canvas.drawRect(stampRect, fill(ORANGE))
        canvas.drawRect(stampRect, stroke(POP_INK, 4f))
        canvas.drawText("ADMIT ONE", stampRect.centerX(), stampRect.centerY() + 10f, text(WHITE, 25f, ctx.fonts.monoBold, Paint.Align.CENTER, 0.08f))
        canvas.restore()

        y += 190f

        // Annual Persona block
        canvas.drawText("SOUND ARCHETYPE // 年度听觉人格", innerL, y + 22f, text(ORANGE, 22f, ctx.fonts.monoBold, spacing = 0.06f))
        y += 30f
        val titleP = text(POP_INK, 64f, ctx.fonts.display, spacing = -0.02f)
        fitTextSize(report.persona.title, titleP, innerW, 44f)
        canvas.drawText(report.persona.title, innerL, y + 60f, titleP)
        y += 74f

        val subLayout = layout(report.persona.subtitle, text(0xFF3A3000.toInt(), 28f, ctx.fonts.body), innerW, 2, 1.35f)
        drawLayout(canvas, subLayout, innerL, y)
        y += 76f + 12f

        // Persona black tag blocks
        if (tagRows > 0) {
            y += 18f
            var tx = innerL
            var row = 0
            val rowH = AnnualPosterLayout.PASS_TAG_ROW
            for (tag in report.persona.tags) {
                val hashP = text(YELLOW, 25f, ctx.fonts.monoBold)
                val tagP = text(WHITE, 26f, ctx.fonts.bodyBold)
                val tw = 18f + hashP.measureText("#") + 6f + tagP.measureText(tag) + 20f
                if (tx + tw > innerR && tx > innerL) {
                    row++
                    tx = innerL
                }
                if (row >= tagRows) break
                val ry = y + row * (rowH + AnnualPosterLayout.PASS_TAG_GAP)
                canvas.drawRoundRect(RectF(tx, ry, tx + tw, ry + rowH), 8f, 8f, fill(POP_INK))
                canvas.drawText("#", tx + 16f, ry + rowH / 2f + 9f, hashP)
                canvas.drawText(tag, tx + 16f + hashP.measureText("#") + 6f, ry + rowH / 2f + 9f, tagP)
                tx += tw + 14f
            }
        }

        // Dashed tear line across notchY
        val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = a(POP_INK, 0.50f)
            style = Paint.Style.STROKE
            strokeWidth = 4f
            pathEffect = DashPathEffect(floatArrayOf(18f, 12f), 0f)
        }
        canvas.drawLine(tLeft + notchR + 18f, notchY, tRight - notchR - 18f, notchY, dashPaint)

        // Lower Stub: Top-1 Cover + Total Duration Hero
        var ly = notchY + AnnualPosterLayout.PASS_NOTCH_STRIP / 2f + 20f
        val lead = report.topTracks.firstOrNull()?.track
        val colX: Float
        if (lead != null) {
            val cs = 220f
            val cover = RectF(innerL, ly + 18f, innerL + cs, ly + 18f + cs)
            drawPopCover(ctx, cover, lead.coverUrl, 10f)
            // NO.1 sticker
            val bx = cover.right - 12f
            val by = cover.top + 8f
            val br = 42f
            canvas.drawCircle(bx, by, br, fill(ORANGE))
            canvas.drawCircle(bx, by, br, stroke(POP_INK, 4.5f))
            canvas.save()
            canvas.rotate(-10f, bx, by)
            canvas.drawText("NO.1", bx, by + 11f, text(WHITE, 29f, ctx.fonts.display, Paint.Align.CENTER))
            canvas.restore()
            colX = cover.right + 56f
        } else {
            colX = innerL
        }
        val colW = innerR - colX

        val (heroNum, heroUnit) = formatHeroDurationNumberAndUnit(report.totalListenedMs)
        canvas.drawText("TOTAL LISTENING · 年度时长", colX, ly + 32f, text(SUB_WARM, 22f, ctx.fonts.monoBold, spacing = 0.06f))
        val unitP = text(YELLOW, 34f, ctx.fonts.display)
        val unitBoxW = unitP.measureText(heroUnit) + 28f
        val numP = text(POP_INK, 146f, ctx.fonts.display, spacing = -0.03f)
        fitTextSize(heroNum, numP, colW - unitBoxW - 18f, 72f)
        val numBase = ly + 46f + numP.textSize * 0.80f
        canvas.drawText(heroNum, colX, numBase, numP)
        val unitX = colX + numP.measureText(heroNum) + 14f
        val unitRect = RectF(unitX, numBase - 54f, unitX + unitBoxW, numBase - 4f)
        canvas.drawRoundRect(unitRect, 8f, 8f, fill(POP_INK))
        canvas.drawText(heroUnit, unitRect.left + 14f, unitRect.bottom - 12f, unitP)

        val metaLayout = layout(annualPoeticTimeMetaphor(report.totalListenedMs), text(0xFF3A3000.toInt(), 26f, ctx.fonts.body), colW, 2, 1.38f)
        drawLayout(canvas, metaLayout, colX, numBase + 20f)

        ly += AnnualPosterLayout.PASS_LOWER_COVER_ROW
        if (lead != null) {
            ly += 20f
            val strip = RectF(innerL, ly, innerR, ly + AnnualPosterLayout.PASS_LEAD_CAPTION)
            canvas.drawRect(strip, fill(a(YELLOW, 0.45f)))
            canvas.drawRect(strip, stroke(POP_INK, 3.5f))
            val capP = text(POP_INK, 25f, ctx.fonts.bodyBold)
            canvas.drawText(
                ellipsize("♪  年度主打：${lead.title} — ${lead.artist}", capP, strip.width() - 32f),
                strip.left + 16f,
                strip.centerY() + 9f,
                capP
            )
            ly += AnnualPosterLayout.PASS_LEAD_CAPTION
        }

        // Barcode Strip
        ly += 24f
        drawPosterBarcode(ctx, innerL, innerR, ly, 54f, report.year * 31 + report.totalPlayCount + report.uniqueTrackCount * 7)
        canvas.drawText(
            "LX-PURE-${report.year} · VERIFIED AUDIO PASS",
            (innerL + innerR) / 2f,
            ly + 80f,
            text(SUB_WARM, 20f, ctx.fonts.monoBold, Paint.Align.CENTER, 0.14f)
        )
        ly += AnnualPosterLayout.PASS_BARCODE + 24f

        // 4-Col Stat Ledger
        drawStatRow(
            ctx = ctx,
            left = innerL,
            right = innerR,
            top = ly,
            ink = POP_INK,
            sub = SUB_WARM,
            accent = ORANGE,
            items = listOf(
                formatAnnualCount(report.totalPlayCount) to "累计播放",
                formatAnnualCount(report.uniqueTrackCount) to "年度曲目",
                formatAnnualCount(report.uniqueArtistCount) to "相遇歌手",
                formatAnnualCount(report.activeDays) to "活跃天数"
            ),
            highlightIndex = -1
        )

        canvas.restore()

        // Crisp 6px outer border along exact ticket path (including semicircular notches!)
        canvas.drawPath(bodyPath, stroke(POP_INK, 6f))
    }

    private fun drawPosterBarcode(ctx: Ctx, left: Float, right: Float, top: Float, height: Float, seed: Int) {
        var x = left
        var state = (seed xor 0x5F3759DF).let { if (it == 0) 1337 else it }
        val unit = 5.2f
        val paint = fill(POP_INK)
        while (x < right - unit) {
            state = state * 1664525 + 1013904223
            val bars = ((state ushr 24) and 0x3) + 1
            val barW = (bars * unit * 0.65f).coerceAtMost(right - x)
            ctx.canvas.drawRect(x, top, x + barW, top + height, paint)
            state = state * 1664525 + 1013904223
            val gap = (((state ushr 24) and 0x2) + 1) * unit * 0.72f
            x += barW + gap
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // BAND 01 — MEMORY TIMECODES (#FF5FA2 HOT PINK)
    // ─────────────────────────────────────────────────────────────────────────

    private data class PosterMomentItem(
        val badgeLabel: String,
        val badgeBg: Int,
        val badgeFg: Int,
        val timecode: String,
        val headline: String,
        val subline: String,
        val story: String,
        val track: Track
    )

    private fun collectPosterMoments(report: ListeningReport): List<PosterMomentItem> {
        val out = ArrayList<PosterMomentItem>(4)
        report.firstTrackOfYear?.let { m ->
            out.add(
                PosterMomentItem(
                    badgeLabel = "年度第一曲",
                    badgeBg = YELLOW,
                    badgeFg = POP_INK,
                    timecode = "${formatMonthDay(m.dayKey)} ${formatTimeHm(m.hourOfDay, m.minuteOfHour)}",
                    headline = m.track.title,
                    subline = m.track.artist,
                    story = "${report.year} 年的第一声落针",
                    track = m.track
                )
            )
        }
        report.busiestDay?.let { m ->
            val weekday = formatWeekdayCn(m.dayKey)
            val dateBadge = listOf(formatMonthDay(m.dayKey), weekday).filter { it.isNotBlank() }.joinToString(" ")
            out.add(
                PosterMomentItem(
                    badgeLabel = "最疯狂的一天",
                    badgeBg = GREEN,
                    badgeFg = POP_INK,
                    timecode = dateBadge,
                    headline = formatBusiestDayHeadline(m.metricValue, m.secondaryCount),
                    subline = "主打《${m.track.title}》",
                    story = "耳机不曾摘下的一天",
                    track = m.track
                )
            )
        }
        report.latestNightMoment?.let { m ->
            out.add(
                PosterMomentItem(
                    badgeLabel = "最晚的深夜",
                    badgeBg = BLUE,
                    badgeFg = WHITE,
                    timecode = formatLateNightTimeBadge(m.hourOfDay, m.minuteOfHour),
                    headline = m.track.title,
                    subline = "${m.track.artist} · ${formatMonthDay(m.dayKey)}",
                    story = "夜深人静，依然有歌相伴",
                    track = m.track
                )
            )
        }
        report.singleDayObsession?.let { m ->
            val minsHint = if (m.secondaryCount > 0) " · ${m.secondaryCount}分钟" else ""
            out.add(
                PosterMomentItem(
                    badgeLabel = "单日魔怔循环",
                    badgeBg = ORANGE,
                    badgeFg = WHITE,
                    timecode = "${formatMonthDay(m.dayKey)} · ×${m.metricValue}",
                    headline = m.track.title,
                    subline = m.track.artist,
                    story = "单日循环 ${m.metricValue} 遍$minsHint",
                    track = m.track
                )
            )
        }
        return out
    }

    private fun drawMoments(ctx: Ctx, p: AnnualBandPalette, top: Float) {
        val canvas = ctx.canvas
        val items = collectPosterMoments(ctx.report)
        if (items.isEmpty()) return

        // Top-right pop ring motif
        val cx = AnnualPosterLayout.WIDTH - 16f
        val cy = top + 16f
        canvas.drawCircle(cx, cy, 128f, fill(p.accent2))
        canvas.drawCircle(cx, cy, 128f, stroke(POP_INK, 6f))
        canvas.drawCircle(cx, cy, 70f, stroke(POP_INK, 4.5f))

        drawKicker(ctx, AnnualBand.MOMENTS, p, top)
        val y0 = contentTop(top) + 16f
        canvas.drawText("把一整年，定格成这几个瞬间", ctx.m, y0 + 50f, text(p.ink, 52f, ctx.fonts.display, spacing = -0.02f))

        val gridTop = y0 + AnnualPosterLayout.MOMENTS_HEADLINE + 22f
        val gap = AnnualPosterLayout.MOMENT_GRID_GAP
        val cardH = AnnualPosterLayout.MOMENT_CARD_H
        val halfW = (ctx.cw - gap) / 2f

        items.forEachIndexed { idx, item ->
            val isFullRow = items.size == 1 || (items.size == 3 && idx == 2)
            val row = idx / 2
            val col = idx % 2
            val left = if (isFullRow) ctx.m else ctx.m + col * (halfW + gap)
            val width = if (isFullRow) ctx.cw else halfW
            val t = gridTop + row * (cardH + gap)
            val rect = RectF(left, t, left + width - 10f, t + cardH - 10f)
            drawPosterMomentCard(ctx, rect, item)
        }
    }

    private fun drawPosterMomentCard(ctx: Ctx, rect: RectF, item: PosterMomentItem) {
        val canvas = ctx.canvas
        canvas.drawRect(rect.left + 10f, rect.top + 10f, rect.right + 10f, rect.bottom + 10f, fill(POP_INK))
        canvas.drawRect(rect, fill(WHITE))
        canvas.drawRect(rect, stroke(POP_INK, 5f))

        val pad = 22f
        val topRowY = rect.top + pad
        // Left category badge
        val badgeP = text(item.badgeFg, 22f, ctx.fonts.display)
        val badgeW = badgeP.measureText(item.badgeLabel) + 24f
        val badgeRect = RectF(rect.left + pad, topRowY, rect.left + pad + badgeW, topRowY + 40f)
        canvas.drawRect(badgeRect, fill(item.badgeBg))
        canvas.drawRect(badgeRect, stroke(POP_INK, 3f))
        canvas.drawText(item.badgeLabel, badgeRect.left + 12f, badgeRect.centerY() + 8f, badgeP)

        // Right timecode pill
        val tcP = text(YELLOW, 21f, ctx.fonts.monoBold)
        val tcMaxW = (rect.right - pad - badgeRect.right - 14f).coerceAtLeast(100f)
        val tcText = ellipsize(item.timecode, tcP, tcMaxW - 20f)
        val tcW = tcP.measureText(tcText) + 22f
        val tcRect = RectF(rect.right - pad - tcW, topRowY, rect.right - pad, topRowY + 40f)
        canvas.drawRoundRect(tcRect, 6f, 6f, fill(POP_INK))
        canvas.drawText(tcText, tcRect.left + 11f, tcRect.centerY() + 7f, tcP)

        // Cover + story text
        val coverSize = 128f
        val coverTop = badgeRect.bottom + 24f
        val coverRect = RectF(rect.left + pad, coverTop, rect.left + pad + coverSize, coverTop + coverSize)
        drawCover(ctx, coverRect, item.track.coverUrl, 0f, 0xFF1F1F1F.toInt(), WHITE)
        canvas.drawRect(coverRect, stroke(POP_INK, 4f))

        val tx = coverRect.right + 20f
        val tw = (rect.right - pad - tx).coerceAtLeast(80f)
        val headP = text(POP_INK, 33f, ctx.fonts.display)
        fitTextSize(item.headline, headP, tw, 24f)
        canvas.drawText(ellipsize(item.headline, headP, tw), tx, coverTop + 36f, headP)

        val subP = text(SUB_DARK, 23f, ctx.fonts.bodyBold)
        canvas.drawText(ellipsize(item.subline, subP, tw), tx, coverTop + 76f, subP)

        val storyP = text(0xFF6B6B6B.toInt(), 21f, ctx.fonts.body)
        canvas.drawText(ellipsize(item.story, storyP, tw), tx, coverTop + 114f, storyP)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // BAND 02 — 365-DAY CALENDAR HEATMAP (#111111 BLACK)
    // ─────────────────────────────────────────────────────────────────────────

    private fun drawCalendar(ctx: Ctx, p: AnnualBandPalette, top: Float) {
        val canvas = ctx.canvas
        val report = ctx.report
        drawKicker(ctx, AnnualBand.CALENDAR, p, top)
        val y0 = contentTop(top)

        val numStr = formatAnnualCount(report.activeDays)
        val np = text(p.accent, 114f, ctx.fonts.display, spacing = -0.02f)
        val baseline = y0 + 96f
        canvas.drawText(numStr, ctx.m, baseline, np)
        var x = ctx.m + np.measureText(numStr) + 12f
        val dp = text(p.ink, 48f, ctx.fonts.display)
        canvas.drawText("天", x, baseline - 6f, dp)
        x += dp.measureText("天") + 16f
        canvas.drawText("/ ${annualYearLength(report.year)}", x, baseline - 10f, text(p.muted, 32f, ctx.fonts.mono))

        val rate = (annualActiveRate(report.activeDays, report.year) * 100f).toInt()
        canvas.drawText("最长连听 ${formatAnnualCount(report.longestStreakDays)} 天", ctx.right, y0 + 44f, text(p.ink, 29f, ctx.fonts.bodyBold, Paint.Align.RIGHT))
        canvas.drawText("活跃率 $rate%", ctx.right, y0 + 90f, text(p.accent, 29f, ctx.fonts.bodyBold, Paint.Align.RIGHT))

        val months = buildAnnualCalendar(report.year, report.activeDayKeys, LocalDate.now())
        val gridTop = y0 + AnnualPosterLayout.CAL_HEADLINE + 24f
        val cols = AnnualPosterLayout.CAL_COLS
        val colW = (ctx.cw - AnnualPosterLayout.CAL_COL_GAP * (cols - 1)) / cols
        val cell = AnnualPosterLayout.calCellSize()
        val block = AnnualPosterLayout.calMonthBlock()
        val labelPaint = text(p.ink, 25f, ctx.fonts.display)
        months.forEachIndexed { i, m ->
            val col = i % cols
            val row = i / cols
            val left = ctx.m + col * (colW + AnnualPosterLayout.CAL_COL_GAP)
            val mTop = gridTop + row * (block + AnnualPosterLayout.CAL_ROW_GAP)
            canvas.drawText("${m.month}月", left, mTop + 24f, labelPaint)
            canvas.drawText(
                "${m.activeCount}",
                left + colW,
                mTop + 24f,
                text(if (m.activeCount > 0) p.accent else p.muted, 20f, ctx.fonts.monoBold, Paint.Align.RIGHT)
            )
            val dotsTop = mTop + AnnualPosterLayout.CAL_LABEL
            val r = (cell * 0.34f).coerceAtLeast(1f)
            m.days.forEachIndexed { d, state ->
                val pos = m.leadingBlanks + d
                val cx = left + (pos % 7) * cell + cell / 2f
                val cy = dotsTop + (pos / 7) * cell + cell / 2f
                drawCalendarDot(ctx, p, state, cx, cy, r)
            }
        }

        val legendY = gridTop + block * 2f + AnnualPosterLayout.CAL_ROW_GAP + 22f + 22f
        var lx = ctx.m
        val lp = text(p.sub, 22f, ctx.fonts.mono)
        listOf(AnnualDayState.ACTIVE to "听过", AnnualDayState.INACTIVE to "未听", AnnualDayState.FUTURE to "未到").forEach { (s, label) ->
            drawCalendarDot(ctx, p, s, lx + 9f, legendY - 8f, 9f)
            canvas.drawText(label, lx + 26f, legendY, lp)
            lx += 26f + lp.measureText(label) + 34f
        }
        if (report.activeDayKeys.isEmpty() && report.activeDays > 0) {
            canvas.drawText("历史估算 · 后续聆听逐日点亮", ctx.right, legendY, text(p.sub, 22f, ctx.fonts.mono, Paint.Align.RIGHT))
        }
    }

    private fun drawCalendarDot(ctx: Ctx, p: AnnualBandPalette, state: AnnualDayState, cx: Float, cy: Float, r: Float) {
        val safeR = r.coerceAtLeast(1f)
        when (state) {
            AnnualDayState.ACTIVE -> ctx.canvas.drawCircle(cx, cy, safeR, fill(p.accent))
            AnnualDayState.INACTIVE -> ctx.canvas.drawCircle(cx, cy, (safeR - 1f).coerceAtLeast(1f), stroke(a(p.ink, ctx.skin.calendarInactiveAlpha), 2f))
            AnnualDayState.FUTURE -> ctx.canvas.drawCircle(cx, cy, (safeR - 1f).coerceAtLeast(1f), stroke(a(p.ink, ctx.skin.calendarFutureAlpha), 2f))
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // BAND 03 — FOUR SEASONS SOUNDTRACK + 12 MONTHS + PLATFORMS (#2340FF BLUE)
    // ─────────────────────────────────────────────────────────────────────────

    private data class PosterSeasonMeta(
        val quarterIndex: Int,
        val cn: String,
        val en: String,
        val accentBg: Int,
        val accentFg: Int
    )

    private val POSTER_SEASONS = listOf(
        PosterSeasonMeta(0, "春", "SPRING", GREEN, POP_INK),
        PosterSeasonMeta(1, "夏", "SUMMER", YELLOW, POP_INK),
        PosterSeasonMeta(2, "秋", "AUTUMN", ORANGE, WHITE),
        PosterSeasonMeta(3, "冬", "WINTER", PINK, POP_INK)
    )

    private fun drawSeasons(ctx: Ctx, p: AnnualBandPalette, top: Float) {
        val canvas = ctx.canvas
        val report = ctx.report
        drawKicker(ctx, AnnualBand.SEASONS, p, top)
        var y = contentTop(top)

        // Part A — Four Seasons Soundtrack 2×2 Vinyl Sleeve Cards (or compact strip if empty)
        if (report.seasonalTracks.isNotEmpty()) {
            y += 14f
            canvas.drawText("春夏秋冬 · 你的四季原声带", ctx.m, y + 44f, text(p.ink, 46f, ctx.fonts.display, spacing = -0.02f))
            y += AnnualPosterLayout.SEASONS_HEADLINE + 20f

            val byQ = report.seasonalTracks.associateBy { it.quarterIndex }
            val gap = AnnualPosterLayout.SEASON_GRID_GAP
            val cardW = (ctx.cw - gap) / 2f
            val cardH = AnnualPosterLayout.SEASON_CARD_H
            POSTER_SEASONS.forEachIndexed { idx, meta ->
                val col = idx % 2
                val row = idx / 2
                val left = ctx.m + col * (cardW + gap)
                val t = y + row * (cardH + gap)
                val rect = RectF(left, t, left + cardW - 8f, t + cardH - 8f)
                drawPosterSeasonCard(
                    ctx = ctx,
                    rect = rect,
                    meta = meta,
                    stat = byQ[meta.quarterIndex],
                    quarterMinutes = report.quarterlyMinutes.getOrElse(meta.quarterIndex) { 0 }
                )
            }
            y += cardH * 2f + gap + 36f
        } else {
            y += 18f
            val quarters = List(4) { report.quarterlyMinutes.getOrElse(it) { 0 } }
            val maxQ = quarters.maxOrNull() ?: 0
            val sGap = 20f
            val sW = (ctx.cw - sGap * 3f) / 4f
            POSTER_SEASONS.forEachIndexed { i, meta ->
                val mins = quarters[i]
                val lead = mins > 0 && mins == maxQ
                val rect = RectF(ctx.m + i * (sW + sGap), y, ctx.m + i * (sW + sGap) + sW, y + AnnualPosterLayout.SEASONS_COMPACT_STRIP)
                if (lead) canvas.drawRoundRect(rect, 10f, 10f, fill(p.accent2))
                canvas.drawRoundRect(rect, 10f, 10f, stroke(if (lead) POP_INK else p.ink, 4f))
                canvas.drawText(meta.cn, rect.left + 22f, rect.centerY() + 10f, text(if (lead) POP_INK else p.sub, 26f, ctx.fonts.bodyBold))
                canvas.drawText(formatQuarterMinutesLabel(mins), rect.right - 20f, rect.centerY() + 13f, text(if (lead) POP_INK else p.ink, 36f, ctx.fonts.display, Paint.Align.RIGHT))
            }
            y += AnnualPosterLayout.SEASONS_COMPACT_STRIP + 32f
        }

        // Part B — Peak Month Headline + 12-Month Soundscape Bars (NO 24H!)
        val months = List(12) { report.monthlyMinutes.getOrElse(it) { 0 } }
        val maxMonth = (months.maxOrNull() ?: 0).coerceAtLeast(1).toFloat()
        val peak = report.peakMonth?.takeIf { it in 1..12 && months[it - 1] > 0 }
        if (peak != null) {
            val np = text(p.accent2, 98f, ctx.fonts.display, spacing = -0.02f)
            val baseline = y + 84f
            canvas.drawText("$peak", ctx.m, baseline, np)
            var x = ctx.m + np.measureText("$peak") + 6f
            val up = text(p.accent2, 42f, ctx.fonts.display)
            canvas.drawText("月", x, baseline - 6f, up)
            x += up.measureText("月") + 28f
            canvas.drawText("年度高光月份", x, y + 40f, text(p.ink, 31f, ctx.fonts.bodyBold))
            canvas.drawText(
                "累计聆听 ${formatMonthlyDurationCn(months[peak - 1] * 60_000L)}",
                x, y + 80f, text(p.sub, 27f, ctx.fonts.body)
            )
        } else {
            canvas.drawText("十二月声景轨迹 · 等待你的年度高光月份", ctx.m, y + 58f, text(p.sub, 30f, ctx.fonts.body))
        }

        val barsTop = y + AnnualPosterLayout.MONTHS_HEADLINE + 18f
        val baseY = barsTop + AnnualPosterLayout.MONTHS_BARS
        val gap = 14f
        val colW = (ctx.cw - gap * 11f) / 12f
        val barW = colW * 0.72f
        for (i in 0 until 12) {
            val mins = months[i]
            val isPeak = peak == i + 1
            val cx = ctx.m + i * (colW + gap) + colW / 2f
            val bh = if (mins > 0) ((mins / maxMonth) * 168f).coerceIn(12f, 168f) else 8f
            val rect = RectF(cx - barW / 2f, baseY - bh, cx + barW / 2f, baseY)
            val color = when {
                isPeak -> p.accent
                mins > 0 -> p.accent2
                else -> a(p.ink, 0.18f)
            }
            canvas.drawRect(rect, fill(color))
            if (mins > 0) canvas.drawRect(rect, stroke(POP_INK, 4f))
            if (isPeak) {
                val lp = text(p.accent2, 24f, ctx.fonts.monoBold, Paint.Align.CENTER)
                val label = formatQuarterMinutesLabel(mins)
                val half = lp.measureText(label) / 2f
                canvas.drawText(label, cx.coerceIn(ctx.m + half, ctx.right - half), baseY - bh - 12f, lp)
            }
        }
        canvas.drawRect(ctx.m, baseY, ctx.right, baseY + 5f, fill(p.ink))
        for (i in 0 until 12) {
            val isPeak = peak == i + 1
            val cx = ctx.m + i * (colW + gap) + colW / 2f
            canvas.drawText(
                "${i + 1}",
                cx,
                baseY + 34f,
                text(if (isPeak) p.accent2 else p.sub, 23f, if (isPeak) ctx.fonts.monoBold else ctx.fonts.mono, Paint.Align.CENTER)
            )
        }

        // Part C — Platform Share Bar & Legend
        if (report.platformShares.isNotEmpty()) {
            val pTop = baseY + AnnualPosterLayout.MONTHS_AXIS + 26f
            canvas.drawText("跨平台声景版图", ctx.m, pTop + 26f, text(p.ink, 29f, ctx.fonts.bodyBold))
            val colors = listOf(p.accent, p.accent2, GREEN, a(p.ink, 0.78f), p.sub)
            val shares = report.platformShares.take(5)
            val lp = text(p.sub, 23f, ctx.fonts.bodyBold)
            var lx = ctx.right
            shares.asReversed().forEachIndexed { revIdx, share ->
                val idx = shares.size - 1 - revIdx
                val label = "${share.label} ${(share.ratio * 100f).toInt()}%"
                val tw = lp.measureText(label)
                lx -= tw
                if (lx < ctx.m + 210f) return@forEachIndexed
                canvas.drawText(label, lx, pTop + 26f, lp)
                lx -= 22f
                canvas.drawRect(lx, pTop + 11f, lx + 14f, pTop + 25f, fill(colors[idx % colors.size]))
                canvas.drawRect(lx, pTop + 11f, lx + 14f, pTop + 25f, stroke(POP_INK, 2f))
                lx -= 24f
            }
            val barTop = pTop + 46f
            val total = shares.sumOf { it.ratio.coerceAtLeast(0.04f).toDouble() }.toFloat().coerceAtLeast(0.0001f)
            var bx = ctx.m
            val barRect = RectF(ctx.m, barTop, ctx.right, barTop + 20f)
            canvas.drawRect(barRect, fill(a(p.ink, 0.10f)))
            shares.forEachIndexed { idx, share ->
                val segW = ctx.cw * (share.ratio.coerceAtLeast(0.04f) / total)
                canvas.drawRect(bx, barTop, (bx + segW).coerceAtMost(ctx.right), barTop + 20f, fill(colors[idx % colors.size]))
                bx += segW
            }
            canvas.drawRect(barRect, stroke(POP_INK, 4f))
        }
    }

    private fun drawPosterSeasonCard(
        ctx: Ctx,
        rect: RectF,
        meta: PosterSeasonMeta,
        stat: SeasonalTrackStat?,
        quarterMinutes: Int
    ) {
        val canvas = ctx.canvas
        if (stat != null) {
            canvas.drawRect(rect.left + 8f, rect.top + 8f, rect.right + 8f, rect.bottom + 8f, fill(POP_INK))
            canvas.drawRect(rect, fill(CREAM))
            canvas.drawRect(rect, stroke(POP_INK, 4.5f))

            val pad = 18f
            val coverSize = rect.height() - pad * 2f
            val coverRect = RectF(rect.left + pad, rect.top + pad, rect.left + pad + coverSize, rect.top + pad + coverSize)
            drawCover(ctx, coverRect, stat.track.coverUrl, 0f, 0xFF1F1F1F.toInt(), WHITE)
            canvas.drawRect(coverRect, stroke(POP_INK, 3.5f))

            val tx = coverRect.right + 18f
            val tw = (rect.right - pad - tx).coerceAtLeast(80f)
            val mins = stat.seasonTotalMinutes.takeIf { it > 0 } ?: quarterMinutes
            val badgeText = "${meta.cn} ${meta.en} · ${formatQuarterMinutesLabel(mins)}"
            val badgeP = text(meta.accentFg, 20f, ctx.fonts.monoBold)
            val badgeW = (badgeP.measureText(badgeText) + 20f).coerceAtMost(tw)
            val badgeRect = RectF(tx, rect.top + pad, tx + badgeW, rect.top + pad + 36f)
            canvas.drawRect(badgeRect, fill(meta.accentBg))
            canvas.drawRect(badgeRect, stroke(POP_INK, 2.5f))
            canvas.drawText(ellipsize(badgeText, badgeP, badgeW - 16f), badgeRect.left + 10f, badgeRect.centerY() + 7f, badgeP)

            val titleLayout = layout(stat.track.title, text(POP_INK, 29f, ctx.fonts.display), tw, 2, 1.15f)
            drawLayout(canvas, titleLayout, tx, badgeRect.bottom + 14f)

            val subP = text(SUB_WARM, 21f, ctx.fonts.bodyBold)
            canvas.drawText(
                ellipsize("${stat.track.artist} · ${formatAnnualCount(stat.playCount)}次", subP, tw),
                tx,
                rect.bottom - pad - 4f,
                subP
            )
        } else {
            canvas.drawRect(rect, fill(a(WHITE, 0.08f)))
            val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = a(WHITE, 0.45f)
                style = Paint.Style.STROKE
                strokeWidth = 3.5f
                pathEffect = DashPathEffect(floatArrayOf(16f, 12f), 0f)
            }
            canvas.drawRect(rect, dash)
            val badgeP = text(meta.accentFg, 21f, ctx.fonts.monoBold)
            val badgeText = "${meta.cn} ${meta.en}"
            val badgeW = badgeP.measureText(badgeText) + 24f
            val badgeRect = RectF(rect.left + 22f, rect.top + 22f, rect.left + 22f + badgeW, rect.top + 60f)
            canvas.drawRect(badgeRect, fill(meta.accentBg))
            canvas.drawRect(badgeRect, stroke(POP_INK, 3f))
            canvas.drawText(badgeText, badgeRect.left + 12f, badgeRect.centerY() + 7f, badgeP)

            canvas.drawText("待点亮", rect.left + 22f, rect.bottom - 56f, text(WHITE, 34f, ctx.fonts.display))
            canvas.drawText("这一季暂未留下主打曲", rect.left + 22f, rect.bottom - 24f, text(0xFFDCE2FF.toInt(), 22f, ctx.fonts.body))
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // BAND 04 — SONG OF THE YEAR (#FF4B2B ORANGE-RED, NO PLAY DISC BUTTON!)
    // ─────────────────────────────────────────────────────────────────────────

    private fun drawSong(ctx: Ctx, p: AnnualBandPalette, top: Float) {
        val canvas = ctx.canvas
        val tracks = ctx.report.topTracks.take(5)
        val song = tracks.firstOrNull() ?: return
        drawKicker(ctx, AnnualBand.SONG, p, top)
        val rowTop = contentTop(top) + 14f
        val coverSize = 342f
        val cover = RectF(ctx.m, rowTop + 8f, ctx.m + coverSize, rowTop + 8f + coverSize)
        drawPopCover(ctx, cover, song.track.coverUrl, 14f)

        // NO.1 badge on cover corner
        val bx = cover.right - 14f
        val by = cover.top + 16f
        val br = 54f
        canvas.drawCircle(bx, by, br, fill(YELLOW))
        canvas.drawCircle(bx, by, br, stroke(POP_INK, 5f))
        canvas.save()
        canvas.rotate(-12f, bx, by)
        canvas.drawText("NO.1", bx, by + 6f, text(POP_INK, 34f, ctx.fonts.display, Paint.Align.CENTER))
        canvas.drawText("SONG", bx, by + 30f, text(POP_INK, 17f, ctx.fonts.monoBold, Paint.Align.CENTER, 0.1f))
        canvas.restore()

        val colX = cover.right + 72f
        val colW = ctx.right - colX
        canvas.drawText("NO.1 · 年度之歌", colX, rowTop + 40f, text(YELLOW, 24f, ctx.fonts.monoBold, spacing = 0.08f))
        val title = layout(song.track.title, text(WHITE, 58f, ctx.fonts.display), colW, 2, 1.12f)
        drawLayout(canvas, title, colX, rowTop + 62f)
        val afterTitle = rowTop + 62f + title.height.toFloat()
        val ap = text(p.sub, 31f, ctx.fonts.bodyBold)
        canvas.drawText(ellipsize(song.track.artist, ap, colW), colX, afterTitle + 42f, ap)
        val desc = layout(
            "这一年播放 ${formatAnnualCount(song.playCount)} 次 · 陪伴你 ${formatMonthlyDurationCn(song.listenedMs)}",
            text(YELLOW, 27f, ctx.fonts.bodyBold),
            colW, 2, 1.4f
        )
        drawLayout(canvas, desc, colX, afterTitle + 64f)

        val runners = tracks.drop(1)
        if (runners.isEmpty()) return
        val gTop = rowTop + AnnualPosterLayout.SONG_COVER_ROW + 28f
        runners.forEachIndexed { i, stat ->
            val rect = gridCell(ctx, gTop, i, AnnualPosterLayout.SONG_CELL)
            drawTrackCell(ctx, p, rect, i + 2, stat)
        }
    }

    private fun gridCell(ctx: Ctx, gTop: Float, i: Int, cellH: Float): RectF {
        val gap = AnnualPosterLayout.GRID_GAP
        val cellW = (ctx.cw - gap) / 2f
        val col = i % 2
        val row = i / 2
        val left = ctx.m + col * (cellW + gap)
        val t = gTop + row * (cellH + gap)
        return RectF(left, t, left + cellW, t + cellH)
    }

    private fun drawTrackCell(ctx: Ctx, p: AnnualBandPalette, rect: RectF, rank: Int, stat: RankedTrackStat) {
        val canvas = ctx.canvas
        canvas.drawRect(rect, fill(a(POP_INK, 0.14f)))
        canvas.drawRect(rect, stroke(POP_INK, 4f))
        val rankStr = String.format(Locale.US, "%02d", rank)
        val rp = text(WHITE, 32f, ctx.fonts.monoBold)
        canvas.drawText(rankStr, rect.left + 18f, rect.centerY() + 11f, rp)
        val cs = 78f
        val coverLeft = rect.left + 18f + rp.measureText(rankStr) + 14f
        val cover = RectF(coverLeft, rect.centerY() - cs / 2f, coverLeft + cs, rect.centerY() + cs / 2f)
        drawCover(ctx, cover, stat.track.coverUrl, 0f, a(POP_INK, 0.20f), WHITE)
        canvas.drawRect(cover, stroke(POP_INK, 3f))
        val tx = cover.right + 16f
        val tw = (rect.right - tx - 14f).coerceAtLeast(60f)
        val tp = text(WHITE, 29f, ctx.fonts.display)
        canvas.drawText(ellipsize(stat.track.title, tp, tw), tx, rect.top + 42f, tp)
        val sp = text(p.sub, 22f, ctx.fonts.body)
        canvas.drawText(ellipsize(stat.track.artist, sp, tw), tx, rect.top + 72f, sp)
        val mp = text(p.sub, 20f, ctx.fonts.mono)
        canvas.drawText(
            ellipsize("${formatAnnualCount(stat.playCount)} 次 · ${formatMonthlyCompactDurationEn(stat.listenedMs)}", mp, tw),
            tx, rect.top + 98f, mp
        )
    }

    // ─────────────────────────────────────────────────────────────────────────
    // BAND 05 — PRIVATE MUSIC FESTIVAL POSTER (#3DDC97 EMERALD GREEN)
    // ─────────────────────────────────────────────────────────────────────────

    private fun drawFestival(ctx: Ctx, p: AnnualBandPalette, top: Float, bandH: Float) {
        val canvas = ctx.canvas
        val report = ctx.report
        val lineup = annualFestivalArtists(report)
        val headliner = lineup.firstOrNull() ?: return
        val coHeadliners = lineup.drop(1).take(2)
        val specialGuests = lineup.drop(3).take(7)

        // Diagonal pop stripes behind poster card
        val stripe = 26f
        for (i in 0 until 7) {
            val x = AnnualPosterLayout.WIDTH - 340f + i * stripe * 2.2f
            canvas.drawLine(x, top + bandH, x + 260f, top + bandH - 260f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = a(POP_INK, 0.14f)
                strokeWidth = stripe * 0.55f
            })
        }

        drawKicker(ctx, AnnualBand.FESTIVAL, p, top)

        val coH = if (coHeadliners.isNotEmpty()) AnnualPosterLayout.FEST_CO_HEADLINERS else 0f
        val guestsH = if (specialGuests.isNotEmpty()) AnnualPosterLayout.FEST_SPECIAL_GUESTS else 0f
        val cardTop = contentTop(top) + 20f
        val cardH = 16f + AnnualPosterLayout.FEST_HEADER + AnnualPosterLayout.FEST_HEADLINER + coH + guestsH + AnnualPosterLayout.FEST_FOOTER + 16f
        val cardRect = RectF(ctx.m, cardTop, ctx.right - 14f, cardTop + cardH)

        // Outer shadow + warm cream stage paper + double editorial border
        canvas.drawRect(cardRect.left + 14f, cardRect.top + 14f, cardRect.right + 14f, cardRect.bottom + 14f, fill(POP_INK))
        canvas.drawRect(cardRect, fill(CREAM))
        canvas.drawRect(cardRect, stroke(POP_INK, 6f))

        val innerRect = RectF(cardRect.left + 16f, cardRect.top + 16f, cardRect.right - 16f, cardRect.bottom - 16f)
        canvas.drawRect(innerRect, stroke(POP_INK, 2.5f))

        val cx = innerRect.centerX()
        val innerW = innerRect.width() - 68f
        var y = innerRect.top

        // Header banner
        val hdrRect = RectF(innerRect.left, y, innerRect.right, y + AnnualPosterLayout.FEST_HEADER)
        canvas.drawRect(hdrRect, fill(POP_INK))
        canvas.drawText(
            "★  LX PURE SOUND FEST ${report.year}  ★",
            cx,
            hdrRect.centerY() + 10f,
            text(YELLOW, 27f, ctx.fonts.monoBold, Paint.Align.CENTER, 0.10f)
        )
        y = hdrRect.bottom

        // HEADLINER
        canvas.drawText("★ HEADLINER · 年度领衔压轴 ★", cx, y + 48f, text(ORANGE, 23f, ctx.fonts.monoBold, Paint.Align.CENTER, 0.08f))
        val avSize = 152f
        val avTop = y + 66f
        val av = RectF(cx - avSize / 2f, avTop, cx + avSize / 2f, avTop + avSize)
        canvas.drawOval(RectF(av.left + 8f, av.top + 8f, av.right + 8f, av.bottom + 8f), fill(POP_INK))
        canvas.drawOval(av, fill(YELLOW))
        drawCover(ctx, RectF(av.left + 6f, av.top + 6f, av.right - 6f, av.bottom - 6f), headliner.coverUrl, 0f, 0xFF1F1F1F.toInt(), WHITE, circle = true)
        canvas.drawOval(av, stroke(POP_INK, 5.5f))

        val headP = text(POP_INK, 82f, ctx.fonts.display, Paint.Align.CENTER, -0.02f)
        fitTextSize(headliner.name, headP, innerW, 46f)
        canvas.drawText(ellipsize(headliner.name, headP, innerW), cx, av.bottom + 76f, headP)

        val shareStr = "占全年 ${String.format(Locale.US, "%.1f%%", annualLeadArtistSharePct(report))} · 落针 ${formatAnnualCount(headliner.playCount)} 次"
        val shareP = text(WHITE, 23f, ctx.fonts.monoBold, Paint.Align.CENTER)
        val pillW = (shareP.measureText(shareStr) + 36f).coerceAtMost(innerW)
        val pillRect = RectF(cx - pillW / 2f, av.bottom + 94f, cx + pillW / 2f, av.bottom + 140f)
        canvas.drawRect(pillRect, fill(ORANGE))
        canvas.drawRect(pillRect, stroke(POP_INK, 3.5f))
        canvas.drawText(ellipsize(shareStr, shareP, pillW - 18f), cx, pillRect.centerY() + 8f, shareP)

        if (headliner.topTrackTitle.isNotBlank()) {
            val topP = text(0xFF4A4234.toInt(), 24f, ctx.fonts.bodyBold, Paint.Align.CENTER)
            canvas.drawText(ellipsize("压轴安可曲《${headliner.topTrackTitle}》", topP, innerW), cx, pillRect.bottom + 36f, topP)
        }
        y += AnnualPosterLayout.FEST_HEADLINER

        // CO-HEADLINERS
        if (coHeadliners.isNotEmpty()) {
            drawFestivalDivider(ctx, innerRect.left + 44f, innerRect.right - 44f, y + 6f)
            canvas.drawText("CO-HEADLINERS · 联合领衔", cx, y + 46f, text(BLUE, 22f, ctx.fonts.monoBold, Paint.Align.CENTER, 0.10f))
            val coLine = coHeadliners.joinToString("  •  ") { it.name }
            val coP = text(POP_INK, 48f, ctx.fonts.display, Paint.Align.CENTER, -0.01f)
            fitTextSize(coLine, coP, innerW, 30f)
            canvas.drawText(ellipsize(coLine, coP, innerW), cx, y + 102f, coP)
            val metaLine = coHeadliners.joinToString("  ·  ") {
                "${formatAnnualCount(it.playCount)} 次 (${formatMonthlyCompactDurationEn(it.listenedMs)})"
            }
            val mp = text(SUB_WARM, 21f, ctx.fonts.monoBold, Paint.Align.CENTER)
            canvas.drawText(ellipsize(metaLine, mp, innerW), cx, y + 136f, mp)
            y += AnnualPosterLayout.FEST_CO_HEADLINERS
        }

        // SPECIAL GUESTS — pack whole artist names per line so CJK names never split mid-name
        if (specialGuests.isNotEmpty()) {
            drawFestivalDivider(ctx, innerRect.left + 44f, innerRect.right - 44f, y + 6f)
            canvas.drawText("SPECIAL GUESTS · 特邀阵容", cx, y + 42f, text(SUB_WARM, 22f, ctx.fonts.monoBold, Paint.Align.CENTER, 0.10f))
            val gp = text(POP_INK, 30f, ctx.fonts.display, Paint.Align.CENTER)
            val sep = "  ·  "
            val packedLines = ArrayList<String>(3)
            var currentLine = ""
            for (artist in specialGuests) {
                val candidate = if (currentLine.isEmpty()) artist.name else "$currentLine$sep${artist.name}"
                if (currentLine.isNotEmpty() && gp.measureText(candidate) > innerW) {
                    packedLines.add(currentLine)
                    currentLine = artist.name
                } else {
                    currentLine = candidate
                }
            }
            if (currentLine.isNotEmpty()) packedLines.add(currentLine)
            val visibleLines = packedLines.take(3)
            val lineStep = 44f
            val totalTextH = visibleLines.size * lineStep
            val availH = (AnnualPosterLayout.FEST_SPECIAL_GUESTS - 56f).coerceAtLeast(totalTextH)
            var ly = y + 54f + (availH - totalTextH) / 2f + 28f
            visibleLines.forEach { lineText ->
                canvas.drawText(ellipsize(lineText, gp, innerW), cx, ly, gp)
                ly += lineStep
            }
            y += AnnualPosterLayout.FEST_SPECIAL_GUESTS
        }

        // Bottom spec strip
        val footRect = RectF(innerRect.left, innerRect.bottom - AnnualPosterLayout.FEST_FOOTER, innerRect.right, innerRect.bottom)
        canvas.drawRect(footRect, fill(POP_INK))
        canvas.drawText(
            formatFestivalFooterSpec(report),
            cx,
            footRect.centerY() + 9f,
            text(YELLOW, 23f, ctx.fonts.monoBold, Paint.Align.CENTER, 0.08f)
        )
    }

    private fun drawFestivalDivider(ctx: Ctx, left: Float, right: Float, cy: Float) {
        val cx = (left + right) / 2f
        val lineP = fill(a(POP_INK, 0.25f))
        ctx.canvas.drawRect(left, cy - 1.5f, cx - 22f, cy + 1.5f, lineP)
        ctx.canvas.drawRect(cx + 22f, cy - 1.5f, right, cy + 1.5f, lineP)
        ctx.canvas.drawText("✦", cx, cy + 8f, text(POP_INK, 22f, ctx.fonts.bodyBold, Paint.Align.CENTER))
    }

    // ─────────────────────────────────────────────────────────────────────────
    // BAND 06 — AUDIO AWARDS STICKER WALL + ARCHIVE (#FFF4E0 CREAM)
    // ─────────────────────────────────────────────────────────────────────────

    private fun drawAwards(ctx: Ctx, p: AnnualBandPalette, top: Float) {
        val canvas = ctx.canvas
        val report = ctx.report
        val awards = buildAnnualAwards(report)

        drawKicker(ctx, AnnualBand.AWARDS, p, top)
        var y = contentTop(top) + 14f
        canvas.drawText("属于你的 ${report.year} 年度趣味头衔", ctx.m, y + 48f, text(p.ink, 48f, ctx.fonts.display, spacing = -0.02f))
        y += AnnualPosterLayout.AWARDS_HEADLINE + 24f

        val gap = AnnualPosterLayout.AWARD_GRID_GAP
        val cardW = (ctx.cw - gap) / 2f
        val cardH = AnnualPosterLayout.AWARD_STICKER_H
        val tilts = floatArrayOf(-1.8f, 1.6f, 1.3f, -1.5f)
        awards.forEachIndexed { idx, badge ->
            val col = idx % 2
            val row = idx / 2
            val left = ctx.m + col * (cardW + gap)
            val t = y + row * (cardH + gap)
            val rect = RectF(left + 4f, t + 4f, left + cardW - 12f, t + cardH - 12f)
            drawPosterAwardSticker(ctx, rect, badge, tilts[idx % tilts.size])
        }

        val rows = AnnualPosterLayout.gridRows(awards.size)
        y += AnnualPosterLayout.gridHeight(rows, cardH, gap) + 34f

        canvas.drawText("曲库私藏 · ARCHIVE LEDGER", ctx.m, y + 24f, text(p.sub, 23f, ctx.fonts.monoBold, spacing = 0.10f))
        y += AnnualPosterLayout.ARCHIVE_LABEL
        drawStatRow(
            ctx = ctx,
            left = ctx.m,
            right = ctx.right,
            top = y,
            ink = p.ink,
            sub = p.sub,
            accent = p.accent,
            items = listOf(
                formatAnnualCount(report.favoritesCount) to "红心收藏",
                formatAnnualCount(report.playlistsCount) to "我的歌单",
                formatAnnualCount(report.totalPlaylistTracksCount) to "歌单曲目",
                formatAnnualCount(report.downloadsCount) to "离线典藏"
            ),
            highlightIndex = 0
        )
    }

    private fun drawPosterAwardSticker(ctx: Ctx, rect: RectF, badge: AnnualAwardBadge, tiltDeg: Float) {
        val canvas = ctx.canvas
        val (bg, ink, sub, tagBg, tagFg) = when (badge.accentSlot % 4) {
            0 -> arrayOf(YELLOW, POP_INK, 0xFF3A3000.toInt(), POP_INK, YELLOW)
            1 -> arrayOf(PINK, POP_INK, 0xFF3B0A20.toInt(), POP_INK, YELLOW)
            2 -> arrayOf(GREEN, POP_INK, 0xFF123C2B.toInt(), POP_INK, GREEN)
            else -> arrayOf(BLUE, WHITE, 0xFFDCE2FF.toInt(), YELLOW, POP_INK)
        }
        canvas.save()
        canvas.rotate(tiltDeg, rect.centerX(), rect.centerY())
        canvas.drawRect(rect.left + 9f, rect.top + 9f, rect.right + 9f, rect.bottom + 9f, fill(POP_INK))
        canvas.drawRect(rect, fill(bg))
        canvas.drawRect(rect, stroke(POP_INK, 5f))

        val pad = 22f
        val tagP = text(tagFg, 20f, ctx.fonts.monoBold, spacing = 0.06f)
        val tagW = tagP.measureText(badge.tag) + 22f
        val tagRect = RectF(rect.left + pad, rect.top + pad, rect.left + pad + tagW, rect.top + pad + 34f)
        canvas.drawRoundRect(tagRect, 6f, 6f, fill(tagBg))
        canvas.drawText(badge.tag, tagRect.left + 11f, tagRect.centerY() + 7f, tagP)

        val titleP = text(ink, 36f, ctx.fonts.display)
        fitTextSize(badge.title, titleP, rect.width() - pad * 2f, 26f)
        canvas.drawText(ellipsize(badge.title, titleP, rect.width() - pad * 2f), rect.left + pad, tagRect.bottom + 46f, titleP)

        val subLayout = layout(badge.subtitle, text(sub, 23f, ctx.fonts.bodyBold), rect.width() - pad * 2f, 2, 1.32f)
        drawLayout(canvas, subLayout, rect.left + pad, tagRect.bottom + 62f)
        canvas.restore()
    }

    // ─────────────────────────────────────────────────────────────────────────
    // BAND 07 — EPILOGUE + 2-LINE QR SHOWCASE FOOTER (#FFD23F)
    // ─────────────────────────────────────────────────────────────────────────

    private fun drawEpilogue(ctx: Ctx, p: AnnualBandPalette, top: Float, bottom: Float) {
        val canvas = ctx.canvas
        val w = AnnualPosterLayout.WIDTH
        var y = top + AnnualPosterLayout.PAD_TOP
        canvas.drawRect(w / 2f - 44f, y, w / 2f + 44f, y + 6f, fill(p.accent))
        y += 6f + 26f

        val quote = layout(poeticClosingLineFor(ctx.report), text(p.ink, 45f, ctx.fonts.display), ctx.cw - 32f, 3, 1.42f, Layout.Alignment.ALIGN_CENTER)
        val qh = quote.height.toFloat().coerceAtMost(AnnualPosterLayout.EPILOGUE_QUOTE)
        drawLayout(canvas, quote, ctx.m + 16f, y + (AnnualPosterLayout.EPILOGUE_QUOTE - qh) / 2f)
        y += AnnualPosterLayout.EPILOGUE_QUOTE + 26f

        canvas.drawRect(w / 2f - 44f, y, w / 2f + 44f, y + 6f, fill(p.accent))
        y += 6f + 24f + 28f
        canvas.drawText("LX PURE  ·  ${ctx.report.year}", w / 2f, y, text(p.sub, 25f, ctx.fonts.monoBold, Paint.Align.CENTER, 0.2f))

        val footerLineY = bottom - (22f + AnnualPosterLayout.QR_BLOCK + 48f)
        canvas.drawRect(ctx.m, footerLineY, ctx.right, footerLineY + 5f, fill(POP_INK))
        ListeningReportPosterRenderer.drawProjectQrShowcaseFooter(
            canvas = canvas,
            left = ctx.m,
            right = ctx.right,
            topY = footerLineY + 22f,
            editionStamp = "LX PURE ANNUAL REPLAY · ${ctx.report.year}",
            titleColor = POP_INK,
            taglineColor = p.sub,
            urlColor = POP_INK,
            stampColor = p.sub,
            qrBorderColor = POP_INK,
            qrBorderStrokeWidth = 5f,
            qrCornerRadius = 6f,
            titleTypeface = ctx.fonts.display,
            bodyTypeface = ctx.fonts.sans,
            monoBold = ctx.fonts.monoBold,
            monoRegular = ctx.fonts.mono
        )
    }
}
