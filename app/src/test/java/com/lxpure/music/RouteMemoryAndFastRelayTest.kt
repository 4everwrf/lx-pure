package com.lxpure.music

import com.lxpure.music.core.musicsdk.MusicAggregator
import com.lxpure.music.core.userapi.TrackRouteMemoryStore
import com.lxpure.music.core.userapi.UserApiManager
import com.lxpure.music.domain.model.AudioQuality
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import com.lxpure.music.domain.model.UserApiRuntimeStatus
import com.lxpure.music.domain.model.UserApiSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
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
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Permanent unit & regression tests for:
 * 1. TrackRouteMemoryStore (in-memory & atomic disk persistence, alternates stripping,
 *    300-entry LRU eviction, 30-day TTL & future-skew pruning, source cleanup, corrupt JSON resilience).
 * 2. Route Memory Fast-Path integration in UserApiManager (cross-platform instant replay,
 *    stale-hint eviction on explicit miss, non-eviction on timeout, unverified fallback exclusion,
 *    strictSourceLock/preferredSourceId/allowCrossPlatformFallback/exclusions guardrails,
 *    and removeSource/toggleEnabled cleanup).
 * 3. Background Cross-Platform Pre-Search + Smart Hedged Relay (dead-primary ~2.2s hedge win
 *    before 12s deadline, cancellation of hanging primary, fast-primary zero-hedge/zero-search,
 *    and weak-network pure-timeout non-premature hedging).
 */
class RouteMemoryAndFastRelayTest {

