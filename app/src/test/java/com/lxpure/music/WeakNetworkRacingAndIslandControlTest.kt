package com.lxpure.music

import android.app.Application
import androidx.media3.common.C
import androidx.media3.common.FlagSet
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import coil.ImageLoader
import com.lxpure.music.core.download.DownloadManager
import com.lxpure.music.core.musicsdk.MusicAggregator
import com.lxpure.music.core.network.EffectiveQualityDecision
import com.lxpure.music.core.network.NetworkQualityAdvisor
import com.lxpure.music.core.player.AutoSkipDecision
import com.lxpure.music.core.player.CoilBitmapLoader
import com.lxpure.music.core.player.FastFailLoadErrorHandlingPolicy
import com.lxpure.music.core.player.MediaCacheManager
import com.lxpure.music.core.player.PlaybackErrorKind
import com.lxpure.music.core.player.PlaybackForwardingPlayer
import com.lxpure.music.core.player.PlaybackRecoveryPolicy
import com.lxpure.music.core.player.PlaybackService
import com.lxpure.music.core.player.PlayerController
import com.lxpure.music.core.player.PlayerState
import com.lxpure.music.core.player.QueueNavigator
import com.lxpure.music.core.player.TransitionProjection
import com.lxpure.music.core.userapi.LxQuickJsRuntime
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.ConnectionPool
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * Permanent unit & regression tests for:
 * - R1: Weak-network multi-source racing timeouts, 3-state StreamProbeVerdict (PLAYABLE/TIMED_OUT/REJECTED),
 *       timedOutFallback retention, Phase B serial 8s retry without cascading-ban, early Phase B ordering,
 *       WeakNetworkResolveException, and anti-false-skip policy.
 * - R2: TransitionProjection on PlaybackForwardingPlayer + CommandOverridingPlayerListener suppression,
 *       atomic projection clearing on setMediaItem/pause/stop/clearMediaItems, and CoilBitmapLoader.
 */
class WeakNetworkRacingAndIslandControlTest {

    private fun testTrack(
        id: String = "wy_3001",
        title: String = "弱网测试曲",
        durationMs: Long = 240_000L
    ): Track = Track(
        id = id,
        title = title,
        artist = "测试歌手",
        album = "测试专辑",
        source = MusicSource.WY,
        songmid = id.removePrefix("wy_"),
        durationMs = durationMs
    )

