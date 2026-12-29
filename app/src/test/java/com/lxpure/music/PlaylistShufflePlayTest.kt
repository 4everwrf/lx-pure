package com.lxpure.music

import android.app.Application
import coil.ImageLoader
import com.lxpure.music.core.download.DownloadManager
import com.lxpure.music.core.musicsdk.MusicAggregator
import com.lxpure.music.core.network.EffectiveQualityDecision
import com.lxpure.music.core.network.NetworkQualityAdvisor
import com.lxpure.music.core.player.MediaCacheManager
import com.lxpure.music.core.player.PlaybackStartDispatchForTesting
import com.lxpure.music.core.player.PlayerController
import com.lxpure.music.core.player.PlayerState
import com.lxpure.music.core.userapi.UserApiManager
import com.lxpure.music.data.local.DownloadDao
import com.lxpure.music.data.local.DownloadEntity
import com.lxpure.music.data.local.PlaybackSessionStore
import com.lxpure.music.data.local.SettingsDataStore
import com.lxpure.music.data.repository.LibraryRepository
import com.lxpure.music.domain.model.AppSettings
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.PlaybackQueueSource
import com.lxpure.music.domain.model.QueueSourceType
import com.lxpure.music.domain.model.RepeatMode
import com.lxpure.music.domain.model.Track
import com.lxpure.music.domain.model.UserApiRuntimeStatus
import com.lxpure.music.domain.model.UserApiSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

class PlaylistShufflePlayTest {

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

