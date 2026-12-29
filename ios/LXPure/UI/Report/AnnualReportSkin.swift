import Foundation
import SwiftUI

// MARK: - Annual Report Style (Signature POP Yearbook V2 — 撞色年鉴)

enum AnnualReportStyle: String, CaseIterable, Identifiable, Sendable {
    case pop

    var id: String { rawValue }
    var label: String { "撞色年鉴" }

    /// Edition tag used in exported poster file names (`annual_pop`).
    var editionTag: String { "annual_\(rawValue)" }
}

// MARK: - Band Order (8 annual-exclusive full-bleed POP Yearbook V2 bands)

enum AnnualBand: Int, CaseIterable, Sendable {
    case pass
    case moments
    case calendar
    case seasons
    case song
    case festival
    case awards
    case epilogue
}

// MARK: - Band Palette (hex exact, shared contract with Android)

struct AnnualBandPalette: Equatable, Sendable {
    let bgHex: UInt32
    let inkHex: UInt32
    let subHex: UInt32
    let accentHex: UInt32
    let accent2Hex: UInt32

    /// `muted` defaults to `ink` at 55% opacity.
    static let mutedAlpha: Double = 0.55

    var bg: Color { Color(hex: bgHex) }
    var ink: Color { Color(hex: inkHex) }
    var sub: Color { Color(hex: subHex) }
    var muted: Color { Color(hex: inkHex, alpha: AnnualBandPalette.mutedAlpha) }
    var accent: Color { Color(hex: accentHex) }
    var accent2: Color { Color(hex: accent2Hex) }
}

// MARK: - Award Sticker Palette & Model

struct AnnualAwardStickerPalette: Equatable, Sendable {
    let bgHex: UInt32
    let inkHex: UInt32
    let subHex: UInt32
    let tagBgHex: UInt32
    let tagInkHex: UInt32

    var bg: Color { Color(hex: bgHex) }
    var ink: Color { Color(hex: inkHex) }
    var sub: Color { Color(hex: subHex) }
    var tagBg: Color { Color(hex: tagBgHex) }
    var tagInk: Color { Color(hex: tagInkHex) }
}

struct AnnualAwardBadge: Equatable, Identifiable, Sendable {
    let tag: String
    let title: String
    let subtitle: String
    let accentSlot: Int

    var id: String { "\(tag)_\(title)" }
}

// MARK: - POP Yearbook V2 Skin

struct AnnualReportSkin: Equatable, Sendable {
    let style: AnnualReportStyle

    init(style: AnnualReportStyle = .pop) {
        self.style = style
    }

    var isPop: Bool { true }

    func palette(_ band: AnnualBand) -> AnnualBandPalette {
        AnnualReportSkin.palette(for: style, band: band)
    }

    static func palette(for style: AnnualReportStyle = .pop, band: AnnualBand) -> AnnualBandPalette {
        switch band {
        case .pass:
            return AnnualBandPalette(bgHex: 0xFFD23F, inkHex: 0x111111, subHex: 0x3A3000, accentHex: 0xFF4B2B, accent2Hex: 0x2340FF)
        case .moments:
            return AnnualBandPalette(bgHex: 0xFF5FA2, inkHex: 0xFFFFFF, subHex: 0xFFE3EF, accentHex: 0x111111, accent2Hex: 0xFFD23F)
        case .calendar:
            return AnnualBandPalette(bgHex: 0x111111, inkHex: 0xFFFFFF, subHex: 0xB5B5B5, accentHex: 0x3DDC97, accent2Hex: 0xFFD23F)
        case .seasons:
            return AnnualBandPalette(bgHex: 0x2340FF, inkHex: 0xFFFFFF, subHex: 0xDCE2FF, accentHex: 0xFF5FA2, accent2Hex: 0xFFD23F)
        case .song:
            return AnnualBandPalette(bgHex: 0xFF4B2B, inkHex: 0xFFFFFF, subHex: 0xFFE1D9, accentHex: 0x111111, accent2Hex: 0xFFD23F)
        case .festival:
            return AnnualBandPalette(bgHex: 0x3DDC97, inkHex: 0x111111, subHex: 0x1F4D3A, accentHex: 0x111111, accent2Hex: 0x2340FF)
        case .awards:
            return AnnualBandPalette(bgHex: 0xFFF4E0, inkHex: 0x111111, subHex: 0x5A5146, accentHex: 0xFF4B2B, accent2Hex: 0x2340FF)
        case .epilogue:
            return AnnualBandPalette(bgHex: 0xFFD23F, inkHex: 0x111111, subHex: 0x3A3000, accentHex: 0xFF4B2B, accent2Hex: 0x2340FF)
        }
    }

