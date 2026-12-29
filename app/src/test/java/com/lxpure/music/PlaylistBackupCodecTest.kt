package com.lxpure.music

import androidx.room.DatabaseConfiguration
import androidx.room.InvalidationTracker
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.lxpure.music.data.backup.ImportedUserPlaylist
import com.lxpure.music.data.backup.ParsedPlaylistBackup
import com.lxpure.music.data.backup.PlaylistBackupCodec
import com.lxpure.music.data.local.AppDatabase
import com.lxpure.music.data.local.DownloadDao
import com.lxpure.music.data.local.FavoriteDao
import com.lxpure.music.data.local.FavoriteEntity
import com.lxpure.music.data.local.HistoryDao
import com.lxpure.music.data.local.ListeningEventDao
import com.lxpure.music.data.local.ListeningLegacySnapshotDao
import com.lxpure.music.data.local.PlaylistCountTuple
import com.lxpure.music.data.local.PlaylistDao
import com.lxpure.music.data.local.PlaylistEntity
import com.lxpure.music.data.local.PlaylistTrackEntity
import com.lxpure.music.data.local.PlaylistWithCountRow
import com.lxpure.music.data.local.SearchHistoryDao
import com.lxpure.music.data.local.UserApiDao
import com.lxpure.music.data.repository.LibraryRepository
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.QualityInfo
import com.lxpure.music.domain.model.Track
import com.lxpure.music.domain.model.UserPlaylist
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.lang.reflect.Proxy
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.util.zip.GZIPOutputStream

class PlaylistBackupCodecTest {

    private fun gzipBytes(text: String): ByteArray {
        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { gzip ->
            gzip.write(text.toByteArray(StandardCharsets.UTF_8))
        }
        return baos.toByteArray()
    }

    @Test
    fun sanitizeFileNameAndDefaultNamesHandleUnsafeCharsAndLengthCaps() {
        assertEquals("playlist", PlaylistBackupCodec.sanitizeFileName(""))
        assertEquals("playlist", PlaylistBackupCodec.sanitizeFileName("   ...___///:::**???   "))
        assertEquals(
            "深夜_独处 _ 通勤_歌单",
            PlaylistBackupCodec.sanitizeFileName(" .._深夜/独处 :  通勤?歌单_.. ")
        )
        val overlong = "A".repeat(80)
        assertEquals(48, PlaylistBackupCodec.sanitizeFileName(overlong).length)
        assertEquals(
            "我喜欢的.txt",
            PlaylistBackupCodec.defaultPlainTextFileName("我喜欢的")
        )
        assertEquals(
            "lx_list_part_华语摇滚.json",
            PlaylistBackupCodec.defaultSinglePlaylistJsonFileName("华语摇滚")
        )
        assertEquals(
            "lx_list_backup_20261227.json",
            PlaylistBackupCodec.defaultFullBackupFileName(LocalDate.of(2026, 12, 27))
        )
    }

    @Test
    fun formatPlainTextTrackListSanitizesLineBreaksUnknownArtistsAndBlankTitles() {
        assertEquals("", PlaylistBackupCodec.formatPlainTextTrackList(emptyList()))

        val tracks = listOf(
            Track(id = "wy_1", title = "晴天\r\n\t(Live)", artist = "周杰伦\nJay"),
            Track(id = "wy_2", title = "   \r\n\t  ", artist = "会被跳过"),
            Track(id = "wy_3", title = "无名旋律", artist = "未知歌手"),
            Track(id = "wy_4", title = "纯音乐曲", artist = "<unknown>"),
            Track(id = "local_5", title = "本地录音", artist = "   ", source = MusicSource.LOCAL)
        )

        val formatted = PlaylistBackupCodec.formatPlainTextTrackList(tracks)
        assertEquals(
            listOf(
                "晴天 (Live) - 周杰伦 Jay",
                "无名旋律",
                "纯音乐曲",
                "本地录音"
            ).joinToString("\n"),
            formatted
        )
    }

    @Test
    fun resolveShareableSourceUrlExtractsEmbeddedLinksAndPlatformCodes() {
        assertNull(PlaylistBackupCodec.resolveShareableSourceUrl(null))
        assertNull(PlaylistBackupCodec.resolveShareableSourceUrl("   "))
        assertNull(PlaylistBackupCodec.resolveShareableSourceUrl("leaderboard:wy:19723756"))
        assertNull(PlaylistBackupCodec.resolveShareableSourceUrl("kg:998877"))

        assertEquals(
            "https://163cn.tv/AbCdEf",
            PlaylistBackupCodec.resolveShareableSourceUrl("分享「宝藏歌单」: (https://163cn.tv/AbCdEf)，快来听！")
        )
        assertEquals(
            "https://y.qq.com/n/ryqq/playlist/88776655",
            PlaylistBackupCodec.resolveShareableSourceUrl("[https://y.qq.com/n/ryqq/playlist/88776655].;")
        )
        assertEquals(
            "https://music.163.com/#/playlist?id=123456",
            PlaylistBackupCodec.resolveShareableSourceUrl("wy:123456")
        )
        assertEquals(
            "https://y.qq.com/n/ryqq/playlist/654321",
            PlaylistBackupCodec.resolveShareableSourceUrl("TX:654321")
        )
        assertEquals(
            "https://www.kuwo.cn/playlist_detail/789012",
            PlaylistBackupCodec.resolveShareableSourceUrl("kw:789012")
        )

        val oversizedUrl = "https://music.163.com/playlist?id=" + "1".repeat(1200)
        assertNull(PlaylistBackupCodec.resolveShareableSourceUrl(oversizedUrl))
    }

