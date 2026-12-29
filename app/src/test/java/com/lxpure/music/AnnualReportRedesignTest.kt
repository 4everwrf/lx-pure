package com.lxpure.music

import com.lxpure.music.domain.model.AnnualMomentItem
import com.lxpure.music.domain.model.LegacyHistoryRecord
import com.lxpure.music.domain.model.ListeningEvent
import com.lxpure.music.domain.model.ListeningReport
import com.lxpure.music.domain.model.ListeningReportBuilder
import com.lxpure.music.domain.model.ListeningReportPeriod
import com.lxpure.music.domain.model.MusicPersona
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.PlatformShareStat
import com.lxpure.music.domain.model.RankedArtistStat
import com.lxpure.music.domain.model.RankedTrackStat
import com.lxpure.music.domain.model.ReportPosterTheme
import com.lxpure.music.domain.model.SeasonalTrackStat
import com.lxpure.music.domain.model.Track
import com.lxpure.music.ui.report.AnnualBand
import com.lxpure.music.ui.report.AnnualDayState
import com.lxpure.music.ui.report.AnnualPopSkin
import com.lxpure.music.ui.report.ListeningReportPosterRenderer
import com.lxpure.music.ui.report.annualActiveRate
import com.lxpure.music.ui.report.annualBandIndex
import com.lxpure.music.ui.report.annualFestivalArtists
import com.lxpure.music.ui.report.annualLeadArtistSharePct
import com.lxpure.music.ui.report.annualPosterContentHeight
import com.lxpure.music.ui.report.annualVisibleBands
import com.lxpure.music.ui.report.annualYearLength
import com.lxpure.music.ui.report.buildAnnualAwards
import com.lxpure.music.ui.report.buildAnnualCalendar
import com.lxpure.music.ui.report.computeAnnualPosterHeight
import com.lxpure.music.ui.report.computePosterHeight
import com.lxpure.music.ui.report.formatAnnualCount
import com.lxpure.music.ui.report.formatMonthDay
import com.lxpure.music.ui.report.formatTimeHm
import com.lxpure.music.ui.report.formatWeekdayCn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class AnnualReportRedesignTest {

    private val shanghaiZone: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun epochAt(year: Int, month: Int, day: Int, hour: Int, minute: Int = 0): Long =
        LocalDateTime.of(year, month, day, hour, minute)
            .atZone(shanghaiZone)
            .toInstant()
            .toEpochMilli()

    private fun track(i: Int, artist: String = "歌手$i") = Track(
        id = "t$i",
        title = "曲目$i",
        artist = artist,
        source = MusicSource.WY,
        durationMs = 240_000L,
        coverUrl = "https://example.com/t$i.jpg"
    )

    private fun makeEvent(
        trackId: String,
        title: String = "曲目_$trackId",
        artist: String = "歌手_$trackId",
        sourceCode: String = "wy",
        listenedMs: Long = 210_000L,
        year: Int = 2026,
        month: Int = 6,
        day: Int = 15,
        hour: Int = 14,
        minute: Int = 0
    ): ListeningEvent {
        val startedAt = epochAt(year, month, day, hour, minute)
        return ListeningEvent(
            trackId = trackId,
            title = title,
            artist = artist,
            album = "专辑",
            coverUrl = "https://example.com/$trackId.jpg",
            sourceCode = sourceCode,
            durationMs = 240_000L,
            listenedMs = listenedMs,
            startedAt = startedAt,
            dayKey = "%04d-%02d-%02d".format(year, month, day),
            monthKey = "%04d-%02d".format(year, month),
            year = year,
            hourOfDay = hour
        )
    }

    private fun annualReport(
        rich: Boolean,
        activeDayKeys: List<String> = emptyList(),
        totalPlayCount: Int = if (rich) 8_412 else 3,
        tags: List<String> = if (rich) listOf("深夜电台", "华语情歌", "单曲循环", "老歌回温", "周末长听", "雨天") else emptyList()
    ): ListeningReport {
        val artists10 = if (rich) {
            (1..10).map { i ->
                RankedArtistStat("歌手$i", 900 - i * 70, (900L - i * 70) * 240_000L, 20, "曲目$i", null)
            }
        } else {
            emptyList()
        }
        return ListeningReport(
            period = ListeningReportPeriod.YEAR,
            periodLabel = "2026 年度",
            year = 2026,
            isEstimatedFromLegacy = false,
            hasData = true,
            hasPreciseHourlyData = rich,
            totalListenedMs = if (rich) 36_830L * 60_000L else 12L * 60_000L,
            totalPlayCount = totalPlayCount,
            uniqueTrackCount = if (rich) 1_236 else 2,
            uniqueArtistCount = if (rich) 318 else 1,
            activeDays = if (rich) 251 else 1,
            longestStreakDays = if (rich) 38 else 1,
            topTracks = if (rich) (1..5).map { RankedTrackStat(track(it), 200 - it * 10, (200L - it * 10) * 240_000L) } else emptyList(),
            topArtists = artists10.take(5),
            hourlyMinutes = List(24) { if (rich) (it * 7) % 60 else 0 },
            peakHour = if (rich) 21 else null,
            peakHourLabel = if (rich) "晚风 21:00" else null,
            lateNightTrack = if (rich) RankedTrackStat(track(9), 46, 46L * 230_000L) else null,
            monthlyMinutes = List(12) { if (rich) 1_000 + it * 200 else 0 },
            peakMonth = if (rich) 12 else null,
            platformShares = if (rich) listOf(
                PlatformShareStat("wy", "网易云", 10, 0.6f),
                PlatformShareStat("tx", "QQ音乐", 6, 0.4f)
            ) else emptyList(),
            favoritesCount = if (rich) 486 else 0,
            playlistsCount = if (rich) 23 else 0,
            totalPlaylistTracksCount = if (rich) 1_942 else 0,
            downloadsCount = if (rich) 318 else 0,
            persona = MusicPersona("夜航旋律收藏家", "你总在夜色降临后打开耳机，把一天的心事交给熟悉的旋律。", tags, 0xFF6BC7FF),
            completedTrackPlays = if (rich) 6_120 else 1,
            activeDayKeys = activeDayKeys,
            repeatPlayCount = if (rich) 3_200 else 0,
            mostRepeatedTrack = if (rich) RankedTrackStat(track(1), 186, 186L * 240_000L) else null,
            sessionCount = if (rich) 940 else 0,
            averageSessionMs = if (rich) 38L * 60_000L else 0L,
            longestSessionMs = if (rich) 214L * 60_000L else 0L,
            shortSessionCount = if (rich) 320 else 0,
            mediumSessionCount = if (rich) 410 else 0,
            deepSessionCount = if (rich) 210 else 0,
            quarterlyMinutes = if (rich) listOf(5590, 8550, 11060, 9630) else listOf(0, 0, 0, 0),
            firstTrackOfYear = if (rich) AnnualMomentItem(track(1), epochAt(2026, 1, 1, 9, 18), "2026-01-01", 9, 18, 240_000L, 0) else null,
            busiestDay = if (rich) AnnualMomentItem(track(2), epochAt(2026, 8, 14, 10, 0), "2026-08-14", 10, 0, 6L * 3_600_000L + 24L * 60_000L, 42) else null,
            latestNightMoment = if (rich) AnnualMomentItem(track(3), epochAt(2026, 11, 2, 3, 42), "2026-11-02", 3, 42, 230_000L, 0) else null,
            singleDayObsession = if (rich) AnnualMomentItem(track(1), epochAt(2026, 3, 9, 15, 0), "2026-03-09", 15, 0, 27L, 118) else null,
            seasonalTracks = if (rich) listOf(
                SeasonalTrackStat(0, track(1), 54, 54L * 240_000L, 5590),
                SeasonalTrackStat(1, track(2), 62, 62L * 240_000L, 8550),
                SeasonalTrackStat(2, track(3), 71, 71L * 240_000L, 11060),
                SeasonalTrackStat(3, track(4), 48, 48L * 240_000L, 9630)
            ) else emptyList(),
            festivalLineupArtists = artists10
        )
    }

    // ─── V2 Aggregation: Moments, Seasons & 10-Artist Festival Lineup ────────

    @Test
    fun builderComputesFirstTrackOfYearWithTimestampAndTrackIdTieBreak() {
        val nowEpoch = epochAt(2026, 12, 25, 20, 0)
        val events = listOf(
            // Previous year ignored
            makeEvent("old_0", year = 2025, month = 12, day = 31, hour = 23, minute = 59),
            // Two events tied at exact same earliest startedAt in 2026 -> trackId "a_song" wins over "b_song"
            makeEvent("b_song", title = "B歌", year = 2026, month = 1, day = 1, hour = 9, minute = 18, listenedMs = 180_000L),
            makeEvent("a_song", title = "A歌", year = 2026, month = 1, day = 1, hour = 9, minute = 18, listenedMs = 210_000L),
            makeEvent("later", title = "晚一点", year = 2026, month = 2, day = 10, hour = 12, minute = 0)
        )
        val report = ListeningReportBuilder.build(
            period = ListeningReportPeriod.YEAR,
            events = events,
            nowEpochMs = nowEpoch,
            zoneId = shanghaiZone
        )
        val first = report.firstTrackOfYear
        assertNotNull(first)
        assertEquals("a_song", first!!.track.id)
        assertEquals("2026-01-01", first.dayKey)
        assertEquals(9, first.hourOfDay)
        assertEquals(18, first.minuteOfHour)
        assertEquals(210_000L, first.metricValue)
        assertEquals(0, first.secondaryCount)

        // TODAY / MONTH must NOT populate annual-only moments
        val today = ListeningReportBuilder.build(ListeningReportPeriod.TODAY, events, nowEpochMs = nowEpoch, zoneId = shanghaiZone)
        assertNull(today.firstTrackOfYear)
        assertTrue(today.seasonalTracks.isEmpty())
        assertTrue(today.festivalLineupArtists.isEmpty())
    }

    @Test
    fun builderComputesBusiestDayWithTieBreakingAndDistinctTrackCount() {
        val nowEpoch = epochAt(2026, 12, 25, 20, 0)
        val events = listOf(
            // Day 1 (08-14): 2 events totaling 600_000ms (2 distinct tracks)
            makeEvent("t1", title = "主打A", year = 2026, month = 8, day = 14, hour = 10, minute = 0, listenedMs = 300_000L),
            makeEvent("t2", title = "次曲B", year = 2026, month = 8, day = 14, hour = 11, minute = 0, listenedMs = 300_000L),
            // Day 2 (08-15): 3 events totaling 600_000ms (same totalMs -> higher eventCount 3 wins over 2!)
            makeEvent("t3", title = "单日冠军", year = 2026, month = 8, day = 15, hour = 9, minute = 30, listenedMs = 200_000L),
            makeEvent("t3", title = "单日冠军", year = 2026, month = 8, day = 15, hour = 10, minute = 0, listenedMs = 200_000L),
            makeEvent("t4", title = "配曲", year = 2026, month = 8, day = 15, hour = 12, minute = 0, listenedMs = 200_000L)
        )
        val report = ListeningReportBuilder.build(
            period = ListeningReportPeriod.YEAR,
            events = events,
            nowEpochMs = nowEpoch,
            zoneId = shanghaiZone
        )
        val busiest = report.busiestDay
        assertNotNull(busiest)
        assertEquals("2026-08-15", busiest!!.dayKey)
        assertEquals(600_000L, busiest.metricValue)
        assertEquals(2, busiest.secondaryCount) // distinct tracks: t3, t4
        assertEquals("t3", busiest.track.id)
        assertEquals(epochAt(2026, 8, 15, 9, 30), busiest.epochMs)
    }

    @Test
    fun builderComputesLatestNightMomentPriorityAndIgnoresDaytime() {
        val nowEpoch = epochAt(2026, 12, 25, 20, 0)
        // Daytime only (05:00..21:59) -> latestNightMoment must be null
        val daytimeOnly = listOf(
            makeEvent("d1", year = 2026, month = 5, day = 1, hour = 5, minute = 0),
            makeEvent("d2", year = 2026, month = 5, day = 1, hour = 21, minute = 59)
        )
        val dayReport = ListeningReportBuilder.build(ListeningReportPeriod.YEAR, daytimeOnly, nowEpochMs = nowEpoch, zoneId = shanghaiZone)
        assertNull(dayReport.latestNightMoment)

        // 00:00..04:59 beats 23:59, and 03:42 beats 00:15
        val nightEvents = listOf(
            makeEvent("late2359", title = "午夜前", year = 2026, month = 5, day = 1, hour = 23, minute = 59, listenedMs = 300_000L),
            makeEvent("early0015", title = "刚过零点", year = 2026, month = 5, day = 2, hour = 0, minute = 15, listenedMs = 300_000L),
            makeEvent("deep0342", title = "凌晨三点四十二", year = 2026, month = 5, day = 3, hour = 3, minute = 42, listenedMs = 200_000L),
            makeEvent("morning0500", title = "清晨五点忽略", year = 2026, month = 5, day = 3, hour = 5, minute = 0, listenedMs = 300_000L)
        )
        val nightReport = ListeningReportBuilder.build(ListeningReportPeriod.YEAR, nightEvents, nowEpochMs = nowEpoch, zoneId = shanghaiZone)
        val latest = nightReport.latestNightMoment
        assertNotNull(latest)
        assertEquals("deep0342", latest!!.track.id)
        assertEquals(3, latest.hourOfDay)
        assertEquals(42, latest.minuteOfHour)
        assertEquals("2026-05-03", latest.dayKey)
    }

    @Test
    fun builderComputesSingleDayObsessionThresholdAndTieBreakers() {
        val nowEpoch = epochAt(2026, 12, 25, 20, 0)
        // Below threshold (2 plays on same day) -> null
        val below = listOf(
            makeEvent("t1", year = 2026, month = 3, day = 9, hour = 10, minute = 0),
            makeEvent("t1", year = 2026, month = 3, day = 9, hour = 10, minute = 5)
        )
        assertNull(
            ListeningReportBuilder.build(ListeningReportPeriod.YEAR, below, nowEpochMs = nowEpoch, zoneId = shanghaiZone)
                .singleDayObsession
        )

        // Two groups tied at playCount = 3 -> higher total listenedMs wins
        val tied = listOf(
            makeEvent("short_t", year = 2026, month = 3, day = 8, hour = 10, minute = 0, listenedMs = 60_000L),
            makeEvent("short_t", year = 2026, month = 3, day = 8, hour = 10, minute = 5, listenedMs = 60_000L),
            makeEvent("short_t", year = 2026, month = 3, day = 8, hour = 10, minute = 10, listenedMs = 60_000L),
            makeEvent("long_t", year = 2026, month = 3, day = 9, hour = 14, minute = 0, listenedMs = 240_000L),
            makeEvent("long_t", year = 2026, month = 3, day = 9, hour = 14, minute = 5, listenedMs = 240_000L),
            makeEvent("long_t", year = 2026, month = 3, day = 9, hour = 14, minute = 10, listenedMs = 240_000L)
        )
        val obs = ListeningReportBuilder.build(ListeningReportPeriod.YEAR, tied, nowEpochMs = nowEpoch, zoneId = shanghaiZone)
            .singleDayObsession
        assertNotNull(obs)
        assertEquals("long_t", obs!!.track.id)
        assertEquals("2026-03-09", obs.dayKey)
        assertEquals(3L, obs.metricValue)
        assertEquals(12, obs.secondaryCount) // 720_000ms / 60_000 = 12 min
    }

    @Test
    fun builderComputesSeasonalTracksSkippingEmptyQuartersAndIncludesLegacy() {
        val nowEpoch = epochAt(2026, 12, 25, 20, 0)
        val events = listOf(
            // Q1 (Feb): q1_song x2
            makeEvent("q1_song", year = 2026, month = 2, day = 10, listenedMs = 240_000L),
            makeEvent("q1_song", year = 2026, month = 2, day = 11, listenedMs = 240_000L),
            // Q2 (Apr..Jun): empty!
            // Q3 (Aug): q3_song x1
            makeEvent("q3_song", year = 2026, month = 8, day = 20, listenedMs = 300_000L)
        )
        // Q4 via pre-ledger legacy history (Nov)
        val legacyQ4 = listOf(
            LegacyHistoryRecord(track(99, "冬季歌手"), playCount = 4, playedAt = epochAt(2026, 11, 5, 18, 0))
        )
        val report = ListeningReportBuilder.build(
            period = ListeningReportPeriod.YEAR,
            events = events,
            legacyHistory = legacyQ4,
            nowEpochMs = nowEpoch,
            zoneId = shanghaiZone
        )
        assertEquals(listOf(0, 2, 3), report.seasonalTracks.map { it.quarterIndex })
        assertEquals("q1_song", report.seasonalTracks[0].track.id)
        assertEquals(2, report.seasonalTracks[0].playCount)
        assertEquals("q3_song", report.seasonalTracks[1].track.id)
        assertEquals("t99", report.seasonalTracks[2].track.id)
        assertEquals(4, report.seasonalTracks[2].playCount)
        // Legacy-only report has NO exact moments (never fabricates timestamps)
        val legacyOnly = ListeningReportBuilder.build(
            period = ListeningReportPeriod.YEAR,
            events = emptyList(),
            legacyHistory = legacyQ4,
            nowEpochMs = nowEpoch,
            zoneId = shanghaiZone
        )
        assertNull(legacyOnly.firstTrackOfYear)
        assertNull(legacyOnly.busiestDay)
        assertNull(legacyOnly.latestNightMoment)
        assertNull(legacyOnly.singleDayObsession)
        assertEquals(1, legacyOnly.seasonalTracks.size)
        assertEquals(3, legacyOnly.seasonalTracks[0].quarterIndex)
    }

    @Test
    fun builderReturnsUpTo10FestivalLineupArtistsWhileKeepingTopArtistsAt5() {
        val nowEpoch = epochAt(2026, 12, 25, 20, 0)
        val events = (1..12).map { i ->
            makeEvent(
                trackId = "track_$i",
                title = "歌曲$i",
                artist = "音乐人$i",
                listenedMs = (13 - i) * 60_000L,
                year = 2026,
                month = 6,
                day = i
            )
        }
        val report = ListeningReportBuilder.build(
            period = ListeningReportPeriod.YEAR,
            events = events,
            nowEpochMs = nowEpoch,
            zoneId = shanghaiZone
        )
        assertEquals(5, report.topArtists.size)
        assertEquals(10, report.festivalLineupArtists.size)
        assertEquals(12, report.uniqueArtistCount)
        assertEquals("音乐人1", report.festivalLineupArtists.first().name)
        assertEquals("音乐人10", report.festivalLineupArtists.last().name)
        assertEquals(report.topArtists, report.festivalLineupArtists.take(5))
    }

    // ─── Awards Sticker Wall ─────────────────────────────────────────────────

    @Test
    fun buildAnnualAwardsPrioritizesTopFourAndFallsBackToTwoWhenSparse() {
        val rich = annualReport(rich = true)
        val richAwards = buildAnnualAwards(rich)
        assertEquals(4, richAwards.size)
        assertEquals(listOf("LOOP KING", "NIGHT OWL", "STREAK", "PEAK DAY"), richAwards.map { it.tag })
        assertEquals(listOf(0, 1, 2, 3), richAwards.map { it.accentSlot })
        assertTrue(richAwards[0].subtitle.contains("03.09"))
        assertTrue(richAwards[0].subtitle.contains("27"))
        assertTrue(richAwards[1].subtitle.contains("03:42"))
        assertTrue(richAwards[2].subtitle.contains("38"))
        assertTrue(richAwards[3].subtitle.contains("08.14"))

        // Sparse report hits zero rules -> guaranteed 2 fallback stickers
        val sparse = annualReport(rich = false)
        val sparseAwards = buildAnnualAwards(sparse)
        assertEquals(2, sparseAwards.size)
        assertEquals(listOf("REPLAY", "LX PURE"), sparseAwards.map { it.tag })
        assertEquals(listOf(0, 1), sparseAwards.map { it.accentSlot })

        // Test EXPLORER (100 vs 1000), DEVOTED, CROSS-SOURCE, COMPLETION, CURATOR
        val midReport = sparse.copy(
            uniqueTrackCount = 1_050,
            totalPlayCount = 30,
            completedTrackPlays = 25,
            platformShares = listOf(PlatformShareStat("wy", "网易云", 15, 0.5f), PlatformShareStat("tx", "QQ音乐", 15, 0.5f)),
            favoritesCount = 25,
            playlistsCount = 3
        )
        val midAwards = buildAnnualAwards(midReport)
        assertEquals(4, midAwards.size)
        assertEquals(listOf("EXPLORER", "CROSS-SOURCE", "COMPLETION", "CURATOR"), midAwards.map { it.tag })
        assertEquals("千曲漫游者", midAwards[0].title)

        val explorer100 = midReport.copy(uniqueTrackCount = 150)
        assertEquals("百曲漫游者", buildAnnualAwards(explorer100).first().title)
    }

    // ─── Date/Time formatting helpers ────────────────────────────────────────

    @Test
    fun dateTimeHelpersFormatMonthDayWeekdayAndTimeHm() {
        assertEquals("08.14", formatMonthDay("2026-08-14"))
        assertEquals("01.01", formatMonthDay("2026-01-01"))
        assertEquals("周五", formatWeekdayCn("2026-08-14")) // 2026-08-14 is Friday
        assertEquals("周四", formatWeekdayCn("2026-01-01")) // 2026-01-01 is Thursday
        assertEquals("", formatWeekdayCn("invalid"))
        assertEquals("03:42", formatTimeHm(3, 42))
        assertEquals("00:05", formatTimeHm(0, 5))
        assertEquals("23:59", formatTimeHm(99, 99))
    }

    // ─── Calendar heatmap ────────────────────────────────────────────────────

    @Test
    fun calendarUsesMondayFirstLeadingBlanksFor2026() {
        val months = buildAnnualCalendar(2026, emptyList(), LocalDate.of(2026, 12, 31))
        assertEquals(12, months.size)
        assertEquals((1..12).toList(), months.map { it.month })
        assertEquals(3, months[0].leadingBlanks)
        assertEquals(6, months[1].leadingBlanks)
        assertEquals(6, months[2].leadingBlanks)
        assertEquals(0, months[5].leadingBlanks)
        assertEquals(31, months[0].days.size)
        assertEquals(28, months[1].days.size)
        assertEquals(365, months.sumOf { it.days.size })
        assertTrue(months.all { m -> m.leadingBlanks in 0..6 })
        assertTrue(months.all { m -> m.days.none { it == AnnualDayState.FUTURE } })
    }

    @Test
    fun calendarLeapYearFebruaryHas29Days() {
        val months = buildAnnualCalendar(2024, listOf("2024-02-29"), LocalDate.of(2026, 6, 1))
        assertEquals(29, months[1].days.size)
        assertEquals(3, months[1].leadingBlanks)
        assertEquals(AnnualDayState.ACTIVE, months[1].days[28])
        assertEquals(1, months[1].activeCount)
        assertEquals(366, months.sumOf { it.days.size })
        assertEquals(366, annualYearLength(2024))
        assertEquals(365, annualYearLength(2026))
    }

    @Test
    fun calendarMarksDatesAfterTodayAsFutureAndFutureWinsOverActive() {
        val today = LocalDate.of(2026, 3, 15)
        val months = buildAnnualCalendar(
            2026,
            listOf("2026-03-15", "2026-03-14", "2026-03-20", "2026-07-01"),
            today
        )
        val march = months[2]
        assertEquals(AnnualDayState.ACTIVE, march.days[13])
        assertEquals(AnnualDayState.ACTIVE, march.days[14])
        assertEquals(AnnualDayState.INACTIVE, march.days[0])
        assertEquals(16, march.days.count { it == AnnualDayState.FUTURE })
        assertEquals(AnnualDayState.FUTURE, march.days[19])
        assertEquals(2, march.activeCount)
        assertTrue(months[3].days.all { it == AnnualDayState.FUTURE })
    }

    @Test
    fun calendarIgnoresInvalidForeignYearAndDuplicateKeysWithoutCrashing() {
        val keys = listOf(
            "2026-01-05", "2026-01-05",
            "2025-01-06",
            "garbage", "", "2026-1-7", "2026/01/08",
            "2026-02-29", "2026-13-01",
            " 2026-01-09", "2026-01-11T10:00"
        )
        val months = buildAnnualCalendar(2026, keys, LocalDate.of(2026, 12, 29))
        assertEquals(1, months[0].activeCount)
        assertEquals(1, months.sumOf { it.activeCount })
    }

    @Test
    fun activeRateAndCountFormattingMatchContract() {
        assertEquals(251f / 365f, annualActiveRate(251, 2026), 1e-6f)
        assertEquals(1f, annualActiveRate(999, 2026), 0f)
        assertEquals(0f, annualActiveRate(-3, 2026), 0f)
        assertEquals("8,412", formatAnnualCount(8412))
        assertEquals("0", formatAnnualCount(0))
        assertEquals("1,234,567", formatAnnualCount(1_234_567))
        assertEquals("12,345,678,901", formatAnnualCount(12_345_678_901L))
    }

    // ─── POP V2 Skin, Visible Bands & Poster Height ──────────────────────────

    @Test
    fun popV2SkinPalettesAndBandOrderMatchContractHex() {
        assertEquals(
            listOf(
                AnnualBand.PASS, AnnualBand.MOMENTS, AnnualBand.CALENDAR, AnnualBand.SEASONS,
                AnnualBand.SONG, AnnualBand.FESTIVAL, AnnualBand.AWARDS, AnnualBand.EPILOGUE
            ),
            AnnualBand.entries.toList()
        )
        assertEquals(AnnualBand.entries.toSet(), AnnualPopSkin.palettes.keys)
        assertEquals(0xFFFFD23F.toInt(), AnnualPopSkin.palette(AnnualBand.PASS).bg)
        assertEquals(0xFFFF5FA2.toInt(), AnnualPopSkin.palette(AnnualBand.MOMENTS).bg)
        assertEquals(0xFF111111.toInt(), AnnualPopSkin.palette(AnnualBand.CALENDAR).bg)
        assertEquals(0xFF2340FF.toInt(), AnnualPopSkin.palette(AnnualBand.SEASONS).bg)
        assertEquals(0xFFFF4B2B.toInt(), AnnualPopSkin.palette(AnnualBand.SONG).bg)
        assertEquals(0xFF3DDC97.toInt(), AnnualPopSkin.palette(AnnualBand.FESTIVAL).bg)
        assertEquals(0xFFFFF4E0.toInt(), AnnualPopSkin.palette(AnnualBand.AWARDS).bg)
        assertEquals(0xFFFFD23F.toInt(), AnnualPopSkin.palette(AnnualBand.EPILOGUE).bg)
        assertEquals("00", annualBandIndex(AnnualBand.PASS))
        assertEquals("07", annualBandIndex(AnnualBand.EPILOGUE))
        assertTrue(AnnualPopSkin.isLightChrome)
    }

    @Test
    fun visibleBandsSkipEmptyMomentsSongAndFestival() {
        assertEquals(AnnualBand.entries.toList(), annualVisibleBands(annualReport(rich = true)))
        val sparse = annualVisibleBands(annualReport(rich = false))
        assertFalse(AnnualBand.MOMENTS in sparse)
        assertFalse(AnnualBand.SONG in sparse)
        assertFalse(AnnualBand.FESTIVAL in sparse)
        assertEquals(
            listOf(AnnualBand.PASS, AnnualBand.CALENDAR, AnnualBand.SEASONS, AnnualBand.AWARDS, AnnualBand.EPILOGUE),
            sparse
        )
        // Fallback: festivalLineupArtists empty but topArtists non-empty still shows FESTIVAL
        val topOnly = annualReport(rich = false).copy(
            topArtists = listOf(RankedArtistStat("周杰伦", 10, 2_400_000L, 2, "晴天", null))
        )
        assertTrue(AnnualBand.FESTIVAL in annualVisibleBands(topOnly))
        assertEquals(1, annualFestivalArtists(topOnly).size)
    }

    @Test
    fun annualPosterHeightFitsWithin8200CapWithoutTruncationAndGrowsWithContent() {
        val rich = annualReport(rich = true)
        val sparse = annualReport(rich = false)
        val richH = computeAnnualPosterHeight(rich)
        val sparseH = computeAnnualPosterHeight(sparse)
        assertEquals(4600, ListeningReportPosterRenderer.MAX_POSTER_HEIGHT)
        assertEquals(8200, ListeningReportPosterRenderer.MAX_ANNUAL_POSTER_HEIGHT)
        assertTrue("Rich height $richH must fit within [1920, 8200]", richH in 1920..8200)
        assertTrue("Sparse height $sparseH must fit within [1920, 8200]", sparseH in 1920..8200)
        assertTrue("Uncapped rich content ${annualPosterContentHeight(rich)} must be <= 8200", annualPosterContentHeight(rich) <= 8200f)
        assertTrue("Rich poster ($richH) must be taller than sparse ($sparseH)", richH > sparseH)
        assertEquals(richH, computePosterHeight(rich))

        val noMoments = rich.copy(
            firstTrackOfYear = null,
            busiestDay = null,
            latestNightMoment = null,
            singleDayObsession = null
        )
        assertTrue(computeAnnualPosterHeight(noMoments) < richH)
        val noSeasons = rich.copy(seasonalTracks = emptyList())
        assertTrue(computeAnnualPosterHeight(noSeasons) < richH)
    }

    @Test
    fun posterEditionTagReturnsAnnualPopForYearAndPreservesQrConstants() {
        val yearReport = annualReport(rich = true)
        val todayReport = yearReport.copy(period = ListeningReportPeriod.TODAY)
        val monthReport = yearReport.copy(period = ListeningReportPeriod.MONTH)

        assertEquals("annual_pop", ListeningReportPosterRenderer.posterEditionTag(yearReport, ReportPosterTheme.GLACIER))
        assertEquals("annual_pop", ListeningReportPosterRenderer.posterEditionTag(yearReport, ReportPosterTheme.PAPER))
        assertEquals("today_paper", ListeningReportPosterRenderer.posterEditionTag(todayReport, ReportPosterTheme.PAPER))
        assertEquals("month_glacier", ListeningReportPosterRenderer.posterEditionTag(monthReport, ReportPosterTheme.GLACIER))

        // Preserve existing constants for backward compatibility
        assertEquals("轻雪音乐 · LX Pure", ListeningReportPosterRenderer.PROJECT_BRAND_TITLE)
        assertTrue(ListeningReportPosterRenderer.PROJECT_TAGLINE.isNotBlank())
        assertEquals("github.com/4everwrf/lx-pure/releases", ListeningReportPosterRenderer.PROJECT_DOWNLOAD_DISPLAY_URL)
        assertEquals("扫码获取下载", ListeningReportPosterRenderer.PROJECT_QR_CAPTION)
    }

    @Test
    fun annualLeadArtistShareSumsAllTopArtistsAndHandlesEmpty() {
        val sevenArtists = (1..7).map { i ->
            RankedArtistStat("歌手$i", 10, 1_000L, 1, "曲目$i", null)
        }
        val report = annualReport(rich = true).copy(
            totalListenedMs = 5_000L,
            topArtists = sevenArtists,
            festivalLineupArtists = emptyList()
        )
        assertEquals(1000f / 7000f * 100f, annualLeadArtistSharePct(report), 1e-4f)
        assertEquals(10f, annualLeadArtistSharePct(report.copy(totalListenedMs = 10_000L)), 1e-4f)
        assertEquals(0f, annualLeadArtistSharePct(report.copy(topArtists = emptyList())), 0f)

        // Multi-artist duet overlap: festivalLineupArtists sum > totalListenedMs must govern denominator (iOS parity)
        val tenArtists = (1..10).map { i ->
            RankedArtistStat("歌手$i", 10, if (i == 1) 2_400_000L else 1_400_000L, 2, "曲目$i", null)
        }
        val duetReport = annualReport(rich = false).copy(
            totalListenedMs = 10_000_000L,
            topArtists = tenArtists.take(5),
            festivalLineupArtists = tenArtists
        )
        val expectedShare = 2_400_000f / 15_000_000f * 100f // 16.0% (< 20%, must NOT trigger DEVOTED)
        assertEquals(expectedShare, annualLeadArtistSharePct(duetReport), 1e-4f)
        assertTrue(buildAnnualAwards(duetReport).none { it.tag == "DEVOTED" })

        val devotedReport = duetReport.copy(
            totalListenedMs = 8_000_000L,
            topArtists = listOf(RankedArtistStat("周杰伦", 30, 3_000_000L, 5, "晴天", null)),
            festivalLineupArtists = listOf(RankedArtistStat("周杰伦", 30, 3_000_000L, 5, "晴天", null))
        )
        val devotedAwards = buildAnnualAwards(devotedReport)
        assertTrue(devotedAwards.any { it.tag == "DEVOTED" && it.subtitle.contains("37.5%") })
    }

    @Test
    fun annualAwardsBoundaryThresholdsAndCompletionTruncationMatchIos() {
        // Non-integer 20/30 = 66.67% → truncated to "66%" on both Android and iOS
        val completionReport = annualReport(rich = false).copy(
            totalPlayCount = 30,
            completedTrackPlays = 20,
            uniqueTrackCount = 10,
            longestStreakDays = 3,
            favoritesCount = 0,
            downloadsCount = 0,
            topArtists = emptyList(),
            festivalLineupArtists = emptyList()
        )
        val compAwards = buildAnnualAwards(completionReport)
        assertEquals("COMPLETION", compAwards[0].tag)
        assertEquals("66% 播放从头听到尾", compAwards[0].subtitle)
        assertEquals("1 rule + 1 fallback guarantees 2 badges", 2, compAwards.size)
        assertEquals("REPLAY", compAwards[1].tag)

        // Strict negative boundaries: obsession == 4, busyDay == 3_599_999ms, night at 23:30, downloads == 5 alone
        val edgeReport = annualReport(rich = false).copy(
            totalPlayCount = 10,
            completedTrackPlays = 10,
            uniqueTrackCount = 99,
            longestStreakDays = 6,
            favoritesCount = 0,
            downloadsCount = 5,
            singleDayObsession = AnnualMomentItem(track(1), 1000L, "2026-03-09", 10, 0, 4L, 16),
            busiestDay = AnnualMomentItem(track(1), 1000L, "2026-08-14", 10, 0, 3_599_999L, 10),
            latestNightMoment = AnnualMomentItem(track(1), 1000L, "2026-11-02", 23, 30, 200_000L, 0)
        )
        val edgeAwards = buildAnnualAwards(edgeReport)
        assertTrue(edgeAwards.none { it.tag == "LOOP KING" || it.tag == "PEAK DAY" || it.tag == "NIGHT OWL" || it.tag == "EXPLORER" || it.tag == "STREAK" || it.tag == "COMPLETION" })
        assertEquals("CURATOR", edgeAwards.first().tag)
        assertEquals(2, edgeAwards.size)
    }

    @Test
    fun annualMomentsExactMidnightAndTieBreakersMatchIos() {
        val zone = java.time.ZoneId.of("Asia/Shanghai")
        fun ev(id: Long, trackId: String, y: Int, m: Int, d: Int, h: Int, min: Int, ms: Long, zeroStart: Boolean = false): ListeningEvent {
            val epoch = if (zeroStart) 0L else java.time.ZonedDateTime.of(y, m, d, h, min, 0, 0, zone).toInstant().toEpochMilli()
            return ListeningEvent(
                id = id,
                trackId = trackId,
                title = "曲$trackId",
                artist = "歌手$trackId",
                sourceCode = "wy",
                durationMs = 240_000L,
                listenedMs = ms,
                startedAt = epoch,
                dayKey = String.format(java.util.Locale.US, "%04d-%02d-%02d", y, m, d),
                monthKey = String.format(java.util.Locale.US, "%04d-%02d", y, m),
                year = y,
                hourOfDay = h
            )
        }
        val nowMs = java.time.ZonedDateTime.of(2026, 12, 29, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
        val events = listOf(
            // startedAt == 0 ignored by firstTrackOfYear
            ev(1, "t_zero", 2026, 1, 1, 0, 1, 180_000L, zeroStart = true),
            // Exact midnight 00:00 (score 1440) beats 23:59 (score 1439)
            ev(2, "t_2359", 2026, 5, 1, 23, 59, 200_000L),
            ev(3, "t_0000", 2026, 5, 2, 0, 0, 180_000L),
            // busiestDay tie on ms (400_000) & event count (2): earlier dayKey 2026-06-01 wins over 2026-06-02
            ev(4, "t_b1", 2026, 6, 2, 12, 0, 200_000L),
            ev(5, "t_b2", 2026, 6, 2, 13, 0, 200_000L),
            ev(6, "t_a1", 2026, 6, 1, 12, 0, 200_000L),
            ev(7, "t_a2", 2026, 6, 1, 13, 0, 200_000L)
        )
        val built = ListeningReportBuilder.build(ListeningReportPeriod.YEAR, events, nowEpochMs = nowMs, zoneId = zone)
        assertEquals("t_2359", built.firstTrackOfYear?.track?.id)
        assertEquals("t_0000", built.latestNightMoment?.track?.id)
        assertEquals("2026-06-01", built.busiestDay?.dayKey)
    }

    @Test
    fun annualPosterWorstCaseGeometryHasHeadroomForThreeLineGuestsAndQuote() {
        // 3 lines of Special Guests (lineStep 44f + 54f header + 14f bottom clearance = 200f)
        assertTrue(com.lxpure.music.ui.report.AnnualPosterLayout.FEST_SPECIAL_GUESTS >= 200f)
        // 3 lines of 45px closing quote at 1.42x spacing (~205px)
        assertTrue(com.lxpure.music.ui.report.AnnualPosterLayout.EPILOGUE_QUOTE >= 215f)
        assertTrue(annualPosterContentHeight(annualReport(rich = true)) <= ListeningReportPosterRenderer.MAX_ANNUAL_POSTER_HEIGHT)
    }
}
