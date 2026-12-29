import Foundation
import XCTest
@testable import LXPure

final class AnnualReportRedesignTests: XCTestCase {

    private let shanghaiTimeZone = TimeZone(identifier: "Asia/Shanghai")!

    // MARK: - Helpers

    private func epochAt(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int = 0
    ) -> Int64 {
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = shanghaiTimeZone
        var comps = DateComponents()
        comps.year = year
        comps.month = month
        comps.day = day
        comps.hour = hour
        comps.minute = minute
        comps.second = 0
        let date = cal.date(from: comps)!
        return Int64((date.timeIntervalSince1970 * 1000.0).rounded())
    }

    private func makeTrack(
        id: String,
        title: String? = nil,
        artist: String? = nil,
        source: MusicSource = .wy,
        durationMs: Int64 = 210_000,
        coverUrl: String? = "DEFAULT_COVER"
    ) -> Track {
        let resolvedCover = (coverUrl == "DEFAULT_COVER") ? "https://example.com/\(id).jpg" : coverUrl
        return Track(
            id: id,
            title: title ?? "Track \(id)",
            artist: artist ?? "Artist \(id)",
            album: "Album \(id)",
            source: source,
            songmid: id,
            durationMs: durationMs,
            coverUrl: resolvedCover
        )
    }

    private func makeEvent(
        trackId: String,
        title: String? = nil,
        artist: String? = nil,
        sourceCode: String = "wy",
        durationMs: Int64 = 210_000,
        listenedMs: Int64 = 180_000,
        year: Int = 2026,
        month: Int = 6,
        day: Int = 15,
        hour: Int = 14,
        minute: Int = 0,
        coverUrl: String? = "DEFAULT_COVER"
    ) -> ListeningEvent {
        let startedAt = epochAt(year: year, month: month, day: day, hour: hour, minute: minute)
        let dayKey = String(format: "%04d-%02d-%02d", year, month, day)
        let monthKey = String(format: "%04d-%02d", year, month)
        let resolvedCover = (coverUrl == "DEFAULT_COVER") ? "https://example.com/\(trackId).jpg" : coverUrl
        return ListeningEvent(
            trackId: trackId,
            title: title ?? "Title \(trackId)",
            artist: artist ?? "Artist \(trackId)",
            album: "Album",
            coverUrl: resolvedCover,
            sourceCode: sourceCode,
            durationMs: durationMs,
            listenedMs: listenedMs,
            startedAt: startedAt,
            dayKey: dayKey,
            monthKey: monthKey,
            year: year,
            hourOfDay: hour
        )
    }

    private func makeReport(
        year: Int = 2026,
        totalListenedMs: Int64 = 0,
        totalPlayCount: Int = 0,
        uniqueTrackCount: Int = 0,
        uniqueArtistCount: Int = 0,
        activeDays: Int = 0,
        longestStreakDays: Int = 0,
        topTracks: [RankedTrackStat] = [],
        topArtists: [RankedArtistStat] = [],
        platformShares: [PlatformShareStat] = [],
        favoritesCount: Int = 0,
        playlistsCount: Int = 0,
        totalPlaylistTracksCount: Int = 0,
        downloadsCount: Int = 0,
        completedTrackPlays: Int = 0,
        repeatPlayCount: Int = 0,
        hasPreciseHourlyData: Bool = true,
        hourlyMinutes: [Int] = Array(repeating: 0, count: 24),
        peakHour: Int? = nil,
        firstTrackOfYear: AnnualMomentItem? = nil,
        busiestDay: AnnualMomentItem? = nil,
        latestNightMoment: AnnualMomentItem? = nil,
        singleDayObsession: AnnualMomentItem? = nil,
        seasonalTracks: [SeasonalTrackStat] = [],
        festivalLineupArtists: [RankedArtistStat] = []
    ) -> ListeningReport {
        ListeningReport(
            period: .year,
            periodLabel: "\(year) 年度",
            year: year,
            isEstimatedFromLegacy: false,
            hasData: true,
            hasPreciseHourlyData: hasPreciseHourlyData,
            totalListenedMs: totalListenedMs,
            totalPlayCount: totalPlayCount,
            uniqueTrackCount: uniqueTrackCount,
            uniqueArtistCount: uniqueArtistCount,
            activeDays: activeDays,
            longestStreakDays: longestStreakDays,
            topTracks: topTracks,
            topArtists: topArtists,
            hourlyMinutes: hourlyMinutes,
            peakHour: peakHour,
            peakHourLabel: nil,
            lateNightTrack: nil,
            monthlyMinutes: Array(repeating: 0, count: 12),
            peakMonth: nil,
            platformShares: platformShares,
            favoritesCount: favoritesCount,
            playlistsCount: playlistsCount,
            totalPlaylistTracksCount: totalPlaylistTracksCount,
            downloadsCount: downloadsCount,
            persona: MusicPersona(title: "夜航者", subtitle: "副标题", tags: [], accentHex: 0xFFD23F),
            completedTrackPlays: completedTrackPlays,
            repeatPlayCount: repeatPlayCount,
            firstTrackOfYear: firstTrackOfYear,
            busiestDay: busiestDay,
            latestNightMoment: latestNightMoment,
            singleDayObsession: singleDayObsession,
            seasonalTracks: seasonalTracks,
            festivalLineupArtists: festivalLineupArtists
        )
    }

    private func calendar2026(keys: [String], todayMonth: Int = 12, todayDay: Int = 31) -> [AnnualMonthCalendar] {
        AnnualReportLogic.buildAnnualCalendar(
            year: 2026,
            activeDayKeys: keys,
            todayYear: 2026,
            todayMonth: todayMonth,
            todayDay: todayDay
        )
    }

    // MARK: - Viral V2 Moments: firstTrackOfYear

