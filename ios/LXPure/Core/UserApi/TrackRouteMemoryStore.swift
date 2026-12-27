import Foundation

struct TrackRouteHint: Codable, Equatable, Sendable {
    let trackId: String
    let sourceId: String
    let resolvedTrack: Track
    let savedAtMs: Int64
}

private struct TrackRouteMemorySnapshot: Codable, Sendable {
    let version: Int
    let entries: [TrackRouteHint]

    init(version: Int = 1, entries: [TrackRouteHint] = []) {
        self.version = version
        self.entries = entries
    }
}

/// Lightweight, atomic JSON store remembering the last verified playable `(resolvedTrack, sourceId)`
/// route per original `trackId` so replays from history, favorites, playlists, and search resolve
/// immediately without re-probing dead sources or repeating cross-platform searches.
final class TrackRouteMemoryStore: @unchecked Sendable {
    static let fileName = "track_route_memory_v1.json"
    static let maxEntries = 300
    static let defaultTtlMs: Int64 = 30 * 24 * 60 * 60 * 1000
    private static let maxFutureSkewMs: Int64 = 86_400_000

    private let baseDirectoryURL: URL?
    private let maxEntries: Int
    private let ttlMs: Int64
    private let nowMs: @Sendable () -> Int64
    private let ioQueue = DispatchQueue(label: "com.lxpure.trackroutememory.io", qos: .utility)

    private let lock = NSLock()
    private var loaded = false
    private var entriesByTrackId: [String: TrackRouteHint] = [:]
    private var recencyOrder: [String] = []
    private var persistGeneration: UInt64 = 0