    static func awardStickerPalette(slot: Int) -> AnnualAwardStickerPalette {
        switch ((slot % 4) + 4) % 4 {
        case 0:
            return AnnualAwardStickerPalette(bgHex: 0xFFD23F, inkHex: 0x111111, subHex: 0x3A3000, tagBgHex: 0x111111, tagInkHex: 0xFFD23F)
        case 1:
            return AnnualAwardStickerPalette(bgHex: 0xFF5FA2, inkHex: 0x111111, subHex: 0x3B0A20, tagBgHex: 0x111111, tagInkHex: 0xFFD23F)
        case 2:
            return AnnualAwardStickerPalette(bgHex: 0x3DDC97, inkHex: 0x111111, subHex: 0x1F4D3A, tagBgHex: 0x111111, tagInkHex: 0x3DDC97)
        default:
            return AnnualAwardStickerPalette(bgHex: 0x2340FF, inkHex: 0xFFFFFF, subHex: 0xDCE2FF, tagBgHex: 0xFFD23F, tagInkHex: 0x111111)
        }
    }

    // MARK: CTA, Share & Surface Tokens

    var ctaBgHex: UInt32 { 0x111111 }
    var ctaInkHex: UInt32 { 0xFFFFFF }
    var shareStrokeHex: UInt32 { 0x111111 }
    var shareStrokeWidth: CGFloat { 1.5 }

    var ctaBg: Color { Color(hex: ctaBgHex) }
    var ctaInk: Color { Color(hex: ctaInkHex) }
    var shareStroke: Color { Color(hex: shareStrokeHex) }

    /// POP hard-shadow / border / tag ink.
    static let popBlockHex: UInt32 = 0x111111
    /// Warm stage / ticket cream paper.
    static let warmPaperHex: UInt32 = 0xFFFDF5
    var popBlock: Color { Color(hex: AnnualReportSkin.popBlockHex) }
    var warmPaper: Color { Color(hex: AnnualReportSkin.warmPaperHex) }

    // MARK: Calendar dot strokes (ink alpha)

    var calendarInactiveAlpha: Double { 0.22 }
    var calendarFutureAlpha: Double { 0.08 }

    // MARK: Typography (POP SansSerif Black + Monospaced)

    func display(_ size: CGFloat) -> Font {
        Font.system(size: size, weight: .black, design: .default)
    }

    func number(_ size: CGFloat) -> Font {
        Font.system(size: size, weight: .black, design: .default).monospacedDigit()
    }

    func kicker(_ size: CGFloat) -> Font {
        Font.system(size: size, weight: .heavy, design: .monospaced)
    }

    func rank(_ size: CGFloat) -> Font {
        Font.system(size: size, weight: .black, design: .monospaced)
    }

    func body(_ size: CGFloat) -> Font {
        Font.system(size: size, weight: .bold, design: .default)
    }

    var displayTracking: CGFloat { -0.5 }
    var kickerTracking: CGFloat { 1.2 }

    func kickerPrefix(index: String) -> String {
        "// \(index)"
    }
}

// MARK: - Edition Chrome (top masthead for .year)