    func testFirstTrackOfYearPicksEarliestValidEventAndBreaksTiesByTrackId() {
        let nowEpoch = epochAt(year: 2026, month: 12, day: 28, hour: 12)
        let tiedEarlyB = makeEvent(
            trackId: "wy_b",
            title: "晨光B",
            listenedMs: 120_000,
            year: 2026, month: 1, day: 1, hour: 9, minute: 18
        )
        let tiedEarlyA = makeEvent(
            trackId: "wy_a",
            title: "晨光A",
            listenedMs: 95_000,
            year: 2026, month: 1, day: 1, hour: 9, minute: 18
        )
        let laterEvent = makeEvent(
            trackId: "wy_c",
            title: "晚风",
            listenedMs: 240_000,
            year: 2026, month: 3, day: 5, hour: 15, minute: 30
        )
        let previousYear = makeEvent(
            trackId: "wy_2025",
            title: "去年曲目",
            listenedMs: 200_000,
            year: 2025, month: 12, day: 31, hour: 23, minute: 59
        )
        let invalidZeroEpoch = ListeningEvent(
            trackId: "wy_0",
            title: "无时间戳",
            artist: "未知",
            listenedMs: 100_000,
            startedAt: 0,
            dayKey: "2026-01-01",
            monthKey: "2026-01",
            year: 2026,
            hourOfDay: 0
        )

        let report = ListeningReportBuilder.build(
            period: .year,
            events: [laterEvent, tiedEarlyB, previousYear, invalidZeroEpoch, tiedEarlyA],
            nowEpochMs: nowEpoch,
            timeZone: shanghaiTimeZone
        )

        XCTAssertNotNil(report.firstTrackOfYear)
        XCTAssertEqual(report.firstTrackOfYear?.track.id, "wy_a")
        XCTAssertEqual(report.firstTrackOfYear?.dayKey, "2026-01-01")
        XCTAssertEqual(report.firstTrackOfYear?.hourOfDay, 9)
        XCTAssertEqual(report.firstTrackOfYear?.minuteOfHour, 18)
        XCTAssertEqual(report.firstTrackOfYear?.metricValue, 95_000)
        XCTAssertEqual(report.firstTrackOfYear?.secondaryCount, 0)

        // Legacy-only YEAR report must NOT fabricate exact moments.
        let legacyOnly = ListeningReportBuilder.build(
            period: .year,
            events: [],
            legacyHistory: [LegacyHistoryRecord(track: makeTrack(id: "wy_leg"), playCount: 10, playedAt: nowEpoch)],
            nowEpochMs: nowEpoch,
            timeZone: shanghaiTimeZone
        )
        XCTAssertNil(legacyOnly.firstTrackOfYear)
        XCTAssertNil(legacyOnly.busiestDay)
        XCTAssertNil(legacyOnly.latestNightMoment)
        XCTAssertNil(legacyOnly.singleDayObsession)

        // Non-year periods must keep annual moment fields nil.
        let monthReport = ListeningReportBuilder.build(
            period: .month,
            events: [makeEvent(trackId: "wy_dec", year: 2026, month: 12, day: 28, hour: 10)],
            nowEpochMs: nowEpoch,
            timeZone: shanghaiTimeZone
        )
        XCTAssertNil(monthReport.firstTrackOfYear)
        XCTAssertNil(monthReport.busiestDay)
        XCTAssertNil(monthReport.latestNightMoment)
        XCTAssertNil(monthReport.singleDayObsession)
    }

    // MARK: - Viral V2 Moments: busiestDay

    func testBusiestDayAggregatesTotalMsDistinctTracksAndTieBreakers() {
        let nowEpoch = epochAt(year: 2026, month: 12, day: 28, hour: 12)
        // Day A (08-14): 3 events, total 600_000ms, 2 distinct tracks (t1 x2 = 400s, t2 x1 = 200s)
        // Day B (05-10): 2 events, total 600_000ms (tie on totalMs -> Day A wins on higher eventCount)
        let events = [
            makeEvent(trackId: "wy_b1", listenedMs: 300_000, year: 2026, month: 5, day: 10, hour: 10),
            makeEvent(trackId: "wy_b2", listenedMs: 300_000, year: 2026, month: 5, day: 10, hour: 11),
            makeEvent(trackId: "wy_a1", title: "晴天", listenedMs: 200_000, year: 2026, month: 8, day: 14, hour: 14, minute: 10),
            makeEvent(trackId: "wy_a1", title: "晴天", listenedMs: 200_000, year: 2026, month: 8, day: 14, hour: 9, minute: 30),
            makeEvent(trackId: "wy_a2", title: "七里香", listenedMs: 200_000, year: 2026, month: 8, day: 14, hour: 16, minute: 0)
        ]

        let report = ListeningReportBuilder.build(
            period: .year,
            events: events,
            nowEpochMs: nowEpoch,
            timeZone: shanghaiTimeZone
        )

        XCTAssertNotNil(report.busiestDay)
        XCTAssertEqual(report.busiestDay?.dayKey, "2026-08-14")
        XCTAssertEqual(report.busiestDay?.track.id, "wy_a1")
        XCTAssertEqual(report.busiestDay?.metricValue, 600_000)
        XCTAssertEqual(report.busiestDay?.secondaryCount, 2)
        XCTAssertEqual(report.busiestDay?.epochMs, epochAt(year: 2026, month: 8, day: 14, hour: 9, minute: 30))

        // Equal totalMs AND equal eventCount breaks tie by earlier dayKey.
        let tiedDayEvents = [
            makeEvent(trackId: "wy_late", listenedMs: 300_000, year: 2026, month: 9, day: 20, hour: 12),
            makeEvent(trackId: "wy_early", listenedMs: 300_000, year: 2026, month: 4, day: 2, hour: 12)
        ]
        let tiedReport = ListeningReportBuilder.build(
            period: .year,
            events: tiedDayEvents,
            nowEpochMs: nowEpoch,
            timeZone: shanghaiTimeZone
        )
        XCTAssertEqual(tiedReport.busiestDay?.dayKey, "2026-04-02")
    }

    // MARK: - Viral V2 Moments: latestNightMoment

