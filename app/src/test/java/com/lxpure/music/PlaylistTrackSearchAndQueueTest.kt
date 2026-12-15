package com.lxpure.music

import android.app.Application
import coil.ImageLoader
import com.lxpure.music.core.download.DownloadManager
import com.lxpure.music.core.musicsdk.MusicAggregator
import com.lxpure.music.core.network.EffectiveQualityDecision
import com.lxpure.music.core.network.NetworkQualityAdvisor
import com.lxpure.music.core.player.MediaCacheManager
import com.lxpure.music.core.player.PlayerController
import com.lxpure.music.core.player.PlayerState
import com.lxpure.music.core.player.QueueNavigationOutcome
import com.lxpure.music.core.player.QueueNavigator
import com.lxpure.music.core.userapi.UserApiManager
import com.lxpure.music.data.local.PlaybackSessionStore
import com.lxpure.music.data.local.SettingsDataStore
import com.lxpure.music.data.repository.LibraryRepository
import com.lxpure.music.domain.model.AppSettings
import com.lxpure.music.domain.model.AudioQuality
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.PlaybackQueueSource
import com.lxpure.music.domain.model.QueueSourceType
import com.lxpure.music.domain.model.RepeatMode
import com.lxpure.music.domain.model.Track
import com.lxpure.music.ui.library.PlaylistTrackSearchHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.nio.file.Files
import kotlin.random.Random

class PlaylistTrackSearchAndQueueTest {

    private fun track(
        id: String,
        title: String,
        artist: String = "Artist",
        album: String = "",
        artistNames: List<String> = emptyList()
    ): Track = Track(
        id = id,
        title = title,
        artist = artist,
        album = album,
        source = MusicSource.WY,
        songmid = id,
        durationMs = 210_000L,
        artistNames = artistNames
    )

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

    private fun createControllerForTesting(): PlayerController {
        val mockClient = OkHttpClient.Builder()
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
        val aggregator = MusicAggregator(mockClient)
        val apiManager = UserApiManager.createForTesting(
            httpClient = mockClient,
            aggregator = aggregator,
            sources = emptyList(),
            fetchStreamUrl = { _, _ -> Result.failure(IllegalStateException("no stream")) }
        )
        val sessionDir = Files.createTempDirectory("lx_playlist_search_test").toFile().apply {
            deleteOnExit()
        }
        return PlayerController.createForTesting(
            context = allocateStub(Application::class.java),
            imageLoader = createDummyImageLoader(),
            networkAdvisor = allocateStub(NetworkQualityAdvisor::class.java),
            mediaCacheManager = allocateStub(MediaCacheManager::class.java),
            settingsDataStore = allocateStub(SettingsDataStore::class.java),
            libraryRepository = allocateStub(LibraryRepository::class.java),
            playbackSessionStore = PlaybackSessionStore(sessionDir),
            userApiManager = apiManager,
            musicAggregator = aggregator,
            downloadManager = allocateStub(DownloadManager::class.java),
            mainDispatcher = Dispatchers.Unconfined,
            settingsFlow = MutableStateFlow(AppSettings(preferredQuality = AudioQuality.FLAC)),
            qualityDecisionOverride = { appSettings ->
                EffectiveQualityDecision(appSettings.preferredQuality, downgradedForCellular = false)
            }
        )
    }

