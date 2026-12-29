import Foundation
import XCTest
@testable import LXPure

private final class ShufflePlayOfflineStubURLProtocol: URLProtocol {
    override class func canInit(with request: URLRequest) -> Bool {
        true
    }

    override class func canonicalRequest(for request: URLRequest) -> URLRequest {
        request
    }

    override func startLoading() {
        client?.urlProtocol(self, didFailWithError: URLError(.notConnectedToInternet))
    }

    override func stopLoading() {}
}

private struct SeededRandomNumberGenerator: RandomNumberGenerator {
    private var state: UInt64

    init(seed: UInt64) {
        self.state = seed == 0 ? 0x9E37_79B9_7F4A_7C15 : seed
    }

    mutating func next() -> UInt64 {
        state &+= 0x9E37_79B9_7F4A_7C15
        var z = state
        z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
        z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
        return z ^ (z >> 31)
    }
}

final class PlaylistShufflePlayTests: XCTestCase {
    private var tempDirs: [URL] = []
    private var userDefaultsSuites: [String] = []

    override func tearDown() {
        for suite in userDefaultsSuites {
            UserDefaults(suiteName: suite)?.removePersistentDomain(forName: suite)
        }
        userDefaultsSuites.removeAll()
        for dir in tempDirs {
            try? FileManager.default.removeItem(at: dir)
        }
        tempDirs.removeAll()
        super.tearDown()
    }

