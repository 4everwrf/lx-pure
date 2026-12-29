import SwiftUI
import UIKit

// MARK: - Edition 3: Annual Replay Viral V2 (撞色年鉴 · 8-Band POP Yearbook)
//
// The in-app page (`AnnualReplayScrollBody`) and the exported long poster (`AnnualReplayPosterView`)
// render the SAME `AnnualChapterStack` views via `AnnualRenderContext` so page and poster stay
// 100% visually in sync. The poster variant uses pre-loaded cover images, scaled metrics,
// no interactive controls, and the 2-line LX Pure QR colophon.

internal enum AnnualCopyHelper {
    static func timeMetaphor(for report: ListeningReport) -> String {
        let hours = Double(max(report.totalListenedMs, 0)) / 3_600_000.0
        let totalMinutes = max(report.totalListenedMs, 0) / 60_000
        if hours >= 24.0 {
            return String(format: "这一年，你在轻雪的旋律里度过了 %.1f 个昼夜", hours / 24.0)
        }
        if totalMinutes >= 42 {
            let albums = max(Int((Double(totalMinutes) / 42.0).rounded()), 1)
            return "足以伴你完整听完 \(albums) 张黑胶专辑"
        }
        return "每一段被点亮的旋律，都为 \(report.year) 留下了专属回声"
    }

    static func songOfYearCaption(_ stat: RankedTrackStat) -> String {
        let listenedMs = stat.listenedMs
        if listenedMs >= 3_600_000 {
            let hours = Double(listenedMs) / 3_600_000.0
            let roundedTenth = (hours * 10.0).rounded() / 10.0
            let hourText: String
            if roundedTenth == roundedTenth.rounded(.down) {
                hourText = "\(Int(roundedTenth))"
            } else {
                hourText = String(format: "%.1f", roundedTenth)
            }
            return "这一年播放 \(stat.playCount) 次 · 陪伴你 \(hourText) 小时"
        }
        if listenedMs >= 60_000 {
            let minutes = max(listenedMs / 60_000, 1)
            return "这一年播放 \(stat.playCount) 次 · 陪伴你 \(minutes) 分钟"
        }
        if listenedMs > 0 {
            let seconds = max(1, Int((Double(listenedMs) / 1_000.0).rounded()))
            return "这一年播放 \(stat.playCount) 次 · 陪伴你 \(seconds) 秒"
        }
        return "这一年播放 \(stat.playCount) 次 · 初次心动相遇"
    }

    static func formatQuarterMinutes(_ minutes: Int) -> String {
        if minutes <= 0 { return "0m" }
        if minutes >= 60 {
            let hours = Double(minutes) / 60.0
            return hours >= 10.0 ? "\(Int(hours.rounded()))h" : String(format: "%.1fh", hours)
        }
        return "\(minutes)m"
    }

    static func sharePercentText(_ part: Int64, total: Int64) -> String {
        guard total > 0 else { return "0.0%" }
        let ratio = min(max(Double(max(part, 0)) / Double(total), 0.0), 1.0)
        return String(format: "%.1f%%", ratio * 100.0)
    }

    static func peakMonthMinutes(for report: ListeningReport) -> Int {
        guard let peak = report.peakMonth, peak >= 1, peak <= report.monthlyMinutes.count else {
            return 0
        }
        return max(report.monthlyMinutes[peak - 1], 0)
    }
}

// MARK: - Render Context (page vs poster)

private struct AnnualRenderContext {
    let report: ListeningReport
    let skin: AnnualReportSkin
    let dateStamp: String
    let isPoster: Bool
    let posterCoverImages: [String: UIImage]
    let currentPlayingTrackId: String?
    let isPlaying: Bool
    let onTapTrack: ((Track) -> Void)?
    let calendar: [AnnualMonthCalendar]

    /// Poster metrics are scaled down so the 360pt-wide long image stays crisp and well-proportioned.
    func s(_ value: CGFloat) -> CGFloat {
        isPoster ? value * 0.76 : value
    }

    func palette(_ band: AnnualBand) -> AnnualBandPalette {
        skin.palette(band)
    }

    func isCurrent(_ track: Track) -> Bool {
        currentPlayingTrackId == track.id
    }

    func isPlayingNow(_ track: Track) -> Bool {
        isPlaying && currentPlayingTrackId == track.id
    }

    func tapAction(_ track: Track?) -> (() -> Void)? {
        guard !isPoster, let track, let handler = onTapTrack else { return nil }
        return { handler(track) }
    }

    var hasAnyMoment: Bool {
        report.firstTrackOfYear != nil ||
            report.busiestDay != nil ||
            report.latestNightMoment != nil ||
            report.singleDayObsession != nil
    }

    var festivalArtists: [RankedArtistStat] {
        report.festivalLineupArtists.isEmpty ? report.topArtists : report.festivalLineupArtists
    }
}

// MARK: - In-Screen Annual Replay Scroll Body

struct AnnualReplayScrollBody: View {
    let report: ListeningReport
    let dateStamp: String
    var style: AnnualReportStyle = .pop
    let currentPlayingTrackId: String?
    let isPlaying: Bool
    let isExportingPoster: Bool
    let onTapTrack: (Track) -> Void
    let onExportPoster: () -> Void

    var body: some View {
        let skin = AnnualReportSkin(style: style)
        let calendar = AnnualReportLogic.buildAnnualCalendar(
            year: report.year,
            activeDayKeys: report.activeDayKeys,
            today: Date(),
            timeZone: .current
        )
        let ctx = AnnualRenderContext(
            report: report,
            skin: skin,
            dateStamp: dateStamp,
            isPoster: false,
            posterCoverImages: [:],
            currentPlayingTrackId: currentPlayingTrackId,
            isPlaying: isPlaying,
            onTapTrack: onTapTrack,
            calendar: calendar
        )

        ScrollView(.vertical, showsIndicators: false) {
            AnnualChapterStack(
                ctx: ctx,
                isExportingPoster: isExportingPoster,
                onExportPoster: onExportPoster
            )
        }
        .background {
            VStack(spacing: 0) {
                skin.palette(.pass).bg
                skin.palette(.epilogue).bg
            }
            .ignoresSafeArea()
        }
    }
}

// MARK: - Full-Length Exportable Annual Long Poster (360 × naturalHeight @ 3x = 1080 × fullHeight)

struct AnnualReplayPosterView: View {
    let report: ListeningReport
    let dateStamp: String
    let posterCoverImages: [String: UIImage]
    var style: AnnualReportStyle = .pop

    var body: some View {
        let calendar = AnnualReportLogic.buildAnnualCalendar(
            year: report.year,
            activeDayKeys: report.activeDayKeys,
            today: Date(),
            timeZone: .current
        )
        let ctx = AnnualRenderContext(
            report: report,
            skin: AnnualReportSkin(style: style),
            dateStamp: dateStamp,
            isPoster: true,
            posterCoverImages: posterCoverImages,
            currentPlayingTrackId: nil,
            isPlaying: false,
            onTapTrack: nil,
            calendar: calendar
        )

        AnnualChapterStack(
            ctx: ctx,
            isExportingPoster: false,
            onExportPoster: nil
        )
        .frame(width: 360, alignment: .topLeading)
    }
}

// MARK: - 8-Band Chapter Stack (shared by page and poster)

private struct AnnualChapterStack: View {
    let ctx: AnnualRenderContext
    let isExportingPoster: Bool
    let onExportPoster: (() -> Void)?

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            AnnualPassBand(ctx: ctx)
            if ctx.hasAnyMoment {
                AnnualMomentsBand(ctx: ctx)
            }
            AnnualCalendarBand(ctx: ctx)
            AnnualSeasonsBand(ctx: ctx)
            if !ctx.report.topTracks.isEmpty {
                AnnualSongBand(ctx: ctx)
            }
            if !ctx.festivalArtists.isEmpty {
                AnnualFestivalBand(ctx: ctx)
            }
            AnnualAwardsBand(ctx: ctx)
            AnnualEpilogueBand(
                ctx: ctx,
                isExportingPoster: isExportingPoster,
                onExportPoster: onExportPoster
            )
        }
        .frame(maxWidth: .infinity, alignment: .topLeading)
    }
}

// MARK: - Shared Neo-Brutalist Primitives

private struct AnnualBandContainer<Content: View>: View {
    let palette: AnnualBandPalette
    let ctx: AnnualRenderContext
    let topPadding: CGFloat
    let bottomPadding: CGFloat
    let content: Content

    init(
        palette: AnnualBandPalette,
        ctx: AnnualRenderContext,
        topPadding: CGFloat = 28,
        bottomPadding: CGFloat = 30,
        @ViewBuilder content: () -> Content
    ) {
        self.palette = palette
        self.ctx = ctx
        self.topPadding = topPadding
        self.bottomPadding = bottomPadding
        self.content = content()
    }

    var body: some View {
        content
            .padding(.horizontal, ctx.s(20))
            .padding(.top, ctx.s(topPadding))
            .padding(.bottom, ctx.s(bottomPadding))
            .frame(maxWidth: .infinity, alignment: .leading)
            .background { palette.bg }
    }
}

private struct AnnualTappable<Content: View>: View {
    let action: (() -> Void)?
    let content: Content

    init(action: (() -> Void)?, @ViewBuilder content: () -> Content) {
        self.action = action
        self.content = content()
    }

    var body: some View {
        if let action {
            Button(action: action) {
                content
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
        } else {
            content
        }
    }
}

private struct AnnualHorizontalLineShape: Shape {
    func path(in rect: CGRect) -> Path {
        var path = Path()
        path.move(to: CGPoint(x: rect.minX, y: rect.midY))
        path.addLine(to: CGPoint(x: rect.maxX, y: rect.midY))
        return path
    }
}

private struct AnnualNeoShadowBox<Content: View>: View {
    let fill: Color
    let borderColor: Color
    let borderWidth: CGFloat
    let shadowOffset: CGFloat
    let cornerRadius: CGFloat
    let content: Content

    init(
        fill: Color,
        borderColor: Color = Color(hex: AnnualReportSkin.popBlockHex),
        borderWidth: CGFloat = 2,
        shadowOffset: CGFloat = 4,
        cornerRadius: CGFloat = 6,
        @ViewBuilder content: () -> Content
    ) {
        self.fill = fill
        self.borderColor = borderColor
        self.borderWidth = borderWidth
        self.shadowOffset = shadowOffset
        self.cornerRadius = cornerRadius
        self.content = content()
    }