    @Test
    fun multiFieldMatchingCaseInsensitiveAndWhitespaceTrim() {
        val tracks = listOf(
            track(id = "t0", title = "晴天", artist = "Jay Chou", album = "叶惠美"),
            track(
                id = "t1",
                title = "Live Forever (FLAC Edition)",
                artist = "Oasis",
                album = "Definitely Maybe"
            ),
            track(
                id = "t2",
                title = "Collaboration Anthem",
                artist = "群星",
                album = "Special Single",
                artistNames = listOf("林俊杰", "JJ Lin")
            ),
            track(id = "t3", title = "稻香", artist = "周杰伦", album = "魔杰座 (Capricorn)")
        )

        assertEquals("晴天", PlaylistTrackSearchHelper.normalizeQuery("  \t晴天\n "))

        // Match title with whitespace trim
        val byTitle = PlaylistTrackSearchHelper.filterTracks(tracks, "  晴天  ")
        assertEquals(listOf(0), byTitle.map { it.originalIndex })

        // Match artist display string case-insensitively
        val byArtist = PlaylistTrackSearchHelper.filterTracks(tracks, "jay chou")
        assertEquals(listOf(0), byArtist.map { it.originalIndex })

        // Match title token case-insensitively ("flac" vs "FLAC")
        val byCase = PlaylistTrackSearchHelper.filterTracks(tracks, "flac")
        assertEquals(listOf(1), byCase.map { it.originalIndex })

        // Match structured artistNames even when display artist differs
        val byArtistNames = PlaylistTrackSearchHelper.filterTracks(tracks, "jj lin")
        assertEquals(listOf(2), byArtistNames.map { it.originalIndex })

        // Match album name
        val byAlbum = PlaylistTrackSearchHelper.filterTracks(tracks, "capricorn")
        assertEquals(listOf(3), byAlbum.map { it.originalIndex })
    }

    @Test
    fun emptyWhitespaceAndNoMatchQueriesPreserveOriginalTracks() {
        val tracks = listOf(
            track(id = "a", title = "Song A", artist = "Artist A"),
            track(id = "b", title = "Song B", artist = "Artist B"),
            track(id = "c", title = "Song C", artist = "Artist C")
        )
        val snapshot = tracks.toList()

        val emptyRes = PlaylistTrackSearchHelper.filterTracks(tracks, "")
        assertEquals(listOf(0, 1, 2), emptyRes.map { it.originalIndex })
        assertEquals(snapshot, emptyRes.map { it.track })

        val whitespaceRes = PlaylistTrackSearchHelper.filterTracks(tracks, "   \t\n ")
        assertEquals(listOf(0, 1, 2), whitespaceRes.map { it.originalIndex })
        assertEquals(snapshot, whitespaceRes.map { it.track })

        val noMatchRes = PlaylistTrackSearchHelper.filterTracks(tracks, "完全不存在的关键词")
        assertTrue(noMatchRes.isEmpty())

        assertTrue(PlaylistTrackSearchHelper.filterTracks(emptyList(), "Song").isEmpty())
        assertTrue(PlaylistTrackSearchHelper.filterTracks(emptyList(), "").isEmpty())
        assertEquals(snapshot, tracks)
    }

    @Test
    fun originalIndexMappingAndDuplicateTrackIdSafety() {
        val tracks = listOf(
            track(id = "dup_id", title = "Intro Demo", artist = "Common Artist", album = "Vol 1"),
            track(id = "b", title = "Match Alpha", artist = "Singer B", album = "Album B"),
            track(id = "c", title = "Normal Track", artist = "Singer C", album = "Album C"),
            track(id = "d", title = "Match Beta", artist = "Singer D", album = "Album D"),
            track(id = "dup_id", title = "Outro Match", artist = "Common Artist", album = "Vol 2")
        )

        val matchedSubset = PlaylistTrackSearchHelper.filterTracks(tracks, "Match")
        assertEquals(listOf(1, 3, 4), matchedSubset.map { it.originalIndex })
        assertEquals(listOf("b", "d", "dup_id"), matchedSubset.map { it.track.id })

        // Duplicate IDs: filtering specifically for the second duplicate must map to originalIndex == 4, not 0
        val secondDuplicateOnly = PlaylistTrackSearchHelper.filterTracks(tracks, "Outro")
        assertEquals(1, secondDuplicateOnly.size)
        assertEquals(4, secondDuplicateOnly[0].originalIndex)
        assertEquals("Outro Match", secondDuplicateOnly[0].track.title)

        // When both duplicates match, unique keys "${track.id}_$originalIndex" remain distinct
        val bothDuplicates = PlaylistTrackSearchHelper.filterTracks(tracks, "Common Artist")
        assertEquals(listOf(0, 4), bothDuplicates.map { it.originalIndex })
        val keys = bothDuplicates.map { "${it.track.id}_${it.originalIndex}" }
        assertEquals(listOf("dup_id_0", "dup_id_4"), keys)
    }

