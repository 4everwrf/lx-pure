import Combine
import Foundation

enum StreamProbeVerdict: Equatable, Sendable {
    case playable
    case timedOut
    case suspectedMismatch
    case rejected
}

struct ResolvedStream: Sendable {
    let url: String
    let quality: AudioQuality
    let resolvedTrack: Track
    let sourceId: String
    let providerName: String
    let switchedPlatform: Bool
    let switchedSource: Bool
    let sourceRevision: String
    let isUnverifiedProbeFallback: Bool

    init(
        url: String,
        quality: AudioQuality,
        resolvedTrack: Track,
        sourceId: String,
        providerName: String,
        switchedPlatform: Bool,
        switchedSource: Bool,
        sourceRevision: String,
        isUnverifiedProbeFallback: Bool = false
    ) {
        self.url = url
        self.quality = quality
        self.resolvedTrack = resolvedTrack
        self.sourceId = sourceId
        self.providerName = providerName
        self.switchedPlatform = switchedPlatform
        self.switchedSource = switchedSource
        self.sourceRevision = sourceRevision
        self.isUnverifiedProbeFallback = isUnverifiedProbeFallback
    }
}

struct SourceUpdateResult: Sendable {
    let sourceName: String
    let oldVersion: String
    let newVersion: String
    let updated: Bool
    let alreadyLatest: Bool
    let errorMessage: String?
}

struct BatchUpdateSummary: Sendable {
    let updatedNames: [String]
    let latestCount: Int
    let failedCount: Int
    let skippedLocalCount: Int

    func formatUserMessage() -> String {
        if !updatedNames.isEmpty {
            let base = "已更新 \(updatedNames.count) 个音源：\(updatedNames.joined(separator: "、"))"
            return failedCount > 0 ? "\(base)（另有 \(failedCount) 个拉取失败）" : base
        }
        if failedCount == 0 && latestCount > 0 {
            if skippedLocalCount > 0 {
                return "全部 \(latestCount) 个在线音源均已是最新版本（已跳过 \(skippedLocalCount) 个本地脚本）"
            }
            return "全部 \(latestCount) 个在线音源均已是最新版本"
        }
        if latestCount > 0 {
            return "\(latestCount) 个已最新，\(failedCount) 个拉取失败"
        }
        if failedCount == 0 && skippedLocalCount > 0 {
            return "当前均为本地导入脚本，未绑定在线更新链接"
        }
        if failedCount == 0 {
            return "暂无可检查更新的音源"
        }
        return "更新检查失败，请检查网络连接后重试"
    }
}

struct SourceImportBatchResult: Sendable {
    let imported: [UserApiSource]
    let skippedCount: Int

    init(imported: [UserApiSource], skippedCount: Int = 0) {
        self.imported = imported
        self.skippedCount = skippedCount
    }

    func formatUserMessage() -> String {
        if imported.isEmpty { return "未导入任何有效音源" }
        if imported.count == 1 && skippedCount == 0 {
            return "已导入音源：\(imported[0].name)"
        }
        let base = "已导入 \(imported.count) 个音源"
        return skippedCount > 0 ? "\(base)（跳过 \(skippedCount) 个无效项）" : base
    }
}

final class UserApiManager: ObservableObject, @unchecked Sendable {
    @MainActor @Published private(set) var sources: [UserApiSource] = []

    static let scriptUrlTimeoutSec: Double = 6.5
    static let phaseBScriptUrlTimeoutSec: Double = 8.0
    static let streamProbeTimeoutSec: Double = 3.8
    static let resolveTotalBudgetSec: TimeInterval = 22.0
    static let crossPlatformReserveSec: TimeInterval = 10.0
    static let routeHintFastPathBudgetSec: TimeInterval = 3.0
    static let crossPlatformHedgeDelaySec: TimeInterval = 2.2
    static let crossPlatformHedgeMinExplicitMisses: Int = 2
    static let initialReadyGraceSec: TimeInterval = 0.6
    static let cooldownDurationSec: TimeInterval = 45.0
    static let timeoutCooldownDurationSec: TimeInterval = 15.0
    private static let maxScriptDownloadBytes: Int = LxScriptParser.maxBundlePayloadBytes
    private static let chromeUserAgent =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private static let searchablePlatformCodes: Set<String> = [
        MusicSource.wy.code,
        MusicSource.tx.code,
        MusicSource.kw.code,
        MusicSource.kg.code
    ]
    private static let healthProbeQueries = ["海阔天空", "起风了", "晴天"]

    static func sourcePlatformKey(sourceId: String, platformCode: String) -> String {
        "\(sourceId)_\(platformCode.lowercased())"
    }

    static func sourceTrackKey(sourceId: String, trackId: String) -> String {
        "\(sourceId)_\(trackId)"
    }

    static func computeSourceRevision(for source: UserApiSource) -> String {
        let seed = "\(source.version):\(source.script.trimmingCharacters(in: .whitespacesAndNewlines))"
        return String(LxCrypto.md5Hex(seed).prefix(8))
    }

    static func isDeterministicTrackMiss(_ rawMessage: String?) -> Bool {
        let lower = (rawMessage ?? "").lowercased()
        guard !lower.isEmpty else { return false }
        // Never include VIP / 403 here: many sources block FLAC/320k as VIP while 128k remains playable.
        return lower.contains("无版权") ||
            lower.contains("版权") ||
            lower.contains("copyright") ||
            lower.contains("下架") ||
            lower.contains("不存在") ||
            lower.contains("not found") ||
            lower.contains("404") ||
            lower.contains("所有音质") ||
            lower.contains("曲目与歌手不匹配") ||
            lower.contains("歌手不匹配") ||
            lower.contains("曲目不匹配")
    }

    private let libraryStore: LibraryStore
    private let session: URLSession
    private let probeSession: URLSession
    private let aggregator: MusicAggregator
    private let networkAdvisor: NetworkQualityAdvisor
    private let scriptUrlTimeoutSec: Double
    private let phaseBScriptUrlTimeoutSec: Double
    private let streamProbeTimeoutSec: Double
    private let resolveTotalBudgetSec: TimeInterval
    private let routeMemoryStore: TrackRouteMemoryStore

    private let lock = NSLock()
    private var runtimes: [String: LxJsRuntime] = [:]
    private var inFlightRuntimes: [String: LxJsRuntime] = [:]
    private var inFlightWaiterCounts: [String: Int] = [:]
    private var runtimeGenerations: [String: UInt64] = [:]
    private var platformCooldowns: [String: Date] = [:]
    private var sourcesSnapshot: [UserApiSource] = []
    private var hasCompletedInitialStoreLoad = false

    private struct ResolveCandidate: Sendable {
        let track: Track
        let source: UserApiSource
        let runtime: LxJsRuntime?
        let quality: AudioQuality
        let switchedPlatform: Bool
    }

    init(
        libraryStore: LibraryStore,
        session: URLSession,
        aggregator: MusicAggregator,
        networkAdvisor: NetworkQualityAdvisor,
        scriptUrlTimeoutSec: Double = UserApiManager.scriptUrlTimeoutSec,
        phaseBScriptUrlTimeoutSec: Double = UserApiManager.phaseBScriptUrlTimeoutSec,
        streamProbeTimeoutSec: Double = UserApiManager.streamProbeTimeoutSec,
        resolveTotalBudgetSec: TimeInterval = UserApiManager.resolveTotalBudgetSec,
        routeMemoryStore: TrackRouteMemoryStore? = nil
    ) {
        self.libraryStore = libraryStore
        self.session = session
        self.aggregator = aggregator
        self.networkAdvisor = networkAdvisor
        self.scriptUrlTimeoutSec = scriptUrlTimeoutSec
        self.phaseBScriptUrlTimeoutSec = phaseBScriptUrlTimeoutSec
        self.streamProbeTimeoutSec = streamProbeTimeoutSec
        self.resolveTotalBudgetSec = resolveTotalBudgetSec
        self.routeMemoryStore = routeMemoryStore ?? TrackRouteMemoryStore(
            baseDirectoryURL: TrackRouteMemoryStore.defaultBaseDirectoryURL()
        )

        let probeConfig = URLSessionConfiguration.ephemeral
        probeConfig.timeoutIntervalForRequest = streamProbeTimeoutSec
        probeConfig.timeoutIntervalForResource = streamProbeTimeoutSec + 0.5
        if let protocolClasses = session.configuration.protocolClasses, !protocolClasses.isEmpty {
            probeConfig.protocolClasses = protocolClasses
        }
        self.probeSession = URLSession(configuration: probeConfig)

        Task {
            await self.reloadAllFromStore()
            self.withLock { self.hasCompletedInitialStoreLoad = true }
        }
    }

    /// Waits briefly on cold launch so tapping Play on a restored track immediately after
    /// opening the app lets custom JS source runtimes finish initializing, capping primary
    /// wait once at least one enabled source is already `.ready`.
    func awaitInitialLoadIfNeeded(
        timeoutSec: Double = 4.5,
        preferredSourceId: String? = nil,
        primaryGraceSec: TimeInterval = initialReadyGraceSec
    ) async {
        let deadline = Date().addingTimeInterval(timeoutSec)
        var readyObservedAt: Date?
        while Date() < deadline && !Task.isCancelled {
            let (loaded, list) = withLock { (hasCompletedInitialStoreLoad, sourcesSnapshot) }
            if loaded {
                let enabled = list.filter(\.enabled).sorted { $0.priority < $1.priority }
                if enabled.isEmpty { break }
                let primary = preferredSourceId.flatMap { id in enabled.first(where: { $0.id == id }) } ?? enabled[0]
                let primarySettled = primary.status != .initializing
                let hasReady = enabled.contains { $0.status == .ready }
                let hasInitializing = enabled.contains { $0.status == .initializing }
                if hasReady && preferredSourceId == nil {
                    let firstReadyAt = readyObservedAt ?? Date()
                    readyObservedAt = firstReadyAt
                    if primarySettled || !hasInitializing || Date().timeIntervalSince(firstReadyAt) >= primaryGraceSec {
                        break
                    }
                } else if (primarySettled && hasReady) || !hasInitializing {
                    break
                }
            }
            try? await Task.sleep(nanoseconds: 60_000_000)
        }
    }

    /// Validates a downloaded custom source script while rejecting HTML/JSON error pages,
    /// JSON source bundles (including top-level JSON arrays), NUL bytes, and oversized payloads.
    static func isValidDownloadedScript(_ content: String?) -> Bool {
        guard let content, content.count >= 150 else { return false }
        guard !content.unicodeScalars.contains("\u{0000}") else { return false }
        guard content.utf8.count <= LxScriptParser.maxSingleScriptBytes else { return false }
        var cleaned = content
        if cleaned.unicodeScalars.first == "\u{FEFF}" {
            cleaned = String(cleaned.unicodeScalars.dropFirst())
        }
        let trimmed = cleaned.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, !trimmed.hasPrefix("<"), !trimmed.hasPrefix("{") else { return false }
        if trimmed.hasPrefix("[") {
            if case .notBundle = LxScriptParser.parseScriptBundle(content) {
                // Rare obfuscated JS starting with `[`
            } else {
                return false
            }
        }
        let lower = trimmed.lowercased()
        return lower.contains("lx") ||
            lower.contains("\\x6c\\x78") ||
            lower.contains("@name") ||
            lower.contains("globalthis")
    }

