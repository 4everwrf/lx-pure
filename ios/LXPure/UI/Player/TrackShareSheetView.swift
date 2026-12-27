import SwiftUI
import UIKit

// MARK: - Pure Track Share Formatting Helpers (V2 Gallery Edition, 1:1 Parity with Android)

struct SelectableLyricLine: Identifiable, Equatable, Sendable {
    let index: Int
    let text: String

    var id: Int { index }
}

enum TrackShareTheme: String, CaseIterable, Identifiable, Sendable {
    case darkAmbient
    case ivoryPaper

    var id: String { rawValue }

    var title: String {
        switch self {
        case .darkAmbient: return "暗夜氛围"
        case .ivoryPaper: return "象牙暖纸"
        }
    }

    var fileToken: String {
        switch self {
        case .darkAmbient: return "dark"
        case .ivoryPaper: return "ivory"
        }
    }

    var isDark: Bool {
        switch self {
        case .darkAmbient: return true
        case .ivoryPaper: return false
        }
    }
}

enum TrackShareFormatter {
    static let appDownloadUrl = ReportPosterQRCode.downloadQrPayload
    static let posterFilePrefix = "LXPure_Share_"
    static let posterWidthPoints: Double = 360.0
    static let posterExportScale: Double = 3.0
    static let posterExportPixelWidth: Int = 1080
    static let posterReferenceHeightWithLyricsPx: Int = 1760
    static let posterReferenceHeightCompactPx: Int = 1420
    static let defaultLyricExcerptLines: Int = 3

    static func resolveReferencePosterHeightPx(hasLyrics: Bool) -> Int {
        hasLyrics ? posterReferenceHeightWithLyricsPx : posterReferenceHeightCompactPx
    }

    static func buildOfficialTrackUrl(for track: Track) -> String? {
        guard !track.isLocal else { return nil }
        let mid = track.songmid.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !mid.isEmpty else { return nil }
        switch track.source {
        case .wy:
            return "https://music.163.com/#/song?id=\(mid)"
        case .tx:
            return "https://y.qq.com/n/ryqq/songDetail/\(mid)"
        case .kw:
            return "https://www.kuwo.cn/play_detail/\(mid)"
        case .soda:
            return "https://music.douyin.com/qishui/share/track?track_id=\(mid)"
        case .kg, .mg, .local:
            return nil
        }
    }

    static func extractSelectableLyricLines(from lyrics: ParsedLyrics) -> [SelectableLyricLine] {
        guard !lyrics.isEmpty else { return [] }
        return lyrics.lines.enumerated().compactMap { idx, line in
            let cleaned = line.text.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !cleaned.isEmpty, !isNonLyricPlaceholder(cleaned) else { return nil }
            return SelectableLyricLine(index: idx, text: cleaned)
        }
    }

    static func defaultSelectedLyricIndices(
        from lyrics: ParsedLyrics,
        activeIndex: Int,
        maxLines: Int = defaultLyricExcerptLines
    ) -> Set<Int> {
        guard maxLines > 0 else { return [] }
        let selectable = extractSelectableLyricLines(from: lyrics)
        guard !selectable.isEmpty else { return [] }

        let windowCount = min(maxLines, selectable.count)
        let start: Int
        if activeIndex < 0 {
            start = 0
        } else {
            let anchorPos = selectable.firstIndex(where: { $0.index >= activeIndex }) ?? (selectable.count - 1)
            let idealStart = max(anchorPos - (windowCount / 2), 0)
            start = min(idealStart, selectable.count - windowCount)
        }
        return Set(selectable[start..<(start + windowCount)].map(\.index))
    }

    static func toggleLyricSelection(
        selectedIndices: Set<Int>,
        targetIndex: Int,
        maxLines: Int? = nil
    ) -> Set<Int> {
        var next = selectedIndices
        if next.contains(targetIndex) {
            next.remove(targetIndex)
            return next
        }
        if let maxLines, (maxLines <= 0 || next.count >= maxLines) {
            return selectedIndices
        }
        next.insert(targetIndex)
        return next
    }

    static func resolveSelectedLyricLines(
        from selectableLines: [SelectableLyricLine],
        selectedIndices: Set<Int>
    ) -> [String] {
        guard !selectedIndices.isEmpty else { return [] }
        return selectableLines
            .filter { selectedIndices.contains($0.index) }
            .sorted { $0.index < $1.index }
            .map(\.text)
    }

    static func resolveEffectiveLyricLines(
        showLyrics: Bool,
        selectedLines: [String]
    ) -> [String] {
        guard showLyrics else { return [] }
        return selectedLines
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
    }

    static func resolveSelectionOnEnableLyrics(
        currentSelection: Set<Int>,
        lyrics: ParsedLyrics,
        activeIndex: Int,
        maxLines: Int = defaultLyricExcerptLines
    ) -> Set<Int> {
        let selectable = extractSelectableLyricLines(from: lyrics)
        guard !selectable.isEmpty else { return [] }
        let validIndices = Set(selectable.map(\.index))
        let preserved = currentSelection.intersection(validIndices)
        if !preserved.isEmpty {
            return preserved
        }
        return defaultSelectedLyricIndices(from: lyrics, activeIndex: activeIndex, maxLines: maxLines)
    }

    static func extractLyricExcerpt(
        from lyrics: ParsedLyrics,
        activeIndex: Int,
        maxLines: Int = defaultLyricExcerptLines
    ) -> [String] {
        guard maxLines > 0 else { return [] }
        let selectable = extractSelectableLyricLines(from: lyrics)
        guard !selectable.isEmpty else { return [] }
        let selected = defaultSelectedLyricIndices(from: lyrics, activeIndex: activeIndex, maxLines: maxLines)
        return resolveSelectedLyricLines(from: selectable, selectedIndices: selected)
    }

    static func formatProgressTimestamp(_ ms: Int64) -> String {
        guard ms > 0 else { return "00:00" }
        let totalSeconds = ms / 1000
        let minutes = totalSeconds / 60
        let seconds = totalSeconds % 60
        return String(format: "%02d:%02d", minutes, seconds)
    }

    static func formatHeaderTimestamp(
        positionMs: Int64,
        durationMs: Int64,
        isCompact: Bool
    ) -> String {
        guard durationMs > 0 else { return "" }
        let totalStamp = formatProgressTimestamp(durationMs)
        let clampedPos = min(max(positionMs, 0), durationMs)
        if isCompact || clampedPos <= 0 {
            return totalStamp
        }
        return "\(formatProgressTimestamp(clampedPos)) / \(totalStamp)"
    }

    static func computeProgressFraction(positionMs: Int64, durationMs: Int64) -> Double {
        guard durationMs > 0 else { return 0.0 }
        let clampedPos = min(max(positionMs, 0), durationMs)
        return Double(clampedPos) / Double(durationMs)
    }

    static func lyricBlockFontSize(forLineCount count: Int) -> Double {
        switch count {
        case ...2:
            return 15.0
        case 3:
            return 14.0
        case 4...6:
            return 13.0
        default:
            return 12.0
        }
    }

    static func lyricBlockLineSpacing(forLineCount count: Int) -> Double {
        switch count {
        case ...2:
            return 5.5
        case 3:
            return 4.5
        case 4...6:
            return 3.5
        default:
            return 3.0
        }
    }