    private fun jsonResponse(request: Request, code: Int, body: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code == 200) "OK" else "Error")
            .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
            .build()

    private fun testSource(
        id: String,
        priority: Int,
        platforms: Map<String, List<String>> = mapOf(
            "tx" to listOf("128k", "320k", "flac"),
            "wy" to listOf("128k", "320k", "flac")
        )
    ): UserApiSource = UserApiSource(
        id = id,
        name = "Source-$id",
        description = "",
        version = "1.0.0",
        author = "test",
        homepage = "",
        script = "/* $id */",
        sourceUrl = null,
        enabled = true,
        priority = priority,
        status = UserApiRuntimeStatus.READY,
        supportedPlatforms = platforms
    )

    private fun trackTx(
        id: String = "tx_song_1",
        title: String = "晴天",
        artist: String = "周杰伦",
        durationMs: Long = 269_000L,
        alternates: List<Track> = emptyList()
    ): Track = Track(
        id = id,
        title = title,
        artist = artist,
        album = "叶惠美",
        source = MusicSource.TX,
        songmid = id.removePrefix("tx_"),
        durationMs = durationMs,
        alternates = alternates
    )

    private fun trackWy(
        id: String = "wy_186016",
        title: String = "晴天",
        artist: String = "周杰伦",
        durationMs: Long = 269_000L,
        alternates: List<Track> = emptyList()
    ): Track = Track(
        id = id,
        title = title,
        artist = artist,
        album = "叶惠美",
        source = MusicSource.WY,
        songmid = id.removePrefix("wy_"),
        durationMs = durationMs,
        alternates = alternates
    )

    private fun emptySearchClient(searchHitCounter: AtomicInteger? = null): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                searchHitCounter?.incrementAndGet()
                jsonResponse(chain.request(), 200, """{"code": 200}""")
            })
            .build()

    private fun withTempDir(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("lx_route_memory_test_").toFile()
        try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    // =========================================================================
    // 1. TrackRouteMemoryStore Unit Tests
    // =========================================================================

    @Test
    fun routeMemoryStoreInMemoryAndAtomicDiskPersistenceRoundTripStripsAlternates() {
        assertEquals("track_route_memory_v1.json", TrackRouteMemoryStore.FILE_NAME)
        assertEquals(300, TrackRouteMemoryStore.MAX_ENTRIES)
        assertEquals(30L * 24 * 60 * 60 * 1000L, TrackRouteMemoryStore.DEFAULT_TTL_MS)

        val clock = AtomicLong(1_700_000_000_000L)
        val nestedAlt = trackWy(id = "wy_nested")
        val resolvedWithAlts = trackWy(id = "wy_resolved", alternates = listOf(nestedAlt))

        // In-memory mode (baseDir = null)
        val inMemory = TrackRouteMemoryStore(baseDir = null, nowMs = clock::get)
        inMemory.record("tx_1", "src_1", resolvedWithAlts)
        val memHint = inMemory.get("tx_1")
        assertNotNull(memHint)
        assertEquals("tx_1", memHint!!.trackId)
        assertEquals("src_1", memHint.sourceId)
        assertEquals("wy_resolved", memHint.resolvedTrack.id)
        assertTrue("resolvedTrack.alternates must be stripped", memHint.resolvedTrack.alternates.isEmpty())
        assertEquals(clock.get(), memHint.savedAtMs)
        assertNull(inMemory.get("   "))
        inMemory.record("   ", "src_1", resolvedWithAlts)
        inMemory.record("tx_2", "   ", resolvedWithAlts)
        assertNull(inMemory.get("tx_2"))

        // Disk persistence round-trip with atomic temp-file replace
        withTempDir { dir ->
            val storeA = TrackRouteMemoryStore(baseDir = dir, nowMs = clock::get)
            storeA.record("tx_1", "src_1", resolvedWithAlts)
            storeA.record("tx_2", "src_2", trackTx(id = "tx_2"))
            storeA.flushForTesting()

            val targetFile = File(dir, TrackRouteMemoryStore.FILE_NAME)
            val tmpFile = File(dir, "${TrackRouteMemoryStore.FILE_NAME}.tmp")
            assertTrue("Persisted JSON file must exist", targetFile.exists())
            assertFalse("Atomic move must leave no .tmp file behind", tmpFile.exists())

            val storeB = TrackRouteMemoryStore(baseDir = dir, nowMs = clock::get)
            val loaded1 = storeB.get("tx_1")
            val loaded2 = storeB.get("tx_2")
            assertNotNull(loaded1)
            assertNotNull(loaded2)
            assertEquals("src_1", loaded1!!.sourceId)
            assertEquals("wy_resolved", loaded1.resolvedTrack.id)
            assertTrue(loaded1.resolvedTrack.alternates.isEmpty())
            assertEquals("src_2", loaded2!!.sourceId)
            assertEquals("tx_2", loaded2.resolvedTrack.id)

            // remove(trackId) and removeBySourceId(sourceId) persist cleanly
            storeB.remove("tx_2")
            assertNull(storeB.get("tx_2"))
            assertNotNull(storeB.get("tx_1"))
            storeB.record("tx_3", "src_1", trackWy(id = "wy_3"))
            storeB.record("tx_4", "src_keep", trackWy(id = "wy_4"))
            storeB.removeBySourceId("src_1")
            assertNull(storeB.get("tx_1"))
            assertNull(storeB.get("tx_3"))
            assertNotNull(storeB.get("tx_4"))
            storeB.flushForTesting()

            val storeC = TrackRouteMemoryStore(baseDir = dir, nowMs = clock::get)
            assertNull(storeC.get("tx_1"))
            assertNull(storeC.get("tx_2"))
            assertNull(storeC.get("tx_3"))
            assertEquals("src_keep", storeC.get("tx_4")?.sourceId)

            // clear() wipes both memory and persisted file
            storeC.clear()
            storeC.flushForTesting()
            val storeD = TrackRouteMemoryStore(baseDir = dir, nowMs = clock::get)
            assertNull(storeD.get("tx_4"))
        }
    }

    @Test
    fun routeMemoryStoreEnforcesLruCapTtlExpiryWithoutExtendingTtlOnReadAndSurvivesCorruptJson() {
        val clock = AtomicLong(1_700_000_000_000L)

        // 1. 300-entry default LRU cap & LRU recency update on get()
        val fullStore = TrackRouteMemoryStore(baseDir = null, nowMs = clock::get)
        for (i in 0 until 305) {
            clock.addAndGet(10L)
            fullStore.record("track_$i", "src_0", trackTx(id = "track_$i"))
        }
        // Oldest 5 entries (0..4) evicted; newest 300 (5..304) retained
        for (i in 0 until 5) {
            assertNull("track_$i should be evicted beyond 300 LRU cap", fullStore.get("track_$i"))
        }
        for (i in 5 until 305) {
            assertNotNull("track_$i should remain within 300 LRU cap", fullStore.get("track_$i"))
        }

        // Small-cap LRU check: reading oldest refreshes recency WITHOUT modifying savedAtMs
        val smallStore = TrackRouteMemoryStore(baseDir = null, maxEntries = 3, nowMs = clock::get)
        val t0 = clock.addAndGet(1_000L)
        smallStore.record("k0", "src_a", trackTx(id = "k0"))
        clock.addAndGet(1_000L)
        smallStore.record("k1", "src_a", trackTx(id = "k1"))
        clock.addAndGet(1_000L)
        smallStore.record("k2", "src_a", trackTx(id = "k2"))

        // Read k0 at a later time: recency bumps (k1 becomes LRU), savedAtMs stays t0!
        clock.addAndGet(5_000L)
        val readK0 = smallStore.get("k0")
        assertNotNull(readK0)
        assertEquals("Reading hint must NOT extend savedAtMs TTL", t0, readK0!!.savedAtMs)

        clock.addAndGet(1_000L)
        smallStore.record("k3", "src_a", trackTx(id = "k3"))
        assertNotNull("Recently read k0 must survive LRU eviction", smallStore.get("k0"))
        assertNull("Unaccessed k1 must be evicted as LRU", smallStore.get("k1"))
        assertNotNull(smallStore.get("k2"))
        assertNotNull(smallStore.get("k3"))

        // 2. 30-day TTL expiry & future-clock-skew rejection
        withTempDir { dir ->
            val ttlStart = 1_700_000_000_000L
            clock.set(ttlStart)
            val ttlStore = TrackRouteMemoryStore(baseDir = dir, nowMs = clock::get)
            ttlStore.record("ttl_track", "src_1", trackWy(id = "wy_ttl"))
            ttlStore.flushForTesting()

            // At exact 30d boundary -> still valid
            clock.set(ttlStart + TrackRouteMemoryStore.DEFAULT_TTL_MS)
            assertNotNull(ttlStore.get("ttl_track"))

            // At 30d + 1ms -> expired even though we just read it at 30d!
            clock.set(ttlStart + TrackRouteMemoryStore.DEFAULT_TTL_MS + 1L)
            assertNull("Entry must expire after 30 days even if read earlier", ttlStore.get("ttl_track"))

            // Reloading from disk at 30d + 1ms prunes expired entry
            val reloadedExpired = TrackRouteMemoryStore(baseDir = dir, nowMs = clock::get)
            assertNull(reloadedExpired.get("ttl_track"))

            // Future timestamp > now + 24h is rejected
            clock.set(ttlStart + 200_000_000L)
            val futureStore = TrackRouteMemoryStore(baseDir = dir, nowMs = clock::get)
            futureStore.record("future_track", "src_1", trackWy(id = "wy_future"))
            futureStore.flushForTesting()

            clock.set(ttlStart) // now is > 24h behind savedAtMs
            val skewedReload = TrackRouteMemoryStore(baseDir = dir, nowMs = clock::get)
            assertNull("Entries >24h in the future must be pruned", skewedReload.get("future_track"))
        }

        // 3. Corrupt JSON file resilience (never throws even without mocked android.util.Log)
        withTempDir { dir ->
            val file = File(dir, TrackRouteMemoryStore.FILE_NAME)
            file.writeText("{not valid json!!!", StandardCharsets.UTF_8)
            val corruptStore = TrackRouteMemoryStore(baseDir = dir, nowMs = clock::get)
            assertNull(corruptStore.get("anything"))
            // Store remains fully usable after ignoring corrupt disk snapshot
            corruptStore.record("recovered", "src_ok", trackTx(id = "recovered"))
            corruptStore.flushForTesting()
            val afterRepair = TrackRouteMemoryStore(baseDir = dir, nowMs = clock::get)
            assertEquals("src_ok", afterRepair.get("recovered")?.sourceId)
        }
    }

    // =========================================================================
    // 2. Route Memory Fast-Path Integration Tests
    // =========================================================================

    @Test
    fun routeMemoryFastPathReplaysWinningCrossPlatformRouteWithoutTouchingDeadPrimarySource() = runBlocking {
        val altWy = trackWy(id = "wy_9001")
        val origTx = trackTx(id = "tx_9001", alternates = listOf(altWy))
        val src0 = testSource("src_0", priority = 0)
        val src1 = testSource("src_1", priority = 1)

        val routeStore = TrackRouteMemoryStore(baseDir = null)
        val calls = CopyOnWriteArrayList<String>()
        val client = emptySearchClient()

        val manager = UserApiManager.createForTesting(
            httpClient = client,
            aggregator = MusicAggregator(client),
            sources = listOf(src0, src1),
            fetchStreamUrl = { cand, _ ->
                calls.add("${cand.source.id}:${cand.track.id}:${cand.quality.lxType}")
                if (cand.source.id == "src_1" && cand.track.id == "wy_9001") {
                    Result.success("https://cdn.example.com/wy_9001_src1.flac")
                } else {
                    Result.failure(IllegalStateException("无版权"))
                }
            },
            routeMemoryStore = routeStore
        )

        // First play: TX fails on both sources -> falls back to WY alt via src_1 & saves route hint
        val first = manager.resolveStream(origTx, AudioQuality.FLAC, allowCrossPlatformFallback = true)
        assertTrue(first.isSuccess)
        val firstStream = first.getOrThrow()
        assertEquals("src_1", firstStream.sourceId)
        assertEquals("wy_9001", firstStream.resolvedTrack.id)
        assertTrue(firstStream.switchedPlatform)
        assertTrue("First play had to try tx_9001 before fallback", calls.any { it.startsWith("src_0:tx_9001:") })

        val savedHint = routeStore.get("tx_9001")
        assertNotNull("Verified cross-platform win must be recorded in route memory", savedHint)
        assertEquals("src_1", savedHint!!.sourceId)
        assertEquals("wy_9001", savedHint.resolvedTrack.id)

        // Second play (replay): hits (wy_9001, src_1) IMMEDIATELY without touching dead src_0 on tx_9001!
        calls.clear()
        val replayTrackWithoutAlts = origTx.copy(alternates = emptyList())
        val second = manager.resolveStream(replayTrackWithoutAlts, AudioQuality.FLAC, allowCrossPlatformFallback = true)
        assertTrue(second.isSuccess)
        val secondStream = second.getOrThrow()
        assertEquals("src_1", secondStream.sourceId)
        assertEquals("wy_9001", secondStream.resolvedTrack.id)
        assertTrue(secondStream.switchedPlatform)
        assertEquals(
            "Replay must hit ONLY remembered (src_1, wy_9001) without touching dead src_0 on tx_9001",
            listOf("src_1:wy_9001:flac"),
            calls
        )
    }

    @Test
    fun routeMemoryEvictsStaleHintOnExplicitMissAndRecoversViaHealthySource() = runBlocking {
        val altWy = trackWy(id = "wy_8001")
        val origTx = trackTx(id = "tx_8001", alternates = listOf(altWy))
        val src1 = testSource("src_1", priority = 0)
        val src2 = testSource("src_2", priority = 1)

        val routeStore = TrackRouteMemoryStore(baseDir = null)
        routeStore.record("tx_8001", "src_1", altWy)

        val src1Alive = AtomicBoolean(false)
        val calls = CopyOnWriteArrayList<String>()
        val client = emptySearchClient()

        val manager = UserApiManager.createForTesting(
            httpClient = client,
            aggregator = MusicAggregator(client),
            sources = listOf(src1, src2),
            fetchStreamUrl = { cand, _ ->
                calls.add("${cand.source.id}:${cand.track.id}")
                when {
                    cand.source.id == "src_1" && cand.track.id == "wy_8001" && !src1Alive.get() ->
                        Result.failure(IllegalStateException("404 不存在"))
                    cand.source.id == "src_2" && cand.track.id == "tx_8001" ->
                        Result.success("https://cdn.example.com/src2_tx_8001.flac")
                    else ->
                        Result.failure(IllegalStateException("无版权"))
                }
            },
            routeMemoryStore = routeStore
        )

        val res = manager.resolveStream(origTx, AudioQuality.FLAC, allowCrossPlatformFallback = true)
        assertTrue("Healthy src_2 must recover after stale route hint fails", res.isSuccess)
        val stream = res.getOrThrow()
        assertEquals("src_2", stream.sourceId)
        assertEquals("tx_8001", stream.resolvedTrack.id)

        // Stage 0 tried (src_1, wy_8001) once, evicted it, and pruned it so it was NOT retried in Phase A
        assertEquals(1, calls.count { it == "src_1:wy_8001" })
        // Route memory is now updated to the new verified winner (src_2, tx_8001)
        val updatedHint = routeStore.get("tx_8001")
        assertNotNull(updatedHint)
        assertEquals("src_2", updatedHint!!.sourceId)
        assertEquals("tx_8001", updatedHint.resolvedTrack.id)

        // Verify pure eviction when no replacement source recovers
        val routeStore2 = TrackRouteMemoryStore(baseDir = null)
        routeStore2.record("tx_8001", "src_1", altWy)
        val allFailManager = UserApiManager.createForTesting(
            httpClient = client,
            aggregator = MusicAggregator(client),
            sources = listOf(src1),
            fetchStreamUrl = { _, _ -> Result.failure(IllegalStateException("无版权")) },
            routeMemoryStore = routeStore2
        )
        val failed = allFailManager.resolveStream(origTx, AudioQuality.Q128K, allowCrossPlatformFallback = false)
        assertTrue(failed.isFailure)
        // Cross-platform hint wasn't run when allowCrossPlatformFallback = false, so let's verify same-platform eviction
        routeStore2.record("tx_8001", "src_1", origTx)
        val failedSamePlat = allFailManager.resolveStream(origTx, AudioQuality.Q128K, allowCrossPlatformFallback = false)
        assertTrue(failedSamePlat.isFailure)
        assertNull("Explicit miss in Stage 0 must evict stale hint", routeStore2.get("tx_8001"))
    }

    @Test
    fun routeMemoryNeverSavesUnverifiedFallbacksRespectsGuardrailsAndClearsOnSourceDisableOrRemove() = runBlocking {
        val altWy = trackWy(id = "wy_7001")
        val origTx = trackTx(id = "tx_7001", alternates = listOf(altWy))
        val src0 = testSource("src_0", priority = 0)
        val src1 = testSource("src_1", priority = 1)
        val client = emptySearchClient()

        // 1. Unverified TIMED_OUT fallback must NEVER be recorded in route memory
        val timedOutStore = TrackRouteMemoryStore(baseDir = null)
        val timedOutManager = UserApiManager.createForTesting(
            httpClient = client,
            aggregator = MusicAggregator(client),
            sources = listOf(src0),
            fetchStreamUrl = { _, _ -> Result.success("https://cdn.example.com/slow.mp3") },
            probeStreamUrlForTrack = { _, _ -> UserApiManager.StreamProbeVerdict.TIMED_OUT },
            routeMemoryStore = timedOutStore
        )
        val timedOutRes = timedOutManager.resolveStream(origTx, AudioQuality.Q128K, allowCrossPlatformFallback = false)
        assertTrue(timedOutRes.isSuccess)
        assertTrue(timedOutRes.getOrThrow().isUnverifiedProbeFallback)
        assertNull("TIMED_OUT unverified fallback must NEVER be stored in route memory", timedOutStore.get(origTx.id))

        // 2. Unverified SUSPECTED_MISMATCH fallback must NEVER be recorded in route memory
        val mismatchStore = TrackRouteMemoryStore(baseDir = null)
        val mismatchManager = UserApiManager.createForTesting(
            httpClient = client,
            aggregator = MusicAggregator(client),
            sources = listOf(src0),
            fetchStreamUrl = { _, _ -> Result.success("https://cdn.example.com/mismatch.mp3") },
            probeStreamUrlForTrack = { _, _ -> UserApiManager.StreamProbeVerdict.SUSPECTED_MISMATCH },
            routeMemoryStore = mismatchStore
        )
        val mismatchRes = mismatchManager.resolveStream(origTx, AudioQuality.Q128K, allowCrossPlatformFallback = false)
        assertTrue(mismatchRes.isSuccess)
        assertTrue(mismatchRes.getOrThrow().isUnverifiedProbeFallback)
        assertNull("SUSPECTED_MISMATCH unverified fallback must NEVER be stored in route memory", mismatchStore.get(origTx.id))

        // 3. Route memory must NEVER override preferredSourceId, strictSourceLock, or allowCrossPlatformFallback = false
        val guardStore = TrackRouteMemoryStore(baseDir = null)
        guardStore.record(origTx.id, "src_1", altWy)

        val guardCalls = CopyOnWriteArrayList<String>()
        val guardManager = UserApiManager.createForTesting(
            httpClient = client,
            aggregator = MusicAggregator(client),
            sources = listOf(src0, src1),
            fetchStreamUrl = { cand, _ ->
                guardCalls.add("${cand.source.id}:${cand.track.id}")
                Result.success("https://cdn.example.com/${cand.source.id}_${cand.track.id}.flac")
            },
            routeMemoryStore = guardStore
        )

        // 3a. Explicit preferredSourceId = src_0 bypasses hint for src_1
        val prefRes = guardManager.resolveStream(
            track = origTx,
            preferredQuality = AudioQuality.FLAC,
            allowCrossPlatformFallback = true,
            preferredSourceId = "src_0",
            strictSourceLock = false
        )
        assertTrue(prefRes.isSuccess)
        assertEquals("src_0", prefRes.getOrThrow().sourceId)
        assertEquals("tx_7001", prefRes.getOrThrow().resolvedTrack.id)
        assertTrue("src_1 must not be invoked when preferredSourceId=src_0 succeeds", guardCalls.none { it.startsWith("src_1:") })

        // Restore cross-platform hint (src_1, wy_7001)
        guardStore.record(origTx.id, "src_1", altWy)
        guardCalls.clear()

        // 3b. strictSourceLock = true on src_0 bypasses hint for src_1
        val lockRes = guardManager.resolveStream(
            track = origTx,
            preferredQuality = AudioQuality.FLAC,
            allowCrossPlatformFallback = true,
            preferredSourceId = "src_0",
            strictSourceLock = true
        )
        assertTrue(lockRes.isSuccess)
        assertEquals("src_0", lockRes.getOrThrow().sourceId)
        assertTrue(guardCalls.none { it.startsWith("src_1:") })

        // Restore cross-platform hint (src_1, wy_7001)
        guardStore.record(origTx.id, "src_1", altWy)
        guardCalls.clear()

        // 3c. allowCrossPlatformFallback = false must NEVER use cross-platform WY hint!
        val noCrossRes = guardManager.resolveStream(
            track = origTx,
            preferredQuality = AudioQuality.FLAC,
            allowCrossPlatformFallback = false
        )
        assertTrue(noCrossRes.isSuccess)
        assertEquals("tx_7001", noCrossRes.getOrThrow().resolvedTrack.id)
        assertFalse(noCrossRes.getOrThrow().switchedPlatform)
        assertTrue("Cross-platform WY hint must never be invoked when allowCrossPlatformFallback=false", guardCalls.none { it.endsWith(":wy_7001") })

        // 4. toggleEnabled(id, false) and removeSource(id) clear hints for that source only
        val lifecycleStore = TrackRouteMemoryStore(baseDir = null)
        lifecycleStore.record("track_a", "src_0", origTx)
        lifecycleStore.record("track_b", "src_1", altWy)
        val lifecycleManager = UserApiManager.createForTesting(
            httpClient = client,
            aggregator = MusicAggregator(client),
            sources = listOf(src0, src1),
            fetchStreamUrl = { _, _ -> Result.failure(IllegalStateException("unused")) },
            routeMemoryStore = lifecycleStore
        )
        lifecycleManager.toggleEnabled("src_0", enabled = false)
        assertNull("Disabling src_0 must clear src_0 hints", lifecycleStore.get("track_a"))
        assertNotNull("Disabling src_0 must preserve src_1 hints", lifecycleStore.get("track_b"))

        lifecycleManager.removeSource("src_1")
        assertNull("Removing src_1 must clear src_1 hints", lifecycleStore.get("track_b"))
    }

    // =========================================================================
    // 3. Background Cross-Platform Pre-Search + Smart Hedged Relay Tests
    // =========================================================================

    @Test
    fun smartHedgeEntersAfter2_2sOnExplicitMissesWhilePrimaryHangsAndWinsWellBefore12sDeadline() = runBlocking {
        assertEquals(3_000L, UserApiManager.ROUTE_HINT_FAST_PATH_BUDGET_MS)
        assertEquals(2_200L, UserApiManager.CROSS_PLATFORM_HEDGE_DELAY_MS)
        assertEquals(2, UserApiManager.CROSS_PLATFORM_HEDGE_MIN_EXPLICIT_MISSES)

        // Dynamic pre-search mock returning WY equivalent track for a TX track with NO attached alternates!
        val searchHits = AtomicInteger(0)
        val wySearchBody = """
            {
              "code": 200,
              "result": {
                "songs": [
                  {
                    "id": 186016,
                    "name": "晴天",
                    "ar": [{"name": "周杰伦"}],
                    "al": {"id": 1, "name": "叶惠美", "picUrl": "https://p1.music.126.net/a.jpg"},
                    "dt": 269000
                  }
                ]
              }
            }
        """.trimIndent()
        val dynamicSearchClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                searchHits.incrementAndGet()
                if (url.contains("music.163.com") && url.contains("/cloudsearch/pc")) {
                    jsonResponse(req, 200, wySearchBody)
                } else {
                    jsonResponse(req, 200, """{"code": 200}""")
                }
            })
            .build()

        val origTx = trackTx(id = "tx_dead_primary", alternates = emptyList())
        val srcFastMissA = testSource("src_miss_a", priority = 0)
        val srcFastMissB = testSource("src_miss_b", priority = 1)
        val srcSlowHang = testSource("src_slow_hang", priority = 2)

        val slowPrimaryCancelled = CompletableDeferred<Unit>()
        val wyRequestedAtMs = AtomicLong(0L)
        val routeStore = TrackRouteMemoryStore(baseDir = null)
        val startMs = System.currentTimeMillis()

        val manager = UserApiManager.createForTesting(
            httpClient = dynamicSearchClient,
            aggregator = MusicAggregator(dynamicSearchClient),
            sources = listOf(srcFastMissA, srcFastMissB, srcSlowHang),
            fetchStreamUrl = { cand, _ ->
                if (cand.track.source == MusicSource.TX) {
                    when (cand.source.id) {
                        "src_miss_a", "src_miss_b" -> {
                            delay(80L)
                            Result.failure(IllegalStateException("无版权"))
                        }
                        else -> {
                            // Simulates a dead/hanging source blocking primary Phase A for >6s
                            try {
                                delay(6_000L)
                                Result.failure(IllegalStateException("请求超时"))
                            } catch (ce: CancellationException) {
                                slowPrimaryCancelled.complete(Unit)
                                throw ce
                            }
                        }
                    }
                } else {
                    // Cross-platform WY alternate resolved quickly once hedge fires!
                    wyRequestedAtMs.compareAndSet(0L, System.currentTimeMillis())
                    delay(80L)
                    Result.success("https://cdn.example.com/wy_186016_hedged.flac")
                }
            },
            routeMemoryStore = routeStore
        )

        val res = manager.resolveStream(
            track = origTx,
            preferredQuality = AudioQuality.FLAC,
            allowCrossPlatformFallback = true
        )
        val totalElapsedMs = System.currentTimeMillis() - startMs

        assertTrue("Smart hedge must resolve cross-platform WY track", res.isSuccess)
        val stream = res.getOrThrow()
        assertEquals("wy_186016", stream.resolvedTrack.id)
        assertTrue(stream.switchedPlatform)
        assertEquals("https://cdn.example.com/wy_186016_hedged.flac", stream.url)

        val hedgeEnteredElapsedMs = wyRequestedAtMs.get() - startMs
        assertTrue(
            "Hedge must wait for CROSS_PLATFORM_HEDGE_DELAY_MS (~2200ms), entered at ${hedgeEnteredElapsedMs}ms",
            hedgeEnteredElapsedMs >= UserApiManager.CROSS_PLATFORM_HEDGE_DELAY_MS - 100L
        )
        assertTrue(
            "Smart hedge must win well before 12s primary deadline (<4000ms), actual=${totalElapsedMs}ms",
            totalElapsedMs < 4_000L
        )
        assertTrue("Pre-search must have fetched WY alternate dynamically", searchHits.get() >= 1)
        assertTrue(
            "Winning hedge must cancel hanging slow primary task promptly",
            slowPrimaryCancelled.isCompleted
        )

        // Subsequent replay uses Route Memory Fast-Path instantly (<500ms) with 0 additional search hits!
        val hitsBeforeReplay = searchHits.get()
        val replayStartMs = System.currentTimeMillis()
        val replayRes = manager.resolveStream(
            track = origTx,
            preferredQuality = AudioQuality.FLAC,
            allowCrossPlatformFallback = true
        )
        val replayElapsedMs = System.currentTimeMillis() - replayStartMs
        assertTrue(replayRes.isSuccess)
        assertEquals("wy_186016", replayRes.getOrThrow().resolvedTrack.id)
        assertTrue("Route memory replay should finish near-instantly (<500ms), actual=${replayElapsedMs}ms", replayElapsedMs < 500L)
        assertEquals("Route memory replay must not trigger cross-platform search", hitsBeforeReplay, searchHits.get())
    }

    @Test
    fun fastPrimaryNeverTriggersHedgeOrCrossPlatformSearch() = runBlocking {
        val searchHits = AtomicInteger(0)
        val client = emptySearchClient(searchHits)
        val altWy = trackWy(id = "wy_unused_alt")
        val origTx = trackTx(id = "tx_fast_ok", alternates = listOf(altWy))
        val src0 = testSource("src_0", priority = 0)
        val src1 = testSource("src_1", priority = 1)
        val altRequested = AtomicBoolean(false)

        val manager = UserApiManager.createForTesting(
            httpClient = client,
            aggregator = MusicAggregator(client),
            sources = listOf(src0, src1),
            fetchStreamUrl = { cand, _ ->
                if (cand.track.source != MusicSource.TX) {
                    altRequested.set(true)
                }
                delay(120L)
                Result.success("https://cdn.example.com/tx_fast.flac")
            }
        )

        val res = manager.resolveStream(origTx, AudioQuality.FLAC, allowCrossPlatformFallback = true)
        assertTrue(res.isSuccess)
        assertEquals("tx_fast_ok", res.getOrThrow().resolvedTrack.id)
        assertFalse(res.getOrThrow().switchedPlatform)
        assertFalse("Fast primary (<1s) must NEVER trigger alternate track resolution", altRequested.get())
        assertEquals("Fast primary with 0 misses must emit 0 cross-platform search requests", 0, searchHits.get())
    }

    @Test
    fun pureWeakNetworkSlowPrimaryWithoutExplicitMissesDoesNotPrematurelyHedge() = runBlocking {
        val searchHits = AtomicInteger(0)
        val client = emptySearchClient(searchHits)
        val altWy = trackWy(id = "wy_should_not_hedge")
        val origTx = trackTx(id = "tx_weak_slow", alternates = listOf(altWy))
        val src0 = testSource("src_0", priority = 0)
        val altRequested = AtomicBoolean(false)

        val manager = UserApiManager.createForTesting(
            httpClient = client,
            aggregator = MusicAggregator(client),
            sources = listOf(src0),
            fetchStreamUrl = { cand, _ ->
                if (cand.track.source != MusicSource.TX) {
                    altRequested.set(true)
                    Result.success("https://cdn.example.com/wy_alt.flac")
                } else {
                    // Exceeds CROSS_PLATFORM_HEDGE_DELAY_MS (2.2s) with 0 explicit misses (pure slow network)
                    delay(2_600L)
                    Result.success("https://cdn.example.com/tx_slow_but_ok.flac")
                }
            }
        )

        val res = manager.resolveStream(origTx, AudioQuality.FLAC, allowCrossPlatformFallback = true)
        assertTrue(res.isSuccess)
        assertEquals("tx_weak_slow", res.getOrThrow().resolvedTrack.id)
        assertFalse(res.getOrThrow().switchedPlatform)
        assertFalse(
            "Pure weak-network slow primary (explicitResourceMissCount == 0) must NOT trigger premature hedge",
            altRequested.get()
        )
        assertEquals(
            "Pure weak-network slow primary (explicitResourceMissCount == 0) must emit 0 cross-platform searches",
            0,
            searchHits.get()
        )
    }

    @Test
    fun stage0TimeoutPreservesHintAndStaleHintMissDoesNotPolluteWeakNetworkClassification() = runBlocking {
        val altWy = trackWy(id = "wy_6001")
        val origTx = trackTx(id = "tx_6001")
        val src0 = testSource("src_0", priority = 0)
        val src1 = testSource("src_1", priority = 1)
        val client = emptySearchClient()

        // 1. Brief timeout on remembered route must NOT evict hint, and Phase B recovers
        val timeoutStore = TrackRouteMemoryStore(baseDir = null)
        timeoutStore.record(origTx.id, "src_0", origTx)
        val attempts = AtomicInteger(0)
        val timeoutManager = UserApiManager.createForTesting(
            httpClient = client,
            aggregator = MusicAggregator(client),
            sources = listOf(src0),
            fetchStreamUrl = { _, _ ->
                if (attempts.incrementAndGet() == 1) {
                    Result.failure(IllegalStateException("请求超时"))
                } else {
                    Result.success("https://cdn.example.com/recovered_after_stage0_timeout.mp3")
                }
            },
            routeMemoryStore = timeoutStore
        )
        val recovered = timeoutManager.resolveStream(origTx, AudioQuality.Q128K, allowCrossPlatformFallback = false)
        assertTrue("Early Phase B must still recover after Stage 0 timeout", recovered.isSuccess)
        assertEquals(2, attempts.get())
        assertEquals("src_0", timeoutStore.get(origTx.id)?.sourceId)

        // 2. Stage 0 timeout when all subsequent retries also time out -> preserves hint & WeakNetworkResolveException
        val allTimeoutStore = TrackRouteMemoryStore(baseDir = null)
        allTimeoutStore.record(origTx.id, "src_0", origTx)
        val allTimeoutManager = UserApiManager.createForTesting(
            httpClient = client,
            aggregator = MusicAggregator(client),
            sources = listOf(src0),
            fetchStreamUrl = { _, _ -> Result.failure(IllegalStateException("请求超时")) },
            routeMemoryStore = allTimeoutStore
        )
        val failTimeout = allTimeoutManager.resolveStream(origTx, AudioQuality.Q128K, allowCrossPlatformFallback = false)
        assertTrue(failTimeout.isFailure)
        assertTrue(
            "All-timeout after Stage 0 timeout must still surface WeakNetworkResolveException",
            failTimeout.exceptionOrNull() is UserApiManager.WeakNetworkResolveException
        )
        assertNotNull("Brief network timeout in Stage 0 must NOT evict route hint", allTimeoutStore.get(origTx.id))

        // 3. Stale cross-platform hint explicit miss in Stage 0 must evict hint WITHOUT polluting
        //    Phase A's weak-network WeakNetworkResolveException classification on original track!
        val staleStore = TrackRouteMemoryStore(baseDir = null)
        staleStore.record(origTx.id, "src_1", altWy)
        val staleThenWeakManager = UserApiManager.createForTesting(
            httpClient = client,
            aggregator = MusicAggregator(client),
            sources = listOf(src0, src1),
            fetchStreamUrl = { cand, _ ->
                if (cand.source.id == "src_1" && cand.track.id == "wy_6001") {
                    Result.failure(IllegalStateException("404 不存在"))
                } else {
                    Result.failure(IllegalStateException("请求超时"))
                }
            },
            routeMemoryStore = staleStore
        )
        val staleWeakRes = staleThenWeakManager.resolveStream(
            track = origTx,
            preferredQuality = AudioQuality.Q128K,
            allowCrossPlatformFallback = true
        )
        assertTrue(staleWeakRes.isFailure)
        assertNull("Stale cross-platform hint must be evicted on 404", staleStore.get(origTx.id))
        assertTrue(
            "Pure weak-network timeout on primary after stale Stage 0 eviction must still emit WeakNetworkResolveException",
            staleWeakRes.exceptionOrNull() is UserApiManager.WeakNetworkResolveException
        )
    }

    @Test
    fun routeMemoryStoreCoalescesAsyncDebouncedWritesToDiskWithoutBlockingCaller() = runBlocking {
        val dir = Files.createTempDirectory("lx_route_async_test_").toFile()
        try {
            val store = TrackRouteMemoryStore(baseDir = dir)
            for (i in 0 until 20) {
                store.record("async_$i", "src_async", trackTx(id = "async_$i"))
            }
            val file = File(dir, TrackRouteMemoryStore.FILE_NAME)
            var appeared = false
            for (step in 0 until 40) {
                if (file.exists() && file.length() > 0L) {
                    val reloaded = TrackRouteMemoryStore(baseDir = dir)
                    if (reloaded.get("async_19")?.sourceId == "src_async") {
                        appeared = true
                        break
                    }
                }
                delay(50L)
            }
            assertTrue("Async debounced persistence must write coalesced snapshot to disk", appeared)
            val finalReload = TrackRouteMemoryStore(baseDir = dir)
            assertEquals("src_async", finalReload.get("async_0")?.sourceId)
            assertEquals("src_async", finalReload.get("async_19")?.sourceId)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun stage0DoesNotPrematurelyPruneHintBefore128kOnVipMissPlusTimeoutOrFastDeadlineExpiry() = runBlocking {
        val client = emptySearchClient()

        // 1. Remembered source rejects FLAC as VIP (non-deterministic miss), then 320k times out before 128k runs.
        //    Stage 0 must NOT prune hintTrackKey or evict hint, allowing Phase B to reach playable 128k!
        val vipTrack = trackTx(id = "tx_vip_128k")
        val srcVip = testSource("src_vip", priority = 0, platforms = mapOf("tx" to listOf("128k", "320k", "flac")))
        val vipStore = TrackRouteMemoryStore(baseDir = null)
        vipStore.record(vipTrack.id, srcVip.id, vipTrack)

        val vipQualityCalls = CopyOnWriteArrayList<String>()
        val vip320Attempts = AtomicInteger(0)
        val vipManager = UserApiManager.createForTesting(
            httpClient = client,
            aggregator = MusicAggregator(client),
            sources = listOf(srcVip),
            fetchStreamUrl = { cand, _ ->
                vipQualityCalls.add(cand.quality.lxType)
                when (cand.quality) {
                    AudioQuality.FLAC -> Result.failure(IllegalStateException("当前音质需要VIP"))
                    AudioQuality.Q320K -> {
                        if (vip320Attempts.incrementAndGet() == 1) {
                            Result.failure(IllegalStateException("请求超时"))
                        } else {
                            Result.failure(IllegalStateException("当前音质需要VIP"))
                        }
                    }
                    AudioQuality.Q128K -> Result.success("https://cdn.example.com/tx_vip_128k.mp3")
                    else -> Result.failure(IllegalStateException("不支持"))
                }
            },
            routeMemoryStore = vipStore
        )

        val vipRes = vipManager.resolveStream(vipTrack, AudioQuality.FLAC, allowCrossPlatformFallback = false)
        assertTrue("Stage 0 VIP miss + 320k timeout must not block Phase B from reaching 128k", vipRes.isSuccess)
        assertEquals(AudioQuality.Q128K, vipRes.getOrThrow().quality)
        assertEquals("src_vip", vipRes.getOrThrow().sourceId)
        assertTrue("128k tier must have been reached", "128k" in vipQualityCalls)
        assertEquals("Route hint must remain intact for src_vip", "src_vip", vipStore.get(vipTrack.id)?.sourceId)

        // 2. Remembered source rejects FLAC (1.45s) and 320k (1.40s) as VIP, leaving <250ms before Stage 0's 3.0s
        //    fastDeadline so raceFirstValid skips 128k (stage0Misses == 2, stage0Timeouts == 0, now < fastDeadline!).
        //    Stage 0 must NOT prune hintTrackKey or evict hint, allowing Phase A to immediately recover on 128k!
        val slowVipTrack = trackTx(id = "tx_slow_vip_128k")
        val srcSlowVip = testSource("src_slow_vip", priority = 0, platforms = mapOf("tx" to listOf("128k", "320k", "flac")))
        val slowVipStore = TrackRouteMemoryStore(baseDir = null)
        slowVipStore.record(slowVipTrack.id, srcSlowVip.id, slowVipTrack)

        val slowFlacAttempts = AtomicInteger(0)
        val slow320Attempts = AtomicInteger(0)
        val slowVipManager = UserApiManager.createForTesting(
            httpClient = client,
            aggregator = MusicAggregator(client),
            sources = listOf(srcSlowVip),
            fetchStreamUrl = { cand, _ ->
                when (cand.quality) {
                    AudioQuality.FLAC -> {
                        if (slowFlacAttempts.incrementAndGet() == 1) {
                            delay(1_450L)
                        }
                        Result.failure(IllegalStateException("VIP专属音质"))
                    }
                    AudioQuality.Q320K -> {
                        if (slow320Attempts.incrementAndGet() == 1) {
                            delay(1_400L)
                        }
                        Result.failure(IllegalStateException("VIP专属音质"))
                    }
                    AudioQuality.Q128K -> Result.success("https://cdn.example.com/tx_slow_vip_128k.mp3")
                    else -> Result.failure(IllegalStateException("不支持"))
                }
            },
            routeMemoryStore = slowVipStore
        )

        val slowVipRes = slowVipManager.resolveStream(slowVipTrack, AudioQuality.FLAC, allowCrossPlatformFallback = false)
        assertTrue("Stage 0 near-deadline cutoff after VIP misses must still allow Phase A 128k", slowVipRes.isSuccess)
        assertEquals(AudioQuality.Q128K, slowVipRes.getOrThrow().quality)
        assertEquals("src_slow_vip", slowVipRes.getOrThrow().sourceId)
        assertEquals("src_slow_vip", slowVipStore.get(slowVipTrack.id)?.sourceId)
    }
}
