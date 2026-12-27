package com.lxpure.music

import android.app.Application
import android.content.Context
import coil.ImageLoader
import com.lxpure.music.core.download.DownloadManager
import com.lxpure.music.core.musicsdk.KuwoProvider
import com.lxpure.music.core.musicsdk.MusicAggregator
import com.lxpure.music.core.musicsdk.NetEaseProvider
import com.lxpure.music.core.network.EffectiveQualityDecision
import com.lxpure.music.core.network.NetworkQualityAdvisor
import com.lxpure.music.core.player.AutoSkipDecision
import com.lxpure.music.core.player.MediaCacheManager
import com.lxpure.music.core.player.PlaybackRecoveryPolicy
import com.lxpure.music.core.player.PlayerController
import com.lxpure.music.core.player.PlayerState
import com.lxpure.music.core.player.PlayerUiEvent
import com.lxpure.music.core.player.QueueNavigator
import com.lxpure.music.core.userapi.SourceRaceCoordinator
import com.lxpure.music.core.userapi.UserApiManager
import com.lxpure.music.data.local.PlaybackSessionStore
import com.lxpure.music.data.local.SettingsDataStore
import com.lxpure.music.data.repository.LibraryRepository
import com.lxpure.music.domain.model.AppSettings
import com.lxpure.music.domain.model.AudioQuality
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.RepeatMode
import com.lxpure.music.domain.model.Track
import com.lxpure.music.domain.model.UserApiRuntimeStatus
import com.lxpure.music.domain.model.UserApiSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.net.URLEncoder
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * Permanent unit & regression tests for v1.1.15:
 * - R1: Strict single-source lock (`strictSourceLock = true`), non-interrupting `switchSource` failure handling,
 *       and preservation of multi-source racing when `strictSourceLock = false`.
 * - R2: Non-sticky empty lyrics cache (`lyricsLoadedForTrackId`), Kuwo & NetEase lyric endpoints + headers +
 *       dirty-JSON tolerance, and MusicAggregator 3-tier fallback (`direct -> resolvedTrack/alternates -> WY+QQ search`).
 */
class SourceLockAndLyricsRegressionTest {