    static func isValidDownloadedPayload(_ content: String?) -> Bool {
        guard let content, !content.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return false }
        switch LxScriptParser.parseScriptBundle(content) {
        case .validBundle:
            return true
        case .invalidBundle:
            return false
        case .notBundle:
            return isValidDownloadedScript(content)
        }
    }

    /// Identifies transient script/HTTP timeout failures that should only enter short cooldown
    /// without permanently pruning the source-platform pair from Phase B serial recovery.
    static func isTransientTimeoutFailure(_ rawMessage: String?) -> Bool {
        let lower = (rawMessage ?? "").lowercased()
        guard !lower.isEmpty else { return false }
        return lower.contains("超时") ||
            lower.contains("timeout") ||
            lower.contains("timed out")
    }

    static func isNetworkTransportError(_ rawMessage: String?) -> Bool {
        let lower = (rawMessage ?? "").lowercased()
        guard !lower.isEmpty else { return false }
        return lower.contains("无法连接") ||
            lower.contains("连接失败") ||
            lower.contains("校验失败")
    }

    /// Distinguishes infrastructure/runtime failures from per-track/per-tier misses
    /// so FLAC -> 320k -> 128k fallback stays intact on healthy sources.
    static func isTransportOrRuntimeFailure(_ rawMessage: String?) -> Bool {
        let lower = (rawMessage ?? "").lowercased()
        guard !lower.isEmpty else { return false }
        return lower.contains("超时") ||
            lower.contains("timeout") ||
            lower.contains("timed out") ||
            lower.contains("无法连接") ||
            lower.contains("连接失败") ||
            lower.contains("校验失败") ||
            lower.contains("chain validation") ||
            lower.contains("certificate") ||
            lower.contains("获取服务器令牌失败") ||
            lower.contains("通道未登录") ||
            lower.contains("未登录或返回提示音频") ||
            lower.contains("运行异常") ||
            lower.contains("引擎") ||
            lower.contains("未正确注册") ||
            lower.contains("已卸载") ||
            lower.contains("已停用") ||
            lower.contains("已切换")
    }

    private func bumpGeneration(for id: String) -> UInt64 {
        let (next, oldInFlight): (UInt64, LxJsRuntime?) = withLock {
            let n = (runtimeGenerations[id] ?? 0) &+ 1
            runtimeGenerations[id] = n
            let inflight = inFlightRuntimes.removeValue(forKey: id)
            inFlightWaiterCounts.removeValue(forKey: id)
            return (n, inflight)
        }
        oldInFlight?.destroy()
        return next
    }

    private func currentGeneration(for id: String) -> UInt64 {
        withLock { runtimeGenerations[id] ?? 0 }
    }

    func reloadAllFromStore() async {
        let stored = await MainActor.run { libraryStore.loadSavedUserApis() }
        let initial: [UserApiSource] = stored.map { item in
            var copy = item
            copy.status = item.enabled ? .initializing : .idle
            copy.errorMessage = nil
            copy.latencyMs = nil
            return copy
        }

        await publishSources(initial)

        let validIds = Set(stored.filter(\.enabled).map(\.id))
        let obsoleteRuntimes: [LxJsRuntime] = withLock {
            var toDestroy: [LxJsRuntime] = []
            for key in Array(runtimes.keys) where !validIds.contains(key) {
                runtimeGenerations[key] = (runtimeGenerations[key] ?? 0) &+ 1
                if let inflight = inFlightRuntimes.removeValue(forKey: key) {
                    inFlightWaiterCounts.removeValue(forKey: key)
                    toDestroy.append(inflight)
                }
                if let rt = runtimes.removeValue(forKey: key) {
                    toDestroy.append(rt)
                }
            }
            return toDestroy
        }
        obsoleteRuntimes.forEach { $0.destroy() }

        for source in initial where source.enabled {
            Task { await self.startRuntime(for: source) }
        }
    }

    private func startRuntime(for source: UserApiSource) async {
        let gen = bumpGeneration(for: source.id)
        let old = withLock { runtimes.removeValue(forKey: source.id) }
        old?.destroy()

        guard let liveBefore = currentSources().first(where: { $0.id == source.id }), liveBefore.enabled else {
            return
        }

        await updateSourceState(id: source.id) { item in
            item.status = .initializing
            item.errorMessage = nil
            item.latencyMs = nil
        }

        let runtime = LxJsRuntime(session: session, source: liveBefore)
        let result = await runtime.initialize()

        if result.success {
            let (installed, displaced): (Bool, LxJsRuntime?) = withLock {
                guard runtimeGenerations[source.id] == gen,
                      let live = sourcesSnapshot.first(where: { $0.id == source.id }),
                      live.enabled else {
                    return (false, nil)
                }
                let old = runtimes.updateValue(runtime, forKey: source.id)
                return (true, old)
            }
            guard installed else {
                runtime.destroy()
                return
            }
            if let displaced, displaced !== runtime {
                displaced.destroy()
            }
            clearCooldowns(forSourceId: source.id)
            await updateSourceState(id: source.id, expectedGeneration: gen) { item in
                guard item.enabled else { return }
                item.status = .ready
                item.supportedPlatforms = result.supportedPlatforms
                item.latencyMs = nil
                item.errorMessage = nil
            }
        } else {
            runtime.destroy()
            let stillValid: Bool = withLock {
                runtimeGenerations[source.id] == gen &&
                    (sourcesSnapshot.first(where: { $0.id == source.id })?.enabled == true)
            }
            guard stillValid else { return }
            await updateSourceState(id: source.id, expectedGeneration: gen) { item in
                guard item.enabled else { return }
                item.status = .error
                item.errorMessage = LxJsRuntime.formatFriendlyError(result.errorMessage ?? "初始化失败")
                item.latencyMs = nil
            }
        }
    }

    func importFromUrl(_ urlString: String) async -> Result<UserApiSource, Error> {
        let cleanUrl = urlString.trimmingCharacters(in: .whitespacesAndNewlines)
        let lower = cleanUrl.lowercased()
        guard lower.hasPrefix("http://") || lower.hasPrefix("https://") else {
            return .failure(LxRuntimeError.message("请输入有效的 http:// 或 https:// 自定义源链接"))
        }
        guard let script = await downloadText(urlString: cleanUrl) else {
            return .failure(LxRuntimeError.message("无法下载该音源链接"))
        }
        guard Self.isValidDownloadedScript(script) else {
            return .failure(LxRuntimeError.message("下载内容不是有效的自定义源 JavaScript 脚本"))
        }
        return await importRawScript(script, sourceUrl: cleanUrl)
    }

    func importFromUrlPayload(_ urlString: String) async -> Result<SourceImportBatchResult, Error> {
        let cleanUrl = urlString.trimmingCharacters(in: .whitespacesAndNewlines)
        let lower = cleanUrl.lowercased()
        guard lower.hasPrefix("http://") || lower.hasPrefix("https://") else {
            return .failure(LxRuntimeError.message("请输入有效的 http:// 或 https:// 自定义源链接"))
        }
        guard let content = await downloadText(urlString: cleanUrl) else {
            return .failure(LxRuntimeError.message("无法下载该音源链接"))
        }
        switch LxScriptParser.parseScriptBundle(content) {
        case .validBundle(let entries, let skippedCount):
            return await importParsedBundle(entries: entries, skippedCount: skippedCount)
        case .invalidBundle(let reason):
            return .failure(LxRuntimeError.message(reason))
        case .notBundle:
            guard Self.isValidDownloadedScript(content) else {
                return .failure(LxRuntimeError.message("下载内容不是有效的自定义源 JavaScript 脚本或音源包"))
            }
            let singleRes = await importRawScript(content, sourceUrl: cleanUrl)
            return singleRes.map { SourceImportBatchResult(imported: [$0], skippedCount: 0) }
        }
    }

    private func downloadText(urlString: String) async -> String? {
        guard let url = LxJsRuntime.parseLenientURL(urlString) else { return nil }
        var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 12)
        req.setValue("LXPure/1.1", forHTTPHeaderField: "User-Agent")
        guard let (data, resp) = try? await session.data(for: req),
              let httpResp = resp as? HTTPURLResponse,
              (200..<300).contains(httpResp.statusCode),
              data.count <= Self.maxScriptDownloadBytes,
              let text = String(data: data, encoding: .utf8),
              !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            return nil
        }
        return text
    }

    private func importParsedBundle(
        entries: [BundledScriptEntry],
        skippedCount: Int
    ) async -> Result<SourceImportBatchResult, Error> {
        var orderedIds: [String] = []
        var dedupedById: [String: (ParsedScriptMeta, String, String?)] = [:]
        for entry in entries {
            let meta = LxScriptParser.parse(entry.script, fallbackName: entry.fallbackName)
            if dedupedById[meta.id] == nil {
                orderedIds.append(meta.id)
            }
            let prevUrl = dedupedById[meta.id]?.2
            dedupedById[meta.id] = (meta, entry.script, entry.sourceUrl ?? prevUrl)
        }

        let orderedParsed: [(ParsedScriptMeta, String, String?)] = orderedIds.compactMap { dedupedById[$0] }
        let (importedModels, displacedInFlight): ([UserApiSource], [LxJsRuntime]) = await MainActor.run {
            var existing = libraryStore.loadSavedUserApis()
            var nextPriority = (existing.map(\.priority).max() ?? -1) + 1
            var builtList: [UserApiSource] = []
            for (meta, normalizedScript, entrySourceUrl) in orderedParsed {
                let existingIdx = existing.firstIndex { $0.id == meta.id }
                let priority: Int
                if let idx = existingIdx {
                    priority = existing[idx].priority
                } else {
                    priority = nextPriority
                    nextPriority += 1
                }
                // Preserve existing single-script URL or per-entry backup URL; never bind a bundle's own download URL
                let mergedSourceUrl = existingIdx.flatMap { existing[$0].sourceUrl } ?? entrySourceUrl
                let built = UserApiSource(
                    id: meta.id,
                    name: meta.name,
                    description: meta.description,
                    version: meta.version,
                    author: meta.author,
                    homepage: meta.homepage,
                    script: normalizedScript,
                    sourceUrl: mergedSourceUrl,
                    enabled: true,
                    priority: priority,
                    status: .initializing
                )
                if let idx = existingIdx {
                    existing[idx] = built
                } else {
                    existing.append(built)
                }
                builtList.append(built)
            }
            libraryStore.saveUserApis(existing)

            // Atomically bump generations and update snapshot on MainActor so concurrent movePriorityUp cannot clobber priorities
            let (publishedCopy, oldInFlights): ([UserApiSource], [LxJsRuntime]) = self.withLock {
                var displaced: [LxJsRuntime] = []
                for model in builtList {
                    self.runtimeGenerations[model.id] = (self.runtimeGenerations[model.id] ?? 0) &+ 1
                    if let inflight = self.inFlightRuntimes.removeValue(forKey: model.id) {
                        self.inFlightWaiterCounts.removeValue(forKey: model.id)
                        displaced.append(inflight)
                    }
                }
                var copy = self.sourcesSnapshot
                for model in builtList {
                    if let idx = copy.firstIndex(where: { $0.id == model.id }) {
                        copy[idx] = model
                    } else {
                        copy.append(model)
                    }
                }
                copy.sort { $0.priority < $1.priority }
                self.sourcesSnapshot = copy
                return (copy, displaced)
            }
            self.sources = publishedCopy
            return (builtList, oldInFlights)
        }

        displacedInFlight.forEach { $0.destroy() }
        for model in importedModels {
            Task { await self.startRuntime(for: model) }
        }
        return .success(SourceImportBatchResult(imported: importedModels, skippedCount: skippedCount))
    }

    func importRawPayload(
        _ rawContent: String,
        sourceUrl: String? = nil,
        fallbackName: String = "自定义音源"
    ) async -> Result<SourceImportBatchResult, Error> {
        guard !rawContent.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            return .failure(LxRuntimeError.message("脚本内容为空"))
        }
        guard !rawContent.unicodeScalars.contains("\u{0000}") else {
            return .failure(LxRuntimeError.message("文件包含二进制内容，不是有效的 JS 音源脚本或音源包"))
        }

        switch LxScriptParser.parseScriptBundle(rawContent) {
        case .notBundle:
            let singleRes = await importRawScript(rawContent, sourceUrl: sourceUrl, fallbackName: fallbackName)
            return singleRes.map { SourceImportBatchResult(imported: [$0], skippedCount: 0) }
        case .invalidBundle(let message):
            return .failure(LxRuntimeError.message(message))
        case .validBundle(let entries, let skippedCount):
            return await importParsedBundle(entries: entries, skippedCount: skippedCount)
        }
    }

    func importRawScript(
        _ script: String,
        sourceUrl: String? = nil,
        fallbackName: String = "自定义音源"
    ) async -> Result<UserApiSource, Error> {
        let normalizedScript = LxScriptParser.normalizeScript(script)
        guard !normalizedScript.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            return .failure(LxRuntimeError.message("脚本内容为空"))
        }
        guard !normalizedScript.unicodeScalars.contains("\u{0000}") else {
            return .failure(LxRuntimeError.message("文件包含二进制内容，不是有效的 JS 音源脚本"))
        }
        guard normalizedScript.utf8.count <= LxScriptParser.maxSingleScriptBytes else {
            return .failure(LxRuntimeError.message("脚本体积过大（上限 1 MB），请导入标准 JS 音源文件"))
        }

        let meta = LxScriptParser.parse(normalizedScript, fallbackName: fallbackName)
        let (model, displacedInFlight): (UserApiSource, LxJsRuntime?) = await MainActor.run {
            var existing = libraryStore.loadSavedUserApis()
            let existingIdx = existing.firstIndex { $0.id == meta.id }
            let priority = existingIdx.map { existing[$0].priority }
                ?? ((existing.map(\.priority).max() ?? -1) + 1)
            let mergedSourceUrl = sourceUrl ?? existingIdx.flatMap { existing[$0].sourceUrl }

            let built = UserApiSource(
                id: meta.id,
                name: meta.name,
                description: meta.description,
                version: meta.version,
                author: meta.author,
                homepage: meta.homepage,
                script: normalizedScript,
                sourceUrl: mergedSourceUrl,
                enabled: true,
                priority: priority,
                status: .initializing
            )

            if let idx = existingIdx {
                existing[idx] = built
            } else {
                existing.append(built)
            }
            libraryStore.saveUserApis(existing)

            // Atomically bump generation & update snapshot on MainActor alongside persistence
            let (publishedCopy, oldInFlight): ([UserApiSource], LxJsRuntime?) = self.withLock {
                self.runtimeGenerations[built.id] = (self.runtimeGenerations[built.id] ?? 0) &+ 1
                let inflight = self.inFlightRuntimes.removeValue(forKey: built.id)
                self.inFlightWaiterCounts.removeValue(forKey: built.id)
                var copy = self.sourcesSnapshot
                if let idx = copy.firstIndex(where: { $0.id == built.id }) {
                    copy[idx] = built
                } else {
                    copy.append(built)
                }
                copy.sort { $0.priority < $1.priority }
                self.sourcesSnapshot = copy
                return (copy, inflight)
            }
            self.sources = publishedCopy
            return (built, oldInFlight)
        }

        displacedInFlight?.destroy()
        Task { await self.startRuntime(for: model) }
        return .success(model)
    }

    func toggleEnabled(id: String, enabled: Bool) async {
        _ = bumpGeneration(for: id)
        await MainActor.run {
            var saved = libraryStore.loadSavedUserApis()
            if let idx = saved.firstIndex(where: { $0.id == id }) {
                saved[idx].enabled = enabled
                libraryStore.saveUserApis(saved)
            }
        }

        if !enabled {
            let old = withLock { runtimes.removeValue(forKey: id) }
            old?.destroy()
            clearCooldowns(forSourceId: id)
            routeMemoryStore.removeBySourceId(id)
            await updateSourceState(id: id) { item in
                item.enabled = false
                item.status = .idle
                item.errorMessage = nil
                item.latencyMs = nil
            }
        } else {
            clearCooldowns(forSourceId: id)
            await updateSourceState(id: id) { item in
                item.enabled = true
                item.status = .initializing
                item.errorMessage = nil
                item.latencyMs = nil
            }
            if let target = currentSources().first(where: { $0.id == id }) {
                Task { await self.startRuntime(for: target) }
            }
        }
    }

    func removeSource(id: String) async {
        _ = bumpGeneration(for: id)
        let old = withLock { runtimes.removeValue(forKey: id) }
        old?.destroy()
        clearCooldowns(forSourceId: id)
        routeMemoryStore.removeBySourceId(id)

        await MainActor.run {
            var saved = libraryStore.loadSavedUserApis()
            saved.removeAll { $0.id == id }
            for idx in saved.indices { saved[idx].priority = idx }
            libraryStore.saveUserApis(saved)
        }

        withLock {
            sourcesSnapshot.removeAll { $0.id == id }
            for idx in sourcesSnapshot.indices { sourcesSnapshot[idx].priority = idx }
        }
        await publishCurrentSnapshot()
    }

    func movePriorityUp(id: String) async {
        let didReorder: Bool = await MainActor.run {
            var saved = libraryStore.loadSavedUserApis()
            guard let idx = saved.firstIndex(where: { $0.id == id }), idx > 0 else { return false }
            let item = saved.remove(at: idx)
            saved.insert(item, at: idx - 1)
            var map: [String: Int] = [:]
            for i in saved.indices {
                saved[i].priority = i
                map[saved[i].id] = i
            }
            libraryStore.saveUserApis(saved)
            let updatedSnapshot: [UserApiSource] = self.withLock {
                for i in self.sourcesSnapshot.indices {
                    if let p = map[self.sourcesSnapshot[i].id] {
                        self.sourcesSnapshot[i].priority = p
                    }
                }
                self.sourcesSnapshot.sort { $0.priority < $1.priority }
                return self.sourcesSnapshot
            }
            self.sources = updatedSnapshot
            return true
        }
        guard didReorder else { return }
        clearCooldowns(forSourceId: id)
    }

    func updateSingleSource(id: String) async -> SourceUpdateResult {
        guard let current = currentSources().first(where: { $0.id == id }) else {
            return SourceUpdateResult(
                sourceName: "未知音源", oldVersion: "", newVersion: "",
                updated: false, alreadyLatest: false, errorMessage: "未找到该音源"
            )
        }

        let candidateUrls = SourceUrlUtils.buildUpdateCandidateUrls(current.sourceUrl)
        guard !candidateUrls.isEmpty else {
            return SourceUpdateResult(
                sourceName: current.name, oldVersion: current.version, newVersion: current.version,
                updated: false, alreadyLatest: false, errorMessage: "该本地脚本未绑定在线更新链接"
            )
        }

        var fetchedScript: String?
        var usedUrl: String?
        for url in candidateUrls {
            if Task.isCancelled { break }
            if let content = await downloadText(urlString: url), Self.isValidDownloadedScript(content) {
                fetchedScript = LxScriptParser.normalizeScript(content)
                usedUrl = url
                break
            }
        }

        guard let fetchedScript else {
            return SourceUpdateResult(
                sourceName: current.name, oldVersion: current.version, newVersion: current.version,
                updated: false, alreadyLatest: false, errorMessage: "拉取最新脚本失败，请检查网络后重试"
            )
        }

        let parsed = LxScriptParser.parse(fetchedScript, fallbackName: current.name)
        let newHash = LxCrypto.md5Hex(fetchedScript.trimmingCharacters(in: .whitespacesAndNewlines))

        // Atomically merge onto live persisted record inside a single MainActor.run block
        // so concurrent updateAllSources() saves never clobber one another or resurrect deleted sources.
        enum MergeOutcome: Sendable {
            case deleted
            case alreadyLatest(live: UserApiSource)
            case updated(live: UserApiSource, oldVersion: String)
        }

        let resolvedUsedUrl = usedUrl
        let outcome: MergeOutcome = await MainActor.run {
            var saved = libraryStore.loadSavedUserApis()
            guard let idx = saved.firstIndex(where: { $0.id == id }) else {
                return .deleted
            }
            let live = saved[idx]
            let oldHash = LxCrypto.md5Hex(
                LxScriptParser.normalizeScript(live.script).trimmingCharacters(in: .whitespacesAndNewlines)
            )
            if oldHash == newHash {
                return .alreadyLatest(live: live)
            }
            var merged = live
            merged.name = parsed.name
            merged.description = parsed.description.isEmpty ? live.description : parsed.description
            merged.version = parsed.version
            merged.author = parsed.author
            merged.homepage = parsed.homepage.isEmpty ? live.homepage : parsed.homepage
            merged.script = fetchedScript
            merged.sourceUrl = resolvedUsedUrl ?? live.sourceUrl
            saved[idx] = merged
            libraryStore.saveUserApis(saved)
            return .updated(live: merged, oldVersion: live.version)
        }

        switch outcome {
        case .deleted:
            return SourceUpdateResult(
                sourceName: current.name, oldVersion: current.version, newVersion: current.version,
                updated: false, alreadyLatest: false, errorMessage: "该音源已被删除"
            )

        case .alreadyLatest(let live):
            let liveMem = currentSources().first(where: { $0.id == id })
            if live.enabled && liveMem?.status == .error {
                await startRuntime(for: live)
            }
            return SourceUpdateResult(
                sourceName: live.name, oldVersion: live.version, newVersion: parsed.version,
                updated: false, alreadyLatest: true, errorMessage: nil
            )

        case .updated(let merged, let oldVersion):
            await updateSourceState(id: id) { item in
                item.name = merged.name
                item.description = merged.description
                item.version = merged.version
                item.author = merged.author
                item.homepage = merged.homepage
                item.script = merged.script
                item.sourceUrl = merged.sourceUrl
            }
            if merged.enabled {
                await startRuntime(for: merged)
            }
            return SourceUpdateResult(
                sourceName: merged.name,
                oldVersion: oldVersion,
                newVersion: merged.version,
                updated: true,
                alreadyLatest: false,
                errorMessage: nil
            )
        }
    }

    func updateAllSources() async -> BatchUpdateSummary {
        let list = currentSources()
        let results: [SourceUpdateResult?] = await withTaskGroup(of: SourceUpdateResult?.self) { group in
            for src in list {
                group.addTask {
                    let urls = SourceUrlUtils.buildUpdateCandidateUrls(src.sourceUrl)
                    if urls.isEmpty { return nil }
                    return await self.updateSingleSource(id: src.id)
                }
            }
            var arr: [SourceUpdateResult?] = []
            for await r in group { arr.append(r) }
            return arr
        }

        var updatedNames: [String] = []
        var latestCount = 0
        var failedCount = 0
        var skippedLocal = 0

        for res in results {
            guard let res else {
                skippedLocal += 1
                continue
            }
            if res.updated {
                updatedNames.append("\(res.sourceName) \(LxScriptParser.formatVersionBadge(res.newVersion))")
            } else if res.alreadyLatest {
                latestCount += 1
            } else {
                failedCount += 1
            }
        }

        return BatchUpdateSummary(
            updatedNames: updatedNames,
            latestCount: latestCount,
            failedCount: failedCount,
            skippedLocalCount: skippedLocal
        )
    }

    func testSourceHealth(id: String) async -> Result<Int64, Error> {
        guard let source = currentSources().first(where: { $0.id == id }) else {
            return .failure(LxRuntimeError.message("音源不存在"))
        }
        guard source.enabled else {
            return .failure(LxRuntimeError.message("请先启用该音源后再测速"))
        }

        var activeRuntime = withLock { runtimes[id] }
        if activeRuntime == nil {
            await startRuntime(for: source)
            activeRuntime = withLock { runtimes[id] }
        }
        guard let runtime = activeRuntime else {
            let errMsg = currentSources().first(where: { $0.id == id })?.errorMessage ?? "音源初始化失败"
            return .failure(LxRuntimeError.message(errMsg))
        }
        let runtimeGen = currentGeneration(for: id)

        let currentMeta = currentSources().first(where: { $0.id == id })
        var seenPlatforms = Set<MusicSource>()
        let platformOrder = (currentMeta?.supportedPlatforms.keys.compactMap { code -> MusicSource? in
            let lower = code.lowercased()
            guard Self.searchablePlatformCodes.contains(lower),
                  let parsed = MusicSource(rawValue: lower) else { return nil }
            return seenPlatforms.insert(parsed).inserted ? parsed : nil
        } ?? [])
            .sorted { lhs, rhs in
                let rank: (MusicSource) -> Int = {
                    switch $0 {
                    case .kw: return 4
                    case .kg: return 3
                    case .tx: return 2
                    case .wy: return 1
                    default: return 0
                    }
                }
                return rank(lhs) > rank(rhs)
            }
        guard !platformOrder.isEmpty else {
            let msg = "音源未声明可用音乐平台"
            await updateSourceState(id: id, expectedGeneration: runtimeGen) {
                guard $0.enabled else { return }
                $0.status = .error
                $0.latencyMs = nil
                $0.errorMessage = msg
            }
            return .failure(LxRuntimeError.message(msg))
        }

        var lastFriendlyError: String?
        var testedAnyTrack = false

        for platform in platformOrder {
            if Task.isCancelled { return .failure(CancellationError()) }
            var probeTrack: Track?
            for query in Self.healthProbeQueries {
                if Task.isCancelled { return .failure(CancellationError()) }
                if let found = await aggregator.searchSinglePlatform(source: platform, query: query, page: 1, limit: 3).first {
                    probeTrack = found
                    break
                }
            }
            guard let probeTrack else { continue }
            testedAnyTrack = true

            let start = Date()
            let probeRes = await runtime.requestMusicUrl(track: probeTrack, quality: .q128k, timeoutSeconds: 6.0)
            if Task.isCancelled { return .failure(CancellationError()) }
            let elapsed = max(Int64(Date().timeIntervalSince(start) * 1000.0), 1)

            if case .success(let url) = probeRes,
               await verifyPlayableAudioUrl(url, expectedDurationMs: probeTrack.durationMs) {
                if currentGeneration(for: id) == runtimeGen {
                    clearCooldowns(forSourceId: id)
                    await updateSourceState(id: id, expectedGeneration: runtimeGen) {
                        guard $0.enabled else { return }
                        $0.latencyMs = elapsed
                        $0.status = .ready
                        $0.errorMessage = nil
                    }
                }
                return .success(elapsed)
            } else {
                if Task.isCancelled { return .failure(CancellationError()) }
                let rawErr: String
                if case .failure(let err) = probeRes {
                    rawErr = err.localizedDescription
                } else {
                    rawErr = "返回链接不可播放"
                }
                lastFriendlyError = LxJsRuntime.formatFriendlyError(rawErr)
                if currentGeneration(for: id) == runtimeGen {
                    markCooldown(sourceId: id, platformCode: probeTrack.source.code)
                }
            }
        }

        guard !Task.isCancelled else { return .failure(CancellationError()) }
        let finalMsg = !testedAnyTrack
            ? "测试曲目检索失败，请检查网络"
            : (lastFriendlyError ?? "当前各平台测试曲目均未返回可播链接")
        // Keep an initialized runtime .ready so a temporary health-probe miss never bricks playback;
        // surface a soft warning message on the card instead.
        await updateSourceState(id: id, expectedGeneration: runtimeGen) {
            guard $0.enabled else { return }
            $0.status = .ready
            $0.latencyMs = nil
            $0.errorMessage = "测速未通过：\(finalMsg)"
        }
        return .failure(LxRuntimeError.message(finalMsg))
    }

    func resolveStream(
        track: Track,
        preferredQuality: AudioQuality,
        allowCrossPlatformFallback: Bool = true,
        preferredSourceId: String? = nil,
        strictSourceLock: Bool = false,
        excludedSourceIds: Set<String> = [],
        excludedTrackIds: Set<String> = [],
        excludedSourcePlatforms: Set<String> = [],
        excludedSourceTracks: Set<String> = []
    ) async -> Result<ResolvedStream, Error> {
        let trimmedPreferredId = preferredSourceId?.trimmingCharacters(in: .whitespacesAndNewlines)
        if strictSourceLock && (trimmedPreferredId == nil || trimmedPreferredId?.isEmpty == true) {
            return .failure(LxRuntimeError.message("未指定有效音源"))
        }
        let effectivePreferredId = (trimmedPreferredId?.isEmpty == false) ? trimmedPreferredId : nil

        await awaitInitialLoadIfNeeded(preferredSourceId: effectivePreferredId)
        if Task.isCancelled { return .failure(CancellationError()) }

        let deadline = Date().addingTimeInterval(resolveTotalBudgetSec)
        let allSources = currentSources()
        let lockedTargetSource: UserApiSource? = strictSourceLock
            ? effectivePreferredId.flatMap { targetId in allSources.first(where: { $0.id == targetId }) }
            : nil

        let readySources: [UserApiSource]
        if strictSourceLock, let lockedId = effectivePreferredId {
            readySources = allSources.filter {
                $0.id == lockedId && $0.enabled && $0.status == .ready && !excludedSourceIds.contains($0.id)
            }
        } else {
            readySources = allSources
                .filter { $0.enabled && $0.status == .ready && !excludedSourceIds.contains($0.id) }
                .sorted { lhs, rhs in
                    let lp = (lhs.id == effectivePreferredId) ? 0 : 1
                    let rp = (rhs.id == effectivePreferredId) ? 0 : 1
                    if lp != rp { return lp < rp }
                    return lhs.priority < rhs.priority
                }
        }

        guard !readySources.isEmpty else {
            if strictSourceLock {
                if let lockedTargetSource {
                    return .failure(LxRuntimeError.message(
                        "「\(lockedTargetSource.name)」当前未就绪或已停用，无法切换"
                    ))
                }
                return .failure(LxRuntimeError.message("指定音源不存在或已移除"))
            }
            let msg: String
            if !excludedSourceIds.isEmpty {
                msg = "所有已启用音源均无法播放《\(track.title)》"
            } else if !allSources.isEmpty {
                msg = "当前无可用自定义音源，请检查音源状态或重新测速启用"
            } else {
                msg = "尚未导入自定义音源，点击前往导入 .js 自定义源"
            }
            return .failure(LxRuntimeError.message(msg))
        }

        let trackPlatformCode = track.source.code.lowercased()
        let hasReadyForTrackPlatform = readySources.contains {
            $0.supportedPlatforms[trackPlatformCode] != nil
        }
        if !hasReadyForTrackPlatform && !allowCrossPlatformFallback {
            if strictSourceLock, let lockedTargetSource {
                return .failure(LxRuntimeError.message(
                    "「\(lockedTargetSource.name)」暂不支持\(track.source.displayName)，可开启跨平台兜底或点自动换源重试"
                ))
            }
            return .failure(LxRuntimeError.message(
                "当前自定义音源不支持\(track.source.displayName)，请在设置开启「无感自动换源兜底」或导入支持\(track.source.displayName)的音源"
            ))
        }

        let prunedPlatformsBox = PrunedSetBox(initial: excludedSourcePlatforms)
        let prunedTracksBox = PrunedSetBox(initial: excludedSourceTracks)
        let missCounterBox = MissCounterBox()
        let platformTimeoutCounts = MissCounterBox()
        let failureBreakdown = FailureBreakdownBox()
        let timedOutFallbackBox = TimedOutFallbackBox()
        let mismatchedFallbackBox = TimedOutFallbackBox()

        var attemptedTrackIds = excludedTrackIds
        let attachedAlts: [Track]
        if allowCrossPlatformFallback {
            let unexcludedAlts = track.alternates.filter { !excludedTrackIds.contains($0.id) }
            let platformFilteredAlts: [Track]
            if strictSourceLock, let lockedTargetSource {
                platformFilteredAlts = unexcludedAlts.filter {
                    lockedTargetSource.supportedPlatforms[$0.source.code.lowercased()] != nil
                }
            } else {
                platformFilteredAlts = unexcludedAlts
            }
            attachedAlts = platformFilteredAlts.sorted {
                MusicAggregator.platformPriority($0.source) > MusicAggregator.platformPriority($1.source)
            }
        } else {
            attachedAlts = []
        }
        var matchedCrossPlatformCount = attachedAlts.count

        // Stage 0: Lightweight Track Route Memory fast-path (prioritizes the last verified winning
        // `(resolvedTrack, sourceId)` before Phase A when no explicit source lock/preference is active).
        if !strictSourceLock && effectivePreferredId == nil && Date() < deadline,
           let hint = routeMemoryStore.get(trackId: track.id),
           let hintSource = readySources.first(where: { $0.id == hint.sourceId }) {
            let hintTrack = hint.resolvedTrack
            let hintSwitchedPlatform = (hintTrack.source != track.source)
            let hintPlatformCode = hintTrack.source.code.lowercased()
            let hintPlatKey = Self.sourcePlatformKey(sourceId: hintSource.id, platformCode: hintPlatformCode)
            let hintTrackKey = Self.sourceTrackKey(sourceId: hintSource.id, trackId: hintTrack.id)
            let hintEligible =
                !excludedTrackIds.contains(hintTrack.id) &&
                (!hintSwitchedPlatform || allowCrossPlatformFallback) &&
                hintSource.supportedPlatforms[hintPlatformCode] != nil &&
                !prunedPlatformsBox.contains(hintPlatKey) &&
                !isInCooldown(key: hintPlatKey) &&
                !prunedTracksBox.contains(hintTrackKey) &&
                (hintTrack.id == track.id || MusicAggregator.isTrackMatch(track, hintTrack, maxDurationDiffMs: 12_000))

            if hintEligible {
                let stage0Breakdown = FailureBreakdownBox()
                let fastDeadline = min(deadline, Date().addingTimeInterval(Self.routeHintFastPathBudgetSec))
                if let resolved = await tryResolveTracks(
                    tracks: [hintTrack],
                    preferredQuality: preferredQuality,
                    sources: [hintSource],
                    switchedPlatform: hintSwitchedPlatform,
                    preferredSourceId: nil,
                    strictSourceLock: false,
                    prunedPlatformsBox: prunedPlatformsBox,
                    prunedTracksBox: prunedTracksBox,
                    missCounterBox: missCounterBox,
                    platformTimeoutCounts: platformTimeoutCounts,
                    failureBreakdown: stage0Breakdown,
                    timedOutFallbackBox: timedOutFallbackBox,
                    mismatchedFallbackBox: mismatchedFallbackBox,
                    includeCooling: false,
                    deadline: fastDeadline
                ) {
                    recordRouteHintIfVerified(originalTrack: track, resolved: resolved)
                    return .success(resolved)
                }
                if Task.isCancelled { return .failure(CancellationError()) }

                let supportedHintQualities = hintSource.supportedPlatforms[hintPlatformCode] ?? []
                let hintSupports128k = supportedHintQualities.isEmpty ||
                    supportedHintQualities.contains(AudioQuality.q128k.lxType)
                let stage0Snap = stage0Breakdown.snapshot()
                let hintExhausted =
                    prunedTracksBox.contains(hintTrackKey) ||
                    (prunedPlatformsBox.contains(hintPlatKey) && stage0Snap.timeoutOrNetworkFailureCount == 0) ||
                    (!hintSupports128k &&
                        stage0Snap.explicitResourceMissCount > 0 &&
                        stage0Snap.timeoutOrNetworkFailureCount == 0 &&
                        Date().addingTimeInterval(0.30) < fastDeadline)
                if hintExhausted {
                    // Evict stale hint and prune the exact dead (source, track) combo so Phase A skips it.
                    routeMemoryStore.remove(trackId: track.id)
                    prunedTracksBox.insert(hintTrackKey)
                } else if stage0Snap.timeoutOrNetworkFailureCount > 0 {
                    failureBreakdown.recordTimeoutOrNetworkFailure()
                }
            }
        }
        if Task.isCancelled { return .failure(CancellationError()) }

        // Precompute cross-platform search scope once so background pre-search and sequential fallback share it.
        let initialTriedCodes = Set(([track] + attachedAlts).map { $0.source.code.lowercased() })
        let searchableSupported = Set(
            readySources
                .flatMap { $0.supportedPlatforms.keys }
                .map { $0.lowercased() }
                .filter { Self.searchablePlatformCodes.contains($0) }
        )
        let remainingPlatformCodes = searchableSupported.subtracting(initialTriedCodes)
        let searchPlatformCodes = remainingPlatformCodes.isEmpty ? searchableSupported : remainingPlatformCodes

        let prefetchBox = CrossPlatformPrefetchBox()
        defer {
            failureBreakdown.setOnExplicitMiss(nil)
            prefetchBox.cancel()
        }

        // Phase A: Healthy (non-cooling) sources — Primary (with Smart Hedged Cross-Platform Relay) -> Attached Alts
        let primaryPhaseADeadline: Date
        if allowCrossPlatformFallback && !strictSourceLock {
            primaryPhaseADeadline = min(
                deadline,
                max(Date().addingTimeInterval(4.0), deadline.addingTimeInterval(-Self.crossPlatformReserveSec))
            )
        } else {
            primaryPhaseADeadline = deadline
        }

        var hedgedTracks: [Track] = []
        if !excludedTrackIds.contains(track.id) && (!strictSourceLock || hasReadyForTrackPlatform) {
            attemptedTrackIds.insert(track.id)
            let canRunSmartHedge =
                allowCrossPlatformFallback &&
                !strictSourceLock &&
                hasReadyForTrackPlatform &&
                Date() < deadline

            if canRunSmartHedge {
                // Lazily trigger lightweight cross-platform pre-search upon the 1st explicit Phase A miss so
                // normal healthy plays and pure weak-network timeouts (explicitMisses == 0) send 0 search requests,
                // while dead primaries finish pre-searching well before the 2.2s Smart Hedge triggers.
                if !remainingPlatformCodes.isEmpty {
                    failureBreakdown.setOnExplicitMiss { [weak self] in
                        guard let self else { return }
                        _ = prefetchBox.startOrGet { [weak self] in
                            guard let self else { return [Track]() }
                            let budget = min(3.5, max(deadline.timeIntervalSinceNow, 0.5))
                            return await Self.withTimeoutOrNil(seconds: budget) {
                                await self.aggregator.findAlternativeTracks(
                                    for: track,
                                    allowedPlatformCodes: searchPlatformCodes
                                )
                            } ?? [Track]()
                        }
                    }
                }

                let phaseAStart = Date()
                let raceState = HedgedRaceStateBox()
                let hedgedTracksBox = TrackListBox()

                let hedgedWinner: ResolvedStream? = await withTaskCancellationHandler {
                    await withTaskGroup(of: HedgedRaceOutcome.self) { group in
                        group.addTask { [weak self] in
                            guard let self else {
                                let running = raceState.markPrimaryFinished()
                                return .primary(nil, hedgeAlreadyRunning: running)
                            }
                            let res = await self.tryResolveTracks(
                                tracks: [track],
                                preferredQuality: preferredQuality,
                                sources: readySources,
                                switchedPlatform: false,
                                preferredSourceId: effectivePreferredId,
                                strictSourceLock: false,
                                prunedPlatformsBox: prunedPlatformsBox,
                                prunedTracksBox: prunedTracksBox,
                                missCounterBox: missCounterBox,
                                platformTimeoutCounts: platformTimeoutCounts,
                                failureBreakdown: failureBreakdown,
                                timedOutFallbackBox: timedOutFallbackBox,
                                mismatchedFallbackBox: mismatchedFallbackBox,
                                includeCooling: false,
                                deadline: primaryPhaseADeadline
                            )
                            let running = raceState.markPrimaryFinished()
                            return .primary(res, hedgeAlreadyRunning: running)
                        }

                        group.addTask { [weak self] in
                            guard let self else { return .hedge(nil) }
                            while !Task.isCancelled && !raceState.isPrimaryFinished && Date() < deadline {
                                let elapsed = Date().timeIntervalSince(phaseAStart)
                                let misses = failureBreakdown.snapshot().explicitResourceMissCount
                                if elapsed >= Self.crossPlatformHedgeDelaySec &&
                                    misses >= Self.crossPlatformHedgeMinExplicitMisses {
                                    break
                                }
                                try? await Task.sleep(nanoseconds: 100_000_000)
                            }
                            if Task.isCancelled || Date() >= deadline {
                                return .hedge(nil)
                            }
                            let elapsed = Date().timeIntervalSince(phaseAStart)
                            let misses = failureBreakdown.snapshot().explicitResourceMissCount
                            guard elapsed >= Self.crossPlatformHedgeDelaySec,
                                  misses >= Self.crossPlatformHedgeMinExplicitMisses,
                                  raceState.tryBeginHedge() else {
                                return .hedge(nil)
                            }

                            let prefetchedAlts: [Track]
                            if !attachedAlts.isEmpty {
                                // Cap waiting on slow dynamic pre-search to 250ms when attached alternates are
                                // already in memory, keeping any in-flight prefetch reusable for dynamicCandidates.
                                if let completed = prefetchBox.completedResult() {
                                    prefetchedAlts = completed
                                } else if prefetchBox.activeTask() != nil {
                                    let waitCap = min(deadline, Date().addingTimeInterval(0.25))
                                    while !Task.isCancelled &&
                                        Date() < waitCap &&
                                        prefetchBox.completedResult() == nil {
                                        try? await Task.sleep(nanoseconds: 50_000_000)
                                    }
                                    prefetchedAlts = prefetchBox.completedResult() ?? []
                                } else {
                                    prefetchedAlts = []
                                }
                            } else if let activePrefetch = prefetchBox.activeTask() {
                                prefetchedAlts = await activePrefetch.value
                            } else if !remainingPlatformCodes.isEmpty {
                                let started = prefetchBox.startOrGet { [weak self] in
                                    guard let self else { return [Track]() }
                                    let budget = min(3.5, max(deadline.timeIntervalSinceNow, 0.5))
                                    return await Self.withTimeoutOrNil(seconds: budget) {
                                        await self.aggregator.findAlternativeTracks(
                                            for: track,
                                            allowedPlatformCodes: searchPlatformCodes
                                        )
                                    } ?? [Track]()
                                }
                                if let started {
                                    prefetchedAlts = await started.value
                                } else {
                                    prefetchedAlts = []
                                }
                            } else {
                                prefetchedAlts = []
                            }
                            if Task.isCancelled || Date() >= deadline {
                                return .hedge(nil)
                            }

                            var seenSources = Set<MusicSource>()
                            let hedgeCandidates = Array(
                                (attachedAlts + prefetchedAlts)
                                    .filter { cand in
                                        !excludedTrackIds.contains(cand.id) &&
                                            cand.id != track.id &&
                                            seenSources.insert(cand.source).inserted
                                    }
                                    .prefix(3)
                            )
                            guard !hedgeCandidates.isEmpty else {
                                return .hedge(nil)
                            }
                            hedgedTracksBox.append(contentsOf: hedgeCandidates)
                            let res = await self.tryResolveTracks(
                                tracks: hedgeCandidates,
                                preferredQuality: preferredQuality,
                                sources: readySources,
                                switchedPlatform: true,
                                preferredSourceId: effectivePreferredId,
                                strictSourceLock: false,
                                prunedPlatformsBox: prunedPlatformsBox,
                                prunedTracksBox: prunedTracksBox,
                                missCounterBox: missCounterBox,
                                platformTimeoutCounts: platformTimeoutCounts,
                                failureBreakdown: failureBreakdown,
                                timedOutFallbackBox: timedOutFallbackBox,
                                mismatchedFallbackBox: mismatchedFallbackBox,
                                includeCooling: false,
                                deadline: deadline
                            )
                            return .hedge(res)
                        }

                        for await outcome in group {
                            switch outcome {
                            case .primary(let winner, let hedgeAlreadyRunning):
                                if let winner {
                                    prefetchBox.cancel()
                                    group.cancelAll()
                                    return winner
                                }
                                if !hedgeAlreadyRunning {
                                    group.cancelAll()
                                    return nil
                                }
                            case .hedge(let winner):
                                if let winner {
                                    prefetchBox.cancel()
                                    group.cancelAll()
                                    return winner
                                }
                            }
                        }
                        return nil
                    }
                } onCancel: {
                    prefetchBox.cancel()
                }

                failureBreakdown.setOnExplicitMiss(nil)
                hedgedTracks = hedgedTracksBox.snapshot()
                hedgedTracks.forEach { attemptedTrackIds.insert($0.id) }
                if let resolved = hedgedWinner {
                    recordRouteHintIfVerified(originalTrack: track, resolved: resolved)
                    return .success(resolved)
                }
            } else {
                if let resolved = await tryResolveTracks(
                    tracks: [track],
                    preferredQuality: preferredQuality,
                    sources: readySources,
                    switchedPlatform: false,
                    preferredSourceId: effectivePreferredId,
                    strictSourceLock: strictSourceLock,
                    prunedPlatformsBox: prunedPlatformsBox,
                    prunedTracksBox: prunedTracksBox,
                    missCounterBox: missCounterBox,
                    platformTimeoutCounts: platformTimeoutCounts,
                    failureBreakdown: failureBreakdown,
                    timedOutFallbackBox: timedOutFallbackBox,
                    mismatchedFallbackBox: mismatchedFallbackBox,
                    includeCooling: false,
                    deadline: primaryPhaseADeadline
                ) {
                    recordRouteHintIfVerified(originalTrack: track, resolved: resolved)
                    return .success(resolved)
                }
            }
        }
        if Task.isCancelled { return .failure(CancellationError()) }

        let untriedAttachedAlts = attachedAlts.filter { !attemptedTrackIds.contains($0.id) }
        if allowCrossPlatformFallback && !untriedAttachedAlts.isEmpty && Date() < deadline {
            untriedAttachedAlts.forEach { attemptedTrackIds.insert($0.id) }
            if let resolved = await tryResolveTracks(
                tracks: untriedAttachedAlts,
                preferredQuality: preferredQuality,
                sources: readySources,
                switchedPlatform: true,
                preferredSourceId: effectivePreferredId,
                strictSourceLock: strictSourceLock,
                prunedPlatformsBox: prunedPlatformsBox,
                prunedTracksBox: prunedTracksBox,
                missCounterBox: missCounterBox,
                platformTimeoutCounts: platformTimeoutCounts,
                failureBreakdown: failureBreakdown,
                timedOutFallbackBox: timedOutFallbackBox,
                mismatchedFallbackBox: mismatchedFallbackBox,
                includeCooling: false,
                deadline: deadline
            ) {
                recordRouteHintIfVerified(originalTrack: track, resolved: resolved)
                return .success(resolved)
            }
        }
        if Task.isCancelled { return .failure(CancellationError()) }

        // If all healthy non-cooling waves/tiers on primary & attached alts produced no verified
        // .playable winner, hand back the first resolve-wide probe-timeout fallback immediately
        // instead of burning 10+s on dynamic cross-platform search + Phase B.
        if let fallback = timedOutFallbackBox.value() {
            recordRouteHintIfVerified(originalTrack: track, resolved: fallback)
            return .success(fallback)
        }

        // Weak-network ordering fix: when Phase A failed purely due to timeout/network errors
        // (zero explicit resource misses), give the original track a calm serial Phase B retry
        // BEFORE spending remaining budget on cross-platform search.
        let phaseABreakdown = failureBreakdown.snapshot()
        var ranPhaseBOnOriginalTrack = false
        if !strictSourceLock &&
            !excludedTrackIds.contains(track.id) &&
            phaseABreakdown.timeoutOrNetworkFailureCount > 0 &&
            phaseABreakdown.explicitResourceMissCount == 0 &&
            Date() < deadline {
            ranPhaseBOnOriginalTrack = true
            if let resolved = await tryResolveTracks(
                tracks: [track],
                preferredQuality: preferredQuality,
                sources: readySources,
                switchedPlatform: false,
                preferredSourceId: effectivePreferredId,
                strictSourceLock: false,
                prunedPlatformsBox: prunedPlatformsBox,
                prunedTracksBox: prunedTracksBox,
                missCounterBox: missCounterBox,
                platformTimeoutCounts: platformTimeoutCounts,
                failureBreakdown: failureBreakdown,
                timedOutFallbackBox: timedOutFallbackBox,
                mismatchedFallbackBox: mismatchedFallbackBox,
                includeCooling: true,
                deadline: deadline
            ) {
                recordRouteHintIfVerified(originalTrack: track, resolved: resolved)
                return .success(resolved)
            }
            if Task.isCancelled { return .failure(CancellationError()) }
        }

        var dynamicCandidates: [Track] = []
        if allowCrossPlatformFallback && Date() < deadline {
            let rawDynamicAlts: [Track]
            if let existingPrefetch = prefetchBox.activeTask() {
                rawDynamicAlts = await withTaskCancellationHandler {
                    await existingPrefetch.value
                } onCancel: {
                    prefetchBox.cancel()
                }
            } else if searchPlatformCodes.isEmpty {
                rawDynamicAlts = []
            } else {
                let searchBudget = min(3.5, max(deadline.timeIntervalSinceNow, 0.5))
                rawDynamicAlts = await Self.withTimeoutOrNil(seconds: searchBudget) {
                    await self.aggregator.findAlternativeTracks(
                        for: track,
                        allowedPlatformCodes: searchPlatformCodes
                    )
                } ?? []
            }
            if Task.isCancelled { return .failure(CancellationError()) }

            let eligibleDynamic: [Track]
            if strictSourceLock, let lockedTargetSource {
                eligibleDynamic = rawDynamicAlts.filter {
                    !excludedTrackIds.contains($0.id) &&
                        $0.id != track.id &&
                        lockedTargetSource.supportedPlatforms[$0.source.code.lowercased()] != nil
                }
            } else {
                eligibleDynamic = rawDynamicAlts.filter {
                    !excludedTrackIds.contains($0.id) && $0.id != track.id
                }
            }
            matchedCrossPlatformCount += eligibleDynamic.count

            let dynamicAlts = eligibleDynamic.filter { !attemptedTrackIds.contains($0.id) }
            if !dynamicAlts.isEmpty {
                var seenPlatforms = Set<MusicSource>()
                dynamicCandidates = Array(dynamicAlts.filter { seenPlatforms.insert($0.source).inserted }.prefix(3))
                dynamicCandidates.forEach { attemptedTrackIds.insert($0.id) }
                if let resolved = await tryResolveTracks(
                    tracks: dynamicCandidates,
                    preferredQuality: preferredQuality,
                    sources: readySources,
                    switchedPlatform: true,
                    preferredSourceId: effectivePreferredId,
                    strictSourceLock: strictSourceLock,
                    prunedPlatformsBox: prunedPlatformsBox,
                    prunedTracksBox: prunedTracksBox,
                    missCounterBox: missCounterBox,
                    platformTimeoutCounts: platformTimeoutCounts,
                    failureBreakdown: failureBreakdown,
                    timedOutFallbackBox: timedOutFallbackBox,
                    mismatchedFallbackBox: mismatchedFallbackBox,
                    includeCooling: false,
                    deadline: deadline
                ) {
                    recordRouteHintIfVerified(originalTrack: track, resolved: resolved)
                    return .success(resolved)
                }
            }
        }
        if Task.isCancelled { return .failure(CancellationError()) }

        // Phase B: Cooling sources serial fallback after healthy primary & cross-platform alternates are exhausted
        if Date() < deadline && !strictSourceLock {
            if !ranPhaseBOnOriginalTrack && !excludedTrackIds.contains(track.id),
               let resolved = await tryResolveTracks(
                   tracks: [track],
                   preferredQuality: preferredQuality,
                   sources: readySources,
                   switchedPlatform: false,
                   preferredSourceId: effectivePreferredId,
                   strictSourceLock: false,
                   prunedPlatformsBox: prunedPlatformsBox,
                   prunedTracksBox: prunedTracksBox,
                   missCounterBox: missCounterBox,
                   platformTimeoutCounts: platformTimeoutCounts,
                   failureBreakdown: failureBreakdown,
                   timedOutFallbackBox: timedOutFallbackBox,
                   mismatchedFallbackBox: mismatchedFallbackBox,
                   includeCooling: true,
                   deadline: deadline
               ) {
                recordRouteHintIfVerified(originalTrack: track, resolved: resolved)
                return .success(resolved)
            }
            if Task.isCancelled { return .failure(CancellationError()) }

            var seenAltIds = Set<String>()
            let allAlts = (attachedAlts + hedgedTracks + dynamicCandidates).filter { seenAltIds.insert($0.id).inserted }
            if allowCrossPlatformFallback && !allAlts.isEmpty && Date() < deadline,
               let resolved = await tryResolveTracks(
                   tracks: allAlts,
                   preferredQuality: preferredQuality,
                   sources: readySources,
                   switchedPlatform: true,
                   preferredSourceId: effectivePreferredId,
                   strictSourceLock: false,
                   prunedPlatformsBox: prunedPlatformsBox,
                   prunedTracksBox: prunedTracksBox,
                   missCounterBox: missCounterBox,
                   platformTimeoutCounts: platformTimeoutCounts,
                   failureBreakdown: failureBreakdown,
                   timedOutFallbackBox: timedOutFallbackBox,
                   mismatchedFallbackBox: mismatchedFallbackBox,
                   includeCooling: true,
                   deadline: deadline
               ) {
                recordRouteHintIfVerified(originalTrack: track, resolved: resolved)
                return .success(resolved)
            }
        }

        if Task.isCancelled { return .failure(CancellationError()) }
        if let fallback = timedOutFallbackBox.value() {
            recordRouteHintIfVerified(originalTrack: track, resolved: fallback)
            return .success(fallback)
        }
        if let mismatchFallback = mismatchedFallbackBox.value() {
            recordRouteHintIfVerified(originalTrack: track, resolved: mismatchFallback)
            return .success(mismatchFallback)
        }
        if strictSourceLock, let lockedTargetSource {
            if !hasReadyForTrackPlatform && matchedCrossPlatformCount == 0 {
                return .failure(LxRuntimeError.message(
                    "「\(lockedTargetSource.name)」暂不支持\(track.source.displayName)，且未匹配到其他可播平台，可点自动换源重试"
                ))
            }
            return .failure(LxRuntimeError.message(
                "「\(lockedTargetSource.name)」暂不支持或无法解析《\(track.title)》，可点自动换源重试"
            ))
        }
        if !hasReadyForTrackPlatform && matchedCrossPlatformCount == 0 {
            return .failure(LxRuntimeError.message(
                "当前自定义音源不支持\(track.source.displayName)，且暂未在其他平台匹配到《\(track.title)》"
            ))
        }
        let finalBreakdown = failureBreakdown.snapshot()
        if finalBreakdown.timeoutOrNetworkFailureCount > 0 && finalBreakdown.explicitResourceMissCount == 0 {
            return .failure(LxRuntimeError.weakNetworkTimeout(
                "网络信号较弱，解析《\(track.title)》超时，点击播放重试"
            ))
        }
        return .failure(LxRuntimeError.message("所有音源与平台均无法获取《\(track.title)》的可用音频流"))
    }

    private func recordRouteHintIfVerified(originalTrack: Track, resolved: ResolvedStream) {
        guard !resolved.isUnverifiedProbeFallback else { return }
        let trackId = originalTrack.id.trimmingCharacters(in: .whitespacesAndNewlines)
        let sourceId = resolved.sourceId.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trackId.isEmpty, !sourceId.isEmpty else { return }
        routeMemoryStore.record(
            trackId: trackId,
            sourceId: sourceId,
            resolvedTrack: resolved.resolvedTrack
        )
    }

    func clearRouteMemoryForTesting() {
        routeMemoryStore.clear()
    }

    private static func withTimeoutOrNil<T: Sendable>(
        seconds: Double,
        operation: @escaping @Sendable () async -> T
    ) async -> T? {
        await withTaskGroup(of: T?.self) { group in
            group.addTask {
                await operation()
            }
            group.addTask {
                try? await Task.sleep(nanoseconds: UInt64(max(seconds, 0.1) * 1_000_000_000))
                return nil
            }
            let first = await group.next() ?? nil
            group.cancelAll()
            return first
        }
    }

    private func tryResolveTracks(
        tracks: [Track],
        preferredQuality: AudioQuality,
        sources: [UserApiSource],
        switchedPlatform: Bool,
        preferredSourceId: String?,
        strictSourceLock: Bool = false,
        prunedPlatformsBox: PrunedSetBox,
        prunedTracksBox: PrunedSetBox,
        missCounterBox: MissCounterBox,
        platformTimeoutCounts: MissCounterBox,
        failureBreakdown: FailureBreakdownBox,
        timedOutFallbackBox: TimedOutFallbackBox,
        mismatchedFallbackBox: TimedOutFallbackBox,
        includeCooling: Bool,
        deadline: Date
    ) async -> ResolvedStream? {
        let qualityChain = AudioQuality.fallbackChain(preferred: preferredQuality)

        // When user explicitly chose a source, honor it across its full downward quality chain first
        // (bypassing cooldown in Phase A so explicit manual picks always try the chosen source).
        if let preferredSourceId, !preferredSourceId.isEmpty {
            let preferredSources = sources.filter { $0.id == preferredSourceId }
            let otherSources = sources.filter { $0.id != preferredSourceId }
            if !preferredSources.isEmpty {
                if !includeCooling {
                    let preferredConcurrency = networkAdvisor.isMeteredNetwork() ? 2 : 4
                    var timedOutInPhaseA = false
                    var lastAttemptedQuality: AudioQuality?
                    for quality in qualityChain {
                        if Task.isCancelled || Date() >= deadline { return nil }
                        let candidates = buildTierCandidates(
                            tracks: tracks,
                            quality: quality,
                            sources: preferredSources,
                            switchedPlatform: switchedPlatform,
                            prunedPlatformsBox: prunedPlatformsBox,
                            prunedTracksBox: prunedTracksBox,
                            missCounterBox: missCounterBox,
                            includeCooling: false,
                            ignoreCooldown: true
                        )
                        if candidates.isEmpty { continue }
                        lastAttemptedQuality = quality
                        let timeoutsBefore = failureBreakdown.snapshot().timeoutOrNetworkFailureCount
                        if let winner = await raceCandidatesSlidingWindow(
                            candidates: candidates,
                            qualityChain: qualityChain,
                            prunedPlatformsBox: prunedPlatformsBox,
                            prunedTracksBox: prunedTracksBox,
                            missCounterBox: missCounterBox,
                            platformTimeoutCounts: platformTimeoutCounts,
                            failureBreakdown: failureBreakdown,
                            timedOutFallbackBox: timedOutFallbackBox,
                            mismatchedFallbackBox: mismatchedFallbackBox,
                            includeCooling: false,
                            maxConcurrency: preferredConcurrency,
                            scriptTimeoutSec: scriptUrlTimeoutSec,
                            initialSwitched: false,
                            switchOnOverflow: false,
                            allowLowerTierRetryOnFirstTimeout: false,
                            deadline: deadline
                        ) {
                            return winner
                        }
                        if failureBreakdown.snapshot().timeoutOrNetworkFailureCount > timeoutsBefore {
                            timedOutInPhaseA = true
                            break
                        }
                    }
                    if strictSourceLock {
                        // Only execute relaxed 128k script retry when the locked source actually timed out
                        // obtaining a URL (not when its script already succeeded and saved a probe-timeout fallback).
                        if timedOutInPhaseA && timedOutFallbackBox.value() == nil && !Task.isCancelled && Date() < deadline {
                            let q128Candidates = buildTierCandidates(
                                tracks: tracks,
                                quality: .q128k,
                                sources: preferredSources,
                                switchedPlatform: switchedPlatform,
                                prunedPlatformsBox: prunedPlatformsBox,
                                prunedTracksBox: prunedTracksBox,
                                missCounterBox: missCounterBox,
                                includeCooling: false,
                                ignoreCooldown: true
                            )
                            let retryCandidates: [ResolveCandidate]
                            if !q128Candidates.isEmpty {
                                retryCandidates = q128Candidates
                            } else {
                                let preferredCandidates = buildTierCandidates(
                                    tracks: tracks,
                                    quality: preferredQuality,
                                    sources: preferredSources,
                                    switchedPlatform: switchedPlatform,
                                    prunedPlatformsBox: prunedPlatformsBox,
                                    prunedTracksBox: prunedTracksBox,
                                    missCounterBox: missCounterBox,
                                    includeCooling: false,
                                    ignoreCooldown: true
                                )
                                if !preferredCandidates.isEmpty {
                                    retryCandidates = preferredCandidates
                                } else if let fallbackQuality = lastAttemptedQuality {
                                    retryCandidates = buildTierCandidates(
                                        tracks: tracks,
                                        quality: fallbackQuality,
                                        sources: preferredSources,
                                        switchedPlatform: switchedPlatform,
                                        prunedPlatformsBox: prunedPlatformsBox,
                                        prunedTracksBox: prunedTracksBox,
                                        missCounterBox: missCounterBox,
                                        includeCooling: false,
                                        ignoreCooldown: true
                                    )
                                } else {
                                    retryCandidates = []
                                }
                            }
                            if let singleRetry = retryCandidates.first {
                                return await raceCandidatesSlidingWindow(
                                    candidates: [singleRetry],
                                    qualityChain: qualityChain,
                                    prunedPlatformsBox: prunedPlatformsBox,
                                    prunedTracksBox: prunedTracksBox,
                                    missCounterBox: missCounterBox,
                                    platformTimeoutCounts: platformTimeoutCounts,
                                    failureBreakdown: failureBreakdown,
                                    timedOutFallbackBox: timedOutFallbackBox,
                                    mismatchedFallbackBox: mismatchedFallbackBox,
                                    includeCooling: true,
                                    maxConcurrency: 1,
                                    scriptTimeoutSec: phaseBScriptUrlTimeoutSec,
                                    initialSwitched: false,
                                    switchOnOverflow: false,
                                    allowLowerTierRetryOnFirstTimeout: false,
                                    deadline: deadline
                                )
                            }
                        }
                        return nil
                    }
                    if otherSources.isEmpty || Task.isCancelled || Date() >= deadline {
                        return nil
                    }
                    return await tryResolveQualityTiersOrdered(
                        tracks: tracks,
                        qualityChain: qualityChain,
                        sources: otherSources,
                        switchedPlatform: switchedPlatform,
                        prunedPlatformsBox: prunedPlatformsBox,
                        prunedTracksBox: prunedTracksBox,
                        missCounterBox: missCounterBox,
                        platformTimeoutCounts: platformTimeoutCounts,
                        failureBreakdown: failureBreakdown,
                        timedOutFallbackBox: timedOutFallbackBox,
                        mismatchedFallbackBox: mismatchedFallbackBox,
                        includeCooling: false,
                        initialSwitched: true,
                        deadline: deadline
                    )
                }

                if strictSourceLock || Task.isCancelled || Date() >= deadline {
                    return nil
                }
                if let preferredWinner = await tryResolveQualityTiersOrdered(
                    tracks: tracks,
                    qualityChain: qualityChain,
                    sources: preferredSources,
                    switchedPlatform: switchedPlatform,
                    prunedPlatformsBox: prunedPlatformsBox,
                    prunedTracksBox: prunedTracksBox,
                    missCounterBox: missCounterBox,
                    platformTimeoutCounts: platformTimeoutCounts,
                    failureBreakdown: failureBreakdown,
                    timedOutFallbackBox: timedOutFallbackBox,
                    mismatchedFallbackBox: mismatchedFallbackBox,
                    includeCooling: true,
                    initialSwitched: false,
                    deadline: deadline
                ) {
                    return preferredWinner
                }
                if otherSources.isEmpty || Task.isCancelled || Date() >= deadline {
                    return nil
                }
                return await tryResolveQualityTiersOrdered(
                    tracks: tracks,
                    qualityChain: qualityChain,
                    sources: otherSources,
                    switchedPlatform: switchedPlatform,
                    prunedPlatformsBox: prunedPlatformsBox,
                    prunedTracksBox: prunedTracksBox,
                    missCounterBox: missCounterBox,
                    platformTimeoutCounts: platformTimeoutCounts,
                    failureBreakdown: failureBreakdown,
                    timedOutFallbackBox: timedOutFallbackBox,
                    mismatchedFallbackBox: mismatchedFallbackBox,
                    includeCooling: true,
                    initialSwitched: true,
                    deadline: deadline
                )
            }
        }

        if strictSourceLock {
            return nil
        }

        return await tryResolveQualityTiersOrdered(
            tracks: tracks,
            qualityChain: qualityChain,
            sources: sources,
            switchedPlatform: switchedPlatform,
            prunedPlatformsBox: prunedPlatformsBox,
            prunedTracksBox: prunedTracksBox,
            missCounterBox: missCounterBox,
            platformTimeoutCounts: platformTimeoutCounts,
            failureBreakdown: failureBreakdown,
            timedOutFallbackBox: timedOutFallbackBox,
            mismatchedFallbackBox: mismatchedFallbackBox,
            includeCooling: includeCooling,
            initialSwitched: false,
            deadline: deadline
        )
    }

    private func tryResolveQualityTiersOrdered(
        tracks: [Track],
        qualityChain: [AudioQuality],
        sources: [UserApiSource],
        switchedPlatform: Bool,
        prunedPlatformsBox: PrunedSetBox,
        prunedTracksBox: PrunedSetBox,
        missCounterBox: MissCounterBox,
        platformTimeoutCounts: MissCounterBox,
        failureBreakdown: FailureBreakdownBox,
        timedOutFallbackBox: TimedOutFallbackBox,
        mismatchedFallbackBox: TimedOutFallbackBox,
        includeCooling: Bool,
        initialSwitched: Bool,
        deadline: Date
    ) async -> ResolvedStream? {
        let maxConcurrency = includeCooling ? 1 : (networkAdvisor.isMeteredNetwork() ? 2 : 4)
        let tierScriptTimeout = includeCooling ? phaseBScriptUrlTimeoutSec : scriptUrlTimeoutSec
        for quality in qualityChain {
            if Task.isCancelled || Date() >= deadline { return nil }
            let candidates = buildTierCandidates(
                tracks: tracks,
                quality: quality,
                sources: sources,
                switchedPlatform: switchedPlatform,
                prunedPlatformsBox: prunedPlatformsBox,
                prunedTracksBox: prunedTracksBox,
                missCounterBox: missCounterBox,
                includeCooling: includeCooling
            )
            if candidates.isEmpty { continue }

            if let winner = await raceCandidatesSlidingWindow(
                candidates: candidates,
                qualityChain: qualityChain,
                prunedPlatformsBox: prunedPlatformsBox,
                prunedTracksBox: prunedTracksBox,
                missCounterBox: missCounterBox,
                platformTimeoutCounts: platformTimeoutCounts,
                failureBreakdown: failureBreakdown,
                timedOutFallbackBox: timedOutFallbackBox,
                mismatchedFallbackBox: mismatchedFallbackBox,
                includeCooling: includeCooling,
                maxConcurrency: maxConcurrency,
                scriptTimeoutSec: tierScriptTimeout,
                initialSwitched: initialSwitched,
                switchOnOverflow: true,
                allowLowerTierRetryOnFirstTimeout: !includeCooling,
                deadline: deadline
            ) {
                return winner
            }
        }
        return nil
    }

    private func buildTierCandidates(
        tracks: [Track],
        quality: AudioQuality,
        sources: [UserApiSource],
        switchedPlatform: Bool,
        prunedPlatformsBox: PrunedSetBox,
        prunedTracksBox: PrunedSetBox,
        missCounterBox: MissCounterBox,
        includeCooling: Bool,
        ignoreCooldown: Bool = false
    ) -> [ResolveCandidate] {
        var result: [ResolveCandidate] = []
        for track in tracks {
            let platformCode = track.source.code.lowercased()
            for source in sources {
                guard let supportedQualities = source.supportedPlatforms[platformCode] else { continue }
                let supportsTier = supportedQualities.contains(quality.lxType) ||
                    (supportedQualities.isEmpty && quality == .q128k)
                if !supportsTier { continue }

                let platKey = Self.sourcePlatformKey(sourceId: source.id, platformCode: platformCode)
                if prunedPlatformsBox.contains(platKey) { continue }
                let trackKey = Self.sourceTrackKey(sourceId: source.id, trackId: track.id)
                if prunedTracksBox.contains(trackKey) { continue }
                // Skip redundant intermediate tiers (e.g. 320k after FLAC24 + FLAC both missed),
                // but NEVER skip .q128k fallback which is frequently the only free/playable tier.
                if quality != .q128k && missCounterBox.count(for: trackKey) >= 2 { continue }
                if !ignoreCooldown {
                    let cooling = isInCooldown(key: platKey)
                    if includeCooling != cooling { continue }
                }

                let runtime = withLock { runtimes[source.id] }
                result.append(ResolveCandidate(
                    track: track,
                    source: source,
                    runtime: runtime,
                    quality: quality,
                    switchedPlatform: switchedPlatform
                ))
            }
        }
        return result
    }

    private enum RaceCandidateOutcome: Sendable {
        case playable(ResolvedStream)
        case failed
        case waveTimeout
    }

    private static func hasLowerSupportedQualityTier(
        for source: UserApiSource,
        platformCode: String,
        currentQuality: AudioQuality,
        qualityChain: [AudioQuality]
    ) -> Bool {
        guard let currentIdx = qualityChain.firstIndex(of: currentQuality),
              currentIdx + 1 < qualityChain.count,
              let supportedQualities = source.supportedPlatforms[platformCode] else {
            return false
        }
        for lowerQuality in qualityChain[(currentIdx + 1)...] {
            if supportedQualities.contains(lowerQuality.lxType) ||
                (supportedQualities.isEmpty && lowerQuality == .q128k) {
                return true
            }
        }
        return false
    }

    private func evaluateCandidate(
        _ candidate: ResolveCandidate,
        candidateIndex: Int,
        maxConcurrency: Int,
        qualityChain: [AudioQuality],
        prunedPlatformsBox: PrunedSetBox,
        prunedTracksBox: PrunedSetBox,
        missCounterBox: MissCounterBox,
        platformTimeoutCounts: MissCounterBox,
        failureBreakdown: FailureBreakdownBox,
        timedOutFallbackBox: TimedOutFallbackBox,
        mismatchedFallbackBox: TimedOutFallbackBox,
        includeCooling: Bool,
        scriptTimeoutSec: Double,
        initialSwitched: Bool,
        switchOnOverflow: Bool,
        allowLowerTierRetryOnFirstTimeout: Bool,
        deadline: Date
    ) async -> RaceCandidateOutcome {
        guard !Task.isCancelled else { return .failed }
        let platformCode = candidate.track.source.code.lowercased()
        let platKey = Self.sourcePlatformKey(sourceId: candidate.source.id, platformCode: platformCode)
        let trackKey = Self.sourceTrackKey(sourceId: candidate.source.id, trackId: candidate.track.id)
        let switchedSourceOnWin = initialSwitched || (switchOnOverflow && candidateIndex >= maxConcurrency)
        let start = Date()

        let activeRuntime: LxJsRuntime?
        if let existing = candidate.runtime {
            activeRuntime = existing
        } else {
            activeRuntime = await ensureRuntimeReady(for: candidate.source)
        }
        if Task.isCancelled { return .failed }

        guard let runtime = activeRuntime else {
            prunedPlatformsBox.insert(platKey)
            markCooldown(
                sourceId: candidate.source.id,
                platformCode: platformCode,
                duration: Self.cooldownDurationSec
            )
            return .failed
        }

        let reqTimeout = min(scriptTimeoutSec, max(deadline.timeIntervalSinceNow, 0.5))
        let res = await runtime.requestMusicUrl(
            track: candidate.track,
            quality: candidate.quality,
            timeoutSeconds: reqTimeout
        )
        if Task.isCancelled { return .failed }

        switch res {
        case .success(let url):
            let verdict = await probePlayableAudioUrl(url, track: candidate.track)
            if Task.isCancelled { return .failed }
            switch verdict {
            case .playable:
                let elapsed = max(Int64(Date().timeIntervalSince(start) * 1000.0), 1)
                clearCooldown(key: platKey)
                await updateSourceState(id: candidate.source.id) { item in
                    if item.status == .ready {
                        item.latencyMs = elapsed
                        item.errorMessage = nil
                    }
                }
                return .playable(ResolvedStream(
                    url: url,
                    quality: candidate.quality,
                    resolvedTrack: candidate.track,
                    sourceId: candidate.source.id,
                    providerName: candidate.source.name,
                    switchedPlatform: candidate.switchedPlatform,
                    switchedSource: switchedSourceOnWin,
                    sourceRevision: Self.computeSourceRevision(for: candidate.source),
                    isUnverifiedProbeFallback: false
                ))

            case .timedOut:
                failureBreakdown.recordTimeoutOrNetworkFailure()
                markCooldown(
                    sourceId: candidate.source.id,
                    platformCode: platformCode,
                    duration: Self.timeoutCooldownDurationSec
                )
                timedOutFallbackBox.recordIfEmpty(ResolvedStream(
                    url: url,
                    quality: candidate.quality,
                    resolvedTrack: candidate.track,
                    sourceId: candidate.source.id,
                    providerName: candidate.source.name,
                    switchedPlatform: candidate.switchedPlatform,
                    switchedSource: switchedSourceOnWin,
                    sourceRevision: Self.computeSourceRevision(for: candidate.source),
                    isUnverifiedProbeFallback: true
                ))
                return .failed

            case .suspectedMismatch:
                failureBreakdown.recordExplicitResourceMiss()
                _ = missCounterBox.increment(trackKey)
                if candidate.quality == .q128k {
                    prunedTracksBox.insert(trackKey)
                }
                mismatchedFallbackBox.recordIfEmpty(ResolvedStream(
                    url: url,
                    quality: candidate.quality,
                    resolvedTrack: candidate.track,
                    sourceId: candidate.source.id,
                    providerName: candidate.source.name,
                    switchedPlatform: candidate.switchedPlatform,
                    switchedSource: switchedSourceOnWin,
                    sourceRevision: Self.computeSourceRevision(for: candidate.source),
                    isUnverifiedProbeFallback: true
                ))
                return .failed

            case .rejected:
                failureBreakdown.recordExplicitResourceMiss()
                _ = missCounterBox.increment(trackKey)
                if candidate.quality == .q128k {
                    prunedTracksBox.insert(trackKey)
                }
                return .failed
            }

        case .failure(let error):
            if error is CancellationError || Task.isCancelled {
                return .failed
            }
            let msg = error.localizedDescription
            if Self.isTransientTimeoutFailure(msg) {
                failureBreakdown.recordTimeoutOrNetworkFailure()
                let timeoutCount = platformTimeoutCounts.increment(platKey)
                let hasLowerTier = allowLowerTierRetryOnFirstTimeout && Self.hasLowerSupportedQualityTier(
                    for: candidate.source,
                    platformCode: platformCode,
                    currentQuality: candidate.quality,
                    qualityChain: qualityChain
                )
                if includeCooling || timeoutCount >= 2 || !hasLowerTier {
                    markCooldown(
                        sourceId: candidate.source.id,
                        platformCode: platformCode,
                        duration: Self.timeoutCooldownDurationSec
                    )
                }
            } else if Self.isTransportOrRuntimeFailure(msg) {
                if Self.isNetworkTransportError(msg) {
                    failureBreakdown.recordTimeoutOrNetworkFailure()
                }
                prunedPlatformsBox.insert(platKey)
                markCooldown(
                    sourceId: candidate.source.id,
                    platformCode: platformCode,
                    duration: Self.cooldownDurationSec
                )
            } else if Self.isDeterministicTrackMiss(msg) {
                failureBreakdown.recordExplicitResourceMiss()
                prunedTracksBox.insert(trackKey)
            } else {
                failureBreakdown.recordExplicitResourceMiss()
                _ = missCounterBox.increment(trackKey)
                if candidate.quality == .q128k {
                    prunedTracksBox.insert(trackKey)
                }
            }
            return .failed
        }
    }

    /// Bounded sliding-window candidate racing: immediately backfills freed concurrency slots
    /// whenever a fast-failing source finishes instead of stalling behind rigid barrier waves.
    /// Phase B (`includeCooling == true`) passes `maxConcurrency = 1` for strict serial execution.
    private func raceCandidatesSlidingWindow(
        candidates: [ResolveCandidate],
        qualityChain: [AudioQuality],
        prunedPlatformsBox: PrunedSetBox,
        prunedTracksBox: PrunedSetBox,
        missCounterBox: MissCounterBox,
        platformTimeoutCounts: MissCounterBox,
        failureBreakdown: FailureBreakdownBox,
        timedOutFallbackBox: TimedOutFallbackBox,
        mismatchedFallbackBox: TimedOutFallbackBox,
        includeCooling: Bool,
        maxConcurrency: Int,
        scriptTimeoutSec: Double,
        initialSwitched: Bool,
        switchOnOverflow: Bool,
        allowLowerTierRetryOnFirstTimeout: Bool,
        deadline: Date
    ) async -> ResolvedStream? {
        let remainingSec = deadline.timeIntervalSinceNow
        guard !candidates.isEmpty, !Task.isCancelled, remainingSec > 0.25 else { return nil }
        let boundedConcurrency = max(maxConcurrency, 1)
        let watchdogSec: Double
        if candidates.count > boundedConcurrency {
            watchdogSec = remainingSec
        } else {
            watchdogSec = min(scriptTimeoutSec + streamProbeTimeoutSec + 0.8, remainingSec)
        }

        return await withTaskGroup(of: RaceCandidateOutcome.self) { group in
            let initialCount = min(boundedConcurrency, candidates.count)
            for idx in 0..<initialCount {
                let candidate = candidates[idx]
                group.addTask { [weak self] in
                    guard let self else { return .failed }
                    return await self.evaluateCandidate(
                        candidate,
                        candidateIndex: idx,
                        maxConcurrency: boundedConcurrency,
                        qualityChain: qualityChain,
                        prunedPlatformsBox: prunedPlatformsBox,
                        prunedTracksBox: prunedTracksBox,
                        missCounterBox: missCounterBox,
                        platformTimeoutCounts: platformTimeoutCounts,
                        failureBreakdown: failureBreakdown,
                        timedOutFallbackBox: timedOutFallbackBox,
                        mismatchedFallbackBox: mismatchedFallbackBox,
                        includeCooling: includeCooling,
                        scriptTimeoutSec: scriptTimeoutSec,
                        initialSwitched: initialSwitched,
                        switchOnOverflow: switchOnOverflow,
                        allowLowerTierRetryOnFirstTimeout: allowLowerTierRetryOnFirstTimeout,
                        deadline: deadline
                    )
                }
            }

            group.addTask {
                let ns = UInt64(max(watchdogSec, 0.05) * 1_000_000_000)
                try? await Task.sleep(nanoseconds: ns)
                return .waveTimeout
            }

            var nextIndex = initialCount
            var remainingCandidates = candidates.count
            for await outcome in group {
                switch outcome {
                case .playable(let winner):
                    group.cancelAll()
                    return winner
                case .failed:
                    remainingCandidates -= 1
                    if nextIndex < candidates.count && Date() < deadline && !Task.isCancelled {
                        let idx = nextIndex
                        let candidate = candidates[idx]
                        nextIndex += 1
                        group.addTask { [weak self] in
                            guard let self else { return .failed }
                            return await self.evaluateCandidate(
                                candidate,
                                candidateIndex: idx,
                                maxConcurrency: boundedConcurrency,
                                qualityChain: qualityChain,
                                prunedPlatformsBox: prunedPlatformsBox,
                                prunedTracksBox: prunedTracksBox,
                                missCounterBox: missCounterBox,
                                platformTimeoutCounts: platformTimeoutCounts,
                                failureBreakdown: failureBreakdown,
                                timedOutFallbackBox: timedOutFallbackBox,
                                mismatchedFallbackBox: mismatchedFallbackBox,
                                includeCooling: includeCooling,
                                scriptTimeoutSec: scriptTimeoutSec,
                                initialSwitched: initialSwitched,
                                switchOnOverflow: switchOnOverflow,
                                allowLowerTierRetryOnFirstTimeout: allowLowerTierRetryOnFirstTimeout,
                                deadline: deadline
                            )
                        }
                    } else if nextIndex < candidates.count {
                        remainingCandidates -= (candidates.count - nextIndex)
                        nextIndex = candidates.count
                    }
                    if remainingCandidates <= 0 {
                        group.cancelAll()
                        return nil
                    }
                case .waveTimeout:
                    group.cancelAll()
                    return nil
                }
            }
            return nil
        }
    }

    private enum ProbeOutcome: Equatable, Sendable {
        case playable
        case retryWithoutRange
        case timedOut
        case suspectedMismatch
        case rejected
    }

    private static func isTimeoutError(_ error: Error) -> Bool {
        if let urlErr = error as? URLError, urlErr.code == .timedOut {
            return true
        }
        let nsErr = error as NSError
        if nsErr.domain == NSURLErrorDomain && nsErr.code == NSURLErrorTimedOut {
            return true
        }
        if let underlying = nsErr.userInfo[NSUnderlyingErrorKey] as? NSError,
           underlying.domain == NSURLErrorDomain && underlying.code == NSURLErrorTimedOut {
            return true
        }
        return false
    }

    private static func isCancelledError(_ error: Error) -> Bool {
        if error is CancellationError {
            return true
        }
        if let urlErr = error as? URLError, urlErr.code == .cancelled {
            return true
        }
        let nsErr = error as NSError
        return nsErr.domain == NSURLErrorDomain && nsErr.code == NSURLErrorCancelled
    }

    /// Four-state header-only live stream probe using `URLSession.bytes(for:)` so CDNs ignoring `Range`
    /// never download 30-80MB audio files into RAM, with automatic HEAD fallback on 416/501.
    /// Classifies weak-network probe timeouts as `.timedOut`, severe duration deviations without ID3
    /// proof as `.suspectedMismatch` (demoted below accurate sources), and strictly rejects invalid
    /// HTTP/MIME responses, VIP trial previews, and wrong-artist/cover embedded tags as `.rejected`.
    func probePlayableAudioUrl(
        _ urlString: String,
        expectedDurationMs: Int64 = 0,
        expectedTitle: String = "",
        expectedArtist: String = ""
    ) async -> StreamProbeVerdict {
        guard !Task.isCancelled, let url = LxJsRuntime.parseLenientURL(urlString) else { return .rejected }
        if PlaybackRecoveryPolicy.isSuspectedNoticeOrErrorStreamUrl(url.absoluteString) {
            return .rejected
        }
        let rangeOutcome = await executeProbeRequest(
            url: url,
            useRange: true,
            expectedDurationMs: expectedDurationMs,
            expectedTitle: expectedTitle,
            expectedArtist: expectedArtist
        )
        switch rangeOutcome {
        case .playable:
            return .playable
        case .timedOut:
            return .timedOut
        case .suspectedMismatch:
            return .suspectedMismatch
        case .rejected:
            return .rejected
        case .retryWithoutRange:
            let headOutcome = await executeProbeRequest(
                url: url,
                useRange: false,
                expectedDurationMs: expectedDurationMs,
                expectedTitle: expectedTitle,
                expectedArtist: expectedArtist
            )
            switch headOutcome {
            case .playable: return .playable
            case .timedOut: return .timedOut
            case .suspectedMismatch: return .suspectedMismatch
            case .rejected, .retryWithoutRange: return .rejected
            }
        }
    }

    func probePlayableAudioUrl(_ urlString: String, track: Track) async -> StreamProbeVerdict {
        await probePlayableAudioUrl(
            urlString,
            expectedDurationMs: track.durationMs,
            expectedTitle: track.title,
            expectedArtist: track.artist
        )
    }

    private func verifyPlayableAudioUrl(_ urlString: String, expectedDurationMs: Int64 = 0) async -> Bool {
        await probePlayableAudioUrl(urlString, expectedDurationMs: expectedDurationMs) == .playable
    }

    private func executeProbeRequest(
        url: URL,
        useRange: Bool,
        expectedDurationMs: Int64 = 0,
        expectedTitle: String = "",
        expectedArtist: String = ""
    ) async -> ProbeOutcome {
        var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: streamProbeTimeoutSec)
        req.httpMethod = useRange ? "GET" : "HEAD"
        req.setValue(Self.chromeUserAgent, forHTTPHeaderField: "User-Agent")
        if useRange {
            req.setValue("bytes=0-\(PlaybackRecoveryPolicy.streamProbeRangeBytes - 1)", forHTTPHeaderField: "Range")
        }

        let hasExpectedTrackIdentity = !expectedTitle.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ||
            !expectedArtist.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        let shouldInspectHeader = hasExpectedTrackIdentity ||
            expectedDurationMs >= PlaybackRecoveryPolicy.minExpectedDurationForNoticeStubCheckMs

        do {
            let response: URLResponse
            var asyncBytes: URLSession.AsyncBytes?
            if useRange {
                let (bytes, resp) = try await probeSession.bytes(for: req)
                asyncBytes = bytes
                response = resp
            } else {
                let (_, resp) = try await probeSession.data(for: req)
                response = resp
            }
            if Task.isCancelled { return .rejected }
            guard let httpResp = response as? HTTPURLResponse else { return .rejected }
            if useRange && (httpResp.statusCode == 416 || httpResp.statusCode == 501) {
                return .retryWithoutRange
            }
            guard httpResp.statusCode == 200 || httpResp.statusCode == 206 else {
                return .rejected
            }
            if PlaybackRecoveryPolicy.isSuspectedNoticeOrErrorStreamUrl(httpResp.url?.absoluteString) {
                return .rejected
            }
            let contentType = (httpResp.value(forHTTPHeaderField: "Content-Type") ?? "").lowercased()
            if contentType.hasPrefix("text/") ||
                contentType.contains("application/json") ||
                contentType.contains("application/xml") ||
                contentType.contains("application/javascript") ||
                contentType.hasPrefix("image/") {
                return .rejected
            }
            if let lenStr = httpResp.value(forHTTPHeaderField: "Content-Length"),
               let len = Int64(lenStr) {
                if len == 0 { return .rejected }
                if httpResp.statusCode == 200 && len < 1024 { return .rejected }
            }
            let totalBytes = PlaybackRecoveryPolicy.parseTotalStreamBytes(
                statusCode: httpResp.statusCode,
                contentRangeHeader: httpResp.value(forHTTPHeaderField: "Content-Range"),
                contentLengthHeader: httpResp.value(forHTTPHeaderField: "Content-Length")
            )
            var headerBytes = Data()
            if useRange, let stream = asyncBytes, shouldInspectHeader {
                let maxHeaderBytes = PlaybackRecoveryPolicy.streamProbeRangeBytes
                headerBytes.reserveCapacity(maxHeaderBytes)
                do {
                    for try await byte in stream {
                        if Task.isCancelled { return .rejected }
                        headerBytes.append(byte)
                        if headerBytes.count >= maxHeaderBytes {
                            break
                        }
                    }
                } catch {
                    if Task.isCancelled || Self.isCancelledError(error) { return .rejected }
                    if Self.isTimeoutError(error) {
                        let partialInspection = PlaybackRecoveryPolicy.inspectAudioHeader(
                            headerBytes,
                            totalBytes: totalBytes
                        )
                        if PlaybackRecoveryPolicy.isSuspectedPreviewOrNoticeProbeResult(
                            expectedDurationMs: expectedDurationMs,
                            totalBytes: totalBytes,
                            headerInspection: partialInspection
                        ) {
                            return .rejected
                        }
                        if hasExpectedTrackIdentity &&
                            PlaybackRecoveryPolicy.evaluateStreamTrackMatch(
                                expectedTitle: expectedTitle,
                                expectedArtist: expectedArtist,
                                expectedDurationMs: expectedDurationMs,
                                inspection: partialInspection
                            ) == .wrongArtistOrVariant {
                            return .rejected
                        }
                        return .timedOut
                    }
                }
            }
            let headerInspection = PlaybackRecoveryPolicy.inspectAudioHeader(
                headerBytes,
                totalBytes: totalBytes
            )
            if PlaybackRecoveryPolicy.isSuspectedPreviewOrNoticeProbeResult(
                expectedDurationMs: expectedDurationMs,
                totalBytes: totalBytes,
                headerInspection: headerInspection
            ) {
                return .rejected
            }
            if shouldInspectHeader {
                switch PlaybackRecoveryPolicy.evaluateStreamTrackMatch(
                    expectedTitle: expectedTitle,
                    expectedArtist: expectedArtist,
                    expectedDurationMs: expectedDurationMs,
                    inspection: headerInspection
                ) {
                case .wrongArtistOrVariant:
                    return .rejected
                case .severeDurationMismatch:
                    return .suspectedMismatch
                case .matchOrUnknown:
                    break
                }
            }
            return .playable
        } catch {
            if Task.isCancelled || Self.isCancelledError(error) {
                return .rejected
            }
            if Self.isTimeoutError(error) {
                return .timedOut
            }
            return .rejected
        }
    }

    func trimIdleRuntimes(keepTopCount: Int = 2) {
        let snapshot = currentSources()
        let initializingIds = Set(snapshot.filter { $0.status == .initializing }.map(\.id))
        let keepIds = Set(
            snapshot
                .filter { $0.enabled && $0.status == .ready }
                .sorted { $0.priority < $1.priority }
                .prefix(max(keepTopCount, 1))
                .map(\.id)
        ).union(initializingIds)

        let trimmed: [LxJsRuntime] = withLock {
            var toDestroy: [LxJsRuntime] = []
            for key in Array(runtimes.keys) where !keepIds.contains(key) {
                if let rt = runtimes[key], !rt.hasInFlightWork {
                    runtimes.removeValue(forKey: key)
                    toDestroy.append(rt)
                }
            }
            for key in Array(inFlightRuntimes.keys) where (inFlightWaiterCounts[key] ?? 0) <= 0 {
                if let rt = inFlightRuntimes.removeValue(forKey: key) {
                    inFlightWaiterCounts.removeValue(forKey: key)
                    toDestroy.append(rt)
                }
            }
            return toDestroy
        }
        trimmed.forEach { $0.destroy() }
    }

    func hasReadySource() -> Bool {
        currentSources().contains { $0.enabled && $0.status == .ready }
    }

    func hasReadySourceSupporting(platformCode: String) -> Bool {
        let normalized = platformCode.lowercased()
        return currentSources().contains {
            $0.enabled && $0.status == .ready && $0.supportedPlatforms[normalized] != nil
        }
    }

    func readySourcesSnapshot(preferredSourceId: String? = nil) -> [UserApiSource] {
        currentSources()
            .filter { $0.enabled && $0.status == .ready }
            .sorted { lhs, rhs in
                let lp = (lhs.id == preferredSourceId) ? 0 : 1
                let rp = (rhs.id == preferredSourceId) ? 0 : 1
                if lp != rp { return lp < rp }
                return lhs.priority < rhs.priority
            }
    }

    private func ensureRuntimeReady(for source: UserApiSource) async -> LxJsRuntime? {
        if let existing = withLock({ runtimes[source.id] }) {
            return existing
        }
        if Task.isCancelled { return nil }

        // Coalesce concurrent revivals onto the same LxJsRuntime instance (whose initialize()
        // supports multiple independently-cancellable waiters without blocking withTaskGroup).
        let (runtime, gen, countedAsWaiter): (LxJsRuntime?, UInt64, Bool) = withLock {
            if let existing = runtimes[source.id] {
                return (existing, runtimeGenerations[source.id] ?? 0, false)
            }
            guard let liveSource = sourcesSnapshot.first(where: { $0.id == source.id }),
                  liveSource.enabled else {
                return (nil, 0, false)
            }
            let currentGen = runtimeGenerations[source.id] ?? 0
            if let inflight = inFlightRuntimes[source.id] {
                inFlightWaiterCounts[source.id, default: 0] += 1
                return (inflight, currentGen, true)
            }
            let created = LxJsRuntime(session: session, source: liveSource)
            inFlightRuntimes[source.id] = created
            inFlightWaiterCounts[source.id] = 1
            return (created, currentGen, true)
        }

        guard let runtime else { return nil }
        if !countedAsWaiter {
            return runtime
        }

        let initRes = await runtime.initialize(timeoutSeconds: 4.0)
        if Task.isCancelled {
            let orphaned: LxJsRuntime? = withLock {
                guard inFlightRuntimes[source.id] === runtime else { return nil }
                let remaining = max((inFlightWaiterCounts[source.id] ?? 1) - 1, 0)
                if remaining == 0 {
                    inFlightRuntimes.removeValue(forKey: source.id)
                    inFlightWaiterCounts.removeValue(forKey: source.id)
                    return runtime
                } else {
                    inFlightWaiterCounts[source.id] = remaining
                    return nil
                }
            }
            orphaned?.destroy()
            return nil
        }

        let (installed, displaced, shouldDestroySelf): (Bool, LxJsRuntime?, Bool) = withLock {
            if inFlightRuntimes[source.id] === runtime {
                let remaining = max((inFlightWaiterCounts[source.id] ?? 1) - 1, 0)
                if remaining == 0 {
                    inFlightRuntimes.removeValue(forKey: source.id)
                    inFlightWaiterCounts.removeValue(forKey: source.id)
                } else {
                    inFlightWaiterCounts[source.id] = remaining
                }
            }
            if runtimes[source.id] === runtime {
                return (true, nil, false)
            }
            guard initRes.success,
                  (runtimeGenerations[source.id] ?? 0) == gen,
                  let postLive = sourcesSnapshot.first(where: { $0.id == source.id }),
                  postLive.enabled else {
                let stillReferenced = (inFlightRuntimes[source.id] === runtime)
                return (false, nil, !stillReferenced)
            }
            inFlightRuntimes.removeValue(forKey: source.id)
            inFlightWaiterCounts.removeValue(forKey: source.id)
            let old = runtimes.updateValue(runtime, forKey: source.id)
            return (true, old, false)
        }
        if let displaced, displaced !== runtime {
            displaced.destroy()
        }
        if installed {
            return runtime
        } else {
            if shouldDestroySelf {
                runtime.destroy()
            }
            return nil
        }
    }

    private func cooldownKey(sourceId: String, platformCode: String) -> String {
        Self.sourcePlatformKey(sourceId: sourceId, platformCode: platformCode)
    }

    private func isInCooldown(key: String) -> Bool {
        withLock {
            guard let until = platformCooldowns[key] else { return false }
            if Date() >= until {
                platformCooldowns.removeValue(forKey: key)
                return false
            }
            return true
        }
    }

    private func markCooldown(
        sourceId: String,
        platformCode: String,
        duration: TimeInterval = UserApiManager.cooldownDurationSec
    ) {
        let key = cooldownKey(sourceId: sourceId, platformCode: platformCode)
        withLock {
            platformCooldowns[key] = Date().addingTimeInterval(duration)
        }
    }

    private func clearCooldown(key: String) {
        withLock { _ = platformCooldowns.removeValue(forKey: key) }
    }

    func clearCooldowns(forSourceId sourceId: String) {
        let prefix = "\(sourceId)_"
        withLock {
            for key in Array(platformCooldowns.keys) where key.hasPrefix(prefix) {
                platformCooldowns.removeValue(forKey: key)
            }
        }
    }

    private func currentSources() -> [UserApiSource] {
        withLock { sourcesSnapshot }
    }

    private func publishSources(_ list: [UserApiSource]) async {
        withLock { sourcesSnapshot = list }
        await publishCurrentSnapshot()
    }

    private func publishCurrentSnapshot() async {
        await MainActor.run {
            self.sources = self.withLock { self.sourcesSnapshot }
        }
    }

    private func updateSourceState(
        id: String,
        expectedGeneration: UInt64? = nil,
        transform: @Sendable (inout UserApiSource) -> Void
    ) async {
        let updated: Bool = withLock {
            if let expectedGeneration, (runtimeGenerations[id] ?? 0) != expectedGeneration {
                return false
            }
            sourcesSnapshot = sourcesSnapshot.map { item in
                guard item.id == id else { return item }
                var copy = item
                transform(&copy)
                return copy
            }
            return true
        }
        if updated {
            await publishCurrentSnapshot()
        }
    }

    private func withLock<T>(_ body: () -> T) -> T {
        lock.lock()
        defer { lock.unlock() }
        return body()
    }
}

