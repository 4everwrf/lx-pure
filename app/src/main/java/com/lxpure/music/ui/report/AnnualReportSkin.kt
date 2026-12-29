package com.lxpure.music.ui.report

import com.lxpure.music.domain.model.ListeningReport
import com.lxpure.music.domain.model.RankedArtistStat
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Year
import java.util.Locale

// ─────────────────────────────────────────────────────────────────────────────
// ANNUAL REPORT POP YEARBOOK V2 SKIN — pure tokens & helpers shared by the page
// and the poster. Framework-free (no Compose / android.graphics) so everything
// is JVM-testable and mirrored 1:1 by iOS AnnualReportSkin.swift.
// ─────────────────────────────────────────────────────────────────────────────

/** The 8 full-bleed bands of the Viral V2 POP Yearbook annual page / poster. */
enum class AnnualBand {
    PASS, MOMENTS, CALENDAR, SEASONS, SONG, FESTIVAL, AWARDS, EPILOGUE
}

/** One band's colors as ARGB ints. `muted` is ink at 55% alpha. */
internal data class AnnualBandPalette(
    val bg: Int,
    val ink: Int,
    val sub: Int,
    val accent: Int,
    val accent2: Int
) {
    val muted: Int get() = argbWithAlpha(ink, 0.55f)
    val isLight: Boolean get() = argbRelativeLuminance(bg) > 0.45
}

internal data class AnnualSkin(
    val palettes: Map<AnnualBand, AnnualBandPalette>,
    val ctaBg: Int,
    val ctaText: Int,
    val shareStroke: Int,
    /** Share-button stroke width in dp. */
    val shareStrokeWidthDp: Float,
    /** Calendar "not listened" dot = ink at this alpha (stroke). */
    val calendarInactiveAlpha: Float,
    /** Calendar "not yet arrived" dot = ink at this alpha (stroke). */
    val calendarFutureAlpha: Float,
    /** Display letter spacing in sp. */
    val displayLetterSpacingSp: Float,
    /** Kicker letter spacing in sp. */
    val kickerLetterSpacingSp: Float
) {
    fun palette(band: AnnualBand): AnnualBandPalette = palettes.getValue(band)
    val hero: AnnualBandPalette get() = palette(AnnualBand.PASS)

    /** Light chrome yellow hero → dark status/nav-bar icons. */
    val isLightChrome: Boolean get() = hero.isLight
}

private fun pal(bg: Long, ink: Long, sub: Long, accent: Long, accent2: Long) = AnnualBandPalette(
    bg = bg.toInt(),
    ink = ink.toInt(),
    sub = sub.toInt(),
    accent = accent.toInt(),
    accent2 = accent2.toInt()
)

internal val AnnualPopSkin = AnnualSkin(
    palettes = mapOf(
        AnnualBand.PASS to pal(0xFFFFD23F, 0xFF111111, 0xFF3A3000, 0xFFFF4B2B, 0xFF2340FF),
        AnnualBand.MOMENTS to pal(0xFFFF5FA2, 0xFFFFFFFF, 0xFFFFE3EF, 0xFF111111, 0xFFFFD23F),
        AnnualBand.CALENDAR to pal(0xFF111111, 0xFFFFFFFF, 0xFFB5B5B5, 0xFF3DDC97, 0xFFFFD23F),
        AnnualBand.SEASONS to pal(0xFF2340FF, 0xFFFFFFFF, 0xFFDCE2FF, 0xFFFF5FA2, 0xFFFFD23F),
        AnnualBand.SONG to pal(0xFFFF4B2B, 0xFFFFFFFF, 0xFFFFE1D9, 0xFF111111, 0xFFFFD23F),
        AnnualBand.FESTIVAL to pal(0xFF3DDC97, 0xFF111111, 0xFF1F4D3A, 0xFF111111, 0xFF2340FF),
        AnnualBand.AWARDS to pal(0xFFFFF4E0, 0xFF111111, 0xFF5A5146, 0xFFFF4B2B, 0xFF2340FF),
        AnnualBand.EPILOGUE to pal(0xFFFFD23F, 0xFF111111, 0xFF3A3000, 0xFFFF4B2B, 0xFF2340FF)
    ),
    ctaBg = 0xFF111111.toInt(),
    ctaText = 0xFFFFFFFF.toInt(),
    shareStroke = 0xFF111111.toInt(),
    shareStrokeWidthDp = 1.5f,
    calendarInactiveAlpha = 0.22f,
    calendarFutureAlpha = 0.08f,
    displayLetterSpacingSp = -0.5f,
    kickerLetterSpacingSp = 1.2f
)