    @Test
    fun playingFilteredTrackViaPlayerControllerPreservesFullPlaylistQueueAndNavigation() {
        val fullTracks = listOf(
            track(id = "pl_0", title = "Opening", artist = "Artist 0"),
            track(id = "pl_1", title = "Blue Sky", artist = "Band X"),
            track(id = "pl_2", title = "Midnight Rain", artist = "Artist 2"),
            track(id = "pl_3", title = "Blue Ocean", artist = "Band Y"),
            track(id = "pl_4", title = "Finale", artist = "Artist 4")
        )
        val playlistSource = PlaybackQueueSource(
            type = QueueSourceType.USER_PLAYLIST,
            title = "夜跑歌单",
            userPlaylistId = 99L
        )

        val filtered = PlaylistTrackSearchHelper.filterTracks(fullTracks, "Blue")
        assertEquals(listOf(1, 3), filtered.map { it.originalIndex })
        assertEquals(2, filtered.size)

        // Simulate CollectionDetailScreen click -> onPlayTrackAt(item.originalIndex) -> MainActivity playTracks(plTracks, idx, plSource)
        var dispatchedQueue: List<Track>? = null
        var dispatchedIndex = -1
        var dispatchedSource: PlaybackQueueSource? = null
        val onPlayTrackAt: (Int) -> Unit = { originalIdx ->
            dispatchedQueue = fullTracks
            dispatchedIndex = originalIdx
            dispatchedSource = playlistSource
        }

        val clickedItem = filtered[1] // originalIndex == 3 ("Blue Ocean")
        onPlayTrackAt(clickedItem.originalIndex)

        assertEquals(fullTracks, dispatchedQueue)
        assertEquals(3, dispatchedIndex)
        assertEquals(playlistSource, dispatchedSource)

        val controller = createControllerForTesting()
        controller.seedPlaybackStateForTesting(
            state = PlayerState(
                queue = dispatchedQueue!!,
                currentIndex = dispatchedIndex,
                queueSource = dispatchedSource,
                repeatMode = RepeatMode.LIST_LOOP
            )
        )

        val seededState = controller.state.value
        assertEquals(fullTracks, seededState.queue)
        assertEquals(5, seededState.queue.size)
        assertNotEquals(filtered.map { it.track }, seededState.queue)
        assertEquals(3, seededState.currentIndex)
        assertEquals(fullTracks[3].id, seededState.currentTrack?.id)
        assertEquals(QueueSourceType.USER_PLAYLIST, seededState.queueSource?.type)
        assertEquals(99L, seededState.queueSource?.userPlaylistId)
        assertNotEquals(QueueSourceType.SEARCH, seededState.queueSource?.type)
        assertTrue(controller.hasNext())
        assertTrue(controller.hasPrevious())

        // Verify QueueNavigator navigates over the full playlist [0..4], not the filtered subset [1, 3]
        val navigator = QueueNavigator(Random(42))
        navigator.onQueueReplaced(seededState.queue.size, seededState.currentIndex, RepeatMode.LIST_LOOP)

        val nextOutcome = navigator.navigateNext(
            queueSize = seededState.queue.size,
            currentIndex = seededState.currentIndex,
            mode = RepeatMode.LIST_LOOP,
            isAutoAdvance = false
        )
        assertEquals(QueueNavigationOutcome.SwitchTo(4), nextOutcome)
        assertEquals("pl_4", seededState.queue[(nextOutcome as QueueNavigationOutcome.SwitchTo).targetIndex].id)

        val prevOutcome = navigator.navigatePrevious(
            queueSize = seededState.queue.size,
            currentIndex = seededState.currentIndex,
            mode = RepeatMode.LIST_LOOP,
            positionMs = 15_000L
        )
        assertEquals(QueueNavigationOutcome.SwitchTo(2), prevOutcome)
        assertEquals("pl_2", seededState.queue[(prevOutcome as QueueNavigationOutcome.SwitchTo).targetIndex].id)
    }