    @Test
    fun exportJsonEmitsOfficialLxV2StructureWithQualitiesMapAndNeverLeaksCachedPaths() {
        val wyTrack = Track(
            id = "wy_186016",
            title = "晴天",
            artist = "周杰伦",
            album = "叶惠美",
            source = MusicSource.WY,
            songmid = "186016",
            durationMs = 269_000L,
            coverUrl = "https://p1.music.126.net/cover.jpg",
            qualities = emptyList(), // Must auto-populate default qualitys & _qualitys
            localUri = "content://media/external/audio/media/999", // Must NEVER leak on online track!
            cachedFilePath = "/data/user/0/com.lxpure.music/files/downloads/secret.flac" // Must NEVER leak!
        )
        val sodaTrack = Track(
            id = "soda_track_01",
            title = "汽水热歌",
            artist = "独立音乐人",
            source = MusicSource.SODA,
            songmid = "track_01",
            durationMs = 0L
        )
        val mgTrack = Track(
            id = "mg_60054701923",
            title = "咪咕测试",
            artist = "歌手M",
            source = MusicSource.MG,
            songmid = "60054701923",
            songId = "10086",
            qualities = listOf(QualityInfo("320k", "8.2MB"), QualityInfo("flac", "26.5MB", hash = "AABBCC"))
        )
        val localTrack = Track(
            id = "local_77",
            title = "本地无损",
            artist = "歌手L",
            album = "本地专辑",
            source = MusicSource.LOCAL,
            songmid = "77",
            durationMs = 185_000L,
            coverUrl = "content://media/external/audio/media/77", // Must NOT leak into exported picUrl!
            localUri = "content://media/external/audio/media/77.FLAC",
            cachedFilePath = "/data/user/0/com.lxpure.music/cache/leak.flac"
        )

        val favJson = PlaylistBackupCodec.buildFavoritesPlaylistJson(listOf(wyTrack, sodaTrack))
        assertFalse(favJson.contains("\n")) // Compact JSON (no pretty-print indentation bloat)
        assertFalse(favJson.contains("secret.flac"))
        assertFalse(favJson.contains("cachedFilePath"))
        assertFalse(favJson.contains("content://media/external/audio/media/999"))

        val favRoot = Json.parseToJsonElement(favJson).jsonObject
        assertEquals("playListPart_v2", favRoot["type"]?.jsonPrimitive?.content)
        val favData = favRoot["data"]!!.jsonObject
        assertEquals("love", favData["id"]?.jsonPrimitive?.content)
        assertEquals("我喜欢的", favData["name"]?.jsonPrimitive?.content)

        val wyJson = favData["list"]!!.jsonArray[0].jsonObject
        assertEquals("04:29", wyJson["interval"]?.jsonPrimitive?.content)
        val wyMeta = wyJson["meta"]!!.jsonObject
        // NetEase numeric songmid serialized as Long in meta.songId
        assertEquals(186016L, wyMeta["songId"]?.jsonPrimitive?.longOrNull)
        assertFalse(wyMeta["songId"]!!.jsonPrimitive.isString)
        assertEquals(3, wyMeta["qualitys"]!!.jsonArray.size)
        assertTrue(wyMeta["_qualitys"]!!.jsonObject.containsKey("128k"))
        assertTrue(wyMeta["_qualitys"]!!.jsonObject.containsKey("320k"))
        assertTrue(wyMeta["_qualitys"]!!.jsonObject.containsKey("flac"))

        val sodaJson = favData["list"]!!.jsonArray[1].jsonObject
        assertTrue(sodaJson["interval"] is JsonNull)
        assertNotNull(sodaJson["meta"]!!.jsonObject["_qualitys"])

        val userPlaylist = UserPlaylist(
            id = 42L,
            name = "综合珍藏",
            coverUrl = "https://img.example.com/pl.jpg",
            description = "跨平台无损测试歌单",
            sourceUrl = "tx:99887766",
            trackCount = 2,
            createdAt = 1735280000000L
        )
        val fullBackupRes = PlaylistBackupCodec.buildFullBackupJson(
            favorites = listOf(wyTrack),
            playlists = listOf(userPlaylist to listOf(mgTrack, localTrack))
        )
        assertTrue(fullBackupRes.isSuccess)
        val fullJson = fullBackupRes.getOrThrow()
        assertFalse(fullJson.contains("leak.flac"))

        val fullRoot = Json.parseToJsonElement(fullJson).jsonObject
        assertEquals("playList_v2", fullRoot["type"]?.jsonPrimitive?.content)
        val lists = fullRoot["data"]!!.jsonArray
        assertEquals(2, lists.size)
        assertEquals("love", lists[0].jsonObject["id"]?.jsonPrimitive?.content)

        val plObj = lists[1].jsonObject
        assertEquals("userlist_42", plObj["id"]?.jsonPrimitive?.content)
        assertEquals("tx", plObj["source"]?.jsonPrimitive?.content)
        assertEquals("99887766", plObj["sourceListId"]?.jsonPrimitive?.content)
        assertEquals("tx:99887766", plObj["lxPureSourceUrl"]?.jsonPrimitive?.content)

        val mgMeta = plObj["list"]!!.jsonArray[0].jsonObject["meta"]!!.jsonObject
        assertEquals("60054701923", mgMeta["copyrightId"]?.jsonPrimitive?.content)
        assertEquals(10086L, mgMeta["id"]?.jsonPrimitive?.longOrNull)
        assertEquals("AABBCC", mgMeta["_qualitys"]!!.jsonObject["flac"]!!.jsonObject["hash"]?.jsonPrimitive?.content)

        val localMeta = plObj["list"]!!.jsonArray[1].jsonObject["meta"]!!.jsonObject
        assertEquals("content://media/external/audio/media/77.FLAC", localMeta["filePath"]?.jsonPrimitive?.content)
        assertEquals("flac", localMeta["ext"]?.jsonPrimitive?.content)
        assertEquals("", localMeta["picUrl"]?.jsonPrimitive?.content) // Local content:// cover never leaked
        assertNull(localMeta["qualitys"])
        assertNull(localMeta["_qualitys"])

        // Playlist with local file:// cover omits lxPureCoverUrl on export
        val localCoverPl = userPlaylist.copy(coverUrl = "file:///var/mobile/Containers/LocalArtwork/abc.jpg")
        val localCoverJson = PlaylistBackupCodec.buildSingleUserPlaylistJson(localCoverPl, listOf(wyTrack))
        assertFalse(localCoverJson.contains("LocalArtwork"))
        assertNull(Json.parseToJsonElement(localCoverJson).jsonObject["data"]!!.jsonObject["lxPureCoverUrl"])

        // Empty full backup fails cleanly
        val emptyRes = PlaylistBackupCodec.buildFullBackupJson(emptyList(), emptyList())
        assertTrue(emptyRes.isFailure)
        assertEquals("当前没有可导出的收藏或歌单", emptyRes.exceptionOrNull()?.message)
    }