struct AnnualChromeSpec: Equatable, Sendable {
    let bgHex: UInt32
    let inkHex: UInt32
    let subHex: UInt32
    let accentHex: UInt32
    /// true → light background with dark status bar content.
    let isLight: Bool
}

// MARK: - Calendar Model

enum AnnualDayState: Equatable, Sendable {
    case active
    case inactive
    case future
}

struct AnnualMonthCalendar: Equatable, Identifiable, Sendable {
    /// 1...12
    let month: Int
    /// Monday-first offset of day 1 (Monday = 0 ... Sunday = 6).
    let leadingBlanks: Int
    let days: [AnnualDayState]
    let activeCount: Int

    var id: Int { month }
}

// MARK: - Pure Logic (no UI, unit-tested)

enum AnnualReportLogic {

    // MARK: Chrome

    static func resolveAnnualChrome(_ style: AnnualReportStyle = .pop) -> AnnualChromeSpec {
        let pass = AnnualReportSkin.palette(for: style, band: .pass)
        return AnnualChromeSpec(
            bgHex: pass.bgHex,
            inkHex: pass.inkHex,
            subHex: pass.subHex,
            accentHex: pass.accentHex,
            isLight: isLightColor(hex: pass.bgHex)
        )
    }

    static func isLightColor(hex: UInt32) -> Bool {
        let r = Double((hex >> 16) & 0xFF)
        let g = Double((hex >> 8) & 0xFF)
        let b = Double(hex & 0xFF)
        let luma = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
        return luma > 0.6
    }

    // MARK: Number & Date Formatting

    /// Fixed en_US style thousands grouping (`8412` → `"8,412"`), locale independent.
    static func formatAnnualCount(_ value: Int) -> String {
        let digits = Array(String(value.magnitude))
        var out = ""
        out.reserveCapacity(digits.count + digits.count / 3 + 1)
        for (idx, ch) in digits.enumerated() {
            if idx > 0 && (digits.count - idx) % 3 == 0 {
                out.append(",")
            }
            out.append(ch)
        }
        return value < 0 ? "-" + out : out
    }

    private static func formatOneDecimal(_ value: Double) -> String {
        String(format: "%.1f", locale: Locale(identifier: "en_US_POSIX"), value)
    }

    /// Formats strict `"yyyy-MM-dd"` (valid Gregorian date) into `"MM.dd"`. Falls back to original string if malformed.
    static func formatMonthDay(_ dayKey: String) -> String {
        let parts = dayKey.split(separator: "-", omittingEmptySubsequences: false)
        guard parts.count == 3,
              parts[0].count == 4, parts[1].count == 2, parts[2].count == 2,
              let year = Int(parts[0]),
              let month = Int(parts[1]),
              let day = Int(parts[2]),
              (1...12).contains(month),
              day >= 1,
              day <= daysInMonth(year: year, month: month) else {
            return dayKey
        }
        return String(format: "%02d.%02d", month, day)
    }

    /// Formats Gregorian weekday in Chinese (`"周一"`...`"周日"`), prioritizing `dayKey` (so it always matches `formatMonthDay(dayKey)` across timezones) and falling back to `epochMs`.
    static func formatWeekdayCn(
        epochMs: Int64,
        dayKey: String,
        timeZone: TimeZone = .current
    ) -> String {
        let weekday: Int?
        let parts = dayKey.split(separator: "-", omittingEmptySubsequences: false)
        if parts.count == 3,
           parts[0].count == 4, parts[1].count == 2, parts[2].count == 2,
           let y = Int(parts[0]),
           let m = Int(parts[1]),
           let d = Int(parts[2]),
           (1...12).contains(m),
           d >= 1,
           d <= daysInMonth(year: y, month: m) {
            let utcCal = ListeningCalendarHelper.gregorianCalendar(timeZone: TimeZone(secondsFromGMT: 0) ?? .current)
            var comps = DateComponents()
            comps.year = y
            comps.month = m
            comps.day = d
            comps.hour = 12
            weekday = utcCal.date(from: comps).map { utcCal.component(.weekday, from: $0) }
        } else if epochMs > 0 {
            let cal = ListeningCalendarHelper.gregorianCalendar(timeZone: timeZone)
            let date = Date(timeIntervalSince1970: Double(epochMs) / 1000.0)
            weekday = cal.component(.weekday, from: date)
        } else {
            weekday = nil
        }

        switch weekday {
        case 1: return "周日"
        case 2: return "周一"
        case 3: return "周二"
        case 4: return "周三"
        case 5: return "周四"
        case 6: return "周五"
        case 7: return "周六"
        default: return ""
        }
    }