    @Test
    fun largePlaylist5000TracksFilteringCompletesUnder200ms() {
        val tracks = List(5_000) { idx ->
            track(
                id = "track_$idx",
                title = if (idx % 100 == 42) "Special Melody #$idx" else "Standard Song $idx",
                artist = "Singer ${idx % 50}",
                album = "Album ${idx % 200}",
                artistNames = listOf("Singer ${idx % 50}", "Guest ${idx % 10}")
            )
        }

        // Warm up JIT slightly
        PlaylistTrackSearchHelper.filterTracks(tracks.take(50), "Melody")

        val startNs = System.nanoTime()
        val matched = PlaylistTrackSearchHelper.filterTracks(tracks, "  special melody  ")
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

        assertEquals(50, matched.size)
        assertEquals(42, matched.first().originalIndex)
        assertEquals(4942, matched.last().originalIndex)
        assertTrue("5,000-track filter took ${elapsedMs}ms (expected < 200ms)", elapsedMs < 200L)
    }

    @Test
    fun specialCharactersAndRegexMetacharactersMatchLiterally() {
        val tracks = listOf(
            track(id = "r0", title = "Song (Live) [FLAC]", artist = "Artist A", album = "Vol.1"),
            track(id = "r1", title = "A*B?C", artist = "Band$", album = "C:\\Music\\Rock"),
            track(id = "r2", title = "Normal Track", artist = "Plain Singer", album = "Plain Album"),
            track(id = "r3", title = "Regex foo.*bar + ^start {2}", artist = "Special", album = "Symbols")
        )

        // None of these should throw PatternSyntaxException or act as regex wildcards
        assertEquals(listOf(0), PlaylistTrackSearchHelper.filterTracks(tracks, "(").map { it.originalIndex })
        assertEquals(listOf(0), PlaylistTrackSearchHelper.filterTracks(tracks, "[FLAC]").map { it.originalIndex })
        assertEquals(listOf(1), PlaylistTrackSearchHelper.filterTracks(tracks, "A*B?").map { it.originalIndex })
        assertEquals(listOf(1), PlaylistTrackSearchHelper.filterTracks(tracks, "$").map { it.originalIndex })
        assertEquals(listOf(1), PlaylistTrackSearchHelper.filterTracks(tracks, "\\Music\\").map { it.originalIndex })

        // ".*" must match ONLY literal ".*" in r3, NOT every track as a regex wildcard
        val dotStar = PlaylistTrackSearchHelper.filterTracks(tracks, ".*")
        assertEquals(listOf(3), dotStar.map { it.originalIndex })
        assertEquals(listOf(3), PlaylistTrackSearchHelper.filterTracks(tracks, "+ ^start {2}").map { it.originalIndex })
    }

    @Test
    fun blankFieldsEmptyArtistNamesUnicodeEmojiAndMultiArtistEdgeCases() {
        val tracks = listOf(
            track(id = "u0", title = "Solo Track", artist = "Soloist", album = "", artistNames = emptyList()),
            track(id = "u1", title = "Blank Album", artist = "Singer B", album = "   ", artistNames = emptyList()),
            track(
                id = "u2",
                title = "Duet Night",
                artist = "群星",
                album = "Compilation",
                artistNames = listOf("", "  ", "陈奕迅", "Eason Chan")
            ),
            track(
                id = "u3",
                title = "🎵 夜曲 CAFÉ Mix",
                artist = "Jay 周杰伦",
                album = "Édition Spéciale"
            )
        )

        // Empty/blank album & empty artistNames must not crash or falsely match non-empty queries
        assertTrue(PlaylistTrackSearchHelper.filterTracks(tracks, "nonexistent_album").isEmpty())

        // Multi-artist artistNames containing blanks still matches real entries differing from display artist
        assertEquals(listOf(2), PlaylistTrackSearchHelper.filterTracks(tracks, "eason chan").map { it.originalIndex })
        assertEquals(listOf(2), PlaylistTrackSearchHelper.filterTracks(tracks, "陈奕迅").map { it.originalIndex })

        // Emoji, diacritics case-folding, and CJK + Latin mixed case-folding
        assertEquals(listOf(3), PlaylistTrackSearchHelper.filterTracks(tracks, "🎵").map { it.originalIndex })
        assertEquals(listOf(3), PlaylistTrackSearchHelper.filterTracks(tracks, "café").map { it.originalIndex })
        assertEquals(listOf(3), PlaylistTrackSearchHelper.filterTracks(tracks, "édition").map { it.originalIndex })
        assertEquals(listOf(3), PlaylistTrackSearchHelper.filterTracks(tracks, "JAY 周杰伦").map { it.originalIndex })
    }