    func testLatestNightMomentScoresPostMidnightAbove2359AndIgnoresDaytime() {
        let nowEpoch = epochAt(year: 2026, month: 12, day: 28, hour: 12)

        // 00:00 (score 1440) must beat 23:59 (score 1439)
        let midnightReport = ListeningReportBuilder.build(
            period: .year,
            events: [
                makeEvent(trackId: "wy_2359", listenedMs: 300_000, year: 2026, month: 6, day: 1, hour: 23, minute: 59),
                makeEvent(trackId: "wy_0000", listenedMs: 60_000, year: 2026, month: 6, day: 2, hour: 0, minute: 0)
            ],
            nowEpochMs: nowEpoch,
            timeZone: shanghaiTimeZone
        )
        XCTAssertEqual(midnightReport.latestNightMoment?.track.id, "wy_0000")
        XCTAssertEqual(midnightReport.latestNightMoment?.hourOfDay, 0)
        XCTAssertEqual(midnightReport.latestNightMoment?.minuteOfHour, 0)

        // 03:42 (1662) must beat 00:15 (1455), while 05:00 and 21:59 are strictly ignored
        let deepNightReport = ListeningReportBuilder.build(
            period: .year,
            events: [
                makeEvent(trackId: "wy_0500", listenedMs: 500_000, year: 2026, month: 6, day: 3, hour: 5, minute: 0),
                makeEvent(trackId: "wy_2159", listenedMs: 500_000, year: 2026, month: 6, day: 3, hour: 21, minute: 59),
                makeEvent(trackId: "wy_0015", listenedMs: 240_000, year: 2026, month: 6, day: 3, hour: 0, minute: 15),
                makeEvent(trackId: "wy_0342", listenedMs: 180_000, year: 2026, month: 7, day: 9, hour: 3, minute: 42)
            ],
            nowEpochMs: nowEpoch,
            timeZone: shanghaiTimeZone
        )
        XCTAssertEqual(deepNightReport.latestNightMoment?.track.id, "wy_0342")
        XCTAssertEqual(deepNightReport.latestNightMoment?.dayKey, "2026-07-09")
        XCTAssertEqual(deepNightReport.latestNightMoment?.hourOfDay, 3)
        XCTAssertEqual(deepNightReport.latestNightMoment?.minuteOfHour, 42)
        XCTAssertEqual(deepNightReport.latestNightMoment?.metricValue, 180_000)

        // Tie on (hour, minute) breaks by larger safeMs, then later startedAt
        let tieNightReport = ListeningReportBuilder.build(
            period: .year,
            events: [
                makeEvent(trackId: "wy_short", listenedMs: 120_000, year: 2026, month: 7, day: 9, hour: 2, minute: 10),
                makeEvent(trackId: "wy_long_early", listenedMs: 240_000, year: 2026, month: 5, day: 1, hour: 2, minute: 10),
                makeEvent(trackId: "wy_long_late", listenedMs: 240_000, year: 2026, month: 8, day: 1, hour: 2, minute: 10)
            ],
            nowEpochMs: nowEpoch,
            timeZone: shanghaiTimeZone
        )
        XCTAssertEqual(tieNightReport.latestNightMoment?.track.id, "wy_long_late")

        // Daytime-only events produce nil
        let daytimeOnly = ListeningReportBuilder.build(
            period: .year,
            events: [
                makeEvent(trackId: "wy_day1", year: 2026, month: 6, day: 1, hour: 5, minute: 0),
                makeEvent(trackId: "wy_day2", year: 2026, month: 6, day: 1, hour: 12, minute: 30),
                makeEvent(trackId: "wy_day3", year: 2026, month: 6, day: 1, hour: 21, minute: 59)
            ],
            nowEpochMs: nowEpoch,
            timeZone: shanghaiTimeZone
        )
        XCTAssertNil(daytimeOnly.latestNightMoment)
    }

    // MARK: - Viral V2 Moments: singleDayObsession

    func testSingleDayObsessionRequiresAtLeastThreePlaysAndRanksCorrectly() {
        let nowEpoch = epochAt(year: 2026, month: 12, day: 28, hour: 12)

        // Only 2 plays of same song on one day -> nil
        let belowThreshold = ListeningReportBuilder.build(
            period: .year,
            events: [
                makeEvent(trackId: "wy_loop", listenedMs: 180_000, year: 2026, month: 4, day: 1, hour: 10),
                makeEvent(trackId: "wy_loop", listenedMs: 180_000, year: 2026, month: 4, day: 1, hour: 11),
                makeEvent(trackId: "wy_loop", listenedMs: 180_000, year: 2026, month: 4, day: 2, hour: 10)
            ],
            nowEpochMs: nowEpoch,
            timeZone: shanghaiTimeZone
        )
        XCTAssertNil(belowThreshold.singleDayObsession)

        // Two groups with 3 plays: group B has higher listenedMs (15m vs 9m) -> wins
        let events = [
            makeEvent(trackId: "wy_a", listenedMs: 180_000, year: 2026, month: 3, day: 1, hour: 10),
            makeEvent(trackId: "wy_a", listenedMs: 180_000, year: 2026, month: 3, day: 1, hour: 11),
            makeEvent(trackId: "wy_a", listenedMs: 180_000, year: 2026, month: 3, day: 1, hour: 12),
            makeEvent(trackId: "wy_b", title: "稻香", listenedMs: 300_000, year: 2026, month: 6, day: 18, hour: 14),
            makeEvent(trackId: "wy_b", title: "稻香", listenedMs: 300_000, year: 2026, month: 6, day: 18, hour: 15),
            makeEvent(trackId: "wy_b", title: "稻香", listenedMs: 300_000, year: 2026, month: 6, day: 18, hour: 16)
        ]
        let report = ListeningReportBuilder.build(
            period: .year,
            events: events,
            nowEpochMs: nowEpoch,
            timeZone: shanghaiTimeZone
        )
        XCTAssertEqual(report.singleDayObsession?.track.id, "wy_b")
        XCTAssertEqual(report.singleDayObsession?.dayKey, "2026-06-18")
        XCTAssertEqual(report.singleDayObsession?.metricValue, 3)
        XCTAssertEqual(report.singleDayObsession?.secondaryCount, 15)
    }

    // MARK: - Viral V2: seasonalTracks & festivalLineupArtists

