import Foundation
import XCTest
@testable import LXPure

final class PlaylistRenameTests: XCTestCase {
    private static func makeTempDir() throws -> URL {
        let dir = FileManager.default.temporaryDirectory
            .appendingPathComponent("LXPurePlaylistRenameTests_\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    private static func makeSampleTracks() -> [Track] {
        [
            Track(
                id: "wy_186016",
                title: "晴天",
                artist: "周杰伦",
                album: "叶惠美",
                source: .wy,
                songmid: "186016",
                durationMs: 269_000,
                coverUrl: "https://p1.music.126.net/track1.jpg"
            ),
            Track(
                id: "tx_0039MnYb0qxYhV",
                title: "稻香",
                artist: "周杰伦",
                album: "魔杰座",
                source: .tx,
                songmid: "0039MnYb0qxYhV",
                durationMs: 223_000,
                coverUrl: "https://y.gtimg.cn/track2.jpg"
            )
        ]
    }

    func testNormalizeRenamePlaylistNameValidationTrimTruncationAndUnicode() {
        // Blank / whitespace-only inputs must return nil (never silently fall back to "未命名歌单")
        XCTAssertNil(LibraryStore.normalizeRenamePlaylistName(""))
        XCTAssertNil(LibraryStore.normalizeRenamePlaylistName("   "))
        XCTAssertNil(LibraryStore.normalizeRenamePlaylistName("\t\n\r  \n"))

        // Leading and trailing whitespace/newlines trimmed; internal spaces preserved
        XCTAssertEqual(
            LibraryStore.normalizeRenamePlaylistName("  \n深夜通勤  Mix\t "),
            "深夜通勤  Mix"
        )

        // Exactly 60 characters preserved verbatim
        let exact60 = String(repeating: "歌", count: LibraryStore.maxPlaylistNameLength)
        XCTAssertEqual(exact60.count, 60)
        XCTAssertEqual(LibraryStore.normalizeRenamePlaylistName(exact60), exact60)

        // Over 60 characters truncated to 60
        let overlong = String(repeating: "A", count: 75)
        let normalizedOverlong = LibraryStore.normalizeRenamePlaylistName(overlong)
        XCTAssertEqual(normalizedOverlong, String(repeating: "A", count: 60))
        XCTAssertEqual(normalizedOverlong?.count, 60)

        // Truncation exposing trailing whitespace/newlines trims the new tail
        let prefix56 = String(repeating: "乐", count: 56)
        let boundaryWhitespace = prefix56 + "   \n  " + "超出部分"
        XCTAssertEqual(
            LibraryStore.normalizeRenamePlaylistName(boundaryWhitespace),
            prefix56
        )

        // Unicode, Emoji, accented Latin, and special symbols preserved cleanly
        let richUnicode = "  🎵 Café & Rock [FLAC] #1 / 夜曲*  "
        XCTAssertEqual(
            LibraryStore.normalizeRenamePlaylistName(richUnicode),
            "🎵 Café & Rock [FLAC] #1 / 夜曲*"
        )

        let overlongEmoji = String(repeating: "🎵", count: 65)
        let normalizedEmoji = LibraryStore.normalizeRenamePlaylistName(overlongEmoji)
        XCTAssertEqual(normalizedEmoji, String(repeating: "🎵", count: 60))
        XCTAssertEqual(normalizedEmoji?.count, 60)
    }

    func testNormalizePlaylistNameRegressionStillFallsBackToUnnamedForCreateFlow() {
        XCTAssertEqual(LibraryStore.normalizePlaylistName(""), "未命名歌单")
        XCTAssertEqual(LibraryStore.normalizePlaylistName("   \t\n  "), "未命名歌单")
        XCTAssertEqual(LibraryStore.normalizePlaylistName("  新建歌单  "), "新建歌单")

        let boundary = String(repeating: "B", count: 58) + "   tail"
        XCTAssertEqual(
            LibraryStore.normalizePlaylistName(boundary),
            String(repeating: "B", count: 58)
        )
    }

    @MainActor
    func testRenameCustomPlaylistPersistsAcrossReload() throws {
        let tempDir = try Self.makeTempDir()
        defer { try? FileManager.default.removeItem(at: tempDir) }
        let tracks = Self.makeSampleTracks()
        let store = LibraryStore(baseDirectory: tempDir)

        guard case .created(let playlistId, _, _) = store.createPlaylist(
            name: "初始自建歌单",
            description: "日常循环",
            tracks: tracks
        ) else {
            XCTFail("Expected playlist creation to succeed")
            return
        }

        let result = store.renamePlaylist(id: playlistId, newName: "  清晨通勤歌单 \n")
        XCTAssertEqual(result, .renamed("清晨通勤歌单"))
        XCTAssertEqual(store.userPlaylists.first(where: { $0.id == playlistId })?.name, "清晨通勤歌单")

        store.flushPendingWrites()
        let reloaded = LibraryStore(baseDirectory: tempDir)
        let persisted = try XCTUnwrap(reloaded.userPlaylists.first(where: { $0.id == playlistId }))
        XCTAssertEqual(persisted.name, "清晨通勤歌单")
        XCTAssertEqual(persisted.description, "日常循环")
        XCTAssertEqual(persisted.trackCount, tracks.count)
        XCTAssertEqual(reloaded.tracks(forPlaylistId: playlistId), tracks)
    }

    @MainActor
    func testRenameExternalImportedPlaylistPreservesAllMetadataAndTracks() throws {
        let tempDir = try Self.makeTempDir()
        defer { try? FileManager.default.removeItem(at: tempDir) }
        let tracks = Self.makeSampleTracks()
        let store = LibraryStore(baseDirectory: tempDir)

        let sourceUrl = "https://music.163.com/playlist?id=99887766"
        let coverUrl = "https://p1.music.126.net/external_cover.jpg"
        let description = "外部网易云精选歌单描述"

        guard case .created(let playlistId, _, _) = store.createPlaylist(
            name: "网易云原歌单名",
            description: description,
            coverUrl: coverUrl,
            sourceUrl: sourceUrl,
            tracks: tracks
        ) else {
            XCTFail("Expected external playlist creation to succeed")
            return
        }

        let before = try XCTUnwrap(store.userPlaylists.first(where: { $0.id == playlistId }))
        XCTAssertFalse(LibraryStore.isCustomPlaylist(sourceUrl: before.sourceUrl))

        let result = store.renamePlaylist(id: playlistId, newName: "我的外部珍藏")
        XCTAssertEqual(result, .renamed("我的外部珍藏"))

        let after = try XCTUnwrap(store.userPlaylists.first(where: { $0.id == playlistId }))
        XCTAssertEqual(after.id, before.id)
        XCTAssertEqual(after.name, "我的外部珍藏")
        XCTAssertEqual(after.sourceUrl, before.sourceUrl)
        XCTAssertEqual(after.coverUrl, before.coverUrl)
        XCTAssertEqual(after.description, before.description)
        XCTAssertEqual(after.createdAt, before.createdAt)
        XCTAssertEqual(after.trackCount, before.trackCount)
        XCTAssertFalse(LibraryStore.isCustomPlaylist(sourceUrl: after.sourceUrl))

        store.flushPendingWrites()
        let reloaded = LibraryStore(baseDirectory: tempDir)
        let persisted = try XCTUnwrap(reloaded.userPlaylists.first(where: { $0.id == playlistId }))
        XCTAssertEqual(persisted, after)
        XCTAssertEqual(reloaded.tracks(forPlaylistId: playlistId), tracks)
    }

    @MainActor
    func testRenamePlaylistUnchangedInvalidNameNotFoundAndDuplicateNames() throws {
        let tempDir = try Self.makeTempDir()
        defer { try? FileManager.default.removeItem(at: tempDir) }
        let sampleTracks = Self.makeSampleTracks()
        let tracksA = [sampleTracks[0]]
        let tracksB = [sampleTracks[1]]
        let store = LibraryStore(baseDirectory: tempDir)

        guard case .created(let idA, _, _) = store.createPlaylist(name: "通勤歌单", tracks: tracksA),
              case .created(let idB, _, _) = store.createPlaylist(name: "夜跑歌单", tracks: tracksB) else {
            XCTFail("Expected playlist creation to succeed")
            return
        }

        // Unchanged: exact match & whitespace-padded match
        XCTAssertEqual(store.renamePlaylist(id: idA, newName: "通勤歌单"), .unchanged)
        XCTAssertEqual(store.renamePlaylist(id: idA, newName: "  \t通勤歌单\n "), .unchanged)

        // Unchanged after 60-char truncation
        let sixtyChars = String(repeating: "曲", count: LibraryStore.maxPlaylistNameLength)
        XCTAssertEqual(store.renamePlaylist(id: idA, newName: sixtyChars), .renamed(sixtyChars))
        XCTAssertEqual(store.renamePlaylist(id: idA, newName: sixtyChars + "多余尾缀"), .unchanged)
        XCTAssertEqual(store.renamePlaylist(id: idA, newName: "通勤歌单"), .renamed("通勤歌单"))

        // Invalid blank names leave existing playlist untouched
        XCTAssertEqual(store.renamePlaylist(id: idA, newName: ""), .invalidName)
        XCTAssertEqual(store.renamePlaylist(id: idA, newName: "   \n\t  "), .invalidName)
        XCTAssertEqual(store.userPlaylists.first(where: { $0.id == idA })?.name, "通勤歌单")

        // Validation runs before ID lookup
        XCTAssertEqual(store.renamePlaylist(id: 987_654_321, newName: "   "), .invalidName)

        // Non-existent playlist ID returns .notFound
        XCTAssertEqual(store.renamePlaylist(id: 987_654_321, newName: "新名字"), .notFound)

        // Duplicate name with another playlist is explicitly allowed and persists cleanly
        XCTAssertEqual(store.renamePlaylist(id: idB, newName: "通勤歌单"), .renamed("通勤歌单"))
        XCTAssertEqual(store.userPlaylists.filter { $0.name == "通勤歌单" }.count, 2)

        store.flushPendingWrites()
        let reloadedWithDuplicates = LibraryStore(baseDirectory: tempDir)
        XCTAssertEqual(reloadedWithDuplicates.userPlaylists.filter { $0.name == "通勤歌单" }.count, 2)
        XCTAssertEqual(reloadedWithDuplicates.tracks(forPlaylistId: idA), tracksA)
        XCTAssertEqual(reloadedWithDuplicates.tracks(forPlaylistId: idB), tracksB)

        // Deleting a playlist and attempting to rename it returns .notFound
        store.deletePlaylist(id: idB)
        XCTAssertEqual(store.renamePlaylist(id: idB, newName: "已删歌单改名"), .notFound)

        store.flushPendingWrites()
        let reloaded = LibraryStore(baseDirectory: tempDir)
        XCTAssertEqual(reloaded.userPlaylists.count, 1)
        XCTAssertEqual(reloaded.userPlaylists[0].id, idA)
        XCTAssertEqual(reloaded.userPlaylists[0].name, "通勤歌单")
        XCTAssertEqual(reloaded.tracks(forPlaylistId: idA), tracksA)
    }

    @MainActor
    func testRenamePlaylistDoesNotBumpTracksVersionOrMutateTrackCache() throws {
        let tempDir = try Self.makeTempDir()
        defer { try? FileManager.default.removeItem(at: tempDir) }
        let tracks = Self.makeSampleTracks()
        let store = LibraryStore(baseDirectory: tempDir)

        guard case .created(let playlistId, _, _) = store.createPlaylist(
            name: "缓存保护歌单",
            tracks: tracks
        ) else {
            XCTFail("Expected playlist creation to succeed")
            return
        }

        // Warm cache case: rename must preserve cached tracks and not bump playlistTracksVersion
        XCTAssertEqual(store.cachedTracksIfLoaded(forPlaylistId: playlistId), tracks)
        let versionBeforeWarm = store.playlistTracksVersion
        let cacheListCountBeforeWarm = store.cachedTrackListCount
        let cacheTracksTotalBeforeWarm = store.cachedTrackTotalCount

        XCTAssertEqual(store.renamePlaylist(id: playlistId, newName: "热缓存改名后"), .renamed("热缓存改名后"))
        XCTAssertEqual(store.playlistTracksVersion, versionBeforeWarm)
        XCTAssertEqual(store.cachedTrackListCount, cacheListCountBeforeWarm)
        XCTAssertEqual(store.cachedTrackTotalCount, cacheTracksTotalBeforeWarm)
        XCTAssertEqual(store.cachedTracksIfLoaded(forPlaylistId: playlistId), tracks)

        // Cold cache case: rename must NOT deserialize playlist_<id>.json into cache
        store.flushPendingWrites()
        store.evictTrackCaches()
        XCTAssertNil(store.cachedTracksIfLoaded(forPlaylistId: playlistId))
        XCTAssertEqual(store.cachedTrackListCount, 0)
        let versionBeforeCold = store.playlistTracksVersion

        XCTAssertEqual(store.renamePlaylist(id: playlistId, newName: "冷缓存改名后"), .renamed("冷缓存改名后"))
        XCTAssertEqual(store.playlistTracksVersion, versionBeforeCold)
        XCTAssertNil(store.cachedTracksIfLoaded(forPlaylistId: playlistId))
        XCTAssertEqual(store.cachedTrackListCount, 0)
        XCTAssertEqual(store.tracks(forPlaylistId: playlistId), tracks)
    }

    @MainActor
    func testExportUserPlaylistJsonAfterRenameUsesLatestName() async throws {
        let tempDir = try Self.makeTempDir()
        defer { try? FileManager.default.removeItem(at: tempDir) }
        let tracks = Self.makeSampleTracks()
        let store = LibraryStore(baseDirectory: tempDir)

        guard case .created(let playlistId, _, _) = store.createPlaylist(
            name: "导出前旧名称",
            description: "备份测试",
            sourceUrl: "wy:123456",
            tracks: tracks
        ) else {
            XCTFail("Expected playlist creation to succeed")
            return
        }

        XCTAssertEqual(store.renamePlaylist(id: playlistId, newName: "导出后新名称"), .renamed("导出后新名称"))

        let (exportedPlaylist, json) = try await store.exportUserPlaylistJson(playlistId: playlistId).get()
        XCTAssertEqual(exportedPlaylist.name, "导出后新名称")

        let root = try XCTUnwrap(
            JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: Any]
        )
        let dataObj = try XCTUnwrap(root["data"] as? [String: Any])
        XCTAssertEqual(dataObj["name"] as? String, "导出后新名称")

        let reparsed = try PlaylistBackupCodec.parseBackupPayload(Data(json.utf8)).get()
        XCTAssertEqual(reparsed.userPlaylists.count, 1)
        XCTAssertEqual(reparsed.userPlaylists[0].name, "导出后新名称")
        XCTAssertEqual(reparsed.userPlaylists[0].tracks.map(\.id), tracks.map(\.id))
    }