    /// Formats `(hour, minute)` into `"HH:mm"`.
    static func formatTimeHm(hour: Int, minute: Int) -> String {
        let h = min(max(hour, 0), 23)
        let m = min(max(minute, 0), 59)
        return String(format: "%02d:%02d", h, m)
    }

    // MARK: Artist Share & Year Helpers

    /// Denominator for artist share: max of summed `topArtists`, summed `festivalLineupArtists`, `totalListenedMs`, and `1`.
    static func artistShareTotalMs(for report: ListeningReport) -> Int64 {
        let topSum: Int64 = report.topArtists.reduce(Int64(0)) { $0 + max($1.listenedMs, 0) }
        let festSum: Int64 = report.festivalLineupArtists.reduce(Int64(0)) { $0 + max($1.listenedMs, 0) }
        return max(topSum, festSum, report.totalListenedMs, 1)
    }

    static func isLeapYear(_ year: Int) -> Bool {
        (year % 4 == 0 && year % 100 != 0) || year % 400 == 0
    }

    static func daysInYear(_ year: Int) -> Int {
        isLeapYear(year) ? 366 : 365
    }

    static func daysInMonth(year: Int, month: Int) -> Int {
        switch month {
        case 1, 3, 5, 7, 8, 10, 12:
            return 31
        case 4, 6, 9, 11:
            return 30
        case 2:
            return isLeapYear(year) ? 29 : 28
        default:
            return 0
        }
    }

    /// 活跃率 = activeDays / days-in-year, clamped to 0...1.
    static func activeRate(activeDays: Int, year: Int) -> Double {
        let total = Double(max(daysInYear(year), 1))
        return min(max(Double(activeDays) / total, 0.0), 1.0)
    }

    /// Integer percent text, truncated like Android (`Int(rate * 100)`), e.g. 254/365 → `"69%"`.
    static func activeRatePercentText(activeDays: Int, year: Int) -> String {
        let percent = Int(activeRate(activeDays: activeDays, year: year) * 100.0)
        return "\(percent)%"
    }

    // MARK: Annual Awards Sticker Wall (Contract §2.3 — 1:1 with Android)

