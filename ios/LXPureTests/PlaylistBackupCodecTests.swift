import XCTest
@testable import LXPure

final class PlaylistBackupCodecTests: XCTestCase {

    func testSanitizeFileNameAndDefaultExportFileNames() {
        XCTAssertEqual(PlaylistBackupCodec.sanitizeFileName(""), "playlist")
        XCTAssertEqual(PlaylistBackupCodec.sanitizeFileName("   ...___///:::**???   "), "playlist")
        XCTAssertEqual(
            PlaylistBackupCodec.sanitizeFileName(" .._深夜/独处 :  通勤?歌单_.. "),
            "深夜_独处 _ 通勤_歌单"
        )
        XCTAssertEqual(
            PlaylistBackupCodec.sanitizeFileName("A\u{0000}B\nC<>\"|D"),
            "A_B_C____D"
        )

        let overlong = String(repeating: "A", count: 80)
        XCTAssertEqual(PlaylistBackupCodec.sanitizeFileName(overlong).count, 48)

        XCTAssertEqual(
            PlaylistBackupCodec.defaultPlainTextFileName(playlistName: "我喜欢的"),
            "我喜欢的.txt"
        )
        XCTAssertEqual(
            PlaylistBackupCodec.defaultSinglePlaylistJsonFileName(playlistName: "华语摇滚"),
            "lx_list_part_华语摇滚.json"
        )

        var comps = DateComponents()
        comps.calendar = Calendar(identifier: .gregorian)
        comps.timeZone = TimeZone.current
        comps.year = 2026
        comps.month = 12
        comps.day = 27
        comps.hour = 12
        let fixedDate = comps.date!
        XCTAssertEqual(
            PlaylistBackupCodec.defaultFullBackupFileName(date: fixedDate),
            "lx_list_backup_20261227.json"
        )
    }

    func testFormatPlainTextTrackList() {
        XCTAssertEqual(PlaylistBackupCodec.formatPlainTextTrackList([]), "")

        let tracks = [
            Track(id: "wy_1", title: "晴天\r\n\t(Live)", artist: "周杰伦\nJay"),
            Track(id: "wy_2", title: "   \r\n\t  ", artist: "会被跳过"),
            Track(id: "wy_3", title: "无名旋律", artist: "未知歌手"),
            Track(id: "wy_4", title: "纯音乐曲", artist: "<unknown>"),
            Track(id: "wy_5", title: "器乐小品", artist: "N/A"),
            Track(id: "local_6", title: "本地录音", artist: "   ", source: .local)
        ]

        let formatted = PlaylistBackupCodec.formatPlainTextTrackList(tracks)
        let expected = [
            "晴天 (Live) - 周杰伦 Jay",
            "无名旋律",
            "纯音乐曲",
            "器乐小品",
            "本地录音"
        ].joined(separator: "\n")
        XCTAssertEqual(formatted, expected)
    }

    func testResolveShareableSourceUrl() {
        XCTAssertNil(PlaylistBackupCodec.resolveShareableSourceUrl(nil))
        XCTAssertNil(PlaylistBackupCodec.resolveShareableSourceUrl("   "))
        XCTAssertNil(PlaylistBackupCodec.resolveShareableSourceUrl("leaderboard:wy:19723756"))
        XCTAssertNil(PlaylistBackupCodec.resolveShareableSourceUrl("kg:998877"))
        XCTAssertNil(PlaylistBackupCodec.resolveShareableSourceUrl("mg:112233"))

        XCTAssertEqual(
            PlaylistBackupCodec.resolveShareableSourceUrl("分享「宝藏歌单」: (https://163cn.tv/AbCdEf)，快来听！"),
            "https://163cn.tv/AbCdEf"
        )
        XCTAssertEqual(
            PlaylistBackupCodec.resolveShareableSourceUrl("[https://y.qq.com/n/ryqq/playlist/88776655].;!"),
            "https://y.qq.com/n/ryqq/playlist/88776655"
        )
        XCTAssertEqual(
            PlaylistBackupCodec.resolveShareableSourceUrl("wy:123456"),
            "https://music.163.com/#/playlist?id=123456"
        )
        XCTAssertEqual(
            PlaylistBackupCodec.resolveShareableSourceUrl("TX:654321"),
            "https://y.qq.com/n/ryqq/playlist/654321"
        )
        XCTAssertEqual(
            PlaylistBackupCodec.resolveShareableSourceUrl("kw:789012"),
            "https://www.kuwo.cn/playlist_detail/789012"
        )

        let oversizedUrl = "https://music.163.com/playlist?id=" + String(repeating: "1", count: 1200)
        XCTAssertNil(PlaylistBackupCodec.resolveShareableSourceUrl(oversizedUrl))
    }