/** Chinese + English band titles shared by page & poster. */
internal fun annualBandTitle(band: AnnualBand): Pair<String, String> = when (band) {
    AnnualBand.PASS -> "年度声音通票" to "SOUND PASS"
    AnnualBand.MOMENTS -> "年度四个瞬间" to "MEMORY TIMECODES"
    AnnualBand.CALENDAR -> "365 天足迹" to "DAYS ON RECORD"
    AnnualBand.SEASONS -> "四季原声带" to "FOUR SEASONS"
    AnnualBand.SONG -> "年度之歌" to "SONG OF THE YEAR"
    AnnualBand.FESTIVAL -> "私人音乐节" to "PRIVATE FEST"
    AnnualBand.AWARDS -> "年度颁奖墙" to "AUDIO AWARDS"
    AnnualBand.EPILOGUE -> "年度结语" to "EPILOGUE"
}

internal fun hasAnyAnnualMoment(report: ListeningReport): Boolean =
    report.firstTrackOfYear != null ||
        report.busiestDay != null ||
        report.latestNightMoment != null ||
        report.singleDayObsession != null

internal fun annualFestivalArtists(report: ListeningReport): List<RankedArtistStat> =
    report.festivalLineupArtists.ifEmpty { report.topArtists }.take(10)

/**
 * Bands actually shown for [report]:
 * - `MOMENTS` is skipped if all 4 moment items are null.
 * - `SONG` is skipped if `topTracks` is empty.
 * - `FESTIVAL` is skipped if both `festivalLineupArtists` and `topArtists` are empty.
 */
internal fun annualVisibleBands(report: ListeningReport): List<AnnualBand> = AnnualBand.entries.filter { band ->
    when (band) {
        AnnualBand.MOMENTS -> hasAnyAnnualMoment(report)
        AnnualBand.SONG -> report.topTracks.isNotEmpty()
        AnnualBand.FESTIVAL -> annualFestivalArtists(report).isNotEmpty()
        else -> true
    }
}

/** Two-digit band index label ("00".."07"). */
internal fun annualBandIndex(band: AnnualBand): String = String.format(Locale.US, "%02d", band.ordinal)

// ─────────────────────────────────────────────────────────────────────────────
// ANNUAL AWARDS STICKER WALL (pure, deterministic, cross-platform parity)
// ─────────────────────────────────────────────────────────────────────────────

data class AnnualAwardBadge(
    val tag: String,
    val title: String,
    val subtitle: String,
    val accentSlot: Int
)