    @Test
    fun losslessRoundTripPreservesAllTrackAndPlaylistMetadata() {
        val originalTrack = Track(
            id = "tx_0039MnYb0qxYhV",
            title = "千里之外",
            artist = "周杰伦 / 费玉清",
            album = "依然范特西",
            source = MusicSource.TX,
            songmid = "0039MnYb0qxYhV",
            durationMs = 256_789L, // Sub-second precision preserved via lxPureDurationMs!
            coverUrl = "https://y.gtimg.cn/music/photo_new/T002R500x500M000002jLGWe16Tf1H.jpg",
            albumId = "14587",
            albumMid = "002jLGWe16Tf1H",
            hash = "HASH_12345",
            strMediaMid = "004M3N2B1QX",
            songId = "97773",
            qualities = listOf(
                QualityInfo("128k", "3.9MB"),
                QualityInfo("320k", "9.8MB"),
                QualityInfo("flac24bit", "58.4MB", hash = "HIRES_HASH")
            ),
            artistNames = listOf("周杰伦", "费玉清")
        )
        val playlist = UserPlaylist(
            id = 9L,
            name = "中国风精选",
            coverUrl = "https://img.example.com/guofeng.jpg",
            description = "精选双歌手合唱与无损曲目",
            sourceUrl = "分享歌单 https://y.qq.com/n/ryqq/playlist/77889900",
            trackCount = 1,
            createdAt = 1735000000000L
        )

        val singleJson = PlaylistBackupCodec.buildSingleUserPlaylistJson(playlist, listOf(originalTrack))
        val parsed = PlaylistBackupCodec.parseBackupPayload(singleJson.toByteArray(StandardCharsets.UTF_8)).getOrThrow()

        assertTrue(parsed.isSingleList)
        assertEquals("playListPart_v2", parsed.sourceFormat)
        assertTrue(parsed.favoritesTracks.isEmpty())
        assertEquals(1, parsed.userPlaylists.size)

        val importedPl = parsed.userPlaylists.single()
        assertEquals("中国风精选", importedPl.name)
        assertEquals("精选双歌手合唱与无损曲目", importedPl.description)
        assertEquals("https://img.example.com/guofeng.jpg", importedPl.coverUrl)
        assertEquals("分享歌单 https://y.qq.com/n/ryqq/playlist/77889900", importedPl.sourceUrl)
        assertEquals(listOf(originalTrack), importedPl.tracks)
    }

    @Test
    fun parsesOfficialGzippedLxmcAllDataV2AndPlayListV2Payloads() {
        val allDataV2Json = """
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
                      "name": "晴天（重复项应自动去重）",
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
        """.trimIndent()

        val lxmcBytes = gzipBytes(allDataV2Json)
        val parsed = PlaylistBackupCodec.parseBackupPayload(lxmcBytes).getOrThrow()

        assertFalse(parsed.isSingleList)
        assertEquals("allData_v2", parsed.sourceFormat)
        assertEquals(1, parsed.favoritesTracks.size)
        val fav = parsed.favoritesTracks.single()
        assertEquals("wy_186016", fav.id)
        assertEquals("186016", fav.songmid)
        assertEquals(269_000L, fav.durationMs)

        // Empty default & empty temp were skipped; non-empty default & userlist_168000 imported
        assertEquals(2, parsed.userPlaylists.size)
        assertEquals("试听列表", parsed.userPlaylists[0].name)
        assertEquals((3600L + 120L + 3L) * 1000L, parsed.userPlaylists[0].tracks.single().durationMs)

        assertEquals("洛雪桌面同步单", parsed.userPlaylists[1].name)
        assertEquals("wy:24681012", parsed.userPlaylists[1].sourceUrl)
        assertEquals("来自 LX Music Desktop", parsed.userPlaylists[1].description)
        assertEquals("https://p2.music.126.net/pl.jpg", parsed.userPlaylists[1].coverUrl)
    }

    @Test
    fun parsesLegacyLxV1FormatsFlac32BitMigrationAndV1140DoubleEncodedString() {
        // 1. Legacy v1 playList with flac32bit -> flac24bit and Kugou v1 track without top-level id
        val v1PlayListJson = "\uFEFF" + """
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
        """.trimIndent()

        // Wrap in LX Music v1.14.0 double-serialized JSON string!
        val doubleSerialized = Json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(v1PlayListJson))
        val parsedDouble = PlaylistBackupCodec.parseBackupPayload(doubleSerialized.toByteArray(StandardCharsets.UTF_8)).getOrThrow()

        assertEquals(1, parsedDouble.userPlaylists.size)
        val pl = parsedDouble.userPlaylists.single()
        assertEquals("我喜欢的", pl.name)
        val kgTrack = pl.tracks.single()
        assertEquals("kg_990011_ABCDEF012345", kgTrack.id)
        assertEquals("990011", kgTrack.songmid)
        assertEquals("ABCDEF012345", kgTrack.hash)
        assertEquals("https://img.kugou.com/1.jpg", kgTrack.coverUrl)
        assertEquals(225_000L, kgTrack.durationMs)
        assertEquals(listOf("128k", "flac24bit"), kgTrack.qualities.map { it.type })

        // 2. Historic typo "defautlList" (single list) & v1 "allData" with defaultList fallback
        val defautlListJson = """
            {
              "type": "defautlList",
              "data": {
                "list": [
                  { "id": "wy_100", "name": "单列表试听曲", "singer": "歌手A", "source": "wy", "songmid": 100 }
                ]
              }
            }
        """.trimIndent()
        val parsedDefautl = PlaylistBackupCodec.parseBackupPayload(defautlListJson.toByteArray()).getOrThrow()
        assertTrue(parsedDefautl.isSingleList)
        assertEquals("试听列表", parsedDefautl.userPlaylists.single().name)
        assertEquals("wy_100", parsedDefautl.userPlaylists.single().tracks.single().id)