    func testSeasonalTracksCoversActiveQuartersOmitsEmptyAndAlignsQuarterlyMinutes() {
        let nowEpoch = epochAt(year: 2026, month: 12, day: 28, hour: 12)
        // Q1 (Feb): wy_spring x2 (6m) beats wy_spring2 x1 (4m) -> total 10m
        // Q2 (Apr-Jun): EMPTY (omitted!)
        // Q3 (Aug): wy_autumn x1 (5m)
        // Q4 (Nov): legacy preLedger wy_winter x3 (3 * 200s = 600s = 10m)
        let events = [
            makeEvent(trackId: "wy_spring", title: "春风十里", listenedMs: 180_000, year: 2026, month: 2, day: 10, hour: 10),
            makeEvent(trackId: "wy_spring", title: "春风十里", listenedMs: 180_000, year: 2026, month: 2, day: 11, hour: 10),
            makeEvent(trackId: "wy_spring2", title: "小幸运", listenedMs: 240_000, year: 2026, month: 1, day: 5, hour: 10),
            makeEvent(trackId: "wy_autumn", title: "秋意浓", listenedMs: 300_000, year: 2026, month: 8, day: 20, hour: 16)
        ]
        let legacyWinter = LegacyHistoryRecord(
            track: makeTrack(id: "wy_winter", title: "冬日暖阳", durationMs: 200_000),
            playCount: 3,
            playedAt: epochAt(year: 2026, month: 11, day: 11, hour: 19)
        )

        let report = ListeningReportBuilder.build(
            period: .year,
            events: events,
            legacyHistory: [legacyWinter],
            nowEpochMs: nowEpoch,
            timeZone: shanghaiTimeZone
        )

        XCTAssertEqual(report.seasonalTracks.map(\.quarterIndex), [0, 2, 3])
        XCTAssertEqual(report.seasonalTracks[0].track.id, "wy_spring")
        XCTAssertEqual(report.seasonalTracks[0].playCount, 2)
        XCTAssertEqual(report.seasonalTracks[0].seasonTotalMinutes, report.quarterlyMinutes[0])
        XCTAssertEqual(report.seasonalTracks[1].track.id, "wy_autumn")
        XCTAssertEqual(report.seasonalTracks[1].seasonTotalMinutes, report.quarterlyMinutes[2])
        XCTAssertEqual(report.seasonalTracks[2].track.id, "wy_winter")
        XCTAssertEqual(report.seasonalTracks[2].playCount, 3)
        XCTAssertEqual(report.seasonalTracks[2].seasonTotalMinutes, report.quarterlyMinutes[3])

        // Month report must not populate seasonalTracks.
        let monthReport = ListeningReportBuilder.build(
            period: .month,
            events: [makeEvent(trackId: "wy_dec", year: 2026, month: 12, day: 28, hour: 10)],
            nowEpochMs: nowEpoch,
            timeZone: shanghaiTimeZone
        )
        XCTAssertTrue(monthReport.seasonalTracks.isEmpty)
    }

    func testFestivalLineupArtistsReturnsUpToTenWhileTopArtistsStaysFive() {
        let nowEpoch = epochAt(year: 2026, month: 12, day: 28, hour: 12)
        let events: [ListeningEvent] = (1...12).map { idx in
            makeEvent(
                trackId: "wy_t\(idx)",
                title: "Song \(idx)",
                artist: String(format: "歌手%02d", idx),
                listenedMs: Int64((13 - idx) * 60_000),
                year: 2026, month: 12, day: 28, hour: 10
            )
        }

        let yearReport = ListeningReportBuilder.build(
            period: .year,
            events: events,
            nowEpochMs: nowEpoch,
            timeZone: shanghaiTimeZone
        )
        XCTAssertEqual(yearReport.topArtists.count, 5)
        XCTAssertEqual(yearReport.festivalLineupArtists.count, 10)
        XCTAssertEqual(yearReport.festivalLineupArtists.first?.name, "歌手01")
        XCTAssertEqual(yearReport.festivalLineupArtists.last?.name, "歌手10")
        XCTAssertEqual(Array(yearReport.festivalLineupArtists.prefix(5)), yearReport.topArtists)

        let todayReport = ListeningReportBuilder.build(
            period: .today,
            events: events,
            nowEpochMs: nowEpoch,
            timeZone: shanghaiTimeZone
        )
        XCTAssertEqual(todayReport.topArtists.count, 5)
        XCTAssertTrue(todayReport.festivalLineupArtists.isEmpty)
    }

    // MARK: - Viral V2: Annual Awards Sticker Wall (Contract §2.3)

    func testBuildAnnualAwardsPriorityAndCapAtFour() {
        let track = makeTrack(id: "wy_1", title: "晴天", artist: "周杰伦")
        let obsession = AnnualMomentItem(track: track, epochMs: 1_000, dayKey: "2026-06-18", hourOfDay: 14, minuteOfHour: 0, metricValue: 12, secondaryCount: 40)
        let night = AnnualMomentItem(track: track, epochMs: 2_000, dayKey: "2026-07-09", hourOfDay: 3, minuteOfHour: 42, metricValue: 180_000)
        let busy = AnnualMomentItem(track: track, epochMs: 3_000, dayKey: "2026-08-14", hourOfDay: 9, minuteOfHour: 0, metricValue: 5_400_000, secondaryCount: 20)
        let report = makeReport(
            totalListenedMs: 10_000_000,
            totalPlayCount: 200,
            uniqueTrackCount: 150,
            uniqueArtistCount: 40,
            activeDays: 90,
            longestStreakDays: 14,
            topArtists: [RankedArtistStat(name: "周杰伦", playCount: 80, listenedMs: 4_000_000, distinctTracks: 20, topTrackTitle: "晴天", coverUrl: nil)],
            platformShares: [
                PlatformShareStat(sourceCode: "wy", label: "网易云音乐", count: 100, ratio: 0.5),
                PlatformShareStat(sourceCode: "tx", label: "QQ音乐", count: 100, ratio: 0.5)
            ],
            favoritesCount: 50,
            playlistsCount: 5,
            downloadsCount: 10,
            completedTrackPlays: 180,
            busiestDay: busy,
            latestNightMoment: night,
            singleDayObsession: obsession
        )

        let awards = AnnualReportLogic.buildAnnualAwards(for: report)
        XCTAssertEqual(awards.count, 4)
        XCTAssertEqual(awards.map(\.tag), ["LOOP KING", "NIGHT OWL", "STREAK", "PEAK DAY"])
        XCTAssertEqual(awards.map(\.accentSlot), [0, 1, 2, 3])
        XCTAssertEqual(awards[0].title, "单日魔怔循环王")
        XCTAssertEqual(awards[0].subtitle, "06.18 一天循环《晴天》12 遍")
        XCTAssertEqual(awards[1].title, "凌晨守夜人")
        XCTAssertEqual(awards[1].subtitle, "最晚 03:42 还在听《晴天》")
        XCTAssertEqual(awards[2].title, "全年不断电")
        XCTAssertEqual(awards[3].title, "超级听歌日")
        XCTAssertEqual(awards[3].subtitle, "08.14 单日狂听 1.5 小时")
    }