    /// Returns 2 to 4 prioritized annual awards with rotating accent slots (`0...3`).
    static func buildAnnualAwards(for report: ListeningReport) -> [AnnualAwardBadge] {
        var badges: [AnnualAwardBadge] = []
        badges.reserveCapacity(4)

        func add(tag: String, title: String, subtitle: String) {
            guard badges.count < 4 else { return }
            badges.append(
                AnnualAwardBadge(
                    tag: tag,
                    title: title,
                    subtitle: subtitle,
                    accentSlot: badges.count % 4
                )
            )
        }

        // 1. LOOP KING
        if let obsession = report.singleDayObsession, obsession.metricValue >= 5 {
            add(
                tag: "LOOP KING",
                title: "单日魔怔循环王",
                subtitle: "\(formatMonthDay(obsession.dayKey)) 一天循环《\(obsession.track.title)》\(obsession.metricValue) 遍"
            )
        }

        // 2. NIGHT OWL
        if let night = report.latestNightMoment, (0...4).contains(night.hourOfDay) {
            let hm = formatTimeHm(hour: night.hourOfDay, minute: night.minuteOfHour)
            add(
                tag: "NIGHT OWL",
                title: "凌晨守夜人",
                subtitle: "最晚 \(hm) 还在听《\(night.track.title)》"
            )
        }

        // 3. STREAK
        if report.longestStreakDays >= 7 {
            add(
                tag: "STREAK",
                title: "全年不断电",
                subtitle: "最长连续 \(formatAnnualCount(report.longestStreakDays)) 天不间断聆听"
            )
        }

        // 4. PEAK DAY
        if let busy = report.busiestDay, busy.metricValue >= 3_600_000 {
            let hours = Double(busy.metricValue) / 3_600_000.0
            add(
                tag: "PEAK DAY",
                title: "超级听歌日",
                subtitle: "\(formatMonthDay(busy.dayKey)) 单日狂听 \(formatOneDecimal(hours)) 小时"
            )
        }

        // 5. EXPLORER
        if report.uniqueTrackCount >= 100 {
            let explorerTitle = report.uniqueTrackCount >= 1_000 ? "千曲漫游者" : "百曲漫游者"
            add(
                tag: "EXPLORER",
                title: explorerTitle,
                subtitle: "全年解锁 \(formatAnnualCount(report.uniqueTrackCount)) 首不同曲目"
            )
        }

        // 6. DEVOTED
        if let leadArtist = report.topArtists.first {
            let denom = artistShareTotalMs(for: report)
            let leadSharePct = min(max(Double(max(leadArtist.listenedMs, 0)) / Double(denom), 0.0), 1.0) * 100.0
            if leadSharePct >= 20.0 {
                add(
                    tag: "DEVOTED",
                    title: "头号忠实粉",
                    subtitle: "\(leadArtist.name) 占你 \(formatOneDecimal(leadSharePct))% 年度时长"
                )
            }
        }

        // 7. CROSS-SOURCE
        if report.platformShares.count >= 2 {
            add(
                tag: "CROSS-SOURCE",
                title: "多源拾音猎人",
                subtitle: "横跨 \(report.platformShares.count) 大曲库自由漫游"
            )
        }

        // 8. COMPLETION (truncated integer percent matching Android & activeRate)
        if report.totalPlayCount >= 20 {
            let ratio = Double(max(report.completedTrackPlays, 0)) / Double(report.totalPlayCount)
            if ratio >= 0.65 {
                let pct = Int(min(max(ratio, 0.0), 1.0) * 100.0)
                add(
                    tag: "COMPLETION",
                    title: "黄金完播耳",
                    subtitle: "\(pct)% 播放从头听到尾"
                )
            }
        }

        // 9. CURATOR
        if report.favoritesCount >= 20 || report.downloadsCount >= 5 {
            add(
                tag: "CURATOR",
                title: "私人黑胶馆长",
                subtitle: "私藏 \(formatAnnualCount(report.favoritesCount)) 首红心 · \(formatAnnualCount(report.playlistsCount)) 张歌单"
            )
        }

        // Fallbacks to guarantee at least 2 badges
        if badges.count < 2 {
            add(
                tag: "REPLAY",
                title: "年度听觉旅人",
                subtitle: "累计落针 \(formatAnnualCount(report.totalPlayCount)) 次 · 相遇 \(formatAnnualCount(report.uniqueArtistCount)) 位歌手"
            )
        }
        if badges.count < 2 {
            add(
                tag: "LX PURE",
                title: "轻雪同行者",
                subtitle: "\(String(report.year)) 年共点亮 \(formatAnnualCount(report.activeDays)) 个音乐日"
            )
        }

        return badges
    }

    // MARK: Calendar Builder