        val allDataFallbackJson = """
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
        """.trimIndent()
        val parsedAllData = PlaylistBackupCodec.parseBackupPayload(allDataFallbackJson.toByteArray()).getOrThrow()
        assertFalse(parsedAllData.isSingleList)
        assertEquals("试听列表", parsedAllData.userPlaylists.single().name)
    }

    @Test
    fun rejectsWrongEnvelopeTypesCorruptGzipBinaryOversizedAndZipBombSafely() {
        // 1. lx-sources bundle
        val sourcesErr = PlaylistBackupCodec.parseBackupPayload(
            """{"type":"lx-sources","sources":[]}""".toByteArray()
        ).exceptionOrNull()
        assertEquals("这是音源脚本包，请前往「自定义音源管理」导入", sourcesErr?.message)

        // 2. setting / setting_v2
        val settingErr = PlaylistBackupCodec.parseBackupPayload(
            """{"type":"setting_v2","data":{}}""".toByteArray()
        ).exceptionOrNull()
        assertEquals("这是洛雪设置备份文件，不包含歌单数据", settingErr?.message)

        // 3. Unknown type
        val unknownErr = PlaylistBackupCodec.parseBackupPayload(
            """{"type":"other_app_backup","data":[]}""".toByteArray()
        ).exceptionOrNull()
        assertEquals("不支持的歌单备份格式", unknownErr?.message)

        // 4. Empty payload
        assertEquals(
            "备份文件内容为空",
            PlaylistBackupCodec.parseBackupPayload(ByteArray(0)).exceptionOrNull()?.message
        )

        // 5. Corrupt GZIP header
        val corruptGzip = byteArrayOf(0x1F.toByte(), 0x8B.toByte(), 0x08, 0x00, 0x12, 0x34, 0x56)
        assertEquals(
            "无法解压 .lxmc 备份文件，文件可能已损坏",
            PlaylistBackupCodec.parseBackupPayload(corruptGzip).exceptionOrNull()?.message
        )

        // 6. Binary file with NUL bytes (e.g. PNG header)
        val binaryPng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x00, 0x0A, 0x1A, 0x0A)
        assertEquals(
            "不是有效的歌单 JSON 或洛雪 .lxmc 备份文件",
            PlaylistBackupCodec.parseBackupPayload(binaryPng).exceptionOrNull()?.message
        )

        // 7. Split size limits: plain JSON allows > 8 MB (up to 16 MB), rejects > 16 MB; GZIP rejects > 8 MB
        val nineMbValidJson = buildString(9 * 1024 * 1024 + 128) {
            append("""{"type":"playListPart_v2","data":{"id":"userlist_big","name":"大歌单","list":[]}}""")
            repeat(9 * 1024 * 1024) { append(' ') }
        }
        val parsedNineMb = PlaylistBackupCodec.parseBackupPayload(nineMbValidJson.toByteArray(StandardCharsets.UTF_8))
        assertTrue(parsedNineMb.isSuccess)
        assertEquals("大歌单", parsedNineMb.getOrThrow().userPlaylists.single().name)

        val oversizedPlain = ByteArray(PlaylistBackupCodec.MAX_IMPORT_PLAIN_JSON_BYTES + 1) { ' '.code.toByte() }
        assertEquals(
            "JSON 备份文件过大（上限 16 MB）",
            PlaylistBackupCodec.parseBackupPayload(oversizedPlain).exceptionOrNull()?.message
        )

        val oversizedGzip = ByteArray(PlaylistBackupCodec.MAX_IMPORT_COMPRESSED_BYTES + 1) { 0x41.toByte() }.apply {
            this[0] = 0x1F.toByte()
            this[1] = 0x8B.toByte()
        }
        assertEquals(
            "压缩备份文件过大（上限 8 MB）",
            PlaylistBackupCodec.parseBackupPayload(oversizedGzip).exceptionOrNull()?.message
        )

        // 8. GZIP zip-bomb (~18 KB compressed -> > 17 MB uncompressed): aborts cleanly at 16 MB cap without OOM!
        val bombBaOut = ByteArrayOutputStream()
        GZIPOutputStream(bombBaOut).use { gz ->
            val chunk = ByteArray(64 * 1024) { 'A'.code.toByte() }
            val totalChunks = (PlaylistBackupCodec.MAX_IMPORT_DECOMPRESSED_BYTES / chunk.size) + 16
            repeat(totalChunks) {
                gz.write(chunk)
            }
        }
        val zipBombBytes = bombBaOut.toByteArray()
        assertTrue(zipBombBytes.size < 128 * 1024) // Tiny compressed payload
        val bombErr = PlaylistBackupCodec.parseBackupPayload(zipBombBytes).exceptionOrNull()
        assertEquals("备份文件解压后体积超出安全上限（16 MB）", bombErr?.message)
    }

    @Test
    fun sanitizesLocalUrisAndHandlesDirtyJsonNullsWithoutCrashing() {
        val adversarialJson = """
            {
              "type": "playListPart_v2",
              "data": {
                "id": "userlist_dirty",
                "name": "   ",
                "list": [
                  null,
                  12345,
                  { "id": "wy_missing_name", "name": "   ", "singer": "Ghost" },
                  { "name": "缺少ID和Songmid的无效项", "source": "wy" },
                  {
                    "id": "local_safe",
                    "name": "合法MediaStore音频",
                    "singer": null,
                    "source": "local",
                    "interval": null,
                    "meta": {
                      "filePath": "content://media/external/audio/media/123",
                      "picUrl": null,
                      "hash": null,
                      "albumMid": null
                    }
                  },
                  {
                    "id": "local_exploit_app_db",
                    "name": "伪造私有目录路径",
                    "singer": "Attacker",
                    "source": "local",
                    "img": "file:///data/data/com.lxpure.music/databases/lx_pure.db",
                    "meta": {
                      "filePath": "file:///data/data/com.lxpure.music/databases/lx_pure.db",
                      "picUrl": "file:///data/data/com.lxpure.music/shared_prefs/secret.xml"
                    }
                  },
                  {
                    "id": "local_exploit_traversal",
                    "name": "伪造路径穿越",
                    "singer": "Attacker",
                    "source": "local",
                    "meta": {
                      "filePath": "content://media/../com.lxpure.music/secret",
                      "picUrl": "content://com.lxpure.music.provider/internal/file.png"
                    }
                  },
                  {
                    "id": "local_exploit_encoded_traversal",
                    "name": "伪造URL编码路径穿越",
                    "singer": "Attacker",
                    "source": "local",
                    "meta": {
                      "filePath": "content://media/external/%2e%2e/123",
                      "picUrl": "https://evil.example.com/has space/cover.jpg"
                    }
                  },
                  {
                    "id": "wy_online_injected_uri",
                    "name": "在线曲目注入本地URI",
                    "singer": "歌手X",
                    "source": "wy",
                    "interval": "-05:10",
                    "localUri": "content://media/external/audio/media/2048",
                    "cachedFilePath": "/sdcard/Music/hijack.mp3",
                    "meta": {
                      "songId": 778899,
                      "albumId": 554433,
                      "filePath": "content://media/external/audio/media/2048",
                      "picUrl": "https://p1.music.126.net/valid_cover.jpg"
                    }
                  }
                ],
                "lxPureCoverUrl": "file:///data/data/com.lxpure.music/files/steal.png",
                "picUrl": "content://media/external/images/media/99"
              }
            }
        """.trimIndent()

        val parsed = PlaylistBackupCodec.parseBackupPayload(adversarialJson.toByteArray()).getOrThrow()
        val pl = parsed.userPlaylists.single()
        assertEquals("未命名歌单", pl.name)
        assertNull(pl.coverUrl) // Non-HTTP playlist covers sanitized to null!
        assertEquals(5, pl.tracks.size)

        val safeLocal = pl.tracks[0]
        assertEquals("未知歌手", safeLocal.artist)
        assertEquals(0L, safeLocal.durationMs)
        assertNull(safeLocal.coverUrl) // JsonNull must NOT become "null"!
        assertNull(safeLocal.hash)
        assertNull(safeLocal.albumMid)
        assertEquals("content://media/external/audio/media/123", safeLocal.localUri)
        assertNull(safeLocal.cachedFilePath)

        val blockedFileScheme = pl.tracks[1]
        assertNull(blockedFileScheme.localUri)
        assertNull(blockedFileScheme.coverUrl) // file:// picUrl & img rejected to null!
        assertNull(blockedFileScheme.cachedFilePath)

        val blockedTraversal = pl.tracks[2]
        assertNull(blockedTraversal.localUri)
        assertNull(blockedTraversal.coverUrl) // content:// picUrl rejected to null!

        val blockedEncodedTraversal = pl.tracks[3]
        assertNull(blockedEncodedTraversal.localUri) // %2e%2e rejected by strict regex!
        assertNull(blockedEncodedTraversal.coverUrl) // whitespace in URL rejected!

        val onlineSanitized = pl.tracks[4]
        assertNull(onlineSanitized.localUri)
        assertNull(onlineSanitized.cachedFilePath)
        assertEquals("https://p1.music.126.net/valid_cover.jpg", onlineSanitized.coverUrl)
        assertEquals(0L, onlineSanitized.durationMs)
        assertEquals("554433", onlineSanitized.albumId)
    }

    @Test
    fun repositoryImportMergesNonDestructivelyPreservesOrderIsIdempotentAndEnforcesLimits() = runBlocking {
        val harness = FakeLibraryDbHarness()
        val repo = harness.repository

        // Seed existing library: 1 favorite [F0], 1 playlist "通勤节奏" (blank cover, 1 track [T0])
        val f0 = Track(id = "wy_f0", title = "老收藏", artist = "歌手0", songmid = "f0")
        val t0 = Track(id = "wy_t0", title = "老歌单曲0", artist = "歌手0", songmid = "t0", coverUrl = null)
        harness.seedFavorite(f0, addedAt = 1_000L)
        val seededPlaylistId = harness.seedPlaylist(name = "通勤节奏", coverUrl = null, createdAt = 1_000L, tracks = listOf(t0))

        // Verify single exports work on seeded state
        assertTrue(repo.exportFavoritesPlaylistJson().isSuccess)
        val singlePlExport = repo.exportUserPlaylistJsonInternal(seededPlaylistId, runInTransaction = { it() }).getOrThrow()
        assertEquals("通勤节奏", singlePlExport.first.name)

        // Import backup with Favorites [F1, F0(dup), F2] and Playlists ["深夜独处" (P1), "通勤节奏" (existing), "运动燃曲" (P2)]
        val f1 = Track(id = "wy_f1", title = "新喜欢1", artist = "歌手1", songmid = "f1")
        val f2 = Track(id = "wy_f2", title = "新喜欢2", artist = "歌手2", songmid = "f2")
        val p1Track = Track(id = "tx_p1", title = "独处曲", artist = "歌手A", source = MusicSource.TX, songmid = "p1")
        val mergedTrack = Track(
            id = "wy_t1",
            title = "合并新增曲",
            artist = "歌手B",
            songmid = "t1",
            coverUrl = "https://img.example.com/track_cover.jpg"
        )
        val p2Track = Track(id = "kw_p2", title = "运动曲", artist = "歌手C", source = MusicSource.KW, songmid = "p2")

        val backup = ParsedPlaylistBackup(
            favoritesTracks = listOf(f1, f0, f2),
            userPlaylists = listOf(
                ImportedUserPlaylist(name = "深夜独处", tracks = listOf(p1Track)),
                ImportedUserPlaylist(
                    name = "  通勤节奏  ",
                    coverUrl = "https://img.example.com/merged_cover.jpg",
                    tracks = listOf(t0, mergedTrack)
                ),
                ImportedUserPlaylist(name = "运动燃曲", tracks = listOf(p2Track))
            ),
            isSingleList = false,
            sourceFormat = "playList_v2"
        )

        val summary1 = repo.importPlaylistBackupInternal(
            parsed = backup,
            nowEpochMs = 5_000L,
            runInTransaction = { it() }
        )
        assertEquals(2, summary1.addedFavoritesCount)
        assertEquals(2, summary1.createdPlaylistsCount)
        assertEquals(1, summary1.mergedPlaylistsCount)
        assertEquals(3, summary1.addedPlaylistTracksCount)
        assertEquals(0, summary1.truncatedTracksCount)
        assertEquals(0, summary1.skippedPlaylistLimitCount)
        assertEquals(
            "导入完成：新增 2 首喜欢，新建 2 个歌单，合并更新 1 个同名歌单",
            summary1.formatUserMessage()
        )

        // Verify ORDER BY addedAt DESC places [F1, F2] at the top in exact backup order ahead of [F0]
        assertEquals(
            listOf("wy_f1", "wy_f2", "wy_f0"),
            harness.getFavoritesOrderedDesc().map { it.id }
        )

        // Verify ORDER BY createdAt DESC places ["深夜独处", "运动燃曲"] in exact backup order ahead of ["通勤节奏"]
        val orderedPlaylists = harness.getPlaylistsOrderedDesc()
        assertEquals(listOf("深夜独处", "运动燃曲", "通勤节奏"), orderedPlaylists.map { it.name })

        // Verify existing "通勤节奏" preserved [t0, mergedTrack] order (prepend = false) and filled blank coverUrl
        val mergedPl = orderedPlaylists.first { it.name == "通勤节奏" }
        assertEquals("https://img.example.com/merged_cover.jpg", mergedPl.coverUrl)
        assertEquals(listOf("wy_t0", "wy_t1"), harness.getPlaylistTracksOrdered(mergedPl.id).map { it.id })

        // Re-importing the exact same backup is 100% idempotent (zero duplicate rows, friendly message)
        val summary2 = repo.importPlaylistBackupInternal(
            parsed = backup,
            nowEpochMs = 9_000L,
            runInTransaction = { it() }
        )
        assertEquals(0, summary2.addedFavoritesCount)
        assertEquals(0, summary2.createdPlaylistsCount)
        assertEquals(0, summary2.mergedPlaylistsCount)
        assertEquals("备份中的歌单与曲目均已存在，无需重复导入", summary2.formatUserMessage())

        // Empty backup payload message
        val emptySummary = repo.importPlaylistBackupInternal(
            parsed = ParsedPlaylistBackup(emptyList(), emptyList(), isSingleList = false, sourceFormat = "playList_v2"),
            runInTransaction = { it() }
        )
        assertEquals("备份文件中没有可导入的歌单或曲目", emptySummary.formatUserMessage())

        // Full export from repo1 -> parse -> import into fresh repo2 reproduces exact library
        val exportedAllJson = repo.exportAllPlaylistsBackupJsonInternal(runInTransaction = { it() }).getOrThrow()
        val reparsed = PlaylistBackupCodec.parseBackupPayload(exportedAllJson.toByteArray()).getOrThrow()
        val harness2 = FakeLibraryDbHarness()
        harness2.repository.importPlaylistBackupInternal(reparsed, nowEpochMs = 20_000L, runInTransaction = { it() })
        assertEquals(
            harness.getFavoritesOrderedDesc().map { it.id },
            harness2.getFavoritesOrderedDesc().map { it.id }
        )
        assertEquals(
            harness.getPlaylistsOrderedDesc().map { it.name },
            harness2.getPlaylistsOrderedDesc().map { it.name }
        )
        // Empty favorites export fails with friendly message
        val emptyHarness = FakeLibraryDbHarness()
        assertEquals(
            "“我喜欢的”中还没有可导出的歌曲",
            emptyHarness.repository.exportFavoritesPlaylistJson().exceptionOrNull()?.message
        )
    }

    @Test
    fun repositoryEnforcesMaxTotalPlaylistsCapDuringBackupImport() = runBlocking {
        val harness = FakeLibraryDbHarness()
        repeat(LibraryRepository.MAX_TOTAL_PLAYLISTS - 1) { idx ->
            harness.seedPlaylist(name = "已有歌单_$idx", coverUrl = null, createdAt = idx.toLong(), tracks = emptyList())
        }

        val overflowBackup = ParsedPlaylistBackup(
            favoritesTracks = emptyList(),
            userPlaylists = listOf(
                ImportedUserPlaylist(name = "第200个歌单"),
                ImportedUserPlaylist(name = "溢出歌单_A"),
                ImportedUserPlaylist(name = "溢出歌单_B")
            ),
            isSingleList = false,
            sourceFormat = "playList_v2"
        )

        val summary = harness.repository.importPlaylistBackupInternal(
            parsed = overflowBackup,
            nowEpochMs = 10_000L,
            runInTransaction = { it() }
        )
        assertEquals(1, summary.createdPlaylistsCount)
        assertEquals(2, summary.skippedPlaylistLimitCount)
        assertEquals(LibraryRepository.MAX_TOTAL_PLAYLISTS, harness.getPlaylistsOrderedDesc().size)
        assertTrue(summary.formatUserMessage().contains("跳过 2 个"))
    }

    @Test
    fun repositoryMergeBackfillsMetadataPrefersExplicitCoverAndCountsMetadataOnlyMerges() = runBlocking {
        val harness = FakeLibraryDbHarness()
        val repo = harness.repository

        val existingTrack = Track(
            id = "wy_existing",
            title = "已有曲目",
            artist = "歌手A",
            songmid = "existing",
            coverUrl = "https://img.example.com/track_fallback.jpg"
        )
        // Playlist 1: already has existingTrack, blank cover/description/sourceUrl (addedCount will be 0!)
        val pl1Id = harness.seedPlaylist(
            name = "零新增曲目回填单",
            coverUrl = null,
            createdAt = 1_000L,
            tracks = listOf(existingTrack)
        )
        // Playlist 2: empty tracks, blank cover/description/sourceUrl (addedCount > 0, explicit playlist cover MUST beat track cover!)
        val pl2Id = harness.seedPlaylist(
            name = "显式封面优先单",
            coverUrl = null,
            createdAt = 2_000L,
            tracks = emptyList()
        )
        val newTrackWithOwnCover = Track(
            id = "wy_new_track",
            title = "新增曲目",
            artist = "歌手B",
            songmid = "new_track",
            coverUrl = "https://img.example.com/track_own_cover.jpg"
        )

        val backup = ParsedPlaylistBackup(
            favoritesTracks = emptyList(),
            userPlaylists = listOf(
                ImportedUserPlaylist(
                    name = "零新增曲目回填单",
                    description = "回填描述1",
                    coverUrl = "https://img.example.com/pl1_explicit.jpg",
                    sourceUrl = "wy:111222",
                    tracks = listOf(existingTrack)
                ),
                ImportedUserPlaylist(
                    name = "显式封面优先单",
                    description = "回填描述2",
                    coverUrl = "https://img.example.com/pl2_explicit.jpg",
                    sourceUrl = "tx:333444",
                    tracks = listOf(newTrackWithOwnCover)
                )
            ),
            isSingleList = false,
            sourceFormat = "playList_v2"
        )

        val summary = repo.importPlaylistBackupInternal(
            parsed = backup,
            nowEpochMs = 5_000L,
            runInTransaction = { it() }
        )
        // Both playlists must be counted as merged (pl1 via metadata backfill even with addedCount == 0; pl2 via track + metadata)!
        assertEquals(2, summary.mergedPlaylistsCount)
        assertEquals(1, summary.addedPlaylistTracksCount)

        val updatedPl1 = harness.db.playlistDao().getById(pl1Id)!!
        assertEquals("https://img.example.com/pl1_explicit.jpg", updatedPl1.coverUrl)
        assertEquals("回填描述1", updatedPl1.description)
        assertEquals("wy:111222", updatedPl1.sourceUrl)

        val updatedPl2 = harness.db.playlistDao().getById(pl2Id)!!
        assertEquals("https://img.example.com/pl2_explicit.jpg", updatedPl2.coverUrl)
        assertEquals("回填描述2", updatedPl2.description)
        assertEquals("tx:333444", updatedPl2.sourceUrl)

        // Second import is idempotent (0 merged)
        val summaryAgain = repo.importPlaylistBackupInternal(
            parsed = backup,
            nowEpochMs = 6_000L,
            runInTransaction = { it() }
        )
        assertEquals(0, summaryAgain.mergedPlaylistsCount)
        assertEquals("备份中的歌单与曲目均已存在，无需重复导入", summaryAgain.formatUserMessage())
    }

    @Test
    fun legacyV1ParityHandlesDefaultListScriptsBundleMapContainersQualitiesFallbackAndFieldCaps() {
        // 1. Missing type with "scripts" array -> friendly source script bundle error
        val untypedScriptsErr = PlaylistBackupCodec.parseBackupPayload(
            """{"scripts":[{"name":"test.js","script":"console.log(1)"}]}""".toByteArray()
        ).exceptionOrNull()
        assertEquals("这是音源脚本包，请前往「自定义音源管理」导入", untypedScriptsErr?.message)

        // 2. Proper-spelled "defaultList" single-list v1 envelope
        val defaultListV1 = """
            {
              "type": "defaultList",
              "data": {
                "list": [
                  {
                    "name": "咪咕v1老曲目",
                    "singer": "歌手M",
                    "source": "mg",
                    "copyrightId": "600547999",
                    "_types": {
                      "FLAC32BIT": { "size": "55MB", "hash": "H32" },
                      "128K": { "size": "3.5MB" }
                    }
                  }
                ]
              }
            }
        """.trimIndent()
        val parsedDefaultV1 = PlaylistBackupCodec.parseBackupPayload(defaultListV1.toByteArray()).getOrThrow()
        assertTrue(parsedDefaultV1.isSingleList)
        val mgTrack = parsedDefaultV1.userPlaylists.single().tracks.single()
        assertEquals("mg_600547999", mgTrack.id)
        assertEquals("600547999", mgTrack.songmid)
        assertEquals(listOf("flac24bit", "128k"), mgTrack.qualities.map { it.type })

        // 3. "allData" with keyed playList object (loveList, defaultList, tempList, userList),
        //    source prefix dedup ("wy" + "wy:777"), 1000-char description cap, and 30-day duration clamp
        val longDesc = "描".repeat(1500)
        val allDataKeyedJson = """
            {
              "type": "allData",
              "playList": {
                "loveList": [
                  {
                    "id": "wy_love1",
                    "name": "喜爱老歌",
                    "singer": "歌手L",
                    "source": "wy",
                    "meta": {
                      "songId": "love1",
                      "lxPureDurationMs": 999999999999999,
                      "_qualitys": { "FLAC": { "size": "24MB" } }
                    }
                  }
                ],
                "defaultList": {
                  "list": [
                    { "id": "tx_def1", "name": "默认曲", "singer": "歌手D", "source": "tx", "songmid": "def1" }
                  ]
                },
                "tempList": [
                  { "id": "kw_tmp1", "name": "临时曲", "singer": "歌手T", "source": "kw", "songmid": "tmp1" }
                ],
                "userList": [
                  {
                    "id": "u_1",
                    "name": "前缀防重歌单",
                    "source": "wy",
                    "sourceListId": "wy:777888",
                    "description": "$longDesc",
                    "img": "https://p1.music.126.net/u1.jpg",
                    "list": []
                  }
                ]
              }
            }
        """.trimIndent()
        val parsedKeyed = PlaylistBackupCodec.parseBackupPayload(allDataKeyedJson.toByteArray()).getOrThrow()
        assertEquals(1, parsedKeyed.favoritesTracks.size)
        val clampedFav = parsedKeyed.favoritesTracks.single()
        assertEquals(86_400_000L * 30L, clampedFav.durationMs)
        assertEquals(listOf("flac"), clampedFav.qualities.map { it.type })

        assertEquals(3, parsedKeyed.userPlaylists.size)
        assertEquals(setOf("试听列表", "临时列表", "前缀防重歌单"), parsedKeyed.userPlaylists.map { it.name }.toSet())
        val userPl = parsedKeyed.userPlaylists.first { it.name == "前缀防重歌单" }
        assertEquals("wy:777888", userPl.sourceUrl) // Did NOT double to "wy:wy:777888"!
        assertEquals(1000, userPl.description.length)
        assertEquals("https://p1.music.126.net/u1.jpg", userPl.coverUrl)
    }

    @Test
    fun kugouIdBidirectionalLxMusicInteropUnknownSourceSkipAndFullPlaylistCoverGuard() = runBlocking {
        // 1. Exporting LX Pure Kugou track emits native LX Music `<audioId>_<hash>` (without `kg_` prefix),
        //    and re-importing restores canonical `kg_<audioId>_<hash>` for lossless deduplication.
        val kgTrack = Track(
            id = "kg_558899_DDEEFF001122",
            title = "浮夸",
            artist = "陈奕迅",
            album = "U87",
            source = MusicSource.KG,
            songmid = "558899",
            hash = "DDEEFF001122",
            durationMs = 283_000L
        )
        val exportedKgJson = PlaylistBackupCodec.buildFavoritesPlaylistJson(listOf(kgTrack))
        val exportedKgObj = Json.parseToJsonElement(exportedKgJson).jsonObject["data"]!!
            .jsonObject["list"]!!.jsonArray[0].jsonObject
        assertEquals("558899_DDEEFF001122", exportedKgObj["id"]?.jsonPrimitive?.content)

        // Importing native LX Music backup containing `<audioId>_<hash>` + unknown sources (`bd`, missing)
        val mixedLxJson = """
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
        """.trimIndent()
        val parsedMixed = PlaylistBackupCodec.parseBackupPayload(mixedLxJson.toByteArray()).getOrThrow()
        assertEquals(1, parsedMixed.favoritesTracks.size) // `bd` and missing-source skipped, NOT misclassified as WY!
        assertEquals("kg_558899_DDEEFF001122", parsedMixed.favoritesTracks.single().id)
        assertEquals("558899", parsedMixed.favoritesTracks.single().songmid)

        // Deduplicates 100% against existing LX Pure Kugou favorite!
        val harness = FakeLibraryDbHarness()
        harness.seedFavorite(kgTrack, addedAt = 1_000L)
        val dedupSummary = harness.repository.importPlaylistBackupInternal(
            parsed = parsedMixed,
            nowEpochMs = 2_000L,
            runInTransaction = { it() }
        )
        assertEquals(0, dedupSummary.addedFavoritesCount)

        // 2. Full (5,000-track) playlist with blank cover must NOT borrow cover from truncated/unadded tracks
        val fullSeedTracks = (0 until LibraryRepository.MAX_TRACKS_PER_PLAYLIST).map { i ->
            Track(id = "wy_full_$i", title = "满员曲$i", artist = "歌手", songmid = "full_$i", coverUrl = null)
        }
        val fullPlId = harness.seedPlaylist(
            name = "满员无封面歌单",
            coverUrl = null,
            createdAt = 1_000L,
            tracks = fullSeedTracks
        )
        val truncatedBackup = ParsedPlaylistBackup(
            favoritesTracks = emptyList(),
            userPlaylists = listOf(
                ImportedUserPlaylist(
                    name = "满员无封面歌单",
                    description = "",
                    coverUrl = null,
                    sourceUrl = null,
                    tracks = listOf(
                        Track(
                            id = "wy_overflow_1",
                            title = "无法入库的超限曲",
                            artist = "歌手",
                            songmid = "overflow_1",
                            coverUrl = "https://img.example.com/should_not_borrow.jpg"
                        )
                    )
                )
            ),
            isSingleList = true,
            sourceFormat = "playListPart_v2"
        )
        val fullMergeSummary = harness.repository.importPlaylistBackupInternal(
            parsed = truncatedBackup,
            nowEpochMs = 3_000L,
            runInTransaction = { it() }
        )
        assertEquals(0, fullMergeSummary.addedPlaylistTracksCount)
        assertEquals(1, fullMergeSummary.truncatedTracksCount)
        assertEquals(0, fullMergeSummary.mergedPlaylistsCount)
        assertNull(harness.db.playlistDao().getById(fullPlId)?.coverUrl)
    }
}