    func testExportJsonEmitsOfficialLxV2SchemaAndNeverLeaksLocalOrCachedPaths() throws {
        if case .failure(let emptyFavErr) = PlaylistBackupCodec.buildFavoritesPlaylistJson(favorites: []) {
            XCTAssertEqual(emptyFavErr.localizedDescription, "“我喜欢的”中还没有可导出的歌曲")
        } else {
            XCTFail("Expected empty favorites export to fail")
        }

        if case .failure(let emptyFullErr) = PlaylistBackupCodec.buildFullBackupJson(favorites: [], playlists: []) {
            XCTAssertEqual(emptyFullErr.localizedDescription, "当前没有可导出的收藏或歌单")
        } else {
            XCTFail("Expected empty full backup export to fail")
        }

        let wyTrack = Track(
            id: "wy_186016",
            title: "晴天",
            artist: "周杰伦",
            album: "叶惠美",
            source: .wy,
            songmid: "186016",
            durationMs: 269_000,
            coverUrl: "https://p1.music.126.net/cover.jpg",
            qualities: [],
            localUri: "PrivateLeak.flac",
            cachedFilePath: "/var/mobile/Containers/Data/Application/UUID/Downloads/secret.flac"
        )
        let sodaTrack = Track(
            id: "soda_track_01",
            title: "汽水热歌",
            artist: "独立音乐人",
            source: .soda,
            songmid: "track_01",
            durationMs: 0
        )
        let mgTrack = Track(
            id: "mg_60054701923",
            title: "咪咕测试",
            artist: "歌手M",
            source: .mg,
            songmid: "60054701923",
            songId: "10086",
            qualities: [
                QualityInfo(type: "320k", size: "8.2MB"),
                QualityInfo(type: "flac", size: "26.5MB", hash: "AABBCC")
            ]
        )
        let localTrack = Track(
            id: "local_77",
            title: "本地无损",
            artist: "歌手L",
            album: "本地专辑",
            source: .local,
            songmid: "77",
            durationMs: 185_000,
            localUri: "Subfolder/MySong.FLAC",
            cachedFilePath: "/var/mobile/Containers/Caches/leak.flac"
        )

        let favJson = try PlaylistBackupCodec.buildFavoritesPlaylistJson(favorites: [wyTrack, sodaTrack]).get()
        XCTAssertFalse(favJson.contains("secret.flac"))
        XCTAssertFalse(favJson.contains("cachedFilePath"))
        XCTAssertFalse(favJson.contains("PrivateLeak.flac"))

        let favRoot = try XCTUnwrap(
            JSONSerialization.jsonObject(with: Data(favJson.utf8)) as? [String: Any]
        )
        XCTAssertEqual(favRoot["type"] as? String, "playListPart_v2")
        let favData = try XCTUnwrap(favRoot["data"] as? [String: Any])
        XCTAssertEqual(favData["id"] as? String, "love")
        XCTAssertEqual(favData["name"] as? String, "我喜欢的")

        let favList = try XCTUnwrap(favData["list"] as? [[String: Any]])
        XCTAssertEqual(favList.count, 2)
        XCTAssertEqual(favList[0]["interval"] as? String, "04:29")
        let wyMeta = try XCTUnwrap(favList[0]["meta"] as? [String: Any])
        XCTAssertTrue(wyMeta["songId"] is NSNumber)
        XCTAssertFalse(wyMeta["songId"] is String)
        XCTAssertEqual((wyMeta["songId"] as? NSNumber)?.int64Value, 186016)
        XCTAssertEqual((wyMeta["qualitys"] as? [[String: Any]])?.count, 3)
        let wyQualitiesMap = try XCTUnwrap(wyMeta["_qualitys"] as? [String: Any])
        XCTAssertNotNil(wyQualitiesMap["128k"])
        XCTAssertNotNil(wyQualitiesMap["320k"])
        XCTAssertNotNil(wyQualitiesMap["flac"])

        XCTAssertTrue(favList[1]["interval"] is NSNull)
        let sodaMeta = try XCTUnwrap(favList[1]["meta"] as? [String: Any])
        XCTAssertNotNil(sodaMeta["_qualitys"])

        let userPlaylist = UserPlaylist(
            id: 42,
            name: "综合珍藏",
            coverUrl: "https://img.example.com/pl.jpg",
            description: "跨平台无损测试歌单",
            sourceUrl: "tx:99887766",
            trackCount: 2,
            createdAt: 1_735_280_000_000
        )
        let fullJson = try PlaylistBackupCodec.buildFullBackupJson(
            favorites: [wyTrack],
            playlists: [(userPlaylist, [mgTrack, localTrack])]
        ).get()
        XCTAssertFalse(fullJson.contains("leak.flac"))

        let fullRoot = try XCTUnwrap(
            JSONSerialization.jsonObject(with: Data(fullJson.utf8)) as? [String: Any]
        )
        XCTAssertEqual(fullRoot["type"] as? String, "playList_v2")
        let fullLists = try XCTUnwrap(fullRoot["data"] as? [[String: Any]])
        XCTAssertEqual(fullLists.count, 2)
        XCTAssertEqual(fullLists[0]["id"] as? String, "love")

        let plObj = fullLists[1]
        XCTAssertEqual(plObj["id"] as? String, "userlist_42")
        XCTAssertEqual(plObj["source"] as? String, "tx")
        XCTAssertEqual(plObj["sourceListId"] as? String, "99887766")
        XCTAssertEqual(plObj["lxPureSourceUrl"] as? String, "tx:99887766")
        XCTAssertEqual(plObj["lxPureDescription"] as? String, "跨平台无损测试歌单")
        XCTAssertEqual(plObj["lxPureCoverUrl"] as? String, "https://img.example.com/pl.jpg")

        let plTracks = try XCTUnwrap(plObj["list"] as? [[String: Any]])
        let mgMeta = try XCTUnwrap(plTracks[0]["meta"] as? [String: Any])
        XCTAssertEqual(mgMeta["copyrightId"] as? String, "60054701923")
        XCTAssertEqual((mgMeta["id"] as? NSNumber)?.int64Value, 10086)
        let mgQualitiesMap = try XCTUnwrap(mgMeta["_qualitys"] as? [String: [String: Any]])
        XCTAssertEqual(mgQualitiesMap["flac"]?["hash"] as? String, "AABBCC")

        let localMeta = try XCTUnwrap(plTracks[1]["meta"] as? [String: Any])
        XCTAssertEqual(localMeta["filePath"] as? String, "Subfolder/MySong.FLAC")
        XCTAssertEqual(localMeta["ext"] as? String, "flac")
        XCTAssertEqual(localMeta["picUrl"] as? String, "")
        XCTAssertNil(localMeta["qualitys"])
        XCTAssertNil(localMeta["_qualitys"])
        XCTAssertFalse(fullJson.contains("\n")) // Compact JSON (no pretty-print indentation bloat)

        // Playlist/track with local sandbox file:// cover omits local path on export
        var localCoverPl = userPlaylist
        localCoverPl.coverUrl = "file:///var/mobile/Containers/Data/Application/UUID/Library/Caches/LocalArtwork/abc.jpg"
        let localCoverTrack = Track(
            id: "local_99",
            title: "本地封面曲",
            artist: "本地",
            source: .local,
            songmid: "99",
            coverUrl: "file:///var/mobile/Containers/Data/Application/UUID/Library/Caches/LocalArtwork/abc.jpg",
            localUri: "Song.flac"
        )
        let sanitizedExportJson = try PlaylistBackupCodec.buildSingleUserPlaylistJson(
            playlist: localCoverPl,
            tracks: [localCoverTrack]
        ).get()
        XCTAssertFalse(sanitizedExportJson.contains("LocalArtwork"))
        XCTAssertFalse(sanitizedExportJson.contains("/var/mobile/"))
    }

