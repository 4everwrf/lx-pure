import Foundation

enum PlaybackErrorKind: Equatable, Sendable {
    case transientNetwork
    case expiredOrDeniedUrl
    case streamOrSourceBroken
}

struct PlaybackRecoveryPlan: Equatable, Sendable {
    let kind: PlaybackErrorKind
    let excludeCurrentSource: Bool
    let excludeResolvedTrack: Bool
    let evictStreamCache: Bool
    let preferSameSourceFirst: Bool
    let preservePosition: Bool
    let backoffMs: Int64
}

struct PendingNetworkRecovery: Equatable, Sendable {
    let trackId: String
    let queueIndex: Int
    let resumePositionMs: Int64
    let armedAtMs: Int64
}

enum ProbeAudioContainer: Equatable, Sendable {
    case flac
    case mp3
    case mp4
    case unknown
}

enum StreamTrackMatchVerdict: Equatable, Sendable {
    case matchOrUnknown
    case wrongArtistOrVariant
    case severeDurationMismatch
}

struct AudioHeaderInspection: Equatable, Sendable {
    let container: ProbeAudioContainer
    let durationMs: Int64?
    let bitrateKbps: Int?
    let sampleRateHz: Int?
    let audioDataOffsetBytes: Int64
    let embeddedTitle: String?
    let embeddedArtist: String?

    init(
        container: ProbeAudioContainer = .unknown,
        durationMs: Int64? = nil,
        bitrateKbps: Int? = nil,
        sampleRateHz: Int? = nil,
        audioDataOffsetBytes: Int64 = 0,
        embeddedTitle: String? = nil,
        embeddedArtist: String? = nil
    ) {
        self.container = container
        self.durationMs = durationMs
        self.bitrateKbps = bitrateKbps
        self.sampleRateHz = sampleRateHz
        self.audioDataOffsetBytes = audioDataOffsetBytes
        self.embeddedTitle = embeddedTitle
        self.embeddedArtist = embeddedArtist
    }
}

enum PlaybackRecoveryPolicy {
    static let maxRuntimeRetries = 4
    static let maxAutoSkipTracksCap = 10
    static let networkAutoResumeWindowMs: Int64 = 120_000
    static let minExpectedDurationForPreviewCheckMs: Int64 = 90_000
    static let maxPreviewActualDurationMs: Int64 = 75_000
    static let previewDurationRatioThreshold: Double = 0.55
    static let minStreamBytesPerSecondFloor: Int64 = 5_500
    static let minExpectedDurationForNoticeStubCheckMs: Int64 = 15_000
    static let maxNoticeStubActualDurationMs: Int64 = 15_000
    static let noticeStubDurationRatioThreshold: Double = 0.40
    static let minNoticeStubDurationGapMs: Int64 = 12_000
    static let maxNoticeStubAudioBytes: Int64 = 192_000
    static let minNoticeStubBytesPerSecondFloor: Int64 = 3_500
    static let streamProbeRangeBytes: Int = 16_384
    static let minDurationForTruncatedEofCheckMs: Int64 = 60_000
    static let minRemainingForTruncatedEofMs: Int64 = 20_000
    static let truncatedEofCompletionRatioThreshold: Double = 0.85

    static func maxAutoSkipCount(queueSize: Int) -> Int {
        min(max(queueSize, 0), maxAutoSkipTracksCap)
    }

    static func shouldAutoSkipOnFailure(
        isLocalTrack: Bool,
        allowAutoSkip: Bool,
        isSourceLocked: Bool,
        unsupportedWithoutFallback: Bool,
        isNetworkConnected: Bool,
        isTransientNetworkFailure: Bool = false
    ) -> Bool {
        if isLocalTrack { return false }
        if !allowAutoSkip { return false }
        if isSourceLocked { return false }
        if unsupportedWithoutFallback { return false }
        if !isNetworkConnected { return false }
        if isTransientNetworkFailure { return false }
        return true
    }

    private static let transientUrlErrorCodes: Set<Int> = [
        NSURLErrorTimedOut,
        NSURLErrorCannotFindHost,
        NSURLErrorCannotConnectToHost,
        NSURLErrorNetworkConnectionLost,
        NSURLErrorDNSLookupFailed,
        NSURLErrorNotConnectedToInternet,
        NSURLErrorInternationalRoamingOff,
        NSURLErrorDataNotAllowed
    ]

    static func classify(error: Error?, httpStatusCode: Int? = nil) -> PlaybackErrorKind {
        if let code = httpStatusCode {
            return classifyError(httpStatusCode: code)
        }

        // Walk NSUnderlyingErrorKey / NSMultipleUnderlyingErrorsKey chains because AVFoundation
        // frequently wraps NSURLErrorDomain inside AVFoundationErrorDomain.
        if let rootErr = error as NSError? {
            var queue: [NSError] = [rootErr]
            var visited = 0
            while !queue.isEmpty && visited < 8 {
                let current = queue.removeFirst()
                visited += 1
                let kind = classifyError(
                    errorDomain: current.domain,
                    errorCode: current.code,
                    httpStatusCode: nil,
                    message: current.localizedDescription
                )
                if kind != .streamOrSourceBroken {
                    return kind
                }
                if let underlying = current.userInfo[NSUnderlyingErrorKey] as? NSError {
                    queue.append(underlying)
                }
                if #available(iOS 14.5, *),
                   let multiples = current.userInfo[NSMultipleUnderlyingErrorsKey] as? [NSError] {
                    queue.append(contentsOf: multiples)
                }
            }
        }

        let nsErr = error as NSError?
        return classifyError(
            errorDomain: nsErr?.domain,
            errorCode: nsErr?.code,
            httpStatusCode: httpStatusCode,
            message: error?.localizedDescription
        )
    }

    static func classifyError(
        errorDomain: String? = nil,
        errorCode: Int? = nil,
        httpStatusCode: Int? = nil,
        message: String? = nil
    ) -> PlaybackErrorKind {
        if let code = httpStatusCode {
            switch code {
            case 401, 403, 410: return .expiredOrDeniedUrl
            case 408, 429: return .transientNetwork
            default: return .streamOrSourceBroken
            }
        }

        if errorDomain == NSURLErrorDomain, let code = errorCode {
            if transientUrlErrorCodes.contains(code) {
                return .transientNetwork
            }
            if code == NSURLErrorNoPermissionsToReadFile || code == NSURLErrorUserAuthenticationRequired {
                return .expiredOrDeniedUrl
            }
        }

        let msg = (message ?? "").lowercased()
        if msg.contains("403") || msg.contains("401") || msg.contains("forbidden") || msg.contains("expired") {
            return .expiredOrDeniedUrl
        }
        if msg.contains("timed out") ||
            msg.contains("offline") ||
            msg.contains("network connection") ||
            msg.contains("not connected") ||
            msg.contains("find host") ||
            msg.contains("connection reset") {
            return .transientNetwork
        }

        return .streamOrSourceBroken
    }

    static func decideRecovery(
        kind: PlaybackErrorKind,
        retryAttemptIndex: Int,
        primaryTrackId: String,
        resolvedTrackId: String?,
        wasReady: Bool = true
    ) -> PlaybackRecoveryPlan {
        let isCrossPlatformAlternate = !(resolvedTrackId ?? "").isEmpty && resolvedTrackId != primaryTrackId
        switch kind {
        case .transientNetwork:
            let keepSameSource = wasReady ? (retryAttemptIndex <= 1) : (retryAttemptIndex == 0)
            if keepSameSource {
                return PlaybackRecoveryPlan(
                    kind: kind,
                    excludeCurrentSource: false,
                    excludeResolvedTrack: false,
                    evictStreamCache: false,
                    preferSameSourceFirst: true,
                    preservePosition: true,
                    backoffMs: retryAttemptIndex == 0 ? (wasReady ? 1_200 : 800) : 2_500
                )
            } else {
                return PlaybackRecoveryPlan(
                    kind: kind,
                    excludeCurrentSource: true,
                    excludeResolvedTrack: isCrossPlatformAlternate,
                    evictStreamCache: false,
                    preferSameSourceFirst: false,
                    preservePosition: true,
                    backoffMs: wasReady ? 1_500 : 1_000
                )
            }

        case .expiredOrDeniedUrl:
            if retryAttemptIndex == 0 && wasReady {
                return PlaybackRecoveryPlan(
                    kind: kind,
                    excludeCurrentSource: false,
                    excludeResolvedTrack: false,
                    evictStreamCache: false,
                    preferSameSourceFirst: true,
                    preservePosition: true,
                    backoffMs: 300
                )
            } else {
                return PlaybackRecoveryPlan(
                    kind: kind,
                    excludeCurrentSource: true,
                    excludeResolvedTrack: isCrossPlatformAlternate,
                    evictStreamCache: true,
                    preferSameSourceFirst: false,
                    preservePosition: true,
                    backoffMs: 200
                )
            }

        case .streamOrSourceBroken:
            return PlaybackRecoveryPlan(
                kind: kind,
                excludeCurrentSource: true,
                excludeResolvedTrack: isCrossPlatformAlternate,
                evictStreamCache: true,
                preferSameSourceFirst: false,
                preservePosition: true,
                backoffMs: 250
            )
        }
    }