    /// Monday-first offset of the first day of `month` (Monday = 0 ... Sunday = 6).
    static func mondayFirstLeadingBlanks(year: Int, month: Int) -> Int {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0) ?? TimeZone.current
        calendar.firstWeekday = 2
        var comps = DateComponents()
        comps.year = year
        comps.month = month
        comps.day = 1
        comps.hour = 12
        guard let date = calendar.date(from: comps) else { return 0 }
        // Gregorian `.weekday`: 1 = Sunday, 2 = Monday ... 7 = Saturday (independent of firstWeekday).
        let weekday = calendar.component(.weekday, from: date)
        return ((weekday + 5) % 7 + 7) % 7
    }

    /// Parses a key that must strictly match `^\d{4}-\d{2}-\d{2}$` as-is (no trimming) and belong to `expectedYear`.
    static func parseDayKey(_ rawKey: String, expectedYear: Int) -> (month: Int, day: Int)? {
        let bytes = Array(rawKey.utf8)
        let dash = UInt8(ascii: "-")
        let zero = UInt8(ascii: "0")
        let nine = UInt8(ascii: "9")
        guard bytes.count == 10, bytes[4] == dash, bytes[7] == dash else { return nil }
        for (idx, byte) in bytes.enumerated() where idx != 4 && idx != 7 {
            if byte < zero || byte > nine {
                return nil
            }
        }
        func number(_ range: Range<Int>) -> Int {
            var acc = 0
            for idx in range {
                acc = acc * 10 + Int(bytes[idx] - zero)
            }
            return acc
        }
        let year = number(0..<4)
        let month = number(5..<7)
        let day = number(8..<10)
        guard year == expectedYear, (1...12).contains(month) else { return nil }
        guard day >= 1, day <= daysInMonth(year: year, month: month) else { return nil }
        return (month, day)
    }

    /// Builds the 12-month heatmap. `today` is converted with `timeZone`, which must match
    /// the time zone used to produce `activeDayKeys` (ListeningCalendarHelper.dateParts).
    static func buildAnnualCalendar(
        year: Int,
        activeDayKeys: [String],
        today: Date = Date(),
        timeZone: TimeZone = .current
    ) -> [AnnualMonthCalendar] {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        calendar.firstWeekday = 2
        let comps = calendar.dateComponents([.year, .month, .day], from: today)
        return buildAnnualCalendar(
            year: year,
            activeDayKeys: activeDayKeys,
            todayYear: comps.year ?? year,
            todayMonth: comps.month ?? 12,
            todayDay: comps.day ?? 31
        )
    }

    /// Deterministic core. Precedence per day: FUTURE → ACTIVE → INACTIVE.
    /// Future days are never counted in `activeCount`.
    static func buildAnnualCalendar(
        year: Int,
        activeDayKeys: [String],
        todayYear: Int,
        todayMonth: Int,
        todayDay: Int
    ) -> [AnnualMonthCalendar] {
        var activeByMonth: [Int: Set<Int>] = [:]
        for key in activeDayKeys {
            if let parsed = parseDayKey(key, expectedYear: year) {
                activeByMonth[parsed.month, default: Set<Int>()].insert(parsed.day)
            }
        }

        let wholeYearFuture = year > todayYear
        let isCurrentYear = year == todayYear

        return (1...12).map { month -> AnnualMonthCalendar in
            let dayCount = daysInMonth(year: year, month: month)
            let activeDays = activeByMonth[month] ?? Set<Int>()
            var states: [AnnualDayState] = []
            states.reserveCapacity(dayCount)
            var activeCount = 0
            if dayCount > 0 {
                for day in 1...dayCount {
                    let isFuture: Bool
                    if wholeYearFuture {
                        isFuture = true
                    } else if isCurrentYear {
                        isFuture = month > todayMonth || (month == todayMonth && day > todayDay)
                    } else {
                        isFuture = false
                    }
                    if isFuture {
                        states.append(.future)
                    } else if activeDays.contains(day) {
                        states.append(.active)
                        activeCount += 1
                    } else {
                        states.append(.inactive)
                    }
                }
            }
            return AnnualMonthCalendar(
                month: month,
                leadingBlanks: mondayFirstLeadingBlanks(year: year, month: month),
                days: states,
                activeCount: activeCount
            )
        }
    }
}