    func testLosslessRoundTripPreservesAllTrackAndPlaylistMetadata() throws {
        let originalTrack = Track(
            id: "tx_0039MnYb0qxYhV",
            title: "千里之外",
            artist: "周杰伦 / 费玉清",
            album: "依然范特西",
            source: .tx,
            songmid: "0039MnYb0qxYhV",
            durationMs: 256_789,
            coverUrl: "https://y.gtimg.cn/music/photo_new/T002R500x500M000002jLGWe16Tf1H.jpg",
            albumId: "14587",
            albumMid: "002jLGWe16Tf1H",
            hash: "HASH_12345",
            strMediaMid: "004M3N2B1QX",
            songId: "97773",
            qualities: [
                QualityInfo(type: "128k", size: "3.9MB"),
                QualityInfo(type: "320k", size: "9.8MB"),
                QualityInfo(type: "flac24bit", size: "58.4MB", hash: "HIRES_HASH")
            ],
            artistNames: ["周杰伦", "费玉清"]
        )
        let playlist = UserPlaylist(
            id: 9,
            name: "中国风精选",
            coverUrl: "https://img.example.com/guofeng.jpg",
            description: "精选双歌手合唱与无损曲目",
            sourceUrl: "分享歌单 https://y.qq.com/n/ryqq/playlist/77889900",
            trackCount: 1,
            createdAt: 1_735_000_000_000
        )

        let singleJson = try PlaylistBackupCodec.buildSingleUserPlaylistJson(
            playlist: playlist,
            tracks: [originalTrack]
        ).get()
        let parsed = try PlaylistBackupCodec.parseBackupPayload(Data(singleJson.utf8)).get()

        XCTAssertTrue(parsed.isSingleList)
        XCTAssertEqual(parsed.sourceFormat, "playListPart_v2")
        XCTAssertTrue(parsed.favoritesTracks.isEmpty)
        XCTAssertEqual(parsed.userPlaylists.count, 1)

        let importedPl = parsed.userPlaylists[0]
        XCTAssertEqual(importedPl.name, "中国风精选")
        XCTAssertEqual(importedPl.description, "精选双歌手合唱与无损曲目")
        XCTAssertEqual(importedPl.coverUrl, "https://img.example.com/guofeng.jpg")
        XCTAssertEqual(importedPl.sourceUrl, "分享歌单 https://y.qq.com/n/ryqq/playlist/77889900")
        XCTAssertEqual(importedPl.tracks, [originalTrack])

        let reimportedTrack = importedPl.tracks[0]
        XCTAssertEqual(reimportedTrack.albumId, "14587")
        XCTAssertEqual(reimportedTrack.albumMid, "002jLGWe16Tf1H")
        XCTAssertEqual(reimportedTrack.hash, "HASH_12345")
        XCTAssertEqual(reimportedTrack.strMediaMid, "004M3N2B1QX")
        XCTAssertEqual(reimportedTrack.songId, "97773")
        XCTAssertEqual(reimportedTrack.qualities, originalTrack.qualities)
    }

    func testNativeZlibGzipLxmcRoundTripAndAllDataV2Parsing() throws {
        let allDataV2Json = """
        {
          "type": "allData_v2",
          "setting": { "version": "2.0.0" },
          "playList": [
            {
              "id": "default",
              "name": "试听列表",
              "list": []
            },
            {
              "id": "temp",
              "name": "temp",
              "list": []
            },
            {
              "id": "love",
              "name": "收藏列表",
              "list": [
                {
                  "id": "wy_186016",
                  "name": "晴天",
                  "singer": "周杰伦",
                  "source": "wy",
                  "interval": "04:29",
                  "meta": {
                    "songId": 186016,
                    "albumName": "叶惠美",
                    "picUrl": "https://p1.music.126.net/a.jpg",
                    "qualitys": [{ "type": "flac", "size": "28MB" }],
                    "_qualitys": { "flac": { "size": "28MB" } }
                  }
                },
                {
                  "id": "wy_186016",
                  "name": "晴天（重复项应去重）",
                  "singer": "周杰伦",
                  "source": "wy",
                  "interval": "04:29",
                  "meta": { "songId": 186016 }
                }
              ]
            },
            {
              "id": "default",
              "name": "list__name_default",
              "list": [
                {
                  "id": "kw_556677",
                  "name": "夜曲",
                  "singer": "周杰伦",
                  "source": "kw",
                  "interval": "01:02:03",
                  "meta": { "songId": "556677", "albumName": "十一月的萧邦" }
                }
              ]
            },
            {
              "id": "temp",
              "name": "temp",
              "list": [
                {
                  "musicInfo": {
                    "id": "tx_temp1",
                    "name": "临时列表曲目",
                    "singer": "林俊杰",
                    "source": "tx",
                    "interval": "03:20",
                    "meta": { "songId": "temp1" }
                  }
                }
              ]
            },
            {
              "id": "userlist_168000",
              "name": "洛雪桌面同步单",
              "source": "wy",
              "sourceListId": 24681012,
              "desc": "来自 LX Music Desktop",
              "picUrl": "https://p2.music.126.net/pl.jpg",
              "list": []
            }
          ]
        }
        """

        let lxmcData = PlaylistBackupCodec.gzipCompress(Data(allDataV2Json.utf8))
        XCTAssertTrue(PlaylistBackupCodec.isGzipPayload(lxmcData))

        let parsed = try PlaylistBackupCodec.parseBackupPayload(lxmcData).get()
        XCTAssertFalse(parsed.isSingleList)
        XCTAssertEqual(parsed.sourceFormat, "allData_v2")
        XCTAssertEqual(parsed.favoritesTracks.count, 1)
        XCTAssertEqual(parsed.favoritesTracks[0].id, "wy_186016")
        XCTAssertEqual(parsed.favoritesTracks[0].songmid, "186016")
        XCTAssertEqual(parsed.favoritesTracks[0].durationMs, 269_000)

        XCTAssertEqual(parsed.userPlaylists.count, 3)
        XCTAssertEqual(parsed.userPlaylists[0].name, "试听列表")
        XCTAssertEqual(parsed.userPlaylists[0].tracks.count, 1)
        XCTAssertEqual(parsed.userPlaylists[0].tracks[0].durationMs, (3600 + 120 + 3) * 1000)

        XCTAssertEqual(parsed.userPlaylists[1].name, "临时列表")
        XCTAssertEqual(parsed.userPlaylists[1].tracks.map(\.id), ["tx_temp1"])

        XCTAssertEqual(parsed.userPlaylists[2].name, "洛雪桌面同步单")
        XCTAssertEqual(parsed.userPlaylists[2].sourceUrl, "wy:24681012")
        XCTAssertEqual(parsed.userPlaylists[2].description, "来自 LX Music Desktop")
        XCTAssertEqual(parsed.userPlaylists[2].coverUrl, "https://p2.music.126.net/pl.jpg")
    }