private final class PrunedSetBox: @unchecked Sendable {
    private let lock = NSLock()
    private var items: Set<String>

    init(initial: Set<String> = []) {
        self.items = initial
    }

    func insert(_ key: String) {
        lock.lock()
        items.insert(key)
        lock.unlock()
    }

    func contains(_ key: String) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        return items.contains(key)
    }
}

private final class MissCounterBox: @unchecked Sendable {
    private let lock = NSLock()
    private var counts: [String: Int] = [:]

    func increment(_ key: String) -> Int {
        lock.lock()
        defer { lock.unlock() }
        let next = (counts[key] ?? 0) + 1
        counts[key] = next
        return next
    }

    func count(for key: String) -> Int {
        lock.lock()
        defer { lock.unlock() }
        return counts[key] ?? 0
    }
}

private struct FailureBreakdownSnapshot: Sendable {
    let timeoutOrNetworkFailureCount: Int
    let explicitResourceMissCount: Int
}

private final class FailureBreakdownBox: @unchecked Sendable {
    private let lock = NSLock()
    private var timeoutOrNetworkFailureCount: Int = 0
    private var explicitResourceMissCount: Int = 0
    private var onExplicitMiss: (@Sendable () -> Void)?

    func setOnExplicitMiss(_ handler: (@Sendable () -> Void)?) {
        lock.lock()
        onExplicitMiss = handler
        lock.unlock()
    }

