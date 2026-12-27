import Foundation

final class MusicAggregator: Sendable {
    private static let cjkVariantMarkers: [String] = [
        "伴奏", "纯音乐", "现场", "演唱会", "翻唱", "原唱", "伴唱",
        "钢琴", "吉他", "弹唱", "清唱", "女声", "男声", "女生版", "男生版",
        "烟嗓", "戏腔", "改编", "网友改编", "自白版", "混音", "变速", "加速版",
        "降调", "铃声", "片段", "口哨", "古筝", "笛子", "二胡", "萨克斯",
        "小提琴", "大提琴", "八音盒", "串烧"
    ]
    private static let asciiVariantMarkerRegexes: [NSRegularExpression] = [
        "instrumental", "dj", "remix", "live", "cover", "ktv",
        "beat", "bgm", "musicbox", "music\\s+box", "medley"
    ].map { marker in
        try! NSRegularExpression(pattern: "(?<![a-z])\(marker)(?![a-z])", options: [.caseInsensitive])
    }
    private static let vsVariantRegex = try! NSRegularExpression(
        pattern: "(?:^|[\\s(（\\[\\-_])vs(?:$|[\\s)）\\]\\-_])|\\([^)]*vs[^)]*\\)|（[^）]*vs[^）]*）",
        options: [.caseInsensitive]
    )
    private static let unofficialArtistMarkers: [String] = [
        "+", "＋", "翻唱", "原唱", "网友", "翻自"
    ]
    private static let unofficialArtistCoverRegex = try! NSRegularExpression(
        pattern: "(?<![a-z])cover(?![a-z])",
        options: [.caseInsensitive]
    )
    private static let unknownArtistTokens: Set<String> = [
        "未知歌手", "未知", "未知艺术家", "未知艺人", "佚名", "unknown", "unknownartist", "variousartists", "va"
    ]
    private static let artistSeparators = CharacterSet(charactersIn: "/／、,，&＆;；|｜")
    private static let stripPunctuation = CharacterSet(charactersIn: "'.,，&\"、()（）`~-<>|/[]!！·")

    let netEase: NetEaseProvider
    let qq: QqMusicProvider
    let kuwo: KuwoProvider
    let kugou: KugouProvider
    let qishui: QishuiProvider

    init(session: URLSession) {
        self.netEase = NetEaseProvider(session: session)
        self.qq = QqMusicProvider(session: session)
        self.kuwo = KuwoProvider(session: session)
        self.kugou = KugouProvider(session: session)
        self.qishui = QishuiProvider(session: session)
    }

    static func platformPriority(_ source: MusicSource) -> Int {
        switch source {
        case .local: return 5
        case .wy: return 4
        case .tx: return 3
        case .kw: return 2
        case .kg: return 1
        case .mg: return 0
        case .soda: return -1
        }
    }

    static func selectPrimaryAndAlternates(_ group: [Track]) -> Track {
        var seenPlatforms = Set<MusicSource>()
        let bestPerPlatform = group.filter { seenPlatforms.insert($0.source).inserted }
        let sorted = bestPerPlatform.sorted { lhs, rhs in
            let lp = platformPriority(lhs.source)
            let rp = platformPriority(rhs.source)
            if lp != rp { return lp > rp }
            let lHasCover = !(lhs.coverUrl?.isEmpty ?? true)
            let rHasCover = !(rhs.coverUrl?.isEmpty ?? true)
            if lHasCover != rHasCover { return lHasCover }
            return lhs.qualities.count > rhs.qualities.count
        }
        var primary = sorted[0]
        let alternates = Array(sorted.dropFirst())
        primary.alternates = alternates
        if primary.artistNames.isEmpty,
           let resolvedNames = alternates.first(where: { !$0.artistNames.isEmpty })?.artistNames {
            primary = Track(
                id: primary.id,
                title: primary.title,
                artist: primary.artist,
                album: primary.album,
                source: primary.source,
                songmid: primary.songmid,
                durationMs: primary.durationMs,
                coverUrl: primary.coverUrl,
                albumId: primary.albumId,
                albumMid: primary.albumMid,
                hash: primary.hash,
                strMediaMid: primary.strMediaMid,
                songId: primary.songId,
                qualities: primary.qualities,
                localUri: primary.localUri,
                cachedFilePath: primary.cachedFilePath,
                alternates: alternates,
                artistNames: resolvedNames
            )
        }
        return primary
    }

    static func normalizeText(_ str: String) -> String {
        let lowered = str.lowercased()
        return lowered.unicodeScalars.filter { scalar in
            !CharacterSet.whitespacesAndNewlines.contains(scalar) && !stripPunctuation.contains(scalar)
        }.map(String.init).joined()
    }