    var body: some View {
        content
            .background(
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .fill(fill)
            )
            .overlay(
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .strokeBorder(borderColor, lineWidth: borderWidth)
            )
            .background(
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .fill(borderColor)
                    .offset(x: shadowOffset, y: shadowOffset)
            )
            .padding(.trailing, shadowOffset)
            .padding(.bottom, shadowOffset)
    }
}

private struct AnnualKicker: View {
    let index: String
    let zh: String
    let en: String
    let palette: AnnualBandPalette
    let ctx: AnnualRenderContext

    var body: some View {
        let skin = ctx.skin
        let prefixColor: Color = palette.accentHex == palette.bgHex ? palette.accent2 : palette.accent
        let prefix = Text(skin.kickerPrefix(index: index)).foregroundColor(prefixColor)
        let tail = Text("  \(zh) / \(en)").foregroundColor(palette.ink)

        VStack(alignment: .leading, spacing: ctx.s(9)) {
            Rectangle()
                .fill(palette.ink)
                .frame(height: 2)

            (prefix + tail)
                .font(skin.kicker(ctx.s(10.5)))
                .tracking(skin.kickerTracking)
                .lineLimit(1)
                .minimumScaleFactor(0.7)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

private struct AnnualStatEntry {
    let value: String
    let label: String
}

private struct AnnualCover: View {
    let url: String?
    let size: CGFloat
    let cornerRadius: CGFloat
    let ctx: AnnualRenderContext
    var placeholderSymbol: String = "music.note"
    var isThumbnail: Bool = false

    var body: some View {
        if ctx.isPoster {
            posterImage
        } else {
            AlbumArtworkView(
                url: url,
                size: size,
                cornerRadius: cornerRadius,
                isThumbnail: isThumbnail
            )
        }
    }

    private var posterImage: some View {
        Group {
            if let image = lookupPosterCover(url, in: ctx.posterCoverImages) {
                Image(uiImage: image)
                    .resizable()
                    .scaledToFill()
            } else {
                ZStack {
                    Color(hex: 0x1A1F2B)
                    Image(systemName: placeholderSymbol)
                        .font(.system(size: max(size * 0.3, 9)))
                        .foregroundColor(Color(hex: 0xFFD23F))
                }
            }
        }
        .frame(width: size, height: size)
        .clipShape(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
    }
}

private struct AnnualPlayBadge: View {
    let isPlaying: Bool
    let fillColor: Color
    let iconColor: Color
    let size: CGFloat

    var body: some View {
        ZStack {
            Circle()
                .fill(fillColor)
                .frame(width: size, height: size)
            if isPlaying {
                JournalEqualizerBars(color: iconColor, active: true, barHeight: max(size * 0.36, 8))
            } else {
                Image(systemName: "play.fill")
                    .font(.system(size: max(size * 0.34, 9), weight: .bold))
                    .foregroundColor(iconColor)
                    .offset(x: 1)
            }
        }
        .frame(width: size, height: size)
    }
}

private struct AnnualPopFeatureArtwork: View {
    let url: String?
    let coverSize: CGFloat
    let shadowOffset: CGFloat
    let ctx: AnnualRenderContext
    let showNo1Sticker: Bool
    let badgePlaying: Bool?

    var body: some View {
        let block = ctx.skin.popBlock
        ZStack(alignment: .topLeading) {
            Rectangle()
                .fill(block)
                .frame(width: coverSize, height: coverSize)
                .offset(x: shadowOffset, y: shadowOffset)

            AnnualCover(url: url, size: coverSize, cornerRadius: 0, ctx: ctx)
                .overlay(
                    Rectangle()
                        .strokeBorder(block, lineWidth: 2)
                )
                .overlay(alignment: .topLeading) {
                    if showNo1Sticker {
                        Text("NO.1")
                            .font(.system(size: ctx.s(10), weight: .black, design: .monospaced))
                            .foregroundColor(Color.white)
                            .padding(.horizontal, ctx.s(6))
                            .padding(.vertical, ctx.s(2.5))
                            .background(Color(hex: 0xFF4B2B))
                            .overlay(
                                Rectangle()
                                    .strokeBorder(block, lineWidth: 1.5)
                            )
                            .offset(x: -ctx.s(4), y: -ctx.s(4))
                    }
                }
                .overlay(alignment: .bottomTrailing) {
                    if let badgePlaying {
                        AnnualPlayBadge(
                            isPlaying: badgePlaying,
                            fillColor: block,
                            iconColor: Color(hex: 0xFFD23F),
                            size: ctx.s(30)
                        )
                        .padding(ctx.s(6))
                    }
                }
        }
        .padding(.trailing, shadowOffset)
        .padding(.bottom, shadowOffset)
    }
}

// MARK: - Band 00: PASS (2026 年度声音通票 — Physical Concert Ticket Stub)

private struct AnnualPassBand: View {
    let ctx: AnnualRenderContext

    var body: some View {
        let report = ctx.report
        let p = ctx.palette(.pass)

        AnnualBandContainer(palette: p, ctx: ctx, topPadding: ctx.isPoster ? 18 : 16, bottomPadding: 28) {
            VStack(alignment: .leading, spacing: ctx.s(12)) {
                if ctx.isPoster {
                    HStack {
                        Text(verbatim: "LX PURE YEARBOOK // \(String(report.year))")
                            .font(ctx.skin.kicker(ctx.s(9.5)))
                            .foregroundColor(p.ink)
                            .tracking(1.2)
                        Spacer(minLength: 6)
                        Text(verbatim: ctx.dateStamp)
                            .font(.system(size: ctx.s(9.5), weight: .bold, design: .monospaced))
                            .foregroundColor(p.sub)
                            .lineLimit(1)
                    }
                }

                AnnualSoundPassTicketCard(ctx: ctx, palette: p)
            }
        }
    }
}

private struct AnnualSoundPassTicketCard: View {
    let ctx: AnnualRenderContext
    let palette: AnnualBandPalette

    var body: some View {
        let report = ctx.report
        let block = ctx.skin.popBlock
        let shadowOffset: CGFloat = ctx.isPoster ? 4.5 : 6
        let totalHours = Int((Double(max(report.totalListenedMs, 0)) / 3_600_000.0).rounded())
        let serialNum = totalHours > 0 ? totalHours : max(report.totalPlayCount, 1)
        let serialText = String(format: "#%04d-%04d", report.year, min(serialNum, 9999))
        let topTrack = report.topTracks.first?.track
        let heroCoverUrl = topTrack?.coverUrl ?? report.topArtists.first?.coverUrl
        let badgePlaying: Bool? = (topTrack != nil && !ctx.isPoster)
            ? (topTrack.map { ctx.isPlayingNow($0) } ?? false)
            : nil
        let stats: [AnnualStatEntry] = [
            AnnualStatEntry(value: AnnualReportLogic.formatAnnualCount(report.totalPlayCount), label: "累计播放"),
            AnnualStatEntry(value: AnnualReportLogic.formatAnnualCount(report.uniqueTrackCount), label: "年度曲目"),
            AnnualStatEntry(value: AnnualReportLogic.formatAnnualCount(report.uniqueArtistCount), label: "相遇歌手"),
            AnnualStatEntry(value: AnnualReportLogic.formatAnnualCount(report.activeDays), label: "活跃天数")
        ]

        VStack(alignment: .leading, spacing: 0) {
            // Top dark pass banner
            HStack(alignment: .center, spacing: 8) {
                Text(verbatim: "LX PURE · \(String(report.year)) SOUND PASS")
                    .font(.system(size: ctx.s(10), weight: .black, design: .monospaced))
                    .foregroundColor(palette.bg)
                    .tracking(1.0)
                    .lineLimit(1)
                    .minimumScaleFactor(0.75)

                Spacer(minLength: 4)

                Text(verbatim: serialText)
                    .font(.system(size: ctx.s(10.5), weight: .black, design: .monospaced))
                    .foregroundColor(Color.white)
                    .lineLimit(1)
            }
            .padding(.horizontal, ctx.s(14))
            .padding(.vertical, ctx.s(9))
            .background(block)

            // Upper ticket stub: giant year + persona + black tags
            AnnualPassUpperStub(report: report, palette: palette, ctx: ctx)
                .padding(.horizontal, ctx.s(16))
                .padding(.top, ctx.s(14))
                .padding(.bottom, ctx.s(14))
                .background(ctx.skin.warmPaper)
                .overlay(alignment: .leading) {
                    Rectangle().fill(block).frame(width: 2)
                }
                .overlay(alignment: .trailing) {
                    Rectangle().fill(block).frame(width: 2)
                }

            // Semicircular side cutouts + dashed tear line
            AnnualTicketNotchDivider(
                bandBg: palette.bg,
                ticketBg: ctx.skin.warmPaper,
                ink: block,
                notchRadius: ctx.s(10)
            )

            // Lower ticket stub: Top-1 cover + duration + metaphor + barcode + 4-column grid
            VStack(alignment: .leading, spacing: ctx.s(14)) {
                AnnualPassDurationRow(
                    report: report,
                    topTrack: topTrack,
                    heroCoverUrl: heroCoverUrl,
                    badgePlaying: badgePlaying,
                    palette: palette,
                    ctx: ctx
                )

                AnnualTicketBarcodeStrip(
                    year: report.year,
                    seed: report.totalPlayCount &+ report.uniqueTrackCount &* 13,
                    ink: block,
                    ctx: ctx
                )

                AnnualPassStatGrid(items: stats, ink: block, sub: palette.sub, ctx: ctx)
            }
            .padding(.horizontal, ctx.s(16))
            .padding(.top, ctx.s(12))
            .padding(.bottom, ctx.s(16))
            .background(ctx.skin.warmPaper)
            .overlay(alignment: .leading) {
                Rectangle().fill(block).frame(width: 2)
            }
            .overlay(alignment: .trailing) {
                Rectangle().fill(block).frame(width: 2)
            }
            .overlay(alignment: .bottom) {
                Rectangle().fill(block).frame(height: 2)
            }
        }
        .background(
            Rectangle()
                .fill(block)
                .offset(x: shadowOffset, y: shadowOffset)
        )
        .padding(.trailing, shadowOffset)
        .padding(.bottom, shadowOffset)
    }
}

private struct AnnualPassUpperStub: View {
    let report: ListeningReport
    let palette: AnnualBandPalette
    let ctx: AnnualRenderContext

    var body: some View {
        let skin = ctx.skin
        let block = skin.popBlock

        VStack(alignment: .leading, spacing: ctx.s(10)) {
            HStack(alignment: .top, spacing: ctx.s(8)) {
                Text(verbatim: String(report.year))
                    .font(.system(size: ctx.s(82), weight: .black, design: .default))
                    .tracking(-3)
                    .foregroundColor(block)
                    .lineLimit(1)
                    .minimumScaleFactor(0.5)

                Spacer(minLength: 4)

                VStack(alignment: .trailing, spacing: ctx.s(4)) {
                    Text("ADMIT ONE")
                        .font(.system(size: ctx.s(9), weight: .black, design: .monospaced))
                        .foregroundColor(Color.white)
                        .padding(.horizontal, ctx.s(7))
                        .padding(.vertical, ctx.s(3.5))
                        .background(palette.accent)
                        .overlay(Rectangle().strokeBorder(block, lineWidth: 1.5))
                        .rotationEffect(.degrees(3))

                    Text("撞色年鉴")
                        .font(.system(size: ctx.s(10), weight: .heavy))
                        .foregroundColor(palette.sub)
                }
                .padding(.top, ctx.s(8))
            }

            Text(report.persona.title)
                .font(skin.display(ctx.s(26)))
                .tracking(skin.displayTracking)
                .foregroundColor(block)
                .fixedSize(horizontal: false, vertical: true)

            Text(report.persona.subtitle)
                .font(skin.body(ctx.s(13)))
                .foregroundColor(palette.sub)
                .lineSpacing(ctx.s(4))
                .fixedSize(horizontal: false, vertical: true)

            if !report.persona.tags.isEmpty {
                ReportFlowLayout(spacing: ctx.s(7), lineSpacing: ctx.s(7)) {
                    ForEach(Array(report.persona.tags.enumerated()), id: \.offset) { idx, tag in
                        Text(tag)
                            .font(.system(size: ctx.s(11.5), weight: .heavy))
                            .foregroundColor(idx == 0 ? palette.bg : Color.white)
                            .lineLimit(1)
                            .padding(.horizontal, ctx.s(8.5))
                            .padding(.vertical, ctx.s(4.5))
                            .background(
                                RoundedRectangle(cornerRadius: 3, style: .continuous)
                                    .fill(block)
                            )
                            .fixedSize(horizontal: true, vertical: false)
                    }
                }
                .padding(.top, ctx.s(2))
            }
        }
    }
}

private struct AnnualTicketNotchDivider: View {
    let bandBg: Color
    let ticketBg: Color
    let ink: Color
    let notchRadius: CGFloat

    var body: some View {
        ZStack {
            Rectangle()
                .fill(ticketBg)

            AnnualHorizontalLineShape()
                .stroke(style: StrokeStyle(lineWidth: 1.5, dash: [5, 4]))
                .foregroundColor(ink.opacity(0.65))
                .frame(height: 1.5)
                .padding(.horizontal, notchRadius + 6)

            HStack {
                AnnualTicketSideNotch(isLeft: true, bandBg: bandBg, ink: ink, radius: notchRadius)
                Spacer(minLength: 0)
                AnnualTicketSideNotch(isLeft: false, bandBg: bandBg, ink: ink, radius: notchRadius)
            }
        }
        .frame(height: notchRadius * 2 + 4)
    }
}

private struct AnnualTicketSideNotch: View {
    let isLeft: Bool
    let bandBg: Color
    let ink: Color
    let radius: CGFloat

    var body: some View {
        Canvas { gc, size in
            guard size.width > 2, size.height > 2, radius > 1 else { return }
            let midY = size.height * 0.5
            let center = CGPoint(x: isLeft ? 0 : size.width, y: midY)

            // Vertical 2pt border caps joining upper & lower ticket borders to the notch arc
            let capX: CGFloat = isLeft ? 0 : size.width - 2
            let topCapH = max(midY - radius + 1, 0)
            if topCapH > 0 {
                gc.fill(Path(CGRect(x: capX, y: 0, width: 2, height: topCapH)), with: .color(ink))
            }
            let botCapY = midY + radius - 1
            let botCapH = max(size.height - botCapY, 0)
            if botCapH > 0 {
                gc.fill(Path(CGRect(x: capX, y: botCapY, width: 2, height: botCapH)), with: .color(ink))
            }

            var fillPath = Path()
            fillPath.addArc(
                center: center,
                radius: radius,
                startAngle: isLeft ? .degrees(-90) : .degrees(90),
                endAngle: isLeft ? .degrees(90) : .degrees(270),
                clockwise: false
            )
            fillPath.closeSubpath()
            gc.fill(fillPath, with: .color(bandBg))

            var arcPath = Path()
            arcPath.addArc(
                center: center,
                radius: max(radius - 1, 1),
                startAngle: isLeft ? .degrees(-90) : .degrees(90),
                endAngle: isLeft ? .degrees(90) : .degrees(270),
                clockwise: false
            )
            gc.stroke(arcPath, with: .color(ink), lineWidth: 2)
        }
        .frame(width: radius + 2, height: radius * 2 + 4)
        .allowsHitTesting(false)
    }
}

private struct AnnualPassDurationRow: View {
    let report: ListeningReport
    let topTrack: Track?
    let heroCoverUrl: String?
    let badgePlaying: Bool?
    let palette: AnnualBandPalette
    let ctx: AnnualRenderContext

    var body: some View {
        let heroParts = ListeningReportFormatter.heroDurationParts(report.totalListenedMs)
        let block = ctx.skin.popBlock

        HStack(alignment: .center, spacing: ctx.s(14)) {
            AnnualTappable(action: ctx.tapAction(topTrack)) {
                AnnualPopFeatureArtwork(
                    url: heroCoverUrl,
                    coverSize: ctx.s(96),
                    shadowOffset: ctx.isPoster ? 3.5 : 4.5,
                    ctx: ctx,
                    showNo1Sticker: topTrack != nil,
                    badgePlaying: badgePlaying
                )
            }

            VStack(alignment: .leading, spacing: ctx.s(5)) {
                Text("TOTAL LISTENING")
                    .font(.system(size: ctx.s(9), weight: .black, design: .monospaced))
                    .foregroundColor(palette.accent)
                    .tracking(1.1)

                HStack(alignment: .lastTextBaseline, spacing: ctx.s(4)) {
                    Text(verbatim: heroParts.value)
                        .font(ctx.skin.number(ctx.s(46)))
                        .tracking(-1)
                        .foregroundColor(block)
                        .lineLimit(1)
                        .minimumScaleFactor(0.55)
                    Text(heroParts.unit)
                        .font(ctx.skin.display(ctx.s(15)))
                        .foregroundColor(block)
                        .lineLimit(1)
                }

                Text(AnnualCopyHelper.timeMetaphor(for: report))
                    .font(.system(size: ctx.s(11.5), weight: .bold))
                    .foregroundColor(palette.sub)
                    .lineSpacing(ctx.s(2.5))
                    .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

private struct AnnualTicketBarcodeStrip: View {
    let year: Int
    let seed: Int
    let ink: Color
    let ctx: AnnualRenderContext

    var body: some View {
        VStack(spacing: ctx.s(4)) {
            Canvas { gc, size in
                guard size.width > 12, size.height > 4 else { return }
                let widths: [CGFloat] = [2, 1, 3, 1.5, 1, 2.5, 1, 3.5, 1.5, 2, 1, 2.5, 1.5, 1, 3]
                var x: CGFloat = 0
                var idx = abs(seed &+ year)
                while x < size.width - 2 {
                    let barW = widths[idx % widths.count]
                    let gapW = widths[(idx + 5) % widths.count]
                    let drawW = min(barW, size.width - x)
                    if drawW > 0 {
                        let rect = CGRect(x: x, y: 0, width: drawW, height: size.height)
                        gc.fill(Path(rect), with: .color(ink))
                    }
                    x += barW + gapW + 0.8
                    idx += 1
                }
            }
            .frame(maxWidth: .infinity)
            .frame(height: ctx.s(20))
            .allowsHitTesting(false)

            HStack {
                Text(verbatim: "LX-PURE-\(String(year))")
                    .font(.system(size: ctx.s(8.5), weight: .bold, design: .monospaced))
                    .foregroundColor(ink.opacity(0.65))
                Spacer(minLength: 4)
                Text("VALID ALL YEAR · HI-FI PASS")
                    .font(.system(size: ctx.s(8.5), weight: .bold, design: .monospaced))
                    .foregroundColor(ink.opacity(0.65))
            }
        }
    }
}

private struct AnnualPassStatGrid: View {
    let items: [AnnualStatEntry]
    let ink: Color
    let sub: Color
    let ctx: AnnualRenderContext

    var body: some View {
        HStack(spacing: ctx.s(6)) {
            ForEach(items.indices, id: \.self) { idx in
                VStack(alignment: .leading, spacing: 2.5) {
                    Text(items[idx].value)
                        .font(ctx.skin.number(ctx.s(17.5)))
                        .foregroundColor(ink)
                        .lineLimit(1)
                        .minimumScaleFactor(0.55)
                    Text(items[idx].label)
                        .font(.system(size: ctx.s(9.5), weight: .bold))
                        .foregroundColor(sub)
                        .lineLimit(1)
                        .minimumScaleFactor(0.75)
                }
                .padding(.horizontal, ctx.s(7))
                .padding(.vertical, ctx.s(8))
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(Color(hex: 0xFFD23F, alpha: 0.25))
                .overlay(
                    RoundedRectangle(cornerRadius: 3, style: .continuous)
                        .strokeBorder(ink, lineWidth: 1.5)
                )
            }
        }
    }
}

// MARK: - Band 01: MOMENTS (年度四个瞬间 — Skipped if all 4 nil)

private struct AnnualMomentCardModel: Identifiable {
    let id: String
    let slotTitle: String
    let badgeText: String
    let badgeBgHex: UInt32
    let badgeInkHex: UInt32
    let track: Track
    let headline: String
    let artistLine: String
    let storyLine: String
}

private struct AnnualMomentsBand: View {
    let ctx: AnnualRenderContext

    var body: some View {
        let p = ctx.palette(.moments)
        let cards = buildMomentCards(for: ctx.report)

        AnnualBandContainer(palette: p, ctx: ctx) {
            VStack(alignment: .leading, spacing: ctx.s(14)) {
                AnnualKicker(index: "01", zh: "年度四个瞬间", en: "FOUR MOMENTS", palette: p, ctx: ctx)

                VStack(spacing: ctx.s(12)) {
                    ForEach(cards) { card in
                        AnnualTappable(action: ctx.tapAction(card.track)) {
                            AnnualMomentCardView(card: card, ctx: ctx)
                        }
                    }
                }
            }
        }
    }

    private func buildMomentCards(for report: ListeningReport) -> [AnnualMomentCardModel] {
        var result: [AnnualMomentCardModel] = []
        if let first = report.firstTrackOfYear {
            let md = AnnualReportLogic.formatMonthDay(first.dayKey)
            let hm = AnnualReportLogic.formatTimeHm(hour: first.hourOfDay, minute: first.minuteOfHour)
            result.append(
                AnnualMomentCardModel(
                    id: "first",
                    slotTitle: "年度第一曲",
                    badgeText: "\(md) \(hm)",
                    badgeBgHex: 0xFFD23F,
                    badgeInkHex: 0x111111,
                    track: first.track,
                    headline: first.track.title,
                    artistLine: first.track.artist,
                    storyLine: "新年第一声落针，开启了你的 \(String(report.year)) 音乐篇章"
                )
            )
        }
        if let busy = report.busiestDay {
            let md = AnnualReportLogic.formatMonthDay(busy.dayKey)
            let wk = AnnualReportLogic.formatWeekdayCn(epochMs: busy.epochMs, dayKey: busy.dayKey)
            let badge = wk.isEmpty ? md : "\(md) \(wk)"
            let durText = ListeningReportFormatter.compactDuration(busy.metricValue)
            let trackCount = AnnualReportLogic.formatAnnualCount(busy.secondaryCount)
            result.append(
                AnnualMomentCardModel(
                    id: "busiest",
                    slotTitle: "年度最疯狂的一天",
                    badgeText: badge,
                    badgeBgHex: 0x3DDC97,
                    badgeInkHex: 0x111111,
                    track: busy.track,
                    headline: "单日狂听 \(durText) · \(trackCount) 首歌",
                    artistLine: "当日主打《\(busy.track.title)》· \(busy.track.artist)",
                    storyLine: "这一天你的耳机几乎没有摘下来过"
                )
            )
        }
        if let night = report.latestNightMoment {
            let prefix = (0...4).contains(night.hourOfDay) ? "凌晨" : "深夜"
            let hm = AnnualReportLogic.formatTimeHm(hour: night.hourOfDay, minute: night.minuteOfHour)
            let md = AnnualReportLogic.formatMonthDay(night.dayKey)
            result.append(
                AnnualMomentCardModel(
                    id: "night",
                    slotTitle: "最晚的那个深夜",
                    badgeText: "\(prefix) \(hm)",
                    badgeBgHex: 0x2340FF,
                    badgeInkHex: 0xFFFFFF,
                    track: night.track,
                    headline: night.track.title,
                    artistLine: night.track.artist,
                    storyLine: "\(md) 城市已入睡，唯有这首歌陪你亮着灯"
                )
            )
        }
        if let obs = report.singleDayObsession {
            let countText = AnnualReportLogic.formatAnnualCount(Int(obs.metricValue))
            let md = AnnualReportLogic.formatMonthDay(obs.dayKey)
            let story: String
            if obs.secondaryCount > 0 {
                story = "\(md) 一天单曲循环 \(countText) 遍 · 累计 \(AnnualReportLogic.formatAnnualCount(obs.secondaryCount)) 分钟"
            } else {
                story = "\(md) 一天单曲循环 \(countText) 遍，彻底听上头"
            }
            result.append(
                AnnualMomentCardModel(
                    id: "obsession",
                    slotTitle: "单日魔怔循环",
                    badgeText: "单日 ×\(countText)",
                    badgeBgHex: 0xFF4B2B,
                    badgeInkHex: 0xFFFFFF,
                    track: obs.track,
                    headline: obs.track.title,
                    artistLine: obs.track.artist,
                    storyLine: story
                )
            )
        }
        return result
    }
}

private struct AnnualMomentCardView: View {
    let card: AnnualMomentCardModel
    let ctx: AnnualRenderContext

    var body: some View {
        let block = ctx.skin.popBlock
        let isPlayingNow = ctx.isPlayingNow(card.track)
        let isCurrent = ctx.isCurrent(card.track)

        AnnualNeoShadowBox(
            fill: Color.white,
            borderColor: block,
            borderWidth: 2,
            shadowOffset: ctx.isPoster ? 3.5 : 4,
            cornerRadius: 6
        ) {
            VStack(alignment: .leading, spacing: ctx.s(10)) {
                HStack(alignment: .center, spacing: ctx.s(8)) {
                    Text(card.slotTitle)
                        .font(.system(size: ctx.s(11.5), weight: .black))
                        .foregroundColor(block)
                        .lineLimit(1)

                    Spacer(minLength: 4)

                    Text(verbatim: card.badgeText)
                        .font(.system(size: ctx.s(10.5), weight: .black, design: .monospaced))
                        .foregroundColor(Color(hex: card.badgeInkHex))
                        .padding(.horizontal, ctx.s(8))
                        .padding(.vertical, ctx.s(3.5))
                        .background(Color(hex: card.badgeBgHex))
                        .overlay(
                            RoundedRectangle(cornerRadius: 3, style: .continuous)
                                .strokeBorder(block, lineWidth: 1.5)
                        )
                        .lineLimit(1)
                        .fixedSize(horizontal: true, vertical: false)
                }

                HStack(alignment: .center, spacing: ctx.s(12)) {
                    AnnualCover(
                        url: card.track.coverUrl,
                        size: ctx.s(54),
                        cornerRadius: 2,
                        ctx: ctx,
                        isThumbnail: true
                    )
                    .overlay(
                        RoundedRectangle(cornerRadius: 2, style: .continuous)
                            .strokeBorder(block, lineWidth: 1.5)
                    )

                    VStack(alignment: .leading, spacing: ctx.s(2.5)) {
                        Text(card.headline)
                            .font(.system(size: ctx.s(15), weight: .black))
                            .foregroundColor(isCurrent ? Color(hex: 0x2340FF) : block)
                            .lineLimit(1)

                        Text(card.artistLine)
                            .font(.system(size: ctx.s(11.5), weight: .bold))
                            .foregroundColor(Color(hex: 0x2340FF))
                            .lineLimit(1)

                        Text(card.storyLine)
                            .font(.system(size: ctx.s(11), weight: .semibold))
                            .foregroundColor(Color(hex: 0x4A4540))
                            .lineLimit(2)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)

                    if !ctx.isPoster {
                        AnnualPlayBadge(
                            isPlaying: isPlayingNow,
                            fillColor: isPlayingNow ? Color(hex: 0xFF5FA2) : block,
                            iconColor: Color.white,
                            size: 32
                        )
                    }
                }
            }
            .padding(ctx.s(13))
        }
    }
}

// MARK: - Band 02: CALENDAR (365 天足迹热力图)

private struct AnnualCalendarBand: View {
    let ctx: AnnualRenderContext

    var body: some View {
        let report = ctx.report
        let skin = ctx.skin
        let p = ctx.palette(.calendar)
        let totalDays = AnnualReportLogic.daysInYear(report.year)
        let rateText = AnnualReportLogic.activeRatePercentText(activeDays: report.activeDays, year: report.year)
        let showEstimateHint = report.activeDayKeys.isEmpty && report.activeDays > 0

        AnnualBandContainer(palette: p, ctx: ctx) {
            VStack(alignment: .leading, spacing: ctx.s(16)) {
                AnnualKicker(index: "02", zh: "365 天足迹", en: "DAYS ON RECORD", palette: p, ctx: ctx)

                HStack(alignment: .lastTextBaseline, spacing: ctx.s(6)) {
                    Text(verbatim: AnnualReportLogic.formatAnnualCount(report.activeDays))
                        .font(skin.number(ctx.s(56)))
                        .foregroundColor(p.accent)
                        .lineLimit(1)
                        .minimumScaleFactor(0.6)
                    Text("天")
                        .font(skin.display(ctx.s(20)))
                        .foregroundColor(p.ink)
                    Text(verbatim: "/ \(totalDays)")
                        .font(.system(size: ctx.s(16), weight: .bold, design: .monospaced))
                        .foregroundColor(p.sub)
                }

                Text(verbatim: "最长连听 \(AnnualReportLogic.formatAnnualCount(report.longestStreakDays)) 天 · 活跃率 \(rateText)")
                    .font(.system(size: ctx.s(12.5), weight: .bold))
                    .foregroundColor(p.sub)
                    .fixedSize(horizontal: false, vertical: true)

                AnnualYearCalendarGrid(months: ctx.calendar, palette: p, ctx: ctx)
                    .padding(.top, ctx.s(4))

                HStack(spacing: ctx.s(14)) {
                    AnnualLegendDot(state: .active, label: "听过", palette: p, ctx: ctx)
                    AnnualLegendDot(state: .inactive, label: "未听", palette: p, ctx: ctx)
                    AnnualLegendDot(state: .future, label: "未到", palette: p, ctx: ctx)
                    Spacer(minLength: 0)
                }

                if showEstimateHint {
                    Text("历史估算 · 后续聆听逐日点亮")
                        .font(.system(size: ctx.s(11), weight: .semibold))
                        .foregroundColor(p.muted)
                }
            }
        }
    }
}

private struct AnnualYearCalendarGrid: View {
    let months: [AnnualMonthCalendar]
    let palette: AnnualBandPalette
    let ctx: AnnualRenderContext

    var body: some View {
        let rowStarts = Array(stride(from: 0, to: months.count, by: 3))

        VStack(alignment: .leading, spacing: ctx.s(14)) {
            ForEach(rowStarts, id: \.self) { start in
                let end = min(start + 3, months.count)
                HStack(alignment: .top, spacing: ctx.s(12)) {
                    ForEach(months[start..<end]) { month in
                        AnnualMiniMonth(month: month, palette: palette, ctx: ctx)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
            }
        }
    }
}

private struct AnnualMiniMonth: View {
    let month: AnnualMonthCalendar
    let palette: AnnualBandPalette
    let ctx: AnnualRenderContext

    var body: some View {
        let skin = ctx.skin
        let countColor: Color = month.activeCount > 0 ? palette.accent : palette.muted

        VStack(alignment: .leading, spacing: ctx.s(6)) {
            HStack(alignment: .firstTextBaseline, spacing: 2) {
                Text(verbatim: String(format: "%02d", month.month))
                    .font(skin.number(ctx.s(13)))
                    .foregroundColor(palette.ink)
                Text("月")
                    .font(.system(size: ctx.s(9.5), weight: .semibold))
                    .foregroundColor(palette.sub)
                Spacer(minLength: 2)
                Text(verbatim: "\(month.activeCount)")
                    .font(.system(size: ctx.s(9.5), weight: .bold, design: .monospaced))
                    .foregroundColor(countColor)
            }

            AnnualMonthDotsCanvas(
                month: month,
                activeColor: palette.accent,
                inkColor: palette.ink,
                inactiveAlpha: skin.calendarInactiveAlpha,
                futureAlpha: skin.calendarFutureAlpha
            )
            .frame(maxWidth: .infinity)
            .frame(height: ctx.s(14.5) * 6)
        }
    }
}

private struct AnnualMonthDotsCanvas: View {
    let month: AnnualMonthCalendar
    let activeColor: Color
    let inkColor: Color
    let inactiveAlpha: Double
    let futureAlpha: Double

    var body: some View {
        Canvas { gc, size in
            guard size.width > 7, size.height > 6 else { return }
            let cell = min(size.width / 7.0, size.height / 6.0)
            guard cell >= 2 else { return }
            let radius = max(cell * 0.34, 1.0)
            let inactiveColor = inkColor.opacity(inactiveAlpha)
            let futureColor = inkColor.opacity(futureAlpha)

            for (idx, state) in month.days.enumerated() {
                let slot = month.leadingBlanks + idx
                let col = slot % 7
                let row = slot / 7
                if row >= 6 { continue }
                let center = CGPoint(
                    x: (CGFloat(col) + 0.5) * cell,
                    y: (CGFloat(row) + 0.5) * cell
                )
                let path = JournalCopyHelper.circlePath(center: center, radius: radius)
                switch state {
                case .active:
                    gc.fill(path, with: .color(activeColor))
                case .inactive:
                    gc.stroke(path, with: .color(inactiveColor), lineWidth: 1.0)
                case .future:
                    gc.stroke(path, with: .color(futureColor), lineWidth: 0.8)
                }
            }
        }
        .allowsHitTesting(false)
    }
}

private struct AnnualLegendDot: View {
    let state: AnnualDayState
    let label: String
    let palette: AnnualBandPalette
    let ctx: AnnualRenderContext

    var body: some View {
        let dot = ctx.s(8)
        HStack(spacing: ctx.s(5)) {
            ZStack {
                switch state {
                case .active:
                    Circle()
                        .fill(palette.accent)
                case .inactive:
                    Circle()
                        .stroke(palette.ink.opacity(ctx.skin.calendarInactiveAlpha), lineWidth: 1.0)
                case .future:
                    Circle()
                        .stroke(palette.ink.opacity(ctx.skin.calendarFutureAlpha), lineWidth: 0.8)
                }
            }
            .frame(width: dot, height: dot)

            Text(label)
                .font(.system(size: ctx.s(10.5), weight: .semibold))
                .foregroundColor(palette.sub)
        }
    }
}

// MARK: - Band 03: SEASONS (四季原声带 & 十二月声景 — NO 24H!)

private struct AnnualSeasonMeta {
    let quarterIndex: Int
    let zh: String
    let en: String
    let rangeLabel: String
    let headerBgHex: UInt32
    let headerInkHex: UInt32

    static let all: [AnnualSeasonMeta] = [
        AnnualSeasonMeta(quarterIndex: 0, zh: "春", en: "SPRING", rangeLabel: "Q1 · 1–3月", headerBgHex: 0x3DDC97, headerInkHex: 0x111111),
        AnnualSeasonMeta(quarterIndex: 1, zh: "夏", en: "SUMMER", rangeLabel: "Q2 · 4–6月", headerBgHex: 0xFFD23F, headerInkHex: 0x111111),
        AnnualSeasonMeta(quarterIndex: 2, zh: "秋", en: "AUTUMN", rangeLabel: "Q3 · 7–9月", headerBgHex: 0xFF4B2B, headerInkHex: 0xFFFFFF),
        AnnualSeasonMeta(quarterIndex: 3, zh: "冬", en: "WINTER", rangeLabel: "Q4 · 10–12月", headerBgHex: 0xFF5FA2, headerInkHex: 0xFFFFFF)
    ]
}

private struct AnnualSeasonsBand: View {
    let ctx: AnnualRenderContext

    var body: some View {
        let report = ctx.report
        let p = ctx.palette(.seasons)
        let byQuarter: [Int: SeasonalTrackStat] = Dictionary(
            uniqueKeysWithValues: report.seasonalTracks.map { ($0.quarterIndex, $0) }
        )
        let metas = AnnualSeasonMeta.all

        AnnualBandContainer(palette: p, ctx: ctx) {
            VStack(alignment: .leading, spacing: ctx.s(18)) {
                AnnualKicker(index: "03", zh: "四季原声带", en: "FOUR SEASONS", palette: p, ctx: ctx)

                // 2x2 Four Seasons Soundtrack vinyl sleeve cards
                VStack(spacing: ctx.s(10)) {
                    HStack(alignment: .top, spacing: ctx.s(10)) {
                        AnnualSeasonSleeveCard(meta: metas[0], stat: byQuarter[0], ctx: ctx)
                        AnnualSeasonSleeveCard(meta: metas[1], stat: byQuarter[1], ctx: ctx)
                    }
                    HStack(alignment: .top, spacing: ctx.s(10)) {
                        AnnualSeasonSleeveCard(meta: metas[2], stat: byQuarter[2], ctx: ctx)
                        AnnualSeasonSleeveCard(meta: metas[3], stat: byQuarter[3], ctx: ctx)
                    }
                }

                // Peak month headline + 12-month bar chart
                VStack(alignment: .leading, spacing: ctx.s(12)) {
                    AnnualPeakMonthLine(report: report, palette: p, ctx: ctx)
                    AnnualMonthBars(report: report, palette: p, ctx: ctx)
                }
                .padding(.top, ctx.s(4))

                if !report.platformShares.isEmpty {
                    AnnualPlatformRibbon(shares: Array(report.platformShares.prefix(5)), palette: p, ctx: ctx)
                }
            }
        }
    }
}

private struct AnnualSeasonSleeveCard: View {
    let meta: AnnualSeasonMeta
    let stat: SeasonalTrackStat?
    let ctx: AnnualRenderContext

    var body: some View {
        if let stat {
            AnnualTappable(action: ctx.tapAction(stat.track)) {
                populatedCard(stat: stat)
            }
            .frame(maxWidth: .infinity)
        } else {
            standbyCard
                .frame(maxWidth: .infinity)
        }
    }

    private func populatedCard(stat: SeasonalTrackStat) -> some View {
        let block = ctx.skin.popBlock
        let isPlayingNow = ctx.isPlayingNow(stat.track)
        let quarterDuration = AnnualCopyHelper.formatQuarterMinutes(stat.seasonTotalMinutes)

        return AnnualNeoShadowBox(
            fill: ctx.skin.warmPaper,
            borderColor: block,
            borderWidth: 2,
            shadowOffset: ctx.isPoster ? 3 : 3.5,
            cornerRadius: 5
        ) {
            VStack(alignment: .leading, spacing: 0) {
                HStack(spacing: 4) {
                    Text(verbatim: "\(meta.zh) \(meta.en)")
                        .font(.system(size: ctx.s(9.5), weight: .black, design: .monospaced))
                        .foregroundColor(Color(hex: meta.headerInkHex))
                        .lineLimit(1)
                    Spacer(minLength: 2)
                    Text(verbatim: quarterDuration)
                        .font(.system(size: ctx.s(9.5), weight: .black, design: .monospaced))
                        .foregroundColor(Color(hex: meta.headerInkHex))
                        .lineLimit(1)
                }
                .padding(.horizontal, ctx.s(8))
                .padding(.vertical, ctx.s(5.5))
                .background(Color(hex: meta.headerBgHex))
                .overlay(alignment: .bottom) {
                    Rectangle().fill(block).frame(height: 1.5)
                }

                VStack(alignment: .leading, spacing: ctx.s(7)) {
                    HStack(alignment: .center, spacing: ctx.s(8)) {
                        AnnualCover(
                            url: stat.track.coverUrl,
                            size: ctx.s(52),
                            cornerRadius: 2,
                            ctx: ctx,
                            isThumbnail: true
                        )
                        .overlay(
                            RoundedRectangle(cornerRadius: 2, style: .continuous)
                                .strokeBorder(block, lineWidth: 1.5)
                        )
                        .overlay(alignment: .bottomTrailing) {
                            if isPlayingNow && !ctx.isPoster {
                                AnnualPlayBadge(
                                    isPlaying: true,
                                    fillColor: block,
                                    iconColor: Color(hex: 0xFFD23F),
                                    size: 20
                                )
                                .padding(3)
                            }
                        }

                        VStack(alignment: .leading, spacing: 2) {
                            Text(verbatim: "播放 \(AnnualReportLogic.formatAnnualCount(stat.playCount)) 次")
                                .font(.system(size: ctx.s(9.5), weight: .black, design: .monospaced))
                                .foregroundColor(Color(hex: 0x2340FF))
                                .lineLimit(1)
                                .minimumScaleFactor(0.75)
                            Text(meta.rangeLabel)
                                .font(.system(size: ctx.s(8.5), weight: .bold, design: .monospaced))
                                .foregroundColor(Color(hex: 0x5A5146))
                                .lineLimit(1)
                        }
                    }

                    Text(stat.track.title)
                        .font(.system(size: ctx.s(13.5), weight: .black))
                        .foregroundColor(block)
                        .lineLimit(1)

                    Text(stat.track.artist)
                        .font(.system(size: ctx.s(11), weight: .semibold))
                        .foregroundColor(Color(hex: 0x5A5146))
                        .lineLimit(1)
                }
                .padding(ctx.s(9))
            }
            .frame(maxWidth: .infinity, minHeight: ctx.s(134), alignment: .topLeading)
        }
    }

    private var standbyCard: some View {
        let shadowPad: CGFloat = ctx.isPoster ? 3 : 3.5
        return VStack(alignment: .leading, spacing: ctx.s(8)) {
            HStack {
                Text(verbatim: "\(meta.zh) \(meta.en)")
                    .font(.system(size: ctx.s(9.5), weight: .black, design: .monospaced))
                    .foregroundColor(Color.white.opacity(0.9))
                Spacer(minLength: 2)
                Image(systemName: "opticaldisc")
                    .font(.system(size: ctx.s(11), weight: .bold))
                    .foregroundColor(Color.white.opacity(0.6))
            }

            Spacer(minLength: ctx.s(6))

            Text("待点亮")
                .font(.system(size: ctx.s(14), weight: .black))
                .foregroundColor(Color.white.opacity(0.75))

            Text(meta.rangeLabel)
                .font(.system(size: ctx.s(9.5), weight: .bold, design: .monospaced))
                .foregroundColor(Color(hex: 0xDCE2FF, alpha: 0.72))
        }
        .padding(ctx.s(11))
        .frame(maxWidth: .infinity, minHeight: ctx.s(134), alignment: .topLeading)
        .background(
            RoundedRectangle(cornerRadius: 5, style: .continuous)
                .fill(Color.white.opacity(0.08))
        )
        .overlay(
            RoundedRectangle(cornerRadius: 5, style: .continuous)
                .stroke(
                    Color.white.opacity(0.45),
                    style: StrokeStyle(lineWidth: 1.5, dash: [5, 4])
                )
        )
        .padding(.trailing, shadowPad)
        .padding(.bottom, shadowPad)
    }
}

private struct AnnualPeakMonthLine: View {
    let report: ListeningReport
    let palette: AnnualBandPalette
    let ctx: AnnualRenderContext

    var body: some View {
        let peakMin = AnnualCopyHelper.peakMonthMinutes(for: report)
        if let peakMonth = report.peakMonth, (1...12).contains(peakMonth), peakMin > 0 {
            let lead = Text("高光时刻落在 ").foregroundColor(palette.sub)
            let month = Text(verbatim: "\(peakMonth) 月").foregroundColor(palette.accent2).fontWeight(.black)
            let tail = Text(verbatim: "  ·  累计聆听 \(AnnualReportLogic.formatAnnualCount(peakMin)) 分钟").foregroundColor(palette.ink)
            (lead + month + tail)
                .font(.system(size: ctx.s(13.5), weight: .bold))
                .fixedSize(horizontal: false, vertical: true)
        } else {
            Text("十二个月的声波正在等待点亮")
                .font(.system(size: ctx.s(13.5), weight: .bold))
                .foregroundColor(palette.sub)
        }
    }
}

private struct AnnualMonthBars: View {
    let report: ListeningReport
    let palette: AnnualBandPalette
    let ctx: AnnualRenderContext

    var body: some View {
        let values: [Int] = (0..<12).map { idx in
            idx < report.monthlyMinutes.count ? max(report.monthlyMinutes[idx], 0) : 0
        }
        let maxMinutes = max(values.max() ?? 0, 1)
        let maxBarHeight = ctx.s(112)

        HStack(alignment: .bottom, spacing: ctx.s(6)) {
            ForEach(0..<12, id: \.self) { idx in
                AnnualMonthBarColumn(
                    monthNumber: idx + 1,
                    minutes: values[idx],
                    maxMinutes: maxMinutes,
                    isPeak: report.peakMonth == idx + 1 && values[idx] > 0,
                    maxBarHeight: maxBarHeight,
                    palette: palette,
                    ctx: ctx
                )
            }
        }
        .frame(height: maxBarHeight + ctx.s(36), alignment: .bottom)
    }
}

private struct AnnualMonthBarColumn: View {
    let monthNumber: Int
    let minutes: Int
    let maxMinutes: Int
    let isPeak: Bool
    let maxBarHeight: CGFloat
    let palette: AnnualBandPalette
    let ctx: AnnualRenderContext

    var body: some View {
        let ratio = CGFloat(Double(minutes) / Double(max(maxMinutes, 1)))
        let barHeight: CGFloat = minutes > 0 ? max(ratio * maxBarHeight, ctx.s(6)) : ctx.s(3)
        let barColor: Color = minutes > 0
            ? (isPeak ? palette.accent2 : palette.accent)
            : palette.ink.opacity(0.18)

        VStack(spacing: ctx.s(4)) {
            Color.clear
                .frame(width: 0, height: ctx.s(12))
                .overlay(alignment: .bottom) {
                    if isPeak {
                        Text(verbatim: AnnualCopyHelper.formatQuarterMinutes(minutes))
                            .font(.system(size: ctx.s(9), weight: .black, design: .monospaced))
                            .foregroundColor(palette.accent2)
                            .lineLimit(1)
                            .fixedSize(horizontal: true, vertical: false)
                    }
                }

            Rectangle()
                .fill(barColor)
                .frame(height: barHeight)

            Text(verbatim: "\(monthNumber)")
                .font(.system(size: ctx.s(10), weight: isPeak ? .black : .semibold, design: .monospaced))
                .foregroundColor(isPeak ? palette.accent2 : palette.sub)
                .lineLimit(1)
        }
        .frame(maxWidth: .infinity)
    }
}

private struct AnnualPlatformRibbon: View {
    let shares: [PlatformShareStat]
    let palette: AnnualBandPalette
    let ctx: AnnualRenderContext

    var body: some View {
        let colors: [Color] = [
            palette.accent2,
            palette.accent,
            Color(hex: 0x3DDC97),
            palette.ink.opacity(0.85),
            palette.sub.opacity(0.70)
        ]
        let weights: [Double] = shares.map { max(min(Double($0.ratio), 1.0), 0.04) }
        let weightSum: Double = max(weights.reduce(0.0, +), 0.0001)

        VStack(alignment: .leading, spacing: ctx.s(8)) {
            GeometryReader { geo in
                let gap: CGFloat = 2
                let usableW = max(geo.size.width - gap * CGFloat(max(shares.count - 1, 0)), 1)
                HStack(spacing: gap) {
                    ForEach(Array(shares.enumerated()), id: \.offset) { idx, _ in
                        Rectangle()
                            .fill(colors[idx % colors.count])
                            .frame(width: max(usableW * CGFloat(weights[idx] / weightSum), 1))
                    }
                }
            }
            .frame(height: ctx.s(6))

            ReportFlowLayout(spacing: ctx.s(12), lineSpacing: ctx.s(5)) {
                ForEach(Array(shares.enumerated()), id: \.offset) { idx, share in
                    HStack(spacing: 4.5) {
                        Circle()
                            .fill(colors[idx % colors.count])
                            .frame(width: ctx.s(6), height: ctx.s(6))
                        Text(verbatim: "\(share.label) \(Int(min(max(Double(share.ratio), 0.0), 1.0) * 100.0))%")
                            .font(.system(size: ctx.s(10.5), weight: .bold))
                            .foregroundColor(palette.sub)
                            .lineLimit(1)
                    }
                }
            }
        }
    }
}

// MARK: - Band 04: SONG OF THE YEAR (年度之歌大赏 — Skipped if topTracks empty)

private struct AnnualSongBand: View {
    let ctx: AnnualRenderContext

    var body: some View {
        let report = ctx.report
        let skin = ctx.skin
        let p = ctx.palette(.song)
        let topFive = Array(report.topTracks.prefix(5))

        AnnualBandContainer(palette: p, ctx: ctx) {
            VStack(alignment: .leading, spacing: ctx.s(18)) {
                AnnualKicker(index: "04", zh: "年度之歌", en: "SONG OF THE YEAR", palette: p, ctx: ctx)

                if let top1 = topFive.first {
                    AnnualTappable(action: ctx.tapAction(top1.track)) {
                        AnnualPopFeatureArtwork(
                            url: top1.track.coverUrl,
                            coverSize: ctx.s(220),
                            shadowOffset: ctx.isPoster ? 5 : 6,
                            ctx: ctx,
                            showNo1Sticker: false,
                            badgePlaying: nil
                        )
                        .frame(maxWidth: .infinity, alignment: .center)
                    }

                    HStack(alignment: .top, spacing: ctx.s(14)) {
                        VStack(alignment: .leading, spacing: ctx.s(6)) {
                            Text(top1.track.title)
                                .font(skin.display(ctx.s(26)))
                                .tracking(skin.displayTracking)
                                .foregroundColor(p.ink)
                                .lineLimit(2)
                                .fixedSize(horizontal: false, vertical: true)

                            Text(top1.track.artist)
                                .font(.system(size: ctx.s(14), weight: .bold))
                                .foregroundColor(p.sub)
                                .lineLimit(1)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)

                        if !ctx.isPoster {
                            AnnualTappable(action: ctx.tapAction(top1.track)) {
                                AnnualPlayBadge(
                                    isPlaying: ctx.isPlayingNow(top1.track),
                                    fillColor: skin.popBlock,
                                    iconColor: p.accent2,
                                    size: 44
                                )
                            }
                            .accessibilityLabel(ctx.isPlayingNow(top1.track) ? "暂停年度之歌" : "播放年度之歌")
                        }
                    }

                    Text(AnnualCopyHelper.songOfYearCaption(top1))
                        .font(.system(size: ctx.s(12.5), weight: .black))
                        .foregroundColor(p.accent2)
                        .fixedSize(horizontal: false, vertical: true)
                        .padding(.horizontal, ctx.s(10))
                        .padding(.vertical, ctx.s(6))
                        .background(
                            RoundedRectangle(cornerRadius: 4, style: .continuous)
                                .fill(skin.popBlock)
                        )
                }

                if topFive.count > 1 {
                    AnnualTrackRankList(
                        items: Array(topFive.dropFirst()),
                        startRank: 2,
                        palette: p,
                        ctx: ctx
                    )
                }
            }
        }
    }
}

private struct AnnualTrackRankList: View {
    let items: [RankedTrackStat]
    let startRank: Int
    let palette: AnnualBandPalette
    let ctx: AnnualRenderContext

    var body: some View {
        VStack(spacing: 0) {
            Rectangle()
                .fill(palette.ink.opacity(0.9))
                .frame(height: 1.5)

            ForEach(Array(items.enumerated()), id: \.offset) { idx, item in
                if idx > 0 {
                    Rectangle()
                        .fill(palette.ink.opacity(0.35))
                        .frame(height: 0.75)
                }
                AnnualTappable(action: ctx.tapAction(item.track)) {
                    AnnualTrackRow(rank: startRank + idx, stat: item, palette: palette, ctx: ctx)
                }
            }
        }
    }
}

private struct AnnualTrackRow: View {
    let rank: Int
    let stat: RankedTrackStat
    let palette: AnnualBandPalette
    let ctx: AnnualRenderContext

    var body: some View {
        let skin = ctx.skin
        let isPlayingNow = ctx.isPlayingNow(stat.track)

        HStack(spacing: ctx.s(12)) {
            Text(verbatim: String(format: "%02d", rank))
                .font(skin.rank(ctx.s(14)))
                .foregroundColor(palette.accent2)
                .frame(width: ctx.s(26), alignment: .leading)

            AnnualCover(
                url: stat.track.coverUrl,
                size: ctx.s(44),
                cornerRadius: 0,
                ctx: ctx,
                isThumbnail: true
            )
            .overlay(
                Rectangle()
                    .strokeBorder(skin.popBlock, lineWidth: 1.5)
            )

            VStack(alignment: .leading, spacing: 3) {
                Text(stat.track.title)
                    .font(.system(size: ctx.s(15), weight: .heavy))
                    .foregroundColor(palette.ink)
                    .lineLimit(1)
                Text(stat.track.artist)
                    .font(.system(size: ctx.s(11.5), weight: .semibold))
                    .foregroundColor(palette.sub)
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .leading)

            if isPlayingNow && !ctx.isPoster {
                JournalEqualizerBars(color: palette.accent2, active: true, barHeight: 12)
            } else {
                VStack(alignment: .trailing, spacing: 2) {
                    Text(verbatim: "播放 \(AnnualReportLogic.formatAnnualCount(stat.playCount)) 次")
                        .font(.system(size: ctx.s(10.5), weight: .heavy, design: .monospaced))
                        .foregroundColor(palette.ink)
                        .lineLimit(1)
                        .fixedSize(horizontal: true, vertical: false)
                    Text(verbatim: ListeningReportFormatter.compactShortDuration(stat.listenedMs))
                        .font(.system(size: ctx.s(10), weight: .semibold, design: .monospaced))
                        .foregroundColor(palette.sub)
                        .lineLimit(1)
                }
            }
        }
        .padding(.vertical, ctx.s(10))
    }
}

// MARK: - Band 05: FESTIVAL (2026 私人音乐节海报 — Skipped if artists empty)

private struct AnnualFestivalBand: View {
    let ctx: AnnualRenderContext

    var body: some View {
        let p = ctx.palette(.festival)

        AnnualBandContainer(palette: p, ctx: ctx) {
            VStack(alignment: .leading, spacing: ctx.s(16)) {
                AnnualKicker(index: "05", zh: "私人音乐节", en: "SOUND FESTIVAL", palette: p, ctx: ctx)
                AnnualFestivalPosterCard(ctx: ctx, palette: p)
            }
        }
    }
}

private struct AnnualFestivalPosterCard: View {
    let ctx: AnnualRenderContext
    let palette: AnnualBandPalette

    var body: some View {
        let report = ctx.report
        let block = ctx.skin.popBlock
        let artists = Array(ctx.festivalArtists.prefix(10))
        let totalMs = AnnualReportLogic.artistShareTotalMs(for: report)
        let totalHours = Int((Double(max(report.totalListenedMs, 0)) / 3_600_000.0).rounded())
        let durationSpec = totalHours > 0
            ? "\(AnnualReportLogic.formatAnnualCount(totalHours))H LIVE"
            : "\(AnnualReportLogic.formatAnnualCount(max(Int(report.totalListenedMs / 60_000), 1)))M LIVE"
        let liveStrip = "\(durationSpec) · \(AnnualReportLogic.formatAnnualCount(report.uniqueArtistCount)) ARTISTS · \(AnnualReportLogic.daysInYear(report.year)) DAYS"

        AnnualNeoShadowBox(
            fill: ctx.skin.warmPaper,
            borderColor: block,
            borderWidth: 2,
            shadowOffset: ctx.isPoster ? 5 : 6,
            cornerRadius: 4
        ) {
            VStack(spacing: 0) {
                // Inner 1pt hairline poster frame
                VStack(spacing: ctx.s(16)) {
                    // Top stage banner
                    Text(verbatim: "★ LX PURE SOUND FEST \(String(report.year)) ★")
                        .font(.system(size: ctx.s(11), weight: .black, design: .monospaced))
                        .foregroundColor(Color(hex: 0xFFD23F))
                        .tracking(1.1)
                        .lineLimit(1)
                        .minimumScaleFactor(0.75)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, ctx.s(8))
                        .padding(.horizontal, ctx.s(8))
                        .background(block)

                    // HEADLINER (Top 1)
                    if let headliner = artists.first {
                        AnnualFestivalHeadlinerBlock(
                            artist: headliner,
                            totalMs: totalMs,
                            ctx: ctx
                        )
                    }

                    // CO-HEADLINERS (Top 2 · Top 3)
                    if artists.count >= 2 {
                        let coHeadliners = Array(artists.dropFirst().prefix(2))
                        AnnualFestivalCoHeadlinersBlock(
                            artists: coHeadliners,
                            totalMs: totalMs,
                            ctx: ctx
                        )
                    }

                    // SPECIAL GUESTS (Top 4–10)
                    if artists.count >= 4 {
                        let guests = Array(artists.dropFirst(3).prefix(7))
                        AnnualFestivalSpecialGuestsBlock(guests: guests, ctx: ctx)
                    }

                    // Bottom live spec strip
                    Text(verbatim: liveStrip)
                        .font(.system(size: ctx.s(9.5), weight: .black, design: .monospaced))
                        .foregroundColor(Color(hex: 0xFFD23F))
                        .tracking(0.8)
                        .lineLimit(1)
                        .minimumScaleFactor(0.65)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, ctx.s(7))
                        .padding(.horizontal, ctx.s(8))
                        .background(block)
                }
                .padding(ctx.s(12))
                .overlay(
                    Rectangle()
                        .strokeBorder(block, lineWidth: 1)
                        .padding(ctx.s(5))
                )
            }
        }
    }
}

private struct AnnualFestivalHeadlinerBlock: View {
    let artist: RankedArtistStat
    let totalMs: Int64
    let ctx: AnnualRenderContext

    var body: some View {
        let block = ctx.skin.popBlock
        let shareText = AnnualCopyHelper.sharePercentText(artist.listenedMs, total: totalMs)
        let avatarSize = ctx.s(72)

        VStack(spacing: ctx.s(9)) {
            Text("HEADLINER")
                .font(.system(size: ctx.s(9.5), weight: .black, design: .monospaced))
                .foregroundColor(Color.white)
                .tracking(1.6)
                .padding(.horizontal, ctx.s(10))
                .padding(.vertical, ctx.s(3.5))
                .background(Color(hex: 0xFF4B2B))
                .overlay(Rectangle().strokeBorder(block, lineWidth: 1.5))

            ZStack {
                Circle()
                    .fill(Color(hex: 0xFFD23F))
                    .frame(width: avatarSize + ctx.s(10), height: avatarSize + ctx.s(10))
                    .overlay(Circle().strokeBorder(block, lineWidth: 1.5))

                AnnualCover(
                    url: artist.coverUrl,
                    size: avatarSize,
                    cornerRadius: avatarSize / 2,
                    ctx: ctx,
                    placeholderSymbol: "person.fill"
                )
                .clipShape(Circle())
                .overlay(Circle().strokeBorder(block, lineWidth: 2))
            }

            Text(artist.name)
                .font(ctx.skin.display(ctx.s(34)))
                .tracking(ctx.skin.displayTracking)
                .foregroundColor(block)
                .multilineTextAlignment(.center)
                .lineLimit(2)
                .minimumScaleFactor(0.55)
                .padding(.horizontal, ctx.s(6))

            Text(verbatim: "占全年 \(shareText) · 播放 \(AnnualReportLogic.formatAnnualCount(artist.playCount)) 次")
                .font(.system(size: ctx.s(10.5), weight: .black, design: .monospaced))
                .foregroundColor(Color(hex: 0x3DDC97))
                .padding(.horizontal, ctx.s(10))
                .padding(.vertical, ctx.s(4.5))
                .background(
                    Capsule()
                        .fill(block)
                )
                .lineLimit(1)
                .minimumScaleFactor(0.75)

            Text(verbatim: "\(AnnualReportLogic.formatAnnualCount(artist.distinctTracks)) 首作品 · \(ListeningReportFormatter.compactDuration(artist.listenedMs))")
                .font(.system(size: ctx.s(11), weight: .bold))
                .foregroundColor(Color(hex: 0x5A5146))
                .lineLimit(1)
        }
        .frame(maxWidth: .infinity)
    }
}

private struct AnnualFestivalCoHeadlinersBlock: View {
    let artists: [RankedArtistStat]
    let totalMs: Int64
    let ctx: AnnualRenderContext

    var body: some View {
        let block = ctx.skin.popBlock

        VStack(spacing: ctx.s(8)) {
            Rectangle()
                .fill(block.opacity(0.28))
                .frame(height: 1)

            Text("— CO-HEADLINERS —")
                .font(.system(size: ctx.s(9), weight: .black, design: .monospaced))
                .foregroundColor(Color(hex: 0x2340FF))
                .tracking(1.4)

            HStack(alignment: .top, spacing: ctx.s(8)) {
                ForEach(Array(artists.enumerated()), id: \.offset) { idx, artist in
                    if idx > 0 {
                        Text("✦")
                            .font(.system(size: ctx.s(14), weight: .black))
                            .foregroundColor(Color(hex: 0xFF4B2B))
                            .padding(.top, ctx.s(3))
                    }
                    VStack(spacing: ctx.s(3)) {
                        Text(artist.name)
                            .font(.system(size: ctx.s(20), weight: .black))
                            .foregroundColor(block)
                            .multilineTextAlignment(.center)
                            .lineLimit(2)
                            .minimumScaleFactor(0.65)
                        Text(verbatim: "\(AnnualCopyHelper.sharePercentText(artist.listenedMs, total: totalMs)) · \(AnnualReportLogic.formatAnnualCount(artist.playCount))次")
                            .font(.system(size: ctx.s(9.5), weight: .bold, design: .monospaced))
                            .foregroundColor(Color(hex: 0x5A5146))
                            .lineLimit(1)
                    }
                    .frame(maxWidth: .infinity)
                }
            }
            .padding(.horizontal, ctx.s(4))
        }
    }
}

private struct AnnualFestivalSpecialGuestsBlock: View {
    let guests: [RankedArtistStat]
    let ctx: AnnualRenderContext

    var body: some View {
        let block = ctx.skin.popBlock
        let lineupText = guests.map(\.name).joined(separator: "  ·  ")

        VStack(spacing: ctx.s(7)) {
            Rectangle()
                .fill(block.opacity(0.22))
                .frame(height: 1)

            Text("— SPECIAL GUESTS —")
                .font(.system(size: ctx.s(8.5), weight: .black, design: .monospaced))
                .foregroundColor(Color(hex: 0x5A5146))
                .tracking(1.4)

            Text(lineupText)
                .font(.system(size: ctx.s(13), weight: .heavy))
                .foregroundColor(block)
                .multilineTextAlignment(.center)
                .lineSpacing(ctx.s(5))
                .fixedSize(horizontal: false, vertical: true)
                .padding(.horizontal, ctx.s(8))
        }
    }
}

// MARK: - Band 06: AWARDS (年度颁奖贴纸墙 + 1-row Archive Strip)

private struct AnnualAwardsBand: View {
    let ctx: AnnualRenderContext

    var body: some View {
        let report = ctx.report
        let p = ctx.palette(.awards)
        let awards = AnnualReportLogic.buildAnnualAwards(for: report)
        let rowStarts = Array(stride(from: 0, to: awards.count, by: 2))
        let archiveItems: [AnnualStatEntry] = [
            AnnualStatEntry(value: AnnualReportLogic.formatAnnualCount(report.favoritesCount), label: "红心"),
            AnnualStatEntry(value: AnnualReportLogic.formatAnnualCount(report.playlistsCount), label: "歌单"),
            AnnualStatEntry(value: AnnualReportLogic.formatAnnualCount(report.totalPlaylistTracksCount), label: "歌单曲目"),
            AnnualStatEntry(value: AnnualReportLogic.formatAnnualCount(report.downloadsCount), label: "离线")
        ]

        AnnualBandContainer(palette: p, ctx: ctx) {
            VStack(alignment: .leading, spacing: ctx.s(18)) {
                AnnualKicker(index: "06", zh: "年度颁奖墙", en: "ANNUAL AWARDS", palette: p, ctx: ctx)

                VStack(spacing: ctx.s(12)) {
                    ForEach(rowStarts, id: \.self) { start in
                        let end = min(start + 2, awards.count)
                        HStack(alignment: .top, spacing: ctx.s(10)) {
                            ForEach(start..<end, id: \.self) { idx in
                                AnnualAwardStickerView(
                                    badge: awards[idx],
                                    tiltDegrees: idx % 2 == 0 ? -1.5 : 1.5,
                                    ctx: ctx
                                )
                                .frame(maxWidth: .infinity)
                            }
                            if end - start == 1 {
                                Color.clear.frame(maxWidth: .infinity)
                            }
                        }
                    }
                }
                .padding(.vertical, ctx.s(4))
                .padding(.horizontal, ctx.s(2))

                AnnualArchiveSummaryStrip(items: archiveItems, ctx: ctx)
            }
        }
    }
}

private struct AnnualAwardStickerView: View {
    let badge: AnnualAwardBadge
    let tiltDegrees: Double
    let ctx: AnnualRenderContext

    var body: some View {
        let sp = AnnualReportSkin.awardStickerPalette(slot: badge.accentSlot)
        let block = ctx.skin.popBlock

        AnnualNeoShadowBox(
            fill: sp.bg,
            borderColor: block,
            borderWidth: 2,
            shadowOffset: ctx.isPoster ? 3.5 : 4,
            cornerRadius: 6
        ) {
            VStack(alignment: .leading, spacing: ctx.s(7)) {
                Text(verbatim: badge.tag)
                    .font(.system(size: ctx.s(8.5), weight: .black, design: .monospaced))
                    .foregroundColor(sp.tagInk)
                    .tracking(0.8)
                    .padding(.horizontal, ctx.s(6.5))
                    .padding(.vertical, ctx.s(3))
                    .background(sp.tagBg)
                    .lineLimit(1)

                Text(badge.title)
                    .font(.system(size: ctx.s(16.5), weight: .black))
                    .foregroundColor(sp.ink)
                    .lineLimit(2)
                    .fixedSize(horizontal: false, vertical: true)

                Text(badge.subtitle)
                    .font(.system(size: ctx.s(11), weight: .bold))
                    .foregroundColor(sp.sub)
                    .lineSpacing(ctx.s(2.5))
                    .fixedSize(horizontal: false, vertical: true)
            }
            .padding(ctx.s(12))
            .frame(maxWidth: .infinity, minHeight: ctx.s(114), alignment: .topLeading)
        }
        .rotationEffect(.degrees(tiltDegrees))
    }
}

private struct AnnualArchiveSummaryStrip: View {
    let items: [AnnualStatEntry]
    let ctx: AnnualRenderContext

    var body: some View {
        let block = ctx.skin.popBlock

        AnnualNeoShadowBox(
            fill: Color.white,
            borderColor: block,
            borderWidth: 2,
            shadowOffset: ctx.isPoster ? 3 : 3.5,
            cornerRadius: 5
        ) {
            HStack(spacing: 0) {
                ForEach(items.indices, id: \.self) { idx in
                    if idx > 0 {
                        Rectangle()
                            .fill(block.opacity(0.25))
                            .frame(width: 1, height: ctx.s(28))
                    }
                    VStack(spacing: 2.5) {
                        Text(items[idx].value)
                            .font(ctx.skin.number(ctx.s(16.5)))
                            .foregroundColor(block)
                            .lineLimit(1)
                            .minimumScaleFactor(0.6)
                        Text(items[idx].label)
                            .font(.system(size: ctx.s(9.5), weight: .bold))
                            .foregroundColor(Color(hex: 0x5A5146))
                            .lineLimit(1)
                            .minimumScaleFactor(0.75)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, ctx.s(10))
                }
            }
        }
    }
}

// MARK: - Band 07: EPILOGUE (年度结语 + CTA / 2-Line Poster QR Colophon)

private struct AnnualEpilogueBand: View {
    let ctx: AnnualRenderContext
    let isExportingPoster: Bool
    let onExportPoster: (() -> Void)?

    var body: some View {
        let report = ctx.report
        let skin = ctx.skin
        let p = ctx.palette(.epilogue)

        AnnualBandContainer(palette: p, ctx: ctx, topPadding: 34, bottomPadding: ctx.isPoster ? 22 : 48) {
            VStack(spacing: ctx.s(18)) {
                HStack(spacing: 10) {
                    Rectangle()
                        .fill(p.accent)
                        .frame(width: ctx.s(34), height: 2)
                    Image(systemName: "sparkle")
                        .font(.system(size: ctx.s(11), weight: .bold))
                        .foregroundColor(p.accent)
                    Rectangle()
                        .fill(p.accent)
                        .frame(width: ctx.s(34), height: 2)
                }

                Text(JournalCopyHelper.poeticClosingQuote(for: report))
                    .font(.system(size: ctx.s(17.5), weight: .black))
                    .tracking(skin.displayTracking)
                    .foregroundColor(p.ink)
                    .multilineTextAlignment(.center)
                    .lineSpacing(ctx.s(6))
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.horizontal, ctx.s(6))

                Text(verbatim: "LX PURE  ·  \(String(report.year))")
                    .font(skin.kicker(ctx.s(10.5)))
                    .foregroundColor(p.ink)
                    .tracking(2.2)

                if let onExportPoster, !ctx.isPoster {
                    AnnualEpilogueActions(
                        skin: skin,
                        isExportingPoster: isExportingPoster,
                        onExportPoster: onExportPoster
                    )

                    VStack(spacing: 8) {
                        Rectangle()
                            .fill(p.ink.opacity(0.18))
                            .frame(height: 1)
                        HStack {
                            Text("轻雪音乐 · 年度撞色年鉴")
                                .font(.system(size: 11, weight: .bold))
                                .foregroundColor(p.sub)
                            Spacer(minLength: 6)
                            Text(verbatim: "LX PURE REPLAY · \(ctx.dateStamp)")
                                .font(.system(size: 10, weight: .semibold, design: .monospaced))
                                .foregroundColor(p.sub)
                                .lineLimit(1)
                        }
                    }
                } else if ctx.isPoster {
                    ReportPosterDownloadColophon(
                        dividerColor: p.ink.opacity(0.28),
                        dividerHeight: 1.5,
                        titleFont: skin.display(11),
                        titleColor: p.ink,
                        urlColor: p.ink,
                        qrBorderColor: skin.popBlock,
                        qrBorderWidth: 1.5,
                        qrCornerRadius: 2,
                        captionColor: p.sub
                    )
                    .padding(.top, 2)
                }
            }
            .frame(maxWidth: .infinity)
        }
    }
}

private struct AnnualEpilogueActions: View {
    let skin: AnnualReportSkin
    let isExportingPoster: Bool
    let onExportPoster: () -> Void

    var body: some View {
        HStack(spacing: 10) {
            Button(action: onExportPoster) {
                HStack(spacing: 8) {
                    if isExportingPoster {
                        ProgressView()
                            .scaleEffect(0.85)
                            .tint(skin.ctaInk)
                    } else {
                        Image(systemName: "square.and.arrow.down")
                            .font(.system(size: 14, weight: .bold))
                    }
                    Text(isExportingPoster ? "正在印制年度长图…" : "保存年度长图")
                        .font(.system(size: 15, weight: .black))
                        .tracking(0.6)
                }
                .foregroundColor(skin.ctaInk)
                .frame(maxWidth: .infinity)
                .frame(height: 50)
                .background(
                    RoundedRectangle(cornerRadius: 4, style: .continuous)
                        .fill(skin.ctaBg)
                )
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .disabled(isExportingPoster)

            Button(action: onExportPoster) {
                Image(systemName: "square.and.arrow.up")
                    .font(.system(size: 16, weight: .bold))
                    .foregroundColor(skin.shareStroke)
                    .frame(width: 50, height: 50)
                    .overlay(
                        RoundedRectangle(cornerRadius: 4, style: .continuous)
                            .strokeBorder(skin.shareStroke, lineWidth: skin.shareStrokeWidth)
                    )
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .disabled(isExportingPoster)
            .accessibilityLabel("分享年度长图")
        }
    }
}