private class FakeLibraryDbHarness {
    private val favoritesMap = LinkedHashMap<String, FavoriteEntity>()
    private val playlistsMap = LinkedHashMap<Long, PlaylistEntity>()
    private val playlistTracksMap = LinkedHashMap<Long, MutableList<PlaylistTrackEntity>>()
    private var nextPlaylistId = 1L

    private val fakeFavoriteDao = object : FavoriteDao {
        override fun observeAll(): Flow<List<FavoriteEntity>> = emptyFlow()
        override suspend fun getAllOnce(): List<FavoriteEntity> =
            favoritesMap.values.sortedByDescending { it.addedAt }
        override fun observeIds(): Flow<List<String>> = emptyFlow()
        override suspend fun isFavorite(trackId: String): Boolean = favoritesMap.containsKey(trackId)
        override suspend fun upsert(entity: FavoriteEntity) {
            favoritesMap[entity.trackId] = entity
        }
        override suspend fun upsertAll(entities: List<FavoriteEntity>) {
            entities.forEach { favoritesMap[it.trackId] = it }
        }
        override suspend fun delete(trackId: String) {
            favoritesMap.remove(trackId)
        }
    }

    private val fakePlaylistDao = object : PlaylistDao {
        override fun observePlaylists(): Flow<List<PlaylistEntity>> = emptyFlow()
        override suspend fun getAllPlaylistsOnce(): List<PlaylistEntity> =
            playlistsMap.values.sortedByDescending { it.createdAt }
        override fun observePlaylistsWithCounts(): Flow<List<PlaylistWithCountRow>> = emptyFlow()
        override suspend fun getById(id: Long): PlaylistEntity? = playlistsMap[id]
        override suspend fun countAllPlaylists(): Int = playlistsMap.size
        override suspend fun countAllPlaylistTracks(): Int = playlistTracksMap.values.sumOf { it.size }
        override suspend fun insert(entity: PlaylistEntity): Long {
            val id = if (entity.id == 0L) nextPlaylistId++ else entity.id
            playlistsMap[id] = entity.copy(id = id)
            playlistTracksMap.getOrPut(id) { mutableListOf() }
            return id
        }
        override suspend fun updateMeta(id: Long, name: String, coverUrl: String?) {
            val cur = playlistsMap[id] ?: return
            playlistsMap[id] = cur.copy(name = name, coverUrl = coverUrl)
        }
        override suspend fun updateName(id: Long, name: String): Int {
            val cur = playlistsMap[id] ?: return 0
            playlistsMap[id] = cur.copy(name = name)
            return 1
        }
        override suspend fun updateImportMetadata(
            id: Long,
            coverUrl: String?,
            description: String,
            sourceUrl: String?
        ) {
            val cur = playlistsMap[id] ?: return
            playlistsMap[id] = cur.copy(
                coverUrl = coverUrl,
                description = description,
                sourceUrl = sourceUrl
            )
        }
        override suspend fun deletePlaylist(id: Long) {
            playlistsMap.remove(id)
            playlistTracksMap.remove(id)
        }
        override fun observeTracks(playlistId: Long): Flow<List<PlaylistTrackEntity>> = emptyFlow()
        override suspend fun getTracksOnce(playlistId: Long): List<PlaylistTrackEntity> =
            playlistTracksMap[playlistId]
                ?.sortedWith(compareBy<PlaylistTrackEntity> { it.position }.thenByDescending { it.addedAt })
                ?: emptyList()
        override suspend fun getTrackIdsOnce(playlistId: Long): List<String> =
            playlistTracksMap[playlistId]?.map { it.trackId } ?: emptyList()
        override suspend fun getMaxPosition(playlistId: Long): Int =
            playlistTracksMap[playlistId]?.maxOfOrNull { it.position } ?: -1
        override suspend fun getMinPosition(playlistId: Long): Int =
            playlistTracksMap[playlistId]?.minOfOrNull { it.position } ?: 0
        override fun observeTrackCount(playlistId: Long): Flow<Int> = emptyFlow()
        override fun observeAllTrackCounts(): Flow<List<PlaylistCountTuple>> = emptyFlow()
        override fun observePlaylistIdsContainingTrack(trackId: String): Flow<List<Long>> = emptyFlow()
        override suspend fun insertTracks(tracks: List<PlaylistTrackEntity>) {
            tracks.forEach { entity ->
                val bucket = playlistTracksMap.getOrPut(entity.playlistId) { mutableListOf() }
                bucket.removeAll { it.trackId == entity.trackId }
                bucket.add(entity)
            }
        }
        override suspend fun removeTrack(playlistId: Long, trackId: String) {
            playlistTracksMap[playlistId]?.removeAll { it.trackId == trackId }
        }
        override suspend fun clearPlaylistTracks(playlistId: Long) {
            playlistTracksMap[playlistId]?.clear()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> emptyDaoProxy(clazz: Class<T>): T =
        Proxy.newProxyInstance(clazz.classLoader, arrayOf(clazz)) { _, method, _ ->
            if (method.returnType == Flow::class.java) emptyFlow<Any>() else null
        } as T

    val db: AppDatabase = object : AppDatabase() {
        override fun favoriteDao(): FavoriteDao = fakeFavoriteDao
        override fun playlistDao(): PlaylistDao = fakePlaylistDao
        override fun historyDao(): HistoryDao = emptyDaoProxy(HistoryDao::class.java)
        override fun userApiDao(): UserApiDao = emptyDaoProxy(UserApiDao::class.java)
        override fun downloadDao(): DownloadDao = emptyDaoProxy(DownloadDao::class.java)
        override fun searchHistoryDao(): SearchHistoryDao = emptyDaoProxy(SearchHistoryDao::class.java)
        override fun listeningEventDao(): ListeningEventDao = emptyDaoProxy(ListeningEventDao::class.java)
        override fun listeningLegacySnapshotDao(): ListeningLegacySnapshotDao =
            emptyDaoProxy(ListeningLegacySnapshotDao::class.java)
        override fun clearAllTables() = Unit
        override fun createInvalidationTracker(): InvalidationTracker =
            InvalidationTracker(this, emptyMap(), emptyMap(), "favorites", "playlists", "playlist_tracks")
        override fun createOpenHelper(config: DatabaseConfiguration): SupportSQLiteOpenHelper =
            throw UnsupportedOperationException("Not used in unit test")
    }

    val repository = LibraryRepository(db)

    suspend fun seedFavorite(track: Track, addedAt: Long) {
        fakeFavoriteDao.upsert(
            FavoriteEntity(
                trackId = track.id,
                trackJson = Json.encodeToString(track),
                addedAt = addedAt
            )
        )
    }

    suspend fun seedPlaylist(name: String, coverUrl: String?, createdAt: Long, tracks: List<Track>): Long {
        val id = fakePlaylistDao.insert(
            PlaylistEntity(name = name, coverUrl = coverUrl, createdAt = createdAt)
        )
        if (tracks.isNotEmpty()) {
            val entities = tracks.mapIndexed { idx, track ->
                PlaylistTrackEntity(
                    playlistId = id,
                    trackId = track.id,
                    trackJson = Json.encodeToString(track),
                    position = idx
                )
            }
            fakePlaylistDao.insertTracks(entities)
        }
        return id
    }

    suspend fun getFavoritesOrderedDesc(): List<Track> =
        fakeFavoriteDao.getAllOnce().mapNotNull { it.toTrackOrNull() }

    suspend fun getPlaylistsOrderedDesc(): List<PlaylistEntity> =
        fakePlaylistDao.getAllPlaylistsOnce()

    suspend fun getPlaylistTracksOrdered(playlistId: Long): List<Track> =
        fakePlaylistDao.getTracksOnce(playlistId).mapNotNull { it.toTrackOrNull() }
}