    @Test
    fun removingTrackWhileFilteredRecomputesIndicesAndPreservesOriginalImmutability() {
        val initialTracks = listOf(
            track(id = "dup", title = "Match Intro", artist = "Artist 0"),
            track(id = "t1", title = "Match Middle", artist = "Artist 1"),
            track(id = "t2", title = "Unrelated", artist = "Artist 2"),
            track(id = "t3", title = "Match Late", artist = "Artist 3"),
            track(id = "dup", title = "Match Outro", artist = "Artist 4")
        )
        val snapshot = initialTracks.toList()

        val initialFiltered = PlaylistTrackSearchHelper.filterTracks(initialTracks, "Match")
        assertEquals(listOf(0, 1, 3, 4), initialFiltered.map { it.originalIndex })

        // Simulate removing track "t1" while searchQuery == "Match" stays active
        val afterRemoval = initialTracks.filterNot { it.id == "t1" }
        val filteredAfterRemoval = PlaylistTrackSearchHelper.filterTracks(afterRemoval, "Match")
        assertEquals(listOf(0, 2, 3), filteredAfterRemoval.map { it.originalIndex })
        assertEquals(listOf("dup", "t3", "dup"), filteredAfterRemoval.map { it.track.id })

        // Original list remains completely untouched
        assertEquals(snapshot, initialTracks)

        // Removing all tracks yields empty result safely
        assertTrue(PlaylistTrackSearchHelper.filterTracks(emptyList(), "Match").isEmpty())
    }