    func testBuildAnnualAwardsRemainingRulesAndFallbacks() {
        // Test rules 5..9 (EXPLORER 1000+, DEVOTED, CROSS-SOURCE, COMPLETION)
        let reportMid = makeReport(
            totalListenedMs: 10_000_000,
            totalPlayCount: 40,
            uniqueTrackCount: 1200,
            uniqueArtistCount: 25,
            activeDays: 12,
            longestStreakDays: 3,
            topArtists: [RankedArtistStat(name: "陈奕迅", playCount: 15, listenedMs: 2_840_000, distinctTracks: 10, topTrackTitle: "十年", coverUrl: nil)],
            platformShares: [
                PlatformShareStat(sourceCode: "wy", label: "网易云音乐", count: 25, ratio: 0.625),
                PlatformShareStat(sourceCode: "tx", label: "QQ音乐", count: 15, ratio: 0.375)
            ],
            completedTrackPlays: 30
        )
        let midAwards = AnnualReportLogic.buildAnnualAwards(for: reportMid)
        XCTAssertEqual(midAwards.map(\.tag), ["EXPLORER", "DEVOTED", "CROSS-SOURCE", "COMPLETION"])
        XCTAssertEqual(midAwards[0].title, "千曲漫游者")
        XCTAssertEqual(midAwards[1].subtitle, "陈奕迅 占你 28.4% 年度时长")
        XCTAssertEqual(midAwards[2].title, "多源拾音猎人")
        XCTAssertEqual(midAwards[3].subtitle, "75% 播放从头听到尾")

        // Test rule 5 (<1000 -> 百曲漫游者) + rule 9 (CURATOR)
        let curatorReport = makeReport(
            uniqueTrackCount: 120,
            favoritesCount: 25,
            playlistsCount: 4
        )
        let curatorAwards = AnnualReportLogic.buildAnnualAwards(for: curatorReport)
        XCTAssertEqual(curatorAwards.map(\.tag), ["EXPLORER", "CURATOR"])
        XCTAssertEqual(curatorAwards[0].title, "百曲漫游者")
        XCTAssertEqual(curatorAwards[1].title, "私人黑胶馆长")

        // Sparse report: 0 matched rules -> guaranteed 2 fallback badges
        let sparseReport = makeReport(
            year: 2026,
            totalPlayCount: 5,
            uniqueTrackCount: 4,
            uniqueArtistCount: 3,
            activeDays: 2,
            longestStreakDays: 2
        )
        let fallbackAwards = AnnualReportLogic.buildAnnualAwards(for: sparseReport)
        XCTAssertEqual(fallbackAwards.count, 2)
        XCTAssertEqual(fallbackAwards.map(\.tag), ["REPLAY", "LX PURE"])
        XCTAssertEqual(fallbackAwards[0].title, "年度听觉旅人")
        XCTAssertEqual(fallbackAwards[1].title, "轻雪同行者")
        XCTAssertTrue(fallbackAwards[1].subtitle.contains("2026"))

        // 23:30 latest night does NOT trigger NIGHT OWL (requires hour in 0...4)
        let lateEvening = AnnualMomentItem(
            track: makeTrack(id: "wy_ev"),
            epochMs: 1_000,
            dayKey: "2026-06-01",
            hourOfDay: 23,
            minuteOfHour: 30,
            metricValue: 180_000
        )
        let eveningAwards = AnnualReportLogic.buildAnnualAwards(for: makeReport(latestNightMoment: lateEvening))
        XCTAssertFalse(eveningAwards.contains(where: { $0.tag == "NIGHT OWL" }))
    }

    // MARK: - Date & Time Helpers

    func testDateAndTimeFormattingHelpers() {
        XCTAssertEqual(AnnualReportLogic.formatMonthDay("2026-08-14"), "08.14")
        XCTAssertEqual(AnnualReportLogic.formatMonthDay("2026-01-05"), "01.05")
        XCTAssertEqual(AnnualReportLogic.formatMonthDay("bad"), "bad")

        XCTAssertEqual(AnnualReportLogic.formatTimeHm(hour: 3, minute: 5), "03:05")
        XCTAssertEqual(AnnualReportLogic.formatTimeHm(hour: 23, minute: 59), "23:59")
        XCTAssertEqual(AnnualReportLogic.formatTimeHm(hour: -1, minute: 99), "00:59")

        // 2026-08-14 is Friday; 2026-01-01 is Thursday; 2026-06-01 is Monday
        let friEpoch = epochAt(year: 2026, month: 8, day: 14, hour: 12)
        XCTAssertEqual(AnnualReportLogic.formatWeekdayCn(epochMs: friEpoch, dayKey: "2026-08-14", timeZone: shanghaiTimeZone), "周五")
        XCTAssertEqual(AnnualReportLogic.formatWeekdayCn(epochMs: 0, dayKey: "2026-01-01", timeZone: shanghaiTimeZone), "周四")
        XCTAssertEqual(AnnualReportLogic.formatWeekdayCn(epochMs: 0, dayKey: "2026-06-01", timeZone: shanghaiTimeZone), "周一")
    }

    // MARK: - Calendar: structure

