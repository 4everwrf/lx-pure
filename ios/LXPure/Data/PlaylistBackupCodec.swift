import Foundation
import zlib

enum PlaylistBackupError: LocalizedError, Equatable, Sendable {
    case message(String)

    var errorDescription: String? {
        switch self {
        case .message(let msg):
            return msg
        }
    }
}

struct ImportedUserPlaylist: Equatable, Sendable {
    let name: String
    let description: String
    let coverUrl: String?
    let sourceUrl: String?
    let tracks: [Track]
}

struct ParsedPlaylistBackup: Equatable, Sendable {
    let favoritesTracks: [Track]
    let userPlaylists: [ImportedUserPlaylist]
    let isSingleList: Bool
    let sourceFormat: String
    let skippedTrackCount: Int

    init(
        favoritesTracks: [Track],
        userPlaylists: [ImportedUserPlaylist],
        isSingleList: Bool = false,
        sourceFormat: String = "playList_v2",
        skippedTrackCount: Int = 0
    ) {
        self.favoritesTracks = favoritesTracks
        self.userPlaylists = userPlaylists
        self.isSingleList = isSingleList
        self.sourceFormat = sourceFormat
        self.skippedTrackCount = skippedTrackCount
    }

    var playlists: [ImportedUserPlaylist] {
        userPlaylists
    }

    var hasAnyContent: Bool {
        !favoritesTracks.isEmpty || !userPlaylists.isEmpty
    }
}

struct ImportPlaylistBackupSummary: Equatable, Sendable {
    let hasAnyContent: Bool
    let addedFavoritesCount: Int
    let createdPlaylistsCount: Int
    let mergedPlaylistsCount: Int
    let addedPlaylistTracksCount: Int
    let truncatedTracksCount: Int
    let skippedPlaylistLimitCount: Int
    let duplicateFavoritesCount: Int
    let duplicatePlaylistTracksCount: Int
    let skippedInvalidTracksCount: Int

    init(
        hasAnyContent: Bool = true,
        addedFavoritesCount: Int = 0,
        createdPlaylistsCount: Int = 0,
        mergedPlaylistsCount: Int = 0,
        addedPlaylistTracksCount: Int = 0,
        truncatedTracksCount: Int = 0,
        skippedPlaylistLimitCount: Int = 0,
        duplicateFavoritesCount: Int = 0,
        duplicatePlaylistTracksCount: Int = 0,
        skippedInvalidTracksCount: Int = 0
    ) {
        self.hasAnyContent = hasAnyContent
        self.addedFavoritesCount = addedFavoritesCount
        self.createdPlaylistsCount = createdPlaylistsCount
        self.mergedPlaylistsCount = mergedPlaylistsCount
        self.addedPlaylistTracksCount = addedPlaylistTracksCount
        self.truncatedTracksCount = truncatedTracksCount
        self.skippedPlaylistLimitCount = skippedPlaylistLimitCount
        self.duplicateFavoritesCount = duplicateFavoritesCount
        self.duplicatePlaylistTracksCount = duplicatePlaylistTracksCount
        self.skippedInvalidTracksCount = skippedInvalidTracksCount
    }

    var createdPlaylistCount: Int { createdPlaylistsCount }
    var mergedPlaylistCount: Int { mergedPlaylistsCount }
    var skippedTracksLimitCount: Int { truncatedTracksCount }

    func formatUserMessage() -> String {
        if !hasAnyContent {
            return "备份文件中没有可导入的歌单或曲目"
        }
        if addedFavoritesCount == 0 &&
            createdPlaylistsCount == 0 &&
            mergedPlaylistsCount == 0 &&
            skippedPlaylistLimitCount == 0 &&
            truncatedTracksCount == 0 {
            return "备份中的歌单与曲目均已存在，无需重复导入"
        }

        var parts: [String] = []
        if addedFavoritesCount > 0 {
            parts.append("新增 \(addedFavoritesCount) 首喜欢")
        }
        if createdPlaylistsCount > 0 {
            parts.append("新建 \(createdPlaylistsCount) 个歌单")
        }
        if mergedPlaylistsCount > 0 {
            parts.append("合并更新 \(mergedPlaylistsCount) 个同名歌单")
        }

        let base = !parts.isEmpty
            ? "导入完成：\(parts.joined(separator: "，"))"
            : "未导入新增内容"

        var notices: [String] = []
        if truncatedTracksCount > 0 {
            notices.append("超出单列表上限截断 \(truncatedTracksCount) 首")
        }
        if skippedPlaylistLimitCount > 0 {
            notices.append("歌单总数达上限跳过 \(skippedPlaylistLimitCount) 个")
        }
        return notices.isEmpty ? base : "\(base)（\(notices.joined(separator: "，"))）"
    }
}

enum PlaylistBackupCodec {
    static let maxImportCompressedBytes = 8 * 1024 * 1024
    static let maxImportPlainJsonBytes = 16 * 1024 * 1024
    static let maxImportDecompressedBytes = 16 * 1024 * 1024
    static let maxFavoritesTracks = 10_000

    private static let supportedLocalAudioExtensions: Set<String> = [
        "mp3", "flac", "m4a", "wav", "aac", "alac", "aiff", "caf", "mp4"
    ]

    private static let officialLxOnlineSources: Set<String> = [
        "wy", "tx", "kw", "kg", "mg"
    ]

    private static let whitespaceCollapseRegex = try! NSRegularExpression(
        pattern: "\\s+",
        options: []
    )

    private static let shareableHttpUrlRegex = try! NSRegularExpression(
        pattern: "https?://[^\\s\"'<>，。；！）)】\\]]+",
        options: [.caseInsensitive]
    )

    private static let platformSourceKeyRegex = try! NSRegularExpression(
        pattern: "^([A-Za-z]+):([A-Za-z0-9_-]+)$",
        options: []
    )

    // MARK: - Filenames

