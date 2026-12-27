import XCTest
@testable import LXPure

final class DynamicAppIconTests: XCTestCase {

    private let todayKey = "2026-12-27"

    private func consecutiveDaysEnding(year: Int, month: Int, day: Int, count: Int) -> Set<String> {
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = TimeZone(secondsFromGMT: 0)!
        var comps = DateComponents()
        comps.year = year
        comps.month = month
        comps.day = day
        let end = cal.date(from: comps)!
        var result = Set<String>()
        for offset in 0..<count {
            let d = cal.date(byAdding: .day, value: -offset, to: end)!
            let c = cal.dateComponents([.year, .month, .day], from: d)
            result.insert(String(format: "%04d-%02d-%02d", c.year!, c.month!, c.day!))
        }
        return result
    }

    func testFreshUserHasDefaultIconAndNoDormantFrost() {
        let status = DynamicIconEvaluator.evaluateForDayKey(
            summary: ListeningIconSummary(),
            mode: .auto,
            frostDormancyEnabled: true,
            manualTier: .default,
            todayKey: todayKey
        )

        XCTAssertEqual(status.activeTier, .default)
        XCTAssertEqual(status.highestEarnedTier, .default)
        XCTAssertEqual(status.nextTier, .aurora)
        XCTAssertEqual(status.currentStreakDays, 0)
        XCTAssertEqual(status.longestStreakDays, 0)
        XCTAssertNil(status.daysSinceLastListen)
        XCTAssertFalse(status.isDormantFrost)
        XCTAssertEqual(status.unlockedTiers, [.default, .frost])
    }

    func testProgressionByStreakDaysUnlocksAllTiersAtExactBoundaries() {
        let d2 = DynamicIconEvaluator.evaluateForDayKey(
            summary: ListeningIconSummary(totalListenedMs: 60_000, activeDayKeys: consecutiveDaysEnding(year: 2026, month: 12, day: 27, count: 2)),
            mode: .auto, frostDormancyEnabled: true, manualTier: .default, todayKey: todayKey
        )
        XCTAssertEqual(d2.activeTier, .default)
        XCTAssertEqual(d2.currentStreakDays, 2)

        let d3 = DynamicIconEvaluator.evaluateForDayKey(
            summary: ListeningIconSummary(totalListenedMs: 60_000, activeDayKeys: consecutiveDaysEnding(year: 2026, month: 12, day: 27, count: 3)),
            mode: .auto, frostDormancyEnabled: true, manualTier: .default, todayKey: todayKey
        )
        XCTAssertEqual(d3.activeTier, .aurora)
        XCTAssertEqual(d3.nextTier, .nebula)

        let d7 = DynamicIconEvaluator.evaluateForDayKey(
            summary: ListeningIconSummary(totalListenedMs: 60_000, activeDayKeys: consecutiveDaysEnding(year: 2026, month: 12, day: 27, count: 7)),
            mode: .auto, frostDormancyEnabled: true, manualTier: .default, todayKey: todayKey
        )
        XCTAssertEqual(d7.activeTier, .nebula)
        XCTAssertEqual(d7.nextTier, .ember)

        let d15 = DynamicIconEvaluator.evaluateForDayKey(
            summary: ListeningIconSummary(totalListenedMs: 60_000, activeDayKeys: consecutiveDaysEnding(year: 2026, month: 12, day: 27, count: 15)),
            mode: .auto, frostDormancyEnabled: true, manualTier: .default, todayKey: todayKey
        )
        XCTAssertEqual(d15.activeTier, .ember)
        XCTAssertEqual(d15.nextTier, .gilded)

        let d30 = DynamicIconEvaluator.evaluateForDayKey(
            summary: ListeningIconSummary(totalListenedMs: 60_000, activeDayKeys: consecutiveDaysEnding(year: 2026, month: 12, day: 27, count: 30)),
            mode: .auto, frostDormancyEnabled: true, manualTier: .default, todayKey: todayKey
        )
        XCTAssertEqual(d30.activeTier, .gilded)
        XCTAssertNil(d30.nextTier)
        XCTAssertEqual(d30.unlockedTiers, Set(AppIconTier.allCases))
    }

    func testProgressionByTotalDurationUnlocksAtExactHours() {
        let hour: Int64 = 3_600_000
        let singleDay: Set<String> = [todayKey]

        XCTAssertEqual(
            DynamicIconEvaluator.evaluateForDayKey(
                summary: ListeningIconSummary(totalListenedMs: 5 * hour - 1, activeDayKeys: singleDay),
                mode: .auto, frostDormancyEnabled: true, manualTier: .default, todayKey: todayKey
            ).activeTier,
            .default
        )
        XCTAssertEqual(
            DynamicIconEvaluator.evaluateForDayKey(
                summary: ListeningIconSummary(totalListenedMs: 5 * hour, activeDayKeys: singleDay),
                mode: .auto, frostDormancyEnabled: true, manualTier: .default, todayKey: todayKey
            ).activeTier,
            .aurora
        )
        XCTAssertEqual(
            DynamicIconEvaluator.evaluateForDayKey(
                summary: ListeningIconSummary(totalListenedMs: 20 * hour, activeDayKeys: singleDay),
                mode: .auto, frostDormancyEnabled: true, manualTier: .default, todayKey: todayKey
            ).activeTier,
            .nebula
        )
        XCTAssertEqual(
            DynamicIconEvaluator.evaluateForDayKey(
                summary: ListeningIconSummary(totalListenedMs: 50 * hour, activeDayKeys: singleDay),
                mode: .auto, frostDormancyEnabled: true, manualTier: .default, todayKey: todayKey
            ).activeTier,
            .ember
        )
        XCTAssertEqual(
            DynamicIconEvaluator.evaluateForDayKey(
                summary: ListeningIconSummary(totalListenedMs: 100 * hour, activeDayKeys: singleDay),
                mode: .auto, frostDormancyEnabled: true, manualTier: .default, todayKey: todayKey
            ).activeTier,
            .gilded
        )
    }