    func testCalendarHasTwelveMonthsWithMondayFirstLeadingBlanks() {
        let months = calendar2026(keys: [])
        XCTAssertEqual(months.count, 12)
        XCTAssertEqual(months.map(\.month), Array(1...12))

        // 2026-01-01 is a Thursday → Monday-first offset 3.
        XCTAssertEqual(months[0].leadingBlanks, 3)
        // 2026-02-01 Sunday → 6; 2026-06-01 Monday → 0; 2026-03-01 Sunday → 6.
        XCTAssertEqual(months[1].leadingBlanks, 6)
        XCTAssertEqual(months[2].leadingBlanks, 6)
        XCTAssertEqual(months[5].leadingBlanks, 0)
        // 2026-12-01 Tuesday → 1.
        XCTAssertEqual(months[11].leadingBlanks, 1)

        XCTAssertEqual(months[0].days.count, 31)
        XCTAssertEqual(months[1].days.count, 28)
        XCTAssertEqual(months[3].days.count, 30)
        XCTAssertEqual(months.reduce(0) { $0 + $1.days.count }, 365)
        XCTAssertTrue(months.allSatisfy { (0...6).contains($0.leadingBlanks) })
    }

    func testCalendarLeapYearFebruaryHas29Days() {
        let months = AnnualReportLogic.buildAnnualCalendar(
            year: 2024,
            activeDayKeys: ["2024-02-29"],
            todayYear: 2026,
            todayMonth: 1,
            todayDay: 1
        )
        XCTAssertEqual(months[1].days.count, 29)
        XCTAssertEqual(months[1].days[28], .active)
        XCTAssertEqual(months[1].activeCount, 1)
        XCTAssertEqual(months.reduce(0) { $0 + $1.days.count }, 366)
        XCTAssertEqual(months[0].leadingBlanks, 0)
        XCTAssertEqual(months[1].leadingBlanks, 3)
        XCTAssertFalse(months.contains { $0.days.contains(.future) })

        let nonLeap = calendar2026(keys: ["2026-02-29"])
        XCTAssertEqual(nonLeap[1].days.count, 28)
        XCTAssertEqual(nonLeap[1].activeCount, 0)
    }

    func testCalendarDateOverloadUsesInjectedTimeZone() {
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = TimeZone(secondsFromGMT: 0) ?? TimeZone.current
        var comps = DateComponents()
        comps.year = 2026
        comps.month = 3
        comps.day = 1
        comps.hour = 0
        guard let instant = utc.date(from: comps),
              let la = TimeZone(identifier: "America/Los_Angeles") else {
            XCTFail("Failed to build test instant")
            return
        }
        let months = AnnualReportLogic.buildAnnualCalendar(
            year: 2026,
            activeDayKeys: [],
            today: instant,
            timeZone: la
        )
        XCTAssertEqual(months[1].days[27], .inactive)
        XCTAssertEqual(months[2].days[0], .future)
    }

    // MARK: - Calendar: states

    func testCalendarActiveInactiveAndFutureRelativeToToday() {
        let months = calendar2026(
            keys: ["2026-01-01", "2026-01-15", "2026-06-10", "2026-06-11", "2026-06-20"],
            todayMonth: 6,
            todayDay: 15
        )
        XCTAssertEqual(months[0].days[0], .active)
        XCTAssertEqual(months[0].days[1], .inactive)
        XCTAssertEqual(months[0].days[14], .active)
        XCTAssertEqual(months[0].activeCount, 2)

        XCTAssertEqual(months[5].days[9], .active)
        XCTAssertEqual(months[5].days[10], .active)
        XCTAssertEqual(months[5].days[14], .inactive)
        XCTAssertEqual(months[5].days[15], .future)
        // FUTURE wins over ACTIVE
        XCTAssertEqual(months[5].days[19], .future)
        XCTAssertEqual(months[5].activeCount, 2)

        XCTAssertTrue(months[6].days.allSatisfy { $0 == .future })
        XCTAssertTrue(months[11].days.allSatisfy { $0 == .future })
        XCTAssertEqual(months[11].activeCount, 0)
        XCTAssertFalse(months[4].days.contains(.future))
    }

    func testCalendarWholeYearIsFutureWhenYearAfterToday() {
        let months = AnnualReportLogic.buildAnnualCalendar(
            year: 2027,
            activeDayKeys: ["2027-01-01", "2027-05-05"],
            todayYear: 2026,
            todayMonth: 12,
            todayDay: 29
        )
        XCTAssertEqual(months.count, 12)
        XCTAssertTrue(months.allSatisfy { month in month.days.allSatisfy { $0 == .future } })
        XCTAssertEqual(months.reduce(0) { $0 + $1.activeCount }, 0)
    }

    func testCalendarIgnoresInvalidForeignAndDuplicateKeys() {
        let keys = [
            "2026-03-05",
            "2026-03-05",
            " 2026-03-06 ",
            "2026-03-07\n",
            "2025-03-07",
            "2027-03-08",
            "2026-3-9",
            "2026/03/10",
            "2026-13-01",
            "2026-04-31",
            "2026-00-10",
            "2026-03-00",
            "abcd-ef-gh",
            "",
            "2026-03-1x",
            "２０２６-03-11",
            "2026-03-120"
        ]
        let months = calendar2026(keys: keys)
        XCTAssertEqual(months[2].activeCount, 1)
        XCTAssertEqual(months[2].days[4], .active)
        XCTAssertEqual(months[2].days[5], .inactive)
        XCTAssertEqual(months.reduce(0) { $0 + $1.activeCount }, 1)
        XCTAssertNil(AnnualReportLogic.parseDayKey(" 2026-03-06 ", expectedYear: 2026))
        XCTAssertNotNil(AnnualReportLogic.parseDayKey("2026-03-06", expectedYear: 2026))
    }

    // MARK: - Number formatting & Active rate

    func testFormatAnnualCountUsesFixedThousandsGrouping() {
        XCTAssertEqual(AnnualReportLogic.formatAnnualCount(0), "0")
        XCTAssertEqual(AnnualReportLogic.formatAnnualCount(7), "7")
        XCTAssertEqual(AnnualReportLogic.formatAnnualCount(999), "999")
        XCTAssertEqual(AnnualReportLogic.formatAnnualCount(1000), "1,000")
        XCTAssertEqual(AnnualReportLogic.formatAnnualCount(8412), "8,412")
        XCTAssertEqual(AnnualReportLogic.formatAnnualCount(123456), "123,456")
        XCTAssertEqual(AnnualReportLogic.formatAnnualCount(1234567), "1,234,567")
        XCTAssertEqual(AnnualReportLogic.formatAnnualCount(-1234), "-1,234")
        XCTAssertEqual(AnnualReportLogic.formatAnnualCount(-12), "-12")
        XCTAssertFalse(AnnualReportLogic.formatAnnualCount(Int.min).isEmpty)
    }