    private fun createMockHttpClient(): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"code": 200}""".toResponseBody("application/json; charset=utf-8".toMediaType()))
                    .build()
            })
            .build()

    private class FakeDownloadDao : DownloadDao {
        private val records = linkedMapOf<String, DownloadEntity>()
        override fun observeAll(): Flow<List<DownloadEntity>> = flowOf(records.values.toList())
        override suspend fun getById(trackId: String): DownloadEntity? = records[trackId]
        override suspend fun getInProgressOnce(): List<DownloadEntity> = emptyList()
        override suspend fun getCompletedOnce(): List<DownloadEntity> = emptyList()
        override suspend fun countCompletedOnce(): Int = 0
        override suspend fun upsert(entity: DownloadEntity) {
            records[entity.trackId] = entity
        }
        override suspend fun delete(trackId: String) {
            records.remove(trackId)
        }
    }

    private fun testSource(id: String = "src_shuffle"): UserApiSource = UserApiSource(
        id = id,
        name = "TestSource-$id",
        description = "",
        version = "1.0.0",
        author = "dev",
        homepage = "",
        script = "/* $id */",
        sourceUrl = null,
        enabled = true,
        priority = 0,
        status = UserApiRuntimeStatus.READY,
        supportedPlatforms = mapOf("wy" to listOf("128k", "320k", "flac", "flac24bit"))
    )

    private fun track(id: String, title: String = "Song-$id", durationMs: Long = 220_000L): Track = Track(
        id = id,
        title = title,
        artist = "Artist-$id",
        album = "Album-$id",
        source = MusicSource.WY,
        songmid = id,
        durationMs = durationMs
    )

    private fun samplePlaylist(count: Int = 6, prefix: String = "tr"): List<Track> =
        List(count) { idx -> track(id = "${prefix}_$idx", title = "Track $idx") }

    private data class TestHarness(
        val controller: PlayerController,
        val sessionStore: PlaybackSessionStore,
        val resolveCalls: CopyOnWriteArrayList<String>,
        val startedPlaybacks: CopyOnWriteArrayList<PlaybackStartDispatchForTesting>
    )

    private fun createTestHarness(
        fetchStreamUrl: suspend (String) -> Result<String> = { id ->
            Result.success("https://cdn.example.com/$id.flac")
        }
    ): TestHarness {
        val tempRoot = Files.createTempDirectory("lx_playlist_shuffle_test").toFile().apply {
            deleteOnExit()
        }
        val sessionDir = File(tempRoot, "session").apply { mkdirs() }
        val downloadDir = File(tempRoot, "downloads").apply { mkdirs() }
        val httpClient = createMockHttpClient()
        val aggregator = MusicAggregator(httpClient)
        val resolveCalls = CopyOnWriteArrayList<String>()
        val apiManager = UserApiManager.createForTesting(
            httpClient = httpClient,
            aggregator = aggregator,
            sources = listOf(testSource()),
            fetchStreamUrl = { cand, _ ->
                resolveCalls.add("${cand.source.id}:${cand.track.id}:${cand.quality.lxType}")
                fetchStreamUrl(cand.track.id)
            }
        )
        val downloadManager = DownloadManager.createForTesting(
            downloadDir = downloadDir,
            downloadDao = FakeDownloadDao(),
            httpClient = httpClient,
            userApiManager = apiManager
        )
        val sessionStore = PlaybackSessionStore(sessionDir)
        val settingsFlow = MutableStateFlow(AppSettings())
        val startedPlaybacks = CopyOnWriteArrayList<PlaybackStartDispatchForTesting>()
        val controller = PlayerController.createForTesting(
            context = allocateStub(Application::class.java),
            imageLoader = createDummyImageLoader(),
            networkAdvisor = allocateStub(NetworkQualityAdvisor::class.java),
            mediaCacheManager = allocateStub(MediaCacheManager::class.java),
            settingsDataStore = allocateStub(SettingsDataStore::class.java),
            libraryRepository = allocateStub(LibraryRepository::class.java),
            playbackSessionStore = sessionStore,
            userApiManager = apiManager,
            musicAggregator = aggregator,
            downloadManager = downloadManager,
            mainDispatcher = Dispatchers.Unconfined,
            settingsFlow = settingsFlow,
            qualityDecisionOverride = { appSettings ->
                EffectiveQualityDecision(appSettings.preferredQuality, downgradedForCellular = false)
            },
            onStartPlaybackForTesting = { dispatch ->
                startedPlaybacks.add(dispatch)
            }
        )
        return TestHarness(
            controller = controller,
            sessionStore = sessionStore,
            resolveCalls = resolveCalls,
            startedPlaybacks = startedPlaybacks
        )
    }

    // =========================================================================
    // 1. pickShuffleStartIndex boundary tests
    // =========================================================================

    @Test
    fun pickShuffleStartIndexHandlesEmptySingleNoCurrentAvoidCurrentAndAllDuplicateIds() {
        val seeded = Random(2026)

        // Empty list -> -1
        assertEquals(-1, PlayerController.pickShuffleStartIndex(emptyList(), null, seeded))
        assertEquals(-1, PlayerController.pickShuffleStartIndex(emptyList(), "tr_0", seeded))

        // Single track -> always 0 regardless of currentTrackId
        val single = listOf(track("only_1"))
        assertEquals(0, PlayerController.pickShuffleStartIndex(single, null, seeded))
        assertEquals(0, PlayerController.pickShuffleStartIndex(single, "only_1", seeded))
        assertEquals(0, PlayerController.pickShuffleStartIndex(single, "other_id", seeded))

        // Multi-track with no active track -> covers every index across repeated draws
        val tracks = samplePlaylist(5)
        val seenWithoutCurrent = mutableSetOf<Int>()
        repeat(200) {
            val idx = PlayerController.pickShuffleStartIndex(tracks, null, seeded)
            assertTrue("Index $idx out of bounds", idx in tracks.indices)
            seenWithoutCurrent.add(idx)
        }
        assertEquals("Should cover all indices uniformly when no track is playing", tracks.indices.toSet(), seenWithoutCurrent)

        // Multi-track with active track -> never picks currentTrackId and covers all remaining indices
        val currentId = tracks[2].id
        val seenWithCurrent = mutableSetOf<Int>()
        repeat(200) {
            val idx = PlayerController.pickShuffleStartIndex(tracks, currentId, seeded)
            assertTrue(idx in tracks.indices)
            assertNotEquals("Must avoid currently playing track ID", currentId, tracks[idx].id)
            seenWithCurrent.add(idx)
        }
        assertEquals(setOf(0, 1, 3, 4), seenWithCurrent)

        // Partial duplicate IDs -> avoids ALL indices matching currentTrackId
        val partialDupes = listOf(
            track("dup", "Dup A"),
            track("unique_1", "U1"),
            track("dup", "Dup B"),
            track("unique_2", "U2")
        )
        val seenPartialDupes = mutableSetOf<Int>()
        repeat(100) {
            val idx = PlayerController.pickShuffleStartIndex(partialDupes, "dup", seeded)
            assertNotEquals("dup", partialDupes[idx].id)
            seenPartialDupes.add(idx)
        }
        assertEquals(setOf(1, 3), seenPartialDupes)

        // All duplicate IDs matching currentTrackId -> falls back cleanly across all valid indices without crashing
        val allDupes = List(4) { i -> track("same_id", "Copy $i") }
        val seenAllDupes = mutableSetOf<Int>()
        repeat(100) {
            val idx = PlayerController.pickShuffleStartIndex(allDupes, "same_id", seeded)
            assertTrue("Fallback index $idx must remain in bounds", idx in allDupes.indices)
            seenAllDupes.add(idx)
        }
        assertEquals(allDupes.indices.toSet(), seenAllDupes)
    }

    // =========================================================================
    // 2. shufflePlayTracks from all 4 RepeatModes + QueueNavigator + persistence
    // =========================================================================

    @Test
    fun shufflePlayTracksFromAllRepeatModesSwitchesToShuffleTraversesFullQueueAndPersists() = runBlocking {
        val tracks = samplePlaylist(6, prefix = "shuf")
        val source = PlaybackQueueSource(
            type = QueueSourceType.USER_PLAYLIST,
            title = "随机歌单",
            userPlaylistId = 42L
        )

        for ((modeIndex, initialMode) in RepeatMode.entries.withIndex()) {
            val harness = createTestHarness()
            // Seed currently playing track[2] in initialMode
            harness.controller.seedPlaybackStateForTesting(
                state = PlayerState(
                    queue = tracks,
                    currentIndex = 2,
                    queueSource = PlaybackQueueSource(QueueSourceType.FAVORITES, "我喜欢的"),
                    repeatMode = initialMode,
                    isPlaying = true
                )
            )

            harness.controller.shufflePlayTracks(tracks, source, Random(100 + modeIndex))
            harness.controller.awaitSessionPersistenceForTesting()

            val state = harness.controller.state.value
            assertEquals("From $initialMode must switch to SHUFFLE", RepeatMode.SHUFFLE, state.repeatMode)
            assertEquals("Full queue must be replaced intact", tracks, state.queue)
            assertEquals("queueSource must be preserved", source, state.queueSource)
            assertTrue("Start index must be valid", state.currentIndex in tracks.indices)
            assertNotEquals(
                "From $initialMode multi-track shuffle must avoid currently playing track",
                tracks[2].id,
                state.currentTrack?.id
            )
            assertTrue(state.isPlaying)
            assertTrue(harness.controller.hasNext())
            assertTrue(harness.controller.hasPrevious())
            assertTrue(harness.controller.hasHandledLaunchAutoPlayForTesting())

            // Verify PlaybackSessionStore persisted SHUFFLE mode, queue, start index & queueSource
            val persisted = harness.sessionStore.loadSession()
            assertNotNull("Session must be persisted after shufflePlayTracks", persisted)
            assertEquals(RepeatMode.SHUFFLE, persisted!!.repeatMode)
            assertEquals(tracks, persisted.queue)
            assertEquals(state.currentIndex, persisted.currentIndex)
            assertEquals(source, persisted.queueSource)

            // Verify QueueNavigator first round visits every single track with no omissions and no adjacent repeats
            val firstRound = mutableListOf(state.currentIndex)
            var prevIdx = state.currentIndex
            repeat(tracks.size - 1) {
                harness.controller.next()
                val curIdx = harness.controller.state.value.currentIndex
                assertTrue(curIdx in tracks.indices)
                assertNotEquals("Adjacent shuffle tracks must not repeat", prevIdx, curIdx)
                firstRound.add(curIdx)
                prevIdx = curIdx
            }
            assertEquals(
                "First shuffle round from $initialMode must visit all tracks once",
                tracks.indices.toSet(),
                firstRound.toSet()
            )
            assertEquals(tracks.size, firstRound.size)

            // Cross into second round: first track of round 2 must not repeat last track of round 1
            harness.controller.next()
            val round2First = harness.controller.state.value.currentIndex
            assertNotEquals("Cross-round boundary must not repeat adjacent track", prevIdx, round2First)

            // Previous steps back to the exact prior played track
            harness.controller.previous()
            assertEquals(prevIdx, harness.controller.state.value.currentIndex)
        }
    }

    @Test
    fun shufflePlayTracksSingleTrackQueueSetsShuffleModeAndStartsAtZero() = runBlocking {
        val harness = createTestHarness()
        val single = listOf(track("solo_0", "Solo"))
        val source = PlaybackQueueSource(QueueSourceType.DOWNLOADS, "离线下载")

        harness.controller.seedPlaybackStateForTesting(
            state = PlayerState(repeatMode = RepeatMode.SINGLE_LOOP)
        )
        harness.controller.shufflePlayTracks(single, source, Random(7))
        harness.controller.awaitSessionPersistenceForTesting()

        val state = harness.controller.state.value
        assertEquals(RepeatMode.SHUFFLE, state.repeatMode)
        assertEquals(single, state.queue)
        assertEquals(0, state.currentIndex)
        assertEquals(source, state.queueSource)

        val persisted = harness.sessionStore.loadSession()
        assertNotNull(persisted)
        assertEquals(RepeatMode.SHUFFLE, persisted!!.repeatMode)
        assertEquals(0, persisted.currentIndex)
    }

    // =========================================================================
    // 3. Empty list no-op for shufflePlayTracks & playAllTracks
    // =========================================================================

    @Test
    fun emptyListIsCompleteNoOpForShufflePlayTracksAndPlayAllTracks() = runBlocking {
        val existingTracks = samplePlaylist(3, prefix = "keep")
        val existingSource = PlaybackQueueSource(QueueSourceType.FAVORITES, "我喜欢的")

        for (mode in RepeatMode.entries) {
            val harness = createTestHarness()
            harness.controller.seedPlaybackStateForTesting(
                state = PlayerState(
                    queue = existingTracks,
                    currentIndex = 1,
                    queueSource = existingSource,
                    repeatMode = mode,
                    positionMs = 33_000L,
                    durationMs = 220_000L,
                    isPlaying = true
                )
            )
            val before = harness.controller.state.value

            harness.controller.shufflePlayTracks(
                emptyList(),
                PlaybackQueueSource(QueueSourceType.HISTORY, "最近播放")
            )
            assertEquals("shufflePlayTracks(empty) must not mutate state ($mode)", before, harness.controller.state.value)
            assertTrue(harness.resolveCalls.isEmpty())
            assertTrue(harness.startedPlaybacks.isEmpty())

            harness.controller.playAllTracks(
                emptyList(),
                PlaybackQueueSource(QueueSourceType.LOCAL, "本地音乐")
            )
            assertEquals("playAllTracks(empty) must not mutate state ($mode)", before, harness.controller.state.value)
            assertTrue(harness.resolveCalls.isEmpty())
            assertTrue(harness.startedPlaybacks.isEmpty())
        }
    }

    // =========================================================================
    // 4. playAllTracks contract across all 4 RepeatModes
    // =========================================================================

    @Test
    fun playAllTracksFollowsRepeatModeContractStartsAtIndexZeroAndPersists() = runBlocking {
        val tracks = samplePlaylist(4, prefix = "all")
        val source = PlaybackQueueSource(QueueSourceType.FAVORITES, "我喜欢的")
        val expectedModeMapping = listOf(
            RepeatMode.LIST_LOOP to RepeatMode.LIST_LOOP,
            RepeatMode.SEQUENTIAL to RepeatMode.SEQUENTIAL,
            RepeatMode.SHUFFLE to RepeatMode.LIST_LOOP,
            RepeatMode.SINGLE_LOOP to RepeatMode.LIST_LOOP
        )

        for ((initialMode, expectedMode) in expectedModeMapping) {
            val harness = createTestHarness()
            harness.controller.seedPlaybackStateForTesting(
                state = PlayerState(
                    queue = tracks,
                    currentIndex = 3,
                    queueSource = PlaybackQueueSource(QueueSourceType.HISTORY, "最近播放"),
                    repeatMode = initialMode
                )
            )

            harness.controller.playAllTracks(tracks, source)
            harness.controller.awaitSessionPersistenceForTesting()

            val state = harness.controller.state.value
            assertEquals("playAllTracks from $initialMode must transition to $expectedMode", expectedMode, state.repeatMode)
            assertEquals("playAllTracks must always start at index 0", 0, state.currentIndex)
            assertEquals(tracks, state.queue)
            assertEquals(source, state.queueSource)
            assertEquals("all_0", harness.startedPlaybacks.last().track.id)

            // Verify navigation follows ordered playback (0 -> 1 -> 2) rather than leftover shuffle order
            harness.controller.next()
            assertEquals(1, harness.controller.state.value.currentIndex)
            harness.controller.next()
            assertEquals(2, harness.controller.state.value.currentIndex)

            // Verify persisted repeatMode matches expectedMode
            harness.controller.awaitSessionPersistenceForTesting()
            val persisted = harness.sessionStore.loadSession()
            assertNotNull(persisted)
            assertEquals(expectedMode, persisted!!.repeatMode)
            assertEquals(source, persisted.queueSource)
        }
    }

    // =========================================================================
    // 5. Regression guards: playTracks preserves repeatMode, rapid double-tap
    //    guard respects repeatMode transitions, and A1 adversarial alternating calls
    // =========================================================================

    @Test
    fun singleTrackClickPlayTracksNeverMutatesRepeatMode() = runBlocking {
        val tracks = samplePlaylist(4, prefix = "click")
        val source = PlaybackQueueSource(QueueSourceType.LOCAL, "本地音乐")

        for (mode in listOf(RepeatMode.SHUFFLE, RepeatMode.SINGLE_LOOP, RepeatMode.SEQUENTIAL, RepeatMode.LIST_LOOP)) {
            val harness = createTestHarness()
            harness.controller.seedPlaybackStateForTesting(
                state = PlayerState(repeatMode = mode)
            )

            harness.controller.playTracks(tracks, startIndex = 2, queueSource = source)
            harness.controller.awaitSessionPersistenceForTesting()

            val state = harness.controller.state.value
            assertEquals("playTracks must never alter $mode", mode, state.repeatMode)
            assertEquals(2, state.currentIndex)
            assertEquals("click_2", state.currentTrack?.id)
            assertEquals(tracks, state.queue)
            assertEquals(source, state.queueSource)
        }
    }

    @Test
    fun rapidDoubleTapGuardDoesNotSwallowRepeatModeChangesWhileAwaitingMediaLoad() = runBlocking {
        val gateChannel = Channel<CompletableDeferred<Result<String>>>(Channel.UNLIMITED)
        val harness = createTestHarness(
            fetchStreamUrl = {
                val gate = CompletableDeferred<Result<String>>()
                gateChannel.trySend(gate)
                gate.await()
            }
        )
        val singleTrack = listOf(track("single_guard", "Single Guard"))
        val source = PlaybackQueueSource(QueueSourceType.USER_PLAYLIST, "单曲歌单", userPlaylistId = 9L)

        // 1. Start in LIST_LOOP -> enters isAwaitingMediaLoad = true
        harness.controller.playAllTracks(singleTrack, source)
        val gate1 = withTimeout(5_000L) { gateChannel.receive() }
        assertTrue("Must be awaiting media load", harness.controller.isTransitioningOrRecovering())
        assertEquals(RepeatMode.LIST_LOOP, harness.controller.state.value.repeatMode)
        assertEquals(1, harness.resolveCalls.size)

        // 2. Identical rapid double-tap in SAME mode (LIST_LOOP) IS coalesced
        harness.controller.playAllTracks(singleTrack, source)
        assertEquals(RepeatMode.LIST_LOOP, harness.controller.state.value.repeatMode)
        assertEquals("Same-mode duplicate tap should be coalesced", 1, harness.resolveCalls.size)

        // 3. Switching mode (LIST_LOOP -> SHUFFLE) while awaiting MUST NOT be swallowed!
        harness.controller.shufflePlayTracks(singleTrack, source, Random(1))
        val gate2 = withTimeout(5_000L) { gateChannel.receive() }
        assertEquals("Mode change LIST_LOOP -> SHUFFLE must not be swallowed", RepeatMode.SHUFFLE, harness.controller.state.value.repeatMode)
        assertEquals("New resolve must be launched on mode switch", 2, harness.resolveCalls.size)
        assertTrue(harness.controller.isTransitioningOrRecovering())

        // 4. Duplicate shuffle tap while ALREADY awaiting in SHUFFLE IS coalesced
        harness.controller.shufflePlayTracks(singleTrack, source, Random(2))
        assertEquals("Same-mode duplicate shuffle tap should be coalesced", 2, harness.resolveCalls.size)

        // 5. Switching back (SHUFFLE -> LIST_LOOP) while awaiting MUST NOT be swallowed!
        harness.controller.playAllTracks(singleTrack, source)
        val gate3 = withTimeout(5_000L) { gateChannel.receive() }
        assertEquals("Mode change SHUFFLE -> LIST_LOOP must not be swallowed", RepeatMode.LIST_LOOP, harness.controller.state.value.repeatMode)
        assertEquals("Step 4 was coalesced and Step 5 launched 3rd resolve", 3, harness.resolveCalls.size)

        // Complete all gates (including stale cancelled ones); only the final request should dispatch playback
        gate1.complete(Result.success("https://cdn.example.com/stale0.flac"))
        gate2.complete(Result.success("https://cdn.example.com/stale1.flac"))
        gate3.complete(Result.success("https://cdn.example.com/final.flac"))
        harness.controller.awaitSessionPersistenceForTesting()

        assertFalse(harness.controller.isTransitioningOrRecovering())
        assertEquals(RepeatMode.LIST_LOOP, harness.controller.state.value.repeatMode)
        assertEquals(1, harness.startedPlaybacks.size)
        assertEquals("https://cdn.example.com/final.flac", harness.startedPlaybacks.single().mediaUri)
        val persisted = harness.sessionStore.loadSession()
        assertNotNull(persisted)
        assertEquals(RepeatMode.LIST_LOOP, persisted!!.repeatMode)
    }

    @Test
    fun adversarialRapidAlternatingPlayAllShuffleAndSingleTrackClicksStayConsistentA1() = runBlocking {
        // Phase A: Immediate-resolution rapid alternating calls across playlists
        run {
            val harness = createTestHarness()
            val listA = samplePlaylist(5, prefix = "a")
            val listB = samplePlaylist(7, prefix = "b")
            val srcA = PlaybackQueueSource(QueueSourceType.FAVORITES, "我喜欢的")
            val srcB = PlaybackQueueSource(QueueSourceType.ONLINE_PLAYLIST, "精选歌单")
            val rng = Random(202604)

            repeat(15) { step ->
                when (step % 4) {
                    0 -> {
                        harness.controller.shufflePlayTracks(listA, srcA, rng)
                        assertEquals(RepeatMode.SHUFFLE, harness.controller.state.value.repeatMode)
                        assertEquals(listA, harness.controller.state.value.queue)
                        assertEquals(srcA, harness.controller.state.value.queueSource)
                    }
                    1 -> {
                        harness.controller.playAllTracks(listB, srcB)
                        assertEquals(RepeatMode.LIST_LOOP, harness.controller.state.value.repeatMode)
                        assertEquals(0, harness.controller.state.value.currentIndex)
                        assertEquals(listB, harness.controller.state.value.queue)
                        assertEquals(srcB, harness.controller.state.value.queueSource)
                    }
                    2 -> {
                        val modeBefore = harness.controller.state.value.repeatMode
                        harness.controller.playTracks(listA, startIndex = 3, queueSource = srcA)
                        assertEquals(modeBefore, harness.controller.state.value.repeatMode)
                        assertEquals(3, harness.controller.state.value.currentIndex)
                        assertEquals("a_3", harness.controller.state.value.currentTrack?.id)
                    }
                    else -> {
                        harness.controller.shufflePlayTracks(listB, srcB, rng)
                        assertEquals(RepeatMode.SHUFFLE, harness.controller.state.value.repeatMode)
                        assertEquals(listB, harness.controller.state.value.queue)
                        assertEquals(srcB, harness.controller.state.value.queueSource)
                        assertTrue(harness.controller.state.value.currentIndex in listB.indices)
                    }
                }
            }

            // Final call is step=14 -> step % 4 == 2 -> playTracks(listA, 3) preserving SHUFFLE from step=11?
            // Let's explicitly end on shufflePlayTracks(listB) and verify full consistency + navigation + persistence
            harness.controller.shufflePlayTracks(listB, srcB, rng)
            harness.controller.awaitSessionPersistenceForTesting()

            val finalState = harness.controller.state.value
            assertEquals(RepeatMode.SHUFFLE, finalState.repeatMode)
            assertEquals(listB, finalState.queue)
            assertEquals(srcB, finalState.queueSource)
            assertTrue(finalState.currentIndex in listB.indices)
            assertEquals(finalState.currentTrack?.id, harness.startedPlaybacks.last().track.id)

            val visited = mutableSetOf(finalState.currentIndex)
            repeat(listB.size - 1) {
                harness.controller.next()
                visited.add(harness.controller.state.value.currentIndex)
            }
            assertEquals(listB.indices.toSet(), visited)

            harness.controller.awaitSessionPersistenceForTesting()
            val persisted = harness.sessionStore.loadSession()
            assertNotNull(persisted)
            assertEquals(RepeatMode.SHUFFLE, persisted!!.repeatMode)
            assertEquals(listB, persisted.queue)
            assertEquals(srcB, persisted.queueSource)
        }

        // Phase B: Pending async stream resolutions completed out-of-order during rapid alternating taps
        run {
            val gateChannel = Channel<Pair<String, CompletableDeferred<Result<String>>>>(Channel.UNLIMITED)
            val harness = createTestHarness(
                fetchStreamUrl = { trackId ->
                    val deferred = CompletableDeferred<Result<String>>()
                    gateChannel.trySend(trackId to deferred)
                    deferred.await()
                }
            )
            val listA = samplePlaylist(5, prefix = "async_a")
            val listB = samplePlaylist(5, prefix = "async_b")
            val srcA = PlaybackQueueSource(QueueSourceType.FAVORITES, "我喜欢的")
            val srcB = PlaybackQueueSource(QueueSourceType.LEADERBOARD, "飙升榜")

            // Let first resolve enter fetchStreamUrl so a real in-flight request gets superseded
            harness.controller.playAllTracks(listA, srcA)
            val staleGates = mutableListOf(withTimeout(5_000L) { gateChannel.receive() })

            // Fire rapid alternating transitions while first request is still pending
            harness.controller.shufflePlayTracks(listA, srcA, Random(55))
            harness.controller.playTracks(listA, startIndex = 4, queueSource = srcA)
            harness.controller.playAllTracks(listA, srcA)
            harness.controller.shufflePlayTracks(listB, srcB, Random(88))

            val finalExpectedIndex = harness.controller.state.value.currentIndex
            val finalExpectedTrackId = listB[finalExpectedIndex].id
            assertEquals(RepeatMode.SHUFFLE, harness.controller.state.value.repeatMode)

            // Wait for the final request's gate to arrive, collecting any superseded intermediate gates
            var winnerGate: CompletableDeferred<Result<String>>? = null
            withTimeout(5_000L) {
                while (winnerGate == null) {
                    val item = gateChannel.receive()
                    if (item.first == finalExpectedTrackId) {
                        winnerGate = item.second
                    } else {
                        staleGates.add(item)
                    }
                }
            }

            // Complete stale gates first, then the final winner gate; only the winner must dispatch playback
            staleGates.forEachIndexed { idx, (_, gate) ->
                gate.complete(Result.success("https://cdn.example.com/stale_$idx.flac"))
            }
            winnerGate!!.complete(Result.success("https://cdn.example.com/winner.flac"))
            harness.controller.awaitSessionPersistenceForTesting()

            assertEquals(1, harness.startedPlaybacks.size)
            assertEquals(finalExpectedTrackId, harness.startedPlaybacks.single().track.id)
            assertEquals("https://cdn.example.com/winner.flac", harness.startedPlaybacks.single().mediaUri)
            assertEquals(RepeatMode.SHUFFLE, harness.controller.state.value.repeatMode)
            assertEquals(listB, harness.controller.state.value.queue)
            assertEquals(srcB, harness.controller.state.value.queueSource)
            assertEquals(finalExpectedIndex, harness.controller.state.value.currentIndex)

            val persisted = harness.sessionStore.loadSession()
            assertNotNull(persisted)
            assertEquals(RepeatMode.SHUFFLE, persisted!!.repeatMode)
            assertEquals(listB, persisted.queue)
            assertEquals(srcB, persisted.queueSource)
            assertEquals(finalExpectedIndex, persisted.currentIndex)
        }
    }
}