    static func buildLyricsCopyText(from lyricLines: [String]) -> String {
        lyricLines
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
            .joined(separator: "\n")
    }

    static func buildShareText(for track: Track, lyricExcerpt: String? = nil) -> String {
        let cleanTitle = track.title.trimmingCharacters(in: .whitespacesAndNewlines)
        let displayTitle = cleanTitle.isEmpty ? "未知曲目" : cleanTitle
        let displayArtist = ArtistParser.fallbackDisplayName(track.artist)

        var parts: [String] = ["《\(displayTitle)》- \(displayArtist)"]

        if let rawExcerpt = lyricExcerpt?.trimmingCharacters(in: .whitespacesAndNewlines),
           !rawExcerpt.isEmpty {
            let compact = rawExcerpt
                .components(separatedBy: .newlines)
                .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                .filter { !$0.isEmpty }
                .joined(separator: " / ")
            if !compact.isEmpty {
                parts.append("「\(compact)」")
            }
        }

        if let officialUrl = buildOfficialTrackUrl(for: track) {
            parts.append(officialUrl)
        }

        parts.append("轻雪音乐 (LX Pure) 下载：\(appDownloadUrl)")
        return parts.joined(separator: "\n")
    }

    static func sanitizedPosterFileName(
        for trackId: String,
        theme: TrackShareTheme = .darkAmbient
    ) -> String {
        let allowed = CharacterSet.alphanumerics.union(CharacterSet(charactersIn: "_-"))
        let cleaned: [Character] = trackId.unicodeScalars
            .map { allowed.contains($0) ? Character($0) : Character("_") }
        let suffix = String(cleaned.prefix(40))
        let safeToken = suffix.isEmpty ? "track" : suffix
        return "\(posterFilePrefix)\(theme.fileToken)_\(safeToken).png"
    }

    private static let instrumentalMarkers: [String] = [
        "纯音乐", "没有填词", "无歌词", "暂无歌词", "instrumental"
    ]

    private static func isNonLyricPlaceholder(_ text: String) -> Bool {
        let lower = text.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
        if lower.isEmpty || lower == "//" || lower == "music" || lower == "纯音乐" {
            return true
        }
        return instrumentalMarkers.contains { marker in
            lower.contains(marker) && lower.count <= 28
        }
    }
}

// MARK: - V2 Gallery Theme Palette Tokens

private struct TrackShareThemeSpec {
    let bgTop: Color
    let bgMid: Color
    let bgBottom: Color
    let ink: Color
    let inkSub: Color
    let inkMuted: Color
    let accent: Color
    let divider: Color
    let progressTrack: Color
    let coverPlaceholderBg: Color
    let coverBorder: Color
    let coverShadow: Color
    let qrBorder: Color
    let swatchFill: Color
    let swatchBorder: Color
    let vinylBody: Color
    let vinylLabel: Color
    let isDark: Bool

    static func spec(for theme: TrackShareTheme) -> TrackShareThemeSpec {
        switch theme {
        case .darkAmbient:
            return TrackShareThemeSpec(
                bgTop: Color(hex: 0x13151C),
                bgMid: Color(hex: 0x0D1016),
                bgBottom: Color(hex: 0x090B10),
                ink: Color(hex: 0xF4F0E8),
                inkSub: Color(hex: 0x9DA8B8),
                inkMuted: Color(hex: 0x9DA8B8).opacity(0.72),
                accent: Color(hex: 0xE6B980),
                divider: Color.white.opacity(0.10),
                progressTrack: Color.white.opacity(0.14),
                coverPlaceholderBg: Color(hex: 0x1B1F2A),
                coverBorder: Color.white.opacity(0.14),
                coverShadow: Color.black.opacity(0.56),
                qrBorder: Color.white.opacity(0.12),
                swatchFill: Color(hex: 0x161922),
                swatchBorder: Color.white.opacity(0.24),
                vinylBody: Color(hex: 0x0F1218),
                vinylLabel: Color(hex: 0xB86B43),
                isDark: true
            )
        case .ivoryPaper:
            return TrackShareThemeSpec(
                bgTop: Color(hex: 0xF8F4EC),
                bgMid: Color(hex: 0xF3EEE4),
                bgBottom: Color(hex: 0xEDE7DA),
                ink: Color(hex: 0x191D24),
                inkSub: Color(hex: 0x5B6472),
                inkMuted: Color(hex: 0x5B6472).opacity(0.74),
                accent: Color(hex: 0x9B5938),
                divider: Color.black.opacity(0.12),
                progressTrack: Color.black.opacity(0.11),
                coverPlaceholderBg: Color(hex: 0xE5DEC9),
                coverBorder: Color.black.opacity(0.10),
                coverShadow: Color.black.opacity(0.20),
                qrBorder: Color.black.opacity(0.12),
                swatchFill: Color(hex: 0xF5F0E6),
                swatchBorder: Color.black.opacity(0.18),
                vinylBody: Color(hex: 0x14171F),
                vinylLabel: Color(hex: 0x9B5938),
                isDark: false
            )
        }
    }
}

// MARK: - V2 Museum-Grade Gallery Poster (360pt @ 3x = 1080px, Preloaded UIImage Only)

struct TrackSharePosterView: View {
    let track: Track
    let lyricLines: [String]
    let coverImage: UIImage?
    let ambientPalette: AmbientPalette
    let theme: TrackShareTheme
    let positionMs: Int64
    let durationMs: Int64

    init(
        track: Track,
        lyricLines: [String],
        coverImage: UIImage?,
        ambientPalette: AmbientPalette,
        theme: TrackShareTheme = .darkAmbient,
        positionMs: Int64 = 0,
        durationMs: Int64 = 0
    ) {
        self.track = track
        self.lyricLines = lyricLines
        self.coverImage = coverImage
        self.ambientPalette = ambientPalette
        self.theme = theme
        self.positionMs = positionMs
        self.durationMs = durationMs
    }