    func testActiveRateUsesDaysInYearAndTruncatedIntegerPercent() {
        XCTAssertEqual(AnnualReportLogic.daysInYear(2026), 365)
        XCTAssertEqual(AnnualReportLogic.daysInYear(2024), 366)
        XCTAssertEqual(AnnualReportLogic.daysInYear(1900), 365)
        XCTAssertEqual(AnnualReportLogic.daysInYear(2000), 366)
        XCTAssertEqual(AnnualReportLogic.activeRatePercentText(activeDays: 252, year: 2026), "69%")
        XCTAssertEqual(AnnualReportLogic.activeRatePercentText(activeDays: 254, year: 2026), "69%")
        XCTAssertEqual(AnnualReportLogic.activeRatePercentText(activeDays: 364, year: 2026), "99%")
        XCTAssertEqual(AnnualReportLogic.activeRatePercentText(activeDays: 365, year: 2026), "100%")
        XCTAssertEqual(AnnualReportLogic.activeRatePercentText(activeDays: 0, year: 2026), "0%")
        XCTAssertEqual(AnnualReportLogic.activeRatePercentText(activeDays: 999, year: 2026), "100%")
        XCTAssertEqual(AnnualReportLogic.activeRate(activeDays: -3, year: 2026), 0.0)
        XCTAssertEqual(AnnualReportLogic.activeRate(activeDays: 183, year: 2024), 0.5, accuracy: 1e-9)
    }

    // MARK: - POP Yearbook V2: 8 Bands, Palettes, Chrome & High-Contrast Checks

    func testPopStyleEditionTagAndLightChrome() {
        XCTAssertEqual(AnnualReportStyle.allCases, [.pop])
        XCTAssertEqual(AnnualReportStyle.pop.id, "pop")
        XCTAssertEqual(AnnualReportStyle.pop.label, "撞色年鉴")
        XCTAssertEqual(AnnualReportStyle.pop.editionTag, "annual_pop")
        XCTAssertEqual(AnnualReportStyle(rawValue: "pop"), .pop)
        XCTAssertNil(AnnualReportStyle(rawValue: "noir"))

        let chrome = AnnualReportLogic.resolveAnnualChrome(.pop)
        XCTAssertEqual(chrome.bgHex, 0xFFD23F)
        XCTAssertEqual(chrome.inkHex, 0x111111)
        XCTAssertTrue(chrome.isLight)
    }

    func testPopYearbookEightBandPalettesAndContrast() {
        XCTAssertEqual(
            AnnualBand.allCases,
            [.pass, .moments, .calendar, .seasons, .song, .festival, .awards, .epilogue]
        )
        XCTAssertEqual(AnnualBand.allCases.count, 8)

        XCTAssertEqual(AnnualReportSkin.palette(for: .pop, band: .pass), AnnualBandPalette(bgHex: 0xFFD23F, inkHex: 0x111111, subHex: 0x3A3000, accentHex: 0xFF4B2B, accent2Hex: 0x2340FF))
        XCTAssertEqual(AnnualReportSkin.palette(for: .pop, band: .moments), AnnualBandPalette(bgHex: 0xFF5FA2, inkHex: 0xFFFFFF, subHex: 0xFFE3EF, accentHex: 0x111111, accent2Hex: 0xFFD23F))
        XCTAssertEqual(AnnualReportSkin.palette(for: .pop, band: .calendar), AnnualBandPalette(bgHex: 0x111111, inkHex: 0xFFFFFF, subHex: 0xB5B5B5, accentHex: 0x3DDC97, accent2Hex: 0xFFD23F))
        XCTAssertEqual(AnnualReportSkin.palette(for: .pop, band: .seasons), AnnualBandPalette(bgHex: 0x2340FF, inkHex: 0xFFFFFF, subHex: 0xDCE2FF, accentHex: 0xFF5FA2, accent2Hex: 0xFFD23F))
        XCTAssertEqual(AnnualReportSkin.palette(for: .pop, band: .song), AnnualBandPalette(bgHex: 0xFF4B2B, inkHex: 0xFFFFFF, subHex: 0xFFE1D9, accentHex: 0x111111, accent2Hex: 0xFFD23F))
        XCTAssertEqual(AnnualReportSkin.palette(for: .pop, band: .festival), AnnualBandPalette(bgHex: 0x3DDC97, inkHex: 0x111111, subHex: 0x1F4D3A, accentHex: 0x111111, accent2Hex: 0x2340FF))
        XCTAssertEqual(AnnualReportSkin.palette(for: .pop, band: .awards), AnnualBandPalette(bgHex: 0xFFF4E0, inkHex: 0x111111, subHex: 0x5A5146, accentHex: 0xFF4B2B, accent2Hex: 0x2340FF))
        XCTAssertEqual(AnnualReportSkin.palette(for: .pop, band: .epilogue), AnnualBandPalette(bgHex: 0xFFD23F, inkHex: 0x111111, subHex: 0x3A3000, accentHex: 0xFF4B2B, accent2Hex: 0x2340FF))

        for band in AnnualBand.allCases {
            let p = AnnualReportSkin.palette(for: .pop, band: band)
            XCTAssertNotEqual(p.bgHex, p.inkHex, "\(band)")
            XCTAssertNotEqual(
                AnnualReportLogic.isLightColor(hex: p.bgHex),
                AnnualReportLogic.isLightColor(hex: p.inkHex),
                "\(band) ink contrast"
            )
        }

        // All 4 award sticker slots must pass WCAG AA (>= 4.5:1) ink contrast on their sticker background.
        func wcagLuminance(_ hex: UInt32) -> Double {
            func ch(_ v: Double) -> Double {
                let s = v / 255.0
                return s <= 0.03928 ? s / 12.92 : pow((s + 0.055) / 1.055, 2.4)
            }
            let r = ch(Double((hex >> 16) & 0xFF))
            let g = ch(Double((hex >> 8) & 0xFF))
            let b = ch(Double(hex & 0xFF))
            return 0.2126 * r + 0.7152 * g + 0.0722 * b
        }
        for slot in 0..<4 {
            let sp = AnnualReportSkin.awardStickerPalette(slot: slot)
            let l1 = max(wcagLuminance(sp.bgHex), wcagLuminance(sp.inkHex))
            let l2 = min(wcagLuminance(sp.bgHex), wcagLuminance(sp.inkHex))
            let contrast = (l1 + 0.05) / (l2 + 0.05)
            XCTAssertGreaterThanOrEqual(contrast, 4.5, "sticker slot \(slot) WCAG contrast \(contrast)")
        }

        let pop = AnnualReportSkin(style: .pop)
        XCTAssertEqual(pop.ctaBgHex, 0x111111)
        XCTAssertEqual(pop.ctaInkHex, 0xFFFFFF)
        XCTAssertEqual(pop.shareStrokeHex, 0x111111)
        XCTAssertEqual(pop.calendarInactiveAlpha, 0.22, accuracy: 1e-9)
        XCTAssertEqual(pop.calendarFutureAlpha, 0.08, accuracy: 1e-9)
        XCTAssertEqual(pop.kickerPrefix(index: "03"), "// 03")
    }