    static func artistTokens(_ artist: String) -> Set<String> {
        Set(
            artist.components(separatedBy: artistSeparators)
                .map { normalizeText($0) }
                .filter { !$0.isEmpty && !unknownArtistTokens.contains($0) }
        )
    }

    private static func isCjkScalar(_ scalar: UnicodeScalar) -> Bool {
        let v = scalar.value
        return (0x4E00...0x9FFF).contains(v) ||
            (0x3400...0x4DBF).contains(v) ||
            (0xF900...0xFAFF).contains(v) ||
            (0x3040...0x30FF).contains(v) ||
            (0xAC00...0xD7AF).contains(v) ||
            (0x20000...0x2A6DF).contains(v)
    }

    static func containsCjk(_ text: String) -> Bool {
        text.unicodeScalars.contains { isCjkScalar($0) }
    }

    private static func isPureAsciiAlias(_ text: String) -> Bool {
        guard text.count >= 2 else { return false }
        var hasLetter = false
        for scalar in text.unicodeScalars {
            let v = scalar.value
            let isLower = (0x61...0x7A).contains(v)
            let isUpper = (0x41...0x5A).contains(v)
            let isDigit = (0x30...0x39).contains(v)
            if isLower || isUpper {
                hasLetter = true
            } else if !isDigit {
                return false
            }
        }
        return hasLetter
    }

    private static func splitCjkAndNonCjk(_ text: String) -> (cjk: String, nonCjk: String) {
        var cjkScalars = String.UnicodeScalarView()
        var nonCjkScalars = String.UnicodeScalarView()
        for scalar in text.unicodeScalars {
            if isCjkScalar(scalar) {
                cjkScalars.append(scalar)
            } else {
                nonCjkScalars.append(scalar)
            }
        }
        return (String(cjkScalars), String(nonCjkScalars))
    }

    static func isArtistTokenMatch(_ a: String, _ b: String) -> Bool {
        guard !a.isEmpty, !b.isEmpty else { return false }
        if a == b { return true }
        let partA = splitCjkAndNonCjk(a)
        let partB = splitCjkAndNonCjk(b)
        let nonCjkAValid = partA.nonCjk.isEmpty || isPureAsciiAlias(partA.nonCjk)
        let nonCjkBValid = partB.nonCjk.isEmpty || isPureAsciiAlias(partB.nonCjk)
        if nonCjkAValid && nonCjkBValid {
            if partA.cjk.count >= 2 && partA.cjk == partB.cjk {
                return true
            }
            if !partA.nonCjk.isEmpty && partA.nonCjk == partB.nonCjk &&
                (partA.cjk.isEmpty || partB.cjk.isEmpty) {
                return true
            }
        }
        return false
    }