    private var cleanAlbum: String {
        track.album
            .replacingOccurrences(of: "\r\n", with: " ")
            .replacingOccurrences(of: "\r", with: " ")
            .replacingOccurrences(of: "\n", with: " ")
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var effectiveDurationMs: Int64 {
        durationMs > 0 ? durationMs : max(track.durationMs, 0)
    }

    private var effectiveLyricLines: [String] {
        TrackShareFormatter.resolveEffectiveLyricLines(showLyrics: true, selectedLines: lyricLines)
    }

    var body: some View {
        let palette = TrackShareThemeSpec.spec(for: theme)
        let displayArtist = ArtistParser.fallbackDisplayName(track.artist)
        let visibleLyrics = effectiveLyricLines
        let isCompact = visibleLyrics.isEmpty
        let headerStamp: String = {
            if effectiveDurationMs > 0 {
                return TrackShareFormatter.formatHeaderTimestamp(
                    positionMs: positionMs,
                    durationMs: effectiveDurationMs,
                    isCompact: isCompact
                )
            }
            return track.formattedDuration
        }()
        let subtitleText = cleanAlbum.isEmpty ? displayArtist : "\(displayArtist) · \(cleanAlbum)"

        VStack(alignment: .center, spacing: 0) {
            // 1. Ultra-minimal gallery header
            HStack(alignment: .center, spacing: 8) {
                HStack(spacing: 6) {
                    Circle()
                        .fill(palette.accent)
                        .frame(width: 5.5, height: 5.5)
                    Text("LX PURE")
                        .font(.system(size: 9.0, weight: .semibold, design: .monospaced))
                        .foregroundColor(palette.inkSub)
                        .tracking(2.2)
                }

                Spacer(minLength: 8)

                if !headerStamp.isEmpty {
                    Text(headerStamp)
                        .font(.system(size: 9.0, weight: .medium, design: .monospaced))
                        .foregroundColor(palette.inkSub)
                        .lineLimit(1)
                }
            }
            .padding(.bottom, isCompact ? 22 : 18)

            // 2. Centered LP Sleeve + Top-Peeking Vinyl Disc
            TrackShareGalleryVinylStage(
                coverImage: coverImage,
                coverSize: isCompact ? 232 : 212,
                peekHeight: isCompact ? 48 : 42,
                palette: palette
            )
            .padding(.bottom, isCompact ? 22 : 18)

            // 3. Centered Serif Track Title + Muted Artist · Album
            VStack(alignment: .center, spacing: 6) {
                Text(track.title.isEmpty ? "未知曲目" : track.title)
                    .font(.system(size: isCompact ? 27 : 23, weight: .bold, design: .serif))
                    .foregroundColor(palette.ink)
                    .multilineTextAlignment(.center)
                    .lineLimit(2)
                    .fixedSize(horizontal: false, vertical: true)

                Text(subtitleText)
                    .font(.system(size: isCompact ? 13.0 : 12.0, weight: .medium))
                    .foregroundColor(palette.inkSub)
                    .multilineTextAlignment(.center)
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity)
            .padding(.horizontal, 8)
            .padding(.bottom, effectiveDurationMs > 0 ? (isCompact ? 20 : 18) : (isCompact ? 24 : 20))

            // 4. Hair-thin progress horizon line
            if effectiveDurationMs > 0 {
                TrackShareHorizonProgressBar(
                    positionMs: positionMs,
                    durationMs: effectiveDurationMs,
                    palette: palette,
                    showTimestampsBelow: isCompact,
                    miniInline: false
                )
                .padding(.bottom, isCompact ? 22 : 20)
            }

            // 5. Borderless Editorial Lyrics (ONLY when selected & enabled — ZERO box, ZERO placeholder!)
            if !visibleLyrics.isEmpty {
                TrackShareEditorialLyricsView(
                    lyricLines: visibleLyrics,
                    palette: palette
                )
                .padding(.bottom, 22)
            }

            // 6. Quiet 2-line Colophon + Minimal Scannable QR
            TrackShareGalleryColophon(palette: palette)
        }
        .padding(.horizontal, 26)
        .padding(.top, 24)
        .padding(.bottom, 24)
        .frame(width: CGFloat(TrackShareFormatter.posterWidthPoints), alignment: .center)
        .background {
            TrackShareGalleryBackdrop(
                theme: theme,
                palette: palette,
                ambientPalette: ambientPalette
            )
        }
    }
}

private struct TrackShareGalleryBackdrop: View {
    let theme: TrackShareTheme
    let palette: TrackShareThemeSpec
    let ambientPalette: AmbientPalette

    var body: some View {
        ZStack {
            LinearGradient(
                colors: [palette.bgTop, palette.bgMid, palette.bgBottom],
                startPoint: .top,
                endPoint: .bottom
            )

            if theme.isDark {
                // Soft top-center elliptical ambient halo tinted from album palette
                RadialGradient(
                    colors: [
                        ambientPalette.primary.opacity(0.42),
                        ambientPalette.accent.opacity(0.14),
                        Color.clear
                    ],
                    center: UnitPoint(x: 0.5, y: 0.16),
                    startRadius: 12,
                    endRadius: 235
                )
                .scaleEffect(x: 1.25, y: 0.85, anchor: .top)

                RadialGradient(
                    colors: [
                        palette.accent.opacity(0.10),
                        Color.clear
                    ],
                    center: UnitPoint(x: 0.5, y: 0.88),
                    startRadius: 6,
                    endRadius: 210
                )
            } else {
                // Subtle warm gallery radial wash on cotton ivory paper
                RadialGradient(
                    colors: [
                        Color(hex: 0xE2C7A6).opacity(0.30),
                        ambientPalette.primary.opacity(0.08),
                        Color.clear
                    ],
                    center: UnitPoint(x: 0.5, y: 0.18),
                    startRadius: 12,
                    endRadius: 245
                )
                .scaleEffect(x: 1.22, y: 0.88, anchor: .top)

                RadialGradient(
                    colors: [
                        palette.accent.opacity(0.06),
                        Color.clear
                    ],
                    center: UnitPoint(x: 0.5, y: 0.90),
                    startRadius: 8,
                    endRadius: 200
                )
            }
        }
        .clipped()
    }
}

private struct TrackShareGalleryVinylStage: View {
    let coverImage: UIImage?
    let coverSize: CGFloat
    let peekHeight: CGFloat
    let palette: TrackShareThemeSpec

    var body: some View {
        let vinylDiameter = max(coverSize - 10, 44)
        let totalHeight = coverSize + peekHeight

        ZStack(alignment: .top) {
            // Top-peeking microgrooved vinyl disc centered behind the sleeve
            TrackShareVinylDiscCanvas(
                vinylBody: palette.vinylBody,
                labelColor: palette.vinylLabel,
                accentColor: palette.accent
            )
            .frame(width: vinylDiameter, height: vinylDiameter)
            .shadow(color: Color.black.opacity(palette.isDark ? 0.42 : 0.16), radius: 10, x: 0, y: 4)

            // Centered square album sleeve rendered directly from preloaded UIImage
            ZStack {
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .fill(palette.coverPlaceholderBg)

                if let coverImage {
                    Image(uiImage: coverImage)
                        .resizable()
                        .scaledToFill()
                } else {
                    VStack(spacing: 8) {
                        Image(systemName: "music.note")
                            .font(.system(size: coverSize * 0.22, weight: .medium))
                            .foregroundColor(palette.accent.opacity(0.85))
                        Text("LX PURE")
                            .font(.system(size: 10, weight: .bold, design: .monospaced))
                            .foregroundColor(palette.inkMuted)
                            .tracking(2.2)
                    }
                }
            }
            .frame(width: coverSize, height: coverSize)
            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .stroke(palette.coverBorder, lineWidth: 0.85)
            )
            .shadow(color: palette.coverShadow, radius: 18, x: 0, y: 12)
            .offset(y: peekHeight)
        }
        .frame(width: coverSize, height: totalHeight, alignment: .top)
    }
}

private struct TrackShareVinylDiscCanvas: View {
    let vinylBody: Color
    let labelColor: Color
    let accentColor: Color