    func testIdleThreeDaysTriggersDormantFrostAndWakesUpOnNewPlay() {
        let earnedDays = consecutiveDaysEnding(year: 2026, month: 12, day: 24, count: 10)

        let dormant = DynamicIconEvaluator.evaluateForDayKey(
            summary: ListeningIconSummary(totalListenedMs: 600_000, activeDayKeys: earnedDays),
            mode: .auto, frostDormancyEnabled: true, manualTier: .default, todayKey: todayKey
        )
        XCTAssertTrue(dormant.isDormantFrost)
        XCTAssertEqual(dormant.daysSinceLastListen, 3)
        XCTAssertEqual(dormant.highestEarnedTier, .nebula)
        XCTAssertEqual(dormant.activeTier, .frost)

        let dormancyOff = DynamicIconEvaluator.evaluateForDayKey(
            summary: ListeningIconSummary(totalListenedMs: 600_000, activeDayKeys: earnedDays),
            mode: .auto, frostDormancyEnabled: false, manualTier: .default, todayKey: todayKey
        )
        XCTAssertEqual(dormancyOff.activeTier, .nebula)

        let woken = DynamicIconEvaluator.evaluateForDayKey(
            summary: ListeningIconSummary(totalListenedMs: 660_000, activeDayKeys: earnedDays.union([todayKey])),
            mode: .auto, frostDormancyEnabled: true, manualTier: .default, todayKey: todayKey
        )
        XCTAssertFalse(woken.isDormantFrost)
        XCTAssertEqual(woken.daysSinceLastListen, 0)
        XCTAssertEqual(woken.activeTier, .nebula)
    }

    func testManualModeRespectsUnlockedAndGuardsLockedTier() {
        let summary = ListeningIconSummary(totalListenedMs: 10 * 3_600_000, activeDayKeys: [todayKey])

        let unlocked = DynamicIconEvaluator.evaluateForDayKey(
            summary: summary, mode: .manual, frostDormancyEnabled: true, manualTier: .aurora, todayKey: todayKey
        )
        XCTAssertEqual(unlocked.activeTier, .aurora)

        let locked = DynamicIconEvaluator.evaluateForDayKey(
            summary: summary, mode: .manual, frostDormancyEnabled: true, manualTier: .gilded, todayKey: todayKey
        )
        XCTAssertEqual(locked.activeTier, .default)
    }

    func testMalformedAndFutureDayKeysAreSafelyIgnored() {
        let status = DynamicIconEvaluator.evaluateForDayKey(
            summary: ListeningIconSummary(
                totalListenedMs: -120,
                activeDayKeys: ["bad", "", "2026-02-30", "2027-01-05", todayKey]
            ),
            mode: .auto,
            frostDormancyEnabled: true,
            manualTier: .default,
            todayKey: todayKey
        )
        XCTAssertEqual(status.totalListenedMs, 0)
        XCTAssertEqual(status.currentStreakDays, 1)
        XCTAssertEqual(status.daysSinceLastListen, 0)
    }

    func testAppSettingsDecodesLegacyJsonWithoutDynamicIconFields() throws {
        let legacyJson = """
        {
          "preferredQuality": "flac",
          "autoFallbackSource": true,
          "themeMode": "dark",
          "fluidAmbientBackground": true,
          "showTranslationLyrics": true,
          "wifiOnlyHighQuality": true,
          "disableAutoPlayOnLaunch": true
        }
        """.data(using: .utf8)!

        let decoded = try JSONDecoder().decode(AppSettings.self, from: legacyJson)
        XCTAssertEqual(decoded.dynamicIconMode, .auto)
        XCTAssertTrue(decoded.dynamicIconFrostDormancy)
        XCTAssertEqual(decoded.manualIconTier, .default)
    }

    func testAlternateIconAssetMappingsAreComplete() {
        XCTAssertNil(AppIconTier.default.iosAlternateIconName)
        XCTAssertEqual(AppIconTier.aurora.iosAlternateIconName, "AppIconAurora")
        XCTAssertEqual(AppIconTier.nebula.iosAlternateIconName, "AppIconNebula")
        XCTAssertEqual(AppIconTier.ember.iosAlternateIconName, "AppIconEmber")
        XCTAssertEqual(AppIconTier.gilded.iosAlternateIconName, "AppIconGilded")
        XCTAssertEqual(AppIconTier.frost.iosAlternateIconName, "AppIconFrost")
        for tier in AppIconTier.allCases {
            XCTAssertFalse(tier.previewAssetName.isEmpty)
        }
    }
}