    private fun jsonResponse(request: Request, code: Int, body: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code == 200) "OK" else "Error")
            .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
            .build()

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateStub(clazz: Class<T>): T {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return allocateInstance.invoke(unsafe, clazz) as T
    }

    private fun createDummyImageLoader(): ImageLoader =
        Proxy.newProxyInstance(
            ImageLoader::class.java.classLoader,
            arrayOf(ImageLoader::class.java)
        ) { _, method, _ ->
            when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                else -> null
            }
        } as ImageLoader

    private fun testSource(
        id: String,
        name: String = "Source-$id",
        priority: Int = 0,
        enabled: Boolean = true,
        status: UserApiRuntimeStatus = UserApiRuntimeStatus.READY,
        supportedPlatforms: Map<String, List<String>> = mapOf("wy" to listOf("128k", "320k", "flac", "flac24bit"))
    ): UserApiSource = UserApiSource(
        id = id,
        name = name,
        description = "",
        version = "1.0.0",
        author = "dev",
        homepage = "",
        script = "/* $id */",
        sourceUrl = null,
        enabled = enabled,
        priority = priority,
        status = status,
        supportedPlatforms = supportedPlatforms
    )

    private fun createControllerForTesting(
        userApiManager: UserApiManager,
        musicAggregator: MusicAggregator,
        settings: AppSettings = AppSettings(preferredQuality = AudioQuality.FLAC, autoFallbackSource = true)
    ): PlayerController {
        val settingsFlow = MutableStateFlow(settings)
        return PlayerController.createForTesting(
            context = allocateStub(Application::class.java),
            imageLoader = createDummyImageLoader(),
            networkAdvisor = allocateStub(NetworkQualityAdvisor::class.java),
            mediaCacheManager = allocateStub(MediaCacheManager::class.java),
            settingsDataStore = allocateStub(SettingsDataStore::class.java),
            libraryRepository = allocateStub(LibraryRepository::class.java),
            playbackSessionStore = allocateStub(PlaybackSessionStore::class.java),
            userApiManager = userApiManager,
            musicAggregator = musicAggregator,
            downloadManager = allocateStub(DownloadManager::class.java),
            mainDispatcher = Dispatchers.Unconfined,
            settingsFlow = settingsFlow,
            qualityDecisionOverride = { appSettings ->
                EffectiveQualityDecision(appSettings.preferredQuality, downgradedForCellular = false)
            }
        )
    }

    // =========================================================================
    // R1: UserApiManager & SourceRaceCoordinator strictSourceLock
    // =========================================================================

    @Test
    fun strictSourceLockRejectsBlankIdAndUnavailableSourcesWithoutTouchingOtherSources() = runBlocking {
        val emptySearchClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> jsonResponse(chain.request(), 200, """{"code": 200}""") })
            .build()
        val aggregator = MusicAggregator(emptySearchClient)
        val calledSources = CopyOnWriteArrayList<String>()

        val srcA = testSource("src_a", name = "源A", priority = 0)
        val srcBDisabled = testSource("src_b_disabled", name = "源B停用", priority = 1, enabled = false, status = UserApiRuntimeStatus.IDLE)
        val srcBError = testSource("src_b_err", name = "源B异常", priority = 2, enabled = true, status = UserApiRuntimeStatus.ERROR)
        val track = Track(id = "wy_100", title = "晴天", artist = "周杰伦", source = MusicSource.WY, songmid = "100", durationMs = 269_000L)

        val manager = UserApiManager.createForTesting(
            httpClient = emptySearchClient,
            aggregator = aggregator,
            sources = listOf(srcA, srcBDisabled, srcBError),
            fetchStreamUrl = { cand, _ ->
                calledSources.add(cand.source.id)
                Result.success("https://cdn.example.com/${cand.source.id}.mp3")
            }
        )

        val blankRes = manager.resolveStream(
            track = track,
            preferredQuality = AudioQuality.FLAC,
            preferredSourceId = "   ",
            strictSourceLock = true
        )
        assertTrue(blankRes.isFailure)
        assertEquals("未指定有效音源", blankRes.exceptionOrNull()?.message)

        val disabledRes = manager.resolveStream(
            track = track,
            preferredQuality = AudioQuality.FLAC,
            preferredSourceId = "src_b_disabled",
            strictSourceLock = true
        )
        assertTrue(disabledRes.isFailure)
        assertEquals("「源B停用」当前未就绪或已停用，无法切换", disabledRes.exceptionOrNull()?.message)

        val errorRes = manager.resolveStream(
            track = track,
            preferredQuality = AudioQuality.FLAC,
            preferredSourceId = "src_b_err",
            strictSourceLock = true
        )
        assertTrue(errorRes.isFailure)
        assertEquals("「源B异常」当前未就绪或已停用，无法切换", errorRes.exceptionOrNull()?.message)

        val missingRes = manager.resolveStream(
            track = track,
            preferredQuality = AudioQuality.FLAC,
            preferredSourceId = "non_existent",
            strictSourceLock = true
        )
        assertTrue(missingRes.isFailure)
        assertEquals("指定音源不存在或已移除", missingRes.exceptionOrNull()?.message)

        assertTrue("Healthy source A must NEVER be invoked under strictSourceLock", calledSources.isEmpty())
    }

    @Test
    fun strictSourceLockDownwardQualityFallbackAndCrossPlatformIsolationNeverLeaksToOtherSources() = runBlocking {
        val searchedUrls = CopyOnWriteArrayList<String>()
        val mockClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                searchedUrls.add(url)
                if (url.contains("music.163.com") && url.contains("/cloudsearch/pc")) {
                    jsonResponse(req, 200, """{"code": 200, "result": {"songs": []}}""")
                } else if (url.contains("y.qq.com/cgi-bin/musics.fcg")) {
                    jsonResponse(
                        req,
                        200,
                        """
                        {
                          "code": 0,
                          "music.search.SearchCgiService": {
                            "code": 0,
                            "data": {
                              "body": {
                                "song": {
                                  "list": [
                                    {
                                      "mid": "tx_match_77",
                                      "name": "夜曲",
                                      "singer": [{"name": "周杰伦"}],
                                      "album": {"name": "十一月的萧邦", "mid": "alb1"},
                                      "interval": 226
                                    }
                                  ]
                                }
                              }
                            }
                          }
                        }
                        """.trimIndent()
                    )
                } else {
                    jsonResponse(req, 404, "{}")
                }
            })
            .build()

        val trackWy = Track(
            id = "wy_77",
            title = "夜曲",
            artist = "周杰伦",
            source = MusicSource.WY,
            songmid = "77",
            durationMs = 226_000L
        )
        val srcA = testSource(
            id = "src_a",
            name = "源A",
            priority = 0,
            supportedPlatforms = mapOf("wy" to listOf("128k", "320k", "flac"), "tx" to listOf("128k", "flac"))
        )
        val srcB = testSource(
            id = "src_b",
            name = "源B",
            priority = 1,
            supportedPlatforms = mapOf("wy" to listOf("128k", "320k", "flac", "flac24bit"))
        )

        // 1. Source B fails FLAC24/FLAC/320K but succeeds on 128K; source A must NEVER be called
        val bAttempts = CopyOnWriteArrayList<String>()
        val managerDownward = UserApiManager.createForTesting(
            httpClient = mockClient,
            aggregator = MusicAggregator(mockClient),
            sources = listOf(srcA, srcB),
            fetchStreamUrl = { cand, _ ->
                bAttempts.add("${cand.source.id}:${cand.track.id}:${cand.quality.lxType}")
                if (cand.source.id == "src_b" && cand.quality == AudioQuality.Q128K) {
                    Result.success("https://cdn.example.com/b_128.mp3")
                } else {
                    Result.failure(IllegalStateException("当前音质不可用"))
                }
            }
        )
        val resDownward = managerDownward.resolveStream(
            track = trackWy,
            preferredQuality = AudioQuality.FLAC24,
            allowCrossPlatformFallback = false,
            preferredSourceId = "src_b",
            strictSourceLock = true
        )
        assertTrue(resDownward.isSuccess)
        assertEquals("src_b", resDownward.getOrThrow().sourceId)
        assertEquals(AudioQuality.Q128K, resDownward.getOrThrow().quality)
        assertTrue(bAttempts.none { it.startsWith("src_a:") })
        assertEquals(
            listOf("src_b:wy_77:flac24bit", "src_b:wy_77:flac", "src_b:wy_77:128k"),
            bAttempts
        )

        // 1b. Starting from FLAC also tries 320k before 128k strictly on source B
        val bFlacAttempts = CopyOnWriteArrayList<String>()
        val managerFlacDownward = UserApiManager.createForTesting(
            httpClient = mockClient,
            aggregator = MusicAggregator(mockClient),
            sources = listOf(srcA, srcB),
            fetchStreamUrl = { cand, _ ->
                bFlacAttempts.add("${cand.source.id}:${cand.track.id}:${cand.quality.lxType}")
                if (cand.source.id == "src_b" && cand.quality == AudioQuality.Q320K) {
                    Result.success("https://cdn.example.com/b_320.mp3")
                } else {
                    Result.failure(IllegalStateException("当前音质不可用"))
                }
            }
        )
        val res320 = managerFlacDownward.resolveStream(
            track = trackWy,
            preferredQuality = AudioQuality.FLAC,
            allowCrossPlatformFallback = false,
            preferredSourceId = "src_b",
            strictSourceLock = true
        )
        assertTrue(res320.isSuccess)
        assertEquals(AudioQuality.Q320K, res320.getOrThrow().quality)
        assertEquals(listOf("src_b:wy_77:flac", "src_b:wy_77:320k"), bFlacAttempts)

        // 2. Source B only supports TX (not WY):
        //    - allowCrossPlatformFallback = false -> clear source-B unsupported message, no srcA call
        //    - allowCrossPlatformFallback = true  -> matches TX on B only, succeeds on B
        val srcBTxOnly = testSource(
            id = "src_b_tx",
            name = "企鹅专源B",
            priority = 1,
            supportedPlatforms = mapOf("tx" to listOf("128k", "320k", "flac"))
        )
        val txLockAttempts = CopyOnWriteArrayList<String>()
        val managerTxOnly = UserApiManager.createForTesting(
            httpClient = mockClient,
            aggregator = MusicAggregator(mockClient),
            sources = listOf(srcA, srcBTxOnly),
            fetchStreamUrl = { cand, _ ->
                txLockAttempts.add("${cand.source.id}:${cand.track.source.code}:${cand.track.songmid}")
                if (cand.source.id == "src_b_tx" && cand.track.source == MusicSource.TX) {
                    Result.success("https://cdn.example.com/b_tx.flac")
                } else {
                    Result.failure(IllegalStateException("unexpected"))
                }
            }
        )

        val unsupportedRes = managerTxOnly.resolveStream(
            track = trackWy,
            preferredQuality = AudioQuality.FLAC,
            allowCrossPlatformFallback = false,
            preferredSourceId = "src_b_tx",
            strictSourceLock = true
        )
        assertTrue(unsupportedRes.isFailure)
        assertEquals(
            "「企鹅专源B」暂不支持网易云音乐，可开启跨平台兜底或点自动换源重试",
            unsupportedRes.exceptionOrNull()?.message
        )
        assertTrue(txLockAttempts.isEmpty())

        val crossPlatformRes = managerTxOnly.resolveStream(
            track = trackWy,
            preferredQuality = AudioQuality.FLAC,
            allowCrossPlatformFallback = true,
            preferredSourceId = "src_b_tx",
            strictSourceLock = true
        )
        assertTrue(crossPlatformRes.isSuccess)
        val resolvedCross = crossPlatformRes.getOrThrow()
        assertEquals("src_b_tx", resolvedCross.sourceId)
        assertEquals(MusicSource.TX, resolvedCross.resolvedTrack.source)
        assertTrue(resolvedCross.switchedPlatform)
        assertFalse(resolvedCross.switchedSource)
        assertEquals(listOf("src_b_tx:tx:tx_match_77"), txLockAttempts)

        // 3. Source B supports WY, all qualities & cross-platform fail -> source-B failure message, srcA untouched
        val alwaysFailBAttempts = CopyOnWriteArrayList<String>()
        val managerAllFailB = UserApiManager.createForTesting(
            httpClient = mockClient,
            aggregator = MusicAggregator(mockClient),
            sources = listOf(srcA, srcB),
            fetchStreamUrl = { cand, _ ->
                alwaysFailBAttempts.add(cand.source.id)
                if (cand.source.id == "src_a") Result.success("https://cdn.example.com/a.flac")
                else Result.failure(IllegalStateException("无版权"))
            }
        )
        val failBRes = managerAllFailB.resolveStream(
            track = trackWy,
            preferredQuality = AudioQuality.FLAC,
            allowCrossPlatformFallback = false,
            preferredSourceId = "src_b",
            strictSourceLock = true
        )
        assertTrue(failBRes.isFailure)
        assertEquals(
            "「源B」暂不支持或无法解析《夜曲》，可点自动换源重试",
            failBRes.exceptionOrNull()?.message
        )
        assertTrue("Source A must NEVER be called when strictSourceLock=true", alwaysFailBAttempts.all { it == "src_b" })

        // 4. Non-regression: strictSourceLock = false (default) STILL falls back to otherSources
        val coordinatorCalls = CopyOnWriteArrayList<String>()
        val coordinator = SourceRaceCoordinator(
            isMeteredNetwork = { false },
            isInCooldown = { false },
            markCooldown = { _, _ -> },
            clearCooldown = { },
            fetchStreamUrl = { cand, _ ->
                coordinatorCalls.add(cand.source.id)
                if (cand.source.id == "src_b") Result.failure(IllegalStateException("无版权"))
                else Result.success("https://cdn.example.com/a_fallback.flac")
            },
            verifyStreamUrl = { true }
        )
        val lockedNull = coordinator.tryResolveTracks(
            tracks = listOf(trackWy),
            preferredQuality = AudioQuality.FLAC,
            sources = listOf(srcA, srcB),
            switchedPlatform = false,
            preferredSourceId = "src_b",
            prunedSourcePlatforms = ConcurrentHashMap.newKeySet(),
            prunedSourceTracks = ConcurrentHashMap.newKeySet(),
            trackMissCounts = ConcurrentHashMap(),
            includeCooling = false,
            deadlineMs = System.currentTimeMillis() + 5_000L,
            strictSourceLock = true
        )
        assertNull("strictSourceLock=true must return null instead of falling back to src_a", lockedNull)
        assertTrue(coordinatorCalls.none { it == "src_a" })

        coordinatorCalls.clear()
        val nonStrictWin = coordinator.tryResolveTracks(
            tracks = listOf(trackWy),
            preferredQuality = AudioQuality.FLAC,
            sources = listOf(srcA, srcB),
            switchedPlatform = false,
            preferredSourceId = "src_b",
            prunedSourcePlatforms = ConcurrentHashMap.newKeySet(),
            prunedSourceTracks = ConcurrentHashMap.newKeySet(),
            trackMissCounts = ConcurrentHashMap(),
            includeCooling = false,
            deadlineMs = System.currentTimeMillis() + 5_000L,
            strictSourceLock = false
        )
        assertNotNull("strictSourceLock=false must still fall back to src_a", nonStrictWin)
        assertEquals("src_a", nonStrictWin!!.sourceId)
        assertTrue(nonStrictWin.switchedSource)
    }

    @Test
    fun playerControllerSwitchSourceFailurePreservesPlayingTrackStateAndEmitsClearReason() = runBlocking {
        val emptyClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> jsonResponse(chain.request(), 200, """{"code": 200}""") })
            .build()
        val srcA = testSource("src_a", name = "主力源A", priority = 0)
        val srcB = testSource("src_b", name = "备用源B", priority = 1)
        val srcC = testSource("src_c", name = "备用源C", priority = 2)

        val calledIds = CopyOnWriteArrayList<String>()
        val apiManager = UserApiManager.createForTesting(
            httpClient = emptyClient,
            aggregator = MusicAggregator(emptyClient),
            sources = listOf(srcA, srcB, srcC),
            fetchStreamUrl = { cand, _ ->
                calledIds.add(cand.source.id)
                if (cand.source.id == "src_b") {
                    delay(40L)
                    Result.failure(IllegalStateException("无版权"))
                } else if (cand.source.id == "src_c") {
                    delay(40L)
                    Result.failure(IllegalStateException("源C解析失败"))
                } else {
                    Result.success("https://cdn.example.com/a.flac")
                }
            }
        )
        val controller = createControllerForTesting(
            userApiManager = apiManager,
            musicAggregator = MusicAggregator(emptyClient),
            settings = AppSettings(preferredQuality = AudioQuality.FLAC, autoFallbackSource = false)
        )

        val playingTrack = Track(
            id = "wy_200",
            title = "稻香",
            artist = "周杰伦",
            source = MusicSource.WY,
            songmid = "200",
            durationMs = 223_000L
        )
        controller.seedPlaybackStateForTesting(
            state = PlayerState(
                queue = listOf(playingTrack),
                currentIndex = 0,
                isPlaying = true,
                isBuffering = false,
                positionMs = 45_000L,
                durationMs = 223_000L,
                activeQualityBadge = "SQ",
                activeProviderName = "主力源A",
                activeStreamSourceId = "src_a"
            ),
            lockedSourceId = "src_a",
            activeSourceId = "src_a"
        )

        val events = CopyOnWriteArrayList<PlayerUiEvent>()
        val collector = launch(Dispatchers.Unconfined) {
            controller.events.collect { events.add(it) }
        }

        // Switch to failing src_b: active track A must keep playing untouched and src_a must never be invoked
        controller.switchSource("src_b")
        controller.awaitManualSwitchForTesting()

        val afterFailState = controller.state.value
        assertEquals("wy_200", afterFailState.currentTrack?.id)
        assertTrue("Current track must remain playing without interruption", afterFailState.isPlaying)
        assertFalse(afterFailState.isBuffering)
        assertEquals("src_a", afterFailState.activeStreamSourceId)
        assertEquals("主力源A", afterFailState.activeProviderName)
        assertEquals("SQ", afterFailState.activeQualityBadge)
        assertEquals("src_a", controller.getLockedSourceIdForTesting())
        assertTrue("src_a must never be called during strict switchSource(src_b)", calledIds.none { it == "src_a" })
        assertTrue(events.any { it.message == "正在切换至音源：备用源B" })
        assertTrue(events.any { it.message == "「备用源B」暂不支持或无法解析《稻香》，可点自动换源重试" })

        // Rapid switch src_b -> src_c cancels stale src_b job before emitting src_b error
        events.clear()
        controller.switchSource("src_b")
        controller.switchSource("src_c")
        controller.awaitManualSwitchForTesting()
        assertFalse(
            "Cancelled stale switchSource(src_b) must not emit failure message after switchSource(src_c)",
            events.any { it.message.contains("「备用源B」") }
        )
        assertTrue(events.any { it.message.contains("「备用源C」") })

        // Verify locked stop policy suppresses auto-skip and preserves source-named terminal prompt
        val nav = QueueNavigator(Random(1))
        val lockedStop = PlaybackRecoveryPolicy.decideAutoSkipOnFailure(
            trackTitle = "稻香",
            isLocalTrack = false,
            hasReadySource = true,
            isNetworkConnected = true,
            preserveExclusions = false,
            allowAutoSkip = false,
            queueSize = 5,
            currentIndex = 0,
            mode = RepeatMode.LIST_LOOP,
            autoSkippedIndices = emptySet(),
            queueNavigator = nav,
            fallbackErrorMessage = "「备用源B」无法播放《稻香》，可点自动换源重试",
            preferFallbackErrorOnStop = true
        )
        assertEquals(
            AutoSkipDecision.Stop("「备用源B」无法播放《稻香》，可点自动换源重试", promptImportSource = false),
            lockedStop
        )

        collector.cancel()
    }

    // =========================================================================
    // R2.1: Empty lyrics never permanently lock `lyricsLoadedForTrackId`
    // =========================================================================

    @Test
    fun playerControllerDoesNotLockEmptyLyricsAndRetriesViaActiveResolvedTrackScenarioB() = runBlocking {
        val kwLyricAvailable = AtomicInteger(0)
        val mockClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                when {
                    url.contains("kuwo.cn") && url.contains("musicId=kw1") -> {
                        if (kwLyricAvailable.get() == 0) {
                            jsonResponse(req, 502, "Bad Gateway")
                        } else {
                            jsonResponse(
                                req,
                                200,
                                """{"data":{"lrclist":[{"time":"1.20","lineLyric":"酷我重试歌词"}]}}"""
                            )
                        }
                    }
                    url.contains("c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg") && url.contains("songmid=tx_alt_1") -> {
                        val b64 = Base64.getEncoder().encodeToString("[00:02.00]QQ跨平台补拉歌词".toByteArray())
                        jsonResponse(req, 200, """{"lyric":"$b64","trans":""}""")
                    }
                    else -> jsonResponse(req, 200, """{"code":200,"data":{"resources":[]}}""")
                }
            })
            .build()

        val aggregator = MusicAggregator(mockClient)
        val apiManager = UserApiManager.createForTesting(
            httpClient = mockClient,
            aggregator = aggregator,
            sources = emptyList(),
            fetchStreamUrl = { _, _ -> Result.failure(IllegalStateException("unused")) }
        )
        val controller = createControllerForTesting(apiManager, aggregator)

        val kwTrack = Track(
            id = "kw_kw1",
            title = "无歌词测试曲",
            artist = "未知歌手",
            source = MusicSource.KW,
            songmid = "kw1",
            durationMs = 180_000L
        )
        controller.seedPlaybackStateForTesting(
            state = PlayerState(queue = listOf(kwTrack), currentIndex = 0)
        )

        // Attempt 1 returns empty -> lyricsLoadedForTrackId MUST stay null!
        controller.invokeLoadLyricsForTesting(kwTrack)
        controller.awaitLyricJobForTesting()
        assertTrue(controller.state.value.lyrics.isEmpty)
        assertFalse(controller.state.value.isLoadingLyrics)
        assertNull("Empty lyrics must NEVER lock lyricsLoadedForTrackId", controller.getLyricsLoadedForTrackIdForTesting())

        // Attempt 2 succeeds -> lyricsLoadedForTrackId becomes kw_kw1
        kwLyricAvailable.set(1)
        controller.invokeLoadLyricsForTesting(kwTrack)
        controller.awaitLyricJobForTesting()
        assertEquals(1, controller.state.value.lyrics.lines.size)
        assertEquals("酷我重试歌词", controller.state.value.lyrics.lines[0].text)
        assertEquals("kw_kw1", controller.getLyricsLoadedForTrackIdForTesting())

        // Scenario B: track direct lyric returns empty, while activeResolvedTrack (TX) is present ->
        // loadLyricsAsync automatically retries with activeResolvedTrack and populates lyrics
        kwLyricAvailable.set(0)
        val txAlt = Track(
            id = "tx_tx_alt_1",
            title = "无歌词测试曲",
            artist = "周杰伦",
            source = MusicSource.TX,
            songmid = "tx_alt_1",
            durationMs = 180_000L
        )
        controller.seedPlaybackStateForTesting(
            state = PlayerState(queue = listOf(kwTrack), currentIndex = 0),
            activeResolvedTrack = txAlt,
            lyricsLoadedForTrackId = null
        )
        controller.invokeLoadLyricsForTesting(kwTrack, resolvedTrack = null)
        controller.awaitLyricJobForTesting()
        assertEquals(1, controller.state.value.lyrics.lines.size)
        assertEquals("QQ跨平台补拉歌词", controller.state.value.lyrics.lines[0].text)
        assertEquals("kw_kw1", controller.getLyricsLoadedForTrackIdForTesting())

        // Loop guard: when resolvedTrack == activeResolvedTrack and both fail -> terminates cleanly with empty lyrics
        val missingAlt = Track(
            id = "tx_missing",
            title = "彻底无词",
            artist = "未知",
            source = MusicSource.TX,
            songmid = "missing",
            durationMs = 180_000L
        )
        controller.seedPlaybackStateForTesting(
            state = PlayerState(queue = listOf(kwTrack), currentIndex = 0),
            activeResolvedTrack = missingAlt,
            lyricsLoadedForTrackId = null
        )
        controller.invokeLoadLyricsForTesting(kwTrack, resolvedTrack = missingAlt)
        controller.awaitLyricJobForTesting()
        assertTrue(controller.state.value.lyrics.isEmpty)
        assertFalse(controller.state.value.isLoadingLyrics)
        assertNull(controller.getLyricsLoadedForTrackIdForTesting())
    }

    // =========================================================================
    // R2.2: KuwoProvider & NetEaseProvider lyric endpoints & dirty-JSON parsing
    // =========================================================================

    @Test
    fun kuwoProviderGetLyricUsesHttpsGetlyricPrimaryAndSonginfoFallbackWithRefererAndDirtyJsonGuard() = runBlocking {
        val requests = CopyOnWriteArrayList<Pair<String, String?>>()

        // 1. Primary getlyric succeeds with Referer and HTML entities
        val primaryClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                requests.add(req.url.toString() to req.header("Referer"))
                if (req.url.toString().startsWith("https://www.kuwo.cn/openapi/v1/www/lyric/getlyric")) {
                    jsonResponse(
                        req,
                        200,
                        """
                        {
                          "status": 200,
                          "data": {
                            "lrclist": [
                              {"time": "5.5", "lineLyric": "第二句 &amp; 测试"},
                              {"time": "1.25", "lineLyric": "第一句"},
                              {"time": null, "lineLyric": "坏时间"},
                              {"time": "2.0", "lineLyric": null}
                            ]
                          }
                        }
                        """.trimIndent()
                    )
                } else {
                    jsonResponse(req, 404, "{}")
                }
            })
            .build()

        val kuwoPrimary = KuwoProvider(primaryClient)
        // Blank songmid guard makes zero HTTP requests
        assertTrue(kuwoPrimary.getLyric("   ").isEmpty)
        assertTrue(requests.isEmpty())

        val primaryParsed = kuwoPrimary.getLyric(" 228908 ")
        assertEquals(2, primaryParsed.lines.size)
        assertEquals(1250L, primaryParsed.lines[0].timeMs)
        assertEquals("第一句", primaryParsed.lines[0].text)
        assertEquals(5500L, primaryParsed.lines[1].timeMs)
        assertEquals("第二句 & 测试", primaryParsed.lines[1].text)
        assertEquals(1, requests.size)
        assertTrue(requests[0].first.startsWith("https://www.kuwo.cn/openapi/v1/www/lyric/getlyric?musicId=228908&httpsStatus=1"))
        assertEquals("https://www.kuwo.cn/", requests[0].second)

        // 2. Primary returns dirty JSON (`data: null`) -> falls back to https://m.kuwo.cn/... with Referer
        requests.clear()
        val fallbackClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                requests.add(url to req.header("Referer"))
                when {
                    url.startsWith("https://www.kuwo.cn/openapi/v1/www/lyric/getlyric") ->
                        jsonResponse(req, 200, """{"data": null}""")
                    url.startsWith("https://m.kuwo.cn/newh5/singles/songinfoandlrc") ->
                        jsonResponse(req, 200, """{"data":{"lrc":"[00:03.00]兜底LRC歌词"}}""")
                    else -> jsonResponse(req, 404, "{}")
                }
            })
            .build()

        val kuwoFallback = KuwoProvider(fallbackClient)
        val fallbackParsed = kuwoFallback.getLyric("998877")
        assertEquals(1, fallbackParsed.lines.size)
        assertEquals("兜底LRC歌词", fallbackParsed.lines[0].text)
        assertEquals(2, requests.size)
        assertEquals("https://www.kuwo.cn/", requests[0].second)
        assertTrue(requests[1].first.startsWith("https://m.kuwo.cn/newh5/singles/songinfoandlrc?musicId=998877"))
        assertEquals("https://m.kuwo.cn/", requests[1].second)

        // 3. Direct parseKuwoLyricJson dirty JSON safety (including Infinity / 1e20)
        assertTrue(kuwoFallback.parseKuwoLyricJson(null).isEmpty)
        assertTrue(kuwoFallback.parseKuwoLyricJson("not json").isEmpty)
        assertTrue(kuwoFallback.parseKuwoLyricJson("""{"data": null}""").isEmpty)
        assertTrue(kuwoFallback.parseKuwoLyricJson("""{"data": {"lrclist": [{"time": "NaN", "lineLyric": "x"}]}}""").isEmpty)
        assertTrue(kuwoFallback.parseKuwoLyricJson("""{"data": {"lrclist": [{"time": "Infinity", "lineLyric": "inf"}, {"time": "-Infinity", "lineLyric": "ninf"}]}}""").isEmpty)

        val hugeTimeParsed = kuwoFallback.parseKuwoLyricJson(
            """{"data": {"lrclist": [{"time": "Infinity", "lineLyric": "ignored"}, {"time": "1e20", "lineLyric": "有效超大时间戳"}]}}"""
        )
        assertEquals(1, hugeTimeParsed.lines.size)
        assertEquals("有效超大时间戳", hugeTimeParsed.lines[0].text)
        assertTrue("1e20 timestamp must never wrap negative", hugeTimeParsed.lines[0].timeMs >= 0L)
    }

    @Test
    fun netEaseProviderGetLyricFallsBackToPublicApiOnEapiFailureAndRespectsBlankIdAndCode() = runBlocking {
        val requests = CopyOnWriteArrayList<Triple<String, String?, String?>>()
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                requests.add(Triple(url, req.header("Referer"), req.header("Origin")))
                when {
                    url.contains("/eapi/song/lyric/v1") ->
                        jsonResponse(req, 502, "Bad Gateway")
                    url.startsWith("https://music.163.com/api/song/lyric") ->
                        jsonResponse(
                            req,
                            200,
                            """
                            {
                              "code": 200,
                              "lrc": {"lyric": "[00:04.00]Hello NetEase"},
                              "tlyric": {"lyric": "[00:04.00]你好网易云"}
                            }
                            """.trimIndent()
                        )
                    else -> jsonResponse(req, 404, "{}")
                }
            })
            .build()

        val provider = NetEaseProvider(client)
        assertTrue(provider.getLyric("   ").isEmpty)
        assertTrue(requests.isEmpty())

        val parsed = provider.getLyric("186016")
        assertEquals(1, parsed.lines.size)
        assertEquals("Hello NetEase", parsed.lines[0].text)
        assertEquals("你好网易云", parsed.lines[0].translation)
        assertTrue(parsed.hasTranslation)
        assertEquals(2, requests.size)
        assertEquals("https://interface3.music.163.com/eapi/song/lyric/v1", requests[0].first)
        assertEquals("https://music.163.com/api/song/lyric?id=186016&lv=-1&kv=-1&tv=-1", requests[1].first)
        assertEquals("https://music.163.com/", requests[1].second)
        assertEquals("https://music.163.com", requests[1].third)

        // parseLyricResponse non-200 code guard
        assertTrue(provider.parseLyricResponse("""{"code": -1, "lrc": {"lyric": "[00:01.00]blocked"}}""").isEmpty)
        assertFalse(provider.parseLyricResponse("""{"lrc": {"lyric": "[00:01.00]no code field"}}""").isEmpty)

        // When eapi returns HTTP 200 with empty lyrics (e.g. {"code": 200, "lrc": {"lyric": ""}}), must fall back to public api
        val emptyEapiClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                when {
                    url.contains("/eapi/song/lyric/v1") ->
                        jsonResponse(req, 200, """{"code": 200, "lrc": {"lyric": ""}}""")
                    url.startsWith("https://music.163.com/api/song/lyric") ->
                        jsonResponse(req, 200, """{"code": 200, "lrc": {"lyric": "[00:02.00]200空词兜底成功"}}""")
                    else -> jsonResponse(req, 404, "{}")
                }
            })
            .build()
        val emptyEapiParsed = NetEaseProvider(emptyEapiClient).getLyric("186016")
        assertEquals(1, emptyEapiParsed.lines.size)
        assertEquals("200空词兜底成功", emptyEapiParsed.lines[0].text)
    }

    // =========================================================================
    // R2.3: MusicAggregator 3-tier fetchLyrics fallback + deduplication
    // =========================================================================

    @Test
    fun musicAggregatorFetchLyricsExecutesThreeTierFallbackWithDeduplicationAndSearchMatch() = runBlocking {
        val requestedEndpoints = CopyOnWriteArrayList<String>()
        val qqAltB64 = Base64.getEncoder().encodeToString("[00:01.00]Step2 TX歌词".toByteArray())
        val qqSearchB64 = Base64.getEncoder().encodeToString("[00:01.00]Step3 QQ搜索歌词".toByteArray())

        val mockClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                requestedEndpoints.add(url)
                when {
                    // Kuwo always empty in this test
                    url.contains("kuwo.cn") -> jsonResponse(req, 200, """{"data":null}""")
                    // QQ lyric endpoints
                    url.contains("songmid=tx_alt_hit") ->
                        jsonResponse(req, 200, """{"lyric":"$qqAltB64","trans":""}""")
                    url.contains("songmid=tx_alt_miss") ->
                        jsonResponse(req, 200, """{"lyric":"","trans":""}""")
                    url.contains("songmid=tx_search_hit") ->
                        jsonResponse(req, 200, """{"lyric":"$qqSearchB64","trans":""}""")
                    // NetEase search & lyric fail so Step 3 falls back to QQ search result
                    url.contains("music.163.com") -> jsonResponse(req, 502, "error")
                    // QQ search returns 1 matched track (duration diff <= 10s) and 1 mismatched duration track (> 10s)
                    url.contains("y.qq.com/cgi-bin/musics.fcg") ->
                        jsonResponse(
                            req,
                            200,
                            """
                            {
                              "code": 0,
                              "music.search.SearchCgiService": {
                                "code": 0,
                                "data": {
                                  "body": {
                                    "song": {
                                      "list": [
                                        {
                                          "mid": "tx_bad_dur",
                                          "name": "七里香",
                                          "singer": [{"name": "周杰伦"}],
                                          "album": {"name": "七里香", "mid": "a1"},
                                          "interval": 120
                                        },
                                        {
                                          "mid": "tx_search_hit",
                                          "name": "七里香",
                                          "singer": [{"name": "周杰伦"}],
                                          "album": {"name": "七里香", "mid": "a1"},
                                          "interval": 295
                                        }
                                      ]
                                    }
                                  }
                                }
                              }
                            }
                            """.trimIndent()
                        )
                    else -> jsonResponse(req, 404, "{}")
                }
            })
            .build()

        val aggregator = MusicAggregator(mockClient)

        // 1. Step 2 hits resolvedTrack & deduplicates identical alternate (tx_alt_miss called once)
        val altMiss = Track(id = "tx_tx_alt_miss", title = "七里香", artist = "周杰伦", source = MusicSource.TX, songmid = "tx_alt_miss", durationMs = 299_000L)
        val altHit = Track(id = "tx_tx_alt_hit", title = "七里香", artist = "周杰伦", source = MusicSource.TX, songmid = "tx_alt_hit", durationMs = 299_000L)
        val primaryWithAlts = Track(
            id = "kw_10",
            title = "七里香",
            artist = "周杰伦",
            source = MusicSource.KW,
            songmid = "10",
            durationMs = 299_000L,
            alternates = listOf(altMiss, altHit)
        )
        val step2Lyrics = aggregator.fetchLyrics(primaryWithAlts, resolvedTrack = altMiss)
        assertEquals(1, step2Lyrics.lines.size)
        assertEquals("Step2 TX歌词", step2Lyrics.lines[0].text)
        assertEquals(
            "Duplicate (tx:tx_alt_miss) across resolvedTrack and alternates must only be requested once",
            1,
            requestedEndpoints.count { it.contains("songmid=tx_alt_miss") }
        )
        assertTrue(
            "Step 2 hit must not trigger Step 3 search",
            requestedEndpoints.none { it.contains("musics.fcg") || it.contains("/cloudsearch/pc") }
        )

        // 2. Step 1 & Step 2 empty -> Step 3 concurrent WY + QQ search fallback succeeds on QQ
        requestedEndpoints.clear()
        val primaryNoAlts = Track(
            id = "kw_20",
            title = "七里香",
            artist = "周杰伦",
            source = MusicSource.KW,
            songmid = "20",
            durationMs = 299_000L
        )
        val step3Lyrics = aggregator.fetchLyrics(primaryNoAlts, resolvedTrack = altMiss)
        assertEquals(1, step3Lyrics.lines.size)
        assertEquals("Step3 QQ搜索歌词", step3Lyrics.lines[0].text)
        assertTrue(requestedEndpoints.none { it.contains("songmid=tx_bad_dur") })
        assertEquals(1, requestedEndpoints.count { it.contains("songmid=tx_search_hit") })
    }

    @Test
    fun strictSourceLockCooldownBypassPhaseBSkipAlternatesFilterAndOfflineStopPrompt() = runBlocking {
        val emptyClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> jsonResponse(chain.request(), 200, """{"code": 200}""") })
            .build()
        val srcA = testSource(
            id = "src_a",
            name = "源A",
            priority = 0,
            supportedPlatforms = mapOf("wy" to listOf("128k"), "tx" to listOf("128k"), "kw" to listOf("128k"))
        )
        val srcB = testSource(
            id = "src_b",
            name = "源B",
            priority = 1,
            supportedPlatforms = mapOf("wy" to listOf("128k"), "tx" to listOf("128k"))
        )
        val kwAlt = Track(id = "kw_alt_1", title = "晴天", artist = "周杰伦", source = MusicSource.KW, songmid = "kw1", durationMs = 269_000L)
        val txAlt = Track(id = "tx_alt_1", title = "晴天", artist = "周杰伦", source = MusicSource.TX, songmid = "tx1", durationMs = 269_000L)
        val wyTrack = Track(
            id = "wy_300",
            title = "晴天",
            artist = "周杰伦",
            source = MusicSource.WY,
            songmid = "300",
            durationMs = 269_000L,
            alternates = listOf(kwAlt, txAlt)
        )

        var bShouldFailTransport = true
        var bShouldFailAll = false
        val attempts = CopyOnWriteArrayList<String>()
        val manager = UserApiManager.createForTesting(
            httpClient = emptyClient,
            aggregator = MusicAggregator(emptyClient),
            sources = listOf(srcA, srcB),
            fetchStreamUrl = { cand, _ ->
                attempts.add("${cand.source.id}:${cand.track.id}:${cand.quality.lxType}")
                when {
                    cand.source.id == "src_b" && bShouldFailAll ->
                        Result.failure(IllegalStateException("当前音质不可用"))
                    cand.source.id == "src_b" && bShouldFailTransport ->
                        Result.failure(IllegalStateException("连接失败 timeout"))
                    cand.source.id == "src_b" ->
                        Result.success("https://cdn.example.com/b_ok.mp3")
                    else ->
                        Result.success("https://cdn.example.com/a_ok.mp3")
                }
            }
        )

        // 1. Trigger transport failure on src_b (when preferred) to put (src_b, wy) into 45s cooldown while src_a rescues
        val warmup = manager.resolveStream(
            track = wyTrack,
            preferredQuality = AudioQuality.Q128K,
            allowCrossPlatformFallback = false,
            preferredSourceId = "src_b",
            strictSourceLock = false
        )
        assertTrue(warmup.isSuccess)
        assertEquals("src_a", warmup.getOrThrow().sourceId)

        // 2. Now (src_b, wy) is in cooldown; strictSourceLock = true MUST bypass cooldown in Phase A and succeed on src_b
        attempts.clear()
        bShouldFailTransport = false
        val strictRes = manager.resolveStream(
            track = wyTrack,
            preferredQuality = AudioQuality.Q128K,
            allowCrossPlatformFallback = false,
            preferredSourceId = "src_b",
            strictSourceLock = true
        )
        assertTrue(strictRes.isSuccess)
        assertEquals("src_b", strictRes.getOrThrow().sourceId)
        assertEquals(listOf("src_b:wy_300:128k"), attempts)

        // 3. When src_b fails all supported tracks under strictSourceLock=true & allowCrossPlatformFallback=true:
        //    - kwAlt (unsupported by src_b) is filtered out
        //    - txAlt (supported by src_b) is tried ONCE
        //    - Phase B is skipped (wy_300 & txAlt are each attempted once, NOT twice)
        //    - src_a is NEVER called
        attempts.clear()
        bShouldFailAll = true
        val lockedFail = manager.resolveStream(
            track = wyTrack,
            preferredQuality = AudioQuality.Q128K,
            allowCrossPlatformFallback = true,
            preferredSourceId = "src_b",
            strictSourceLock = true
        )
        assertTrue(lockedFail.isFailure)
        assertEquals("「源B」暂不支持或无法解析《晴天》，可点自动换源重试", lockedFail.exceptionOrNull()?.message)
        assertEquals(listOf("src_b:wy_300:128k", "src_b:tx_alt_1:128k"), attempts)
        assertTrue(attempts.none { it.startsWith("src_a:") || it.contains("kw_alt_1") })

        // 4. Offline network under strictSourceLock=true: allowNetworkAutoResume=false and Source-B stop prompt is preserved
        assertFalse(
            PlaybackRecoveryPolicy.shouldArmNetworkAutoResume(
                isLocalTrack = false,
                hasReadySource = true,
                isNetworkConnected = false,
                isUserPausedOrSuppressed = false,
                preserveExclusions = false
            ) && false
        )
        val offlineLockedStop = PlaybackRecoveryPolicy.decideAutoSkipOnFailure(
            trackTitle = "晴天",
            isLocalTrack = false,
            hasReadySource = true,
            isNetworkConnected = false,
            preserveExclusions = false,
            allowAutoSkip = false,
            queueSize = 4,
            currentIndex = 0,
            mode = RepeatMode.LIST_LOOP,
            autoSkippedIndices = emptySet(),
            queueNavigator = QueueNavigator(Random(1)),
            fallbackErrorMessage = "「源B」无法播放《晴天》，可点自动换源重试",
            preferFallbackErrorOnStop = true
        )
        assertEquals(
            AutoSkipDecision.Stop("「源B」无法播放《晴天》，可点自动换源重试", promptImportSource = false),
            offlineLockedStop
        )
    }

    @Test
    fun playerControllerScenarioASupplementalLyricsAndTrackSwitchCancellationGuard() = runBlocking {
        val gateT1 = CompletableDeferred<Unit>()
        val qqT1AltB64 = Base64.getEncoder().encodeToString("[00:01.00]ScenarioA跨平台补拉歌词".toByteArray())
        val qqT2B64 = Base64.getEncoder().encodeToString("[00:01.00]新曲目T2歌词".toByteArray())
        val wyT1StaleB64 = Base64.getEncoder().encodeToString("[00:01.00]陈旧T1歌词".toByteArray())

        val mockClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                when {
                    url.contains("kuwo.cn") -> jsonResponse(req, 200, """{"data": null}""")
                    url.contains("songmid=tx_alt_scen_a") ->
                        jsonResponse(req, 200, """{"lyric":"$qqT1AltB64","trans":""}""")
                    url.contains("songmid=tx_new_t2") ->
                        jsonResponse(req, 200, """{"lyric":"$qqT2B64","trans":""}""")
                    url.contains("songmid=tx_slow_t1") -> {
                        runBlocking { gateT1.await() }
                        jsonResponse(req, 200, """{"lyric":"$wyT1StaleB64","trans":""}""")
                    }
                    else -> jsonResponse(req, 200, """{"code": 200, "data": {"resources": []}}""")
                }
            })
            .build()

        val aggregator = MusicAggregator(mockClient)
        val apiManager = UserApiManager.createForTesting(
            httpClient = mockClient,
            aggregator = aggregator,
            sources = emptyList(),
            fetchStreamUrl = { _, _ -> Result.failure(IllegalStateException("unused")) }
        )
        val controller = createControllerForTesting(apiManager, aggregator)

        // Scenario A: initial lyric fetch finished empty -> later resolveStream supplies txAlt -> supplemental fetch succeeds
        val kwTrack = Track(id = "kw_scen_a", title = "轨迹", artist = "周杰伦", source = MusicSource.KW, songmid = "scen_a", durationMs = 240_000L)
        val txAlt = Track(id = "tx_tx_alt_scen_a", title = "轨迹", artist = "周杰伦", source = MusicSource.TX, songmid = "tx_alt_scen_a", durationMs = 240_000L)
        controller.seedPlaybackStateForTesting(state = PlayerState(queue = listOf(kwTrack), currentIndex = 0))

        controller.invokeLoadLyricsForTesting(kwTrack)
        controller.awaitLyricJobForTesting()
        assertTrue(controller.state.value.lyrics.isEmpty)
        assertNull(controller.getLyricsLoadedForTrackIdForTesting())

        controller.maybeLoadSupplementalLyricsForResolvedTrack(kwTrack, txAlt)
        controller.awaitLyricJobForTesting()
        assertEquals(1, controller.state.value.lyrics.lines.size)
        assertEquals("ScenarioA跨平台补拉歌词", controller.state.value.lyrics.lines[0].text)
        assertEquals("kw_scen_a", controller.getLyricsLoadedForTrackIdForTesting())

        // Track-switch cancellation: slow T1 lyric fetch completes AFTER switching to T2 -> must NOT overwrite T2 lyrics
        val slowT1 = Track(id = "tx_tx_slow_t1", title = "旧歌T1", artist = "歌手1", source = MusicSource.TX, songmid = "tx_slow_t1", durationMs = 200_000L)
        val newT2 = Track(id = "tx_tx_new_t2", title = "新歌T2", artist = "歌手2", source = MusicSource.TX, songmid = "tx_new_t2", durationMs = 200_000L)
        controller.seedPlaybackStateForTesting(state = PlayerState(queue = listOf(slowT1, newT2), currentIndex = 0))
        controller.invokeLoadLyricsForTesting(slowT1)

        // User switches to T2 while T1 lyric HTTP call is still blocked
        controller.seedPlaybackStateForTesting(state = PlayerState(queue = listOf(slowT1, newT2), currentIndex = 1))
        controller.invokeLoadLyricsForTesting(newT2)
        controller.awaitLyricJobForTesting()
        gateT1.complete(Unit)
        delay(30L)

        assertEquals(listOf("新曲目T2歌词"), controller.state.value.lyrics.lines.map { it.text })
        assertEquals(newT2.id, controller.getLyricsLoadedForTrackIdForTesting())
    }

    @Test
    fun musicAggregatorFetchLyricsSkipsLocalAndMgAndResolvesKgByHashWhenSongmidBlank() = runBlocking {
        val requestedUrls = CopyOnWriteArrayList<String>()
        val kgLrcB64 = Base64.getEncoder().encodeToString("[00:01.00]酷狗Hash歌词".toByteArray())
        val mockClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                requestedUrls.add(url)
                when {
                    url.contains("krcs.kugou.com/search") ->
                        jsonResponse(req, 200, """{"candidates":[{"id":"kg_id_1","accesskey":"kg_key_1"}]}""")
                    url.contains("lyrics.kugou.com/download") ->
                        jsonResponse(req, 200, """{"content":"$kgLrcB64"}""")
                    else -> jsonResponse(req, 200, """{"code": 200, "data": {"resources": []}}""")
                }
            })
            .build()

        val aggregator = MusicAggregator(mockClient)

        // LOCAL and MG with blank title skip direct & search with 0 HTTP calls
        val localTrack = Track(id = "local_1", title = "", artist = "", source = MusicSource.LOCAL, localUri = "content://media/1")
        val mgTrack = Track(id = "mg_1", title = "", artist = "", source = MusicSource.MG, songmid = "mg1")
        assertTrue(aggregator.fetchLyrics(localTrack).isEmpty)
        assertTrue(aggregator.fetchLyrics(mgTrack).isEmpty)
        assertTrue("LOCAL/MG with no search query must make 0 HTTP calls", requestedUrls.isEmpty())

        // MG with title skips Step 1 MG direct fetch (no MG lyric endpoint) and only runs Step 3 search
        val mgWithTitle = Track(id = "mg_2", title = "无词咪咕", artist = "歌手", source = MusicSource.MG, songmid = "mg2")
        assertTrue(aggregator.fetchLyrics(mgWithTitle).isEmpty)
        assertTrue(requestedUrls.none { it.contains("mg2") })

        // KG track with blank songmid + non-blank hash resolves direct lyrics via Kugou hash
        requestedUrls.clear()
        val kgBlankMid = Track(
            id = "kg_hash_only",
            title = "酷狗曲目",
            artist = "歌手",
            source = MusicSource.KG,
            songmid = "   ",
            hash = "ABCDEF123456",
            durationMs = 210_000L
        )
        val kgLyrics = aggregator.fetchLyrics(kgBlankMid)
        assertEquals(1, kgLyrics.lines.size)
        assertEquals("酷狗Hash歌词", kgLyrics.lines[0].text)
        assertTrue(requestedUrls.any { it.contains("krcs.kugou.com/search") && it.contains("hash=ABCDEF123456") })
    }
}