    func testOfficialLxV1FormatsFlac32BitMigrationAndV1140DoubleSerializedString() throws {
        let v1PlayListJson = "\u{FEFF}" + """
        {
          "type": "playList",
          "data": [
            {
              "id": "userlist_v1",
              "name": "list__name_love",
              "list": [
                {
                  "name": "酷狗老歌",
                  "singer": "陈奕迅",
                  "source": "kg",
                  "songmid": "990011",
                  "hash": "ABCDEF012345",
                  "img": "https://img.kugou.com/1.jpg",
                  "albumName": "U87",
                  "interval": "03:45",
                  "types": [
                    { "type": "128k", "size": "3MB" },
                    { "type": "flac32bit", "size": "62MB", "hash": "HIRES32" }
                  ]
                }
              ]
            }
          ]
        }
        """

        let doubleEncodedData = try JSONEncoder().encode(v1PlayListJson)
        let parsedDouble = try PlaylistBackupCodec.parseBackupPayload(doubleEncodedData).get()
        XCTAssertEqual(parsedDouble.userPlaylists.count, 1)
        let pl = parsedDouble.userPlaylists[0]
        XCTAssertEqual(pl.name, "我喜欢的")
        let kgTrack = pl.tracks[0]
        XCTAssertEqual(kgTrack.id, "kg_990011_ABCDEF012345")
        XCTAssertEqual(kgTrack.songmid, "990011")
        XCTAssertEqual(kgTrack.hash, "ABCDEF012345")
        XCTAssertEqual(kgTrack.coverUrl, "https://img.kugou.com/1.jpg")
        XCTAssertEqual(kgTrack.durationMs, 225_000)
        XCTAssertEqual(kgTrack.qualities.map(\.type), ["128k", "flac24bit"])

        // Single-list v1 playListPart
        let v1PartJson = """
        {
          "type": "playListPart",
          "data": {
            "id": "userlist_part",
            "name": "单歌单v1备份",
            "list": [
              { "name": "无ID酷狗曲", "singer": "歌手K", "source": "kg", "hash": "HASHONLY999" }
            ]
          }
        }
        """
        let parsedPart = try PlaylistBackupCodec.parseBackupPayload(Data(v1PartJson.utf8)).get()
        XCTAssertTrue(parsedPart.isSingleList)
        XCTAssertEqual(parsedPart.userPlaylists[0].name, "单歌单v1备份")
        XCTAssertEqual(parsedPart.userPlaylists[0].tracks[0].id, "kg_HASHONLY999")

        // Historic typo "defautlList" (single list: even empty default list is kept when explicitly exported alone)
        let emptySingleDefaultJson = """
        {
          "type": "defautlList",
          "data": {
            "list": []
          }
        }
        """
        let parsedSingleDefault = try PlaylistBackupCodec.parseBackupPayload(Data(emptySingleDefaultJson.utf8)).get()
        XCTAssertTrue(parsedSingleDefault.isSingleList)
        XCTAssertEqual(parsedSingleDefault.userPlaylists.map(\.name), ["试听列表"])

        // Multi-list empty default is skipped silently
        let emptyMultiDefaultJson = """
        {
          "type": "playList_v2",
          "data": [
            { "id": "default", "name": "default", "list": [] }
          ]
        }
        """
        let parsedMultiDefault = try PlaylistBackupCodec.parseBackupPayload(Data(emptyMultiDefaultJson.utf8)).get()
        XCTAssertFalse(parsedMultiDefault.hasAnyContent)
        XCTAssertTrue(parsedMultiDefault.userPlaylists.isEmpty)

        // Legacy v1 allData with defaultList fallback
        let allDataFallbackJson = """
        {
          "type": "allData",
          "defaultList": {
            "id": "default",
            "name": "default",
            "list": [
              { "id": "tx_mid1", "name": "旧版全量试听", "singer": "歌手B", "source": "tx", "songmid": "mid1" }
            ]
          }
        }
        """
        let parsedAllData = try PlaylistBackupCodec.parseBackupPayload(Data(allDataFallbackJson.utf8)).get()
        XCTAssertFalse(parsedAllData.isSingleList)
        XCTAssertEqual(parsedAllData.userPlaylists.map(\.name), ["试听列表"])
    }

