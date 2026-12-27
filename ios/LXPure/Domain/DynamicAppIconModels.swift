import Foundation

enum DynamicIconMode: String, Codable, CaseIterable, Identifiable, Sendable {
    case auto = "auto"
    case manual = "manual"

    var id: String { rawValue }

    var label: String {
        switch self {
        case .auto: return "自动演化"
        case .manual: return "手动固定"
        }
    }

    static func fromId(_ raw: String?) -> DynamicIconMode {
        guard let normalized = raw?.lowercased() else { return .auto }
        return DynamicIconMode(rawValue: normalized) ?? .auto
    }
}

enum AppIconTier: String, Codable, CaseIterable, Identifiable, Hashable, Sendable {
    case `default` = "default"
    case aurora = "aurora"
    case nebula = "nebula"
    case ember = "ember"
    case gilded = "gilded"
    case frost = "frost"

    static let dormantIdleDaysThreshold: Int = 3
    static let progressionOrder: [AppIconTier] = [.default, .aurora, .nebula, .ember, .gilded]

    var id: String { rawValue }

    var title: String {
        switch self {
        case .default: return "初雪·冰绸"
        case .aurora: return "极光·青岚"
        case .nebula: return "星夜·霓虹"
        case .ember: return "绯焰·暖雪"
        case .gilded: return "臻金·殿堂"
        case .frost: return "休眠·沉霜"
        }
    }

    var subtitle: String {
        switch self {
        case .default: return "默认初始形态"
        case .aurora: return "初见极光，微风轻扬"
        case .nebula: return "星云流转，夜色沉醉"
        case .ember: return "炽热相伴，雪夜生暖"
        case .gilded: return "殿堂典藏，长情陪伴"
        case .frost: return "久别蒙霜，播歌即醒"
        }
    }

    var unlockHint: String {
        switch self {
        case .default: return "默认已解锁"
        case .aurora: return "连续听歌 3 天 或 累计 5 小时"
        case .nebula: return "连续听歌 7 天 或 累计 20 小时"
        case .ember: return "连续听歌 15 天 或 累计 50 小时"
        case .gilded: return "连续听歌 30 天 或 累计 100 小时"
        case .frost: return "连续 3 天未听歌自动触发（亦可手动体验）"
        }
    }

    var requiredStreakDays: Int {
        switch self {
        case .default, .frost: return 0
        case .aurora: return 3
        case .nebula: return 7
        case .ember: return 15
        case .gilded: return 30
        }
    }

    var requiredListenedMs: Int64 {
        switch self {
        case .default, .frost: return 0
        case .aurora: return 5 * 3_600_000
        case .nebula: return 20 * 3_600_000
        case .ember: return 50 * 3_600_000
        case .gilded: return 100 * 3_600_000
        }
    }

    var accentHex: UInt32 {
        switch self {
        case .default: return 0x7DD3FC
        case .aurora: return 0x2DD4BF
        case .nebula: return 0xC084FC
        case .ember: return 0xFB7185
        case .gilded: return 0xFBBF24
        case .frost: return 0x94A3B8
        }
    }

    var isDormantState: Bool {
        self == .frost
    }

    /// Name passed to `UIApplication.shared.setAlternateIconName(_:)`. `nil` restores primary `AppIcon`.
    var iosAlternateIconName: String? {
        switch self {
        case .default: return nil
        case .aurora: return "AppIconAurora"
        case .nebula: return "AppIconNebula"
        case .ember: return "AppIconEmber"
        case .gilded: return "AppIconGilded"
        case .frost: return "AppIconFrost"
        }
    }

    /// Preview `.imageset` name inside `Assets.xcassets` for Settings gallery rendering.
    var previewAssetName: String {
        switch self {
        case .default: return "IconPreviewDefault"
        case .aurora: return "IconPreviewAurora"
        case .nebula: return "IconPreviewNebula"
        case .ember: return "IconPreviewEmber"
        case .gilded: return "IconPreviewGilded"
        case .frost: return "IconPreviewFrost"
        }
    }

    static func fromId(_ raw: String?) -> AppIconTier {
        guard let normalized = raw?.lowercased() else { return .default }
        return AppIconTier(rawValue: normalized) ?? .default
    }
}

struct ListeningIconSummary: Equatable, Sendable {
    let totalListenedMs: Int64
    let activeDayKeys: Set<String>

    init(totalListenedMs: Int64 = 0, activeDayKeys: Set<String> = []) {
        self.totalListenedMs = totalListenedMs
        self.activeDayKeys = activeDayKeys
    }
}

struct DynamicIconStatus: Equatable, Sendable {
    let totalListenedMs: Int64
    let currentStreakDays: Int
    let longestStreakDays: Int
    let daysSinceLastListen: Int?
    let isDormantFrost: Bool
    let highestEarnedTier: AppIconTier
    let unlockedTiers: Set<AppIconTier>
    let activeTier: AppIconTier
    let nextTier: AppIconTier?

    var totalListenedHours: Double {
        Double(max(0, totalListenedMs)) / 3_600_000.0
    }
}

enum DynamicIconEvaluator {
    private static let gregorianCalendar: Calendar = {
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = TimeZone(secondsFromGMT: 0)!
        return cal
    }()