    var body: some View {
        Canvas { ctx, size in
            guard size.width > 12, size.height > 12 else { return }
            let radius = min(size.width, size.height) * 0.49
            let center = CGPoint(x: size.width * 0.5, y: size.height * 0.5)

            // Matte LP disc base
            ctx.fill(
                JournalCopyHelper.circlePath(center: center, radius: radius),
                with: .color(vinylBody)
            )

            // Subtle metallic sheen along the top-peeking arc
            ctx.fill(
                JournalCopyHelper.circlePath(center: center, radius: radius - 0.5),
                with: .linearGradient(
                    Gradient(colors: [
                        Color.white.opacity(0.16),
                        Color.white.opacity(0.02),
                        Color.clear,
                        Color.white.opacity(0.08)
                    ]),
                    startPoint: CGPoint(x: center.x - radius * 0.72, y: center.y - radius * 0.78),
                    endPoint: CGPoint(x: center.x + radius * 0.72, y: center.y + radius * 0.78)
                )
            )

            // Crisp outer edge highlight
            ctx.stroke(
                JournalCopyHelper.circlePath(center: center, radius: radius - 0.6),
                with: .color(Color.white.opacity(0.18)),
                lineWidth: 0.85
            )

            // Concentric microgrooves
            let grooves: [CGFloat] = [0.94, 0.88, 0.82, 0.76, 0.70, 0.64, 0.58, 0.52]
            for (idx, frac) in grooves.enumerated() {
                let alpha = idx % 2 == 0 ? 0.14 : 0.06
                ctx.stroke(
                    JournalCopyHelper.circlePath(center: center, radius: radius * frac),
                    with: .color(Color.white.opacity(alpha)),
                    lineWidth: 0.55
                )
            }

            // Inner record label & spindle hole
            let labelRadius = radius * 0.34
            ctx.fill(
                JournalCopyHelper.circlePath(center: center, radius: labelRadius),
                with: .color(labelColor)
            )
            ctx.stroke(
                JournalCopyHelper.circlePath(center: center, radius: labelRadius * 0.78),
                with: .color(accentColor.opacity(0.65)),
                lineWidth: 0.7
            )
            ctx.fill(
                JournalCopyHelper.circlePath(center: center, radius: radius * 0.065),
                with: .color(vinylBody)
            )
        }
    }
}

private struct TrackShareHorizonProgressBar: View {
    let positionMs: Int64
    let durationMs: Int64
    let palette: TrackShareThemeSpec
    let showTimestampsBelow: Bool
    let miniInline: Bool

    var body: some View {
        let clampedPosition = min(max(positionMs, 0), max(durationMs, 0))
        let fraction = CGFloat(
            TrackShareFormatter.computeProgressFraction(positionMs: clampedPosition, durationMs: durationMs)
        )
        let leftStamp = TrackShareFormatter.formatProgressTimestamp(clampedPosition)
        let rightStamp = TrackShareFormatter.formatProgressTimestamp(durationMs)

        if miniInline {
            HStack(spacing: 8) {
                Text(leftStamp)
                    .font(.system(size: 9.5, weight: .medium, design: .monospaced))
                    .foregroundColor(palette.inkSub)
                    .lineLimit(1)
                    .fixedSize(horizontal: true, vertical: false)

                horizonCanvas(
                    fraction: fraction,
                    trackHeight: 1.8,
                    dotRadius: 2.6,
                    haloRadius: 4.8
                )
                .frame(maxWidth: .infinity)
                .frame(height: 11)

                Text(rightStamp)
                    .font(.system(size: 9.5, weight: .medium, design: .monospaced))
                    .foregroundColor(palette.inkMuted)
                    .lineLimit(1)
                    .fixedSize(horizontal: true, vertical: false)
            }
        } else {
            VStack(spacing: 6) {
                horizonCanvas(
                    fraction: fraction,
                    trackHeight: 2.0,
                    dotRadius: 3.1,
                    haloRadius: 5.8
                )
                .frame(maxWidth: .infinity)
                .frame(height: 13)

                if showTimestampsBelow {
                    HStack(alignment: .center, spacing: 6) {
                        Text(leftStamp)
                            .font(.system(size: 9.0, weight: .medium, design: .monospaced))
                            .foregroundColor(palette.inkSub)
                            .lineLimit(1)

                        Spacer(minLength: 4)

                        Text(rightStamp)
                            .font(.system(size: 9.0, weight: .medium, design: .monospaced))
                            .foregroundColor(palette.inkMuted)
                            .lineLimit(1)
                    }
                }
            }
        }
    }

    private func horizonCanvas(
        fraction: CGFloat,
        trackHeight: CGFloat,
        dotRadius: CGFloat,
        haloRadius: CGFloat
    ) -> some View {
        Canvas { ctx, size in
            guard size.width > haloRadius * 2 + 4, size.height > trackHeight else { return }
            let insetX = haloRadius
            let trackWidth = size.width - insetX * 2
            let midY = size.height * 0.5
            let corner = trackHeight * 0.5

            let bgRect = CGRect(x: insetX, y: midY - corner, width: trackWidth, height: trackHeight)
            ctx.fill(
                Path(roundedRect: bgRect, cornerRadius: corner),
                with: .color(palette.progressTrack)
            )

            let dotX = insetX + (trackWidth * fraction)
            let fillWidth = max(dotX - insetX, 0)
            if fillWidth > 0.5 {
                let fillCorner = min(corner, fillWidth * 0.5)
                let fillRect = CGRect(x: insetX, y: midY - corner, width: fillWidth, height: trackHeight)
                ctx.fill(
                    Path(roundedRect: fillRect, cornerRadius: fillCorner),
                    with: .linearGradient(
                        Gradient(colors: [palette.accent.opacity(0.60), palette.accent]),
                        startPoint: CGPoint(x: insetX, y: midY),
                        endPoint: CGPoint(x: dotX, y: midY)
                    )
                )
            }

            let dotCenter = CGPoint(x: dotX, y: midY)
            ctx.fill(
                JournalCopyHelper.circlePath(center: dotCenter, radius: haloRadius),
                with: .color(palette.accent.opacity(palette.isDark ? 0.28 : 0.20))
            )
            ctx.fill(
                JournalCopyHelper.circlePath(center: dotCenter, radius: dotRadius),
                with: .color(palette.accent)
            )
            ctx.fill(
                JournalCopyHelper.circlePath(center: dotCenter, radius: max(dotRadius * 0.42, 1.0)),
                with: .color(palette.isDark ? Color.white.opacity(0.92) : palette.bgTop)
            )
        }
    }
}

private struct TrackShareEditorialLyricsView: View {
    let lyricLines: [String]
    let palette: TrackShareThemeSpec