    static func sanitizeFileName(_ raw: String) -> String {
        let forbiddenAscii: Set<UInt32> = [
            0x2F, // /
            0x5C, // \
            0x3A, // :
            0x2A, // *
            0x3F, // ?
            0x22, // "
            0x3C, // <
            0x3E, // >
            0x7C  // |
        ]
        var replaced = ""
        replaced.reserveCapacity(raw.count)
        for scalar in raw.unicodeScalars {
            if scalar.value <= 0x1F || forbiddenAscii.contains(scalar.value) {
                replaced.append("_")
            } else {
                replaced.unicodeScalars.append(scalar)
            }
        }
        let collapsed = collapseWhitespace(replaced)
        let trimSet = CharacterSet(charactersIn: " ._").union(.whitespacesAndNewlines)
        let trimmed = collapsed.trimmingCharacters(in: trimSet)
        let capped = String(trimmed.prefix(48)).trimmingCharacters(in: trimSet)
        return capped.isEmpty ? "playlist" : capped
    }

    static func defaultPlainTextFileName(playlistName: String) -> String {
        "\(sanitizeFileName(playlistName)).txt"
    }

    static func defaultSinglePlaylistJsonFileName(playlistName: String) -> String {
        "lx_list_part_\(sanitizeFileName(playlistName)).json"
    }

    static func defaultFullBackupFileName(date: Date = Date()) -> String {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.calendar = Calendar(identifier: .gregorian)
        formatter.dateFormat = "yyyyMMdd"
        return "lx_list_backup_\(formatter.string(from: date)).json"
    }

    // MARK: - Plain Text Export

    static func formatPlainTextTrackList(_ tracks: [Track]) -> String {
        var lines: [String] = []
        lines.reserveCapacity(tracks.count)
        for track in tracks {
            let cleanTitle = cleanSingleLineText(track.title)
            if cleanTitle.isEmpty { continue }
            let cleanArtist = cleanSingleLineText(track.artist)
            if cleanArtist.isEmpty || ArtistParser.isUnknownPlaceholder(cleanArtist) {
                lines.append(cleanTitle)
            } else {
                lines.append("\(cleanTitle) - \(cleanArtist)")
            }
        }
        return lines.joined(separator: "\n")
    }

    // MARK: - Shareable Source URL

    static func resolveShareableSourceUrl(_ rawSourceUrl: String?) -> String? {
        guard let rawSourceUrl else { return nil }
        let trimmed = rawSourceUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }

        let nsText = trimmed as NSString
        let fullRange = NSRange(location: 0, length: nsText.length)
        if let match = shareableHttpUrlRegex.firstMatch(in: trimmed, options: [], range: fullRange),
           match.range.location != NSNotFound {
            var candidate = nsText.substring(with: match.range)
            let trailingPunct: Set<Character> = [")", "]", ",", ".", ";", "!", "，", "。", "；", "！", "）", "】"]
            while let last = candidate.last, trailingPunct.contains(last) {
                candidate.removeLast()
            }
            if candidate.count <= 1024,
               let schemeEnd = candidate.range(of: "://") {
                let bodyAfterScheme = String(candidate[schemeEnd.upperBound...])
                if !bodyAfterScheme.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                   bodyAfterScheme.contains(".") {
                    return candidate
                }
            }
        }