internal fun buildAnnualAwards(report: ListeningReport): List<AnnualAwardBadge> {
    val raw = ArrayList<Triple<String, String, String>>(4)

    // 1. LOOP KING: singleDayObsession >= 5
    report.singleDayObsession?.takeIf { it.metricValue >= 5L }?.let { obs ->
        raw.add(
            Triple(
                "LOOP KING",
                "单日魔怔循环王",
                "${formatMonthDay(obs.dayKey)} 一天循环《${obs.track.title}》${obs.metricValue} 遍"
            )
        )
    }

    // 2. NIGHT OWL: latestNightMoment in 00:00..04:59
    report.latestNightMoment?.takeIf { it.hourOfDay in 0..4 }?.let { late ->
        raw.add(
            Triple(
                "NIGHT OWL",
                "凌晨守夜人",
                "最晚 ${formatTimeHm(late.hourOfDay, late.minuteOfHour)} 还在听《${late.track.title}》"
            )
        )
    }

    // 3. STREAK: longestStreakDays >= 7
    if (report.longestStreakDays >= 7) {
        raw.add(
            Triple(
                "STREAK",
                "全年不断电",
                "最长连续 ${formatAnnualCount(report.longestStreakDays)} 天不间断聆听"
            )
        )
    }

    // 4. PEAK DAY: busiestDay >= 1 hour (3,600,000 ms)
    report.busiestDay?.takeIf { it.metricValue >= 3_600_000L }?.let { peak ->
        val hoursStr = String.format(Locale.US, "%.1f", peak.metricValue / 3_600_000.0)
        raw.add(
            Triple(
                "PEAK DAY",
                "超级听歌日",
                "${formatMonthDay(peak.dayKey)} 单日狂听 $hoursStr 小时"
            )
        )
    }

    // 5. EXPLORER: uniqueTrackCount >= 100 (>= 1000 -> 千曲漫游者)
    if (report.uniqueTrackCount >= 100) {
        val title = if (report.uniqueTrackCount >= 1000) "千曲漫游者" else "百曲漫游者"
        raw.add(
            Triple(
                "EXPLORER",
                title,
                "全年解锁 ${formatAnnualCount(report.uniqueTrackCount)} 首不同曲目"
            )
        )
    }

    // 6. DEVOTED: lead artist share >= 20%
    val leadArtist = report.topArtists.firstOrNull()
    val leadSharePct = annualLeadArtistSharePct(report)
    if (leadArtist != null && leadSharePct >= 20f) {
        raw.add(
            Triple(
                "DEVOTED",
                "头号忠实粉",
                "${leadArtist.name} 占你 ${String.format(Locale.US, "%.1f", leadSharePct)}% 年度时长"
            )
        )
    }

    // 7. CROSS-SOURCE: platformShares >= 2
    if (report.platformShares.size >= 2) {
        raw.add(
            Triple(
                "CROSS-SOURCE",
                "多源拾音猎人",
                "横跨 ${report.platformShares.size} 大曲库自由漫游"
            )
        )
    }

    // 8. COMPLETION: totalPlayCount >= 20 && completion >= 65%
    if (report.totalPlayCount >= 20) {
        val ratio = report.completedTrackPlays.coerceAtLeast(0).toDouble() / report.totalPlayCount.toDouble()
        if (ratio >= 0.65) {
            val pct = (ratio.coerceIn(0.0, 1.0) * 100.0).toInt()
            raw.add(
                Triple(
                    "COMPLETION",
                    "黄金完播耳",
                    "$pct% 播放从头听到尾"
                )
            )
        }
    }

    // 9. CURATOR: favorites >= 20 || downloads >= 5
    if (report.favoritesCount >= 20 || report.downloadsCount >= 5) {
        raw.add(
            Triple(
                "CURATOR",
                "私人黑胶馆长",
                "私藏 ${formatAnnualCount(report.favoritesCount)} 首红心 · ${formatAnnualCount(report.playlistsCount)} 张歌单"
            )
        )
    }

    // Fallback stickers if fewer than 2 matched
    if (raw.size < 2) {
        raw.add(
            Triple(
                "REPLAY",
                "年度听觉旅人",
                "累计落针 ${formatAnnualCount(report.totalPlayCount)} 次 · 相遇 ${formatAnnualCount(report.uniqueArtistCount)} 位歌手"
            )
        )
    }
    if (raw.size < 2) {
        raw.add(
            Triple(
                "LX PURE",
                "轻雪同行者",
                "${report.year} 年共点亮 ${formatAnnualCount(report.activeDays)} 个音乐日"
            )
        )
    }

    return raw.take(4).mapIndexed { idx, (tag, title, subtitle) ->
        AnnualAwardBadge(
            tag = tag,
            title = title,
            subtitle = subtitle,
            accentSlot = idx % 4
        )
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// DATE & TIME FORMATTING HELPERS
// ─────────────────────────────────────────────────────────────────────────────

private val ANNUAL_DAY_KEY_REGEX = Regex("^\\d{4}-\\d{2}-\\d{2}$")

internal fun formatMonthDay(dayKey: String): String {
    if (ANNUAL_DAY_KEY_REGEX.matches(dayKey)) {
        val parsed = runCatching { LocalDate.parse(dayKey) }.getOrNull()
        if (parsed != null) {
            return String.format(Locale.US, "%02d.%02d", parsed.monthValue, parsed.dayOfMonth)
        }
    }
    return dayKey.takeLast(5).replace('-', '.')
}

internal fun formatWeekdayCn(dayKey: String): String {
    if (!ANNUAL_DAY_KEY_REGEX.matches(dayKey)) return ""
    val parsed = runCatching { LocalDate.parse(dayKey) }.getOrNull() ?: return ""
    return when (parsed.dayOfWeek) {
        DayOfWeek.MONDAY -> "周一"
        DayOfWeek.TUESDAY -> "周二"
        DayOfWeek.WEDNESDAY -> "周三"
        DayOfWeek.THURSDAY -> "周四"
        DayOfWeek.FRIDAY -> "周五"
        DayOfWeek.SATURDAY -> "周六"
        DayOfWeek.SUNDAY -> "周日"
    }
}

internal fun formatTimeHm(hour: Int, minute: Int): String =
    String.format(Locale.US, "%02d:%02d", hour.coerceIn(0, 23), minute.coerceIn(0, 59))

internal fun formatLateNightTimeBadge(hour: Int, minute: Int): String {
    val prefix = if (hour in 0..4) "凌晨" else "深夜"
    return "$prefix ${formatTimeHm(hour, minute)}"
}

// ─────────────────────────────────────────────────────────────────────────────
// 12-MONTH CALENDAR HEATMAP
// ─────────────────────────────────────────────────────────────────────────────

enum class AnnualDayState { ACTIVE, INACTIVE, FUTURE }

data class AnnualMonthCalendar(
    val month: Int,
    /** Day-of-week of the 1st, Monday = 0 … Sunday = 6. */
    val leadingBlanks: Int,
    val days: List<AnnualDayState>,
    val activeCount: Int
)

/**
 * Builds 12 Monday-first mini month calendars for [year].
 * - Only strict `yyyy-MM-dd` keys belonging to [year] count; malformed / foreign-year keys are ignored.
 * - Duplicate keys count once.
 * - Precedence: FUTURE (date after [today], or whole year when `year > today.year`) → ACTIVE → INACTIVE.
 */
internal fun buildAnnualCalendar(
    year: Int,
    activeDayKeys: Collection<String>,
    today: LocalDate
): List<AnnualMonthCalendar> {
    val activeDates = HashSet<LocalDate>()
    for (key in activeDayKeys) {
        if (!ANNUAL_DAY_KEY_REGEX.matches(key)) continue
        val date = runCatching { LocalDate.parse(key) }.getOrNull() ?: continue
        if (date.year == year) activeDates.add(date)
    }
    val wholeYearFuture = year > today.year
    return (1..12).map { month ->
        val first = LocalDate.of(year, month, 1)
        val length = first.lengthOfMonth()
        var activeCount = 0
        val days = (1..length).map { day ->
            val date = first.withDayOfMonth(day)
            when {
                wholeYearFuture || (year == today.year && date.isAfter(today)) -> AnnualDayState.FUTURE
                date in activeDates -> {
                    activeCount++
                    AnnualDayState.ACTIVE
                }
                else -> AnnualDayState.INACTIVE
            }
        }
        AnnualMonthCalendar(
            month = month,
            leadingBlanks = first.dayOfWeek.value - 1,
            days = days,
            activeCount = activeCount
        )
    }
}

internal fun annualYearLength(year: Int): Int =
    runCatching { Year.of(year).length() }.getOrDefault(365)

/** activeDays / 全年天数, clamped to 0..1. */
internal fun annualActiveRate(activeDays: Int, year: Int): Float =
    (activeDays.toFloat() / annualYearLength(year).coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)

// ─────────────────────────────────────────────────────────────────────────────
// NUMBER FORMATTING & EXPLORE RATIOS
// ─────────────────────────────────────────────────────────────────────────────

/** Thousands separators: 8412 → "8,412". */
internal fun formatAnnualCount(n: Int): String = String.format(Locale.US, "%,d", n)

internal fun formatAnnualCount(n: Long): String = String.format(Locale.US, "%,d", n)

/** Share of the lead artist in the year's listening (percent 0..100). */
internal fun annualLeadArtistSharePct(report: ListeningReport): Float {
    val lead = report.topArtists.firstOrNull()
        ?: report.festivalLineupArtists.firstOrNull()
        ?: return 0f
    val topSum = report.topArtists.sumOf { it.listenedMs.coerceAtLeast(0L) }
    val festSum = report.festivalLineupArtists.sumOf { it.listenedMs.coerceAtLeast(0L) }
    val total = maxOf(topSum, festSum, report.totalListenedMs, 1L)
    return ((lead.listenedMs.coerceAtLeast(0L).toFloat() / total.toFloat()) * 100f).coerceIn(0f, 100f)
}

// ─────────────────────────────────────────────────────────────────────────────
// COLOR MATH (pure, ARGB ints)
// ─────────────────────────────────────────────────────────────────────────────

internal fun argbWithAlpha(color: Int, alpha: Float): Int {
    val a = (alpha.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
    return (a shl 24) or (color and 0x00FFFFFF)
}

internal fun argbRelativeLuminance(color: Int): Double {
    fun channel(c: Int): Double {
        val s = c / 255.0
        return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
    }
    val r = channel((color shr 16) and 0xFF)
    val g = channel((color shr 8) and 0xFF)
    val b = channel(color and 0xFF)
    return 0.2126 * r + 0.7152 * g + 0.0722 * b
}