    var body: some View {
        let displayLines = TrackShareFormatter.resolveEffectiveLyricLines(
            showLyrics: true,
            selectedLines: lyricLines
        )

        if !displayLines.isEmpty {
            let baseFontSize = CGFloat(TrackShareFormatter.lyricBlockFontSize(forLineCount: displayLines.count))
            let lineSpacing = CGFloat(TrackShareFormatter.lyricBlockLineSpacing(forLineCount: displayLines.count))
            let rowSpacing: CGFloat = displayLines.count >= 7 ? 4.5 : (displayLines.count >= 4 ? 5.5 : 7.5)

            ZStack(alignment: .topLeading) {
                // Delicate translucent giant quote watermark directly on canvas
                Text("“")
                    .font(.system(size: 56, weight: .bold, design: .serif))
                    .foregroundColor(palette.accent.opacity(0.18))
                    .offset(x: 6, y: -22)

                HStack(alignment: .top, spacing: 12) {
                    // Hair-thin vertical gradient accent bar (2pt = 6px @ 3x)
                    RoundedRectangle(cornerRadius: 1.0, style: .continuous)
                        .fill(
                            LinearGradient(
                                colors: [palette.accent, palette.accent.opacity(0.18)],
                                startPoint: .top,
                                endPoint: .bottom
                            )
                        )
                        .frame(width: 2.0)

                    VStack(alignment: .leading, spacing: rowSpacing) {
                        ForEach(Array(displayLines.enumerated()), id: \.offset) { idx, line in
                            Text(line)
                                .font(.system(
                                    size: idx == 0 ? baseFontSize : max(baseFontSize - 0.6, 12.0),
                                    weight: idx == 0 ? .semibold : .regular,
                                    design: .serif
                                ))
                                .foregroundColor(idx == 0 ? palette.ink : palette.ink.opacity(0.84))
                                .lineSpacing(lineSpacing)
                                .multilineTextAlignment(.leading)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .fixedSize(horizontal: false, vertical: true)
            }
            .padding(.top, 10)
            .padding(.horizontal, 2)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

private struct TrackShareGalleryColophon: View {
    let palette: TrackShareThemeSpec

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Rectangle()
                .fill(palette.divider)
                .frame(height: 0.8)

            HStack(alignment: .center, spacing: 12) {
                VStack(alignment: .leading, spacing: 4) {
                    Text(ReportPosterQRCode.projectBrandTitle)
                        .font(.system(size: 11.5, weight: .bold, design: .serif))
                        .foregroundColor(palette.ink)
                        .lineLimit(1)

                    Text(ReportPosterQRCode.downloadDisplayUrl)
                        .font(.system(size: 8.0, weight: .semibold, design: .monospaced))
                        .foregroundColor(palette.accent)
                        .lineLimit(1)
                        .minimumScaleFactor(0.82)
                }
                .frame(maxWidth: .infinity, alignment: .leading)

                VStack(spacing: 3) {
                    ZStack {
                        RoundedRectangle(cornerRadius: 6, style: .continuous)
                            .fill(Color.white)
                            .frame(width: 48, height: 48)
                            .overlay(
                                RoundedRectangle(cornerRadius: 6, style: .continuous)
                                    .stroke(palette.qrBorder, lineWidth: 0.75)
                            )

                        if let qrImage = ReportPosterQRCode.sharedDownloadQRImage {
                            Image(uiImage: qrImage)
                                .interpolation(.none)
                                .resizable()
                                .scaledToFit()
                                .frame(width: 42, height: 42)
                        }
                    }

                    Text("扫码下载")
                        .font(.system(size: 6.5, weight: .medium))
                        .foregroundColor(palette.inkMuted)
                        .lineLimit(1)
                        .fixedSize(horizontal: true, vertical: false)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

// MARK: - Activity Sheet Wrapper

private struct TrackSharePayload: Identifiable {
    let id = UUID()
    let items: [Any]
}

private struct TrackActivityShareSheet: UIViewControllerRepresentable {
    let items: [Any]

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }

    func updateUIViewController(_ uiViewController: UIActivityViewController, context: Context) {}
}

// MARK: - V2 Unified Interactive Bottom Share Sheet

struct TrackShareSheetView: View {
    let track: Track
    let lyrics: ParsedLyrics
    let activeLyricIndex: Int
    let ambientPalette: AmbientPalette
    let positionMs: Int64
    let durationMs: Int64

    @Environment(\.lxPalette) private var lx

    @State private var selectedTheme: TrackShareTheme = .darkAmbient
    @State private var capturedPositionMs: Int64
    @State private var capturedDurationMs: Int64
    @State private var showLyrics: Bool = true
    @State private var loadedCover: UIImage?
    @State private var loadedCoverUrl: String? = nil
    @State private var isRenderingPoster = false
    @State private var sharePayload: TrackSharePayload?
    @State private var noticeText: String?
    @State private var noticeDismissTask: Task<Void, Never>?
    @State private var selectedLyricIndices: Set<Int> = []
    @State private var initializedLyricKey: String? = nil
    @State private var isLyricPickerExpanded = false

    init(
        track: Track,
        lyrics: ParsedLyrics,
        activeLyricIndex: Int,
        ambientPalette: AmbientPalette,
        positionMs: Int64 = 0,
        durationMs: Int64 = 0
    ) {
        self.track = track
        self.lyrics = lyrics
        self.activeLyricIndex = activeLyricIndex
        self.ambientPalette = ambientPalette
        self.positionMs = positionMs
        self.durationMs = durationMs
        _capturedPositionMs = State(initialValue: max(positionMs, 0))
        _capturedDurationMs = State(initialValue: durationMs > 0 ? durationMs : max(track.durationMs, 0))
    }

    private var lyricSelectionKey: String {
        let firstText = lyrics.lines.first?.text ?? ""
        let lastText = lyrics.lines.last?.text ?? ""
        return "\(track.id)|\(lyrics.lines.count)|\(firstText)|\(lastText)"
    }

    private var selectableLyricLines: [SelectableLyricLine] {
        TrackShareFormatter.extractSelectableLyricLines(from: lyrics)
    }

    private var activeSelectedIndices: Set<Int> {
        if initializedLyricKey == lyricSelectionKey {
            return selectedLyricIndices
        }
        return TrackShareFormatter.defaultSelectedLyricIndices(from: lyrics, activeIndex: activeLyricIndex)
    }

    private var selectedLyricLines: [String] {
        TrackShareFormatter.resolveSelectedLyricLines(
            from: selectableLyricLines,
            selectedIndices: activeSelectedIndices
        )
    }

    private var effectiveLyricLines: [String] {
        TrackShareFormatter.resolveEffectiveLyricLines(
            showLyrics: showLyrics,
            selectedLines: selectedLyricLines
        )
    }

    private static func normalizedCoverUrl(_ url: String?) -> String? {
        guard let trimmed = url?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmed.isEmpty else {
            return nil
        }
        return trimmed
    }

    private var currentCoverImage: UIImage? {
        guard let expectedUrl = Self.normalizedCoverUrl(track.coverUrl),
              loadedCoverUrl == expectedUrl else {
            return nil
        }
        return loadedCover
    }

    var body: some View {
        ZStack(alignment: .bottom) {
            ScrollView(showsIndicators: false) {
                VStack(alignment: .leading, spacing: 16) {
                    // Header: Title + Minimal 2-Theme Circular Swatches ("底色 ● ○")
                    HStack(alignment: .center, spacing: 10) {
                        Text("分享这首歌")
                            .font(.system(size: 18, weight: .bold))
                            .foregroundColor(lx.textPrimary)

                        Spacer(minLength: 8)

                        TrackShareThemeSwatchBar(selectedTheme: $selectedTheme)
                    }

                    // Live Gallery Mini Preview Card
                    TrackShareMiniPreviewCard(
                        track: track,
                        lyricLines: effectiveLyricLines,
                        coverImage: currentCoverImage,
                        ambientPalette: ambientPalette,
                        theme: selectedTheme,
                        positionMs: capturedPositionMs,
                        durationMs: capturedDurationMs
                    )

                    // Inline Lyric Control Bar (when lyrics exist)
                    if !selectableLyricLines.isEmpty {
                        TrackShareLyricPickerSection(
                            selectableLines: selectableLyricLines,
                            selectedIndices: activeSelectedIndices,
                            activeLyricIndex: activeLyricIndex,
                            showLyrics: $showLyrics,
                            isExpanded: $isLyricPickerExpanded,
                            onToggleIndex: { targetIdx in
                                let updated = TrackShareFormatter.toggleLyricSelection(
                                    selectedIndices: activeSelectedIndices,
                                    targetIndex: targetIdx
                                )
                                initializedLyricKey = lyricSelectionKey
                                selectedLyricIndices = updated
                            },
                            onResetToActive: {
                                let defaults = TrackShareFormatter.defaultSelectedLyricIndices(
                                    from: lyrics,
                                    activeIndex: activeLyricIndex
                                )
                                initializedLyricKey = lyricSelectionKey
                                selectedLyricIndices = defaults
                                return selectableLyricLines.first(where: { defaults.contains($0.index) })?.index
                            }
                        )
                    }

                    // Action Hierarchy: Primary Full-Width CTA + Secondary Copy Action
                    VStack(spacing: 10) {
                        Button {
                            renderAndShareImage()
                        } label: {
                            HStack(spacing: 8) {
                                if isRenderingPoster {
                                    ProgressView()
                                        .tint(Color(hex: 0x151310))
                                        .scaleEffect(0.86)
                                } else {
                                    Image(systemName: "photo.on.rectangle.angled")
                                        .font(.system(size: 16, weight: .semibold))
                                }
                                Text(isRenderingPoster ? "正在生成高清海报…" : "分享海报图片")
                                    .font(.system(size: 15.5, weight: .bold))
                                    .lineLimit(1)
                            }
                            .foregroundColor(Color(hex: 0x151310))
                            .frame(maxWidth: .infinity)
                            .frame(height: 50)
                            .background {
                                RoundedRectangle(cornerRadius: 14, style: .continuous)
                                    .fill(
                                        LinearGradient(
                                            colors: [Color(hex: 0xEDD0A2), Color(hex: 0xDFAC6E)],
                                            startPoint: .topLeading,
                                            endPoint: .bottomTrailing
                                        )
                                    )
                            }
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .disabled(isRenderingPoster)

                        Button {
                            let copyText = TrackShareFormatter.buildLyricsCopyText(from: effectiveLyricLines)
                            if copyText.isEmpty {
                                showNotice("暂无可复制的歌词")
                            } else {
                                UIPasteboard.general.string = copyText
                                showNotice("已复制歌词")
                            }
                        } label: {
                            HStack(spacing: 7) {
                                Image(systemName: "doc.on.doc")
                                    .font(.system(size: 14, weight: .semibold))
                                Text("复制文案")
                                    .font(.system(size: 14.5, weight: .semibold))
                                    .lineLimit(1)
                            }
                            .foregroundColor(lx.textPrimary)
                            .frame(maxWidth: .infinity)
                            .frame(height: 44)
                            .background {
                                RoundedRectangle(cornerRadius: 12, style: .continuous)
                                    .fill(lx.surface)
                                    .overlay(
                                        RoundedRectangle(cornerRadius: 12, style: .continuous)
                                            .stroke(lx.hairline, lineWidth: 0.85)
                                    )
                            }
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(.horizontal, 20)
                .padding(.top, 18)
                .padding(.bottom, 28)
            }
            .background {
                lx.surfaceElevated.ignoresSafeArea()
            }

            if let noticeText {
                Text(noticeText)
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundColor(lx.textPrimary)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 10)
                    .background {
                        Capsule()
                            .fill(lx.surface.opacity(0.96))
                            .overlay(
                                Capsule()
                                    .stroke(lx.accent.opacity(0.45), lineWidth: 0.9)
                            )
                    }
                    .shadow(color: Color.black.opacity(0.24), radius: 10, y: 4)
                    .padding(.bottom, 22)
                    .transition(.opacity.combined(with: .move(edge: .bottom)))
            }
        }
        .onAppear {
            if initializedLyricKey != lyricSelectionKey {
                let hasSelectable = !selectableLyricLines.isEmpty
                selectedLyricIndices = TrackShareFormatter.defaultSelectedLyricIndices(
                    from: lyrics,
                    activeIndex: activeLyricIndex
                )
                initializedLyricKey = lyricSelectionKey
                showLyrics = hasSelectable
            }
        }
        .onChange(of: track.id) { _ in
            capturedPositionMs = max(positionMs, 0)
            capturedDurationMs = durationMs > 0 ? durationMs : max(track.durationMs, 0)
            isLyricPickerExpanded = false
            let nextUrl = Self.normalizedCoverUrl(track.coverUrl)
            if loadedCoverUrl != nextUrl {
                loadedCover = nil
                loadedCoverUrl = nil
            }
        }
        .onChange(of: durationMs) { newDuration in
            if capturedDurationMs <= 0 && newDuration > 0 {
                capturedDurationMs = newDuration
            }
        }
        .onChange(of: lyricSelectionKey) { newKey in
            let hasSelectable = !selectableLyricLines.isEmpty
            selectedLyricIndices = TrackShareFormatter.defaultSelectedLyricIndices(
                from: lyrics,
                activeIndex: activeLyricIndex
            )
            initializedLyricKey = newKey
            showLyrics = hasSelectable
            if !hasSelectable {
                isLyricPickerExpanded = false
            }
        }
        .onChange(of: showLyrics) { enabled in
            if !enabled {
                withAnimation(.easeInOut(duration: 0.2)) {
                    isLyricPickerExpanded = false
                }
            } else if activeSelectedIndices.isEmpty && !selectableLyricLines.isEmpty {
                selectedLyricIndices = TrackShareFormatter.resolveSelectionOnEnableLyrics(
                    currentSelection: activeSelectedIndices,
                    lyrics: lyrics,
                    activeIndex: activeLyricIndex
                )
                initializedLyricKey = lyricSelectionKey
            }
        }
        .task(id: "\(track.id)|\(track.coverUrl ?? "")") {
            await preloadCoverIfNeeded()
        }
        .onDisappear {
            noticeDismissTask?.cancel()
        }
        .sheet(item: $sharePayload) { payload in
            TrackActivityShareSheet(items: payload.items)
        }
    }

    @MainActor
    private func loadCoverImage(for normalizedUrl: String) async -> UIImage? {
        if loadedCoverUrl == normalizedUrl, let existing = loadedCover {
            return existing
        }
        if let cached = ImageMemoryCache.shared.cachedImage(for: normalizedUrl, isThumbnail: false) {
            return cached
        }
        return await ImageMemoryCache.shared.loadImage(from: normalizedUrl, isThumbnail: false)
    }

    @MainActor
    private func preloadCoverIfNeeded() async {
        guard let targetUrl = Self.normalizedCoverUrl(track.coverUrl) else {
            loadedCover = nil
            loadedCoverUrl = nil
            return
        }
        if loadedCoverUrl != targetUrl {
            loadedCover = nil
            loadedCoverUrl = nil
        }
        if let cached = ImageMemoryCache.shared.cachedImage(for: targetUrl, isThumbnail: false) {
            loadedCover = cached
            loadedCoverUrl = targetUrl
            return
        }
        let fetched = await ImageMemoryCache.shared.loadImage(from: targetUrl, isThumbnail: false)
        guard !Task.isCancelled, Self.normalizedCoverUrl(track.coverUrl) == targetUrl else {
            return
        }
        loadedCover = fetched
        loadedCoverUrl = fetched != nil ? targetUrl : nil
    }

    @MainActor
    private func renderAndShareImage() {
        guard !isRenderingPoster else { return }
        isRenderingPoster = true

        let trackSnapshot = track
        let lyricsSnapshot = effectiveLyricLines
        let paletteSnapshot = ambientPalette
        let themeSnapshot = selectedTheme
        let positionSnapshot = capturedPositionMs
        let durationSnapshot = capturedDurationMs

        Task { @MainActor in
            defer { isRenderingPoster = false }
            let posterCover: UIImage?
            if let snapshotCoverUrl = Self.normalizedCoverUrl(trackSnapshot.coverUrl) {
                let resolved = await loadCoverImage(for: snapshotCoverUrl)
                if Self.normalizedCoverUrl(track.coverUrl) == snapshotCoverUrl {
                    loadedCover = resolved
                    loadedCoverUrl = resolved != nil ? snapshotCoverUrl : nil
                }
                posterCover = resolved
            } else {
                posterCover = nil
            }
            await Task.yield()

            let posterView = TrackSharePosterView(
                track: trackSnapshot,
                lyricLines: lyricsSnapshot,
                coverImage: posterCover,
                ambientPalette: paletteSnapshot,
                theme: themeSnapshot,
                positionMs: positionSnapshot,
                durationMs: durationSnapshot
            )
            let renderer = ImageRenderer(content: posterView)
            renderer.scale = CGFloat(TrackShareFormatter.posterExportScale)
            renderer.proposedSize = ProposedViewSize(
                width: CGFloat(TrackShareFormatter.posterWidthPoints),
                height: nil
            )

            guard let renderedImage = renderer.uiImage else {
                showNotice("海报图片生成失败，请稍后重试")
                return
            }

            let fileName = TrackShareFormatter.sanitizedPosterFileName(
                for: trackSnapshot.id,
                theme: themeSnapshot
            )
            let savedURL: URL? = await Task.detached(priority: .userInitiated) {
                let tempURL = FileManager.default.temporaryDirectory.appendingPathComponent(fileName)
                guard let pngData = renderedImage.pngData(),
                      (try? pngData.write(to: tempURL, options: .atomic)) != nil else {
                    return nil
                }
                return tempURL
            }.value

            if let savedURL {
                sharePayload = TrackSharePayload(items: [savedURL])
            } else {
                sharePayload = TrackSharePayload(items: [renderedImage])
            }
        }
    }

    @MainActor
    private func showNotice(_ message: String) {
        noticeDismissTask?.cancel()
        withAnimation(.easeInOut(duration: 0.2)) {
            noticeText = message
        }
        noticeDismissTask = Task { @MainActor in
            try? await Task.sleep(nanoseconds: 2_200_000_000)
            guard !Task.isCancelled else { return }
            withAnimation(.easeInOut(duration: 0.2)) {
                noticeText = nil
            }
        }
    }
}

private struct TrackShareThemeSwatchBar: View {
    @Binding var selectedTheme: TrackShareTheme

    @Environment(\.lxPalette) private var lx

    var body: some View {
        HStack(spacing: 8) {
            Text("底色")
                .font(.system(size: 12, weight: .medium))
                .foregroundColor(lx.textSecondary)

            HStack(spacing: 6) {
                ForEach(TrackShareTheme.allCases) { theme in
                    let spec = TrackShareThemeSpec.spec(for: theme)
                    let isSelected = theme == selectedTheme
                    Button {
                        withAnimation(.easeInOut(duration: 0.2)) {
                            selectedTheme = theme
                        }
                    } label: {
                        ZStack {
                            Circle()
                                .fill(spec.swatchFill)
                                .frame(width: 20, height: 20)
                                .overlay(
                                    Circle()
                                        .stroke(
                                            isSelected ? spec.accent : spec.swatchBorder,
                                            lineWidth: isSelected ? 2.0 : 1.0
                                        )
                                )

                            if isSelected {
                                Circle()
                                    .fill(spec.accent)
                                    .frame(width: 5.5, height: 5.5)
                            }
                        }
                        .frame(width: 26, height: 26)
                        .contentShape(Circle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("海报底色：\(theme.title)")
                }
            }
        }
    }
}

private struct TrackShareMiniPreviewCard: View {
    let track: Track
    let lyricLines: [String]
    let coverImage: UIImage?
    let ambientPalette: AmbientPalette
    let theme: TrackShareTheme
    let positionMs: Int64
    let durationMs: Int64

    private var cleanAlbum: String {
        track.album
            .replacingOccurrences(of: "\r\n", with: " ")
            .replacingOccurrences(of: "\r", with: " ")
            .replacingOccurrences(of: "\n", with: " ")
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var effectiveDurationMs: Int64 {
        durationMs > 0 ? durationMs : max(track.durationMs, 0)
    }

    private var effectiveLyricLines: [String] {
        TrackShareFormatter.resolveEffectiveLyricLines(showLyrics: true, selectedLines: lyricLines)
    }

    var body: some View {
        let palette = TrackShareThemeSpec.spec(for: theme)
        let displayArtist = ArtistParser.fallbackDisplayName(track.artist)
        let visibleLyrics = effectiveLyricLines
        let durationStamp = effectiveDurationMs > 0
            ? TrackShareFormatter.formatProgressTimestamp(effectiveDurationMs)
            : track.formattedDuration

        VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .center, spacing: 13) {
                // Top-peeking mini vinyl disc + rounded album sleeve
                ZStack(alignment: .top) {
                    TrackShareVinylDiscCanvas(
                        vinylBody: palette.vinylBody,
                        labelColor: palette.vinylLabel,
                        accentColor: palette.accent
                    )
                    .frame(width: 50, height: 50)

                    ZStack {
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .fill(palette.coverPlaceholderBg)
                        if let coverImage {
                            Image(uiImage: coverImage)
                                .resizable()
                                .scaledToFill()
                        } else {
                            Image(systemName: "music.note")
                                .font(.system(size: 19, weight: .medium))
                                .foregroundColor(palette.accent)
                        }
                    }
                    .frame(width: 54, height: 54)
                    .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                    .overlay(
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .stroke(palette.coverBorder, lineWidth: 0.7)
                    )
                    .shadow(color: palette.coverShadow.opacity(0.65), radius: 6, x: 0, y: 4)
                    .offset(y: 12)
                }
                .frame(width: 54, height: 66, alignment: .top)

                VStack(alignment: .leading, spacing: 4) {
                    HStack(alignment: .firstTextBaseline, spacing: 6) {
                        Text(track.title.isEmpty ? "未知曲目" : track.title)
                            .font(.system(size: 16, weight: .bold, design: .serif))
                            .foregroundColor(palette.ink)
                            .lineLimit(1)

                        Spacer(minLength: 4)

                        if !durationStamp.isEmpty {
                            Text(durationStamp)
                                .font(.system(size: 10, weight: .medium, design: .monospaced))
                                .foregroundColor(palette.inkMuted)
                                .lineLimit(1)
                        }
                    }

                    Text(cleanAlbum.isEmpty ? displayArtist : "\(displayArtist) · \(cleanAlbum)")
                        .font(.system(size: 12))
                        .foregroundColor(palette.inkSub)
                        .lineLimit(1)

                    HStack(spacing: 5) {
                        Circle()
                            .fill(palette.accent)
                            .frame(width: 4.5, height: 4.5)
                        Text("LX PURE · \(theme.title)")
                            .font(.system(size: 9.5, weight: .semibold, design: .monospaced))
                            .foregroundColor(palette.accent)
                            .lineLimit(1)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }

            if effectiveDurationMs > 0 {
                TrackShareHorizonProgressBar(
                    positionMs: positionMs,
                    durationMs: effectiveDurationMs,
                    palette: palette,
                    showTimestampsBelow: false,
                    miniInline: true
                )
            }

            // Borderless lyric strip with vertical accent hairline (NO box-in-box!)
            if !visibleLyrics.isEmpty {
                HStack(alignment: .top, spacing: 9) {
                    RoundedRectangle(cornerRadius: 1.0, style: .continuous)
                        .fill(
                            LinearGradient(
                                colors: [palette.accent, palette.accent.opacity(0.20)],
                                startPoint: .top,
                                endPoint: .bottom
                            )
                        )
                        .frame(width: 2.0)

                    Text(visibleLyrics.joined(separator: "\n"))
                        .font(.system(size: 12.0, weight: .regular, design: .serif))
                        .foregroundColor(palette.ink.opacity(0.92))
                        .lineSpacing(3.5)
                        .lineLimit(6)
                        .truncationMode(.tail)
                        .multilineTextAlignment(.leading)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                .fixedSize(horizontal: false, vertical: true)
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background {
            TrackShareGalleryBackdrop(
                theme: theme,
                palette: palette,
                ambientPalette: ambientPalette
            )
            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .stroke(palette.divider, lineWidth: 0.85)
            )
        }
    }
}

private struct TrackShareLyricPickerSection: View {
    let selectableLines: [SelectableLyricLine]
    let selectedIndices: Set<Int>
    let activeLyricIndex: Int
    @Binding var showLyrics: Bool
    @Binding var isExpanded: Bool
    let onToggleIndex: (Int) -> Void
    let onResetToActive: () -> Int?

    @Environment(\.lxPalette) private var lx

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 8) {
                HStack(spacing: 8) {
                    Image(systemName: "text.quote")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundColor(showLyrics ? lx.accent : lx.textTertiary)

                    Text("携带歌词")
                        .font(.system(size: 13.5, weight: .semibold))
                        .foregroundColor(lx.textPrimary)
                        .lineLimit(1)

                    Toggle(
                        "携带歌词",
                        isOn: Binding(
                            get: { showLyrics },
                            set: { newValue in
                                withAnimation(.easeInOut(duration: 0.2)) {
                                    showLyrics = newValue
                                    if !newValue {
                                        isExpanded = false
                                    }
                                }
                            }
                        )
                    )
                    .labelsHidden()
                    .tint(lx.accent)
                    .scaleEffect(0.84, anchor: .leading)
                }

                Spacer(minLength: 6)

                if showLyrics {
                    Button {
                        withAnimation(.easeInOut(duration: 0.2)) {
                            isExpanded.toggle()
                        }
                    } label: {
                        HStack(spacing: 4) {
                            Text(isExpanded ? "完成选词" : "更换歌词")
                                .font(.system(size: 12, weight: .semibold))
                                .lineLimit(1)
                            Image(systemName: isExpanded ? "chevron.up" : "chevron.down")
                                .font(.system(size: 10, weight: .semibold))
                        }
                        .foregroundColor(isExpanded ? lx.onAccent : lx.accent)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 6)
                        .background {
                            Capsule()
                                .fill(isExpanded ? lx.accent : lx.accentSoft)
                        }
                    }
                    .buttonStyle(.plain)
                }
            }

            if showLyrics && isExpanded {
                ScrollViewReader { proxy in
                    VStack(alignment: .leading, spacing: 8) {
                        HStack(spacing: 8) {
                            Text("自由勾选要展示的歌词")
                                .font(.system(size: 11.5))
                                .foregroundColor(lx.textTertiary)
                                .lineLimit(1)
                            Spacer(minLength: 4)
                            Button {
                                if let anchor = onResetToActive() {
                                    withAnimation(.easeInOut(duration: 0.2)) {
                                        proxy.scrollTo(anchor, anchor: .center)
                                    }
                                }
                            } label: {
                                Text("恢复当前句")
                                    .font(.system(size: 11.5, weight: .semibold))
                                    .foregroundColor(lx.accent)
                                    .padding(.horizontal, 8)
                                    .padding(.vertical, 4)
                                    .background {
                                        Capsule()
                                            .fill(lx.accentSoft)
                                    }
                            }
                            .buttonStyle(.plain)
                        }

                        ScrollView(showsIndicators: true) {
                            LazyVStack(alignment: .leading, spacing: 4) {
                                ForEach(selectableLines) { item in
                                    let isSelected = selectedIndices.contains(item.index)
                                    Button {
                                        onToggleIndex(item.index)
                                    } label: {
                                        HStack(spacing: 10) {
                                            Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                                                .font(.system(size: 16, weight: .medium))
                                                .foregroundColor(
                                                    isSelected ? lx.accent : lx.textTertiary.opacity(0.85)
                                                )

                                            Text(item.text)
                                                .font(.system(size: 13.5, weight: isSelected ? .semibold : .regular))
                                                .foregroundColor(
                                                    isSelected ? lx.textPrimary : lx.textSecondary
                                                )
                                                .lineLimit(2)
                                                .multilineTextAlignment(.leading)
                                                .frame(maxWidth: .infinity, alignment: .leading)
                                        }
                                        .padding(.horizontal, 10)
                                        .padding(.vertical, 8)
                                        .background {
                                            RoundedRectangle(cornerRadius: 10, style: .continuous)
                                                .fill(isSelected ? lx.accentSoft.opacity(0.85) : Color.clear)
                                        }
                                        .contentShape(Rectangle())
                                    }
                                    .buttonStyle(.plain)
                                    .id(item.index)
                                }
                            }
                            .padding(.vertical, 2)
                        }
                        .frame(height: 216)
                        .onAppear {
                            let firstSelected = selectableLines.first(where: { selectedIndices.contains($0.index) })?.index
                            let anchor = firstSelected ?? selectableLines.first(where: { $0.index >= activeLyricIndex })?.index
                            if let anchor {
                                DispatchQueue.main.async {
                                    proxy.scrollTo(anchor, anchor: .center)
                                }
                            }
                        }
                    }
                }
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 11)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background {
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .fill(lx.surface)
                .overlay(
                    RoundedRectangle(cornerRadius: 14, style: .continuous)
                        .stroke(lx.hairline, lineWidth: 0.85)
                )
        }
    }
}