        if let (platform, listId) = parsePlatformSourceKey(trimmed) {
            switch platform {
            case "wy":
                return "https://music.163.com/#/playlist?id=\(listId)"
            case "tx":
                return "https://y.qq.com/n/ryqq/playlist/\(listId)"
            case "kw":
                return "https://www.kuwo.cn/playlist_detail/\(listId)"
            default:
                return nil
            }
        }
        return nil
    }

    // MARK: - Official LX Music v2 Export JSON

    static func buildFavoritesPlaylistJson(favorites: [Track]) -> Result<String, Error> {
        guard !favorites.isEmpty else {
            return .failure(PlaylistBackupError.message("“我喜欢的”中还没有可导出的歌曲"))
        }
        let loveObj: [String: Any] = [
            "id": "love",
            "name": "我喜欢的",
            "list": favorites.map { trackToLxV2MusicInfo($0) }
        ]
        let root: [String: Any] = [
            "type": "playListPart_v2",
            "data": loveObj
        ]
        return serializeJsonObject(root)
    }

    static func buildSingleUserPlaylistJson(
        playlist: UserPlaylist,
        tracks: [Track]
    ) -> Result<String, Error> {
        let root: [String: Any] = [
            "type": "playListPart_v2",
            "data": userPlaylistToLxV2ListObject(playlist: playlist, tracks: tracks)
        ]
        return serializeJsonObject(root)
    }

    static func buildFullBackupJson(
        favorites: [Track],
        playlists: [(UserPlaylist, [Track])]
    ) -> Result<String, Error> {
        guard !favorites.isEmpty || !playlists.isEmpty else {
            return .failure(PlaylistBackupError.message("当前没有可导出的收藏或歌单"))
        }
        var listArray: [[String: Any]] = []
        listArray.reserveCapacity((favorites.isEmpty ? 0 : 1) + playlists.count)
        if !favorites.isEmpty {
            listArray.append([
                "id": "love",
                "name": "我喜欢的",
                "list": favorites.map { trackToLxV2MusicInfo($0) }
            ])
        }
        for (playlist, tracks) in playlists {
            listArray.append(userPlaylistToLxV2ListObject(playlist: playlist, tracks: tracks))
        }
        let root: [String: Any] = [
            "type": "playList_v2",
            "data": listArray
        ]
        return serializeJsonObject(root)
    }

    static func userPlaylistToLxV2ListObject(
        playlist: UserPlaylist,
        tracks: [Track]
    ) -> [String: Any] {
        var obj: [String: Any] = [
            "id": "userlist_\(playlist.id)",
            "name": playlist.name,
            "locationUpdateTime": playlist.createdAt,
            "list": tracks.map { trackToLxV2MusicInfo($0) }
        ]
        if let rawSource = playlist.sourceUrl?.trimmingCharacters(in: .whitespacesAndNewlines),
           !rawSource.isEmpty {
            obj["lxPureSourceUrl"] = rawSource
            if let (src, listId) = parsePlatformSourceKey(rawSource),
               officialLxOnlineSources.contains(src) {
                obj["source"] = src
                obj["sourceListId"] = listId
            }
        }
        let cleanDesc = playlist.description.trimmingCharacters(in: .whitespacesAndNewlines)
        if !cleanDesc.isEmpty {
            obj["lxPureDescription"] = cleanDesc
        }
        if let safeCover = sanitizeHttpCoverUrl(playlist.coverUrl?.trimmingCharacters(in: .whitespacesAndNewlines)) {
            obj["lxPureCoverUrl"] = safeCover
        }
        return obj
    }

    static func trackToLxV2MusicInfo(_ track: Track) -> [String: Any] {
        let prefix = "\(track.source.code)_"
        let trimmedMid = track.songmid.trimmingCharacters(in: .whitespacesAndNewlines)
        let effectiveSongmid: String
        if !trimmedMid.isEmpty {
            effectiveSongmid = trimmedMid
        } else if track.id.hasPrefix(prefix) {
            effectiveSongmid = String(track.id.dropFirst(prefix.count))
        } else {
            effectiveSongmid = track.id
        }

        let trimmedId = track.id.trimmingCharacters(in: .whitespacesAndNewlines)
        let baseId = !trimmedId.isEmpty ? trimmedId : "\(track.source.code)_\(effectiveSongmid)"
        // Original LX Music uses `<audioId>_<hash>` (without `kg_` prefix) for Kugou tracks.
        let resolvedId: String
        if track.source == .kg && baseId.count > 3 && baseId.lowercased().hasPrefix("kg_") {
            resolvedId = String(baseId.dropFirst(3))
        } else {
            resolvedId = baseId
        }
        let formattedInterval = track.formattedDuration
        let intervalValue: Any = formattedInterval.isEmpty ? NSNull() : formattedInterval
        let safeCoverUrl = sanitizeHttpCoverUrl(track.coverUrl?.trimmingCharacters(in: .whitespacesAndNewlines)) ?? ""

        var meta: [String: Any] = [
            "albumName": track.album,
            "picUrl": safeCoverUrl
        ]

        if track.source == .local {
            let trimmedLocal = track.localUri?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let localFile = !trimmedLocal.isEmpty ? trimmedLocal : effectiveSongmid
            meta["songId"] = localFile
            meta["filePath"] = localFile
            meta["ext"] = extractLocalExtension(from: localFile)
        } else {
            if track.source == .wy, let numericMid = Int64(effectiveSongmid) {
                meta["songId"] = numericMid
            } else {
                meta["songId"] = effectiveSongmid
            }

            let nonBlankQualities = track.qualities.filter {
                !$0.type.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            }
            let effectiveQualities: [QualityInfo] = nonBlankQualities.isEmpty
                ? [QualityInfo(type: "128k"), QualityInfo(type: "320k"), QualityInfo(type: "flac")]
                : nonBlankQualities

            var qualitysArray: [[String: Any]] = []
            qualitysArray.reserveCapacity(effectiveQualities.count)
            var qualitysMap: [String: Any] = [:]

            for q in effectiveQualities {
                var arrItem: [String: Any] = [
                    "type": q.type,
                    "size": q.size
                ]
                var mapItem: [String: Any] = [
                    "size": q.size
                ]
                if let h = q.hash, !h.isEmpty {
                    arrItem["hash"] = h
                    mapItem["hash"] = h
                }
                qualitysArray.append(arrItem)
                qualitysMap[q.type] = mapItem
            }

            meta["qualitys"] = qualitysArray
            meta["_qualitys"] = qualitysMap

            if let albumId = track.albumId, !albumId.isEmpty {
                meta["albumId"] = albumId
            }
            if let albumMid = track.albumMid, !albumMid.isEmpty {
                meta["albumMid"] = albumMid
            }
            if let strMediaMid = track.strMediaMid, !strMediaMid.isEmpty {
                meta["strMediaMid"] = strMediaMid
            }
            if let hash = track.hash, !hash.isEmpty {
                meta["hash"] = hash
            }
            if let songId = track.songId, !songId.isEmpty {
                if let numId = Int64(songId) {
                    meta["id"] = numId
                } else {
                    meta["id"] = songId
                }
                meta["lxPureSongId"] = songId
            }
            if track.source == .mg {
                meta["copyrightId"] = effectiveSongmid
            }
        }

        if track.durationMs > 0 {
            meta["lxPureDurationMs"] = track.durationMs
        }
        if !track.artistNames.isEmpty {
            meta["lxPureArtistNames"] = track.artistNames
        }
        if !track.songmid.isEmpty {
            meta["lxPureSongmid"] = track.songmid
        }

        return [
            "id": resolvedId,
            "name": track.title,
            "singer": track.artist,
            "source": track.source.code,
            "interval": intervalValue,
            "meta": meta
        ]
    }

    // MARK: - Native GZIP (.lxmc) Compression & Decompression

    static func isGzipPayload(_ data: Data) -> Bool {
        guard data.count >= 2 else { return false }
        let i0 = data.startIndex
        let i1 = data.index(after: i0)
        return data[i0] == 0x1F && data[i1] == 0x8B
    }

    static func gzipCompress(_ data: Data, level: Int32 = Z_DEFAULT_COMPRESSION) -> Data {
        var stream = z_stream()
        let initStatus = deflateInit2_(
            &stream,
            level,
            Z_DEFLATED,
            15 + 16,
            8,
            Z_DEFAULT_STRATEGY,
            ZLIB_VERSION,
            Int32(MemoryLayout<z_stream>.size)
        )
        guard initStatus == Z_OK else { return Data() }
        defer {
            deflateEnd(&stream)
        }

        let chunkSize = 32 * 1024
        var output = Data()
        var chunk = [UInt8](repeating: 0, count: chunkSize)

        data.withUnsafeBytes { rawBuffer in
            if let basePtr = rawBuffer.bindMemory(to: Bytef.self).baseAddress {
                stream.next_in = UnsafeMutablePointer<Bytef>(mutating: basePtr)
            }
            stream.avail_in = uInt(data.count)

            var status: Int32 = Z_OK
            repeat {
                status = chunk.withUnsafeMutableBufferPointer { outBuf in
                    stream.next_out = outBuf.baseAddress
                    stream.avail_out = uInt(chunkSize)
                    let ret = deflate(&stream, Z_FINISH)
                    let produced = chunkSize - Int(stream.avail_out)
                    if produced > 0, let ptr = outBuf.baseAddress {
                        output.append(ptr, count: produced)
                    }
                    return ret
                }
            } while status == Z_OK
        }
        return output
    }

    static func gunzipDecompress(
        _ data: Data,
        maxOutputBytes: Int = maxImportDecompressedBytes
    ) -> Result<Data, PlaylistBackupError> {
        guard !data.isEmpty else {
            return .failure(.message("无法解压 .lxmc 备份文件，文件可能已损坏"))
        }

        var stream = z_stream()
        let initStatus = inflateInit2_(
            &stream,
            15 + 32,
            ZLIB_VERSION,
            Int32(MemoryLayout<z_stream>.size)
        )
        guard initStatus == Z_OK else {
            return .failure(.message("无法解压 .lxmc 备份文件，文件可能已损坏"))
        }
        defer {
            inflateEnd(&stream)
        }

        let chunkSize = 32 * 1024
        var output = Data()
        output.reserveCapacity(min(max(data.count * 2, 4096), 1024 * 1024))
        var chunk = [UInt8](repeating: 0, count: chunkSize)

        return data.withUnsafeBytes { rawBuffer -> Result<Data, PlaylistBackupError> in
            guard let basePtr = rawBuffer.bindMemory(to: Bytef.self).baseAddress else {
                return .failure(.message("无法解压 .lxmc 备份文件，文件可能已损坏"))
            }
            stream.next_in = UnsafeMutablePointer<Bytef>(mutating: basePtr)
            stream.avail_in = uInt(data.count)

            while true {
                var produced = 0
                var exceededCap = false
                let ret: Int32 = chunk.withUnsafeMutableBufferPointer { outBuf in
                    stream.next_out = outBuf.baseAddress
                    stream.avail_out = uInt(chunkSize)
                    let status = inflate(&stream, Z_NO_FLUSH)
                    produced = chunkSize - Int(stream.avail_out)
                    if produced > 0 {
                        if output.count + produced > maxOutputBytes {
                            exceededCap = true
                        } else if let ptr = outBuf.baseAddress {
                            output.append(ptr, count: produced)
                        }
                    }
                    return status
                }

                if exceededCap {
                    return .failure(.message("备份文件解压后体积超出安全上限（16 MB）"))
                }
                if ret == Z_STREAM_END {
                    return .success(output)
                }
                if ret != Z_OK {
                    return .failure(.message("无法解压 .lxmc 备份文件，文件可能已损坏"))
                }
                if produced == 0 && stream.avail_in == 0 {
                    return .failure(.message("无法解压 .lxmc 备份文件，文件可能已损坏"))
                }
            }
        }
    }

    // MARK: - Universal Import Parser

    static func parseBackupPayload(_ rawData: Data) -> Result<ParsedPlaylistBackup, Error> {
        guard !rawData.isEmpty else {
            return .failure(PlaylistBackupError.message("备份文件内容为空"))
        }

        let isGzip = isGzipPayload(rawData)
        if isGzip {
            guard rawData.count <= maxImportCompressedBytes else {
                return .failure(PlaylistBackupError.message("压缩备份文件过大（上限 8 MB）"))
            }
        } else {
            guard rawData.count <= maxImportPlainJsonBytes else {
                return .failure(PlaylistBackupError.message("JSON 备份文件过大（上限 16 MB）"))
            }
        }

        let payloadData: Data
        if isGzip {
            switch gunzipDecompress(rawData, maxOutputBytes: maxImportDecompressedBytes) {
            case .success(let decompressed):
                payloadData = decompressed
            case .failure(let err):
                return .failure(err)
            }
        } else {
            if rawData.contains(0) {
                return .failure(PlaylistBackupError.message("不是有效的歌单 JSON 或洛雪 .lxmc 备份文件"))
            }
            payloadData = rawData
        }

        guard !payloadData.isEmpty else {
            return .failure(PlaylistBackupError.message("备份文件内容为空"))
        }
        if payloadData.contains(0) {
            return .failure(PlaylistBackupError.message("不是有效的歌单 JSON 或洛雪 .lxmc 备份文件"))
        }
        guard var decodedText = String(data: payloadData, encoding: .utf8) else {
            return .failure(PlaylistBackupError.message("不是有效的歌单 JSON 或洛雪 .lxmc 备份文件"))
        }

        if decodedText.unicodeScalars.first == "\u{FEFF}" {
            decodedText = String(decodedText.unicodeScalars.dropFirst())
        }
        let trimmedText = decodedText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedText.isEmpty else {
            return .failure(PlaylistBackupError.message("备份文件内容为空"))
        }

        let firstJsonObj: Any
        do {
            firstJsonObj = try JSONSerialization.jsonObject(
                with: Data(trimmedText.utf8),
                options: [.fragmentsAllowed]
            )
        } catch {
            return .failure(PlaylistBackupError.message("不是有效的歌单 JSON 或洛雪 .lxmc 备份文件"))
        }

        let resolvedJsonObj: Any
        if let innerString = firstJsonObj as? String {
            var cleanedInner = innerString
            if cleanedInner.unicodeScalars.first == "\u{FEFF}" {
                cleanedInner = String(cleanedInner.unicodeScalars.dropFirst())
            }
            let trimmedInner = cleanedInner.trimmingCharacters(in: .whitespacesAndNewlines)
            guard trimmedInner.hasPrefix("{"),
                  let secondObj = try? JSONSerialization.jsonObject(with: Data(trimmedInner.utf8), options: []) else {
                return .failure(PlaylistBackupError.message("不是有效的歌单 JSON 或洛雪 .lxmc 备份文件"))
            }
            resolvedJsonObj = secondObj
        } else {
            resolvedJsonObj = firstJsonObj
        }

        guard let rootDict = resolvedJsonObj as? [String: Any] else {
            return .failure(PlaylistBackupError.message("不是有效的歌单 JSON 或洛雪 .lxmc 备份文件"))
        }

        let envelopeType = stringOrNumber(rootDict["type"]) ?? ""
        if envelopeType == "lx-sources" || (envelopeType.isEmpty && rootDict["scripts"] is [Any]) {
            return .failure(PlaylistBackupError.message("这是音源脚本包，请前往「自定义音源管理」导入"))
        }
        if envelopeType == "setting" || envelopeType == "setting_v2" {
            return .failure(PlaylistBackupError.message("这是洛雪设置备份文件，不包含歌单数据"))
        }

        let extracted: (rawLists: [Any], isV2: Bool, isSingleList: Bool)
        switch envelopeType {
        case "playListPart_v2":
            guard let dataDict = rootDict["data"] as? [String: Any] else {
                return .failure(PlaylistBackupError.message("不支持的歌单备份格式"))
            }
            extracted = (extractListObjects(from: dataDict, fallbackId: nil), true, true)

        case "playListPart", "defautlList", "defaultList":
            guard let dataDict = rootDict["data"] as? [String: Any] else {
                return .failure(PlaylistBackupError.message("不支持的歌单备份格式"))
            }
            let fallbackId = (envelopeType == "defautlList" || envelopeType == "defaultList") ? "default" : nil
            extracted = (extractListObjects(from: dataDict, fallbackId: fallbackId), false, true)

        case "playList_v2":
            guard let dataArr = rootDict["data"] as? [Any] else {
                return .failure(PlaylistBackupError.message("不支持的歌单备份格式"))
            }
            extracted = (dataArr, true, false)

        case "playList":
            if let dataArr = rootDict["data"] as? [Any] {
                extracted = (dataArr, false, false)
            } else if let dataDict = rootDict["data"] as? [String: Any] {
                extracted = (extractListObjects(from: dataDict, fallbackId: nil), false, false)
            } else {
                return .failure(PlaylistBackupError.message("不支持的歌单备份格式"))
            }

        case "allData_v2":
            if let arr = rootDict["playList"] as? [Any] {
                extracted = (arr, true, false)
            } else if let dataDict = rootDict["data"] as? [String: Any],
                      let arr = dataDict["playList"] as? [Any] {
                extracted = (arr, true, false)
            } else {
                return .failure(PlaylistBackupError.message("不支持的歌单备份格式"))
            }

        case "allData":
            let containerObj: [String: Any]
            if rootDict["playList"] == nil,
               rootDict["defaultList"] == nil,
               rootDict["defautlList"] == nil,
               let innerData = rootDict["data"] as? [String: Any] {
                containerObj = innerData
            } else {
                containerObj = rootDict
            }

            if let arr = containerObj["playList"] as? [Any] {
                extracted = (arr, false, false)
            } else if let playListDict = containerObj["playList"] as? [String: Any] {
                extracted = (extractListObjects(from: playListDict, fallbackId: nil), false, false)
            } else if let defDict = (containerObj["defaultList"] as? [String: Any]) ?? (containerObj["defautlList"] as? [String: Any]) {
                var collected = extractListObjects(from: defDict, fallbackId: "default")
                if let extraUsers = containerObj["userList"] as? [Any] {
                    collected.append(contentsOf: extraUsers)
                }
                extracted = (collected, false, false)
            } else {
                return .failure(PlaylistBackupError.message("不支持的歌单备份格式"))
            }

        default:
            return .failure(PlaylistBackupError.message("不支持的歌单备份格式"))
        }

        var favoritesTracks: [Track] = []
        var seenFavoriteIds = Set<String>()
        var importedPlaylists: [ImportedUserPlaylist] = []
        var skippedTrackCount = 0

        for rawListElement in extracted.rawLists {
            guard let listDict = rawListElement as? [String: Any] else { continue }
            let rawListId = stringOrNumber(listDict["id"]) ?? ""
            let rawName = stringOrNumber(listDict["name"]) ?? ""
            let rawTrackArray = listDict["list"] as? [Any]
            if rawListId.isEmpty && rawName.isEmpty && rawTrackArray == nil {
                continue
            }
            let rawTrackItems = rawTrackArray ?? []

            var dedupedTracks: [Track] = []
            dedupedTracks.reserveCapacity(rawTrackItems.count)
            var seenIdsInList = Set<String>()

            for rawItem in rawTrackItems {
                guard let trackDict = rawItem as? [String: Any] else {
                    skippedTrackCount += 1
                    continue
                }
                if let track = reconstructTrack(from: trackDict, isV2: extracted.isV2) {
                    if seenIdsInList.insert(track.id).inserted {
                        dedupedTracks.append(track)
                    }
                } else {
                    skippedTrackCount += 1
                }
            }

            if rawListId == "love" {
                for track in dedupedTracks where seenFavoriteIds.insert(track.id).inserted {
                    favoritesTracks.append(track)
                }
                continue
            }

            if rawListId == "default" {
                if !extracted.isSingleList && dedupedTracks.isEmpty {
                    continue
                }
                let resolvedName: String
                if rawName.isEmpty ||
                    rawName.caseInsensitiveCompare("default") == .orderedSame ||
                    rawName == "list__name_default" {
                    resolvedName = "试听列表"
                } else {
                    resolvedName = LibraryStore.normalizePlaylistName(translateLxInternalListName(rawName))
                }
                importedPlaylists.append(
                    ImportedUserPlaylist(
                        name: resolvedName,
                        description: extractPlaylistDescription(from: listDict),
                        coverUrl: extractPlaylistCoverUrl(from: listDict),
                        sourceUrl: extractPlaylistSourceUrl(from: listDict),
                        tracks: dedupedTracks
                    )
                )
                continue
            }

            if rawListId == "temp" {
                if dedupedTracks.isEmpty {
                    continue
                }
                let resolvedName: String
                if rawName.isEmpty ||
                    rawName.caseInsensitiveCompare("temp") == .orderedSame ||
                    rawName == "list__name_temp" {
                    resolvedName = "临时列表"
                } else {
                    resolvedName = LibraryStore.normalizePlaylistName(translateLxInternalListName(rawName))
                }
                importedPlaylists.append(
                    ImportedUserPlaylist(
                        name: resolvedName,
                        description: extractPlaylistDescription(from: listDict),
                        coverUrl: extractPlaylistCoverUrl(from: listDict),
                        sourceUrl: extractPlaylistSourceUrl(from: listDict),
                        tracks: dedupedTracks
                    )
                )
                continue
            }

            let normalizedName = LibraryStore.normalizePlaylistName(translateLxInternalListName(rawName))
            importedPlaylists.append(
                ImportedUserPlaylist(
                    name: normalizedName,
                    description: extractPlaylistDescription(from: listDict),
                    coverUrl: extractPlaylistCoverUrl(from: listDict),
                    sourceUrl: extractPlaylistSourceUrl(from: listDict),
                    tracks: dedupedTracks
                )
            )
        }

        return .success(
            ParsedPlaylistBackup(
                favoritesTracks: favoritesTracks,
                userPlaylists: importedPlaylists,
                isSingleList: extracted.isSingleList,
                sourceFormat: envelopeType,
                skippedTrackCount: skippedTrackCount
            )
        )
    }

    // MARK: - Internal Helpers

    private static func translateLxInternalListName(_ rawName: String) -> String {
        switch rawName {
        case "list__name_love":
            return "我喜欢的"
        case "list__name_default":
            return "试听列表"
        case "list__name_temp":
            return "临时列表"
        default:
            return rawName
        }
    }

    private static func serializeJsonObject(_ obj: [String: Any]) -> Result<String, Error> {
        do {
            let data = try JSONSerialization.data(
                withJSONObject: obj,
                options: [.sortedKeys, .withoutEscapingSlashes]
            )
            return .success(String(decoding: data, as: UTF8.self))
        } catch {
            return .failure(PlaylistBackupError.message("生成歌单导出数据失败：\(error.localizedDescription)"))
        }
    }

    private static func collapseWhitespace(_ input: String) -> String {
        let nsText = input as NSString
        let range = NSRange(location: 0, length: nsText.length)
        return whitespaceCollapseRegex.stringByReplacingMatches(
            in: input,
            options: [],
            range: range,
            withTemplate: " "
        )
    }

    private static func cleanSingleLineText(_ raw: String) -> String {
        let replaced = raw
            .replacingOccurrences(of: "\r", with: " ")
            .replacingOccurrences(of: "\n", with: " ")
            .replacingOccurrences(of: "\t", with: " ")
        return collapseWhitespace(replaced).trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static func parsePlatformSourceKey(_ raw: String) -> (String, String)? {
        let nsText = raw as NSString
        let range = NSRange(location: 0, length: nsText.length)
        guard let match = platformSourceKeyRegex.firstMatch(in: raw, options: [], range: range),
              match.numberOfRanges >= 3 else {
            return nil
        }
        let platform = nsText.substring(with: match.range(at: 1)).lowercased()
        let listId = nsText.substring(with: match.range(at: 2))
        guard !platform.isEmpty, !listId.isEmpty else { return nil }
        return (platform, listId)
    }

    private static func extractLocalExtension(from path: String) -> String {
        let lastSlash = path.lastIndex(where: { $0 == "/" || $0 == "\\" })
        let fileName = lastSlash.map { String(path[path.index(after: $0)...]) } ?? path
        guard let dotIdx = fileName.lastIndex(of: "."), dotIdx > fileName.startIndex else {
            return ""
        }
        let ext = String(fileName[fileName.index(after: dotIdx)...]).lowercased()
        guard (1...8).contains(ext.count),
              ext.allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber) }) else {
            return ""
        }
        return ext
    }

    private static func stringOrNumber(_ value: Any?) -> String? {
        guard let value, !(value is NSNull) else { return nil }
        if let str = value as? String {
            let trimmed = str.trimmingCharacters(in: .whitespacesAndNewlines)
            return trimmed.isEmpty ? nil : trimmed
        }
        if let num = value as? NSNumber {
            if CFGetTypeID(num) == CFBooleanGetTypeID() {
                return nil
            }
            let trimmed = num.stringValue.trimmingCharacters(in: .whitespacesAndNewlines)
            return trimmed.isEmpty ? nil : trimmed
        }
        return nil
    }

    private static func extractListObjects(
        from dict: [String: Any],
        fallbackId: String?
    ) -> [Any] {
        if dict["list"] != nil || dict["id"] != nil || dict["name"] != nil {
            if let fallbackId, stringOrNumber(dict["id"]) == nil {
                var patched = dict
                patched["id"] = fallbackId
                return [patched]
            }
            return [dict]
        }

        var out: [Any] = []
        let canonicalKeys = ["default", "defaultList", "love", "loveList", "temp", "tempList"]
        var consumedKeys = Set<String>()

        for key in canonicalKeys {
            guard let val = dict[key] else { continue }
            consumedKeys.insert(key)
            let canonicalId: String
            if key.hasPrefix("default") {
                canonicalId = "default"
            } else if key.hasPrefix("love") {
                canonicalId = "love"
            } else {
                canonicalId = "temp"
            }
            if var subDict = val as? [String: Any] {
                if stringOrNumber(subDict["id"]) == nil {
                    subDict["id"] = canonicalId
                }
                out.append(subDict)
            } else if let subArr = val as? [Any] {
                out.append(["id": canonicalId, "list": subArr])
            }
        }

        if let userArr = dict["userList"] as? [Any] {
            consumedKeys.insert("userList")
            out.append(contentsOf: userArr)
        }

        for key in dict.keys.sorted() where !consumedKeys.contains(key) {
            guard var childDict = dict[key] as? [String: Any] else { continue }
            if childDict["list"] != nil || childDict["id"] != nil || childDict["name"] != nil {
                if stringOrNumber(childDict["id"]) == nil {
                    childDict["id"] = key
                }
                out.append(childDict)
            }
        }
        return out
    }

    private static func extractPlaylistSourceUrl(from listDict: [String: Any]) -> String? {
        if let lxPureUrl = stringOrNumber(listDict["lxPureSourceUrl"]), lxPureUrl.count <= 1024 {
            return lxPureUrl
        }
        if let rawSource = stringOrNumber(listDict["source"])?.lowercased(),
           let sourceListId = stringOrNumber(listDict["sourceListId"]),
           sourceListId.count <= 1024 {
            let lowerId = sourceListId.lowercased()
            if lowerId.hasPrefix("http://") || lowerId.hasPrefix("https://") || lowerId.hasPrefix("\(rawSource):") {
                return sourceListId
            }
            return "\(rawSource):\(sourceListId)"
        }
        if let fallbackUrl = stringOrNumber(listDict["sourceUrl"]), fallbackUrl.count <= 1024 {
            return fallbackUrl
        }
        return nil
    }

    private static func extractPlaylistDescription(from listDict: [String: Any]) -> String {
        let raw = stringOrNumber(listDict["lxPureDescription"])
            ?? stringOrNumber(listDict["desc"])
            ?? stringOrNumber(listDict["description"])
            ?? ""
        return raw.count > 1000 ? String(raw.prefix(1000)) : raw
    }

    private static func extractPlaylistCoverUrl(from listDict: [String: Any]) -> String? {
        let raw = stringOrNumber(listDict["lxPureCoverUrl"])
            ?? stringOrNumber(listDict["coverUrl"])
            ?? stringOrNumber(listDict["picUrl"])
            ?? stringOrNumber(listDict["img"])
        return sanitizeHttpCoverUrl(raw)
    }

    private static func sanitizeHttpCoverUrl(_ raw: String?) -> String? {
        guard let raw, !raw.isEmpty, raw.count <= 2048 else { return nil }
        for scalar in raw.unicodeScalars {
            if scalar.value < 0x20 || CharacterSet.whitespacesAndNewlines.contains(scalar) {
                return nil
            }
        }
        let lower = raw.lowercased()
        guard lower.hasPrefix("http://") || lower.hasPrefix("https://") else {
            return nil
        }
        return raw
    }

    private static func reconstructTrack(from rawObj: [String: Any], isV2: Bool) -> Track? {
        let _ = isV2
        let obj: [String: Any]
        if rawObj["name"] == nil,
           rawObj["title"] == nil,
           let nested = rawObj["musicInfo"] as? [String: Any] {
            obj = nested
        } else {
            obj = rawObj
        }

        guard let title = stringOrNumber(obj["name"]) ?? stringOrNumber(obj["title"]),
              !title.isEmpty else {
            return nil
        }
        let artist = stringOrNumber(obj["singer"]) ?? stringOrNumber(obj["artist"]) ?? "未知歌手"
        guard let rawSource = stringOrNumber(obj["source"])?.lowercased(),
              let source = MusicSource(rawValue: rawSource) else {
            return nil
        }
        let meta = obj["meta"] as? [String: Any]
        let rawTopId = stringOrNumber(obj["id"])
        let hash = stringOrNumber(meta?["hash"]) ?? stringOrNumber(obj["hash"])

        let prefix = "\(source.code)_"
        let fallbackMidFromId: String? = rawTopId.flatMap { topId in
            let withoutPrefix: String
            if topId.lowercased().hasPrefix(prefix) {
                withoutPrefix = String(topId.dropFirst(prefix.count))
            } else {
                withoutPrefix = topId
            }
            let stripped: String
            if source == .kg,
               let hash,
               !hash.isEmpty,
               withoutPrefix.lowercased().hasSuffix("_\(hash.lowercased())") {
                stripped = String(withoutPrefix.dropLast(hash.count + 1))
            } else {
                stripped = withoutPrefix
            }
            let clean = stripped.trimmingCharacters(in: .whitespacesAndNewlines)
            return clean.isEmpty ? nil : clean
        }

        let candidateSongmid = stringOrNumber(meta?["lxPureSongmid"])
            ?? stringOrNumber(meta?["songId"])
            ?? stringOrNumber(obj["songmid"])
            ?? stringOrNumber(meta?["copyrightId"])
            ?? stringOrNumber(obj["copyrightId"])
            ?? fallbackMidFromId
            ?? ""

        let resolvedId: String
        let songmid: String
        if source == .kg {
            if let rawTopId, !rawTopId.isEmpty {
                if rawTopId.lowercased().hasPrefix("kg_") {
                    resolvedId = "kg_\(rawTopId.dropFirst(3))"
                } else {
                    resolvedId = "kg_\(rawTopId)"
                }
                songmid = candidateSongmid
            } else if !candidateSongmid.isEmpty, let hash, !hash.isEmpty {
                resolvedId = "kg_\(candidateSongmid)_\(hash)"
                songmid = candidateSongmid
            } else if !candidateSongmid.isEmpty {
                resolvedId = "kg_\(candidateSongmid)"
                songmid = candidateSongmid
            } else if let hash, !hash.isEmpty {
                resolvedId = "kg_\(hash)"
                songmid = hash
            } else {
                return nil
            }
        } else if let rawTopId, !rawTopId.isEmpty {
            resolvedId = rawTopId
            songmid = candidateSongmid
        } else if !candidateSongmid.isEmpty {
            resolvedId = "\(source.code)_\(candidateSongmid)"
            songmid = candidateSongmid
        } else {
            return nil
        }

        let album = stringOrNumber(meta?["albumName"])
            ?? stringOrNumber(obj["albumName"])
            ?? stringOrNumber(obj["album"])
            ?? ""

        let rawCover = stringOrNumber(meta?["picUrl"])
            ?? stringOrNumber(obj["img"])
            ?? stringOrNumber(obj["coverUrl"])
            ?? stringOrNumber(obj["picUrl"])
        let coverUrl = sanitizeHttpCoverUrl(rawCover)

        let albumId = stringOrNumber(meta?["albumId"]) ?? stringOrNumber(obj["albumId"])
        let albumMid = stringOrNumber(meta?["albumMid"]) ?? stringOrNumber(obj["albumMid"])
        let strMediaMid = stringOrNumber(meta?["strMediaMid"]) ?? stringOrNumber(obj["strMediaMid"])
        let trackSongId = stringOrNumber(meta?["lxPureSongId"])
            ?? stringOrNumber(meta?["id"])
            ?? stringOrNumber(obj["songId"])

        let explicitDuration = JsonSafe.asInt64(meta?["lxPureDurationMs"]) ?? JsonSafe.asInt64(obj["durationMs"])
        let durationMs: Int64
        if let explicitDuration, explicitDuration > 0 {
            durationMs = min(explicitDuration, 86_400_000 * 30)
        } else {
            let rawInterval = stringOrNumber(obj["interval"]) ?? stringOrNumber(meta?["interval"])
            durationMs = parseIntervalToMs(rawInterval)
        }

        let qualities = parseQualities(meta: meta, topObj: obj)

        let artistNames: [String]
        if let rawNames = (meta?["lxPureArtistNames"] as? [Any]) ?? (obj["artistNames"] as? [Any]) {
            artistNames = rawNames.compactMap { elem -> String? in
                guard let str = elem as? String else { return nil }
                let trimmed = str.trimmingCharacters(in: .whitespacesAndNewlines)
                return trimmed.isEmpty ? nil : trimmed
            }
        } else {
            artistNames = []
        }

        let sanitizedLocalUri: String?
        if source == .local {
            let rawFilePath = stringOrNumber(meta?["filePath"])
                ?? stringOrNumber(obj["filePath"])
                ?? stringOrNumber(obj["localUri"])
                ?? stringOrNumber(meta?["songId"])
            sanitizedLocalUri = sanitizeLocalAudioFileName(rawFilePath)
        } else {
            sanitizedLocalUri = nil
        }

        return Track(
            id: resolvedId,
            title: title,
            artist: artist,
            album: album,
            source: source,
            songmid: songmid,
            durationMs: durationMs,
            coverUrl: coverUrl,
            albumId: albumId,
            albumMid: albumMid,
            hash: hash,
            strMediaMid: strMediaMid,
            songId: trackSongId,
            qualities: qualities,
            localUri: sanitizedLocalUri,
            cachedFilePath: nil,
            alternates: [],
            artistNames: artistNames
        )
    }

    private static func parseQualities(
        meta: [String: Any]?,
        topObj: [String: Any]
    ) -> [QualityInfo] {
        var result: [QualityInfo] = []
        var seenTypes = Set<String>()

        if let rawArray = (meta?["qualitys"] as? [Any]) ?? (topObj["types"] as? [Any]) {
            for item in rawArray {
                guard let qObj = item as? [String: Any],
                      let rawType = stringOrNumber(qObj["type"])?.lowercased(),
                      !rawType.isEmpty else {
                    continue
                }
                let mappedType = (rawType == "flac32bit") ? "flac24bit" : rawType
                guard seenTypes.insert(mappedType).inserted else { continue }
                let size = stringOrNumber(qObj["size"]) ?? ""
                let qHash = stringOrNumber(qObj["hash"])
                result.append(QualityInfo(type: mappedType, size: size, hash: qHash))
            }
        }

        if result.isEmpty,
           let rawMap = (meta?["_qualitys"] as? [String: Any]) ?? (topObj["_types"] as? [String: Any]) {
            let preferredOrder = ["128k", "320k", "flac", "flac24bit", "flac32bit"]
            for key in preferredOrder {
                guard let qObj = rawMap[key] as? [String: Any] else { continue }
                let mappedType = (key == "flac32bit") ? "flac24bit" : key
                guard seenTypes.insert(mappedType).inserted else { continue }
                let size = stringOrNumber(qObj["size"]) ?? ""
                let qHash = stringOrNumber(qObj["hash"])
                result.append(QualityInfo(type: mappedType, size: size, hash: qHash))
            }
        }

        return result
    }

    static func parseIntervalToMs(_ raw: String?) -> Int64 {
        guard let raw else { return 0 }
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return 0 }
        let parts = trimmed.split(separator: ":", omittingEmptySubsequences: false)
        guard parts.count == 2 || parts.count == 3 else { return 0 }

        var numbers: [Int64] = []
        numbers.reserveCapacity(parts.count)
        for part in parts {
            let token = part.trimmingCharacters(in: .whitespaces)
            guard !token.isEmpty,
                  token.count <= 6,
                  token.allSatisfy({ $0.isASCII && $0.isNumber }),
                  let val = Int64(token),
                  val >= 0 else {
                return 0
            }
            numbers.append(val)
        }

        let totalSeconds: Int64
        if numbers.count == 2 {
            totalSeconds = numbers[0] * 60 + numbers[1]
        } else {
            totalSeconds = numbers[0] * 3600 + numbers[1] * 60 + numbers[2]
        }
        return min(max(totalSeconds, 0) * 1000, 86_400_000 * 30)
    }

    static func sanitizeLocalAudioFileName(_ rawPath: String?) -> String? {
        guard let rawPath else { return nil }
        let trimmedRaw = rawPath.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedRaw.isEmpty else { return nil }
        for scalar in trimmedRaw.unicodeScalars where scalar.value < 0x20 {
            return nil
        }
        if trimmedRaw.contains("..") {
            return nil
        }

        let lastSlash = trimmedRaw.lastIndex(where: { $0 == "/" || $0 == "\\" })
        let candidateRaw = lastSlash.map { String(trimmedRaw[trimmedRaw.index(after: $0)...]) } ?? trimmedRaw
        let candidate = candidateRaw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !candidate.isEmpty,
              candidate.count <= 255,
              !candidate.contains("/"),
              !candidate.contains("\\"),
              !candidate.contains(".."),
              !candidate.contains(":") else {
            return nil
        }

        guard let dotIdx = candidate.lastIndex(of: "."), dotIdx > candidate.startIndex else {
            return nil
        }
        let ext = String(candidate[candidate.index(after: dotIdx)...]).lowercased()
        guard supportedLocalAudioExtensions.contains(ext) else {
            return nil
        }
        return candidate
    }
}
