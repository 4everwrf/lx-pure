package com.lxpure.music

import com.lxpure.music.core.musicsdk.MusicAggregator
import com.lxpure.music.core.musicsdk.NetEaseProvider
import com.lxpure.music.core.musicsdk.QqMusicProvider
import com.lxpure.music.core.player.AudioHeaderInspection
import com.lxpure.music.core.player.PlaybackRecoveryPolicy
import com.lxpure.music.core.player.ProbeAudioContainer
import com.lxpure.music.core.player.StreamTrackMatchVerdict
import com.lxpure.music.core.userapi.LxQuickJsRuntime
import com.lxpure.music.core.userapi.SourceRaceCoordinator
import com.lxpure.music.core.userapi.UserApiManager
import com.lxpure.music.domain.model.AudioQuality
import com.lxpure.music.domain.model.LyricLine
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.ParsedLyrics
import com.lxpure.music.domain.model.Track
import com.lxpure.music.domain.model.UserApiRuntimeStatus
import com.lxpure.music.domain.model.UserApiSource
import com.lxpure.music.ui.player.TrackShareFormatter
import com.lxpure.music.ui.player.TrackShareTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class SearchAntiCoverAndShareRegressionTest {

    private fun jsonResponse(request: okhttp3.Request, code: Int, body: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code == 200) "OK" else "Error")
            .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
            .build()

    // =========================================================================
    // 1. NetEase CloudSearch 2-Tier Chain & Parser
    // =========================================================================

    @Test
    fun netEaseParseCloudSearchSongsHandlesValidPayloadAndRejectsErrorCodes() {
        val provider = NetEaseProvider(OkHttpClient())

        val validBody = """
            {
              "code": 200,
              "result": {
                "songs": [
                  {
                    "id": 186016,
                    "name": "彩虹",
                    "ar": [{"id": 6452, "name": "周杰伦"}],
                    "al": {"id": 18918, "name": "我很忙", "picUrl": "http://p1.music.126.net/rainbow.jpg"},
                    "dt": 263000,
                    "l": {"size": 4208000},
                    "h": {"size": 10520000},
                    "sq": {"size": 28400000},
                    "privilege": {"maxbr": 999000, "maxBrLevel": "lossless"}
                  }
                ]
              }
            }
        """.trimIndent()

        val tracks = provider.parseCloudSearchSongs(validBody)
        assertEquals(1, tracks.size)
        assertEquals("wy_186016", tracks[0].id)
        assertEquals("彩虹", tracks[0].title)
        assertEquals("周杰伦", tracks[0].artist)
        assertEquals("我很忙", tracks[0].album)
        assertEquals(263_000L, tracks[0].durationMs)
        assertEquals("https://p1.music.126.net/rainbow.jpg", tracks[0].coverUrl)
        assertTrue(tracks[0].qualities.any { it.type == "flac" })

        // Dead/blocked error codes (400 / 50000005) and malformed JSON return empty cleanly
        assertTrue(provider.parseCloudSearchSongs("""{"code": 400, "message": "bad request"}""").isEmpty())
        assertTrue(provider.parseCloudSearchSongs("""{"code": 50000005, "message": "cheating"}""").isEmpty())
        assertTrue(provider.parseCloudSearchSongs("<html>error</html>").isEmpty())
        assertTrue(provider.parseCloudSearchSongs("").isEmpty())
    }

    @Test
    fun netEaseSearchUsesEapiCloudSearchPrimaryAndFallsBackToApiCloudSearch() = runBlocking {
        val requestedUrls = CopyOnWriteArrayList<String>()
        val validJson = """
            {
              "code": 200,
              "result": {
                "songs": [
                  {
                    "id": 186016,
                    "name": "彩虹",
                    "ar": [{"name": "周杰伦"}],
                    "al": {"id": 18918, "name": "我很忙", "picUrl": "http://p1.music.126.net/rainbow.jpg"},
                    "dt": 263000
                  }
                ]
              }
            }
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                requestedUrls.add(url)
                assertEquals("https://music.163.com/", req.header("Referer"))
                assertEquals("https://music.163.com", req.header("Origin"))
                when {
                    url.contains("/eapi/cloudsearch/pc") -> jsonResponse(req, 200, """{"code": 400}""")
                    url.contains("/api/cloudsearch/pc") -> jsonResponse(req, 200, validJson)
                    else -> jsonResponse(req, 404, "unexpected $url")
                }
            })
            .build()

        val tracks = NetEaseProvider(client).search("彩虹", page = 1, limit = 20)
        assertEquals(1, tracks.size)
        assertEquals("wy_186016", tracks[0].id)
        assertEquals(
            listOf(
                "https://interface.music.163.com/eapi/cloudsearch/pc",
                "https://music.163.com/api/cloudsearch/pc"
            ),
            requestedUrls
        )
        assertTrue(requestedUrls.none { it.contains("/eapi/batch") || it.contains("/weapi/cloudsearch/get/web") })
    }

    // =========================================================================
    // 2. QQ Music 3-Tier Search (u6 -> u -> smartbox) & Parsers
    // =========================================================================

    @Test
    fun qqMusicParsersHandleValidMusicsFcgRejectSvcCode2001AndParseSmartbox() {
        val provider = QqMusicProvider(OkHttpClient())

        val validMusicsBody = """
            {
              "code": 0,
              "music.search.SearchCgiService": {
                "code": 0,
                "data": {
                  "body": {
                    "song": {
                      "list": [
                        {
                          "id": 97773,
                          "mid": "002Zkt5S2z8egx",
                          "title": "彩虹",
                          "singer": [{"mid": "0025NhlN2yWrP4", "name": "周杰伦"}],
                          "album": {"mid": "002eFUFm2XYZ7z", "name": "我很忙"},
                          "interval": 263,
                          "file": {"media_mid": "002Zkt5S2z8egx", "size_128mp3": 4208000, "size_flac": 28400000}
                        }
                      ]
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val tracks = provider.parseQqSearchBody(validMusicsBody)
        assertEquals(1, tracks.size)
        assertEquals("tx_002Zkt5S2z8egx", tracks[0].id)
        assertEquals("彩虹", tracks[0].title)
        assertEquals("周杰伦", tracks[0].artist)
        assertEquals(263_000L, tracks[0].durationMs)

        // svcCode = 2001 MUST be rejected even if root code == 0
        val err2001Body = """
            {
              "code": 0,
              "music.search.SearchCgiService": {
                "code": 2001,
                "data": {}
              }
            }
        """.trimIndent()
        assertTrue(provider.parseQqSearchBody(err2001Body).isEmpty())

        // Smartbox fallback parsing
        val smartboxBody = """
            {
              "code": 0,
              "data": {
                "song": {
                  "itemlist": [
                    {
                      "id": "97773",
                      "mid": "002Zkt5S2z8egx",
                      "name": "彩虹",
                      "singer": "周杰伦"
                    }
                  ]
                }
              }
            }
        """.trimIndent()
        val smartboxTracks = provider.parseSmartboxBody(smartboxBody)
        assertEquals(1, smartboxTracks.size)
        assertEquals("tx_002Zkt5S2z8egx", smartboxTracks[0].id)
        assertEquals("彩虹", smartboxTracks[0].title)
        assertEquals("周杰伦", smartboxTracks[0].artist)
        assertEquals("97773", smartboxTracks[0].songId)
        assertEquals(listOf("128k"), smartboxTracks[0].qualities.map { it.type })
    }

    @Test
    fun qqMusicSearchFallsBackAcrossU6UAndSmartboxWithNumericSearchIdAndRandomIdentifiers() = runBlocking {
        val observedHosts = CopyOnWriteArrayList<String>()
        val observedSearchIds = CopyOnWriteArrayList<String>()
        val observedGuids = CopyOnWriteArrayList<String>()
        val observedWids = CopyOnWriteArrayList<String>()
        val json = Json { ignoreUnknownKeys = true }

        val smartboxJson = """
            {
              "code": 0,
              "data": {
                "song": {
                  "itemlist": [
                    {"id": "1001", "mid": "001smartbox", "name": "晴天", "singer": "周杰伦"}
                  ]
                }
              }
            }
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val host = req.url.host
                observedHosts.add(host)
                assertEquals("https://y.qq.com/", req.header("Referer"))
                if (req.method == "POST") {
                    assertEquals("QQMusic 14090508(android 12)", req.header("User-Agent"))
                    val buf = Buffer()
                    req.body?.writeTo(buf)
                    val root = json.parseToJsonElement(buf.readUtf8()).jsonObject
                    val comm = root["comm"]!!.jsonObject
                    val svcParam = root["music.search.SearchCgiService"]!!.jsonObject["param"]!!.jsonObject
                    observedGuids.add(comm["guid"]!!.jsonPrimitive.content)
                    observedWids.add(comm["wid"]!!.jsonPrimitive.content)
                    observedSearchIds.add(svcParam["searchid"]!!.jsonPrimitive.content)
                    jsonResponse(req, 200, """{"code":0,"music.search.SearchCgiService":{"code":2001}}""")
                } else {
                    jsonResponse(req, 200, smartboxJson)
                }
            })
            .build()

        val provider = QqMusicProvider(client)
        val page1 = provider.search("晴天", page = 1, limit = 15)
        assertEquals(1, page1.size)
        assertEquals("tx_001smartbox", page1[0].id)
        assertEquals(listOf("u6.y.qq.com", "u.y.qq.com", "c.y.qq.com"), observedHosts)
        assertEquals(2, observedSearchIds.size)
        observedSearchIds.forEach { sid ->
            assertEquals("searchid must be 17 digits", 17, sid.length)
            assertTrue("searchid must be pure numeric: $sid", sid.all { it.isDigit() })
        }
        observedGuids.forEach { guid ->
            assertEquals("guid must be 32 uppercase hex chars", 32, guid.length)
            assertTrue("guid must be uppercase hex: $guid", guid.all { it in '0'..'9' || it in 'A'..'F' })
        }
        observedWids.forEach { wid ->
            assertEquals("wid must be 19 digits", 19, wid.length)
            assertTrue("wid must be pure numeric: $wid", wid.all { it.isDigit() })
        }

        // Page 2 must NOT hit smartbox fallback
        observedHosts.clear()
        val page2 = provider.search("晴天", page = 2, limit = 15)
        assertTrue(page2.isEmpty())
        assertEquals(listOf("u6.y.qq.com", "u.y.qq.com"), observedHosts)
    }

    // =========================================================================
    // 3. Anti-Cover Strict Matching (MusicAggregator.isTrackMatch)
    // =========================================================================

    @Test
    fun antiCoverTrackMatchingRejectsCoversMedleysConcertsUnknownArtistsAndAcceptsOriginals() {
        val rainbowStudio = Track(
            id = "wy_rainbow",
            title = "彩虹",
            artist = "周杰伦",
            source = MusicSource.WY,
            durationMs = 263_000L
        )
        val rainbowTxStudio = Track(
            id = "tx_rainbow",
            title = "彩虹",
            artist = "周杰伦",
            source = MusicSource.TX,
            durationMs = 263_000L
        )
        val rainbowMovieSubtitle = Track(
            id = "kw_rainbow",
            title = "彩虹 (电影《命运呼叫转移》片尾曲)",
            artist = "周杰伦",
            source = MusicSource.KW,
            durationMs = 263_500L
        )
        assertTrue(MusicAggregator.isTrackMatch(rainbowStudio, rainbowTxStudio))
        assertTrue(MusicAggregator.isTrackMatch(rainbowStudio, rainbowMovieSubtitle))

        val rejectedRainbowCandidates = listOf(
            Track(id = "c1", title = "彩虹(钢琴曲)(原唱：周杰伦)", artist = "纪钧瀚", source = MusicSource.KW, durationMs = 263_000L),
            Track(id = "c2", title = "彩虹 (网友改编)", artist = "周杰伦&张艺兴", source = MusicSource.KW, durationMs = 259_000L),
            Track(id = "c3", title = "+彩虹", artist = "周杰伦+", source = MusicSource.KG, durationMs = 262_000L),
            Track(id = "c4", title = "大笨钟 + 暗号 + 彩虹", artist = "周杰伦", source = MusicSource.KG, durationMs = 263_000L),
            Track(id = "c5", title = "彩虹 (2024嘉年华世界巡回演唱会长沙站)", artist = "周杰伦", source = MusicSource.TX, durationMs = 264_000L),
            Track(id = "c6", title = "彩虹", artist = "熊晓雯", source = MusicSource.KW, durationMs = 263_000L),
            Track(id = "c7", title = "彩虹", artist = "未知歌手", source = MusicSource.KW, durationMs = 263_000L),
            Track(id = "c8", title = "彩虹", artist = "翻唱周杰伦", source = MusicSource.KW, durationMs = 263_000L),
            Track(id = "c9", title = "彩虹", artist = "周杰伦+", source = MusicSource.KW, durationMs = 263_000L)
        )
        for (cand in rejectedRainbowCandidates) {
            assertFalse(
                "Must REJECT cover/pirate/live/unknown candidate: ${cand.title} - ${cand.artist}",
                MusicAggregator.isTrackMatch(rainbowStudio, cand)
            )
        }

        val xufeiStudio = Track(
            id = "wy_xufei",
            title = "明年依然好时节",
            artist = "许飞",
            source = MusicSource.WY,
            durationMs = 226_000L
        )
        assertFalse(
            MusicAggregator.isTrackMatch(
                xufeiStudio,
                Track(id = "kw_vs", title = "明年依然好时节 (许飞vs娜飞)", artist = "是沛沛呀", source = MusicSource.KW, durationMs = 249_000L)
            )
        )
        assertFalse(
            MusicAggregator.isTrackMatch(
                xufeiStudio,
                Track(id = "kw_xc", title = "明年依然好时节", artist = "夏川", source = MusicSource.KW, durationMs = 164_000L)
            )
        )
        // Even if someone renamed artist to 许飞, (许飞vs娜飞) MUST still be rejected by vs regex!
        assertFalse(
            MusicAggregator.isTrackMatch(
                xufeiStudio,
                Track(id = "kw_vs2", title = "明年依然好时节 (许飞vs娜飞)", artist = "许飞", source = MusicSource.KW, durationMs = 226_000L)
            )
        )

        // Clean Latin alias matches are still allowed
        val gemWy = Track(id = "wy_gem", title = "泡沫", artist = "G.E.M.邓紫棋", source = MusicSource.WY, durationMs = 258_000L)
        val gemTx = Track(id = "tx_gem", title = "泡沫", artist = "邓紫棋", source = MusicSource.TX, durationMs = 258_000L)
        assertTrue(MusicAggregator.isTrackMatch(gemWy, gemTx))

        val bryanA = Track(id = "wy_b", title = "夜曲", artist = "纪钧瀚 (Bryan Chi)", source = MusicSource.WY, durationMs = 200_000L)
        val bryanB = Track(id = "tx_b", title = "夜曲", artist = "纪钧瀚", source = MusicSource.TX, durationMs = 200_000L)
        assertTrue(MusicAggregator.isTrackMatch(bryanA, bryanB))

        // Reordered CJK+ASCII aliases MUST match cleanly (zero false positives)
        val gemPrefix = Track(id = "wy_gem1", title = "泡沫", artist = "G.E.M. 邓紫棋", source = MusicSource.WY, durationMs = 258_000L)
        val gemSuffix = Track(id = "tx_gem2", title = "泡沫", artist = "邓紫棋 (G.E.M.)", source = MusicSource.TX, durationMs = 258_000L)
        assertTrue(MusicAggregator.isTrackMatch(gemPrefix, gemSuffix))
        assertTrue(MusicAggregator.isTrackMatch(gemSuffix, gemPrefix))

        val jayA = Track(id = "wy_jay1", title = "彩虹", artist = "周杰伦 (Jay Chou)", source = MusicSource.WY, durationMs = 263_000L)
        val jayB = Track(id = "tx_jay2", title = "彩虹", artist = "Jay Chou (周杰伦)", source = MusicSource.TX, durationMs = 263_000L)
        assertTrue(MusicAggregator.isTrackMatch(jayA, jayB))
        assertTrue(MusicAggregator.isTrackMatch(jayB, jayA))

        // Full-width '＋' and symmetric unofficial artist rejection (even when cover arrives first as source/head)
        val fullWidthPlusTitle = Track(id = "kw_fw1", title = "＋彩虹", artist = "周杰伦", source = MusicSource.KW, durationMs = 263_000L)
        val fullWidthPlusArtist = Track(id = "kw_fw2", title = "彩虹", artist = "周杰伦＋", source = MusicSource.KW, durationMs = 263_000L)
        val coverFirstArtist = Track(id = "kw_cf1", title = "彩虹", artist = "周杰伦 / 翻唱", source = MusicSource.KW, durationMs = 263_000L)
        val coverAsciiArtist = Track(id = "kw_cf2", title = "彩虹", artist = "周杰伦 / cover", source = MusicSource.KW, durationMs = 263_000L)
        assertFalse(MusicAggregator.isTrackMatch(rainbowStudio, fullWidthPlusTitle))
        assertFalse(MusicAggregator.isTrackMatch(fullWidthPlusTitle, rainbowStudio))
        assertFalse(MusicAggregator.isTrackMatch(rainbowStudio, fullWidthPlusArtist))
        assertFalse(MusicAggregator.isTrackMatch(fullWidthPlusArtist, rainbowStudio))
        assertFalse(MusicAggregator.isTrackMatch(coverFirstArtist, rainbowStudio))
        assertFalse(MusicAggregator.isTrackMatch(rainbowStudio, coverFirstArtist))
        assertFalse(MusicAggregator.isTrackMatch(coverAsciiArtist, rainbowStudio))
        assertFalse(MusicAggregator.isTrackMatch(rainbowStudio, coverAsciiArtist))
    }

    @Test
    fun searchAggregatedNeverAttachesCoverVersionsAsAlternatesToOriginalTrack() = runBlocking {
        val wyBody = """
            {
              "code": 200,
              "result": {
                "songs": [
                  {
                    "id": 186016,
                    "name": "彩虹",
                    "ar": [{"name": "周杰伦"}],
                    "al": {"id": 1, "name": "我很忙", "picUrl": "http://p1.music.126.net/a.jpg"},
                    "dt": 263000
                  }
                ]
              }
            }
        """.trimIndent()
        val qqBody = """
            {
              "code": 0,
              "music.search.SearchCgiService": {
                "code": 0,
                "data": {
                  "body": {
                    "song": {
                      "list": [
                        {
                          "id": 97773,
                          "mid": "tx_orig",
                          "title": "彩虹",
                          "singer": [{"name": "周杰伦"}],
                          "album": {"mid": "a1", "name": "我很忙"},
                          "interval": 263
                        },
                        {
                          "id": 97774,
                          "mid": "tx_cover",
                          "title": "彩虹 (钢琴曲)",
                          "singer": [{"name": "周杰伦"}],
                          "album": {"mid": "a2", "name": "翻唱"},
                          "interval": 263
                        }
                      ]
                    }
                  }
                }
              }
            }
        """.trimIndent()
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                when {
                    url.contains("music.163.com") -> jsonResponse(req, 200, wyBody)
                    url.contains("y.qq.com/cgi-bin/musics.fcg") -> jsonResponse(req, 200, qqBody)
                    else -> jsonResponse(req, 200, "{}")
                }
            })
            .build()

        val results = MusicAggregator(client).searchAggregated("彩虹", limitPerPlatform = 5)
        val primary = results.firstOrNull { it.id == "wy_186016" }
        assertNotNull(primary)
        assertEquals(listOf("tx_tx_orig"), primary!!.alternates.map { it.id })
        assertTrue(results.any { it.id == "tx_tx_cover" && it.alternates.isEmpty() })

        // Cover arriving first as head with unofficial artist marker must NEVER merge with original
        val coverFirstWy = """
            {
              "code": 200,
              "result": {
                "songs": [
                  {
                    "id": 999001,
                    "name": "彩虹",
                    "ar": [{"name": "周杰伦"}, {"name": "翻唱"}],
                    "al": {"id": 1, "name": "翻唱合集", "picUrl": "http://p1.music.126.net/a.jpg"},
                    "dt": 263000
                  }
                ]
              }
            }
        """.trimIndent()
        val coverFirstClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                when {
                    url.contains("music.163.com") -> jsonResponse(req, 200, coverFirstWy)
                    url.contains("y.qq.com/cgi-bin/musics.fcg") -> jsonResponse(req, 200, qqBody)
                    else -> jsonResponse(req, 200, "{}")
                }
            })
            .build()
        val coverFirstResults = MusicAggregator(coverFirstClient).searchAggregated("彩虹", limitPerPlatform = 5)
        val rogueHead = coverFirstResults.firstOrNull { it.id == "wy_999001" }
        assertNotNull(rogueHead)
        assertTrue("Cover head must NEVER absorb genuine original as alternate", rogueHead!!.alternates.isEmpty())
    }

    // =========================================================================
    // 4. Stream Probe Embedded Metadata (ID3v2 / FLAC / MP4) & Racing Guard
    // =========================================================================

    private fun writeUInt32BE(out: ByteArrayOutputStream, value: Long) {
        out.write(((value ushr 24) and 0xFFL).toInt())
        out.write(((value ushr 16) and 0xFFL).toInt())
        out.write(((value ushr 8) and 0xFFL).toInt())
        out.write((value and 0xFFL).toInt())
    }

    private fun writeUInt32LE(out: ByteArrayOutputStream, value: Long) {
        out.write((value and 0xFFL).toInt())
        out.write(((value ushr 8) and 0xFFL).toInt())
        out.write(((value ushr 16) and 0xFFL).toInt())
        out.write(((value ushr 24) and 0xFFL).toInt())
    }

    private fun buildId3v2Mp3(
        version: Int,
        title: String? = null,
        artist: String? = null,
        encoding: Int = 3,
        durationSec: Int = 226
    ): ByteArray {
        val frames = ByteArrayOutputStream()
        fun encodeText(text: String): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(encoding)
            when (encoding) {
                0 -> out.write(text.toByteArray(StandardCharsets.ISO_8859_1))
                1 -> {
                    out.write(0xFF)
                    out.write(0xFE)
                    out.write(text.toByteArray(StandardCharsets.UTF_16LE))
                }
                2 -> out.write(text.toByteArray(StandardCharsets.UTF_16BE))
                3 -> out.write(text.toByteArray(StandardCharsets.UTF_8))
            }
            return out.toByteArray()
        }
        fun writeFrame(id: String, payload: ByteArray) {
            frames.write(id.toByteArray(StandardCharsets.US_ASCII))
            if (version == 4) {
                val sz = payload.size
                frames.write((sz ushr 21) and 0x7F)
                frames.write((sz ushr 14) and 0x7F)
                frames.write((sz ushr 7) and 0x7F)
                frames.write(sz and 0x7F)
            } else {
                writeUInt32BE(frames, payload.size.toLong())
            }
            frames.write(0)
            frames.write(0)
            frames.write(payload)
        }

        if (title != null) writeFrame("TIT2", encodeText(title))
        if (artist != null) writeFrame("TPE1", encodeText(artist))
        val frameBytes = frames.toByteArray()

        val id3 = ByteArrayOutputStream()
        id3.write("ID3".toByteArray(StandardCharsets.US_ASCII))
        id3.write(version)
        id3.write(0)
        id3.write(0)
        val bodySize = frameBytes.size
        id3.write((bodySize ushr 21) and 0x7F)
        id3.write((bodySize ushr 14) and 0x7F)
        id3.write((bodySize ushr 7) and 0x7F)
        id3.write(bodySize and 0x7F)
        id3.write(frameBytes)

        // Append valid MPEG-1 Layer 3 128kbps 44.1kHz Xing frame with exact frame count for durationSec
        val frameSize = 417
        val mp3Frame = ByteArray(frameSize)
        mp3Frame[0] = 0xFF.toByte()
        mp3Frame[1] = 0xFB.toByte()
        mp3Frame[2] = 0x90.toByte()
        mp3Frame[3] = 0x00
        val xingPos = 36
        mp3Frame[xingPos] = 'X'.code.toByte()
        mp3Frame[xingPos + 1] = 'i'.code.toByte()
        mp3Frame[xingPos + 2] = 'n'.code.toByte()
        mp3Frame[xingPos + 3] = 'g'.code.toByte()
        mp3Frame[xingPos + 7] = 0x01 // frames flag
        val totalFrames = ((durationSec.toLong() * 44_100L) / 1152L)
        mp3Frame[xingPos + 8] = ((totalFrames ushr 24) and 0xFFL).toByte()
        mp3Frame[xingPos + 9] = ((totalFrames ushr 16) and 0xFFL).toByte()
        mp3Frame[xingPos + 10] = ((totalFrames ushr 8) and 0xFFL).toByte()
        mp3Frame[xingPos + 11] = (totalFrames and 0xFFL).toByte()
        id3.write(mp3Frame)
        return id3.toByteArray()
    }

    private fun buildFlacWithVorbisComments(
        sampleRate: Int,
        totalSamples: Long,
        comments: List<String>
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(StandardCharsets.US_ASCII))
        // STREAMINFO block (not last = 0x00, len = 34)
        out.write(0x00)
        out.write(0x00)
        out.write(0x00)
        out.write(34)
        val info = ByteArray(34)
        info[10] = ((sampleRate ushr 12) and 0xFF).toByte()
        info[11] = ((sampleRate ushr 4) and 0xFF).toByte()
        info[12] = ((sampleRate and 0x0F) shl 4).toByte()
        info[13] = ((totalSamples ushr 32) and 0x0FL).toByte()
        info[14] = ((totalSamples ushr 24) and 0xFFL).toByte()
        info[15] = ((totalSamples ushr 16) and 0xFFL).toByte()
        info[16] = ((totalSamples ushr 8) and 0xFFL).toByte()
        info[17] = (totalSamples and 0xFFL).toByte()
        out.write(info)

        // VORBIS_COMMENT block (last = 0x80 | 4 = 0x84)
        val vc = ByteArrayOutputStream()
        val vendor = "reference libFLAC".toByteArray(StandardCharsets.UTF_8)
        writeUInt32LE(vc, vendor.size.toLong())
        vc.write(vendor)
        writeUInt32LE(vc, comments.size.toLong())
        for (c in comments) {
            val cb = c.toByteArray(StandardCharsets.UTF_8)
            writeUInt32LE(vc, cb.size.toLong())
            vc.write(cb)
        }
        val vcBytes = vc.toByteArray()
        out.write(0x84)
        out.write((vcBytes.size ushr 16) and 0xFF)
        out.write((vcBytes.size ushr 8) and 0xFF)
        out.write(vcBytes.size and 0xFF)
        out.write(vcBytes)
        return out.toByteArray()
    }

    private fun buildMp4Box(typeBytes: ByteArray, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        writeUInt32BE(out, (8 + body.size).toLong())
        out.write(typeBytes)
        out.write(body)
        return out.toByteArray()
    }

    private fun buildMp4Header(durationMs: Long, title: String?, artist: String?): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(buildMp4Box("ftyp".toByteArray(StandardCharsets.US_ASCII), "M4A \u0000\u0000\u0000\u0000M4A isom".toByteArray(StandardCharsets.US_ASCII)))

        // mvhd v0
        val mvhd = ByteArrayOutputStream()
        mvhd.write(ByteArray(12)) // version=0, flags=0, creation=0, modification=0
        writeUInt32BE(mvhd, 1_000L) // timescale = 1000
        writeUInt32BE(mvhd, durationMs)
        mvhd.write(ByteArray(80))

        val ilstBody = ByteArrayOutputStream()
        fun addTextAtom(type: ByteArray, value: String) {
            val dataBody = ByteArrayOutputStream()
            writeUInt32BE(dataBody, 1L) // UTF-8
            writeUInt32BE(dataBody, 0L) // locale
            dataBody.write(value.toByteArray(StandardCharsets.UTF_8))
            val dataBox = buildMp4Box("data".toByteArray(StandardCharsets.US_ASCII), dataBody.toByteArray())
            ilstBody.write(buildMp4Box(type, dataBox))
        }
        if (title != null) addTextAtom(byteArrayOf(0xA9.toByte(), 'n'.code.toByte(), 'a'.code.toByte(), 'm'.code.toByte()), title)
        if (artist != null) addTextAtom(byteArrayOf(0xA9.toByte(), 'A'.code.toByte(), 'R'.code.toByte(), 'T'.code.toByte()), artist)

        val metaBody = ByteArrayOutputStream()
        metaBody.write(ByteArray(4)) // FullBox version + flags
        metaBody.write(buildMp4Box("ilst".toByteArray(StandardCharsets.US_ASCII), ilstBody.toByteArray()))
        val udtaBox = buildMp4Box("udta".toByteArray(StandardCharsets.US_ASCII), buildMp4Box("meta".toByteArray(StandardCharsets.US_ASCII), metaBody.toByteArray()))

        val moovBody = ByteArrayOutputStream()
        moovBody.write(buildMp4Box("mvhd".toByteArray(StandardCharsets.US_ASCII), mvhd.toByteArray()))
        moovBody.write(udtaBox)
        out.write(buildMp4Box("moov".toByteArray(StandardCharsets.US_ASCII), moovBody.toByteArray()))
        return out.toByteArray()
    }

    @Test
    fun inspectAudioHeaderParsesId3v2FlacVorbisAndMp4MetadataAndEvaluatesTrackMatch() {
        // 1. ID3v2.3 UTF-16 BOM
        val mp3Utf16 = buildId3v2Mp3(version = 3, title = "明年依然好时节", artist = "夏川", encoding = 1, durationSec = 164)
        val inspUtf16 = PlaybackRecoveryPolicy.inspectAudioHeader(mp3Utf16)
        assertEquals(ProbeAudioContainer.MP3, inspUtf16.container)
        assertEquals("明年依然好时节", inspUtf16.embeddedTitle)
        assertEquals("夏川", inspUtf16.embeddedArtist)
        assertEquals(
            StreamTrackMatchVerdict.WRONG_ARTIST_OR_VARIANT,
            PlaybackRecoveryPolicy.evaluateStreamTrackMatch("明年依然好时节", "许飞", 226_000L, inspUtf16)
        )

        // 2. ID3v2.4 UTF-8 with ASCII artist alias "Jay Chou" for "周杰伦" -> MUST NOT false-reject!
        val mp3AsciiAlias = buildId3v2Mp3(version = 4, title = "彩虹", artist = "Jay Chou", encoding = 3, durationSec = 263)
        val inspAlias = PlaybackRecoveryPolicy.inspectAudioHeader(mp3AsciiAlias)
        assertEquals("彩虹", inspAlias.embeddedTitle)
        assertEquals("Jay Chou", inspAlias.embeddedArtist)
        assertEquals(
            StreamTrackMatchVerdict.MATCH_OR_UNKNOWN,
            PlaybackRecoveryPolicy.evaluateStreamTrackMatch("彩虹", "周杰伦", 263_000L, inspAlias)
        )

        // 3. ID3 cover title variant -> WRONG_ARTIST_OR_VARIANT
        val mp3CoverTitle = buildId3v2Mp3(version = 4, title = "彩虹 (翻唱版)", artist = "周杰伦", encoding = 3, durationSec = 260)
        val inspCover = PlaybackRecoveryPolicy.inspectAudioHeader(mp3CoverTitle)
        assertEquals(
            StreamTrackMatchVerdict.WRONG_ARTIST_OR_VARIANT,
            PlaybackRecoveryPolicy.evaluateStreamTrackMatch("彩虹", "周杰伦", 263_000L, inspCover)
        )

        // 4. Completely different CJK title in ID3 -> WRONG_ARTIST_OR_VARIANT
        val mp3WrongSong = buildId3v2Mp3(version = 4, title = "晴天", artist = "周杰伦", encoding = 3, durationSec = 269)
        val inspWrongSong = PlaybackRecoveryPolicy.inspectAudioHeader(mp3WrongSong)
        assertEquals(
            StreamTrackMatchVerdict.WRONG_ARTIST_OR_VARIANT,
            PlaybackRecoveryPolicy.evaluateStreamTrackMatch("彩虹", "周杰伦", 263_000L, inspWrongSong)
        )

        // 5. FLAC Vorbis comments
        val flacBytes = buildFlacWithVorbisComments(
            sampleRate = 44_100,
            totalSamples = 44_100L * 263L,
            comments = listOf("TITLE=彩虹", "ARTIST=熊晓雯")
        )
        val inspFlac = PlaybackRecoveryPolicy.inspectAudioHeader(flacBytes, 28_000_000L)
        assertEquals(ProbeAudioContainer.FLAC, inspFlac.container)
        assertEquals(263_000L, inspFlac.durationMs)
        assertEquals("彩虹", inspFlac.embeddedTitle)
        assertEquals("熊晓雯", inspFlac.embeddedArtist)
        assertEquals(
            StreamTrackMatchVerdict.WRONG_ARTIST_OR_VARIANT,
            PlaybackRecoveryPolicy.evaluateStreamTrackMatch("彩虹", "周杰伦", 263_000L, inspFlac)
        )

        // 6. MP4/M4A mvhd + ©nam + ©ART
        val mp4Bytes = buildMp4Header(durationMs = 226_000L, title = "明年依然好时节", artist = "许飞")
        val inspMp4 = PlaybackRecoveryPolicy.inspectAudioHeader(mp4Bytes)
        assertEquals(ProbeAudioContainer.MP4, inspMp4.container)
        assertEquals(226_000L, inspMp4.durationMs)
        assertEquals("明年依然好时节", inspMp4.embeddedTitle)
        assertEquals("许飞", inspMp4.embeddedArtist)
        assertEquals(
            StreamTrackMatchVerdict.MATCH_OR_UNKNOWN,
            PlaybackRecoveryPolicy.evaluateStreamTrackMatch("明年依然好时节", "许飞", 226_000L, inspMp4)
        )

        // 7. Severe duration mismatch without ID3 tags (263s expected vs 170s returned) -> SEVERE_DURATION_MISMATCH
        val mp3UntaggedShort = buildId3v2Mp3(version = 4, title = null, artist = null, durationSec = 170)
        val inspShort = PlaybackRecoveryPolicy.inspectAudioHeader(mp3UntaggedShort)
        assertNull(inspShort.embeddedTitle)
        assertNull(inspShort.embeddedArtist)
        assertEquals(
            StreamTrackMatchVerdict.SEVERE_DURATION_MISMATCH,
            PlaybackRecoveryPolicy.evaluateStreamTrackMatch("彩虹", "周杰伦", 263_000L, inspShort)
        )

        // 8. Medley / '+' / '＋' embedded title MUST be rejected even when artist matches; "周杰伦 - 彩虹" MUST be accepted
        assertEquals(
            StreamTrackMatchVerdict.WRONG_ARTIST_OR_VARIANT,
            PlaybackRecoveryPolicy.evaluateStreamTrackMatch(
                "彩虹",
                "周杰伦",
                263_000L,
                AudioHeaderInspection(ProbeAudioContainer.MP3, 263_000L, embeddedTitle = "+彩虹", embeddedArtist = "周杰伦")
            )
        )
        assertEquals(
            StreamTrackMatchVerdict.WRONG_ARTIST_OR_VARIANT,
            PlaybackRecoveryPolicy.evaluateStreamTrackMatch(
                "彩虹",
                "周杰伦",
                263_000L,
                AudioHeaderInspection(ProbeAudioContainer.MP3, 263_000L, embeddedTitle = "＋彩虹", embeddedArtist = "周杰伦")
            )
        )
        assertEquals(
            StreamTrackMatchVerdict.WRONG_ARTIST_OR_VARIANT,
            PlaybackRecoveryPolicy.evaluateStreamTrackMatch(
                "彩虹",
                "周杰伦",
                263_000L,
                AudioHeaderInspection(ProbeAudioContainer.MP3, 263_000L, embeddedTitle = "大笨钟 + 暗号 + 彩虹", embeddedArtist = "周杰伦")
            )
        )
        assertEquals(
            StreamTrackMatchVerdict.MATCH_OR_UNKNOWN,
            PlaybackRecoveryPolicy.evaluateStreamTrackMatch(
                "彩虹",
                "周杰伦",
                263_000L,
                AudioHeaderInspection(ProbeAudioContainer.MP3, 263_000L, embeddedTitle = "周杰伦 - 彩虹", embeddedArtist = "Jay Chou (周杰伦)")
            )
        )

        // 9. MP4 mvhd v1 extreme duration (Long.MAX_VALUE with timescale=1) must NEVER overflow signed Long
        val mp4Overflow = ByteArrayOutputStream().apply {
            write(buildMp4Box("ftyp".toByteArray(StandardCharsets.US_ASCII), "M4A \u0000\u0000\u0000\u0000M4A isom".toByteArray(StandardCharsets.US_ASCII)))
            val mvhdV1 = ByteArrayOutputStream().apply {
                write(1) // version = 1
                write(ByteArray(3)) // flags
                write(ByteArray(16)) // creation(8) + modification(8)
                writeUInt32BE(this, 1L) // timescale = 1
                // duration = Long.MAX_VALUE (0x7FFF_FFFF_FFFF_FFFF)
                write(0x7F); repeat(7) { write(0xFF) }
                write(ByteArray(80))
            }.toByteArray()
            write(buildMp4Box("moov".toByteArray(StandardCharsets.US_ASCII), buildMp4Box("mvhd".toByteArray(StandardCharsets.US_ASCII), mvhdV1)))
        }.toByteArray()
        val inspMp4Overflow = PlaybackRecoveryPolicy.inspectAudioHeader(mp4Overflow)
        assertEquals(ProbeAudioContainer.MP4, inspMp4Overflow.container)
        assertNull("Extreme mvhd v1 duration must safely yield null instead of overflowing negative", inspMp4Overflow.durationMs)

        // 10. ID3v2 header unsync flag (0x80) bails safely; malformed odd-length UTF-16LE trims trailing byte without U+FFFD
        val unsyncMp3 = buildId3v2Mp3(version = 3, title = "彩虹", artist = "夏川", encoding = 3, durationSec = 263).copyOf()
        unsyncMp3[5] = 0x80.toByte()
        val inspUnsync = PlaybackRecoveryPolicy.inspectAudioHeader(unsyncMp3)
        assertNull(inspUnsync.embeddedTitle)
        assertNull(inspUnsync.embeddedArtist)

        val oddUtf16FramePayload = ByteArrayOutputStream().apply {
            write(1) // UTF-16 with BOM
            write(0xFF); write(0xFE)
            write("彩虹".toByteArray(StandardCharsets.UTF_16LE))
            write(0x41) // stray trailing odd byte
        }.toByteArray()
        val oddUtf16Id3 = ByteArrayOutputStream().apply {
            write("ID3".toByteArray(StandardCharsets.US_ASCII))
            write(3); write(0); write(0)
            val bodySize = 10 + oddUtf16FramePayload.size
            write((bodySize ushr 21) and 0x7F); write((bodySize ushr 14) and 0x7F)
            write((bodySize ushr 7) and 0x7F); write(bodySize and 0x7F)
            write("TIT2".toByteArray(StandardCharsets.US_ASCII))
            writeUInt32BE(this, oddUtf16FramePayload.size.toLong())
            write(0); write(0)
            write(oddUtf16FramePayload)
        }.toByteArray()
        val inspOddUtf16 = PlaybackRecoveryPolicy.inspectAudioHeader(oddUtf16Id3)
        assertEquals("彩虹", inspOddUtf16.embeddedTitle)
        assertFalse(inspOddUtf16.embeddedTitle!!.contains('\uFFFD'))

        // 11. Truncated >16KB FLAC VORBIS_COMMENT block STILL extracts leading TITLE & ARTIST tags
        val hugeVorbisFlac = buildFlacWithVorbisComments(
            sampleRate = 44_100,
            totalSamples = 44_100L * 263L,
            comments = listOf("TITLE=彩虹", "ARTIST=熊晓雯", "LYRICS=" + "测".repeat(8_000))
        ).copyOf(PlaybackRecoveryPolicy.STREAM_PROBE_RANGE_BYTES)
        val inspTruncFlac = PlaybackRecoveryPolicy.inspectAudioHeader(hugeVorbisFlac, 28_000_000L)
        assertEquals(ProbeAudioContainer.FLAC, inspTruncFlac.container)
        assertEquals("彩虹", inspTruncFlac.embeddedTitle)
        assertEquals("熊晓雯", inspTruncFlac.embeddedArtist)
    }

    @Test
    fun streamProbeRacingRejectsWrongArtistAndDemotesSevereDurationMismatchBelowAccurateSources() = runBlocking {
        val wrongArtistMp3 = buildId3v2Mp3(version = 4, title = "明年依然好时节", artist = "夏川", encoding = 3, durationSec = 226)
        val severeMismatchMp3 = buildId3v2Mp3(version = 4, title = null, artist = null, durationSec = 164)
        val authenticMp3 = buildId3v2Mp3(version = 4, title = "明年依然好时节", artist = "许飞", encoding = 3, durationSec = 226)

        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val serverThread = thread(isDaemon = true) {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        val requestLine = reader.readLine().orEmpty()
                        while (true) {
                            val line = reader.readLine()
                            if (line.isNullOrEmpty()) break
                        }
                        val path = requestLine.split(" ").getOrNull(1).orEmpty()
                        val body = when (path) {
                            "/wrong_artist.mp3" -> wrongArtistMp3
                            "/severe_mismatch.mp3" -> severeMismatchMp3
                            else -> authenticMp3
                        }
                        val headers = "HTTP/1.1 206 Partial Content\r\n" +
                            "Content-Type: audio/mpeg\r\n" +
                            "Content-Range: bytes 0-${body.size - 1}/4200000\r\n" +
                            "Content-Length: ${body.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        val out = s.getOutputStream()
                        out.write(headers.toByteArray())
                        out.write(body)
                        out.flush()
                    }
                }
            }
        }

        val httpClient = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .build()

        try {
            val base = "http://127.0.0.1:${server.localPort}"
            val track = Track(
                id = "wy_xufei_live",
                title = "明年依然好时节",
                artist = "许飞",
                source = MusicSource.WY,
                songmid = "999111",
                durationMs = 226_000L
            )
            val src0 = UserApiSource(
                id = "src_0",
                name = "RogueSource0",
                description = "",
                version = "1.0.0",
                author = "test",
                homepage = "",
                script = "/* 0 */",
                sourceUrl = null,
                enabled = true,
                priority = 0,
                status = UserApiRuntimeStatus.READY,
                supportedPlatforms = mapOf("wy" to listOf("128k"))
            )
            val src1 = src0.copy(id = "src_1", name = "AuthenticSource1", priority = 1)

            // 1. Wrong CJK artist in ID3 is HARD REJECTED -> authentic backup wins!
            val wrongArtistRace = UserApiManager.createForTesting(
                httpClient = httpClient,
                aggregator = MusicAggregator(httpClient),
                sources = listOf(src0, src1),
                fetchStreamUrl = { cand, _ ->
                    if (cand.source.id == "src_0") {
                        Result.success("$base/wrong_artist.mp3")
                    } else {
                        delay(70L)
                        Result.success("$base/authentic.mp3")
                    }
                },
                verifyStreamUrl = null
            )
            val wrongArtistRes = wrongArtistRace.resolveStream(track, AudioQuality.Q128K, allowCrossPlatformFallback = false)
            assertTrue(wrongArtistRes.isSuccess)
            assertEquals("src_1", wrongArtistRes.getOrThrow().sourceId)
            assertEquals("$base/authentic.mp3", wrongArtistRes.getOrThrow().url)

            // 2. Severe duration mismatch is DEMOTED below accurate source even when mismatch responds first
            val mismatchVsAccurate = UserApiManager.createForTesting(
                httpClient = httpClient,
                aggregator = MusicAggregator(httpClient),
                sources = listOf(src0, src1),
                fetchStreamUrl = { cand, _ ->
                    if (cand.source.id == "src_0") {
                        Result.success("$base/severe_mismatch.mp3")
                    } else {
                        delay(70L)
                        Result.success("$base/authentic.mp3")
                    }
                },
                verifyStreamUrl = null
            )
            val accurateRes = mismatchVsAccurate.resolveStream(track, AudioQuality.Q128K, allowCrossPlatformFallback = false)
            assertTrue(accurateRes.isSuccess)
            assertEquals("src_1", accurateRes.getOrThrow().sourceId)

            // 3. Severe duration mismatch STILL rescues playback when ZERO accurate source exists!
            val mismatchOnly = UserApiManager.createForTesting(
                httpClient = httpClient,
                aggregator = MusicAggregator(httpClient),
                sources = listOf(src0),
                fetchStreamUrl = { _, _ -> Result.success("$base/severe_mismatch.mp3") },
                verifyStreamUrl = null
            )
            val rescuedRes = mismatchOnly.resolveStream(track, AudioQuality.Q128K, allowCrossPlatformFallback = false)
            assertTrue("Mismatched duration stream must still rescue playback if zero accurate sources exist", rescuedRes.isSuccess)
            assertEquals("$base/severe_mismatch.mp3", rescuedRes.getOrThrow().url)
            assertTrue("Mismatched fallback must be flagged isUnverifiedProbeFallback=true for immediate startup exclusion", rescuedRes.getOrThrow().isUnverifiedProbeFallback)

            // 4. Priority ordering inside SourceRaceCoordinator: TIMED_OUT fallback beats SUSPECTED_MISMATCH,
            //    and SUSPECTED_MISMATCH increments trackMissCounts & prunes Q128K trackKey
            val prunedTracks = ConcurrentHashMap.newKeySet<String>()
            val missCounts = ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()
            val coordinator = SourceRaceCoordinator(
                isMeteredNetwork = { false },
                isInCooldown = { false },
                markCooldown = { _, _ -> },
                clearCooldown = {},
                fetchStreamUrl = { cand, _ -> Result.success("https://cdn.example.com/${cand.source.id}.mp3") },
                probeStreamUrlForTrack = { url, _ ->
                    if (url.contains("src_0")) {
                        UserApiManager.StreamProbeVerdict.SUSPECTED_MISMATCH
                    } else {
                        delay(30L)
                        UserApiManager.StreamProbeVerdict.TIMED_OUT
                    }
                }
            )
            val fallbackWinner = coordinator.tryResolveTracks(
                tracks = listOf(track),
                preferredQuality = AudioQuality.Q128K,
                sources = listOf(src0, src1),
                switchedPlatform = false,
                preferredSourceId = null,
                prunedSourcePlatforms = ConcurrentHashMap.newKeySet(),
                prunedSourceTracks = prunedTracks,
                trackMissCounts = missCounts,
                includeCooling = false,
                deadlineMs = System.currentTimeMillis() + 5_000L
            )
            assertNotNull(fallbackWinner)
            assertEquals("TIMED_OUT fallback must outrank SUSPECTED_MISMATCH", "src_1", fallbackWinner!!.sourceId)
            val src0TrackKey = UserApiManager.sourceTrackKey("src_0", track.id)
            assertEquals(1, missCounts[src0TrackKey]?.get())
            assertTrue("Q128K SUSPECTED_MISMATCH must prune trackKey", src0TrackKey in prunedTracks)
        } finally {
            runCatching { server.close() }
            serverThread.join(1_000L)
        }
    }

    // =========================================================================
    // 5. TrackShareFormatter Tests
    // =========================================================================

    @Test
    fun trackShareFormatterBuildsOfficialUrlsShareTextAndLyricExcerpts() {
        val wyTrack = Track(id = "wy_186016", title = "彩虹", artist = "周杰伦", source = MusicSource.WY, songmid = "186016")
        val txTrack = Track(id = "tx_002Zkt5S2z8egx", title = "彩虹", artist = "周杰伦", source = MusicSource.TX, songmid = "002Zkt5S2z8egx")
        val kwTrack = Track(id = "kw_94237", title = "彩虹", artist = "周杰伦", source = MusicSource.KW, songmid = "94237")
        val sodaTrack = Track(id = "soda_7123456", title = "彩虹", artist = "周杰伦", source = MusicSource.SODA, songmid = "7123456")
        val kgTrack = Track(id = "kg_abc", title = "彩虹", artist = "周杰伦", source = MusicSource.KG, songmid = "abc")
        val mgTrack = Track(id = "mg_xyz", title = "彩虹", artist = "周杰伦", source = MusicSource.MG, songmid = "xyz")
        val localTrack = Track(id = "local_1", title = "本地录音", artist = "原创", source = MusicSource.LOCAL, songmid = "1", localUri = "content://media/1")
        val blankMidWy = wyTrack.copy(songmid = "   ")

        assertEquals("https://music.163.com/#/song?id=186016", TrackShareFormatter.buildOfficialTrackUrl(wyTrack))
        assertEquals("https://y.qq.com/n/ryqq/songDetail/002Zkt5S2z8egx", TrackShareFormatter.buildOfficialTrackUrl(txTrack))
        assertEquals("https://www.kuwo.cn/play_detail/94237", TrackShareFormatter.buildOfficialTrackUrl(kwTrack))
        assertEquals("https://music.douyin.com/qishui/share/track?track_id=7123456", TrackShareFormatter.buildOfficialTrackUrl(sodaTrack))
        assertNull(TrackShareFormatter.buildOfficialTrackUrl(kgTrack))
        assertNull(TrackShareFormatter.buildOfficialTrackUrl(mgTrack))
        assertNull(TrackShareFormatter.buildOfficialTrackUrl(localTrack))
        assertNull(TrackShareFormatter.buildOfficialTrackUrl(blankMidWy))

        val shareWithLyric = TrackShareFormatter.buildShareText(wyTrack, "哪里有彩虹告诉我\n能不能把我的愿望还给我")
        assertTrue(shareWithLyric.contains("《彩虹》- 周杰伦"))
        assertTrue(shareWithLyric.contains("「哪里有彩虹告诉我 / 能不能把我的愿望还给我」"))
        assertTrue(shareWithLyric.contains("https://music.163.com/#/song?id=186016"))
        assertTrue(shareWithLyric.contains("轻雪音乐 (LX Pure) 下载：https://github.com/4everwrf/lx-pure/releases"))

        val localShare = TrackShareFormatter.buildShareText(localTrack, null)
        assertTrue(localShare.contains("《本地录音》- 原创"))
        assertFalse(localShare.contains("「"))
        assertFalse(localShare.contains("music.163.com"))
        assertTrue(localShare.contains("https://github.com/4everwrf/lx-pure/releases"))

        // Lyric excerpt extraction
        val lyrics = ParsedLyrics(
            lines = listOf(
                LyricLine(0L, "哪里有彩虹告诉我"),
                LyricLine(4_000L, "能不能把我的愿望还给我"),
                LyricLine(8_000L, "为什么天这么安静"),
                LyricLine(12_000L, "所有的云都跑到我这里"),
                LyricLine(16_000L, "有没有口罩一个给我")
            )
        )
        assertEquals(
            listOf("哪里有彩虹告诉我", "能不能把我的愿望还给我", "为什么天这么安静"),
            TrackShareFormatter.extractLyricExcerpt(lyrics, activeIndex = -1)
        )
        assertEquals(
            listOf("能不能把我的愿望还给我", "为什么天这么安静", "所有的云都跑到我这里"),
            TrackShareFormatter.extractLyricExcerpt(lyrics, activeIndex = 2)
        )
        assertEquals(
            listOf("为什么天这么安静", "所有的云都跑到我这里", "有没有口罩一个给我"),
            TrackShareFormatter.extractLyricExcerpt(lyrics, activeIndex = 4)
        )

        val instrumentalLyrics = ParsedLyrics(
            lines = listOf(LyricLine(0L, "纯音乐，请欣赏"))
        )
        assertTrue(TrackShareFormatter.extractLyricExcerpt(instrumentalLyrics, activeIndex = 0).isEmpty())
        assertTrue(TrackShareFormatter.extractLyricExcerpt(ParsedLyrics(), activeIndex = -1).isEmpty())
    }

    @Test
    fun trackShareFormatterSupportsManualLyricSelectionToggleCapAndChronologicalOrdering() {
        val mixedLyrics = ParsedLyrics(
            lines = listOf(
                LyricLine(0L, "   "),
                LyricLine(1_000L, "纯音乐，请欣赏"),
                LyricLine(4_000L, "哪里有彩虹告诉我"),
                LyricLine(8_000L, "能不能把我的愿望还给我"),
                LyricLine(12_000L, "为什么天这么安静"),
                LyricLine(16_000L, "所有的云都跑到我这里"),
                LyricLine(20_000L, "有没有口罩一个给我"),
                LyricLine(24_000L, "释怀说了太多就成真不了")
            )
        )

        // 1. extractSelectableLyricLines excludes blanks and instrumental placeholders while preserving original indices
        val selectable = TrackShareFormatter.extractSelectableLyricLines(mixedLyrics)
        assertEquals(
            listOf(
                2 to "哪里有彩虹告诉我",
                3 to "能不能把我的愿望还给我",
                4 to "为什么天这么安静",
                5 to "所有的云都跑到我这里",
                6 to "有没有口罩一个给我",
                7 to "释怀说了太多就成真不了"
            ),
            selectable
        )

        // 2. defaultSelectedLyricIndices centers on activeIndex (consistent with extractLyricExcerpt)
        assertEquals(setOf(2, 3, 4), TrackShareFormatter.defaultSelectedLyricIndices(mixedLyrics, activeIndex = -1))
        assertEquals(setOf(3, 4, 5), TrackShareFormatter.defaultSelectedLyricIndices(mixedLyrics, activeIndex = 4))
        assertEquals(setOf(5, 6, 7), TrackShareFormatter.defaultSelectedLyricIndices(mixedLyrics, activeIndex = 7))
        assertEquals(
            TrackShareFormatter.extractLyricExcerpt(mixedLyrics, activeIndex = 4),
            TrackShareFormatter.resolveSelectedLyricLines(
                selectable,
                TrackShareFormatter.defaultSelectedLyricIndices(mixedLyrics, activeIndex = 4)
            )
        )

        // 3. toggleLyricSelection: UNLIMITED by default (maxLines = null), allowing 5+ lines freely and toggling off down to 0
        var selected = setOf(3, 4, 5)
        selected = TrackShareFormatter.toggleLyricSelection(selected, 7)
        assertEquals(setOf(3, 4, 5, 7), selected)

        // Adding 5th and 6th lines without cap succeeds cleanly
        selected = TrackShareFormatter.toggleLyricSelection(selected, 2)
        assertEquals(setOf(2, 3, 4, 5, 7), selected)
        selected = TrackShareFormatter.toggleLyricSelection(selected, 6)
        assertEquals(setOf(2, 3, 4, 5, 6, 7), selected)

        // Toggling off an existing line removes it
        selected = TrackShareFormatter.toggleLyricSelection(selected, 4)
        assertEquals(setOf(2, 3, 5, 6, 7), selected)

        // Explicit maxLines cap still works if a caller requests one
        val explicitlyCapped = TrackShareFormatter.toggleLyricSelection(setOf(2, 3, 5, 7), 6, maxLines = 4)
        assertEquals(setOf(2, 3, 5, 7), explicitlyCapped)

        // Deselecting all lines cleanly yields empty set (0 lines allowed)
        var cleared = selected
        for (idx in listOf(2, 3, 5, 6, 7)) {
            cleared = TrackShareFormatter.toggleLyricSelection(cleared, idx)
        }
        assertTrue(cleared.isEmpty())
        assertTrue(TrackShareFormatter.resolveSelectedLyricLines(selectable, cleared).isEmpty())

        // 4. resolveSelectedLyricLines always outputs texts in ascending lyric order regardless of pick order (including 6+ lines)
        val outOfOrderPicks = linkedSetOf(7, 2, 6, 3, 5, 4)
        assertEquals(
            listOf(
                "哪里有彩虹告诉我",
                "能不能把我的愿望还给我",
                "为什么天这么安静",
                "所有的云都跑到我这里",
                "有没有口罩一个给我",
                "释怀说了太多就成真不了"
            ),
            TrackShareFormatter.resolveSelectedLyricLines(selectable, outOfOrderPicks)
        )

        // 5. buildLyricsCopyText returns PURE trimmed lyrics only (NO title, NO artist, NO URL, NO LX Pure promo)
        val pureCopy = TrackShareFormatter.buildLyricsCopyText(
            listOf("  哪里有彩虹告诉我  ", "", "   ", "能不能把我的愿望还给我", "为什么天这么安静")
        )
        assertEquals("哪里有彩虹告诉我\n能不能把我的愿望还给我\n为什么天这么安静", pureCopy)
        assertFalse(pureCopy.contains("《"))
        assertFalse(pureCopy.contains("http"))
        assertFalse(pureCopy.contains("github.com"))
        assertFalse(pureCopy.contains("LX Pure"))
        assertFalse(pureCopy.contains("轻雪音乐"))
        assertEquals("", TrackShareFormatter.buildLyricsCopyText(emptyList()))
        assertEquals("", TrackShareFormatter.buildLyricsCopyText(listOf("  ", "\t")))
    }

    @Test
    fun trackShareUnifiedPosterHelpersProgressFormattingAndAdaptiveHeightAreConsistent() {
        // 1. V2 Gallery Edition themes (DARK_AMBIENT / IVORY_PAPER)
        assertEquals(
            listOf(TrackShareTheme.DARK_AMBIENT, TrackShareTheme.IVORY_PAPER),
            TrackShareTheme.entries
        )
        assertEquals("暗夜氛围", TrackShareTheme.DARK_AMBIENT.label)
        assertTrue(TrackShareTheme.DARK_AMBIENT.isDark)
        assertEquals("象牙暖纸", TrackShareTheme.IVORY_PAPER.label)
        assertFalse(TrackShareTheme.IVORY_PAPER.isDark)

        // 2. Unified V2 Gallery card dimensions & dynamic height (compact 1420, min with-lyrics 1760, max 8192)
        assertEquals(1080, TrackShareFormatter.CARD_WIDTH)
        assertEquals(1760, TrackShareFormatter.CARD_HEIGHT_WITH_LYRICS)
        assertEquals(1420, TrackShareFormatter.CARD_HEIGHT_COMPACT)
        assertEquals(8192, TrackShareFormatter.MAX_DYNAMIC_CARD_HEIGHT)
        assertEquals("扫码下载", TrackShareFormatter.QR_CAPTION)

        assertEquals(1420, TrackShareFormatter.resolveUnifiedCardHeight(emptyList()))
        assertEquals(1420, TrackShareFormatter.resolveUnifiedCardHeight(listOf("   ", "")))
        assertEquals(1760, TrackShareFormatter.resolveUnifiedCardHeight(listOf("哪里有彩虹告诉我")))
        assertEquals(
            1760,
            TrackShareFormatter.resolveUnifiedCardHeight(
                listOf("哪里有彩虹告诉我", "能不能把我的愿望还给我", "为什么天这么安静", "所有的云都跑到我这里")
            )
        )
        val tallTenLines = (1..10).map { "第${it}句：哪里有彩虹告诉我能不能把我的愿望还给我" }
        val tallTwentyFiveLines = (1..25).map { "第${it}句：哪里有彩虹告诉我能不能把我的愿望还给我" }
        val tallTenHeight = TrackShareFormatter.resolveUnifiedCardHeight(tallTenLines)
        val tallTwentyFiveHeight = TrackShareFormatter.resolveUnifiedCardHeight(tallTwentyFiveLines)
        assertTrue("10-line lyric block must scale card height beyond 1760 (was $tallTenHeight)", tallTenHeight > 1760)
        assertTrue(
            "25-line lyric block must scale taller than 10-line block ($tallTwentyFiveHeight vs $tallTenHeight)",
            tallTwentyFiveHeight > tallTenHeight
        )
        assertTrue("Tall card height must not exceed MAX_DYNAMIC_CARD_HEIGHT", tallTwentyFiveHeight <= 8192)
        val extremeHeight = TrackShareFormatter.resolveUnifiedCardHeight((1..200).map { "第${it}句：长歌词测试行内容" })
        assertEquals(8192, extremeHeight)

        // Direct dynamic height formula verification (compact, standard min, tall dynamic, max cap)
        assertEquals(1420, TrackShareFormatter.resolveDynamicCardHeight(hasLyrics = false, lyricTopY = 1100f, lyricBlockHeight = 500f))
        assertEquals(1760, TrackShareFormatter.resolveDynamicCardHeight(hasLyrics = true, lyricTopY = 1100f, lyricBlockHeight = 200f))
        assertEquals(2794, TrackShareFormatter.resolveDynamicCardHeight(hasLyrics = true, lyricTopY = 1100f, lyricBlockHeight = 1400f))
        assertEquals(8192, TrackShareFormatter.resolveDynamicCardHeight(hasLyrics = true, lyricTopY = 1100f, lyricBlockHeight = 9000f))

        // 3. Progress timestamp & header stamp formatting (ASCII MM:SS, safe negative/zero handling)
        assertEquals("00:00", TrackShareFormatter.formatProgressTimestamp(-5_000L))
        assertEquals("00:00", TrackShareFormatter.formatProgressTimestamp(0L))
        assertEquals("00:00", TrackShareFormatter.formatProgressTimestamp(999L))
        assertEquals("00:05", TrackShareFormatter.formatProgressTimestamp(5_000L))
        assertEquals("01:42", TrackShareFormatter.formatProgressTimestamp(102_000L))
        assertEquals("04:23", TrackShareFormatter.formatProgressTimestamp(263_000L))
        assertEquals("61:01", TrackShareFormatter.formatProgressTimestamp(3_661_000L))

        assertEquals("", TrackShareFormatter.formatHeaderTimestamp(102_000L, 0L, isCompact = false))
        assertEquals("01:42 / 04:23", TrackShareFormatter.formatHeaderTimestamp(102_000L, 263_000L, isCompact = false))
        assertEquals("04:23", TrackShareFormatter.formatHeaderTimestamp(0L, 263_000L, isCompact = false))
        assertEquals("04:23", TrackShareFormatter.formatHeaderTimestamp(102_000L, 263_000L, isCompact = true))
        assertEquals("04:23 / 04:23", TrackShareFormatter.formatHeaderTimestamp(300_000L, 263_000L, isCompact = false))

        // 4. Progress fraction computation (strictly clamped 0f..1f, zero-duration safe)
        assertEquals(0f, TrackShareFormatter.computeProgressFraction(50_000L, 0L), 0.0001f)
        assertEquals(0f, TrackShareFormatter.computeProgressFraction(50_000L, -100L), 0.0001f)
        assertEquals(0f, TrackShareFormatter.computeProgressFraction(-500L, 263_000L), 0.0001f)
        assertEquals(0f, TrackShareFormatter.computeProgressFraction(0L, 263_000L), 0.0001f)
        assertEquals(0.5f, TrackShareFormatter.computeProgressFraction(131_500L, 263_000L), 0.0001f)
        assertEquals(102_000f / 263_000f, TrackShareFormatter.computeProgressFraction(102_000L, 263_000L), 0.0001f)
        assertEquals(1f, TrackShareFormatter.computeProgressFraction(263_000L, 263_000L), 0.0001f)
        assertEquals(1f, TrackShareFormatter.computeProgressFraction(300_000L, 263_000L), 0.0001f)

        // 5. Unified share image filename sanitization
        assertEquals(
            "LXPure_Share_彩虹_1700000000000.png",
            TrackShareFormatter.buildShareImageFileName("彩虹", 1700000000000L)
        )
        assertEquals(
            "LXPure_Share_Track_42.png",
            TrackShareFormatter.buildShareImageFileName("  / ??  ", 42L)
        )

        // 6. Effective lyric lines respect showLyrics toggle (true vs false) with UNLIMITED selection (no 4-line cap!)
        val selectable = listOf(
            0 to "哪里有彩虹告诉我",
            1 to "能不能把我的愿望还给我",
            2 to "为什么天这么安静",
            3 to "所有的云都跑到我这里",
            4 to "有没有口罩一个给我",
            5 to "释怀说了太多就成真不了",
            6 to "也许时间是一种解药"
        )
        val picked = linkedSetOf(3, 0, 2)
        val effectiveOn = TrackShareFormatter.resolveEffectiveLyricLines(selectable, picked, showLyrics = true)
        assertEquals(
            listOf("哪里有彩虹告诉我", "为什么天这么安静", "所有的云都跑到我这里"),
            effectiveOn
        )
        assertEquals(1760, TrackShareFormatter.resolveUnifiedCardHeight(effectiveOn))

        val effectiveOff = TrackShareFormatter.resolveEffectiveLyricLines(selectable, picked, showLyrics = false)
        assertTrue("Toggling showLyrics OFF must hide lyric lines cleanly", effectiveOff.isEmpty())
        assertEquals(1420, TrackShareFormatter.resolveUnifiedCardHeight(effectiveOff))
        assertEquals("", TrackShareFormatter.buildLyricsCopyText(effectiveOff))

        val wyTrack = Track(id = "wy_186016", title = "彩虹", artist = "周杰伦", source = MusicSource.WY, songmid = "186016")
        val textWhenLyricsOff = TrackShareFormatter.buildShareText(
            wyTrack,
            effectiveOff.joinToString("\n").ifBlank { null }
        )
        assertFalse("Share text must omit lyric quote when showLyrics is OFF", textWhenLyricsOff.contains("「"))
        val textWhenLyricsOn = TrackShareFormatter.buildShareText(
            wyTrack,
            effectiveOn.joinToString("\n").ifBlank { null }
        )
        assertTrue("Share text must include selected lyrics when showLyrics is ON", textWhenLyricsOn.contains("「哪里有彩虹告诉我"))

        // Deselecting all lines while showLyrics is ON also yields compact 1420 card with zero placeholder quote
        val effectiveEmptySelection = TrackShareFormatter.resolveEffectiveLyricLines(selectable, emptySet(), showLyrics = true)
        assertTrue(effectiveEmptySelection.isEmpty())
        assertEquals(1420, TrackShareFormatter.resolveUnifiedCardHeight(effectiveEmptySelection))
        assertEquals("", TrackShareFormatter.buildLyricsCopyText(effectiveEmptySelection))

        // Unlimited selection: 6+ lines preserved in chronological order without truncation
        val effectiveUnlimited = TrackShareFormatter.resolveEffectiveLyricLines(
            selectable,
            linkedSetOf(6, 0, 4, 2, 5, 1, 3),
            showLyrics = true
        )
        assertEquals(7, effectiveUnlimited.size)
        assertEquals(selectable.map { it.second }, effectiveUnlimited)
        assertEquals(
            selectable.map { it.second },
            TrackShareFormatter.resolveEffectiveLyricLines(showLyrics = true, selectedLines = selectable.map { " ${it.second} " })
        )
        assertTrue(
            TrackShareFormatter.resolveEffectiveLyricLines(showLyrics = false, selectedLines = selectable.map { it.second }).isEmpty()
        )
        assertEquals(
            selectable.joinToString("\n") { it.second },
            TrackShareFormatter.buildLyricsCopyText(effectiveUnlimited)
        )

        // 7. Adaptive font sizing for 1-2 / 3 / 4-6 / 7+ lines
        assertEquals(42f, TrackShareFormatter.computeUnifiedLyricFontSize(listOf("哪里有彩虹告诉我")), 0.01f)
        assertEquals(
            42f,
            TrackShareFormatter.computeUnifiedLyricFontSize(listOf("哪里有彩虹告诉我", "能不能把我的愿望还给我")),
            0.01f
        )
        assertEquals(
            38f,
            TrackShareFormatter.computeUnifiedLyricFontSize(
                listOf("哪里有彩虹告诉我", "能不能把我的愿望还给我", "为什么天这么安静")
            ),
            0.01f
        )
        assertEquals(
            35f,
            TrackShareFormatter.computeUnifiedLyricFontSize(
                listOf("哪里有彩虹告诉我", "能不能把我的愿望还给我", "为什么天这么安静", "所有的云都跑到我这里")
            ),
            0.01f
        )
        assertEquals(
            35f,
            TrackShareFormatter.computeUnifiedLyricFontSize((1..6).map { "歌词第${it}句" }),
            0.01f
        )
        assertEquals(
            32f,
            TrackShareFormatter.computeUnifiedLyricFontSize((1..7).map { "歌词第${it}句" }),
            0.01f
        )
        assertEquals(
            32f,
            TrackShareFormatter.computeUnifiedLyricFontSize((1..15).map { "歌词第${it}句" }),
            0.01f
        )
    }

    // =========================================================================
    // 6. Round-2 Regression Guards: Script HTTP Metadata, Duration Threshold,
    //    Kuwo OST Subtitle, Deterministic Miss, & Cross-Platform Budget Reserve
    // =========================================================================

    @Test
    fun scriptHttpMetadataGuardRejectsRogueYaohudCoversAndAllowsAuthenticOrIdOnlyApis() {
        val parser = Json { ignoreUnknownKeys = true; isLenient = true }

        // 1. Rogue yaohud swapped-key cover: name="彩虹", songname="熊晓雯" vs expected ("彩虹", "周杰伦") -> REJECTED
        val yaohudRainbowCover = parser.parseToJsonElement(
            """{"code":200,"data":{"name":"彩虹","songname":"熊晓雯","url":"https://m701.music.126.net/abc/123.mp3?auth=1"}}"""
        )
        val yaohudCoverHints = LxQuickJsRuntime.extractUrlMetadataHints(yaohudRainbowCover)
        assertEquals(1, yaohudCoverHints.size)
        assertEquals("彩虹" to "熊晓雯", yaohudCoverHints[0].swappedPair)
        assertNull(yaohudCoverHints[0].title)
        assertNull(yaohudCoverHints[0].artist)
        assertFalse(
            "Rogue yaohud cover (熊晓雯) must be rejected for 周杰伦",
            LxQuickJsRuntime.isScriptHttpMetadataCompatible("彩虹", "周杰伦", yaohudCoverHints[0])
        )

        // 2. Rogue yaohud swapped-key cover: name="明年依然好时节", songname="夏川" vs expected ("明年依然好时节", "许飞") -> REJECTED
        val yaohudXufeiCover = parser.parseToJsonElement(
            """{"code":200,"data":{"name":"明年依然好时节","songname":"夏川","url":"https://cdn.example.com/a.mp3"}}"""
        )
        val xufeiCoverHints = LxQuickJsRuntime.extractUrlMetadataHints(yaohudXufeiCover)
        assertEquals(1, xufeiCoverHints.size)
        assertEquals("明年依然好时节" to "夏川", xufeiCoverHints[0].swappedPair)
        assertFalse(
            "Rogue yaohud cover (夏川) must be rejected for 许飞",
            LxQuickJsRuntime.isScriptHttpMetadataCompatible("明年依然好时节", "许飞", xufeiCoverHints[0])
        )

        // 3. Authentic yaohud response (both orientations) -> COMPATIBLE
        val yaohudAuthentic = parser.parseToJsonElement(
            """{"code":200,"data":{"name":"彩虹","songname":"周杰伦","url":"https://m701.music.126.net/ok/123.mp3"}}"""
        )
        val authHints = LxQuickJsRuntime.extractUrlMetadataHints(yaohudAuthentic)
        assertEquals(1, authHints.size)
        assertTrue(
            LxQuickJsRuntime.isScriptHttpMetadataCompatible("彩虹", "周杰伦", authHints[0])
        )

        val yaohudReversedAuthentic = parser.parseToJsonElement(
            """{"code":200,"data":{"name":"周杰伦","songname":"彩虹","url":"https://m701.music.126.net/ok/456.mp3"}}"""
        )
        val revHints = LxQuickJsRuntime.extractUrlMetadataHints(yaohudReversedAuthentic)
        assertEquals(1, revHints.size)
        assertTrue(
            LxQuickJsRuntime.isScriptHttpMetadataCompatible("彩虹", "周杰伦", revHints[0])
        )

        // Duplicate name == songname treated as title only
        val dupTitleJson = parser.parseToJsonElement(
            """{"code":200,"data":{"name":"彩虹","songname":"彩虹","url":"https://cdn.example.com/dup.mp3"}}"""
        )
        val dupHints = LxQuickJsRuntime.extractUrlMetadataHints(dupTitleJson)
        assertEquals(1, dupHints.size)
        assertNull(dupHints[0].swappedPair)
        assertEquals("彩虹", dupHints[0].title)
        assertNull(dupHints[0].artist)
        assertTrue(LxQuickJsRuntime.isScriptHttpMetadataCompatible("彩虹", "周杰伦", dupHints[0]))
        assertFalse(LxQuickJsRuntime.isScriptHttpMetadataCompatible("晴天", "周杰伦", dupHints[0]))

        // 4. Standard APIs: explicit singer, nested ar array, sibling parent metadata + child data.url, ASCII alias
        val standardWrong = parser.parseToJsonElement(
            """{"data":{"title":"彩虹","singer":"熊晓雯","url":"https://cdn.example.com/std_wrong.mp3"}}"""
        )
        val stdWrongHints = LxQuickJsRuntime.extractUrlMetadataHints(standardWrong)
        assertEquals(1, stdWrongHints.size)
        assertFalse(LxQuickJsRuntime.isScriptHttpMetadataCompatible("彩虹", "周杰伦", stdWrongHints[0]))

        val nestedArWrong = parser.parseToJsonElement(
            """{"data":{"name":"彩虹","ar":[{"name":"梁静茹"}],"play_url":"https://cdn.example.com/ar_wrong.mp3"}}"""
        )
        val nestedArHints = LxQuickJsRuntime.extractUrlMetadataHints(nestedArWrong)
        assertEquals(1, nestedArHints.size)
        assertEquals("梁静茹", nestedArHints[0].artist)
        assertFalse(LxQuickJsRuntime.isScriptHttpMetadataCompatible("彩虹", "周杰伦", nestedArHints[0]))

        val siblingParentWrong = parser.parseToJsonElement(
            """{"code":200,"title":"彩虹","singer":"熊晓雯","data":{"url":"https://cdn.example.com/sib.mp3"}}"""
        )
        val siblingHints = LxQuickJsRuntime.extractUrlMetadataHints(siblingParentWrong)
        assertEquals(1, siblingHints.size)
        assertEquals("彩虹", siblingHints[0].title)
        assertEquals("熊晓雯", siblingHints[0].artist)
        assertFalse(LxQuickJsRuntime.isScriptHttpMetadataCompatible("彩虹", "周杰伦", siblingHints[0]))

        val standardAuthenticCjk = parser.parseToJsonElement(
            """{"data":{"title":"彩虹","singer":"周杰伦","url":"https://cdn.example.com/jay_cjk.mp3"}}"""
        )
        assertTrue(
            LxQuickJsRuntime.isScriptHttpMetadataCompatible(
                "彩虹",
                "周杰伦",
                LxQuickJsRuntime.extractUrlMetadataHints(standardAuthenticCjk)[0]
            )
        )

        val standardAuthenticAscii = parser.parseToJsonElement(
            """{"data":{"title":"彩虹","artist":"Jay Chou","url":"https://cdn.example.com/jay_en.mp3"}}"""
        )
        assertTrue(
            LxQuickJsRuntime.isScriptHttpMetadataCompatible(
                "彩虹",
                "周杰伦",
                LxQuickJsRuntime.extractUrlMetadataHints(standardAuthenticAscii)[0]
            )
        )

        // 5. Official ID-only API (NetEase song/url/v1 / QQ vkey) -> empty hints (zero false rejections)
        val officialIdOnly = parser.parseToJsonElement(
            """{"code":200,"data":[{"id":185809,"url":"https://m701.music.126.net/official/185809.mp3","br":320000,"size":10520000}]}"""
        )
        assertTrue(
            "Official ID-only API response must produce empty metadata hints",
            LxQuickJsRuntime.extractUrlMetadataHints(officialIdOnly).isEmpty()
        )

        // 5b. Generic wrapper/quality/route "name" without explicit singer or "songname" -> ZERO hints (zero false rejections)
        val wrapperWithNestedDataObj = parser.parseToJsonElement(
            """{"code":200,"name":"酷我聚合接口","data":{"url":"https://cdn.example.com/song.mp3"}}"""
        )
        assertTrue(
            "Wrapper with bare name + data object must NOT emit false title hint",
            LxQuickJsRuntime.extractUrlMetadataHints(wrapperWithNestedDataObj).isEmpty()
        )
        val wrapperWithFlatDataUrl = parser.parseToJsonElement(
            """{"code":200,"name":"解析成功","data":"https://cdn.example.com/song.mp3"}"""
        )
        assertTrue(
            "Wrapper with bare name + flat string data URL must NOT emit false title hint",
            LxQuickJsRuntime.extractUrlMetadataHints(wrapperWithFlatDataUrl).isEmpty()
        )
        val wrapperWithDataArray = parser.parseToJsonElement(
            """{"code":200,"title":"聚合接口","data":[{"id":185809,"url":"https://cdn.example.com/song.mp3"}]}"""
        )
        assertTrue(
            "Parent metadata must NOT inherit into data arrays",
            LxQuickJsRuntime.extractUrlMetadataHints(wrapperWithDataArray).isEmpty()
        )
        val qualityTierArray = parser.parseToJsonElement(
            """{"data":[{"name":"无损音质","br":999000,"url":"https://cdn.example.com/flac.flac"},{"name":"备用线路","url":"https://cdn.example.com/alt.mp3"}]}"""
        )
        assertTrue(
            "Quality-tier / route items with bare name must NOT emit false title hints",
            LxQuickJsRuntime.extractUrlMetadataHints(qualityTierArray).isEmpty()
        )

        // Sibling partial merge: parent has singer, child data object has title + url
        val partialSibling = parser.parseToJsonElement(
            """{"code":200,"singer":"熊晓雯","data":{"title":"彩虹","url":"https://cdn.example.com/partial.mp3"}}"""
        )
        val partialHints = LxQuickJsRuntime.extractUrlMetadataHints(partialSibling)
        assertEquals(1, partialHints.size)
        assertEquals("彩虹", partialHints[0].title)
        assertEquals("熊晓雯", partialHints[0].artist)
        assertFalse(LxQuickJsRuntime.isScriptHttpMetadataCompatible("彩虹", "周杰伦", partialHints[0]))

        // Explicit singer present prefers songname over generic name
        val explicitSingerPrefersSongname = parser.parseToJsonElement(
            """{"data":{"name":"解析接口","songname":"彩虹","singer":"周杰伦","url":"https://cdn.example.com/pref.mp3"}}"""
        )
        val prefHints = LxQuickJsRuntime.extractUrlMetadataHints(explicitSingerPrefersSongname)
        assertEquals(1, prefHints.size)
        assertEquals("彩虹", prefHints[0].title)
        assertEquals("周杰伦", prefHints[0].artist)
        assertTrue(LxQuickJsRuntime.isScriptHttpMetadataCompatible("彩虹", "周杰伦", prefHints[0]))

        // 6. URL matching: http/https scheme upgrade, static CDN audio query stripping, and query-dispatched proxy safety
        assertTrue(
            LxQuickJsRuntime.urlsReferToSameResource(
                "https://m701.music.126.net/abc/123.mp3?auth=1",
                "http://M701.MUSIC.126.NET/abc/123.mp3?token=999"
            )
        )
        assertTrue(
            "HTTP <-> HTTPS upgrade with identical query on root path must match",
            LxQuickJsRuntime.urlsReferToSameResource(
                "http://api.example.com/?id=42",
                "https://api.example.com/?id=42"
            )
        )
        assertTrue(
            "HTTP <-> HTTPS upgrade with identical query on proxy endpoint must match",
            LxQuickJsRuntime.urlsReferToSameResource(
                "http://api.example.com/play.php?id=101",
                "https://api.example.com/play.php?id=101"
            )
        )
        assertFalse(
            "Different query params on proxy endpoint must NEVER collide",
            LxQuickJsRuntime.urlsReferToSameResource(
                "https://api.example.com/play.php?id=101",
                "https://api.example.com/play.php?id=202"
            )
        )
        assertFalse(
            "Different resource-identity query param (?id=) even on .mp3 path must NEVER collide",
            LxQuickJsRuntime.urlsReferToSameResource(
                "https://api.example.com/stream.mp3?id=101",
                "https://api.example.com/stream.mp3?id=202"
            )
        )
        assertFalse(
            "Conflicting explicit ports must not match",
            LxQuickJsRuntime.urlsReferToSameResource(
                "https://cdn.example.com:8080/abc/123.mp3?auth=1",
                "https://cdn.example.com:9090/abc/123.mp3?auth=2"
            )
        )
        assertFalse(
            LxQuickJsRuntime.urlsReferToSameResource(
                "https://api.example.com/?id=42",
                "https://api.example.com/?id=43"
            )
        )

        // 7. Multi-item query-dispatched proxy URLs + exact-match priority before query-stripped fallback
        val multiProxy = parser.parseToJsonElement(
            """
            {
              "data": [
                {"name": "彩虹", "songname": "熊晓雯", "url": "https://api.example.com/play.php?id=101"},
                {"name": "彩虹", "songname": "周杰伦", "url": "https://api.example.com/play.php?id=202"}
              ]
            }
            """.trimIndent()
        )
        val proxyHints = LxQuickJsRuntime.extractUrlMetadataHints(multiProxy)
        assertEquals(2, proxyHints.size)
        assertNull(
            "Returning authentic query-dispatched ?id=202 must pass without colliding with ?id=101",
            LxQuickJsRuntime.findMismatchedHttpMetadataHint(
                expectedTitle = "彩虹",
                expectedArtist = "周杰伦",
                returnedUrl = "http://api.example.com/play.php?id=202",
                hints = proxyHints
            )
        )
        assertNotNull(
            "Returning wrong-artist query-dispatched ?id=101 must be rejected",
            LxQuickJsRuntime.findMismatchedHttpMetadataHint(
                expectedTitle = "彩虹",
                expectedArtist = "周杰伦",
                returnedUrl = "https://api.example.com/play.php?id=101",
                hints = proxyHints
            )
        )

        // Exact normalized host+path+query hint takes precedence over sibling query-stripped CDN match
        val samePathDifferentAuth = parser.parseToJsonElement(
            """
            {
              "data": [
                {"name": "彩虹", "songname": "熊晓雯", "url": "https://cdn.example.com/track/song.mp3?v=1"},
                {"name": "彩虹", "songname": "周杰伦", "url": "https://cdn.example.com/track/song.mp3?v=2"}
              ]
            }
            """.trimIndent()
        )
        val samePathHints = LxQuickJsRuntime.extractUrlMetadataHints(samePathDifferentAuth)
        assertNull(
            "Exact match on ?v=2 must pass without tripping over ?v=1",
            LxQuickJsRuntime.findMismatchedHttpMetadataHint(
                expectedTitle = "彩虹",
                expectedArtist = "周杰伦",
                returnedUrl = "http://cdn.example.com/track/song.mp3?v=2",
                hints = samePathHints
            )
        )

        // 8. Multi-item CDN array with refreshed auth query still matches exact resource path
        val multiItem = parser.parseToJsonElement(
            """
            {
              "data": [
                {"name": "彩虹", "songname": "熊晓雯", "url": "https://cdn.example.com/track/cover.mp3?s=1"},
                {"name": "彩虹", "songname": "周杰伦", "url": "https://cdn.example.com/track/original.mp3?s=2"}
              ]
            }
            """.trimIndent()
        )
        val multiHints = LxQuickJsRuntime.extractUrlMetadataHints(multiItem)
        assertEquals(2, multiHints.size)
        assertNull(
            "Selecting the authentic item URL must not be rejected by sibling cover hints",
            LxQuickJsRuntime.findMismatchedHttpMetadataHint(
                expectedTitle = "彩虹",
                expectedArtist = "周杰伦",
                returnedUrl = "http://cdn.example.com/track/original.mp3?auth=new",
                hints = multiHints
            )
        )
        assertNotNull(
            "Selecting the cover item URL must be rejected",
            LxQuickJsRuntime.findMismatchedHttpMetadataHint(
                expectedTitle = "彩虹",
                expectedArtist = "周杰伦",
                returnedUrl = "http://cdn.example.com/track/cover.mp3?auth=new",
                hints = multiHints
            )
        )
    }

    @Test
    fun deterministicMissKuwoOstBaseTitleAndTightenedDurationMismatchWorkAsSpecified() {
        // 1. Deterministic track miss includes wrong-track/wrong-singer rejections
        assertTrue(UserApiManager.isDeterministicTrackMiss("音源返回曲目与歌手不匹配"))
        assertTrue(UserApiManager.isDeterministicTrackMiss("歌手不匹配"))
        assertTrue(UserApiManager.isDeterministicTrackMiss("曲目不匹配"))

        // 2. Kuwo OST hyphenated subtitle base title extraction & track matching
        assertEquals("彩虹", MusicAggregator.extractBaseTitle("彩虹-《命运呼叫转移》电影主题曲"))
        assertEquals("彩虹", MusicAggregator.extractBaseTitle("彩虹—《命运呼叫转移》电影主题曲"))
        assertEquals("彩虹", MusicAggregator.extractBaseTitle("彩虹–《命运呼叫转移》电影主题曲"))
        assertEquals("彩虹", MusicAggregator.extractBaseTitle("彩虹《命运呼叫转移》电影主题曲"))
        assertEquals("《海阔天空》", MusicAggregator.extractBaseTitle("《海阔天空》"))

        val wyRainbow = Track(
            id = "wy_rainbow_ost",
            title = "彩虹",
            artist = "周杰伦",
            source = MusicSource.WY,
            durationMs = 263_000L
        )
        val kwRainbowOst = Track(
            id = "kw_rainbow_ost",
            title = "彩虹-《命运呼叫转移》电影主题曲",
            artist = "周杰伦",
            source = MusicSource.KW,
            durationMs = 263_000L
        )
        assertTrue(MusicAggregator.isTrackMatch(wyRainbow, kwRainbowOst))
        assertTrue(MusicAggregator.isTrackMatch(kwRainbowOst, wyRainbow))

        // 3. Tightened Layer B duration mismatch: 303s vs 263s (40s diff > 36.8s) -> SEVERE_DURATION_MISMATCH;
        //    275s vs 263s (12s diff <= 36.8s) -> MATCH_OR_UNKNOWN
        assertEquals(
            StreamTrackMatchVerdict.SEVERE_DURATION_MISMATCH,
            PlaybackRecoveryPolicy.evaluateStreamTrackMatch(
                expectedTitle = "彩虹",
                expectedArtist = "周杰伦",
                expectedDurationMs = 263_000L,
                inspection = AudioHeaderInspection(container = ProbeAudioContainer.MP3, durationMs = 303_000L)
            )
        )
        assertEquals(
            StreamTrackMatchVerdict.MATCH_OR_UNKNOWN,
            PlaybackRecoveryPolicy.evaluateStreamTrackMatch(
                expectedTitle = "彩虹",
                expectedArtist = "周杰伦",
                expectedDurationMs = 263_000L,
                inspection = AudioHeaderInspection(container = ProbeAudioContainer.MP3, durationMs = 275_000L)
            )
        )
    }

    @Test
    fun primaryPhaseAReservesCrossPlatformFallbackBudgetInsteadOfStarvingAlternates() = runBlocking {
        assertEquals(10_000L, UserApiManager.CROSS_PLATFORM_RESERVE_MS)
        assertEquals(22_000L, UserApiManager.RESOLVE_TOTAL_BUDGET_MS)

        // Verify exact deadline calculation across fallback / lock modes
        val now = 100_000L
        val fullDeadline = now + UserApiManager.RESOLVE_TOTAL_BUDGET_MS
        assertEquals(
            now + 12_000L,
            UserApiManager.computePrimaryPhaseADeadlineMs(
                nowMs = now,
                deadlineMs = fullDeadline,
                allowCrossPlatformFallback = true,
                strictSourceLock = false
            )
        )
        assertEquals(
            fullDeadline,
            UserApiManager.computePrimaryPhaseADeadlineMs(
                nowMs = now,
                deadlineMs = fullDeadline,
                allowCrossPlatformFallback = false,
                strictSourceLock = false
            )
        )
        assertEquals(
            fullDeadline,
            UserApiManager.computePrimaryPhaseADeadlineMs(
                nowMs = now,
                deadlineMs = fullDeadline,
                allowCrossPlatformFallback = true,
                strictSourceLock = true
            )
        )
        // Minimum 4s primary floor respected even when remaining total budget is tight
        assertEquals(
            now + 4_000L,
            UserApiManager.computePrimaryPhaseADeadlineMs(
                nowMs = now,
                deadlineMs = now + 8_000L,
                allowCrossPlatformFallback = true,
                strictSourceLock = false
            )
        )

        // End-to-end verification: stalling/failing primary TX track is cut off at primaryPhaseADeadlineMs,
        // preserving remaining budget for attached WY alternate to succeed immediately!
        val altWy = Track(
            id = "wy_306675",
            title = "明年依然好时节",
            artist = "许飞",
            source = MusicSource.WY,
            songmid = "306675",
            durationMs = 226_000L
        )
        val primaryTx = Track(
            id = "tx_xufei_vip",
            title = "明年依然好时节",
            artist = "许飞",
            source = MusicSource.TX,
            songmid = "000xufei",
            durationMs = 226_000L,
            alternates = listOf(altWy)
        )
        val multiSources = (0..5).map { idx ->
            UserApiSource(
                id = "src_$idx",
                name = "Source-$idx",
                description = "",
                version = "1.0.0",
                author = "test",
                homepage = "",
                script = "/* $idx */",
                sourceUrl = null,
                enabled = true,
                priority = idx,
                status = UserApiRuntimeStatus.READY,
                supportedPlatforms = mapOf(
                    "tx" to listOf("flac", "320k", "128k"),
                    "wy" to listOf("flac", "320k", "128k")
                )
            )
        }
        val httpClient = OkHttpClient()
        val manager = UserApiManager.createForTesting(
            httpClient = httpClient,
            aggregator = MusicAggregator(httpClient),
            sources = multiSources,
            fetchStreamUrl = { cand, _ ->
                if (cand.track.source == MusicSource.TX) {
                    delay(900L)
                    Result.failure(IllegalStateException("无版权"))
                } else {
                    delay(40L)
                    Result.success("https://cdn.example.com/wy_306675_ok.mp3")
                }
            },
            probeStreamUrlForTrack = { _, _ -> UserApiManager.StreamProbeVerdict.PLAYABLE },
            resolveTotalBudgetMs = 2_400L,
            crossPlatformReserveMs = 1_100L,
            minPrimaryPhaseABudgetMs = 500L
        )

        val resolved = manager.resolveStream(
            track = primaryTx,
            preferredQuality = AudioQuality.FLAC,
            allowCrossPlatformFallback = true
        )
        assertTrue(
            "Slow/failing primary track must yield to reserved cross-platform fallback budget",
            resolved.isSuccess
        )
        val stream = resolved.getOrThrow()
        assertEquals("wy_306675", stream.resolvedTrack.id)
        assertTrue(stream.switchedPlatform)
        assertEquals("https://cdn.example.com/wy_306675_ok.mp3", stream.url)
    }
}