    static func shouldArmNetworkAutoResume(
        isLocalTrack: Bool,
        hasReadySource: Bool,
        isNetworkConnected: Bool,
        isUserPausedOrSuppressed: Bool,
        preserveExclusions: Bool
    ) -> Bool {
        if isLocalTrack { return false }
        if !hasReadySource { return false }
        if isNetworkConnected { return false }
        if isUserPausedOrSuppressed { return false }
        if preserveExclusions { return false }
        return true
    }

    static func shouldTriggerNetworkAutoResume(
        pending: PendingNetworkRecovery?,
        isNetworkConnected: Bool,
        hasReadySource: Bool = true,
        currentTrackId: String?,
        isPlaying: Bool,
        isBuffering: Bool,
        isTransitioningOrRecovering: Bool,
        nowMs: Int64,
        windowMs: Int64 = networkAutoResumeWindowMs
    ) -> Bool {
        guard let pending else { return false }
        guard isNetworkConnected, hasReadySource else { return false }
        guard currentTrackId == pending.trackId else { return false }
        guard !isPlaying, !isBuffering, !isTransitioningOrRecovering else { return false }
        guard windowMs >= 0, nowMs >= pending.armedAtMs else { return false }
        return (nowMs - pending.armedAtMs) <= windowMs
    }

    /// Extracts total audio stream byte size from HTTP probe response headers:
    /// - `206 Partial Content`: parses the total integer after `/` in `Content-Range`
    ///   (e.g. `bytes 0-127/480640` -> `480640`; `bytes 0-127/*` or missing -> `nil`).
    ///   Never falls back to `Content-Length` on `206` (which is only the 128-byte range slice).
    /// - `200 OK`: parses positive trimmed `Content-Length`.
    static func parseTotalStreamBytes(
        statusCode: Int,
        contentRangeHeader: String?,
        contentLengthHeader: String?
    ) -> Int64? {
        if statusCode == 206 {
            guard let raw = contentRangeHeader,
                  let slashIdx = raw.lastIndex(of: "/") else {
                return nil
            }
            let totalPart = raw[raw.index(after: slashIdx)...].trimmingCharacters(in: .whitespacesAndNewlines)
            guard !totalPart.isEmpty, totalPart != "*",
                  let parsed = Int64(totalPart), parsed > 0 else {
                return nil
            }
            return parsed
        }
        if statusCode == 200 {
            guard let trimmed = contentLengthHeader?.trimmingCharacters(in: .whitespacesAndNewlines),
                  !trimmed.isEmpty,
                  let parsed = Int64(trimmed), parsed > 0 else {
                return nil
            }
            return parsed
        }
        return nil
    }

    /// Layer 1 probe filter: detects VIP trial previews (e.g. ~480 KB 30s MP3 for a 4.5 min track)
    /// when the stream's total byte size falls below the ~44 kbps (`5_500` bytes/sec) floor.
    static func isSuspectedPreviewByByteSize(
        expectedDurationMs: Int64,
        totalBytes: Int64?
    ) -> Bool {
        guard expectedDurationMs >= minExpectedDurationForPreviewCheckMs,
              let totalBytes,
              totalBytes > 0 else {
            return false
        }
        let expectedSec = expectedDurationMs / 1_000
        guard expectedSec <= Int64.max / minStreamBytesPerSecondFloor else {
            return false
        }
        let minExpectedBytes = expectedSec * minStreamBytesPerSecondFloor
        return totalBytes < minExpectedBytes
    }

    /// Layer 2 runtime safety net: detects decoded VIP preview clips or severely truncated streams
    /// when a remote track expected to be >= 90s decodes as <= 75s and < 55% of expected duration.
    static func isSuspectedPreviewOrTruncatedDuration(
        expectedDurationMs: Int64,
        actualDurationMs: Int64,
        isLocalOrOfflineTrack: Bool
    ) -> Bool {
        if isLocalOrOfflineTrack ||
            expectedDurationMs < minExpectedDurationForPreviewCheckMs ||
            actualDurationMs <= 0 ||
            actualDurationMs > maxPreviewActualDurationMs {
            return false
        }
        return actualDurationMs < Int64(Double(expectedDurationMs) * previewDurationRatioThreshold)
    }

    /// Detects ultra-short spoken voice notices / error audio stubs (e.g. a 2.6s "未登录" or
    /// copyright prompt) even on short tracks (15s–89s) below the 90s VIP preview floor.
    static func isSuspectedNoticeOrErrorAudioDuration(
        expectedDurationMs: Int64,
        actualDurationMs: Int64,
        isLocalOrOfflineTrack: Bool
    ) -> Bool {
        if isLocalOrOfflineTrack ||
            expectedDurationMs < minExpectedDurationForNoticeStubCheckMs ||
            actualDurationMs <= 0 ||
            actualDurationMs > maxNoticeStubActualDurationMs {
            return false
        }
        let gapMs = expectedDurationMs - actualDurationMs
        guard gapMs >= minNoticeStubDurationGapMs else {
            return false
        }
        return actualDurationMs < Int64(Double(expectedDurationMs) * noticeStubDurationRatioThreshold)
    }

    /// Combined runtime duration guard catching both >=90s VIP trial previews and <=15s voice
    /// notices / error audio stubs on tracks >=15s.
    static func isSuspectedPreviewOrNoticeDuration(
        expectedDurationMs: Int64,
        actualDurationMs: Int64,
        isLocalOrOfflineTrack: Bool
    ) -> Bool {
        isSuspectedPreviewOrTruncatedDuration(
            expectedDurationMs: expectedDurationMs,
            actualDurationMs: actualDurationMs,
            isLocalOrOfflineTrack: isLocalOrOfflineTrack
        ) || isSuspectedNoticeOrErrorAudioDuration(
            expectedDurationMs: expectedDurationMs,
            actualDurationMs: actualDurationMs,
            isLocalOrOfflineTrack: isLocalOrOfflineTrack
        )
    }

    private static let kuwoKnownNoticeAssetPaths: [String] = [
        "/resource/n1/31/97/939056485.mp3", // Kuwo login-expired voice prompt (~6.3s, 101 KB)
        "/resource/n1/69/32/588957081.mp3", // Kuwo mobile-app-only / VIP voice prompt (~11.3s, 181 KB)
        "/resource/n3/49/43/1325645003.mp3", // Kuwo unlogged voice prompt MP3 (~2.6s, 16 KB)
        "/resource/a1/61/83/2180771819.aac" // Kuwo unlogged voice prompt AAC (~2.6s, 15.7 KB)
    ]

    private static func extractKuwoQueryParam(_ lowerUrl: String, key: String) -> String? {
        guard let qIdx = lowerUrl.firstIndex(of: "?") else { return nil }
        let afterQ = lowerUrl.index(after: qIdx)
        guard afterQ < lowerUrl.endIndex else { return nil }
        let queryEnd = lowerUrl[afterQ...].firstIndex(of: "#") ?? lowerUrl.endIndex
        let query = lowerUrl[afterQ..<queryEnd]
        for prefix in ["\(key)$", "\(key)="] {
            var searchStart = query.startIndex
            while searchStart < query.endIndex,
                  let range = query[searchStart...].range(of: prefix) {
                let prevOk = range.lowerBound == query.startIndex ||
                    query[query.index(before: range.lowerBound)] == "&"
                if prevOk {
                    let valStart = range.upperBound
                    let valEnd = query[valStart...].firstIndex(of: "&") ?? query.endIndex
                    return String(query[valStart..<valEnd])
                }
                searchStart = range.upperBound
            }
        }
        return nil
    }

