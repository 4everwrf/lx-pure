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
    case unknown
}

struct AudioHeaderInspection: Equatable, Sendable {
    let container: ProbeAudioContainer
    let durationMs: Int64?
    let bitrateKbps: Int?
    let sampleRateHz: Int?
    let audioDataOffsetBytes: Int64
}

enum PlaybackRecoveryPolicy {
    static let maxRuntimeRetries = 4
    static let maxAutoSkipTracksCap = 10
    static let networkAutoResumeWindowMs: Int64 = 120_000
    static let minExpectedDurationForPreviewCheckMs: Int64 = 90_000
    static let maxPreviewActualDurationMs: Int64 = 75_000
    static let previewDurationRatioThreshold: Double = 0.55
    static let minStreamBytesPerSecondFloor: Int64 = 5_500
    static let streamProbeRangeBytes: Int = 4_096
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

    /// Inspects the first up to 4 KB of an audio probe response to extract exact duration
    /// from FLAC `STREAMINFO` or MP3 `Xing`/`Info`/`VBRI`/CBR frames and account for large ID3v2 tags.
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
        }

        // FLAC (`fLaC` + `STREAMINFO`)
        if audioOffset <= Int64(bytes.count) {
            let pos = Int(audioOffset)
            if pos + 42 <= bytes.count,
               bytes[pos] == 0x66,
               bytes[pos + 1] == 0x4C,
               bytes[pos + 2] == 0x61,
               bytes[pos + 3] == 0x43 {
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
                            audioDataOffsetBytes: audioOffset
                        )
                    } else if sampleRate > 0 {
                        return AudioHeaderInspection(
                            container: .flac,
                            durationMs: nil,
                            bitrateKbps: nil,
                            sampleRateHz: sampleRate,
                            audioDataOffsetBytes: audioOffset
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
        }

        // Large ID3v2 tag (e.g. embedded cover JPEG) extends beyond the 4 KB probe prefix
        if hasId3v2 && audioOffset >= Int64(bytes.count) {
            return AudioHeaderInspection(
                container: .mp3,
                durationMs: nil,
                bitrateKbps: nil,
                sampleRateHz: nil,
                audioDataOffsetBytes: audioOffset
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
                        audioDataOffsetBytes: Int64(i)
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
                audioDataOffsetBytes: audioOffset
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

    /// IO-safe local-file preview check reading at most `streamProbeRangeBytes` (4 KB) from disk.
    static func isSuspectedPreviewLocalFile(
        at url: URL,
        expectedDurationMs: Int64
    ) -> Bool {
        guard expectedDurationMs >= minExpectedDurationForPreviewCheckMs else {
            return false
        }
        guard let attrs = try? FileManager.default.attributesOfItem(atPath: url.path),
              (attrs[.type] as? FileAttributeType) == .typeRegular,
              let fileSize = attrs[.size] as? Int64,
              fileSize > 0 else {
            return false
        }
        guard let handle = try? FileHandle(forReadingFrom: url) else {
            return false
        }
        defer { try? handle.close() }
        guard let headerData = try? handle.read(upToCount: streamProbeRangeBytes),
              !headerData.isEmpty else {
            return false
        }
        return isSuspectedPreviewAudioFile(
            headerData: headerData,
            fileSizeBytes: fileSize,
            expectedDurationMs: expectedDurationMs
        )
    }
}