    func testRejectsWrongEnvelopesCorruptGzipBinaryNulOversizedAndZipBomb() {
        func errorMsg(_ data: Data) -> String? {
            switch PlaylistBackupCodec.parseBackupPayload(data) {
            case .success:
                return nil
            case .failure(let err):
                return err.localizedDescription
            }
        }

        XCTAssertEqual(
            errorMsg(Data(#"{"type":"lx-sources","scripts":[]}"#.utf8)),
            "这是音源脚本包，请前往「自定义音源管理」导入"
        )
        XCTAssertEqual(
            errorMsg(Data(#"{"type":"setting","data":{}}"#.utf8)),
            "这是洛雪设置备份文件，不包含歌单数据"
        )
        XCTAssertEqual(
            errorMsg(Data(#"{"type":"setting_v2","data":{}}"#.utf8)),
            "这是洛雪设置备份文件，不包含歌单数据"
        )
        XCTAssertEqual(
            errorMsg(Data(#"{"type":"other_app_backup","data":[]}"#.utf8)),
            "不支持的歌单备份格式"
        )
        XCTAssertEqual(
            errorMsg(Data()),
            "备份文件内容为空"
        )
        XCTAssertEqual(
            errorMsg(Data("   \n\t  ".utf8)),
            "备份文件内容为空"
        )

        let corruptGzip = Data([0x1F, 0x8B, 0x08, 0x00, 0x12, 0x34, 0x56])
        XCTAssertEqual(
            errorMsg(corruptGzip),
            "无法解压 .lxmc 备份文件，文件可能已损坏"
        )

        let binaryPng = Data([0x89, 0x50, 0x4E, 0x47, 0x00, 0x0A, 0x1A, 0x0A])
        XCTAssertEqual(
            errorMsg(binaryPng),
            "不是有效的歌单 JSON 或洛雪 .lxmc 备份文件"
        )

        // Plain JSON allows > 8 MB (up to 16 MB), rejects > 16 MB; GZIP rejects > 8 MB compressed
        let nineMbJson = #"{"type":"playListPart_v2","data":{"id":"userlist_big","name":"大歌单","list":[]}}"#
            + String(repeating: " ", count: 9 * 1024 * 1024)
        XCTAssertNil(errorMsg(Data(nineMbJson.utf8)))

        let oversizedPlain = Data(repeating: 0x20, count: PlaylistBackupCodec.maxImportPlainJsonBytes + 1)
        XCTAssertEqual(
            errorMsg(oversizedPlain),
            "JSON 备份文件过大（上限 16 MB）"
        )

        var oversizedGzip = Data(repeating: 0x41, count: PlaylistBackupCodec.maxImportCompressedBytes + 1)
        oversizedGzip[0] = 0x1F
        oversizedGzip[1] = 0x8B
        XCTAssertEqual(
            errorMsg(oversizedGzip),
            "压缩备份文件过大（上限 8 MB）"
        )

        // GZIP zip-bomb: ~18 KB compressed -> > 17 MB uncompressed, aborted safely inside inflate loop at 16 MB cap
        let bombUncompressed = Data(repeating: 0x41, count: PlaylistBackupCodec.maxImportDecompressedBytes + 1024 * 1024)
        let zipBombCompressed = PlaylistBackupCodec.gzipCompress(bombUncompressed)
        XCTAssertLessThan(zipBombCompressed.count, 128 * 1024)
        XCTAssertEqual(
            errorMsg(zipBombCompressed),
            "备份文件解压后体积超出安全上限（16 MB）"
        )
    }

    func testLocalUriPathTraversalSanitizationAndAdversarialDirtyJson() throws {
        let adversarialJson = #"""
        {
          "type": "playListPart_v2",
          "data": {
            "id": "userlist_dirty",
            "name": "   ",
            "picUrl": "file:///etc/passwd",
            "list": [
              null,
              12345,
              true,
              { "id": "wy_missing_name", "name": "   ", "singer": "Ghost" },
              { "id": false, "name": "布尔ID无效项", "source": "wy", "songmid": true },
              {
                "id": "local_clean_filename",
                "name": "合法文件名音频",
                "singer": null,
                "source": "local",
                "interval": null,
                "meta": {
                  "filePath": "Song.flac",
                  "picUrl": null,
                  "hash": null,
                  "albumMid": null
                }
              },
              {
                "id": "local_clean_win_path",
                "name": "跨平台桌面路径音频",
                "singer": "周杰伦",
                "source": "local",
                "meta": {
                  "filePath": "D:\\Music\\Jay\\晴天.MP3"
                }
              },
              {
                "id": "local_traversal_passwd",
                "name": "路径穿越攻击1",
                "singer": "Attacker",
                "source": "local",
                "meta": {
                  "filePath": "../../etc/passwd"
                }
              },
              {
                "id": "local_traversal_audio_ext",
                "name": "路径穿越攻击2",
                "singer": "Attacker",
                "source": "local",
                "meta": {
                  "filePath": "../../Private/secret.flac"
                }
              },
              {
                "id": "local_bad_ext",
                "name": "伪造脚本扩展名",
                "singer": "Attacker",
                "source": "local",
                "meta": {
                  "filePath": "payload.js"
                }
              },
              {
                "id": "wy_online_injected",
                "name": "在线曲目注入本地路径",
                "singer": "歌手X",
                "source": "wy",
                "interval": "-05:10",
                "localUri": "Song.flac",
                "cachedFilePath": "/var/mobile/hijack.mp3",
                "meta": {
                  "songId": 778899,
                  "albumId": 554433,
                  "picUrl": "file:///var/mobile/Containers/secret.jpg",
                  "filePath": "Song.flac"
                }
              }
            ]
          }
        }
        """#

        let parsed = try PlaylistBackupCodec.parseBackupPayload(Data(adversarialJson.utf8)).get()
        XCTAssertEqual(parsed.skippedTrackCount, 5)
        let pl = try XCTUnwrap(parsed.userPlaylists.first)
        XCTAssertEqual(pl.name, "未命名歌单")
        XCTAssertNil(pl.coverUrl)
        XCTAssertEqual(pl.tracks.count, 6)

        let cleanLocal = pl.tracks[0]
        XCTAssertEqual(cleanLocal.artist, "未知歌手")
        XCTAssertEqual(cleanLocal.durationMs, 0)
        XCTAssertNil(cleanLocal.coverUrl)
        XCTAssertEqual(cleanLocal.localUri, "Song.flac")
        XCTAssertNil(cleanLocal.cachedFilePath)

        let winPathLocal = pl.tracks[1]
        XCTAssertEqual(winPathLocal.localUri, "晴天.MP3")

        XCTAssertNil(pl.tracks[2].localUri)
        XCTAssertNil(pl.tracks[3].localUri)
        XCTAssertNil(pl.tracks[4].localUri)

        let onlineSanitized = pl.tracks[5]
        XCTAssertNil(onlineSanitized.localUri)
        XCTAssertNil(onlineSanitized.cachedFilePath)
        XCTAssertNil(onlineSanitized.coverUrl)
        XCTAssertEqual(onlineSanitized.durationMs, 0)
        XCTAssertEqual(onlineSanitized.albumId, "554433")
    }

    @MainActor
    func testLibraryStoreNonDestructiveImportPreservesOrderUniqueIdsIdempotencyAndPersistence() async throws {
        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("LXPureBackupStoreTest_\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let store = LibraryStore(baseDirectory: tempDir)

        // Empty store exports fail cleanly
        if case .failure(let err) = store.exportFavoritesPlaylistJson() {
            XCTAssertEqual(err.localizedDescription, "“我喜欢的”中还没有可导出的歌曲")
        } else {
            XCTFail("Expected empty favorites export failure")
        }
        let emptyAllRes = await store.exportAllPlaylistsBackupJson()
        if case .failure(let err) = emptyAllRes {
            XCTAssertEqual(err.localizedDescription, "当前没有可导出的收藏或歌单")
        } else {
            XCTFail("Expected empty full backup export failure")
        }

        // Seed existing favorite [F0] and existing playlist "通勤节奏" ([T0], blank cover/desc/sourceUrl)
        let f0 = Track(id: "wy_f0", title: "老收藏", artist: "歌手0", songmid: "f0")
        let t0 = Track(id: "wy_t0", title: "老歌单曲0", artist: "歌手0", songmid: "t0")
        XCTAssertTrue(store.toggleFavorite(f0))
        guard case .created(let existingPlaylistId, _, _) = store.createPlaylist(
            name: "通勤节奏",
            tracks: [t0]
        ) else {
            XCTFail("Expected seeded playlist creation to succeed")
            return
        }

        // Import backup with Favorites [F1, F0(dup), F2, F3] and Playlists [P1, Existing("通勤节奏"), P2, P3]
        let f1 = Track(id: "wy_f1", title: "新喜欢1", artist: "歌手1", songmid: "f1")
        let f2 = Track(id: "wy_f2", title: "新喜欢2", artist: "歌手2", songmid: "f2")
        let f3 = Track(id: "wy_f3", title: "新喜欢3", artist: "歌手3", songmid: "f3")
        let p1Track = Track(id: "tx_p1", title: "独处曲", artist: "歌手A", source: .tx, songmid: "p1")
        let p2Track = Track(id: "kw_p2", title: "运动曲", artist: "歌手B", source: .kw, songmid: "p2")
        let p3Track = Track(id: "wy_p3", title: "爵士曲", artist: "歌手C", source: .wy, songmid: "p3")
        let mergedTrack = Track(
            id: "wy_t1",
            title: "合并新增曲",
            artist: "歌手D",
            songmid: "t1",
            coverUrl: "https://img.example.com/track_cover.jpg"
        )

        let backup = ParsedPlaylistBackup(
            favoritesTracks: [f1, f0, f2, f3],
            userPlaylists: [
                ImportedUserPlaylist(name: "P1_深夜独处", description: "", coverUrl: nil, sourceUrl: nil, tracks: [p1Track]),
                ImportedUserPlaylist(
                    name: "  通勤节奏  ",
                    description: "补全的描述",
                    coverUrl: "https://img.example.com/merged_cover.jpg",
                    sourceUrl: "wy:888888",
                    tracks: [t0, mergedTrack]
                ),
                ImportedUserPlaylist(name: "P2_运动燃曲", description: "", coverUrl: nil, sourceUrl: nil, tracks: [p2Track]),
                ImportedUserPlaylist(name: "P3_周末爵士", description: "", coverUrl: nil, sourceUrl: nil, tracks: [p3Track])
            ],
            isSingleList: false,
            sourceFormat: "playList_v2"
        )

        let summary1 = store.importPlaylistBackup(backup)
        XCTAssertEqual(summary1.addedFavoritesCount, 3)
        XCTAssertEqual(summary1.createdPlaylistsCount, 3)
        XCTAssertEqual(summary1.mergedPlaylistsCount, 1)
        XCTAssertEqual(summary1.addedPlaylistTracksCount, 4)
        XCTAssertEqual(summary1.truncatedTracksCount, 0)
        XCTAssertEqual(summary1.skippedPlaylistLimitCount, 0)
        XCTAssertEqual(
            summary1.formatUserMessage(),
            "导入完成：新增 3 首喜欢，新建 3 个歌单，合并更新 1 个同名歌单"
        )

        // Favorites order: [F1, F2, F3] at top ahead of [F0]
        XCTAssertEqual(store.favorites.map(\.id), ["wy_f1", "wy_f2", "wy_f3", "wy_f0"])

        // Playlists order: [P1, P2, P3] at top in exact backup order (NOT reversed!) ahead of ["通勤节奏"]
        XCTAssertEqual(
            store.userPlaylists.map(\.name),
            ["P1_深夜独处", "P2_运动燃曲", "P3_周末爵士", "通勤节奏"]
        )

        // All playlist IDs must be strictly unique even when created in the same millisecond
        let allIds = store.userPlaylists.map(\.id)
        XCTAssertEqual(Set(allIds).count, 4)

        // Existing playlist preserved [t0, mergedTrack] order (prepend = false) and filled blank metadata
        let mergedPl = try XCTUnwrap(store.userPlaylists.first(where: { $0.id == existingPlaylistId }))
        XCTAssertEqual(mergedPl.coverUrl, "https://img.example.com/merged_cover.jpg")
        XCTAssertEqual(mergedPl.description, "补全的描述")
        XCTAssertEqual(mergedPl.sourceUrl, "wy:888888")
        XCTAssertEqual(store.tracks(forPlaylistId: existingPlaylistId).map(\.id), ["wy_t0", "wy_t1"])

        // Re-importing the exact same backup is 100% idempotent
        let summary2 = store.importPlaylistBackup(backup)
        XCTAssertEqual(summary2.addedFavoritesCount, 0)
        XCTAssertEqual(summary2.createdPlaylistsCount, 0)
        XCTAssertEqual(summary2.mergedPlaylistsCount, 0)
        XCTAssertEqual(summary2.formatUserMessage(), "备份中的歌单与曲目均已存在，无需重复导入")

        // Empty backup summary message
        let emptySummary = store.importPlaylistBackup(
            ParsedPlaylistBackup(favoritesTracks: [], userPlaylists: [])
        )
        XCTAssertEqual(emptySummary.formatUserMessage(), "备份文件中没有可导入的歌单或曲目")

        // Flush to disk, reload a brand-new LibraryStore, and verify full export -> fresh store round-trip
        store.flushPendingWrites()
        let reloadedStore = LibraryStore(baseDirectory: tempDir)
        XCTAssertEqual(reloadedStore.favorites.map(\.id), ["wy_f1", "wy_f2", "wy_f3", "wy_f0"])
        XCTAssertEqual(
            reloadedStore.userPlaylists.map(\.name),
            ["P1_深夜独处", "P2_运动燃曲", "P3_周末爵士", "通勤节奏"]
        )

        let singleExport = try await reloadedStore.exportUserPlaylistJson(playlistId: existingPlaylistId).get()
        XCTAssertEqual(singleExport.0.name, "通勤节奏")
        XCTAssertTrue(singleExport.1.contains("playListPart_v2"))

        // Evict caches first to verify exportAllPlaylistsBackupJson reads from disk without blowing up LRU cache
        reloadedStore.evictTrackCaches()
        let fullExportJson = try await reloadedStore.exportAllPlaylistsBackupJson().get()
        XCTAssertLessThanOrEqual(reloadedStore.cachedTrackListCount, LibraryStore.maxCachedTrackLists)

        let reparsed = try PlaylistBackupCodec.parseBackupPayload(Data(fullExportJson.utf8)).get()
        let tempDir2 = FileManager.default.temporaryDirectory
            .appendingPathComponent("LXPureBackupStoreTest2_\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: tempDir2) }
        let store2 = LibraryStore(baseDirectory: tempDir2)
        store2.importPlaylistBackup(reparsed)
        XCTAssertEqual(store2.favorites.map(\.id), reloadedStore.favorites.map(\.id))
        XCTAssertEqual(store2.userPlaylists.map(\.name), reloadedStore.userPlaylists.map(\.name))
    }

    @MainActor
    func testLibraryStoreImportEnforcesPlaylistCountTrackCountAndFavoritesCeilings() {
        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("LXPureBackupLimitsTest_\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let store = LibraryStore(baseDirectory: tempDir)
        for idx in 0..<(LibraryStore.maxTotalPlaylists - 1) {
            _ = store.createPlaylist(name: "已有歌单_\(idx)")
        }

        let oversizedTracks = (0..<5_004).map { i in
            Track(id: "wy_cap_\(i)", title: "曲目\(i)", artist: "歌手", songmid: "cap_\(i)")
        }
        let oversizedFavorites = (0..<10_005).map { i in
            Track(id: "wy_fav_\(i)", title: "喜欢\(i)", artist: "歌手", songmid: "fav_\(i)")
        }

        let overflowBackup = ParsedPlaylistBackup(
            favoritesTracks: oversizedFavorites,
            userPlaylists: [
                ImportedUserPlaylist(
                    name: "第200个大容量歌单",
                    description: "",
                    coverUrl: nil,
                    sourceUrl: nil,
                    tracks: oversizedTracks
                ),
                ImportedUserPlaylist(name: "溢出歌单_A", description: "", coverUrl: nil, sourceUrl: nil, tracks: []),
                ImportedUserPlaylist(name: "溢出歌单_B", description: "", coverUrl: nil, sourceUrl: nil, tracks: [])
            ]
        )

        let summary = store.importPlaylistBackup(overflowBackup)
        XCTAssertEqual(summary.addedFavoritesCount, PlaylistBackupCodec.maxFavoritesTracks)
        XCTAssertEqual(store.favorites.count, PlaylistBackupCodec.maxFavoritesTracks)
        XCTAssertEqual(summary.createdPlaylistsCount, 1)
        XCTAssertEqual(summary.skippedPlaylistLimitCount, 2)
        XCTAssertEqual(summary.truncatedTracksCount, 5 + 4)
        XCTAssertEqual(store.userPlaylists.count, LibraryStore.maxTotalPlaylists)
        XCTAssertEqual(store.userPlaylists[0].name, "第200个大容量歌单")
        XCTAssertEqual(store.userPlaylists[0].trackCount, LibraryStore.maxTracksPerPlaylist)
        XCTAssertTrue(summary.formatUserMessage().contains("截断 9 首"))
        XCTAssertTrue(summary.formatUserMessage().contains("跳过 2 个"))
    }

    @MainActor
    func testImportPlaylistBackupAsyncPreloadsOffMainAcrossManyPlaylistsAndPreservesLruBounds() async throws {
        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("LXPureAsyncBackupMergeTest_\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let store = LibraryStore(baseDirectory: tempDir)
        var seededIds: [Int: Int64] = [:]

        // Seed 8 playlists (> maxCachedTrackLists == 3): odd ones have blank cover, even ones have pre-existing cover
        for i in 1...8 {
            let existingCover: String? = (i % 2 == 0) ? "https://img.example.com/keep_\(i).jpg" : nil
            let seedTrack = Track(
                id: "wy_seed_\(i)",
                title: "初始曲_\(i)",
                artist: "歌手",
                songmid: "seed_\(i)"
            )
            guard case .created(let plId, _, _) = store.createPlaylist(
                name: "同名合并歌单_\(i)",
                coverUrl: existingCover,
                tracks: [seedTrack]
            ) else {
                XCTFail("Failed to seed playlist \(i)")
                return
            }
            seededIds[i] = plId
        }

        store.flushPendingWrites()
        store.evictTrackCaches()
        XCTAssertEqual(store.cachedTrackListCount, 0)

        var importedPlaylists: [ImportedUserPlaylist] = []
        for i in 1...8 {
            let seedDup = Track(id: "wy_seed_\(i)", title: "初始曲_\(i)", artist: "歌手", songmid: "seed_\(i)")
            let newTrack = Track(
                id: "tx_added_\(i)",
                title: "追加曲_\(i)",
                artist: "歌手",
                source: .tx,
                songmid: "added_\(i)",
                coverUrl: "https://img.example.com/track_fallback_\(i).jpg"
            )
            importedPlaylists.append(
                ImportedUserPlaylist(
                    name: "同名合并歌单_\(i)",
                    description: "异步合并描述_\(i)",
                    coverUrl: "https://img.example.com/explicit_pl_\(i).jpg",
                    sourceUrl: "wy:1000\(i)",
                    tracks: (i <= 6) ? [seedDup, newTrack] : [seedDup]
                )
            )
        }

        let backup = ParsedPlaylistBackup(
            favoritesTracks: [],
            userPlaylists: importedPlaylists,
            isSingleList: false,
            sourceFormat: "playList_v2"
        )

        let summary = await store.importPlaylistBackupAsync(backup)
        XCTAssertLessThanOrEqual(store.cachedTrackListCount, LibraryStore.maxCachedTrackLists)
        XCTAssertEqual(summary.createdPlaylistsCount, 0)
        // Playlists 1..6 added 1 track each; playlist 7 had 0 new tracks & blank cover/desc/sourceUrl filled; playlist 8 had 0 new tracks & blank desc/sourceUrl filled -> all 8 merged!
        XCTAssertEqual(summary.mergedPlaylistsCount, 8)
        XCTAssertEqual(summary.addedPlaylistTracksCount, 6)

        store.flushPendingWrites()
        let reloaded = LibraryStore(baseDirectory: tempDir)
        for i in 1...8 {
            let plId = try XCTUnwrap(seededIds[i])
            let plMeta = try XCTUnwrap(reloaded.userPlaylists.first(where: { $0.id == plId }))
            if i % 2 == 0 {
                // Pre-existing cover must NOT be overwritten
                XCTAssertEqual(plMeta.coverUrl, "https://img.example.com/keep_\(i).jpg")
            } else {
                // Blank cover must receive explicit imported.coverUrl (NOT clobbered by track_fallback cover!)
                XCTAssertEqual(plMeta.coverUrl, "https://img.example.com/explicit_pl_\(i).jpg")
            }
            XCTAssertEqual(plMeta.description, "异步合并描述_\(i)")
            XCTAssertEqual(plMeta.sourceUrl, "wy:1000\(i)")

            let loadedTracks = await reloaded.loadTracksAsync(forPlaylistId: plId)
            if i <= 6 {
                XCTAssertEqual(loadedTracks.map(\.id), ["wy_seed_\(i)", "tx_added_\(i)"])
            } else {
                XCTAssertEqual(loadedTracks.map(\.id), ["wy_seed_\(i)"])
            }
        }

        // Second async import is 100% idempotent and still respects LRU bounds
        reloaded.evictTrackCaches()
        let summary2 = await reloaded.importPlaylistBackupAsync(backup)
        XCTAssertLessThanOrEqual(reloaded.cachedTrackListCount, LibraryStore.maxCachedTrackLists)
        XCTAssertEqual(summary2.mergedPlaylistsCount, 0)
        XCTAssertEqual(summary2.addedPlaylistTracksCount, 0)
        XCTAssertEqual(summary2.formatUserMessage(), "备份中的歌单与曲目均已存在，无需重复导入")
    }

    @MainActor
    func testKugouBidirectionalLxMusicInteropUnknownSourceSkipAndFullPlaylistCoverGuard() throws {
        // 1. Kugou export strips `kg_` prefix for original LX Music; import restores canonical `kg_` prefix
        let kgTrack = Track(
            id: "kg_558899_DDEEFF001122",
            title: "浮夸",
            artist: "陈奕迅",
            album: "U87",
            source: .kg,
            songmid: "558899",
            durationMs: 283_000,
            hash: "DDEEFF001122"
        )
        let exportedKgJson = try PlaylistBackupCodec.buildFavoritesPlaylistJson(favorites: [kgTrack]).get()
        let exportedRoot = try XCTUnwrap(
            JSONSerialization.jsonObject(with: Data(exportedKgJson.utf8)) as? [String: Any]
        )
        let exportedList = try XCTUnwrap((exportedRoot["data"] as? [String: Any])?["list"] as? [[String: Any]])
        XCTAssertEqual(exportedList[0]["id"] as? String, "558899_DDEEFF001122")

        // Import native LX Music Kugou ID + unknown source (`bd`) + missing source
        let mixedLxJson = #"""
        {
          "type": "playListPart_v2",
          "data": {
            "id": "love",
            "name": "我的收藏",
            "list": [
              {
                "id": "558899_DDEEFF001122",
                "name": "浮夸",
                "singer": "陈奕迅",
                "source": "kg",
                "interval": "04:43",
                "meta": {
                  "songId": "558899",
                  "hash": "DDEEFF001122",
                  "albumName": "U87"
                }
              },
              {
                "id": "bd_123456",
                "name": "旧版百度未知源",
                "singer": "未知",
                "source": "bd",
                "meta": { "songId": "123456" }
              },
              {
                "id": "missing_src_1",
                "name": "缺失平台字段",
                "singer": "未知",
                "meta": { "songId": "1" }
              }
            ]
          }
        }
        """#
        let parsedMixed = try PlaylistBackupCodec.parseBackupPayload(Data(mixedLxJson.utf8)).get()
        XCTAssertEqual(parsedMixed.skippedTrackCount, 2)
        XCTAssertEqual(parsedMixed.favoritesTracks.count, 1)
        XCTAssertEqual(parsedMixed.favoritesTracks[0].id, "kg_558899_DDEEFF001122")
        XCTAssertEqual(parsedMixed.favoritesTracks[0].songmid, "558899")

        // Deduplicates 100% against existing LX Pure Kugou favorite
        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("LXPureKgAndFullCoverTest_\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }
        let store = LibraryStore(baseDirectory: tempDir)
        XCTAssertTrue(store.toggleFavorite(kgTrack))
        let dedupSummary = store.importPlaylistBackup(parsedMixed)
        XCTAssertEqual(dedupSummary.addedFavoritesCount, 0)

        // 2. Full (5,000-track) playlist with blank cover must NOT borrow cover from truncated/unadded tracks
        let fullSeedTracks = (0..<LibraryStore.maxTracksPerPlaylist).map { i in
            Track(id: "wy_full_\(i)", title: "满员曲\(i)", artist: "歌手", songmid: "full_\(i)")
        }
        guard case .created(let fullPlId, _, _) = store.createPlaylist(
            name: "满员无封面歌单",
            tracks: fullSeedTracks
        ) else {
            XCTFail("Failed to create full playlist")
            return
        }
        let truncatedBackup = ParsedPlaylistBackup(
            favoritesTracks: [],
            userPlaylists: [
                ImportedUserPlaylist(
                    name: "满员无封面歌单",
                    description: "",
                    coverUrl: nil,
                    sourceUrl: nil,
                    tracks: [
                        Track(
                            id: "wy_overflow_1",
                            title: "无法入库的超限曲",
                            artist: "歌手",
                            songmid: "overflow_1",
                            coverUrl: "https://img.example.com/should_not_borrow.jpg"
                        )
                    ]
                )
            ],
            isSingleList: true,
            sourceFormat: "playListPart_v2"
        )
        let fullMergeSummary = store.importPlaylistBackup(truncatedBackup)
        XCTAssertEqual(fullMergeSummary.addedPlaylistTracksCount, 0)
        XCTAssertEqual(fullMergeSummary.truncatedTracksCount, 1)
        XCTAssertEqual(fullMergeSummary.mergedPlaylistsCount, 0)
        let updatedFullPl = try XCTUnwrap(store.userPlaylists.first(where: { $0.id == fullPlId }))
        XCTAssertNil(updatedFullPl.coverUrl)
    }
}