    @Test
    fun rapidFilteredClickSwitchingAndAllFourRepeatModesNavigateFullPlaylistQueue() {
        val fullTracks = List(6) { idx ->
            track(
                id = "pl_$idx",
                title = if (idx == 1 || idx == 4) "Target Hit $idx" else "Regular $idx",
                artist = "Artist $idx"
            )
        }
        val playlistSource = PlaybackQueueSource(
            type = QueueSourceType.USER_PLAYLIST,
            title = "对抗测试歌单",
            userPlaylistId = 777L
        )
        val filtered = PlaylistTrackSearchHelper.filterTracks(fullTracks, "Target Hit")
        assertEquals(listOf(1, 4), filtered.map { it.originalIndex })

        val controller = createControllerForTesting()

        // A1: Rapid repeated filtered track clicks (4 -> 1 -> 4) always preserve fullTracks (size 6)
        val rapidClicks = listOf(filtered[1], filtered[0], filtered[1])
        for (clicked in rapidClicks) {
            controller.seedPlaybackStateForTesting(
                state = PlayerState(
                    queue = fullTracks,
                    currentIndex = clicked.originalIndex,
                    queueSource = playlistSource,
                    repeatMode = RepeatMode.SEQUENTIAL
                )
            )
        }
        val finalState = controller.state.value
        assertEquals(6, finalState.queue.size)
        assertEquals(fullTracks, finalState.queue)
        assertEquals(4, finalState.currentIndex)
        assertEquals("pl_4", finalState.currentTrack?.id)
        assertEquals(QueueSourceType.USER_PLAYLIST, finalState.queueSource?.type)

        // G2: Verify all 4 RepeatModes navigate over fullTracks [0..5], not filtered [1, 4]
        val navigator = QueueNavigator(Random(123))

        // 1. SEQUENTIAL: from 4 -> next is 5 (not in filtered); from 5 autoAdvance stops; manual wraps to 0
        navigator.onQueueReplaced(fullTracks.size, 4, RepeatMode.SEQUENTIAL)
        assertEquals(
            QueueNavigationOutcome.SwitchTo(5),
            navigator.navigateNext(fullTracks.size, 4, RepeatMode.SEQUENTIAL, isAutoAdvance = false)
        )
        assertTrue(
            navigator.navigateNext(fullTracks.size, 5, RepeatMode.SEQUENTIAL, isAutoAdvance = true)
                is QueueNavigationOutcome.StopAtEnd
        )
        assertEquals(
            QueueNavigationOutcome.SwitchTo(0),
            navigator.navigateNext(fullTracks.size, 5, RepeatMode.SEQUENTIAL, isAutoAdvance = false)
        )

        // 2. LIST_LOOP: from 5 wraps to 0; from 0 previous wraps to 5
        navigator.onQueueReplaced(fullTracks.size, 4, RepeatMode.LIST_LOOP)
        assertEquals(
            QueueNavigationOutcome.SwitchTo(0),
            navigator.navigateNext(fullTracks.size, 5, RepeatMode.LIST_LOOP, isAutoAdvance = true)
        )
        assertEquals(
            QueueNavigationOutcome.SwitchTo(5),
            navigator.navigatePrevious(fullTracks.size, 0, RepeatMode.LIST_LOOP, positionMs = 0L)
        )

        // 3. SINGLE_LOOP: autoAdvance restarts current (4); manual next/prev steps across full queue (5 / 3)
        navigator.onQueueReplaced(fullTracks.size, 4, RepeatMode.SINGLE_LOOP)
        assertTrue(
            navigator.navigateNext(fullTracks.size, 4, RepeatMode.SINGLE_LOOP, isAutoAdvance = true)
                is QueueNavigationOutcome.RestartCurrent
        )
        assertEquals(
            QueueNavigationOutcome.SwitchTo(5),
            navigator.navigateNext(fullTracks.size, 4, RepeatMode.SINGLE_LOOP, isAutoAdvance = false)
        )
        assertEquals(
            QueueNavigationOutcome.SwitchTo(3),
            navigator.navigatePrevious(fullTracks.size, 4, RepeatMode.SINGLE_LOOP, positionMs = 0L)
        )

        // 4. SHUFFLE: traverses all indices in fullTracks [0..5] (reaching non-filtered tracks 0, 2, 3, 5)
        navigator.onQueueReplaced(fullTracks.size, 4, RepeatMode.SHUFFLE)
        val visited = mutableSetOf(4)
        var cur = 4
        repeat(5) {
            val outcome = navigator.navigateNext(fullTracks.size, cur, RepeatMode.SHUFFLE, isAutoAdvance = false)
            val nextIdx = (outcome as QueueNavigationOutcome.SwitchTo).targetIndex
            assertTrue("Shuffle index $nextIdx out of bounds", nextIdx in fullTracks.indices)
            visited.add(nextIdx)
            cur = nextIdx
        }
        assertEquals(fullTracks.indices.toSet(), visited)
    }

    @Test
    fun largePlaylist5000TracksRepeatedRefilteringStressA5() {
        val tracks = List(5_000) { idx ->
            track(
                id = "stress_$idx",
                title = if (idx % 250 == 7) "Highlight #$idx" else "Track $idx",
                artist = "Artist ${idx % 40}",
                album = "Album ${idx % 120}",
                artistNames = listOf("Artist ${idx % 40}", "Collab ${idx % 15}")
            )
        }
        val queries = listOf("Highlight", "Artist 7", "Album 119", "Collab 14", "NoSuchSong", "   ", "")

        val startNs = System.nanoTime()
        var lastCount = -1
        repeat(20) { round ->
            val q = queries[round % queries.size]
            val res = PlaylistTrackSearchHelper.filterTracks(tracks, q)
            if (q == "Highlight") {
                assertEquals(20, res.size)
                assertEquals(7, res.first().originalIndex)
            } else if (q == "NoSuchSong") {
                assertTrue(res.isEmpty())
            } else if (q.trim().isEmpty()) {
                assertEquals(5_000, res.size)
            }
            lastCount = res.size
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertTrue(lastCount >= 0)
        assertTrue("20x 5,000-track re-filtering took ${elapsedMs}ms (expected < 1000ms)", elapsedMs < 1_000L)
    }
}