    private fun testSource(
        id: String,
        priority: Int,
        qualities: List<String> = listOf("128k", "320k", "flac")
    ): UserApiSource = UserApiSource(
        id = id,
        name = "Source-$id",
        description = "",
        version = "1.0.0",
        author = "dev",
        homepage = "",
        script = "/* $id */",
        sourceUrl = null,
        enabled = true,
        priority = priority,
        status = UserApiRuntimeStatus.READY,
        supportedPlatforms = mapOf("wy" to qualities)
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateStub(clazz: Class<T>): T {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return allocateInstance.invoke(unsafe, clazz) as T
    }

    // =========================================================================
    // R1.1: Relaxed Weak-Network Timeouts & Probe Client Contract
    // =========================================================================

    @Test
    fun weakNetworkTimeoutConstantsAndProbeClientConfigMatchContract() {
        assertEquals(6_500L, UserApiManager.SCRIPT_URL_TIMEOUT_MS)
        assertEquals(8_000L, UserApiManager.PHASE_B_SCRIPT_URL_TIMEOUT_MS)
        assertEquals(3_800L, UserApiManager.STREAM_PROBE_TIMEOUT_MS)
        assertEquals(22_000L, UserApiManager.RESOLVE_TOTAL_BUDGET_MS)
        assertEquals(15_000L, UserApiManager.TIMEOUT_COOLDOWN_MS)
        assertEquals(600L, UserApiManager.INITIAL_PRIMARY_GRACE_MS)

        val sharedPool = ConnectionPool(6, 2, TimeUnit.MINUTES)
        val streamClient = OkHttpClient.Builder().connectionPool(sharedPool).build()
        val probeClient = UserApiManager.createProbeClient(streamClient)

        assertSame(sharedPool, probeClient.connectionPool)
        assertEquals(UserApiManager.STREAM_PROBE_TIMEOUT_MS.toInt(), probeClient.connectTimeoutMillis)
        assertEquals(UserApiManager.STREAM_PROBE_TIMEOUT_MS.toInt(), probeClient.readTimeoutMillis)
        assertEquals((UserApiManager.STREAM_PROBE_TIMEOUT_MS + 400L).toInt(), probeClient.callTimeoutMillis)

        assertTrue(UserApiManager.isTransientTimeoutFailure("请求超时"))
        assertTrue(UserApiManager.isTransientTimeoutFailure("Read timed out"))
        assertTrue(UserApiManager.isTransientTimeoutFailure("socket timeout"))
        assertFalse(UserApiManager.isTransientTimeoutFailure("无版权"))
        assertFalse(UserApiManager.isTransientTimeoutFailure("脚本运行异常"))
        assertFalse(UserApiManager.isTransientTimeoutFailure("无法连接服务器"))
    }

    // =========================================================================
    // R1.2: Three-State StreamProbeVerdict (PLAYABLE / TIMED_OUT / REJECTED)
    // =========================================================================

    @Test
    fun streamProbeVerdictDistinguishesPlayableRejectedAndTimedOutUsingRealHttpServer() = runBlocking {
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
                        val out = s.getOutputStream()
                        when {
                            requestLine.contains("/playable.mp3") -> {
                                val body = ByteArray(128) { 0x55 }
                                val headers = "HTTP/1.1 206 Partial Content\r\n" +
                                    "Content-Type: audio/mpeg\r\n" +
                                    "Content-Range: bytes 0-127/4800000\r\n" +
                                    "Content-Length: ${body.size}\r\n" +
                                    "Connection: close\r\n\r\n"
                                out.write(headers.toByteArray())
                                out.write(body)
                                out.flush()
                            }
                            requestLine.contains("/forbidden.mp3") -> {
                                val headers = "HTTP/1.1 403 Forbidden\r\n" +
                                    "Content-Length: 0\r\n" +
                                    "Connection: close\r\n\r\n"
                                out.write(headers.toByteArray())
                                out.flush()
                            }
                            requestLine.contains("/notfound.mp3") -> {
                                val headers = "HTTP/1.1 404 Not Found\r\n" +
                                    "Content-Length: 0\r\n" +
                                    "Connection: close\r\n\r\n"
                                out.write(headers.toByteArray())
                                out.flush()
                            }
                            requestLine.contains("/html.mp3") -> {
                                val body = "<html><body>Access Denied</body></html>".toByteArray()
                                val headers = "HTTP/1.1 200 OK\r\n" +
                                    "Content-Type: text/html\r\n" +
                                    "Content-Length: ${body.size}\r\n" +
                                    "Connection: close\r\n\r\n"
                                out.write(headers.toByteArray())
                                out.write(body)
                                out.flush()
                            }
                            requestLine.contains("/preview30s.mp3") -> {
                                val body = ByteArray(128) { 0x55 }
                                // 480 KB for a 240s track is well below 5500 B/s floor -> Layer 1 preview reject
                                val headers = "HTTP/1.1 206 Partial Content\r\n" +
                                    "Content-Type: audio/mpeg\r\n" +
                                    "Content-Range: bytes 0-127/480000\r\n" +
                                    "Content-Length: ${body.size}\r\n" +
                                    "Connection: close\r\n\r\n"
                                out.write(headers.toByteArray())
                                out.write(body)
                                out.flush()
                            }
                            requestLine.contains("/hang-headers.mp3") -> {
                                runCatching { Thread.sleep(2_000L) }
                            }
                            requestLine.contains("/hang-body-valid.mp3") -> {
                                val headers = "HTTP/1.1 206 Partial Content\r\n" +
                                    "Content-Type: audio/mpeg\r\n" +
                                    "Content-Range: bytes 0-4095/5200000\r\n" +
                                    "Content-Length: 4096\r\n" +
                                    "Connection: close\r\n\r\n"
                                out.write(headers.toByteArray())
                                out.write(ByteArray(64) { 0x11 })
                                out.flush()
                                runCatching { Thread.sleep(2_000L) }
                            }
                            requestLine.contains("/hang-body-preview.mp3") -> {
                                val headers = "HTTP/1.1 206 Partial Content\r\n" +
                                    "Content-Type: audio/mpeg\r\n" +
                                    "Content-Range: bytes 0-4095/480000\r\n" +
                                    "Content-Length: 4096\r\n" +
                                    "Connection: close\r\n\r\n"
                                out.write(headers.toByteArray())
                                out.write(ByteArray(64) { 0x11 })
                                out.flush()
                                runCatching { Thread.sleep(2_000L) }
                            }
                            requestLine.contains("/hang-body-flac-preview.flac") -> {
                                // 3.5 MB total bytes passes byte-size floor, but leading 42-byte FLAC STREAMINFO
                                // reveals exact 30s VIP preview duration before socket stalls mid-4KB read.
                                val sampleRate = 44_100
                                val totalSamples = 44_100L * 30L
                                val flacPartial = ByteArray(64)
                                flacPartial[0] = 'f'.code.toByte()
                                flacPartial[1] = 'L'.code.toByte()
                                flacPartial[2] = 'a'.code.toByte()
                                flacPartial[3] = 'C'.code.toByte()
                                flacPartial[4] = 0x00 // blockType = 0 (STREAMINFO)
                                flacPartial[5] = 0x00
                                flacPartial[6] = 0x00
                                flacPartial[7] = 34   // blockLen = 34
                                flacPartial[18] = ((sampleRate ushr 12) and 0xFF).toByte()
                                flacPartial[19] = ((sampleRate ushr 4) and 0xFF).toByte()
                                flacPartial[20] = ((sampleRate and 0x0F) shl 4).toByte()
                                flacPartial[21] = ((totalSamples ushr 32) and 0x0FL).toByte()
                                flacPartial[22] = ((totalSamples ushr 24) and 0xFFL).toByte()
                                flacPartial[23] = ((totalSamples ushr 16) and 0xFFL).toByte()
                                flacPartial[24] = ((totalSamples ushr 8) and 0xFFL).toByte()
                                flacPartial[25] = (totalSamples and 0xFFL).toByte()

                                val headers = "HTTP/1.1 206 Partial Content\r\n" +
                                    "Content-Type: audio/flac\r\n" +
                                    "Content-Range: bytes 0-4095/3500000\r\n" +
                                    "Content-Length: 4096\r\n" +
                                    "Connection: close\r\n\r\n"
                                out.write(headers.toByteArray())
                                out.write(flacPartial)
                                out.flush()
                                runCatching { Thread.sleep(2_000L) }
                            }
                        }
                    }
                }
            }
        }

        val fastTimeoutClient = OkHttpClient.Builder()
            .connectTimeout(350, TimeUnit.MILLISECONDS)
            .readTimeout(350, TimeUnit.MILLISECONDS)
            .callTimeout(550, TimeUnit.MILLISECONDS)
            .build()

        try {
            val base = "http://127.0.0.1:${server.localPort}"
            val expectedDur = 240_000L

            assertEquals(
                UserApiManager.StreamProbeVerdict.PLAYABLE,
                UserApiManager.probePlayableAudioUrlWithClient(fastTimeoutClient, "$base/playable.mp3", expectedDur)
            )
            assertTrue(UserApiManager.verifyPlayableAudioUrlWithClient(fastTimeoutClient, "$base/playable.mp3", expectedDur))

            assertEquals(
                UserApiManager.StreamProbeVerdict.REJECTED,
                UserApiManager.probePlayableAudioUrlWithClient(fastTimeoutClient, "$base/forbidden.mp3", expectedDur)
            )
            assertEquals(
                UserApiManager.StreamProbeVerdict.REJECTED,
                UserApiManager.probePlayableAudioUrlWithClient(fastTimeoutClient, "$base/notfound.mp3", expectedDur)
            )
            assertEquals(
                UserApiManager.StreamProbeVerdict.REJECTED,
                UserApiManager.probePlayableAudioUrlWithClient(fastTimeoutClient, "$base/html.mp3", expectedDur)
            )
            assertEquals(
                UserApiManager.StreamProbeVerdict.REJECTED,
                UserApiManager.probePlayableAudioUrlWithClient(fastTimeoutClient, "$base/preview30s.mp3", expectedDur)
            )
            assertFalse(UserApiManager.verifyPlayableAudioUrlWithClient(fastTimeoutClient, "$base/preview30s.mp3", expectedDur))

            assertEquals(
                UserApiManager.StreamProbeVerdict.TIMED_OUT,
                UserApiManager.probePlayableAudioUrlWithClient(fastTimeoutClient, "$base/hang-headers.mp3", expectedDur)
            )
            assertFalse(UserApiManager.verifyPlayableAudioUrlWithClient(fastTimeoutClient, "$base/hang-headers.mp3", expectedDur))

            assertEquals(
                UserApiManager.StreamProbeVerdict.TIMED_OUT,
                UserApiManager.probePlayableAudioUrlWithClient(fastTimeoutClient, "$base/hang-body-valid.mp3", expectedDur)
            )
            assertEquals(
                UserApiManager.StreamProbeVerdict.REJECTED,
                UserApiManager.probePlayableAudioUrlWithClient(fastTimeoutClient, "$base/hang-body-preview.mp3", expectedDur)
            )
            assertEquals(
                UserApiManager.StreamProbeVerdict.REJECTED,
                UserApiManager.probePlayableAudioUrlWithClient(fastTimeoutClient, "$base/hang-body-flac-preview.flac", expectedDur)
            )
        } finally {
            runCatching { server.close() }
            serverThread.join(1_000L)
        }
    }

    // =========================================================================
    // R1.2 & R1.3: SourceRaceCoordinator timedOutFallback & Serial Phase B
    // =========================================================================

    @Test
    fun sourceRaceCoordinatorPlayableBeatsTimedOutAndTimedOutFallbackWinsWhenNoPlayableExists() = runBlocking {
        val track = testTrack()
        val srcA = testSource("src_a", priority = 0)
        val srcB = testSource("src_b", priority = 1)

        // 1. PLAYABLE beats TIMED_OUT in the same wave even when TIMED_OUT finishes earlier
        run {
            val coordinator = SourceRaceCoordinator(
                isMeteredNetwork = { false },
                isInCooldown = { false },
                markCooldown = { _, _ -> },
                clearCooldown = {},
                fetchStreamUrl = { cand, _ ->
                    Result.success("https://cdn.example.com/${cand.source.id}.flac")
                },
                probeStreamUrl = { url, _ ->
                    if (url.contains("src_a")) {
                        delay(15L)
                        UserApiManager.StreamProbeVerdict.TIMED_OUT
                    } else {
                        delay(70L)
                        UserApiManager.StreamProbeVerdict.PLAYABLE
                    }
                }
            )
            val resolved = coordinator.tryResolveQualityTiersOrdered(
                tracks = listOf(track),
                qualityChain = listOf(AudioQuality.FLAC),
                sources = listOf(srcA, srcB),
                switchedPlatform = false,
                prunedSourcePlatforms = ConcurrentHashMap.newKeySet(),
                prunedSourceTracks = ConcurrentHashMap.newKeySet(),
                trackMissCounts = ConcurrentHashMap(),
                includeCooling = false,
                initialSwitched = false,
                deadlineMs = System.currentTimeMillis() + 5_000L
            )
            assertNotNull(resolved)
            assertEquals("src_b", resolved!!.sourceId)
        }

        // 2. When all candidates in wave only TIMED_OUT on probe, timedOutFallback IS returned!
        run {
            val prunedTracks = ConcurrentHashMap.newKeySet<String>()
            val timeoutCount = AtomicInteger(0)
            val missCount = AtomicInteger(0)
            val coordinator = SourceRaceCoordinator(
                isMeteredNetwork = { false },
                isInCooldown = { false },
                markCooldown = { _, _ -> },
                clearCooldown = {},
                fetchStreamUrl = { cand, _ ->
                    Result.success("https://cdn.example.com/${cand.source.id}.flac")
                },
                probeStreamUrl = { _, _ -> UserApiManager.StreamProbeVerdict.TIMED_OUT }
            )
            val resolved = coordinator.tryResolveQualityTiersOrdered(
                tracks = listOf(track),
                qualityChain = listOf(AudioQuality.FLAC),
                sources = listOf(srcA, srcB),
                switchedPlatform = false,
                prunedSourcePlatforms = ConcurrentHashMap.newKeySet(),
                prunedSourceTracks = prunedTracks,
                trackMissCounts = ConcurrentHashMap(),
                includeCooling = false,
                initialSwitched = false,
                deadlineMs = System.currentTimeMillis() + 5_000L,
                timeoutOrNetworkFailureCount = timeoutCount,
                explicitResourceMissCount = missCount
            )
            assertNotNull("Probe TIMED_OUT fallback must be returned when no PLAYABLE candidate won", resolved)
            assertTrue(resolved!!.sourceId in setOf("src_a", "src_b"))
            assertTrue("Probe TIMED_OUT must not prune source tracks", prunedTracks.isEmpty())
            assertEquals(0, missCount.get())
            assertTrue(timeoutCount.get() >= 1)
        }

        // 3. When all candidates are REJECTED (403/HTML/30s preview), NEVER returned (null)
        run {
            val missCount = AtomicInteger(0)
            val coordinator = SourceRaceCoordinator(
                isMeteredNetwork = { false },
                isInCooldown = { false },
                markCooldown = { _, _ -> },
                clearCooldown = {},
                fetchStreamUrl = { cand, _ ->
                    Result.success("https://cdn.example.com/${cand.source.id}.mp3")
                },
                probeStreamUrl = { _, _ -> UserApiManager.StreamProbeVerdict.REJECTED }
            )
            val resolved = coordinator.tryResolveQualityTiersOrdered(
                tracks = listOf(track),
                qualityChain = listOf(AudioQuality.Q128K),
                sources = listOf(srcA, srcB),
                switchedPlatform = false,
                prunedSourcePlatforms = ConcurrentHashMap.newKeySet(),
                prunedSourceTracks = ConcurrentHashMap.newKeySet(),
                trackMissCounts = ConcurrentHashMap(),
                includeCooling = false,
                initialSwitched = false,
                deadlineMs = System.currentTimeMillis() + 5_000L,
                explicitResourceMissCount = missCount
            )
            assertNull("REJECTED URLs must NEVER be returned as fallback", resolved)
            assertEquals(2, missCount.get())
        }
    }

    @Test
    fun sourceRaceCoordinatorScriptTimeoutSurvivesToSerialPhaseBWhileHardRuntimeErrorPrunesSource() = runBlocking {
        val track = testTrack()
        val srcTimeoutA = testSource("timeout_a", priority = 0, qualities = listOf("128k"))
        val srcTimeoutB = testSource("timeout_b", priority = 1, qualities = listOf("128k"))
        val srcHardBroken = testSource("broken_c", priority = 2, qualities = listOf("128k"))

        val coolingKeys = ConcurrentHashMap.newKeySet<String>()
        val timeoutCooldownCalls = CopyOnWriteArrayList<String>()
        val hardCooldownCalls = CopyOnWriteArrayList<String>()
        val prunedPlatforms = ConcurrentHashMap.newKeySet<String>()
        val prunedTracks = ConcurrentHashMap.newKeySet<String>()
        val trackMissCounts = ConcurrentHashMap<String, AtomicInteger>()

        val inPhaseB = AtomicInteger(0)
        val activeInPhaseB = AtomicInteger(0)
        val maxConcurrentPhaseB = AtomicInteger(0)
        val phaseBBudgets = CopyOnWriteArrayList<Long>()
        val phaseBCalledSources = CopyOnWriteArrayList<String>()

        val coordinator = SourceRaceCoordinator(
            isMeteredNetwork = { false },
            isInCooldown = { key -> key in coolingKeys },
            markCooldown = { sid, plat ->
                val key = UserApiManager.sourcePlatformKey(sid, plat)
                coolingKeys.add(key)
                hardCooldownCalls.add(key)
            },
            markTimeoutCooldown = { sid, plat ->
                val key = UserApiManager.sourcePlatformKey(sid, plat)
                coolingKeys.add(key)
                timeoutCooldownCalls.add(key)
            },
            clearCooldown = { key -> coolingKeys.remove(key) },
            fetchStreamUrl = { cand, reqBudget ->
                if (inPhaseB.get() == 0) {
                    when (cand.source.id) {
                        "timeout_a", "timeout_b" -> Result.failure(IllegalStateException("请求超时"))
                        else -> Result.failure(IllegalStateException("脚本运行异常"))
                    }
                } else {
                    phaseBCalledSources.add(cand.source.id)
                    phaseBBudgets.add(reqBudget)
                    val concurrent = activeInPhaseB.incrementAndGet()
                    maxConcurrentPhaseB.accumulateAndGet(concurrent, ::maxOf)
                    try {
                        delay(40L)
                        if (cand.source.id == "timeout_b") {
                            Result.success("https://cdn.example.com/phase_b_ok.mp3")
                        } else {
                            Result.failure(IllegalStateException("timeout"))
                        }
                    } finally {
                        activeInPhaseB.decrementAndGet()
                    }
                }
            },
            probeStreamUrl = { _, _ -> UserApiManager.StreamProbeVerdict.PLAYABLE }
        )

        val deadline = System.currentTimeMillis() + 20_000L
        val phaseAResult = coordinator.tryResolveQualityTiersOrdered(
            tracks = listOf(track),
            qualityChain = listOf(AudioQuality.Q128K),
            sources = listOf(srcTimeoutA, srcTimeoutB, srcHardBroken),
            switchedPlatform = false,
            prunedSourcePlatforms = prunedPlatforms,
            prunedSourceTracks = prunedTracks,
            trackMissCounts = trackMissCounts,
            includeCooling = false,
            initialSwitched = false,
            deadlineMs = deadline
        )
        assertNull(phaseAResult)
        assertFalse(
            "Timeout source A must NOT be permanently pruned from Phase B",
            UserApiManager.sourcePlatformKey("timeout_a", "wy") in prunedPlatforms
        )
        assertFalse(
            "Timeout source B must NOT be permanently pruned from Phase B",
            UserApiManager.sourcePlatformKey("timeout_b", "wy") in prunedPlatforms
        )
        assertTrue(
            "Hard runtime error source MUST still be pruned from Phase B",
            UserApiManager.sourcePlatformKey("broken_c", "wy") in prunedPlatforms
        )
        assertTrue(UserApiManager.sourcePlatformKey("timeout_a", "wy") in timeoutCooldownCalls)
        assertTrue(UserApiManager.sourcePlatformKey("timeout_b", "wy") in timeoutCooldownCalls)
        assertTrue(UserApiManager.sourcePlatformKey("broken_c", "wy") in hardCooldownCalls)

        // Phase B: retries timeout_a -> timeout_b SERIALLY with 8s budget and skips pruned broken_c!
        inPhaseB.set(1)
        val phaseBResult = coordinator.tryResolveQualityTiersOrdered(
            tracks = listOf(track),
            qualityChain = listOf(AudioQuality.Q128K),
            sources = listOf(srcTimeoutA, srcTimeoutB, srcHardBroken),
            switchedPlatform = false,
            prunedSourcePlatforms = prunedPlatforms,
            prunedSourceTracks = prunedTracks,
            trackMissCounts = trackMissCounts,
            includeCooling = true,
            initialSwitched = false,
            deadlineMs = System.currentTimeMillis() + 20_000L
        )
        assertNotNull("Phase B must retry cooling timeout sources and succeed", phaseBResult)
        assertEquals("timeout_b", phaseBResult!!.sourceId)
        assertEquals(listOf("timeout_a", "timeout_b"), phaseBCalledSources)
        assertFalse("Pruned broken_c must never be invoked in Phase B", "broken_c" in phaseBCalledSources)
        assertEquals("Phase B must serialize requests (waveSize = 1)", 1, maxConcurrentPhaseB.get())
        assertTrue(
            "Phase B must grant PHASE_B_SCRIPT_URL_TIMEOUT_MS (8000ms) budget, got $phaseBBudgets",
            phaseBBudgets.all { it == UserApiManager.PHASE_B_SCRIPT_URL_TIMEOUT_MS }
        )
    }

    // =========================================================================
    // R1.3 & R1.4: UserApiManager Ordering, WeakNetworkResolveException & Anti-Skip
    // =========================================================================

    @Test
    fun resolveStreamRunsEarlyPhaseBBeforeSearchAndStopsWithoutAutoSkipOnAllTimeout() = runBlocking {
        val searchHits = AtomicInteger(0)
        val trackingHttpClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                searchHits.incrementAndGet()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"code":200}""".toResponseBody("application/json; charset=utf-8".toMediaType()))
                    .build()
            })
            .build()

        val track = testTrack()
        val src = UserApiSource(
            id = "src_main",
            name = "主力源",
            description = "",
            version = "1.0.0",
            author = "dev",
            homepage = "",
            script = "/* main */",
            sourceUrl = null,
            enabled = true,
            priority = 0,
            status = UserApiRuntimeStatus.READY,
            supportedPlatforms = mapOf(
                "wy" to listOf("128k"),
                "tx" to listOf("128k")
            )
        )

        // 1. Weak-network ordering: Phase A times out -> early Phase B retries original track BEFORE cross-platform search!
        val attemptCount = AtomicInteger(0)
        val earlyPhaseBManager = UserApiManager.createForTesting(
            httpClient = trackingHttpClient,
            aggregator = MusicAggregator(trackingHttpClient),
            sources = listOf(src),
            fetchStreamUrl = { _, _ ->
                if (attemptCount.incrementAndGet() == 1) {
                    Result.failure(IllegalStateException("请求超时"))
                } else {
                    Result.success("https://cdn.example.com/recovered_phase_b.mp3")
                }
            },
            probeStreamUrlWithDuration = { _, _ -> UserApiManager.StreamProbeVerdict.PLAYABLE }
        )
        val recovered = earlyPhaseBManager.resolveStream(
            track = track,
            preferredQuality = AudioQuality.Q128K,
            allowCrossPlatformFallback = true
        )
        assertTrue("Early Phase B retry should recover original track", recovered.isSuccess)
        assertEquals(2, attemptCount.get())
        assertEquals(
            "Cross-platform search must NOT run before early Phase B retry on pure weak-network timeout",
            0,
            searchHits.get()
        )

        // 2. All sources timing out across Phase A + Phase B -> returns WeakNetworkResolveException -> NO auto-skip!
        val allTimeoutManager = UserApiManager.createForTesting(
            httpClient = trackingHttpClient,
            aggregator = MusicAggregator(trackingHttpClient),
            sources = listOf(src),
            fetchStreamUrl = { _, _ -> Result.failure(IllegalStateException("请求超时")) }
        )
        val timeoutRes = allTimeoutManager.resolveStream(
            track = track,
            preferredQuality = AudioQuality.Q128K,
            allowCrossPlatformFallback = false
        )
        assertTrue(timeoutRes.isFailure)
        val timeoutErr = timeoutRes.exceptionOrNull()
        assertTrue(
            "All-timeout failure must throw WeakNetworkResolveException, got $timeoutErr",
            timeoutErr is UserApiManager.WeakNetworkResolveException
        )

        val nav = QueueNavigator(Random(7))
        val stopDecision = PlaybackRecoveryPolicy.decideAutoSkipOnFailure(
            trackTitle = track.title,
            isLocalTrack = false,
            hasReadySource = true,
            isNetworkConnected = true,
            preserveExclusions = false,
            queueSize = 5,
            currentIndex = 0,
            mode = RepeatMode.LIST_LOOP,
            autoSkippedIndices = emptySet(),
            queueNavigator = nav,
            fallbackErrorMessage = timeoutErr?.message,
            preferFallbackErrorOnStop = true,
            isTransientNetworkFailure = true
        )
        assertTrue("Weak-network timeout must Stop instead of auto-skipping", stopDecision is AutoSkipDecision.Stop)
        val stop = stopDecision as AutoSkipDecision.Stop
        assertFalse(stop.promptImportSource)
        assertTrue(stop.noticeMessage.contains("网络信号较弱"))

        // 3. Explicit miss / 404 / REJECTED -> NOT WeakNetworkResolveException -> STILL auto-skips (R3 preserved!)
        val explicitMissManager = UserApiManager.createForTesting(
            httpClient = trackingHttpClient,
            aggregator = MusicAggregator(trackingHttpClient),
            sources = listOf(src),
            fetchStreamUrl = { _, _ -> Result.failure(IllegalStateException("该歌曲暂无版权 404")) }
        )
        val missRes = explicitMissManager.resolveStream(
            track = track,
            preferredQuality = AudioQuality.Q128K,
            allowCrossPlatformFallback = false
        )
        assertTrue(missRes.isFailure)
        val missErr = missRes.exceptionOrNull()
        assertFalse(
            "Deterministic 404/copyright miss must NOT be WeakNetworkResolveException",
            missErr is UserApiManager.WeakNetworkResolveException
        )

        val skipDecision = PlaybackRecoveryPolicy.decideAutoSkipOnFailure(
            trackTitle = track.title,
            isLocalTrack = false,
            hasReadySource = true,
            isNetworkConnected = true,
            preserveExclusions = false,
            queueSize = 5,
            currentIndex = 0,
            mode = RepeatMode.LIST_LOOP,
            autoSkippedIndices = emptySet(),
            queueNavigator = nav,
            fallbackErrorMessage = missErr?.message,
            isTransientNetworkFailure = missErr is UserApiManager.WeakNetworkResolveException
        )
        assertEquals(
            AutoSkipDecision.SkipTo(1, "《${track.title}》暂无可用音源，已自动跳至下一首"),
            skipDecision
        )
    }

    // =========================================================================
    // R2: TransitionProjection on PlaybackForwardingPlayer & Listener Suppression
    // =========================================================================

    @Test
    fun transitionProjectionExposesTargetTrackSuppressesStaleCallbacksAndClearsAtomically() {
        val registeredOnBase = mutableListOf<Player.Listener>()
        val eventLog = CopyOnWriteArrayList<String>()
        val songA = MediaItem.Builder()
            .setMediaId("track_a")
            .setMediaMetadata(MediaMetadata.Builder().setTitle("Song A").setArtist("Artist A").build())
            .build()
        val songBTrack = Track(
            id = "track_b",
            title = "Song B",
            artist = "Artist B",
            album = "Album B",
            source = MusicSource.WY,
            durationMs = 240_000L
        )
        val songBProjection = PlaybackService.buildTransitionProjection(songBTrack, positionMs = 12_000L)
        val activeProjection = AtomicReference<TransitionProjection?>(songBProjection)

        val fakeBasePlayer = Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java)
        ) { _, method, args ->
            when (method.name) {
                "addListener" -> {
                    registeredOnBase.add(args!![0] as Player.Listener)
                    null
                }
                "removeListener" -> {
                    registeredOnBase.remove(args!![0] as Player.Listener)
                    null
                }
                "getCurrentMediaItem" -> songA
                "getMediaMetadata" -> songA.mediaMetadata
                "getPlaybackState" -> Player.STATE_READY
                "getPlayWhenReady" -> false
                "isPlaying" -> false
                "isLoading" -> false
                "getCurrentPosition", "getContentPosition", "getBufferedPosition" -> 99_000L
                "getDuration", "getContentDuration" -> 180_000L
                "getCurrentTimeline" -> Timeline.EMPTY
                "getCurrentMediaItemIndex", "getCurrentPeriodIndex" -> 1
                "getMediaItemCount" -> 2
                "getMediaItemAt" -> songA
                "setMediaItem", "setMediaItems", "clearMediaItems", "pause", "stop", "seekTo" -> {
                    eventLog.add("base.${method.name}:projected=${activeProjection.get() != null}")
                    null
                }
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    java.lang.Float.TYPE -> 1f
                    Player.Commands::class.java -> Player.Commands.EMPTY
                    else -> null
                }
            }
        } as Player

        var refreshCount = 0
        val forwarding = PlaybackForwardingPlayer(
            basePlayer = fakeBasePlayer,
            hasQueue = { true },
            canSkipPrevious = { true },
            canSkipNext = { true },
            onExternalPause = { eventLog.add("onExternalPause:projected=${activeProjection.get() != null}") },
            onNext = {},
            onPrevious = {},
            getTransitionProjection = { activeProjection.get() },
            onClearTransitionProjection = {
                eventLog.add("clearProjection")
                activeProjection.set(null)
            },
            onRefreshAfterProjectionCleared = {
                refreshCount++
                eventLog.add("refreshAfterClear")
            }
        )

        // 1. While projected, PlaybackForwardingPlayer exposes Song B in BUFFERING state with non-empty 1-window Timeline
        assertEquals("track_b", forwarding.currentMediaItem?.mediaId)
        assertEquals("Song B", forwarding.mediaMetadata.title?.toString())
        assertEquals("Artist B", forwarding.mediaMetadata.artist?.toString())
        assertEquals("Album B", forwarding.mediaMetadata.albumTitle?.toString())
        assertEquals(Player.STATE_BUFFERING, forwarding.playbackState)
        assertTrue(forwarding.playWhenReady)
        assertFalse(forwarding.isPlaying)
        assertTrue(forwarding.isLoading)
        assertEquals(12_000L, forwarding.currentPosition)
        assertEquals(12_000L, forwarding.contentPosition)
        assertEquals(12_000L, forwarding.bufferedPosition)
        assertEquals(240_000L, forwarding.duration)
        assertEquals(240_000L, forwarding.contentDuration)
        assertEquals(0, forwarding.currentMediaItemIndex)
        assertEquals(0, forwarding.currentPeriodIndex)
        assertEquals(1, forwarding.mediaItemCount)
        assertEquals("track_b", forwarding.getMediaItemAt(0).mediaId)
        assertNull(forwarding.playerError)
        assertEquals(Player.PLAYBACK_SUPPRESSION_REASON_NONE, forwarding.playbackSuppressionReason)
        assertFalse(forwarding.isPlayingAd)

        val projectedTimeline = forwarding.currentTimeline
        assertFalse("Projected timeline must be non-empty", projectedTimeline.isEmpty)
        assertEquals(1, projectedTimeline.windowCount)
        assertEquals(1, projectedTimeline.periodCount)
        val window = Timeline.Window()
        projectedTimeline.getWindow(0, window)
        assertEquals("track_b", window.mediaItem.mediaId)
        assertEquals(240_000L, window.durationMs)
        assertEquals(12_000L, window.defaultPositionMs)

        // Zero duration projects C.TIME_UNSET
        activeProjection.set(songBProjection.copy(durationMs = 0L))
        assertEquals(C.TIME_UNSET, forwarding.duration)
        activeProjection.set(songBProjection)

        // 2. While projected, stale underlying ExoPlayer callbacks are suppressed by CommandOverridingPlayerListener
        val receivedCallbacks = CopyOnWriteArrayList<String>()
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) { receivedCallbacks.add("onEvents") }
            override fun onTimelineChanged(timeline: Timeline, reason: Int) { receivedCallbacks.add("onTimelineChanged") }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { receivedCallbacks.add("onMediaItemTransition") }
            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) { receivedCallbacks.add("onMediaMetadataChanged") }
            override fun onPlaybackStateChanged(playbackState: Int) { receivedCallbacks.add("onPlaybackStateChanged:$playbackState") }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { receivedCallbacks.add("onPlayWhenReadyChanged:$playWhenReady") }
            override fun onIsPlayingChanged(isPlaying: Boolean) { receivedCallbacks.add("onIsPlayingChanged:$isPlaying") }
            override fun onIsLoadingChanged(isLoading: Boolean) { receivedCallbacks.add("onIsLoadingChanged:$isLoading") }
            override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                receivedCallbacks.add("onPlaybackSuppressionReasonChanged:$playbackSuppressionReason")
            }
            override fun onPlayerError(error: PlaybackException) { receivedCallbacks.add("onPlayerError") }
            override fun onPlayerErrorChanged(error: PlaybackException?) { receivedCallbacks.add("onPlayerErrorChanged") }
            @Deprecated("Deprecated in Java")
            override fun onPositionDiscontinuity(reason: Int) { receivedCallbacks.add("onPositionDiscontinuity:$reason") }
            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                receivedCallbacks.add("onPositionDiscontinuity3:$reason")
            }
        }
        forwarding.addListener(listener)
        val baseListener = registeredOnBase.single()
        val dummyEvents = Player.Events(FlagSet.Builder().build())
        val dummyError = allocateStub(PlaybackException::class.java)
        val dummyPos = Player.PositionInfo(null, 0, null, null, 0, 0L, 0L, -1, -1)

        baseListener.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        baseListener.onPlaybackStateChanged(Player.STATE_READY)
        baseListener.onIsPlayingChanged(false)
        baseListener.onIsLoadingChanged(false)
        baseListener.onTimelineChanged(Timeline.EMPTY, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
        baseListener.onMediaItemTransition(songA, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        baseListener.onMediaMetadataChanged(songA.mediaMetadata)
        baseListener.onPlaybackSuppressionReasonChanged(Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS)
        baseListener.onPlayerError(dummyError)
        baseListener.onPlayerErrorChanged(dummyError)
        @Suppress("DEPRECATION")
        baseListener.onPositionDiscontinuity(Player.DISCONTINUITY_REASON_SEEK)
        baseListener.onPositionDiscontinuity(dummyPos, dummyPos, Player.DISCONTINUITY_REASON_SEEK)
        baseListener.onEvents(fakeBasePlayer, dummyEvents)

        assertTrue(
            "Stale raw ExoPlayer callbacks must be suppressed while TransitionProjection is active, got $receivedCallbacks",
            receivedCallbacks.isEmpty()
        )

        // 2b. External seekTo(pos) and seekTo(idx, pos) while projected are safe no-ops preserving projection
        forwarding.seekTo(45_000L)
        forwarding.seekTo(0, 45_000L)
        assertNotNull("seekTo during TransitionProjection must preserve projection", activeProjection.get())
        assertTrue("seekTo during TransitionProjection must not hit underlying basePlayer", eventLog.isEmpty())

        // 3. setMediaItem clears projection atomically BEFORE delegating without triggering spurious refresh
        forwarding.setMediaItem(songBProjection.mediaItem)
        assertNull(activeProjection.get())
        assertEquals(0, refreshCount)
        assertEquals(listOf("clearProjection", "base.setMediaItem:projected=false"), eventLog)

        // Once projection is cleared, seekTo & callbacks pass through normally
        eventLog.clear()
        forwarding.seekTo(45_000L)
        forwarding.seekTo(1, 0L)
        assertEquals(listOf("base.seekTo:projected=false", "base.seekTo:projected=false"), eventLog)
        eventLog.clear()

        assertEquals("track_a", forwarding.currentMediaItem?.mediaId)
        baseListener.onPlaybackStateChanged(Player.STATE_READY)
        baseListener.onIsPlayingChanged(true)
        assertEquals(listOf("onPlaybackStateChanged:${Player.STATE_READY}", "onIsPlayingChanged:true"), receivedCallbacks)

        // 4. pause() clears projection BEFORE onExternalPause & basePlayer.pause() and refreshes session
        eventLog.clear()
        activeProjection.set(songBProjection)
        forwarding.pause()
        assertNull(activeProjection.get())
        assertEquals(1, refreshCount)
        assertEquals(
            listOf("clearProjection", "onExternalPause:projected=false", "base.pause:projected=false", "refreshAfterClear"),
            eventLog
        )

        // 5. stop() and clearMediaItems() clear projection atomically BEFORE delegating and refresh session
        eventLog.clear()
        activeProjection.set(songBProjection)
        forwarding.stop()
        assertNull(activeProjection.get())
        assertEquals(2, refreshCount)
        assertEquals(
            listOf("clearProjection", "base.stop:projected=false", "refreshAfterClear"),
            eventLog
        )

        eventLog.clear()
        activeProjection.set(songBProjection)
        forwarding.clearMediaItems()
        assertNull(activeProjection.get())
        assertEquals(3, refreshCount)
        assertEquals(
            listOf("clearProjection", "base.clearMediaItems:projected=false", "refreshAfterClear"),
            eventLog
        )

        // 6. CoilBitmapLoader MIME support
        val dummyLoader = Proxy.newProxyInstance(
            ImageLoader::class.java.classLoader,
            arrayOf(ImageLoader::class.java)
        ) { _, _, _ -> null } as ImageLoader
        val bitmapLoader = CoilBitmapLoader(allocateStub(Application::class.java), dummyLoader)
        try {
            assertTrue(bitmapLoader.supportsMimeType("image/jpeg"))
            assertTrue(bitmapLoader.supportsMimeType("image/png"))
            assertTrue(bitmapLoader.supportsMimeType("IMAGE/WEBP"))
            assertFalse(bitmapLoader.supportsMimeType("audio/mpeg"))
            assertFalse(bitmapLoader.supportsMimeType("text/html"))
        } finally {
            bitmapLoader.release()
        }
    }

    // =========================================================================
    // QA BLOCKER-1 Regression: Preloaded fast-next SEEK transition syncs READY/isPlaying
    // =========================================================================

    @Test
    fun preloadedFastNextSeekTransitionSyncsReadyPlayingStateAndAutoAdvanceEligibility() {
        val emptyClient = OkHttpClient.Builder().build()
        val aggregator = MusicAggregator(emptyClient)
        val userApiManager = UserApiManager.createForTesting(
            httpClient = emptyClient,
            aggregator = aggregator,
            sources = emptyList(),
            fetchStreamUrl = { _, _ -> Result.failure(IllegalStateException("unused")) }
        )
        val dummyImageLoader = Proxy.newProxyInstance(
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
        val controller = PlayerController.createForTesting(
            context = allocateStub(Application::class.java),
            imageLoader = dummyImageLoader,
            networkAdvisor = allocateStub(NetworkQualityAdvisor::class.java),
            mediaCacheManager = allocateStub(MediaCacheManager::class.java),
            settingsDataStore = allocateStub(SettingsDataStore::class.java),
            libraryRepository = allocateStub(LibraryRepository::class.java),
            playbackSessionStore = allocateStub(PlaybackSessionStore::class.java),
            userApiManager = userApiManager,
            musicAggregator = aggregator,
            downloadManager = allocateStub(DownloadManager::class.java),
            mainDispatcher = Dispatchers.Unconfined,
            settingsFlow = MutableStateFlow(AppSettings()),
            qualityDecisionOverride = { EffectiveQualityDecision(it.preferredQuality, downgradedForCellular = false) }
        )

        val songA = testTrack(id = "wy_a", title = "Song A", durationMs = 210_000L)
        val songB = testTrack(id = "wy_b", title = "Song B", durationMs = 200_000L)
        val songBMediaItem = MediaItem.Builder().setMediaId(songB.id).build()

        // Simulate state immediately after preloaded seekTo(1, 0L) when playerOnNextTrack was false
        controller.seedPlaybackStateForTesting(
            state = PlayerState(
                queue = listOf(songA, songB),
                currentIndex = 1,
                isPlaying = false,
                isBuffering = true,
                positionMs = 0L,
                durationMs = songB.durationMs,
                repeatMode = RepeatMode.LIST_LOOP
            ),
            hasEnteredReady = false
        )
        assertFalse(controller.hasEnteredReadyForActiveMediaForTesting())

        // Simulate ExoPlayer settling on pre-buffered Song B already in STATE_READY + isPlaying=true
        // WITHOUT re-emitting onPlaybackStateChanged or onIsPlayingChanged.
        val removedRanges = CopyOnWriteArrayList<Pair<Int, Int>>()
        val fakePlayer = Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getMediaItemCount" -> 2
                "getCurrentMediaItemIndex" -> 1
                "getCurrentMediaItem" -> songBMediaItem
                "removeMediaItems" -> {
                    removedRanges.add((args!![0] as Int) to (args[1] as Int))
                    null
                }
                "getDuration" -> 231_500L
                "getCurrentPosition" -> 120L
                "isPlaying" -> true
                "getPlayWhenReady" -> true
                "getPlaybackState" -> Player.STATE_READY
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    java.lang.Float.TYPE -> 1f
                    else -> null
                }
            }
        } as Player

        val handled = controller.handlePreloadedSeekMediaItemTransition(
            player = fakePlayer,
            mediaItem = songBMediaItem,
            reason = Player.MEDIA_ITEM_TRANSITION_REASON_SEEK
        )

        assertTrue("MEDIA_ITEM_TRANSITION_REASON_SEEK for active track must be handled", handled)
        assertEquals(listOf(0 to 1), removedRanges)
        assertTrue("isPlaying must sync to true even without onIsPlayingChanged", controller.state.value.isPlaying)
        assertFalse("isBuffering must clear to false", controller.state.value.isBuffering)
        assertEquals(231_500L, controller.state.value.durationMs)
        assertEquals(231_500L, controller.progress.value.durationMs)
        assertEquals(120L, controller.progress.value.positionMs)
        assertTrue(
            "hasEnteredReadyForActiveMedia must become true so end-of-track auto-advance works",
            controller.hasEnteredReadyForActiveMediaForTesting()
        )
        assertTrue(controller.willAutoAdvanceOnEnd())
    }

    // =========================================================================
    // QA BLOCKER-2 & Reviewer P0-2 Regression: preferredSourceId & strictSourceLock Timeout Break
    // =========================================================================

    @Test
    fun preferredSourceTimeoutHandsOffImmediatelyAndStrictSourceLockPerformsSingleRelaxed128kRetry() = runBlocking {
        val track = testTrack()
        val srcPref = testSource("src_pref", priority = 0, qualities = listOf("flac24bit", "flac", "320k", "128k"))
        val srcOther = testSource("src_other", priority = 1, qualities = listOf("flac24bit", "flac", "320k", "128k"))

        // 1. preferredSourceId != null, strictSourceLock = false: timeout on FLAC breaks preferred loop
        // immediately after 1 attempt and hands off to healthy otherSources (even when caller passes null timeout counter)
        run {
            val attempts = CopyOnWriteArrayList<String>()
            val coordinator = SourceRaceCoordinator(
                isMeteredNetwork = { false },
                isInCooldown = { false },
                markCooldown = { _, _ -> },
                clearCooldown = {},
                fetchStreamUrl = { cand, _ ->
                    attempts.add("${cand.source.id}:${cand.quality.lxType}")
                    if (cand.source.id == "src_pref") {
                        Result.failure(IllegalStateException("请求超时"))
                    } else {
                        Result.success("https://cdn.example.com/other_flac.flac")
                    }
                },
                probeStreamUrl = { _, _ -> UserApiManager.StreamProbeVerdict.PLAYABLE }
            )
            val res = coordinator.tryResolveTracks(
                tracks = listOf(track),
                preferredQuality = AudioQuality.FLAC,
                sources = listOf(srcPref, srcOther),
                switchedPlatform = false,
                preferredSourceId = "src_pref",
                prunedSourcePlatforms = ConcurrentHashMap.newKeySet(),
                prunedSourceTracks = ConcurrentHashMap.newKeySet(),
                trackMissCounts = ConcurrentHashMap(),
                includeCooling = false,
                deadlineMs = System.currentTimeMillis() + 20_000L,
                strictSourceLock = false,
                timeoutOrNetworkFailureCount = null
            )
            assertNotNull(res)
            assertEquals("src_other", res!!.sourceId)
            assertTrue(res.switchedSource)
            assertEquals(
                "Timed-out preferredSource must break after 1 tier instead of burning 320k/128k before handing off",
                listOf("src_pref:flac", "src_other:flac"),
                attempts
            )
        }

        // 2. strictSourceLock = true: timeout on FLAC skips intermediate 320k tier and runs at most 1 relaxed 8s retry on 128k
        run {
            val attempts = CopyOnWriteArrayList<Pair<String, Long>>()
            val coordinator = SourceRaceCoordinator(
                isMeteredNetwork = { false },
                isInCooldown = { false },
                markCooldown = { _, _ -> },
                clearCooldown = {},
                fetchStreamUrl = { cand, reqBudget ->
                    attempts.add("${cand.source.id}:${cand.quality.lxType}" to reqBudget)
                    if (cand.quality == AudioQuality.Q128K && reqBudget == UserApiManager.PHASE_B_SCRIPT_URL_TIMEOUT_MS) {
                        Result.success("https://cdn.example.com/locked_128k_retry.mp3")
                    } else {
                        Result.failure(IllegalStateException("请求超时"))
                    }
                },
                probeStreamUrl = { _, _ -> UserApiManager.StreamProbeVerdict.PLAYABLE }
            )
            val res = coordinator.tryResolveTracks(
                tracks = listOf(track),
                preferredQuality = AudioQuality.FLAC,
                sources = listOf(srcPref, srcOther),
                switchedPlatform = false,
                preferredSourceId = "src_pref",
                prunedSourcePlatforms = ConcurrentHashMap.newKeySet(),
                prunedSourceTracks = ConcurrentHashMap.newKeySet(),
                trackMissCounts = ConcurrentHashMap(),
                includeCooling = false,
                deadlineMs = System.currentTimeMillis() + 20_000L,
                strictSourceLock = true,
                timeoutOrNetworkFailureCount = null
            )
            assertNotNull("strictSourceLock relaxed 8s 128k retry should succeed", res)
            assertEquals("src_pref", res!!.sourceId)
            assertEquals(AudioQuality.Q128K, res.quality)
            assertEquals(
                listOf(
                    "src_pref:flac" to UserApiManager.SCRIPT_URL_TIMEOUT_MS,
                    "src_pref:128k" to UserApiManager.PHASE_B_SCRIPT_URL_TIMEOUT_MS
                ),
                attempts
            )
        }

        // 3. strictSourceLock = true when both initial FLAC and relaxed 8s 128k retry time out -> stops after exactly 2 attempts
        run {
            val attempts = CopyOnWriteArrayList<Pair<String, Long>>()
            val coordinator = SourceRaceCoordinator(
                isMeteredNetwork = { false },
                isInCooldown = { false },
                markCooldown = { _, _ -> },
                clearCooldown = {},
                fetchStreamUrl = { cand, reqBudget ->
                    attempts.add("${cand.source.id}:${cand.quality.lxType}" to reqBudget)
                    Result.failure(IllegalStateException("timeout"))
                },
                probeStreamUrl = { _, _ -> UserApiManager.StreamProbeVerdict.PLAYABLE }
            )
            val res = coordinator.tryResolveTracks(
                tracks = listOf(track),
                preferredQuality = AudioQuality.FLAC24,
                sources = listOf(srcPref, srcOther),
                switchedPlatform = false,
                preferredSourceId = "src_pref",
                prunedSourcePlatforms = ConcurrentHashMap.newKeySet(),
                prunedSourceTracks = ConcurrentHashMap.newKeySet(),
                trackMissCounts = ConcurrentHashMap(),
                includeCooling = false,
                deadlineMs = System.currentTimeMillis() + 20_000L,
                strictSourceLock = true,
                timeoutOrNetworkFailureCount = null
            )
            assertNull(res)
            assertEquals(
                listOf(
                    "src_pref:flac24bit" to UserApiManager.SCRIPT_URL_TIMEOUT_MS,
                    "src_pref:128k" to UserApiManager.PHASE_B_SCRIPT_URL_TIMEOUT_MS
                ),
                attempts
            )
        }
    }

    // =========================================================================
    // Real-Device Regression: Resolve-Wide timedOutFallback & Cloudflare 522 Fast-Fail
    // =========================================================================

    @Test
    fun waveZeroProbeTimeoutNeverShortCircuitsWaveOneOrLowerTierPlayableStream() = runBlocking {
        val track = testTrack()
        val src0 = testSource("src0", priority = 0, qualities = listOf("flac", "128k"))
        val src1 = testSource("src1", priority = 1, qualities = listOf("flac", "128k"))
        val src2 = testSource("src2", priority = 2, qualities = listOf("flac", "128k"))
        val src3 = testSource("src3", priority = 3, qualities = listOf("flac", "128k"))

        // 1. Wave 0 (src0, src1, src2) all return dead 522 URLs (probe TIMED_OUT),
        //    Wave 1 (src3) returns a healthy PLAYABLE URL -> MUST pick src3 (NOT short-circuit on Wave 0!)
        run {
            val emptyClient = OkHttpClient.Builder().build()
            val manager = UserApiManager.createForTesting(
                httpClient = emptyClient,
                aggregator = MusicAggregator(emptyClient),
                sources = listOf(src0, src1, src2, src3),
                fetchStreamUrl = { cand, _ ->
                    Result.success("https://cdn.example.com/${cand.source.id}_${cand.quality.lxType}.flac")
                },
                probeStreamUrlWithDuration = { url, _ ->
                    if (url.contains("src3")) {
                        UserApiManager.StreamProbeVerdict.PLAYABLE
                    } else {
                        UserApiManager.StreamProbeVerdict.TIMED_OUT
                    }
                }
            )
            val res = manager.resolveStream(
                track = track,
                preferredQuality = AudioQuality.FLAC,
                allowCrossPlatformFallback = false
            )
            assertTrue(res.isSuccess)
            val resolved = res.getOrThrow()
            assertEquals("Wave 1 healthy PLAYABLE source must beat Wave 0 probe TIMED_OUT", "src3", resolved.sourceId)
            assertFalse("Verified PLAYABLE winner must have isUnverifiedProbeFallback=false", resolved.isUnverifiedProbeFallback)
        }

        // 2. Wave 0 src0 returns probe TIMED_OUT on FLAC, src1 misses FLAC but returns PLAYABLE on 128k ->
        //    src0 is placed in short timeout cooldown (not re-probed on 128k) and src1 128k PLAYABLE wins!
        run {
            val probedUrls = CopyOnWriteArrayList<String>()
            val emptyClient = OkHttpClient.Builder().build()
            val manager = UserApiManager.createForTesting(
                httpClient = emptyClient,
                aggregator = MusicAggregator(emptyClient),
                sources = listOf(src0, src1),
                fetchStreamUrl = { cand, _ ->
                    when {
                        cand.source.id == "src0" ->
                            Result.success("https://cdn522.example.com/src0_${cand.quality.lxType}.mp3")
                        cand.source.id == "src1" && cand.quality == AudioQuality.FLAC ->
                            Result.failure(IllegalStateException("无损暂不可用"))
                        else ->
                            Result.success("https://healthy.example.com/src1_128k.mp3")
                    }
                },
                probeStreamUrlWithDuration = { url, _ ->
                    probedUrls.add(url)
                    if (url.contains("healthy.example.com")) {
                        UserApiManager.StreamProbeVerdict.PLAYABLE
                    } else {
                        UserApiManager.StreamProbeVerdict.TIMED_OUT
                    }
                }
            )
            val res = manager.resolveStream(
                track = track,
                preferredQuality = AudioQuality.FLAC,
                allowCrossPlatformFallback = false
            )
            assertTrue(res.isSuccess)
            val resolved = res.getOrThrow()
            assertEquals("Lower-tier PLAYABLE source must beat FLAC probe TIMED_OUT", "src1", resolved.sourceId)
            assertEquals(AudioQuality.Q128K, resolved.quality)
            assertFalse(resolved.isUnverifiedProbeFallback)
            assertFalse(
                "Timed-out src0 must be placed in short cooldown so Phase A does not waste 3.8s re-probing src0 on 128k",
                probedUrls.any { it.contains("src0_128k") }
            )
        }
    }

    @Test
    fun allHealthySourcesProbeTimeoutReturnsResolveWideUnverifiedFallbackWithoutDynamicSearch() = runBlocking {
        val searchHits = AtomicInteger(0)
        val trackingClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                searchHits.incrementAndGet()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"code":200}""".toResponseBody("application/json; charset=utf-8".toMediaType()))
                    .build()
            })
            .build()

        val track = testTrack()
        val sources = (0..3).map { idx ->
            UserApiSource(
                id = "src_$idx",
                name = "Source-$idx",
                description = "",
                version = "1.0.0",
                author = "dev",
                homepage = "",
                script = "/* $idx */",
                sourceUrl = null,
                enabled = true,
                priority = idx,
                status = UserApiRuntimeStatus.READY,
                supportedPlatforms = mapOf("wy" to listOf("flac", "128k"), "tx" to listOf("128k"))
            )
        }
        val probedSources = CopyOnWriteArrayList<String>()
        val manager = UserApiManager.createForTesting(
            httpClient = trackingClient,
            aggregator = MusicAggregator(trackingClient),
            sources = sources,
            fetchStreamUrl = { cand, _ ->
                Result.success("https://slow.example.com/${cand.source.id}.flac")
            },
            probeStreamUrlWithDuration = { url, _ ->
                probedSources.add(url)
                UserApiManager.StreamProbeVerdict.TIMED_OUT
            }
        )

        val res = manager.resolveStream(
            track = track,
            preferredQuality = AudioQuality.FLAC,
            allowCrossPlatformFallback = true
        )
        assertTrue("Resolve-wide timedOutFallback must succeed when all healthy sources only timed out on probe", res.isSuccess)
        val resolved = res.getOrThrow()
        assertTrue("Fallback must be flagged isUnverifiedProbeFallback=true", resolved.isUnverifiedProbeFallback)
        assertTrue("All 4 healthy sources across Wave 0 + Wave 1 must have been tried before fallback", probedSources.size >= 4)
        assertEquals("Should return Phase A timedOutFallback immediately without wasting budget on dynamic search", 0, searchHits.get())
    }

    @Test
    fun cloudflare52xHttpCodesFailFastAndUnverifiedFallbackStartupRecoveryExcludesDeadSource() {
        val policy = FastFailLoadErrorHandlingPolicy()
        val dummySpec = allocateStub(DataSpec::class.java)

        fun errorInfo(code: Int): LoadErrorHandlingPolicy.LoadErrorInfo {
            val ex = HttpDataSource.InvalidResponseCodeException(
                code,
                "HTTP $code",
                null,
                emptyMap(),
                dummySpec,
                ByteArray(0)
            )
            return LoadErrorHandlingPolicy.LoadErrorInfo(
                LoadEventInfo(1L, dummySpec, 0L),
                MediaLoadData(C.DATA_TYPE_MEDIA),
                ex,
                1
            )
        }

        for (code in listOf(520, 521, 522, 523, 524)) {
            val info = errorInfo(code)
            assertTrue("Cloudflare HTTP $code must be non-retryable", FastFailLoadErrorHandlingPolicy.isNonRetryableLoadException(info.exception))
            assertEquals("Cloudflare HTTP $code must abort immediately with TIME_UNSET", C.TIME_UNSET, policy.getRetryDelayMsFor(info))
        }
        // Standard 503 remains retryable for transient load spikes
        assertEquals(500L, policy.getRetryDelayMsFor(errorInfo(503)))

        // Startup failure on an unverified probe fallback maps to STREAM_OR_SOURCE_BROKEN,
        // which immediately excludes the dead source instead of retrying it.
        val plan = PlaybackRecoveryPolicy.decideRecovery(
            kind = PlaybackErrorKind.STREAM_OR_SOURCE_BROKEN,
            retryAttemptIndex = 0,
            primaryTrackId = "wy_3001",
            resolvedTrackId = "wy_3001",
            wasReady = false
        )
        assertTrue(plan.excludeCurrentSource)
        assertFalse(plan.preferSameSourceFirst)
        assertTrue(plan.evictStreamCache)
    }

    // =========================================================================
    // Real-Device 10-Source Replay Regression: Sliding-Window Concurrency,
    // 1st-Timeout Lower-Tier Eligibility, and SSL/Token/All-Qualities Pruning
    // =========================================================================

    @Test
    fun tenSourceRealDeviceReplaySlidingWindowPrunesBrokenSourcesAndLetsSingleFlacTimeoutWin320k() = runBlocking {
        // Verify new error classification rules directly
        assertEquals("安全连接校验失败", LxQuickJsRuntime.formatFriendlyError("Chain validation failed"))
        assertEquals("安全连接校验失败", LxQuickJsRuntime.formatFriendlyError("Certificate expired"))
        assertTrue(UserApiManager.isTransportOrRuntimeFailure("Chain validation failed"))
        assertTrue(UserApiManager.isTransportOrRuntimeFailure("SSL certificate error"))
        assertTrue(UserApiManager.isTransportOrRuntimeFailure("后端失败: 获取服务器令牌失败，请检查网络后重试"))
        assertTrue(UserApiManager.isDeterministicTrackMiss("所有音质尝试均失败"))

        val track = Track(
            id = "tx_1048",
            title = "十源实测回放曲",
            artist = "测试歌手",
            source = MusicSource.TX,
            songmid = "001048",
            durationMs = 240_000L
        )
        fun txSource(id: String, priority: Int, qualities: List<String> = listOf("flac", "320k", "128k")) =
            UserApiSource(
                id = id,
                name = "Source-$id",
                description = "",
                version = "1.0.0",
                author = "dev",
                homepage = "",
                script = "/* $id */",
                sourceUrl = null,
                enabled = true,
                priority = priority,
                status = UserApiRuntimeStatus.READY,
                supportedPlatforms = mapOf("tx" to qualities)
            )

        val sources = listOf(
            txSource("S0", 0),
            txSource("S1", 1),
            txSource("S2", 2),
            txSource("S3", 3),
            txSource("S4", 4),
            txSource("S5", 5),
            txSource("S6", 6),
            txSource("S7", 7), // Multi-tier source: FLAC script timeout -> 320k fast PLAYABLE
            txSource("S8", 8),
            txSource("S9", 9, qualities = listOf("128k")) // 128k-only fallback source
        )

        val callsBySourceAndQuality = CopyOnWriteArrayList<String>()
        val activeConcurrency = AtomicInteger(0)
        val maxConcurrency = AtomicInteger(0)
        val emptyClient = OkHttpClient.Builder().build()

        val manager = UserApiManager.createForTesting(
            httpClient = emptyClient,
            aggregator = MusicAggregator(emptyClient),
            sources = sources,
            fetchStreamUrl = { cand, _ ->
                callsBySourceAndQuality.add("${cand.source.id}:${cand.quality.lxType}")
                val cur = activeConcurrency.incrementAndGet()
                maxConcurrency.accumulateAndGet(cur, ::maxOf)
                try {
                    when (cand.source.id) {
                        "S0" -> {
                            delay(15L)
                            Result.failure(IllegalStateException("后端失败: 获取服务器令牌失败，请检查网络后重试"))
                        }
                        "S1", "S2" -> {
                            delay(25L)
                            Result.success("https://cf522.example.com/${cand.source.id}_${cand.quality.lxType}.flac")
                        }
                        "S3" -> {
                            delay(15L)
                            Result.failure(IllegalStateException("Chain validation failed"))
                        }
                        "S4" -> {
                            delay(15L)
                            Result.failure(IllegalStateException("所有音质尝试均失败"))
                        }
                        "S5" -> {
                            delay(240L)
                            Result.failure(IllegalStateException("请求超时"))
                        }
                        "S6" -> {
                            delay(20L)
                            Result.failure(IllegalStateException("QQ 无播放权限(104003)"))
                        }
                        "S7" -> {
                            if (cand.quality == AudioQuality.FLAC) {
                                delay(80L)
                                Result.failure(IllegalStateException("请求超时"))
                            } else {
                                delay(25L)
                                Result.success("https://healthy-320k.example.com/S7_320k.mp3")
                            }
                        }
                        "S8" -> {
                            delay(220L)
                            Result.failure(IllegalStateException("请求超时"))
                        }
                        else -> {
                            delay(20L)
                            Result.success("https://healthy-128k.example.com/S9_128k.mp3")
                        }
                    }
                } finally {
                    activeConcurrency.decrementAndGet()
                }
            },
            probeStreamUrlWithDuration = { url, _ ->
                if (url.contains("cf522.example.com")) {
                    delay(120L)
                    UserApiManager.StreamProbeVerdict.TIMED_OUT
                } else {
                    UserApiManager.StreamProbeVerdict.PLAYABLE
                }
            }
        )

        val startMs = System.currentTimeMillis()
        val result = manager.resolveStream(
            track = track,
            preferredQuality = AudioQuality.FLAC,
            allowCrossPlatformFallback = false
        )
        val elapsedMs = System.currentTimeMillis() - startMs

        assertTrue("Expected S7 to win on 320k, got $result", result.isSuccess)
        val resolved = result.getOrThrow()
        assertEquals("S7 must win on 320k instead of returning S1/S2's 522 fallback", "S7", resolved.sourceId)
        assertEquals(AudioQuality.Q320K, resolved.quality)
        assertFalse("Verified PLAYABLE 320k winner must have isUnverifiedProbeFallback=false", resolved.isUnverifiedProbeFallback)

        // Bounded sliding window (<= 4) and no barrier head-of-line stall
        assertTrue("Sliding window concurrency must stay <= 4, got ${maxConcurrency.get()}", maxConcurrency.get() in 2..4)
        assertTrue("Sliding window should complete well below barrier sum, took ${elapsedMs}ms", elapsedMs < 2_000L)

        // Broken sources pruned after FLAC and NEVER retried on 320k
        assertEquals(1, callsBySourceAndQuality.count { it == "S0:flac" })
        assertEquals(0, callsBySourceAndQuality.count { it == "S0:320k" })
        assertEquals(1, callsBySourceAndQuality.count { it == "S3:flac" })
        assertEquals(0, callsBySourceAndQuality.count { it == "S3:320k" })
        assertEquals(1, callsBySourceAndQuality.count { it == "S4:flac" })
        assertEquals(0, callsBySourceAndQuality.count { it == "S4:320k" })

        // Probe-timed-out 522 sources cooled down after FLAC and NEVER re-probed on 320k
        assertEquals(1, callsBySourceAndQuality.count { it == "S1:flac" })
        assertEquals(0, callsBySourceAndQuality.count { it == "S1:320k" })
        assertEquals(1, callsBySourceAndQuality.count { it == "S2:flac" })
        assertEquals(0, callsBySourceAndQuality.count { it == "S2:320k" })

        // S7 (single FLAC script timeout with lower tiers remaining) WAS retried on 320k and won!
        assertEquals(1, callsBySourceAndQuality.count { it == "S7:flac" })
        assertEquals(1, callsBySourceAndQuality.count { it == "S7:320k" })
    }

    @Test
    fun preferredSourceSingleFlacTimeoutEntersCooldownAndIsRetriedInPhaseBWhenOtherSourcesFail() = runBlocking {
        val track = testTrack()
        val pref0 = testSource("pref0", priority = 0, qualities = listOf("flac", "320k", "128k"))
        val other1 = testSource("other1", priority = 1, qualities = listOf("flac", "320k", "128k"))

        // 1. With failing other1: pref0 times out once on FLAC in Phase A (breaks out of preferred loop,
        //    marks cooldown immediately because allowLowerTierRetryOnFirstTimeout = false), other1 fails,
        //    then Phase B (includeCooling = true, 8s budget) retries pref0 and succeeds!
        run {
            val attempts = CopyOnWriteArrayList<Triple<String, AudioQuality, Long>>()
            val prefCallCount = AtomicInteger(0)
            val emptyClient = OkHttpClient.Builder().build()
            val manager = UserApiManager.createForTesting(
                httpClient = emptyClient,
                aggregator = MusicAggregator(emptyClient),
                sources = listOf(pref0, other1),
                fetchStreamUrl = { cand, reqBudget ->
                    attempts.add(Triple(cand.source.id, cand.quality, reqBudget))
                    when (cand.source.id) {
                        "pref0" -> {
                            if (prefCallCount.incrementAndGet() == 1) {
                                Result.failure(IllegalStateException("请求超时"))
                            } else {
                                Result.success("https://healthy-phaseb.example.com/pref0_phaseb.flac")
                            }
                        }
                        else -> Result.failure(IllegalStateException("请求超时"))
                    }
                },
                probeStreamUrlWithDuration = { _, _ -> UserApiManager.StreamProbeVerdict.PLAYABLE }
            )

            val res = manager.resolveStream(
                track = track,
                preferredQuality = AudioQuality.FLAC,
                allowCrossPlatformFallback = false,
                preferredSourceId = "pref0",
                strictSourceLock = false
            )
            assertTrue("pref0 must be retried in Phase B and succeed, got $res", res.isSuccess)
            val resolved = res.getOrThrow()
            assertEquals("pref0", resolved.sourceId)
            assertFalse("Phase B recovery on preferredSourceId should keep switchedSource=false", resolved.switchedSource)
            assertEquals(2, prefCallCount.get())
            assertTrue(
                "Second pref0 attempt must run in Phase B with PHASE_B_SCRIPT_URL_TIMEOUT_MS (8000ms), got $attempts",
                attempts.any { it.first == "pref0" && it.third == UserApiManager.PHASE_B_SCRIPT_URL_TIMEOUT_MS }
            )
        }

        // 2. With NO otherSources (pref0 is the only ready source): pref0 FLAC timeout enters cooldown
        //    and is immediately retried in Phase B (8s) and succeeds!
        run {
            val budgets = CopyOnWriteArrayList<Long>()
            val prefCallCount = AtomicInteger(0)
            val emptyClient = OkHttpClient.Builder().build()
            val manager = UserApiManager.createForTesting(
                httpClient = emptyClient,
                aggregator = MusicAggregator(emptyClient),
                sources = listOf(pref0),
                fetchStreamUrl = { _, reqBudget ->
                    budgets.add(reqBudget)
                    if (prefCallCount.incrementAndGet() == 1) {
                        Result.failure(IllegalStateException("请求超时"))
                    } else {
                        Result.success("https://healthy-phaseb.example.com/pref0_solo.flac")
                    }
                },
                probeStreamUrlWithDuration = { _, _ -> UserApiManager.StreamProbeVerdict.PLAYABLE }
            )

            val res = manager.resolveStream(
                track = track,
                preferredQuality = AudioQuality.FLAC,
                allowCrossPlatformFallback = false,
                preferredSourceId = "pref0",
                strictSourceLock = false
            )
            assertTrue("Solo pref0 must be retried in Phase B and succeed, got $res", res.isSuccess)
            assertEquals(2, prefCallCount.get())
            assertEquals(
                listOf(UserApiManager.SCRIPT_URL_TIMEOUT_MS, UserApiManager.PHASE_B_SCRIPT_URL_TIMEOUT_MS),
                budgets
            )
        }
    }
}