    func recordTimeoutOrNetworkFailure() {
        lock.lock()
        timeoutOrNetworkFailureCount += 1
        lock.unlock()
    }

    func recordExplicitResourceMiss() {
        let callback: (@Sendable () -> Void)? = {
            lock.lock()
            defer { lock.unlock() }
            explicitResourceMissCount += 1
            return onExplicitMiss
        }()
        callback?()
    }

    func snapshot() -> FailureBreakdownSnapshot {
        lock.lock()
        defer { lock.unlock() }
        return FailureBreakdownSnapshot(
            timeoutOrNetworkFailureCount: timeoutOrNetworkFailureCount,
            explicitResourceMissCount: explicitResourceMissCount
        )
    }
}

private enum HedgedRaceOutcome: Sendable {
    case primary(ResolvedStream?, hedgeAlreadyRunning: Bool)
    case hedge(ResolvedStream?)
}

private final class HedgedRaceStateBox: @unchecked Sendable {
    private let lock = NSLock()
    private var primaryFinished = false
    private var hedgeTriggered = false

    func markPrimaryFinished() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        primaryFinished = true
        return hedgeTriggered
    }

    func tryBeginHedge() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        guard !primaryFinished else { return false }
        hedgeTriggered = true
        return true
    }

    var isPrimaryFinished: Bool {
        lock.lock()
        defer { lock.unlock() }
        return primaryFinished
    }
}