    /// Identifies known platform unlogged/expired/VIP voice-notice audio URLs:
    /// 1. Verified Kuwo CDN system voice-notice asset paths (query-independent, survives 302 proxies).
    /// 2. Kuwo `convert_url2` / `convert_url_with_sign` URLs with impossible sentinel bitrates (`1..16`)
    ///    and unauthenticated markers (`user$0` or empty `loginUid$`).
    static func isSuspectedNoticeOrErrorStreamUrl(_ url: String?) -> Bool {
        let lower = (url ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard !lower.isEmpty else { return false }
        let withoutQuery = lower.split(separator: "?", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? lower
        let pathAndHost = withoutQuery.split(separator: "#", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? withoutQuery
        guard pathAndHost.contains("kuwo.cn/") else { return false }
        if kuwoKnownNoticeAssetPaths.contains(where: { pathAndHost.hasSuffix($0) }) {
            return true
        }

        let typeParam = extractKuwoQueryParam(lower, key: "type")
        guard typeParam == "convert_url2" || typeParam == "convert_url_with_sign" else {
            return false
        }

        guard let bitrateStr = extractKuwoQueryParam(lower, key: "bitrate"),
              let bitrate = Int(bitrateStr),
              (1...16).contains(bitrate) else {
            return false
        }

        let userParam = extractKuwoQueryParam(lower, key: "user")
        let loginUidParam = extractKuwoQueryParam(lower, key: "loginuid")
        return userParam == "0" || (loginUidParam != nil && loginUidParam!.isEmpty)
    }

    private struct MpegFrameHeader {
        let versionId: Int
        let layerBits: Int
        let bitrateKbps: Int
        let sampleRateHz: Int
        let samplesPerFrame: Int
        let frameSize: Int
        let isMono: Bool
    }

    private static let mpeg1Layer1Bitrates = [0, 32, 64, 96, 128, 160, 192, 224, 256, 288, 320, 352, 384, 416, 448, 0]
    private static let mpeg1Layer2Bitrates = [0, 32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384, 0]
    private static let mpeg1Layer3Bitrates = [0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0]
    private static let mpeg2Layer1Bitrates = [0, 32, 48, 56, 64, 80, 96, 112, 128, 144, 160, 176, 192, 224, 256, 0]
    private static let mpeg2Layer23Bitrates = [0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0]

    private static let mpeg1SampleRates = [44_100, 48_000, 32_000]
    private static let mpeg2SampleRates = [22_050, 24_000, 16_000]
    private static let mpeg25SampleRates = [11_025, 12_000, 8_000]

    private static func readUInt32BE(_ bytes: [UInt8], at offset: Int) -> UInt32 {
        let b0 = UInt32(bytes[offset]) << 24
        let b1 = UInt32(bytes[offset + 1]) << 16
        let b2 = UInt32(bytes[offset + 2]) << 8
        let b3 = UInt32(bytes[offset + 3])
        return b0 | b1 | b2 | b3
    }

    private static func readUInt32LE(_ bytes: [UInt8], at offset: Int) -> UInt32 {
        let b0 = UInt32(bytes[offset])
        let b1 = UInt32(bytes[offset + 1]) << 8
        let b2 = UInt32(bytes[offset + 2]) << 16
        let b3 = UInt32(bytes[offset + 3]) << 24
        return b0 | b1 | b2 | b3
    }

    private static func readUInt64BE(_ bytes: [UInt8], at offset: Int) -> UInt64 {
        let hi = UInt64(readUInt32BE(bytes, at: offset)) << 32
        let lo = UInt64(readUInt32BE(bytes, at: offset + 4))
        return hi | lo
    }

    private static func sanitizeTagText(_ raw: String?) -> String? {
        guard let raw else { return nil }
        let parts = raw.split(separator: "\0", omittingEmptySubsequences: true)
            .map { $0.replacingOccurrences(of: "\u{FEFF}", with: "").trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
        guard !parts.isEmpty else { return nil }
        return parts.joined(separator: " / ")
    }

    private static func decodeId3TextFrame(_ bytes: [UInt8], start: Int, length: Int) -> String? {
        guard start >= 0, length >= 1, start + length <= bytes.count else { return nil }
        let encoding = bytes[start]
        let payloadStart = start + 1
        let payloadEnd = start + length
        guard payloadStart < payloadEnd else { return nil }
        let slice = Array(bytes[payloadStart..<payloadEnd])

        let decoded: String?
        switch encoding {
        case 0:
            var end = slice.count
            while end > 0 && slice[end - 1] == 0x00 { end -= 1 }
            decoded = end > 0 ? String(bytes: slice[0..<end], encoding: .isoLatin1) : nil

        case 1:
            guard slice.count >= 2 else { return nil }
            let useLittleEndian: Bool
            var dataStart = 0
            if slice[0] == 0xFF && slice[1] == 0xFE {
                useLittleEndian = true
                dataStart = 2
            } else if slice[0] == 0xFE && slice[1] == 0xFF {
                useLittleEndian = false
                dataStart = 2
            } else {
                useLittleEndian = true
                dataStart = 0
            }
            var dataEnd = slice.count
            if (dataEnd - dataStart) % 2 != 0 { dataEnd -= 1 }
            while dataEnd - dataStart >= 2 && slice[dataEnd - 2] == 0x00 && slice[dataEnd - 1] == 0x00 {
                dataEnd -= 2
            }
            guard dataEnd > dataStart else { return nil }
            let utf16Encoding: String.Encoding = useLittleEndian ? .utf16LittleEndian : .utf16BigEndian
            decoded = String(bytes: slice[dataStart..<dataEnd], encoding: utf16Encoding)

        case 2:
            var dataEnd = slice.count
            if dataEnd % 2 != 0 { dataEnd -= 1 }
            while dataEnd >= 2 && slice[dataEnd - 2] == 0x00 && slice[dataEnd - 1] == 0x00 {
                dataEnd -= 2
            }
            guard dataEnd > 0 else { return nil }
            decoded = String(bytes: slice[0..<dataEnd], encoding: .utf16BigEndian)

        case 3:
            var end = slice.count
            while end > 0 && slice[end - 1] == 0x00 { end -= 1 }
            decoded = end > 0 ? String(bytes: slice[0..<end], encoding: .utf8) : nil

        default:
            decoded = nil
        }

        return sanitizeTagText(decoded)
    }

    private static func parseId3v2TextMetadata(
        _ bytes: [UInt8],
        version: UInt8,
        flags: UInt8,
        tagEndLimit: Int
    ) -> (title: String?, artist: String?) {
        guard version == 3 || version == 4 else { return (nil, nil) }
        guard (flags & 0x80) == 0 else { return (nil, nil) }
        let limit = min(bytes.count, max(tagEndLimit, 0))
        var pos = 10

        // Skip optional extended header safely
        if (flags & 0x40) != 0 {
            guard pos + 4 <= limit else { return (nil, nil) }
            let skipLen: Int64
            if version == 4 {
                if ((bytes[pos] | bytes[pos + 1] | bytes[pos + 2] | bytes[pos + 3]) & 0x80) != 0 {
                    return (nil, nil)
                }
                let synch = (Int64(bytes[pos]) << 21) |
                    (Int64(bytes[pos + 1]) << 14) |
                    (Int64(bytes[pos + 2]) << 7) |
                    Int64(bytes[pos + 3])
                guard synch >= 6 else { return (nil, nil) }
                skipLen = synch
            } else {
                let extSize = Int64(readUInt32BE(bytes, at: pos))
                skipLen = 4 + extSize
            }
            guard skipLen > 0, Int64(pos) + skipLen <= Int64(limit) else { return (nil, nil) }
            pos += Int(skipLen)
        }

        var title: String?
        var artist: String?
        var framesVisited = 0

        while pos + 10 <= limit && framesVisited < 128 {
            framesVisited += 1
            if bytes[pos] == 0x00 { break }

            // Frame ID must be 4 uppercase ASCII alphanumeric bytes
            var validId = true
            for k in 0..<4 {
                let c = bytes[pos + k]
                let isUpper = c >= 0x41 && c <= 0x5A
                let isDigit = c >= 0x30 && c <= 0x39
                if !isUpper && !isDigit {
                    validId = false
                    break
                }
            }
            if !validId { break }

            let frameSize: Int64
            if version == 4 {
                if ((bytes[pos + 4] | bytes[pos + 5] | bytes[pos + 6] | bytes[pos + 7]) & 0x80) != 0 {
                    break
                }
                frameSize = (Int64(bytes[pos + 4]) << 21) |
                    (Int64(bytes[pos + 5]) << 14) |
                    (Int64(bytes[pos + 6]) << 7) |
                    Int64(bytes[pos + 7])
            } else {
                frameSize = Int64(readUInt32BE(bytes, at: pos + 4))
            }

            let payloadStart = pos + 10
            guard frameSize >= 0 else { break }
            let nextOffset = Int64(payloadStart) + frameSize
            if nextOffset > Int64(limit) { break }

            let flag2 = bytes[pos + 9]
            let isTit2 = bytes[pos] == 0x54 && bytes[pos + 1] == 0x49 && bytes[pos + 2] == 0x54 && bytes[pos + 3] == 0x32
            let isTpe1 = bytes[pos] == 0x54 && bytes[pos + 1] == 0x50 && bytes[pos + 2] == 0x45 && bytes[pos + 3] == 0x31

            if (isTit2 || isTpe1) && frameSize >= 1 && frameSize <= 4_096 {
                let isCompressedOrEncrypted = (version == 3)
                    ? ((flag2 & 0xC0) != 0)
                    : ((flag2 & 0x0C) != 0)
                if !isCompressedOrEncrypted {
                    let hasDataLenIndicator = (version == 4 && (flag2 & 0x01) != 0)
                    let textStart = hasDataLenIndicator ? payloadStart + 4 : payloadStart
                    let textLen = Int(nextOffset) - textStart
                    if textLen >= 1, let text = decodeId3TextFrame(bytes, start: textStart, length: textLen) {
                        if isTit2 && title == nil {
                            title = text
                        } else if isTpe1 && artist == nil {
                            artist = text
                        }
                        if title != nil && artist != nil { break }
                    }
                }
            }

            pos = Int(nextOffset)
        }

        return (title, artist)
    }

    private static func parseFlacVorbisCommentMetadata(
        _ bytes: [UInt8],
        startOffset: Int,
        streamInfoWasLast: Bool
    ) -> (title: String?, artist: String?) {
        guard !streamInfoWasLast else { return (nil, nil) }
        var cursor = startOffset
        var isLast = false
        var blocksVisited = 0

        while !isLast && cursor + 4 <= bytes.count && blocksVisited < 32 {
            blocksVisited += 1
            let header = bytes[cursor]
            isLast = (header & 0x80) != 0
            let blockType = header & 0x7F
            if blockType == 0 || blockType == 127 { break }
            let blockLen = (Int(bytes[cursor + 1]) << 16) |
                (Int(bytes[cursor + 2]) << 8) |
                Int(bytes[cursor + 3])
            let payloadStart = cursor + 4
            let blockEnd = Int64(payloadStart) + Int64(blockLen)

            if blockType == 4 {
                let blockLimit = Int(min(blockEnd, Int64(bytes.count)))
                var vPos = payloadStart
                guard vPos + 4 <= blockLimit else { return (nil, nil) }
                let vendorLen = Int64(readUInt32LE(bytes, at: vPos))
                vPos += 4
                guard vendorLen >= 0, Int64(vPos) + vendorLen <= Int64(blockLimit) else {
                    return (nil, nil)
                }
                vPos += Int(vendorLen)
                guard vPos + 4 <= blockLimit else { return (nil, nil) }
                let commentCount = min(Int(readUInt32LE(bytes, at: vPos)), 128)
                vPos += 4

                var title: String?
                var artists: [String] = []
                var albumArtists: [String] = []

                for _ in 0..<commentCount {
                    guard vPos + 4 <= blockLimit else { break }
                    let entryLen = Int64(readUInt32LE(bytes, at: vPos))
                    vPos += 4
                    guard entryLen >= 0, Int64(vPos) + entryLen <= Int64(blockLimit) else { break }
                    if entryLen > 0 && entryLen <= 4_096,
                       let str = String(bytes: bytes[vPos..<(vPos + Int(entryLen))], encoding: .utf8),
                       let eqIdx = str.firstIndex(of: "=") {
                        let key = str[..<eqIdx].trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
                        let val = sanitizeTagText(String(str[str.index(after: eqIdx)...]))
                        if let val {
                            if key == "TITLE" && title == nil {
                                title = val
                            } else if key == "ARTIST" {
                                artists.append(val)
                            } else if key == "ALBUMARTIST" {
                                albumArtists.append(val)
                            }
                        }
                    }
                    vPos += Int(entryLen)
                }

                let resolvedArtist: String?
                if !artists.isEmpty {
                    resolvedArtist = artists.joined(separator: " / ")
                } else if !albumArtists.isEmpty {
                    resolvedArtist = albumArtists.joined(separator: " / ")
                } else {
                    resolvedArtist = nil
                }
                return (title, resolvedArtist)
            }

            if blockEnd > Int64(bytes.count) { break }
            cursor = Int(blockEnd)
        }

        return (nil, nil)
    }

    private struct Mp4BoxHeader {
        let type: UInt32
        let payloadStart: Int
        let boxEnd: Int64
    }

    private static func mp4FourCC(_ b0: UInt8, _ b1: UInt8, _ b2: UInt8, _ b3: UInt8) -> UInt32 {
        (UInt32(b0) << 24) | (UInt32(b1) << 16) | (UInt32(b2) << 8) | UInt32(b3)
    }

    private static func readMp4BoxHeader(_ bytes: [UInt8], at offset: Int, containerEnd: Int) -> Mp4BoxHeader? {
        guard offset >= 0, offset + 8 <= containerEnd else { return nil }
        let size32 = readUInt32BE(bytes, at: offset)
        let boxType = readUInt32BE(bytes, at: offset + 4)
        if size32 == 1 {
            guard offset + 16 <= containerEnd else { return nil }
            let size64 = readUInt64BE(bytes, at: offset + 8)
            guard size64 >= 16, size64 <= UInt64(Int64.max) - UInt64(offset) else { return nil }
            return Mp4BoxHeader(
                type: boxType,
                payloadStart: offset + 16,
                boxEnd: Int64(offset) + Int64(size64)
            )
        } else if size32 == 0 {
            return Mp4BoxHeader(
                type: boxType,
                payloadStart: offset + 8,
                boxEnd: Int64(containerEnd)
            )
        } else {
            guard size32 >= 8 else { return nil }
            return Mp4BoxHeader(
                type: boxType,
                payloadStart: offset + 8,
                boxEnd: Int64(offset) + Int64(size32)
            )
        }
    }

    private static func decodeMp4IlstDataAtom(_ bytes: [UInt8], start: Int, end: Int) -> String? {
        let dataFourCC = mp4FourCC(0x64, 0x61, 0x74, 0x61) // "data"
        var pos = start
        var steps = 0
        while pos + 8 <= end && steps < 16 {
            steps += 1
            guard let box = readMp4BoxHeader(bytes, at: pos, containerEnd: end) else { break }
            let clampedEnd = Int(min(box.boxEnd, Int64(end)))
            if box.type == dataFourCC && box.payloadStart + 8 < clampedEnd {
                let typeIndicator = readUInt32BE(bytes, at: box.payloadStart)
                let textStart = box.payloadStart + 8
                let textLen = clampedEnd - textStart
                if textLen > 0 && textLen <= 4_096 {
                    let slice = bytes[textStart..<clampedEnd]
                    let raw: String?
                    if typeIndicator == 2 {
                        raw = String(bytes: slice, encoding: .utf16BigEndian)
                    } else if typeIndicator == 1 || typeIndicator == 0 {
                        raw = String(bytes: slice, encoding: .utf8)
                    } else {
                        raw = nil
                    }
                    if let cleaned = sanitizeTagText(raw) {
                        return cleaned
                    }
                }
            }
            if box.boxEnd <= Int64(pos) || box.boxEnd > Int64(end) { break }
            pos = Int(box.boxEnd)
        }
        return nil
    }

    private static func parseMp4MetadataAndDuration(
        _ bytes: [UInt8],
        startOffset: Int
    ) -> (durationMs: Int64?, title: String?, artist: String?) {
        let moovType = mp4FourCC(0x6D, 0x6F, 0x6F, 0x76) // "moov"
        let mvhdType = mp4FourCC(0x6D, 0x76, 0x68, 0x64) // "mvhd"
        let udtaType = mp4FourCC(0x75, 0x64, 0x74, 0x61) // "udta"
        let metaType = mp4FourCC(0x6D, 0x65, 0x74, 0x61) // "meta"
        let hdlrType = mp4FourCC(0x68, 0x64, 0x6C, 0x72) // "hdlr"
        let ilstType = mp4FourCC(0x69, 0x6C, 0x73, 0x74) // "ilst"
        let namType = mp4FourCC(0xA9, 0x6E, 0x61, 0x6D)  // "©nam"
        let artType = mp4FourCC(0xA9, 0x41, 0x52, 0x54)  // "©ART"

        var durationMs: Int64?
        var title: String?
        var artist: String?

        var topPos = startOffset
        var topSteps = 0
        while topPos + 8 <= bytes.count && topSteps < 32 {
            topSteps += 1
            guard let topBox = readMp4BoxHeader(bytes, at: topPos, containerEnd: bytes.count) else { break }
            if topBox.type == moovType {
                let moovLimit = Int(min(topBox.boxEnd, Int64(bytes.count)))
                var moovPos = topBox.payloadStart
                var moovSteps = 0
                while moovPos + 8 <= moovLimit && moovSteps < 64 {
                    moovSteps += 1
                    guard let child = readMp4BoxHeader(bytes, at: moovPos, containerEnd: moovLimit) else { break }
                    let childLimit = Int(min(child.boxEnd, Int64(moovLimit)))

                    if child.type == mvhdType && durationMs == nil && child.payloadStart + 4 <= childLimit {
                        let version = bytes[child.payloadStart]
                        if version == 0 && child.payloadStart + 20 <= childLimit {
                            let timescale = UInt64(readUInt32BE(bytes, at: child.payloadStart + 12))
                            let rawDur = readUInt32BE(bytes, at: child.payloadStart + 16)
                            if timescale > 0 && rawDur > 0 && rawDur != UInt32.max {
                                let computed = (UInt64(rawDur) * 1_000) / timescale
                                if computed > 0 && computed <= UInt64(Int64.max) {
                                    durationMs = Int64(computed)
                                }
                            }
                        } else if version == 1 && child.payloadStart + 32 <= childLimit {
                            let timescale = UInt64(readUInt32BE(bytes, at: child.payloadStart + 20))
                            let dur = readUInt64BE(bytes, at: child.payloadStart + 24)
                            if timescale > 0 && dur > 0 && dur != UInt64.max {
                                let computed: UInt64?
                                if dur <= UInt64.max / 1_000 {
                                    computed = (dur * 1_000) / timescale
                                } else {
                                    let wholeSec = dur / timescale
                                    let remTicks = dur % timescale
                                    if wholeSec <= UInt64(Int64.max) / 1_000 {
                                        let baseMs = wholeSec * 1_000
                                        let extraMs = (remTicks <= UInt64.max / 1_000) ? ((remTicks * 1_000) / timescale) : 0
                                        computed = (baseMs <= UInt64(Int64.max) - extraMs) ? (baseMs + extraMs) : nil
                                    } else {
                                        computed = nil
                                    }
                                }
                                if let computed, computed > 0 && computed <= UInt64(Int64.max) {
                                    durationMs = Int64(computed)
                                }
                            }
                        }
                    } else if child.type == udtaType {
                        var udtaPos = child.payloadStart
                        var udtaSteps = 0
                        while udtaPos + 8 <= childLimit && udtaSteps < 32 {
                            udtaSteps += 1
                            guard let uChild = readMp4BoxHeader(bytes, at: udtaPos, containerEnd: childLimit) else { break }
                            let uLimit = Int(min(uChild.boxEnd, Int64(childLimit)))
                            if uChild.type == metaType {
                                let metaPayload = uChild.payloadStart
                                var metaChildPos = metaPayload + 4
                                if metaPayload + 8 <= uLimit {
                                    let probeType = readUInt32BE(bytes, at: metaPayload + 4)
                                    if probeType == hdlrType || probeType == ilstType {
                                        metaChildPos = metaPayload
                                    }
                                }
                                var mSteps = 0
                                while metaChildPos + 8 <= uLimit && mSteps < 32 {
                                    mSteps += 1
                                    guard let mBox = readMp4BoxHeader(bytes, at: metaChildPos, containerEnd: uLimit) else { break }
                                    let mLimit = Int(min(mBox.boxEnd, Int64(uLimit)))
                                    if mBox.type == ilstType {
                                        var ilstPos = mBox.payloadStart
                                        var ilstSteps = 0
                                        while ilstPos + 8 <= mLimit && ilstSteps < 64 {
                                            ilstSteps += 1
                                            guard let item = readMp4BoxHeader(bytes, at: ilstPos, containerEnd: mLimit) else { break }
                                            let itemLimit = Int(min(item.boxEnd, Int64(mLimit)))
                                            if item.type == namType && title == nil {
                                                title = decodeMp4IlstDataAtom(bytes, start: item.payloadStart, end: itemLimit)
                                            } else if item.type == artType && artist == nil {
                                                artist = decodeMp4IlstDataAtom(bytes, start: item.payloadStart, end: itemLimit)
                                            }
                                            if item.boxEnd <= Int64(ilstPos) || item.boxEnd > Int64(mLimit) { break }
                                            ilstPos = Int(item.boxEnd)
                                        }
                                    }
                                    if mBox.boxEnd <= Int64(metaChildPos) || mBox.boxEnd > Int64(uLimit) { break }
                                    metaChildPos = Int(mBox.boxEnd)
                                }
                            }
                            if uChild.boxEnd <= Int64(udtaPos) || uChild.boxEnd > Int64(childLimit) { break }
                            udtaPos = Int(uChild.boxEnd)
                        }
                    }

                    if child.boxEnd <= Int64(moovPos) || child.boxEnd > Int64(moovLimit) { break }
                    moovPos = Int(child.boxEnd)
                }
                break
            }

            if topBox.boxEnd <= Int64(topPos) || topBox.boxEnd > Int64(bytes.count) { break }
            topPos = Int(topBox.boxEnd)
        }

        return (durationMs, title, artist)
    }

    private static func parseMpegFrameHeader(_ bytes: [UInt8], at offset: Int) -> MpegFrameHeader? {
        guard offset >= 0, offset + 4 <= bytes.count else { return nil }
        let b0 = bytes[offset]
        let b1 = bytes[offset + 1]
        let b2 = bytes[offset + 2]
        let b3 = bytes[offset + 3]

        guard b0 == 0xFF, (b1 & 0xE0) == 0xE0 else { return nil }
        let versionId = Int((b1 >> 3) & 0x03)
        let layerBits = Int((b1 >> 1) & 0x03)
        let bitrateIdx = Int((b2 >> 4) & 0x0F)
        let sampleRateIdx = Int((b2 >> 2) & 0x03)
        let paddingBit = Int((b2 >> 1) & 0x01)
        let channelMode = Int((b3 >> 6) & 0x03)

        guard versionId != 1,
              layerBits != 0,
              bitrateIdx >= 1 && bitrateIdx <= 14,
              sampleRateIdx >= 0 && sampleRateIdx <= 2 else {
            return nil
        }

        let bitrateKbps: Int
        if versionId == 3 {
            switch layerBits {
            case 3: bitrateKbps = mpeg1Layer1Bitrates[bitrateIdx]
            case 2: bitrateKbps = mpeg1Layer2Bitrates[bitrateIdx]
            default: bitrateKbps = mpeg1Layer3Bitrates[bitrateIdx]
            }
        } else {
            bitrateKbps = (layerBits == 3)
                ? mpeg2Layer1Bitrates[bitrateIdx]
                : mpeg2Layer23Bitrates[bitrateIdx]
        }

        let sampleRateHz: Int
        switch versionId {
        case 3: sampleRateHz = mpeg1SampleRates[sampleRateIdx]
        case 2: sampleRateHz = mpeg2SampleRates[sampleRateIdx]
        default: sampleRateHz = mpeg25SampleRates[sampleRateIdx]
        }
        guard bitrateKbps > 0, sampleRateHz > 0 else { return nil }

        let samplesPerFrame: Int
        let frameSize: Int
        switch layerBits {
        case 3:
            samplesPerFrame = 384
            frameSize = ((12 * bitrateKbps * 1_000) / sampleRateHz + paddingBit) * 4
        case 2:
            samplesPerFrame = 1_152
            frameSize = (144 * bitrateKbps * 1_000) / sampleRateHz + paddingBit
        default:
            samplesPerFrame = (versionId == 3) ? 1_152 : 576
            let coeff = (versionId == 3) ? 144 : 72
            frameSize = (coeff * bitrateKbps * 1_000) / sampleRateHz + paddingBit
        }
        guard frameSize >= 24 else { return nil }

        return MpegFrameHeader(
            versionId: versionId,
            layerBits: layerBits,
            bitrateKbps: bitrateKbps,
            sampleRateHz: sampleRateHz,
            samplesPerFrame: samplesPerFrame,
            frameSize: frameSize,
            isMono: channelMode == 3
        )
    }

    /// Inspects the first up to 16 KB of an audio probe response to extract duration and embedded
    /// title/artist metadata from FLAC (`STREAMINFO`/`VORBIS_COMMENT`), MP3 (`ID3v2.3/2.4` +
    /// `Xing`/`Info`/`VBRI`/CBR), and MP4/M4A (`ftyp`/`moov`/`mvhd`/`©nam`/`©ART`).
    static func inspectAudioHeader(
        _ headerData: Data,
        totalBytes: Int64? = nil
    ) -> AudioHeaderInspection {
        let bytes = [UInt8](headerData)
        guard !bytes.isEmpty else {
            return AudioHeaderInspection(
                container: .unknown,
                durationMs: nil,
                bitrateKbps: nil,
                sampleRateHz: nil,
                audioDataOffsetBytes: 0
            )
        }

        var hasId3v2 = false
        var audioOffset: Int64 = 0
        var id3Title: String? = nil
        var id3Artist: String? = nil
        if bytes.count >= 10,
           bytes[0] == 0x49, bytes[1] == 0x44, bytes[2] == 0x33,
           bytes[3] <= 4,
           bytes[4] != 0xFF,
           (bytes[6] & 0x80) == 0,
           (bytes[7] & 0x80) == 0,
           (bytes[8] & 0x80) == 0,
           (bytes[9] & 0x80) == 0 {
            let s0 = Int64(bytes[6]) << 21
            let s1 = Int64(bytes[7]) << 14
            let s2 = Int64(bytes[8]) << 7
            let s3 = Int64(bytes[9])
            let id3BodySize = s0 | s1 | s2 | s3
            let footerSize: Int64 = (bytes[5] & 0x10) != 0 ? 10 : 0
            audioOffset = 10 + id3BodySize + footerSize
            hasId3v2 = true
            let tagEndLimit = Int(min(10 + id3BodySize, Int64(bytes.count)))
            let parsedId3 = parseId3v2TextMetadata(
                bytes,
                version: bytes[3],
                flags: bytes[5],
                tagEndLimit: tagEndLimit
            )
            id3Title = parsedId3.title
            id3Artist = parsedId3.artist
        }

        // FLAC (`fLaC` + `STREAMINFO` + optional `VORBIS_COMMENT`)
        if audioOffset <= Int64(bytes.count) {
            let pos = Int(audioOffset)
            if pos + 42 <= bytes.count,
               bytes[pos] == 0x66,
               bytes[pos + 1] == 0x4C,
               bytes[pos + 2] == 0x61,
               bytes[pos + 3] == 0x43 {
                let streamInfoWasLast = (bytes[pos + 4] & 0x80) != 0
                let blockType = bytes[pos + 4] & 0x7F
                let bl0 = Int(bytes[pos + 5]) << 16
                let bl1 = Int(bytes[pos + 6]) << 8
                let bl2 = Int(bytes[pos + 7])
                let blockLen = bl0 | bl1 | bl2
                if blockType == 0 && blockLen == 34 {
                    let sr0 = Int(bytes[pos + 18]) << 12
                    let sr1 = Int(bytes[pos + 19]) << 4
                    let sr2 = Int(bytes[pos + 20]) >> 4
                    let sampleRate = sr0 | sr1 | sr2

                    let ts0 = Int64(bytes[pos + 21] & 0x0F) << 32
                    let ts1 = Int64(bytes[pos + 22]) << 24
                    let ts2 = Int64(bytes[pos + 23]) << 16
                    let ts3 = Int64(bytes[pos + 24]) << 8
                    let ts4 = Int64(bytes[pos + 25])
                    let totalSamples = ts0 | ts1 | ts2 | ts3 | ts4

                    let vorbisMeta = parseFlacVorbisCommentMetadata(
                        bytes,
                        startOffset: pos + 42,
                        streamInfoWasLast: streamInfoWasLast
                    )
                    let resolvedTitle = vorbisMeta.title ?? id3Title
                    let resolvedArtist = vorbisMeta.artist ?? id3Artist

                    if sampleRate > 0 && totalSamples > 0 {
                        let durationMs = (totalSamples * 1_000) / Int64(sampleRate)
                        var bitrateKbps: Int? = nil
                        if let totalBytes, totalBytes > audioOffset, durationMs > 0 {
                            let audioBytes = totalBytes - audioOffset
                            if audioBytes > 0 && audioBytes <= Int64.max / 8 {
                                let computed = (audioBytes * 8) / durationMs
                                if computed > 0 && computed <= Int64(Int.max) {
                                    bitrateKbps = Int(computed)
                                }
                            }
                        }
                        return AudioHeaderInspection(
                            container: .flac,
                            durationMs: durationMs,
                            bitrateKbps: bitrateKbps,
                            sampleRateHz: sampleRate,
                            audioDataOffsetBytes: audioOffset,
                            embeddedTitle: resolvedTitle,
                            embeddedArtist: resolvedArtist
                        )
                    } else if sampleRate > 0 {
                        return AudioHeaderInspection(
                            container: .flac,
                            durationMs: nil,
                            bitrateKbps: nil,
                            sampleRateHz: sampleRate,
                            audioDataOffsetBytes: audioOffset,
                            embeddedTitle: resolvedTitle,
                            embeddedArtist: resolvedArtist
                        )
                    } else {
                        return AudioHeaderInspection(
                            container: .unknown,
                            durationMs: nil,
                            bitrateKbps: nil,
                            sampleRateHz: nil,
                            audioDataOffsetBytes: 0
                        )
                    }
                }
            }

            // MP4 / M4A (`ftyp` box + optional `moov`/`mvhd`/`©nam`/`©ART`)
            if pos + 12 <= bytes.count,
               bytes[pos + 4] == 0x66,
               bytes[pos + 5] == 0x74,
               bytes[pos + 6] == 0x79,
               bytes[pos + 7] == 0x70 {
                let firstBoxSize = readUInt32BE(bytes, at: pos)
                if firstBoxSize == 0 || firstBoxSize == 1 || firstBoxSize >= 8 {
                    let mp4 = parseMp4MetadataAndDuration(bytes, startOffset: pos)
                    var bitrateKbps: Int? = nil
                    if let totalBytes, totalBytes > audioOffset, let dur = mp4.durationMs, dur > 0 {
                        let audioBytes = totalBytes - audioOffset
                        if audioBytes > 0 && audioBytes <= Int64.max / 8 {
                            let computed = (audioBytes * 8) / dur
                            if computed > 0 && computed <= Int64(Int.max) {
                                bitrateKbps = Int(computed)
                            }
                        }
                    }
                    return AudioHeaderInspection(
                        container: .mp4,
                        durationMs: mp4.durationMs,
                        bitrateKbps: bitrateKbps,
                        sampleRateHz: nil,
                        audioDataOffsetBytes: audioOffset,
                        embeddedTitle: mp4.title ?? id3Title,
                        embeddedArtist: mp4.artist ?? id3Artist
                    )
                }
            }
        }

        // Large ID3v2 tag (e.g. embedded cover JPEG) extends beyond the probe prefix
        if hasId3v2 && audioOffset >= Int64(bytes.count) {
            return AudioHeaderInspection(
                container: .mp3,
                durationMs: nil,
                bitrateKbps: nil,
                sampleRateHz: nil,
                audioDataOffsetBytes: audioOffset,
                embeddedTitle: id3Title,
                embeddedArtist: id3Artist
            )
        }

        // MP3 (MPEG-1/2/2.5 Layer I/II/III + Xing/Info/VBRI + CBR duration estimation)
        let startPos = Int(audioOffset)
        if startPos + 4 <= bytes.count {
            let scanLimit = min(bytes.count - 4, startPos + 2_048)
            if startPos <= scanLimit {
                for i in startPos...scanLimit {
                    guard let frame = parseMpegFrameHeader(bytes, at: i) else { continue }

                    var hasVbrHeader = false
                    var vbrDurationMs: Int64? = nil

                    if frame.layerBits == 1 {
                        let sideInfoSize: Int
                        if frame.versionId == 3 {
                            sideInfoSize = frame.isMono ? 17 : 32
                        } else {
                            sideInfoSize = frame.isMono ? 9 : 17
                        }
                        let xingOffset = i + 4 + sideInfoSize
                        if xingOffset + 8 <= bytes.count {
                            let isXing = bytes[xingOffset] == 0x58 &&
                                bytes[xingOffset + 1] == 0x69 &&
                                bytes[xingOffset + 2] == 0x6E &&
                                bytes[xingOffset + 3] == 0x67
                            let isInfo = bytes[xingOffset] == 0x49 &&
                                bytes[xingOffset + 1] == 0x6E &&
                                bytes[xingOffset + 2] == 0x66 &&
                                bytes[xingOffset + 3] == 0x6F
                            if isXing || isInfo {
                                hasVbrHeader = true
                                let flags = readUInt32BE(bytes, at: xingOffset + 4)
                                if (flags & 0x01) != 0 && xingOffset + 12 <= bytes.count {
                                    let totalFrames = Int64(readUInt32BE(bytes, at: xingOffset + 8))
                                    if totalFrames >= 1 && totalFrames <= 10_000_000 {
                                        vbrDurationMs = (totalFrames * Int64(frame.samplesPerFrame) * 1_000) / Int64(frame.sampleRateHz)
                                    }
                                }
                            }
                        }

                        if !hasVbrHeader {
                            let vbriOffset = i + 4 + 32
                            if vbriOffset + 18 <= bytes.count,
                               bytes[vbriOffset] == 0x56,
                               bytes[vbriOffset + 1] == 0x42,
                               bytes[vbriOffset + 2] == 0x52,
                               bytes[vbriOffset + 3] == 0x49 {
                                hasVbrHeader = true
                                let totalFrames = Int64(readUInt32BE(bytes, at: vbriOffset + 14))
                                if totalFrames >= 1 && totalFrames <= 10_000_000 {
                                    vbrDurationMs = (totalFrames * Int64(frame.samplesPerFrame) * 1_000) / Int64(frame.sampleRateHz)
                                }
                            }
                        }
                    }

                    // Anti-false-sync validation when no Xing/Info/VBRI header is present
                    if !hasVbrHeader {
                        let nextFrameOffset = i + frame.frameSize
                        if nextFrameOffset + 4 <= bytes.count {
                            guard let nextFrame = parseMpegFrameHeader(bytes, at: nextFrameOffset),
                                  nextFrame.versionId == frame.versionId,
                                  nextFrame.layerBits == frame.layerBits else {
                                continue
                            }
                        } else if i != startPos {
                            continue
                        }
                    }

                    let resolvedDurationMs: Int64?
                    if let vbrDurationMs {
                        resolvedDurationMs = vbrDurationMs
                    } else if let totalBytes, totalBytes > Int64(i), frame.bitrateKbps > 0 {
                        let audioBytes = totalBytes - Int64(i)
                        if audioBytes > 0 && audioBytes <= Int64.max / 8 {
                            resolvedDurationMs = (audioBytes * 8) / Int64(frame.bitrateKbps)
                        } else {
                            resolvedDurationMs = nil
                        }
                    } else {
                        resolvedDurationMs = nil
                    }

                    return AudioHeaderInspection(
                        container: .mp3,
                        durationMs: resolvedDurationMs,
                        bitrateKbps: frame.bitrateKbps,
                        sampleRateHz: frame.sampleRateHz,
                        audioDataOffsetBytes: Int64(i),
                        embeddedTitle: id3Title,
                        embeddedArtist: id3Artist
                    )
                }
            }
        }

        if hasId3v2 {
            return AudioHeaderInspection(
                container: .mp3,
                durationMs: nil,
                bitrateKbps: nil,
                sampleRateHz: nil,
                audioDataOffsetBytes: audioOffset,
                embeddedTitle: id3Title,
                embeddedArtist: id3Artist
            )
        }

        return AudioHeaderInspection(
            container: .unknown,
            durationMs: nil,
            bitrateKbps: nil,
            sampleRateHz: nil,
            audioDataOffsetBytes: 0
        )
    }

    /// Evaluates whether an inspected audio stream matches the requested track's title, artist,
    /// and expected duration:
    /// - `.wrongArtistOrVariant`: hard reject rogue covers, wrong CJK singers, or unrelated CJK tracks
    ///   (protects ASCII aliases like `"Jay Chou"` vs `"周杰伦"` from false rejections).
    /// - `.severeDurationMismatch`: demote streams deviating by `> max(18s, 14%)` when expected `>= 90s`
    ///   below accurate sources during racing while still rescuing playback if no accurate source exists.
    static func evaluateStreamTrackMatch(
        expectedTitle: String,
        expectedArtist: String,
        expectedDurationMs: Int64,
        inspection: AudioHeaderInspection
    ) -> StreamTrackMatchVerdict {
        let embeddedTitle = inspection.embeddedTitle?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        if !embeddedTitle.isEmpty {
            if MusicAggregator.hasVariantMismatch(expectedTitle, embeddedTitle) {
                return .wrongArtistOrVariant
            }
            let expHasPlus = expectedTitle.contains("+") || expectedTitle.contains("＋")
            let embHasPlus = embeddedTitle.contains("+") || embeddedTitle.contains("＋")
            if embHasPlus && !expHasPlus {
                return .wrongArtistOrVariant
            }
        }

        let embeddedArtist = inspection.embeddedArtist?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        if !embeddedArtist.isEmpty {
            if MusicAggregator.hasUnofficialArtistMismatch(
                sourceArtist: expectedArtist,
                candidateArtist: embeddedArtist
            ) {
                return .wrongArtistOrVariant
            }
            let expectedTokens = MusicAggregator.artistTokens(expectedArtist)
            let embeddedTokens = MusicAggregator.artistTokens(embeddedArtist)
            let expectedHasCjk = expectedTokens.contains { MusicAggregator.containsCjk($0) }
            let embeddedHasCjk = embeddedTokens.contains { MusicAggregator.containsCjk($0) }
            if expectedHasCjk && embeddedHasCjk {
                let hasOverlap = expectedTokens.contains { et in
                    embeddedTokens.contains { mt in MusicAggregator.isArtistTokenMatch(et, mt) }
                }
                if !hasOverlap {
                    return .wrongArtistOrVariant
                }
            }
        }

        if !embeddedTitle.isEmpty {
            let expBase = MusicAggregator.normalizeText(MusicAggregator.extractBaseTitle(expectedTitle))
            let embBase = MusicAggregator.normalizeText(MusicAggregator.extractBaseTitle(embeddedTitle))
            let expFull = MusicAggregator.normalizeText(expectedTitle)
            let embFull = MusicAggregator.normalizeText(embeddedTitle)
            if expBase.count >= 2 &&
                !embBase.isEmpty &&
                MusicAggregator.containsCjk(expBase) &&
                MusicAggregator.containsCjk(embBase) {
                let related = (expBase == embBase) ||
                    expBase.contains(embBase) ||
                    embBase.contains(expBase) ||
                    embFull.contains(expBase) ||
                    expFull.contains(embBase)
                if !related {
                    return .wrongArtistOrVariant
                }
            }
        }

        if expectedDurationMs >= minExpectedDurationForPreviewCheckMs,
           let actualDurationMs = inspection.durationMs,
           actualDurationMs > 0 {
            let thresholdMs = max(Int64(18_000), Int64(Double(expectedDurationMs) * 0.14))
            if abs(actualDurationMs - expectedDurationMs) > thresholdMs {
                return .severeDurationMismatch
            }
        }

        return .matchOrUnknown
    }

    /// Unified Layer 1 probe decision combining binary header duration inspection,
    /// ID3v2 cover-offset subtraction, and the fallback total byte-size floor.
    static func isSuspectedPreviewProbeResult(
        expectedDurationMs: Int64,
        totalBytes: Int64?,
        headerInspection: AudioHeaderInspection
    ) -> Bool {
        guard expectedDurationMs >= minExpectedDurationForPreviewCheckMs else {
            return false
        }
        if let inspectedDurationMs = headerInspection.durationMs, inspectedDurationMs > 0 {
            return isSuspectedPreviewOrTruncatedDuration(
                expectedDurationMs: expectedDurationMs,
                actualDurationMs: inspectedDurationMs,
                isLocalOrOfflineTrack: false
            )
        }
        if let totalBytes, totalBytes > 0 {
            let effectiveAudioBytes = max(totalBytes - headerInspection.audioDataOffsetBytes, 0)
            if headerInspection.audioDataOffsetBytes > 0 && effectiveAudioBytes == 0 {
                return true
            }
            return isSuspectedPreviewByByteSize(
                expectedDurationMs: expectedDurationMs,
                totalBytes: effectiveAudioBytes
            )
        }
        return false
    }

    /// Layer 1 probe filter for ultra-short spoken voice notices / error audio stubs on tracks
    /// >= 15s (covering 15s–89s tracks below the 90s VIP preview threshold as well as longer tracks).
    static func isSuspectedNoticeOrErrorAudioStub(
        expectedDurationMs: Int64,
        totalBytes: Int64?,
        headerInspection: AudioHeaderInspection
    ) -> Bool {
        guard expectedDurationMs >= minExpectedDurationForNoticeStubCheckMs else {
            return false
        }
        if let inspectedDurationMs = headerInspection.durationMs, inspectedDurationMs > 0 {
            return isSuspectedNoticeOrErrorAudioDuration(
                expectedDurationMs: expectedDurationMs,
                actualDurationMs: inspectedDurationMs,
                isLocalOrOfflineTrack: false
            )
        }
        if let totalBytes, totalBytes > 0 {
            let effectiveAudioBytes = max(totalBytes - headerInspection.audioDataOffsetBytes, 0)
            if headerInspection.audioDataOffsetBytes > 0 && effectiveAudioBytes == 0 {
                return true
            }
            guard effectiveAudioBytes <= maxNoticeStubAudioBytes else {
                return false
            }
            let expectedSec = expectedDurationMs / 1_000
            guard expectedSec <= Int64.max / minNoticeStubBytesPerSecondFloor else {
                return false
            }
            return effectiveAudioBytes < expectedSec * minNoticeStubBytesPerSecondFloor
        }
        return false
    }

    /// Combined Layer 1 probe decision catching both >=90s VIP trial clips and <=15s voice-notice /
    /// error audio stubs on >=15s tracks.
    static func isSuspectedPreviewOrNoticeProbeResult(
        expectedDurationMs: Int64,
        totalBytes: Int64?,
        headerInspection: AudioHeaderInspection
    ) -> Bool {
        isSuspectedPreviewProbeResult(
            expectedDurationMs: expectedDurationMs,
            totalBytes: totalBytes,
            headerInspection: headerInspection
        ) || isSuspectedNoticeOrErrorAudioStub(
            expectedDurationMs: expectedDurationMs,
            totalBytes: totalBytes,
            headerInspection: headerInspection
        )
    }

    /// Detects premature mid-song EOF (e.g. a remote CDN silently closing an HTTP stream mid-track
    /// so AVPlayer posts `AVPlayerItemDidPlayToEndTime` instead of an error).
    static func isPrematureTruncatedEof(
        expectedDurationMs: Int64,
        playerDurationMs: Int64,
        endedPositionMs: Int64,
        isLocalOrOfflineTrack: Bool
    ) -> Bool {
        if isLocalOrOfflineTrack { return false }
        let referenceDurationMs: Int64
        if expectedDurationMs > 0 && playerDurationMs > 0 {
            referenceDurationMs = min(expectedDurationMs, playerDurationMs)
        } else if playerDurationMs > 0 {
            referenceDurationMs = playerDurationMs
        } else if expectedDurationMs > 0 {
            referenceDurationMs = expectedDurationMs
        } else {
            return false
        }
        if referenceDurationMs < minDurationForTruncatedEofCheckMs {
            return false
        }
        let clampedPos = max(endedPositionMs, 0)
        let remainingMs = referenceDurationMs - clampedPos
        let ratioThresholdMs = Int64(Double(referenceDurationMs) * truncatedEofCompletionRatioThreshold)
        return remainingMs >= minRemainingForTruncatedEofMs && clampedPos < ratioThresholdMs
    }

    /// Pure local-file preview check combining binary header duration inspection and total file size.
    static func isSuspectedPreviewAudioFile(
        headerData: Data,
        fileSizeBytes: Int64,
        expectedDurationMs: Int64
    ) -> Bool {
        let totalBytes: Int64? = fileSizeBytes > 0 ? fileSizeBytes : nil
        let inspection = inspectAudioHeader(headerData, totalBytes: totalBytes)
        return isSuspectedPreviewProbeResult(
            expectedDurationMs: expectedDurationMs,
            totalBytes: totalBytes,
            headerInspection: inspection
        )
    }

    /// IO-safe local-file preview check reading at most `streamProbeRangeBytes` (16 KB) from disk.
    static func isSuspectedPreviewLocalFile(
        at url: URL,
        expectedDurationMs: Int64
    ) -> Bool {
        guard expectedDurationMs >= minExpectedDurationForPreviewCheckMs else {
            return false
        }
        guard let (fileSize, headerData) = readLeadingFileHeaderData(at: url) else {
            return false
        }
        return isSuspectedPreviewAudioFile(
            headerData: headerData,
            fileSizeBytes: fileSize,
            expectedDurationMs: expectedDurationMs
        )
    }

    /// Combined local-file self-heal check catching both >=90s VIP trial clips and <=15s voice-notice
    /// / error audio stubs on >=15s tracks.
    static func isSuspectedPreviewOrNoticeLocalFile(
        at url: URL,
        expectedDurationMs: Int64
    ) -> Bool {
        guard expectedDurationMs >= minExpectedDurationForNoticeStubCheckMs else {
            return false
        }
        guard let (fileSize, headerData) = readLeadingFileHeaderData(at: url) else {
            return false
        }
        let totalBytes: Int64? = fileSize > 0 ? fileSize : nil
        let inspection = inspectAudioHeader(headerData, totalBytes: totalBytes)
        return isSuspectedPreviewOrNoticeProbeResult(
            expectedDurationMs: expectedDurationMs,
            totalBytes: totalBytes,
            headerInspection: inspection
        )
    }

    private static func readLeadingFileHeaderData(at url: URL) -> (fileSize: Int64, headerData: Data)? {
        guard let attrs = try? FileManager.default.attributesOfItem(atPath: url.path),
              (attrs[.type] as? FileAttributeType) == .typeRegular,
              let fileSize = attrs[.size] as? Int64,
              fileSize > 0 else {
            return nil
        }
        guard let handle = try? FileHandle(forReadingFrom: url) else {
            return nil
        }
        defer { try? handle.close() }
        guard let headerData = try? handle.read(upToCount: streamProbeRangeBytes),
              !headerData.isEmpty else {
            return nil
        }
        return (fileSize, headerData)
    }
}