    private func makeTestPlayerWithStore() async throws -> (player: PlayerController, sessionStore: PlaybackSessionStore) {
        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("LXPureShufflePlayTests_\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
        tempDirs.append(tempDir)

        let cfg = URLSessionConfiguration.ephemeral
        cfg.protocolClasses = [ShufflePlayOfflineStubURLProtocol.self]
        cfg.timeoutIntervalForRequest = 2
        cfg.timeoutIntervalForResource = 4
        let session = URLSession(configuration: cfg)

        let suiteName = "com.lxpure.shuffleplay.tests.\(UUID().uuidString)"
        userDefaultsSuites.append(suiteName)
        let defaults = UserDefaults(suiteName: suiteName)!

        let advisor = NetworkQualityAdvisor(
            startMonitoring: false,
            initialConnected: false,
            initialMetered: false
        )
        let settingsStore = await MainActor.run { SettingsStore(defaults: defaults) }
        let libraryStore = await MainActor.run {
            LibraryStore(baseDirectory: tempDir.appendingPathComponent("lib", isDirectory: true))
        }
        let sessionStore = PlaybackSessionStore(
            baseDirectory: tempDir.appendingPathComponent("session", isDirectory: true)
        )
        let audioCache = AudioCacheManager(
            session: session,
            cacheDirectory: tempDir.appendingPathComponent("cache", isDirectory: true)
        )
        let aggregator = MusicAggregator(session: session)
        let userApi = UserApiManager(
            libraryStore: libraryStore,
            session: session,
            aggregator: aggregator,
            networkAdvisor: advisor,
            routeMemoryStore: TrackRouteMemoryStore(baseDirectoryURL: nil)
        )
        let downloadManager = DownloadManager(
            libraryStore: libraryStore,
            session: session,
            userApiManager: userApi
        )
        await userApi.awaitInitialLoadIfNeeded(timeoutSec: 2.0)

        let player = await MainActor.run {
            PlayerController(
                networkAdvisor: advisor,
                audioCacheManager: audioCache,
                settingsStore: settingsStore,
                libraryStore: libraryStore,
                playbackSessionStore: sessionStore,
                userApiManager: userApi,
                musicAggregator: aggregator,
                downloadManager: downloadManager,
                autoSkipDelayNs: 60_000_000_000
            )
        }
        return (player, sessionStore)
    }

    private func makeTestPlayer() async throws -> PlayerController {
        try await makeTestPlayerWithStore().player
    }

    private func makeSampleTracks(count: Int = 6, prefix: String = "track") -> [Track] {
        (0..<count).map { idx in
            Track(
                id: "\(prefix)_\(idx)",
                title: "Song \(idx)",
                artist: "Artist \(idx)",
                album: "Album \(idx)",
                source: .wy,
                songmid: "\(idx)",
                durationMs: 200_000 + Int64(idx) * 5_000,
                artistNames: ["Artist \(idx)"]
            )
        }
    }

    @MainActor
    private func setRepeatMode(of player: PlayerController, to target: RepeatMode) {
        var guardSteps = 0
        while player.state.repeatMode != target && guardSteps < RepeatMode.allCases.count {
            player.cycleRepeatMode()
            guardSteps += 1
        }
        XCTAssertEqual(player.state.repeatMode, target)
    }

    // MARK: - pickShuffleStartIndex Pure Contract

    func testPickShuffleStartIndexEmptyAndSingleTrackBoundaries() {
        var rng = SeededRandomNumberGenerator(seed: 101)

        XCTAssertNil(PlayerController.pickShuffleStartIndex(tracks: [], currentTrackId: nil, using: &rng))
        XCTAssertNil(PlayerController.pickShuffleStartIndex(tracks: [], currentTrackId: "track_0", using: &rng))
        XCTAssertNil(PlayerController.pickShuffleStartIndex(tracks: [], currentTrackId: nil))

        let single = makeSampleTracks(count: 1)
        XCTAssertEqual(PlayerController.pickShuffleStartIndex(tracks: single, currentTrackId: nil, using: &rng), 0)
        XCTAssertEqual(PlayerController.pickShuffleStartIndex(tracks: single, currentTrackId: "other", using: &rng), 0)
        XCTAssertEqual(PlayerController.pickShuffleStartIndex(tracks: single, currentTrackId: single[0].id, using: &rng), 0)
        XCTAssertEqual(PlayerController.pickShuffleStartIndex(tracks: single, currentTrackId: single[0].id), 0)
    }

    func testPickShuffleStartIndexWithoutCurrentTrackCoversAllIndices() {
        let tracks = makeSampleTracks(count: 5)
        var rng = SeededRandomNumberGenerator(seed: 2026)
        var seen = Set<Int>()

        for _ in 0..<200 {
            guard let picked = PlayerController.pickShuffleStartIndex(
                tracks: tracks,
                currentTrackId: nil,
                using: &rng
            ) else {
                XCTFail("Expected non-nil index for non-empty track list")
                return
            }
            XCTAssertTrue((0..<tracks.count).contains(picked))
            seen.insert(picked)
        }
        XCTAssertEqual(seen, Set(0..<tracks.count))

        let defaultPicked = PlayerController.pickShuffleStartIndex(tracks: tracks, currentTrackId: nil)
        XCTAssertNotNil(defaultPicked)
        if let defaultPicked {
            XCTAssertTrue((0..<tracks.count).contains(defaultPicked))
        }
    }

    func testPickShuffleStartIndexNeverPicksCurrentTrackWhenAlternativesExist() {
        var rng = SeededRandomNumberGenerator(seed: 42)

        // Two-track minimal case must deterministically pick the other track
        let pair = makeSampleTracks(count: 2)
        for _ in 0..<50 {
            XCTAssertEqual(
                PlayerController.pickShuffleStartIndex(tracks: pair, currentTrackId: pair[0].id, using: &rng),
                1
            )
            XCTAssertEqual(
                PlayerController.pickShuffleStartIndex(tracks: pair, currentTrackId: pair[1].id, using: &rng),
                0
            )
        }

        // Five-track case never picks currentTrackId and covers every other index
        let tracks = makeSampleTracks(count: 5)
        for currentIdx in 0..<tracks.count {
            var seen = Set<Int>()
            for _ in 0..<100 {
                let picked = PlayerController.pickShuffleStartIndex(
                    tracks: tracks,
                    currentTrackId: tracks[currentIdx].id,
                    using: &rng
                )
                XCTAssertNotNil(picked)
                if let picked {
                    XCTAssertNotEqual(picked, currentIdx, "Shuffle start must avoid currently playing track")
                    XCTAssertTrue((0..<tracks.count).contains(picked))
                    seen.insert(picked)
                }
            }
            let expected = Set(0..<tracks.count).subtracting([currentIdx])
            XCTAssertEqual(seen, expected)
        }
    }

    func testPickShuffleStartIndexAllDuplicateIdsFallsBackSafely() {
        let duplicateTracks = (0..<3).map { idx in
            Track(
                id: "same_dup_id",
                title: "Duplicate \(idx)",
                artist: "Artist",
                source: .wy,
                songmid: "\(idx)"
            )
        }
        var rng = SeededRandomNumberGenerator(seed: 999)
        var seen = Set<Int>()

        for _ in 0..<100 {
            let picked = PlayerController.pickShuffleStartIndex(
                tracks: duplicateTracks,
                currentTrackId: "same_dup_id",
                using: &rng
            )
            XCTAssertNotNil(picked)
            if let picked {
                XCTAssertTrue((0..<duplicateTracks.count).contains(picked))
                seen.insert(picked)
            }
        }
        XCTAssertEqual(seen, Set(0..<duplicateTracks.count))
    }

    // MARK: - shufflePlayTracks Contract

    @MainActor
    func testShufflePlayTracksSwitchesFromAllFourModesAvoidsCurrentTrackAndPreservesSource() async throws {
        let player = try await makeTestPlayer()
        defer { player.clearQueue() }

        let tracks = makeSampleTracks(count: 6, prefix: "pl")
        let source = PlaybackQueueSource(
            type: .userPlaylist,
            title: "我的随机歌单",
            userPlaylistId: 88
        )
        var rng = SeededRandomNumberGenerator(seed: 777)

        for initialMode in RepeatMode.allCases {
            player.playTracks(tracks, startIndex: 2, queueSource: source)
            setRepeatMode(of: player, to: initialMode)
            XCTAssertEqual(player.state.currentTrack?.id, tracks[2].id)

            player.shufflePlayTracks(tracks, queueSource: source, using: &rng)

            XCTAssertEqual(
                player.state.repeatMode,
                .shuffle,
                "shufflePlayTracks must switch repeatMode to .shuffle from \(initialMode)"
            )
            XCTAssertEqual(player.state.queue, tracks)
            XCTAssertTrue((0..<tracks.count).contains(player.state.currentIndex))
            XCTAssertNotEqual(
                player.state.currentTrack?.id,
                tracks[2].id,
                "Multi-track shufflePlayTracks must avoid repeating the currently playing track"
            )
            XCTAssertEqual(player.state.queueSource, source)
            XCTAssertEqual(player.state.positionMs, 0)
            XCTAssertEqual(player.progress.positionMs, 0)
            XCTAssertEqual(player.state.durationMs, tracks[player.state.currentIndex].durationMs)
            XCTAssertTrue(player.state.canSkipNext)
            XCTAssertTrue(player.state.canSkipPrevious)
        }

        // Verify default RNG overload works identically
        let favSource = PlaybackQueueSource(type: .favorites, title: "我喜欢的")
        let beforeTrackId = player.state.currentTrack?.id
        player.shufflePlayTracks(tracks, queueSource: favSource)
        XCTAssertEqual(player.state.repeatMode, .shuffle)
        XCTAssertEqual(player.state.queue, tracks)
        XCTAssertEqual(player.state.queueSource, favSource)
        XCTAssertNotEqual(player.state.currentTrack?.id, beforeTrackId)
    }

    @MainActor
    func testShufflePlayTracksFirstRoundTraversesAllTracksWithoutOmissionOrAdjacentRepeat() async throws {
        let player = try await makeTestPlayer()
        defer { player.clearQueue() }

        let tracks = makeSampleTracks(count: 8, prefix: "round")
        let source = PlaybackQueueSource(type: .favorites, title: "我喜欢的")
        var rng = SeededRandomNumberGenerator(seed: 314159)

        player.shufflePlayTracks(tracks, queueSource: source, using: &rng)
        XCTAssertEqual(player.state.repeatMode, .shuffle)

        var visited: Set<Int> = [player.state.currentIndex]
        var previousIndex = player.state.currentIndex

        for _ in 1..<tracks.count {
            player.next(isAutoAdvance: false)
            let nextIndex = player.state.currentIndex
            XCTAssertTrue((0..<tracks.count).contains(nextIndex))
            XCTAssertNotEqual(nextIndex, previousIndex, "Adjacent shuffle tracks must not repeat")
            XCTAssertFalse(visited.contains(nextIndex), "First shuffle round must not revisit index \(nextIndex)")
            visited.insert(nextIndex)
            previousIndex = nextIndex
        }

        XCTAssertEqual(visited, Set(0..<tracks.count), "First shuffle round must cover every track in queue")

        // Entering the second round must also avoid repeating the boundary track
        player.next(isAutoAdvance: false)
        XCTAssertNotEqual(player.state.currentIndex, previousIndex)
    }

    @MainActor
    func testShufflePlayTracksPersistsShuffleModeToPlaybackSessionStore() async throws {
        let (player, sessionStore) = try await makeTestPlayerWithStore()
        defer { player.clearQueue() }

        let tracks = makeSampleTracks(count: 5, prefix: "persist")
        let source = PlaybackQueueSource(
            type: .onlinePlaylist,
            title: "精选歌单",
            onlinePlaylist: OnlinePlaylist(id: "pl_1", name: "精选歌单", source: .wy)
        )
        var rng = SeededRandomNumberGenerator(seed: 2025)

        player.shufflePlayTracks(tracks, queueSource: source, using: &rng)
        let expectedIndex = player.state.currentIndex

        sessionStore.flush()
        let restored = sessionStore.loadSession()
        XCTAssertNotNil(restored)
        XCTAssertEqual(restored?.repeatMode, .shuffle)
        XCTAssertEqual(restored?.queue, tracks)
        XCTAssertEqual(restored?.currentIndex, expectedIndex)
        XCTAssertEqual(restored?.queueSource, source)
    }

    @MainActor
    func testShufflePlayTracksSingleTrackStartsAtZeroInShuffleMode() async throws {
        let player = try await makeTestPlayer()
        defer { player.clearQueue() }

        let single = makeSampleTracks(count: 1, prefix: "solo")
        let source = PlaybackQueueSource(type: .local, title: "本地音乐")
        setRepeatMode(of: player, to: .sequential)

        var rng = SeededRandomNumberGenerator(seed: 12)
        player.shufflePlayTracks(single, queueSource: source, using: &rng)

        XCTAssertEqual(player.state.repeatMode, .shuffle)
        XCTAssertEqual(player.state.queue, single)
        XCTAssertEqual(player.state.currentIndex, 0)
        XCTAssertEqual(player.state.currentTrack?.id, single[0].id)
        XCTAssertEqual(player.state.queueSource, source)
    }

    // MARK: - Empty Track List No-Op

    @MainActor
    func testEmptyTrackListIsNoOpForBothShufflePlayAndPlayAll() async throws {
        let player = try await makeTestPlayer()
        defer { player.clearQueue() }

        let ignoredSource = PlaybackQueueSource(type: .downloads, title: "离线下载")
        var rng = SeededRandomNumberGenerator(seed: 55)

        // Idle player stays empty with default .listLoop
        player.shufflePlayTracks([], queueSource: ignoredSource, using: &rng)
        XCTAssertTrue(player.state.queue.isEmpty)
        XCTAssertEqual(player.state.currentIndex, -1)
        XCTAssertEqual(player.state.repeatMode, .listLoop)
        XCTAssertNil(player.state.queueSource)

        player.playAllTracks([], queueSource: ignoredSource)
        XCTAssertTrue(player.state.queue.isEmpty)
        XCTAssertEqual(player.state.currentIndex, -1)
        XCTAssertEqual(player.state.repeatMode, .listLoop)
        XCTAssertNil(player.state.queueSource)

        // Active player in .singleLoop is completely untouched by empty calls
        let tracks = makeSampleTracks(count: 4, prefix: "active")
        let activeSource = PlaybackQueueSource(type: .history, title: "最近播放")
        player.playTracks(tracks, startIndex: 2, queueSource: activeSource)
        setRepeatMode(of: player, to: .singleLoop)

        player.shufflePlayTracks([], queueSource: ignoredSource, using: &rng)
        XCTAssertEqual(player.state.queue, tracks)
        XCTAssertEqual(player.state.currentIndex, 2)
        XCTAssertEqual(player.state.repeatMode, .singleLoop)
        XCTAssertEqual(player.state.queueSource, activeSource)

        player.playAllTracks([], queueSource: ignoredSource)
        XCTAssertEqual(player.state.queue, tracks)
        XCTAssertEqual(player.state.currentIndex, 2)
        XCTAssertEqual(player.state.repeatMode, .singleLoop)
        XCTAssertEqual(player.state.queueSource, activeSource)

        // Active player in .shuffle is also untouched by empty playAllTracks
        setRepeatMode(of: player, to: .shuffle)
        player.playAllTracks([], queueSource: ignoredSource)
        XCTAssertEqual(player.state.repeatMode, .shuffle)
        XCTAssertEqual(player.state.currentIndex, 2)
        XCTAssertEqual(player.state.queue, tracks)
    }

    // MARK: - playAllTracks 4-Mode Contract

    @MainActor
    func testPlayAllTracksFourRepeatModeContractStartsFromZero() async throws {
        let (player, sessionStore) = try await makeTestPlayerWithStore()
        defer { player.clearQueue() }

        let tracks = makeSampleTracks(count: 5, prefix: "all")
        let source = PlaybackQueueSource(type: .favorites, title: "我喜欢的")

        let expectations: [(initial: RepeatMode, expected: RepeatMode)] = [
            (.listLoop, .listLoop),
            (.sequential, .sequential),
            (.shuffle, .listLoop),
            (.singleLoop, .listLoop)
        ]

        for (initial, expected) in expectations {
            player.playTracks(tracks, startIndex: 3, queueSource: source)
            setRepeatMode(of: player, to: initial)

            player.playAllTracks(tracks, queueSource: source)

            XCTAssertEqual(
                player.state.repeatMode,
                expected,
                "playAllTracks from \(initial) must result in \(expected)"
            )
            XCTAssertEqual(player.state.queue, tracks)
            XCTAssertEqual(player.state.currentIndex, 0)
            XCTAssertEqual(player.state.currentTrack?.id, tracks[0].id)
            XCTAssertEqual(player.state.queueSource, source)
            XCTAssertEqual(player.state.positionMs, 0)

            sessionStore.flush()
            XCTAssertEqual(sessionStore.loadSession()?.repeatMode, expected)
            XCTAssertEqual(sessionStore.loadSession()?.currentIndex, 0)
        }

        // After exiting .shuffle into .listLoop via playAllTracks, next() progresses sequentially 0 -> 1 -> 2
        setRepeatMode(of: player, to: .shuffle)
        player.playAllTracks(tracks, queueSource: source)
        XCTAssertEqual(player.state.repeatMode, .listLoop)
        XCTAssertEqual(player.state.currentIndex, 0)
        player.next(isAutoAdvance: false)
        XCTAssertEqual(player.state.currentIndex, 1)
        player.next(isAutoAdvance: false)
        XCTAssertEqual(player.state.currentIndex, 2)
    }

    // MARK: - Regression Guards & A1 Adversarial Stress

    @MainActor
    func testSingleTrackPlayTracksPreservesRepeatModeIncludingShuffleAndSingleLoop() async throws {
        let player = try await makeTestPlayer()
        defer { player.clearQueue() }

        let tracks = makeSampleTracks(count: 5, prefix: "single_tap")
        let source = PlaybackQueueSource(
            type: .userPlaylist,
            title: "回归验证歌单",
            userPlaylistId: 123
        )

        for mode in RepeatMode.allCases {
            player.playTracks(tracks, startIndex: 0, queueSource: source)
            setRepeatMode(of: player, to: mode)

            let targetIndex = 3
            player.playTracks(tracks, startIndex: targetIndex, queueSource: source)

            XCTAssertEqual(
                player.state.repeatMode,
                mode,
                "Single-track playTracks must preserve existing repeatMode \(mode)"
            )
            XCTAssertEqual(player.state.currentIndex, targetIndex)
            XCTAssertEqual(player.state.currentTrack?.id, tracks[targetIndex].id)
            XCTAssertEqual(player.state.queue, tracks)
            XCTAssertEqual(player.state.queueSource, source)
        }
    }

    @MainActor
    func testRapidAlternatingPlayAllShuffleAndSingleTapStaysConsistentA1() async throws {
        let (player, sessionStore) = try await makeTestPlayerWithStore()
        defer { player.clearQueue() }

        var rng = SeededRandomNumberGenerator(seed: 20261229)

        // Part 1: Single-track list rapid mode flip while resolveTask is in-flight
        // Verifies the rapid double-tap guard includes repeatMode equality and never swallows mode changes.
        let single = makeSampleTracks(count: 1, prefix: "single_flip")
        let singleSource = PlaybackQueueSource(type: .downloads, title: "离线下载")

        player.playAllTracks(single, queueSource: singleSource)
        XCTAssertEqual(player.state.repeatMode, .listLoop)
        XCTAssertEqual(player.state.currentIndex, 0)

        player.shufflePlayTracks(single, queueSource: singleSource, using: &rng)
        XCTAssertEqual(player.state.repeatMode, .shuffle)
        XCTAssertEqual(player.state.currentIndex, 0)

        player.playAllTracks(single, queueSource: singleSource)
        XCTAssertEqual(player.state.repeatMode, .listLoop)
        XCTAssertEqual(player.state.currentIndex, 0)

        // Part 2: Multi-track list rapid alternating operations
        let tracks = makeSampleTracks(count: 6, prefix: "stress")
        let board = LeaderboardItem(
            id: "hot",
            bangId: "3778678",
            name: "热歌榜",
            subtitle: "热门榜单",
            source: .wy,
            accentHex: 0x38BDF8
        )
        let boardSource = PlaybackQueueSource(type: .leaderboard, title: board.name, leaderboard: board)

        player.playAllTracks(tracks, queueSource: boardSource)
        XCTAssertEqual(player.state.repeatMode, .listLoop)
        XCTAssertEqual(player.state.currentIndex, 0)

        player.shufflePlayTracks(tracks, queueSource: boardSource, using: &rng)
        XCTAssertEqual(player.state.repeatMode, .shuffle)
        XCTAssertNotEqual(player.state.currentIndex, 0)

        player.playTracks(tracks, startIndex: 4, queueSource: boardSource)
        XCTAssertEqual(player.state.repeatMode, .shuffle)
        XCTAssertEqual(player.state.currentIndex, 4)

        player.playAllTracks(tracks, queueSource: boardSource)
        XCTAssertEqual(player.state.repeatMode, .listLoop)
        XCTAssertEqual(player.state.currentIndex, 0)

        player.shufflePlayTracks(tracks, queueSource: boardSource, using: &rng)
        XCTAssertEqual(player.state.repeatMode, .shuffle)
        XCTAssertNotEqual(player.state.currentIndex, 0)
        XCTAssertEqual(player.state.queue, tracks)
        XCTAssertEqual(player.state.queueSource, boardSource)
        XCTAssertEqual(player.state.currentTrack?.id, tracks[player.state.currentIndex].id)

        // Post-stress navigation & persistence remain completely self-consistent
        var visited: Set<Int> = [player.state.currentIndex]
        for _ in 1..<tracks.count {
            player.next(isAutoAdvance: false)
            XCTAssertTrue((0..<tracks.count).contains(player.state.currentIndex))
            visited.insert(player.state.currentIndex)
        }
        XCTAssertEqual(visited, Set(0..<tracks.count))

        sessionStore.flush()
        let restored = sessionStore.loadSession()
        XCTAssertEqual(restored?.repeatMode, .shuffle)
        XCTAssertEqual(restored?.queue, tracks)
        XCTAssertEqual(restored?.queueSource, boardSource)
    }
}