    func testResolveLiveQueueSourceSynchronizesUserPlaylistTitleSafely() {
        let playlists = [
            UserPlaylist(
                id: 42,
                name: "重命名后的通勤歌单",
                coverUrl: nil,
                description: "",
                sourceUrl: nil,
                trackCount: 12,
                createdAt: 1_700_000_000_000
            ),
            UserPlaylist(
                id: 99,
                name: "周末爵士",
                coverUrl: nil,
                description: "",
                sourceUrl: "wy:99",
                trackCount: 8,
                createdAt: 1_700_000_001_000
            )
        ]

        // nil input stays nil
        XCTAssertNil(LibraryStore.resolveLiveQueueSource(nil, playlists: playlists))

        // Matching user playlist updates title while preserving type & userPlaylistId
        let staleUserSource = PlaybackQueueSource(
            type: .userPlaylist,
            title: "旧通勤歌单名",
            userPlaylistId: 42
        )
        let resolved = LibraryStore.resolveLiveQueueSource(staleUserSource, playlists: playlists)
        XCTAssertEqual(resolved?.type, .userPlaylist)
        XCTAssertEqual(resolved?.userPlaylistId, 42)
        XCTAssertEqual(resolved?.title, "重命名后的通勤歌单")

        // Already matching name returns identical value
        let freshUserSource = PlaybackQueueSource(
            type: .userPlaylist,
            title: "周末爵士",
            userPlaylistId: 99
        )
        XCTAssertEqual(
            LibraryStore.resolveLiveQueueSource(freshUserSource, playlists: playlists),
            freshUserSource
        )

        // Missing/deleted playlist ID safely keeps original source & title
        let deletedUserSource = PlaybackQueueSource(
            type: .userPlaylist,
            title: "已删除的歌单",
            userPlaylistId: 404
        )
        XCTAssertEqual(
            LibraryStore.resolveLiveQueueSource(deletedUserSource, playlists: playlists),
            deletedUserSource
        )

        // userPlaylistId == nil safely keeps original source
        let nilIdUserSource = PlaybackQueueSource(
            type: .userPlaylist,
            title: "无ID歌单",
            userPlaylistId: nil
        )
        XCTAssertEqual(
            LibraryStore.resolveLiveQueueSource(nilIdUserSource, playlists: playlists),
            nilIdUserSource
        )

        // Non-userPlaylist sources are always returned untouched
        let nonUserSources: [PlaybackQueueSource] = [
            PlaybackQueueSource(type: .favorites, title: "我喜欢的", userPlaylistId: 42),
            PlaybackQueueSource(type: .local, title: "本地音乐"),
            PlaybackQueueSource(type: .downloads, title: "离线下载"),
            PlaybackQueueSource(type: .history, title: "最近播放"),
            PlaybackQueueSource(
                type: .onlinePlaylist,
                title: "在线热门歌单",
                onlinePlaylist: OnlinePlaylist(id: "p1", name: "在线热门歌单")
            ),
            PlaybackQueueSource(
                type: .leaderboard,
                title: "飙升榜",
                leaderboard: LeaderboardItem(
                    id: "b1",
                    bangId: "19723756",
                    name: "飙升榜",
                    subtitle: "网易云",
                    source: .wy,
                    accentHex: 0x38BDF8
                )
            ),
            PlaybackQueueSource(type: .search, title: "搜索结果"),
            PlaybackQueueSource(type: .unknown, title: "")
        ]
        for source in nonUserSources {
            XCTAssertEqual(
                LibraryStore.resolveLiveQueueSource(source, playlists: playlists),
                source
            )
        }
    }
}