    init(
        baseDirectoryURL: URL? = nil,
        maxEntries: Int = TrackRouteMemoryStore.maxEntries,
        ttlMs: Int64 = TrackRouteMemoryStore.defaultTtlMs,
        nowMs: @escaping @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }
    ) {
        self.baseDirectoryURL = baseDirectoryURL
        self.maxEntries = max(maxEntries, 1)
        self.ttlMs = max(ttlMs, 1)
        self.nowMs = nowMs
    }

    static func defaultBaseDirectoryURL() -> URL? {
        FileManager.default
            .urls(for: .applicationSupportDirectory, in: .userDomainMask)
            .first?
            .appendingPathComponent("LXPure", isDirectory: true)
    }

    private var storageFileURL: URL? {
        baseDirectoryURL?.appendingPathComponent(Self.fileName)
    }

    func get(trackId: String) -> TrackRouteHint? {
        let key = trackId.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !key.isEmpty else { return nil }

        let (result, pendingWrite): (TrackRouteHint?, (UInt64, TrackRouteMemorySnapshot)?) = withLock {
            ensureLoadedLocked()
            guard let hint = entriesByTrackId[key] else {
                return (nil, nil)
            }
            let now = nowMs()
            if isExpired(hint, now: now) {
                entriesByTrackId.removeValue(forKey: key)
                recencyOrder.removeAll { $0 == key }
                return (nil, preparePersistLocked())
            }
            // Refresh in-memory LRU recency without extending savedAtMs TTL.
            touchRecencyLocked(key)
            return (hint, nil)
        }

        if let (gen, snapshot) = pendingWrite {
            schedulePersist(generation: gen, snapshot: snapshot)
        }
        return result
    }

    func record(trackId: String, sourceId: String, resolvedTrack: Track) {
        let cleanTrackId = trackId.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanSourceId = sourceId.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanTrackId.isEmpty, !cleanSourceId.isEmpty else { return }

        var compactTrack = resolvedTrack
        compactTrack.alternates = []

        let pendingWrite: (UInt64, TrackRouteMemorySnapshot)? = withLock {
            ensureLoadedLocked()
            let now = nowMs()
            pruneExpiredLocked(now: now)
            let hint = TrackRouteHint(
                trackId: cleanTrackId,
                sourceId: cleanSourceId,
                resolvedTrack: compactTrack,
                savedAtMs: now
            )
            entriesByTrackId[cleanTrackId] = hint
            touchRecencyLocked(cleanTrackId)
            trimToCapacityLocked()
            return preparePersistLocked()
        }

        if let (gen, snapshot) = pendingWrite {
            schedulePersist(generation: gen, snapshot: snapshot)
        }
    }

    func remove(trackId: String) {
        let key = trackId.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !key.isEmpty else { return }

        let pendingWrite: (UInt64, TrackRouteMemorySnapshot)? = withLock {
            ensureLoadedLocked()
            guard entriesByTrackId.removeValue(forKey: key) != nil else {
                return nil
            }
            recencyOrder.removeAll { $0 == key }
            return preparePersistLocked()
        }

        if let (gen, snapshot) = pendingWrite {
            schedulePersist(generation: gen, snapshot: snapshot)
        }
    }

    func removeBySourceId(_ sourceId: String) {
        let key = sourceId.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !key.isEmpty else { return }

        let pendingWrite: (UInt64, TrackRouteMemorySnapshot)? = withLock {
            ensureLoadedLocked()
            let matchingTrackIds = entriesByTrackId.compactMap { entryKey, hint in
                hint.sourceId == key ? entryKey : nil
            }
            guard !matchingTrackIds.isEmpty else {
                return nil
            }
            let matchingSet = Set(matchingTrackIds)
            for trackId in matchingSet {
                entriesByTrackId.removeValue(forKey: trackId)
            }
            recencyOrder.removeAll { matchingSet.contains($0) }
            return preparePersistLocked()
        }

        if let (gen, snapshot) = pendingWrite {
            schedulePersist(generation: gen, snapshot: snapshot)
        }
    }

    func clear() {
        let pendingWrite: (UInt64, TrackRouteMemorySnapshot)? = withLock {
            ensureLoadedLocked()
            let hadEntries = !entriesByTrackId.isEmpty
            entriesByTrackId.removeAll()
            recencyOrder.removeAll()
            return hadEntries ? preparePersistLocked() : nil
        }

        if let (gen, snapshot) = pendingWrite {
            schedulePersist(generation: gen, snapshot: snapshot)
        }
    }

    func persistNowForTesting() {
        guard let baseDir = baseDirectoryURL else { return }
        ioQueue.sync {
            let snapshot: TrackRouteMemorySnapshot = self.withLock {
                self.ensureLoadedLocked()
                let now = self.nowMs()
                self.pruneExpiredLocked(now: now)
                self.trimToCapacityLocked()
                self.persistGeneration &+= 1
                return self.buildSnapshotLocked()
            }
            Self.writeSnapshotAtomically(snapshot, baseDirectoryURL: baseDir)
        }
    }

    private func ensureLoadedLocked() {
        guard !loaded else { return }
        loaded = true
        guard let fileURL = storageFileURL,
              FileManager.default.fileExists(atPath: fileURL.path) else {
            return
        }
        do {
            let data = try Data(contentsOf: fileURL)
            let snapshot = try JSONDecoder().decode(TrackRouteMemorySnapshot.self, from: data)
            let now = nowMs()
            for entry in snapshot.entries {
                let cleanTrackId = entry.trackId.trimmingCharacters(in: .whitespacesAndNewlines)
                let cleanSourceId = entry.sourceId.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !cleanTrackId.isEmpty, !cleanSourceId.isEmpty else { continue }
                guard !isExpired(entry, now: now) else { continue }
                var compactTrack = entry.resolvedTrack
                compactTrack.alternates = []
                let sanitized = TrackRouteHint(
                    trackId: cleanTrackId,
                    sourceId: cleanSourceId,
                    resolvedTrack: compactTrack,
                    savedAtMs: entry.savedAtMs
                )
                entriesByTrackId[cleanTrackId] = sanitized
                touchRecencyLocked(cleanTrackId)
            }
            trimToCapacityLocked()
        } catch {
            // Safely ignore corrupt JSON; next record() overwrites with a valid snapshot.
        }
    }

    private func isExpired(_ hint: TrackRouteHint, now: Int64) -> Bool {
        if hint.savedAtMs > now && (hint.savedAtMs - now) > Self.maxFutureSkewMs {
            return true
        }
        if now > hint.savedAtMs && (now - hint.savedAtMs) > ttlMs {
            return true
        }
        return false
    }

    private func pruneExpiredLocked(now: Int64) {
        let expiredKeys = entriesByTrackId.compactMap { key, hint in
            isExpired(hint, now: now) ? key : nil
        }
        guard !expiredKeys.isEmpty else { return }
        let expiredSet = Set(expiredKeys)
        for key in expiredSet {
            entriesByTrackId.removeValue(forKey: key)
        }
        recencyOrder.removeAll { expiredSet.contains($0) }
    }

    private func touchRecencyLocked(_ trackId: String) {
        recencyOrder.removeAll { $0 == trackId }
        recencyOrder.append(trackId)
    }

    private func trimToCapacityLocked() {
        while recencyOrder.count > maxEntries {
            let oldest = recencyOrder.removeFirst()
            entriesByTrackId.removeValue(forKey: oldest)
        }
    }

    private func buildSnapshotLocked() -> TrackRouteMemorySnapshot {
        TrackRouteMemorySnapshot(
            version: 1,
            entries: recencyOrder.compactMap { entriesByTrackId[$0] }
        )
    }

    private func preparePersistLocked() -> (UInt64, TrackRouteMemorySnapshot)? {
        guard baseDirectoryURL != nil else { return nil }
        persistGeneration &+= 1
        return (persistGeneration, buildSnapshotLocked())
    }

    private func schedulePersist(generation: UInt64, snapshot: TrackRouteMemorySnapshot) {
        guard let baseDir = baseDirectoryURL else { return }
        ioQueue.async { [weak self] in
            guard let self else { return }
            let isLatest = self.withLock { self.persistGeneration == generation }
            guard isLatest else { return }
            Self.writeSnapshotAtomically(snapshot, baseDirectoryURL: baseDir)
        }
    }

    private static func writeSnapshotAtomically(_ snapshot: TrackRouteMemorySnapshot, baseDirectoryURL: URL) {
        do {
            try FileManager.default.createDirectory(at: baseDirectoryURL, withIntermediateDirectories: true)
            let data = try JSONEncoder().encode(snapshot)
            let fileURL = baseDirectoryURL.appendingPathComponent(Self.fileName)
            try data.write(to: fileURL, options: .atomic)
        } catch {
            // Best-effort persistence; never fail playback on disk write errors.
        }
    }

    private func withLock<T>(_ body: () -> T) -> T {
        lock.lock()
        defer { lock.unlock() }
        return body()
    }
}