    static func extractBaseTitle(_ title: String) -> String {
        let trimmed = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return "" }
        let delimiters = ["(", "（", "【", "[", " - ", " — ", " – ", "-《", "—《", "–《", "《"]
        var cutIndex: String.Index?
        for delim in delimiters {
            if let range = trimmed.range(of: delim), range.lowerBound > trimmed.startIndex {
                if let existing = cutIndex {
                    if range.lowerBound < existing { cutIndex = range.lowerBound }
                } else {
                    cutIndex = range.lowerBound
                }
            }
        }
        let prefix = cutIndex.map { String(trimmed[..<$0]) } ?? trimmed
        let cleaned = prefix.trimmingCharacters(in: .whitespacesAndNewlines)
        return cleaned.isEmpty ? trimmed : cleaned
    }

    private static func matchesRegex(_ regex: NSRegularExpression, in text: String) -> Bool {
        let ns = text as NSString
        return regex.firstMatch(in: text, options: [], range: NSRange(location: 0, length: ns.length)) != nil
    }

    static func hasUnofficialArtistMismatch(sourceArtist: String, candidateArtist: String) -> Bool {
        let src = sourceArtist.lowercased()
        let cand = candidateArtist.lowercased()
        if unofficialArtistMarkers.contains(where: { cand.contains($0) != src.contains($0) }) {
            return true
        }
        return matchesRegex(unofficialArtistCoverRegex, in: candidateArtist) !=
            matchesRegex(unofficialArtistCoverRegex, in: sourceArtist)
    }

    static func hasVariantMismatch(_ titleA: String, _ titleB: String) -> Bool {
        let a = titleA.lowercased()
        let b = titleB.lowercased()
        if cjkVariantMarkers.contains(where: { a.contains($0) != b.contains($0) }) {
            return true
        }
        if asciiVariantMarkerRegexes.contains(where: { matchesRegex($0, in: titleA) != matchesRegex($0, in: titleB) }) {
            return true
        }
        return matchesRegex(vsVariantRegex, in: titleA) != matchesRegex(vsVariantRegex, in: titleB)
    }

    static func isTrackMatch(_ source: Track, _ candidate: Track, maxDurationDiffMs: Int64 = 7_000) -> Bool {
        let fTitle = normalizeText(source.title)
        let cTitle = normalizeText(candidate.title)
        guard !fTitle.isEmpty, !cTitle.isEmpty else { return false }
        if hasVariantMismatch(source.title, candidate.title) { return false }
        if hasUnofficialArtistMismatch(sourceArtist: source.artist, candidateArtist: candidate.artist) {
            return false
        }

        let srcHasPlus = source.title.contains("+") || source.title.contains("＋")
        let candHasPlus = candidate.title.contains("+") || candidate.title.contains("＋")
        if srcHasPlus != candHasPlus { return false }

        let fBase = normalizeText(extractBaseTitle(source.title))
        let cBase = normalizeText(extractBaseTitle(candidate.title))
        let titleMatch = (cTitle == fTitle) || (!fBase.isEmpty && cBase == fBase)
        guard titleMatch else { return false }

        let fTokens = artistTokens(source.artist)
        let cTokens = artistTokens(candidate.artist)
        if !fTokens.isEmpty {
            if cTokens.isEmpty { return false }
            let hasOverlap = fTokens.contains { ft in
                cTokens.contains { ct in isArtistTokenMatch(ft, ct) }
            }
            if !hasOverlap { return false }
        }

        if source.durationMs > 0 && candidate.durationMs > 0 {
            if abs(source.durationMs - candidate.durationMs) > maxDurationDiffMs {
                return false
            }
        }
        return true
    }

    func searchSinglePlatform(source: MusicSource, query: String, page: Int = 1, limit: Int = 25) async -> [Track] {
        switch source {
        case .wy: return await netEase.search(query: query, page: page, limit: limit)
        case .tx: return await qq.search(query: query, page: page, limit: limit)
        case .kw: return await kuwo.search(query: query, page: page, limit: limit)
        case .kg: return await kugou.search(query: query, page: page, limit: limit)
        default: return []
        }
    }

    func searchAggregated(query: String, limitPerPlatform: Int = 15) async -> [Track] {
        let platforms: [MusicSource] = [.wy, .tx, .kw, .kg]
        let batches: [(Int, [Track])] = await withTaskGroup(of: (Int, [Track]).self) { group in
            for (idx, platform) in platforms.enumerated() {
                group.addTask {
                    let tracks = await self.searchSinglePlatform(source: platform, query: query, page: 1, limit: limitPerPlatform)
                    return (idx, tracks)
                }
            }
            var res: [(Int, [Track])] = []
            for await item in group { res.append(item) }
            return res.sorted { $0.0 < $1.0 }
        }

        let orderedBatches = batches.map(\.1)
        let maxLen = orderedBatches.map(\.count).max() ?? 0
        var interleaved: [Track] = []
        for i in 0..<maxLen {
            for batch in orderedBatches where i < batch.count {
                interleaved.append(batch[i])
            }
        }

        var groups: [[Track]] = []
        var keyToGroupIndices: [String: [Int]] = [:]

        for track in interleaved {
            let key = normalizeKey(title: track.title, artist: track.artist)
            let bucketIndices = keyToGroupIndices[key] ?? []
            var matchedGroupIdx: Int?
            for gIdx in bucketIndices {
                let group = groups[gIdx]
                guard let head = group.first else { continue }
                let samePlatformExists = group.contains { $0.source == track.source }
                if !samePlatformExists &&
                    Self.isTrackMatch(head, track, maxDurationDiffMs: 12_000) &&
                    Self.isTrackMatch(track, head, maxDurationDiffMs: 12_000) {
                    matchedGroupIdx = gIdx
                    break
                }
            }
            if let gIdx = matchedGroupIdx {
                groups[gIdx].append(track)
            } else {
                let newIdx = groups.count
                groups.append([track])
                keyToGroupIndices[key, default: []].append(newIdx)
            }
        }

        return groups.map { Self.selectPrimaryAndAlternates($0) }
    }

    func findAlternativeTracks(for track: Track, allowedPlatformCodes: Set<String>) async -> [Track] {
        let targetPlatforms: [MusicSource] = [.wy, .tx, .kw, .kg].filter {
            $0 != track.source && allowedPlatformCodes.contains($0.code)
        }
        guard !targetPlatforms.isEmpty else { return [] }

        let fTitle = Self.normalizeText(track.title)
        guard !fTitle.isEmpty else { return [] }

        let primaryArtist = ArtistParser.extractArtists(from: track).first ?? ""
        let query = "\(track.title) \(primaryArtist)".trimmingCharacters(in: .whitespacesAndNewlines)

        let candidates: [Track] = await withTaskGroup(of: [Track].self) { group in
            for platform in targetPlatforms {
                group.addTask {
                    await self.searchSinglePlatform(source: platform, query: query, page: 1, limit: 10)
                }
            }
            var all: [Track] = []
            for await batch in group { all.append(contentsOf: batch) }
            return all
        }

        return candidates.filter { candidate in
            Self.isTrackMatch(track, candidate)
        }.sorted { lhs, rhs in
            let lExact = Self.normalizeText(lhs.title) == fTitle ? 0 : 1
            let rExact = Self.normalizeText(rhs.title) == fTitle ? 0 : 1
            if lExact != rExact { return lExact < rExact }
            let lp = Self.platformPriority(lhs.source)
            let rp = Self.platformPriority(rhs.source)
            if lp != rp { return lp > rp }
            let lDiff = (track.durationMs > 0 && lhs.durationMs > 0) ? abs(track.durationMs - lhs.durationMs) : 3000
            let rDiff = (track.durationMs > 0 && rhs.durationMs > 0) ? abs(track.durationMs - rhs.durationMs) : 3000
            return lDiff < rDiff
        }
    }

    func getHotPlaylists(source: MusicSource, page: Int = 1) async -> [OnlinePlaylist] {
        switch source {
        case .wy: return await netEase.getHotPlaylists(page: page)
        case .tx: return await qq.getHotPlaylists(page: page)
        case .kw: return await kuwo.getHotPlaylists(page: page)
        case .soda: return await qishui.getHotPlaylists(page: page)
        default: return await netEase.getHotPlaylists(page: page)
        }
    }

    func getLeaderboards(source: MusicSource) -> [LeaderboardItem] {
        switch source {
        case .wy: return netEase.leaderboards
        case .tx: return qq.leaderboards
        case .kw: return kuwo.leaderboards
        case .soda: return qishui.leaderboards
        default: return netEase.leaderboards
        }
    }

    func getPlaylistDetail(source: MusicSource, idOrUrl: String) async -> Result<PlaylistDetailResult, Error> {
        switch source {
        case .wy: return await netEase.getPlaylistDetail(rawIdOrUrl: idOrUrl)
        case .tx: return await qq.getPlaylistDetail(rawIdOrUrl: idOrUrl)
        case .kw: return await kuwo.getPlaylistDetail(rawIdOrUrl: idOrUrl)
        case .soda: return await qishui.getPlaylistDetail(rawIdOrUrl: idOrUrl)
        default: return .failure(LxRuntimeError.message("暂不支持该平台歌单详情"))
        }
    }

    func getLeaderboardDetail(board: LeaderboardItem) async -> Result<PlaylistDetailResult, Error> {
        switch board.source {
        case .wy: return await netEase.getPlaylistDetail(rawIdOrUrl: board.bangId)
        case .tx: return await qq.getLeaderboardDetail(board: board)
        case .kw: return await kuwo.getLeaderboardDetail(board: board)
        case .soda: return await qishui.getLeaderboardDetail(board: board)
        default: return .failure(LxRuntimeError.message("暂不支持该平台榜单"))
        }
    }

    func importExternalPlaylist(rawInput: String, preferredSource: MusicSource? = nil) async -> Result<PlaylistDetailResult, Error> {
        let text = rawInput.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else {
            return .failure(LxRuntimeError.message("请粘贴歌单链接或歌单 ID"))
        }

        let lower = text.lowercased()
        let detected: MusicSource
        if lower.contains("163.com") || lower.contains("163cn.tv") {
            detected = .wy
        } else if lower.contains("qq.com") {
            detected = .tx
        } else if lower.contains("kuwo.cn") {
            detected = .kw
        } else if let preferredSource {
            detected = preferredSource
        } else {
            detected = .wy
        }
        return await getPlaylistDetail(source: detected, idOrUrl: text)
    }

    func fetchLyrics(for track: Track, resolvedTrack: Track? = nil) async -> ParsedLyrics {
        var attemptedKeys = Set<String>()

        // Step 1: Original track direct fetch
        if let key = Self.lyricAttemptKey(for: track) {
            attemptedKeys.insert(key)
            let direct = await fetchDirectLyrics(for: track)
            if !direct.isEmpty { return direct }
        }
        if Task.isCancelled { return ParsedLyrics() }

        // Step 2: Cross-platform resolvedTrack & track.alternates
        var crossPlatformCandidates: [Track] = []
        if let resolvedTrack {
            crossPlatformCandidates.append(resolvedTrack)
        }
        crossPlatformCandidates.append(contentsOf: track.alternates)

        for cand in crossPlatformCandidates {
            if Task.isCancelled { return ParsedLyrics() }
            guard let key = Self.lyricAttemptKey(for: cand),
                  attemptedKeys.insert(key).inserted else {
                continue
            }
            let res = await fetchDirectLyrics(for: cand)
            if !res.isEmpty { return res }
        }
        if Task.isCancelled { return ParsedLyrics() }

        // Step 3: Concurrent NetEase & QQ search fallback (bounded top 2 per platform)
        let trimmedTitle = track.title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedTitle.isEmpty else { return ParsedLyrics() }
        let primaryArtist = ArtistParser.extractArtists(from: track).first ?? ""
        let query = "\(track.title) \(primaryArtist)".trimmingCharacters(in: .whitespacesAndNewlines)
        guard !query.isEmpty else { return ParsedLyrics() }

        let (wyCandidates, txCandidates): ([Track], [Track]) = await withTaskGroup(of: (Bool, [Track]).self) { group in
            group.addTask {
                let list = await self.netEase.search(query: query, page: 1, limit: 5)
                return (true, list)
            }
            group.addTask {
                let list = await self.qq.search(query: query, page: 1, limit: 5)
                return (false, list)
            }
            var wy: [Track] = []
            var tx: [Track] = []
            for await (isWy, list) in group {
                if isWy { wy = list } else { tx = list }
            }
            return (wy, tx)
        }
        if Task.isCancelled { return ParsedLyrics() }

        let wyMatches = wyCandidates.filter { cand in
            guard let key = Self.lyricAttemptKey(for: cand),
                  !attemptedKeys.contains(key) else { return false }
            return Self.isTrackMatch(track, cand, maxDurationDiffMs: 10_000)
        }.prefix(2)

        let txMatches = txCandidates.filter { cand in
            guard let key = Self.lyricAttemptKey(for: cand),
                  !attemptedKeys.contains(key) else { return false }
            return Self.isTrackMatch(track, cand, maxDurationDiffMs: 10_000)
        }.prefix(2)

        for cand in wyMatches {
            if Task.isCancelled { return ParsedLyrics() }
            if let key = Self.lyricAttemptKey(for: cand) {
                attemptedKeys.insert(key)
            }
            let res = await netEase.getLyric(songmid: cand.songmid)
            if !res.isEmpty { return res }
        }
        for cand in txMatches {
            if Task.isCancelled { return ParsedLyrics() }
            if let key = Self.lyricAttemptKey(for: cand) {
                attemptedKeys.insert(key)
            }
            let res = await qq.getLyric(songmid: cand.songmid)
            if !res.isEmpty { return res }
        }
        return ParsedLyrics()
    }

    private static func lyricAttemptKey(for track: Track) -> String? {
        guard !track.isLocal, track.source != .mg else { return nil }
        let mid = track.songmid.trimmingCharacters(in: .whitespacesAndNewlines)
        if track.source == .kg {
            let hash = (track.hash ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            let token = !mid.isEmpty ? mid : hash
            guard !token.isEmpty else { return nil }
            return "\(track.source.code):\(token)"
        }
        guard !mid.isEmpty else { return nil }
        return "\(track.source.code):\(mid)"
    }

    private func fetchDirectLyrics(for candidate: Track) async -> ParsedLyrics {
        let mid = candidate.songmid.trimmingCharacters(in: .whitespacesAndNewlines)
        switch candidate.source {
        case .wy: return await netEase.getLyric(songmid: mid)
        case .tx: return await qq.getLyric(songmid: mid)
        case .kw: return await kuwo.getLyric(songmid: mid)
        case .kg: return await kugou.getLyric(track: candidate)
        case .soda: return await qishui.getLyric(songmid: mid)
        default: return ParsedLyrics()
        }
    }

    func resolveCoverIfNeeded(for track: Track) async -> String? {
        if let cover = track.coverUrl, !cover.isEmpty { return cover }
        if track.source == .kw {
            return await kuwo.resolveCover(songmid: track.songmid)
        }
        return nil
    }

    private func normalizeKey(title: String, artist: String) -> String {
        let sortedArtists = Self.artistTokens(artist).sorted().joined(separator: "_")
        return "\(Self.normalizeText(title))_\(sortedArtists)"
    }
}