    func testArtistShareDenominatorUsesAllArtists() {
        func artist(_ name: String, _ ms: Int64) -> RankedArtistStat {
            RankedArtistStat(name: name, playCount: 1, listenedMs: ms, distinctTracks: 1, topTrackTitle: "", coverUrl: nil)
        }
        let artists = (1...7).map { artist("A\($0)", 1_000) }
        let report = makeReport(totalListenedMs: 5_000, topArtists: artists)
        XCTAssertEqual(AnnualReportLogic.artistShareTotalMs(for: report), 7_000)
        XCTAssertEqual(AnnualReportLogic.artistShareTotalMs(for: makeReport()), 1)
    }

    // MARK: - Regression guard: legacy AnnualCopyHelper API stays intact

    func testLegacyAnnualCopyHelperStillAvailable() {
        XCTAssertEqual(AnnualCopyHelper.formatQuarterMinutes(0), "0m")
        XCTAssertEqual(AnnualCopyHelper.formatQuarterMinutes(90), "1.5h")
        XCTAssertEqual(AnnualCopyHelper.sharePercentText(96, total: 1000), "9.6%")
        XCTAssertEqual(AnnualCopyHelper.sharePercentText(5, total: 0), "0.0%")
        XCTAssertEqual(AnnualCopyHelper.peakMonthMinutes(for: makeReport()), 0)
        XCTAssertFalse(AnnualCopyHelper.timeMetaphor(for: makeReport()).isEmpty)
    }

    func testReviewParityCompletionTruncationWeekdayPrecedenceAndBoundaries() {
        // 20/30 = 66.67% → truncated to "66%" (matches Android)
        let compReport = makeReport(
            totalPlayCount: 30,
            uniqueTrackCount: 10,
            longestStreakDays: 3,
            completedTrackPlays: 20
        )
        let compAwards = AnnualReportLogic.buildAnnualAwards(for: compReport)
        XCTAssertEqual(compAwards.count, 2)
        XCTAssertEqual(compAwards[0].tag, "COMPLETION")
        XCTAssertEqual(compAwards[0].subtitle, "66% 播放从头听到尾")
        XCTAssertEqual(compAwards[1].tag, "REPLAY")

        // formatWeekdayCn prioritizes dayKey so it always matches formatMonthDay(dayKey) across timezones.
        // 2026-08-14 is Friday; epochMs corresponds to 2026-08-13T15:30:00Z (Thursday in UTC) → must still report "周五".
        let shiftedEpoch: Int64 = 1_786_635_000_000
        let utc = TimeZone(secondsFromGMT: 0)!
        XCTAssertEqual(AnnualReportLogic.formatWeekdayCn(epochMs: shiftedEpoch, dayKey: "2026-08-14", timeZone: utc), "周五")

        // formatMonthDay rejects impossible calendar dates like 2026-02-31.
        XCTAssertEqual(AnnualReportLogic.formatMonthDay("2026-02-31"), "2026-02-31")
        XCTAssertEqual(AnnualReportLogic.formatMonthDay("2026-02-28"), "02.28")

        // Negative thresholds & downloadsCount >= 5 alone triggers CURATOR.
        let dummy = makeTrack(id: "t1", title: "晴天", artist: "周杰伦")
        let edge = makeReport(
            totalPlayCount: 10,
            uniqueTrackCount: 99,
            longestStreakDays: 6,
            downloadsCount: 5,
            completedTrackPlays: 10,
            busiestDay: AnnualMomentItem(track: dummy, epochMs: 1000, dayKey: "2026-08-14", hourOfDay: 10, minuteOfHour: 0, metricValue: 3_599_999, secondaryCount: 10),
            latestNightMoment: AnnualMomentItem(track: dummy, epochMs: 1000, dayKey: "2026-11-02", hourOfDay: 23, minuteOfHour: 30, metricValue: 200_000, secondaryCount: 0),
            singleDayObsession: AnnualMomentItem(track: dummy, epochMs: 1000, dayKey: "2026-03-09", hourOfDay: 10, minuteOfHour: 0, metricValue: 4, secondaryCount: 16)
        )
        let edgeAwards = AnnualReportLogic.buildAnnualAwards(for: edge)
        XCTAssertEqual(edgeAwards.first?.tag, "CURATOR")
        XCTAssertEqual(edgeAwards.count, 2)

        // Multi-artist overlap denominator uses max(topSum, festSum, totalListenedMs)
        let tenArtists = (1...10).map { i in
            RankedArtistStat(name: "歌手\(i)", playCount: 10, listenedMs: i == 1 ? 2_400_000 : 1_400_000, distinctTracks: 2, topTrackTitle: "曲目\(i)", coverUrl: nil)
        }
        let duet = makeReport(
            totalListenedMs: 10_000_000,
            topArtists: Array(tenArtists.prefix(5)),
            festivalLineupArtists: tenArtists
        )
        XCTAssertEqual(AnnualReportLogic.artistShareTotalMs(for: duet), 15_000_000)
        XCTAssertFalse(AnnualReportLogic.buildAnnualAwards(for: duet).contains(where: { $0.tag == "DEVOTED" }))
    }
}