    static func evaluate(
        summary: ListeningIconSummary,
        mode: DynamicIconMode,
        frostDormancyEnabled: Bool,
        manualTier: AppIconTier,
        now: Date = Date(),
        timeZone: TimeZone = .current
    ) -> DynamicIconStatus {
        var localCal = Calendar(identifier: .gregorian)
        localCal.timeZone = timeZone
        let comps = localCal.dateComponents([.year, .month, .day], from: now)
        let todayKey = String(
            format: "%04d-%02d-%02d",
            comps.year ?? 1970,
            comps.month ?? 1,
            comps.day ?? 1
        )
        return evaluateForDayKey(
            summary: summary,
            mode: mode,
            frostDormancyEnabled: frostDormancyEnabled,
            manualTier: manualTier,
            todayKey: todayKey
        )
    }

    static func evaluateForDayKey(
        summary: ListeningIconSummary,
        mode: DynamicIconMode,
        frostDormancyEnabled: Bool,
        manualTier: AppIconTier,
        todayKey: String
    ) -> DynamicIconStatus {
        let safeListenedMs = max(0, summary.totalListenedMs)
        guard let todayEpochDay = parseEpochDay(todayKey) else {
            return DynamicIconStatus(
                totalListenedMs: safeListenedMs,
                currentStreakDays: 0,
                longestStreakDays: 0,
                daysSinceLastListen: nil,
                isDormantFrost: false,
                highestEarnedTier: .default,
                unlockedTiers: [.default, .frost],
                activeTier: mode == .manual && (manualTier == .default || manualTier == .frost) ? manualTier : .default,
                nextTier: .aurora
            )
        }

        var daySet = Set<Int>()
        for key in summary.activeDayKeys {
            if let day = parseEpochDay(key), day <= todayEpochDay {
                daySet.insert(day)
            }
        }
        let sortedDays = daySet.sorted()

        let hasHistory = !sortedDays.isEmpty || safeListenedMs > 0
        let daysSinceLastListen = sortedDays.last.map { max(0, todayEpochDay - $0) }
        let currentStreak = computeCurrentStreakDays(daySet: daySet, todayEpochDay: todayEpochDay)
        let longestStreak = computeLongestStreakDays(sortedDays: sortedDays)

        var unlocked: Set<AppIconTier> = [.default, .frost]
        var highestEarned: AppIconTier = .default
        for tier in AppIconTier.progressionOrder where tier != .default {
            let reached = longestStreak >= tier.requiredStreakDays ||
                safeListenedMs >= tier.requiredListenedMs
            if reached {
                unlocked.insert(tier)
                highestEarned = tier
            }
        }

        let isDormantFrost = hasHistory &&
            (daysSinceLastListen ?? 0) >= AppIconTier.dormantIdleDaysThreshold &&
            daysSinceLastListen != nil

        let activeTier: AppIconTier
        switch mode {
        case .auto:
            if frostDormancyEnabled && isDormantFrost {
                activeTier = .frost
            } else {
                activeTier = highestEarned
            }
        case .manual:
            activeTier = unlocked.contains(manualTier) ? manualTier : .default
        }

        let nextTier = AppIconTier.progressionOrder.first { !unlocked.contains($0) }

        return DynamicIconStatus(
            totalListenedMs: safeListenedMs,
            currentStreakDays: currentStreak,
            longestStreakDays: longestStreak,
            daysSinceLastListen: daysSinceLastListen,
            isDormantFrost: isDormantFrost,
            highestEarnedTier: highestEarned,
            unlockedTiers: unlocked,
            activeTier: activeTier,
            nextTier: nextTier
        )
    }

    private static func parseEpochDay(_ key: String) -> Int? {
        let parts = key.split(separator: "-")
        guard parts.count == 3,
              let y = Int(parts[0]),
              let m = Int(parts[1]),
              let d = Int(parts[2]),
              (1...12).contains(m),
              (1...31).contains(d) else {
            return nil
        }
        var comps = DateComponents()
        comps.calendar = gregorianCalendar
        comps.timeZone = TimeZone(secondsFromGMT: 0)
        comps.year = y
        comps.month = m
        comps.day = d
        guard let date = gregorianCalendar.date(from: comps) else { return nil }
        let roundTrip = gregorianCalendar.dateComponents([.year, .month, .day], from: date)
        guard roundTrip.year == y && roundTrip.month == m && roundTrip.day == d else { return nil }
        return Int(floor(date.timeIntervalSince1970 / 86_400.0))
    }

    private static func computeCurrentStreakDays(daySet: Set<Int>, todayEpochDay: Int) -> Int {
        guard !daySet.isEmpty else { return 0 }
        let startDay: Int
        if daySet.contains(todayEpochDay) {
            startDay = todayEpochDay
        } else if daySet.contains(todayEpochDay - 1) {
            startDay = todayEpochDay - 1
        } else {
            return 0
        }
        var streak = 0
        var cursor = startDay
        while daySet.contains(cursor) {
            streak += 1
            cursor -= 1
        }
        return streak
    }

    private static func computeLongestStreakDays(sortedDays: [Int]) -> Int {
        guard !sortedDays.isEmpty else { return 0 }
        var best = 1
        var run = 1
        for idx in 1..<sortedDays.count {
            let diff = sortedDays[idx] - sortedDays[idx - 1]
            if diff == 1 {
                run += 1
                if run > best { best = run }
            } else if diff > 1 {
                run = 1
            }
        }
        return best
    }
}