private final class CrossPlatformPrefetchBox: @unchecked Sendable {
    private let lock = NSLock()
    private var task: Task<[Track], Never>?
    private var completedTracks: [Track]?
    private var cancelled = false

    @discardableResult
    func startOrGet(_ operation: @escaping @Sendable () async -> [Track]) -> Task<[Track], Never>? {
        lock.lock()
        defer { lock.unlock() }
        if let existing = task {
            return existing
        }
        guard !cancelled else { return nil }
        let created = Task<[Track], Never> { [weak self] in
            let tracks = await operation()
            self?.markCompleted(tracks)
            return tracks
        }
        task = created
        return created
    }

    private func markCompleted(_ tracks: [Track]) {
        lock.lock()
        if !cancelled {
            completedTracks = tracks
        }
        lock.unlock()
    }

    func completedResult() -> [Track]? {
        lock.lock()
        defer { lock.unlock() }
        return completedTracks
    }

    func activeTask() -> Task<[Track], Never>? {
        lock.lock()
        defer { lock.unlock() }
        return task
    }

    func cancel() {
        let toCancel: Task<[Track], Never>? = {
            lock.lock()
            defer { lock.unlock() }
            cancelled = true
            return task
        }()
        toCancel?.cancel()
    }
}

private final class TrackListBox: @unchecked Sendable {
    private let lock = NSLock()
    private var items: [Track] = []

    func append(contentsOf newItems: [Track]) {
        lock.lock()
        items.append(contentsOf: newItems)
        lock.unlock()
    }

    func snapshot() -> [Track] {
        lock.lock()
        defer { lock.unlock() }
        return items
    }
}

private final class TimedOutFallbackBox: @unchecked Sendable {
    private let lock = NSLock()
    private var stored: ResolvedStream?

    func recordIfEmpty(_ stream: ResolvedStream) {
        lock.lock()
        if stored == nil {
            stored = stream
        }
        lock.unlock()
    }

    func value() -> ResolvedStream? {
        lock.lock()
        defer { lock.unlock() }
        return stored
    }
}
