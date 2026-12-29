package com.lxpure.music

import androidx.room.DatabaseConfiguration
import androidx.room.InvalidationTracker
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.lxpure.music.data.local.AppDatabase
import com.lxpure.music.data.local.DownloadDao
import com.lxpure.music.data.local.FavoriteDao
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
import com.lxpure.music.data.repository.RenamePlaylistResult
import com.lxpure.music.domain.model.LeaderboardItem
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.OnlinePlaylist
import com.lxpure.music.domain.model.PlaybackQueueSource
import com.lxpure.music.domain.model.QueueSourceType
import com.lxpure.music.domain.model.Track
import com.lxpure.music.domain.model.UserPlaylist
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.lang.reflect.Proxy

class PlaylistRenameTest {

    @Test
    fun normalizeRenamePlaylistNameValidatesTrimsTruncatesAndRejectsBlank() {
        // Empty and whitespace-only inputs (spaces, tabs, line breaks, ideographic spaces) must return null
        assertNull(LibraryRepository.normalizeRenamePlaylistName(""))
        assertNull(LibraryRepository.normalizeRenamePlaylistName("     "))
        assertNull(LibraryRepository.normalizeRenamePlaylistName("\t\n\r  "))
        assertNull(LibraryRepository.normalizeRenamePlaylistName("\u3000 \n\t"))

        // Leading/trailing spaces trimmed cleanly
        assertEquals("深夜独处", LibraryRepository.normalizeRenamePlaylistName("  深夜独处 \t\n "))

        // Exactly MAX_PLAYLIST_NAME_LENGTH (60) chars preserved intact
        val exact60 = "歌".repeat(LibraryRepository.MAX_PLAYLIST_NAME_LENGTH)
        assertEquals(exact60, LibraryRepository.normalizeRenamePlaylistName(exact60))
        // Outer whitespace must not consume the 60-char budget
        assertEquals(exact60, LibraryRepository.normalizeRenamePlaylistName("   $exact60   "))

        // Over 60 chars truncated to 60
        val over60 = "A".repeat(75)
        assertEquals("A".repeat(60), LibraryRepository.normalizeRenamePlaylistName(over60))

        // Trailing spaces exposed by truncation are trimmed again
        val paddedBeforeCut = "B".repeat(58) + "    extra"
        assertEquals("B".repeat(58), LibraryRepository.normalizeRenamePlaylistName(paddedBeforeCut))

        // UTF-16 surrogate pair boundary (59 ASCII + 2-char Emoji = 61 UTF-16 units) must not leave an orphan high surrogate
        val emojiAtBoundary = "A".repeat(59) + "🎵"
        assertEquals("A".repeat(59), LibraryRepository.normalizeRenamePlaylistName(emojiAtBoundary))
        // Trailing space exposed after dropping orphan high surrogate is also trimmed
        val spaceThenEmojiAtBoundary = "A".repeat(58) + " 🎵"
        assertEquals("A".repeat(58), LibraryRepository.normalizeRenamePlaylistName(spaceThenEmojiAtBoundary))

        // Unicode, Emoji, and special punctuation preserved
        val fancy = "🎵 深夜・Lo-Fi #1 (2026) / «极简»"
        assertEquals(fancy, LibraryRepository.normalizeRenamePlaylistName("  $fancy  "))
    }

    @Test
    fun normalizePlaylistNameForCreateStillFallsBackToDefaultName() {
        // Regression guard:新建歌单兜底逻辑不得被重命名严格校验破坏
        assertEquals("未命名歌单", LibraryRepository.normalizePlaylistName(""))
        assertEquals("未命名歌单", LibraryRepository.normalizePlaylistName("   \t\n "))
        assertEquals("通勤节奏", LibraryRepository.normalizePlaylistName("  通勤节奏  "))
        assertEquals(
            "C".repeat(58),
            LibraryRepository.normalizePlaylistName("C".repeat(58) + "   overflow")
        )
    }

    @Test
    fun renameCustomPlaylistUpdatesNameAtomicallyWithoutTouchingOtherFields() = runBlocking {
        val harness = FakeRenameDbHarness()
        val t1 = Track(id = "wy_1", title = "晴天", artist = "周杰伦", songmid = "1")
        val t2 = Track(id = "tx_2", title = "夜曲", artist = "周杰伦", source = MusicSource.TX, songmid = "2")
        val playlistId = harness.seedPlaylist(
            name = "老自建歌单",
            coverUrl = "https://img.example.com/custom.jpg",
            description = "我的自建描述",
            sourceUrl = null,
            createdAt = 1_700_000_000_000L,
            tracks = listOf(t1, t2)
        )

        val result = harness.repository.renamePlaylistInternal(
            playlistId = playlistId,
            rawName = "  新自建歌单  ",
            runInTransaction = { it() }
        )

        assertEquals(RenamePlaylistResult.Renamed("新自建歌单"), result)
        assertEquals(1, harness.updateNameCallCount)
        assertEquals(0, harness.updateMetaCallCount)

        val entity = harness.getPlaylist(playlistId)!!
        assertEquals("新自建歌单", entity.name)
        assertEquals("https://img.example.com/custom.jpg", entity.coverUrl)
        assertEquals("我的自建描述", entity.description)
        assertNull(entity.sourceUrl)
        assertEquals(1_700_000_000_000L, entity.createdAt)
        assertEquals(listOf("wy_1", "tx_2"), harness.getTrackIds(playlistId))
    }

    @Test
    fun renameImportedPlaylistPreservesSourceMetadataTracksAndExportsNewName() = runBlocking {
        val harness = FakeRenameDbHarness()
        val t1 = Track(id = "wy_100", title = "稻香", artist = "周杰伦", songmid = "100")
        val t2 = Track(id = "wy_200", title = "兰亭序", artist = "周杰伦", songmid = "200")
        val playlistId = harness.seedPlaylist(
            name = "网易云原名",
            coverUrl = "https://p1.music.126.net/imported.jpg",
            description = "外部平台简介",
            sourceUrl = "https://music.163.com/#/playlist?id=998877",
            createdAt = 1_735_000_000_000L,
            tracks = listOf(t1, t2)
        )

        val result = harness.repository.renamePlaylistInternal(
            playlistId = playlistId,
            rawName = "精选华语收藏",
            runInTransaction = { it() }
        )

        assertEquals(RenamePlaylistResult.Renamed("精选华语收藏"), result)
        val updated = harness.getPlaylist(playlistId)!!
        assertEquals("精选华语收藏", updated.name)
        assertEquals("https://p1.music.126.net/imported.jpg", updated.coverUrl)
        assertEquals("外部平台简介", updated.description)
        assertEquals("https://music.163.com/#/playlist?id=998877", updated.sourceUrl)
        assertEquals(1_735_000_000_000L, updated.createdAt)
        assertEquals(listOf("wy_100", "wy_200"), harness.getTrackIds(playlistId))

        // Exporting single playlist JSON after rename must emit the new name while keeping sourceUrl/tracks intact
        val (exportedMeta, exportedJson) = harness.repository.exportUserPlaylistJsonInternal(
            playlistId = playlistId,
            runInTransaction = { it() }
        ).getOrThrow()
        assertEquals("精选华语收藏", exportedMeta.name)
        val root = Json.parseToJsonElement(exportedJson).jsonObject
        val dataObj = root["data"]!!.jsonObject
        assertEquals("精选华语收藏", dataObj["name"]?.jsonPrimitive?.content)
        assertEquals(
            "https://music.163.com/#/playlist?id=998877",
            dataObj["lxPureSourceUrl"]?.jsonPrimitive?.content
        )
    }

    @Test
    fun renameHandlesUnchangedInvalidNameNotFoundRaceAndDuplicateNames() = runBlocking {
        val harness = FakeRenameDbHarness()
        val id1 = harness.seedPlaylist(name = "通勤节奏", createdAt = 1_000L)
        val id2 = harness.seedPlaylist(name = "深夜独处", createdAt = 2_000L)

        // 1. Unchanged name (even with surrounding whitespace) returns Unchanged without writing
        val unchanged = harness.repository.renamePlaylistInternal(
            playlistId = id1,
            rawName = "  通勤节奏  ",
            runInTransaction = { it() }
        )
        assertEquals(RenamePlaylistResult.Unchanged, unchanged)
        assertEquals(0, harness.updateNameCallCount)

        // 2. Blank name returns InvalidName before even starting transaction
        var txEntered = false
        val invalid = harness.repository.renamePlaylistInternal(
            playlistId = id1,
            rawName = " \t\n ",
            runInTransaction = { block ->
                txEntered = true
                block()
            }
        )
        assertEquals(RenamePlaylistResult.InvalidName, invalid)
        assertEquals(false, txEntered)
        assertEquals(0, harness.updateNameCallCount)

        // 3. Non-existent ID returns NotFound without writing
        val notFound = harness.repository.renamePlaylistInternal(
            playlistId = 999_999L,
            rawName = "新名字",
            runInTransaction = { it() }
        )
        assertEquals(RenamePlaylistResult.NotFound, notFound)
        assertEquals(0, harness.updateNameCallCount)

        // 4. Concurrent delete race (getById finds row, updateName affects 0 rows) returns NotFound
        harness.forceZeroRowsOnNextUpdateName = true
        val raceNotFound = harness.repository.renamePlaylistInternal(
            playlistId = id1,
            rawName = "竞态改名",
            runInTransaction = { it() }
        )
        assertEquals(RenamePlaylistResult.NotFound, raceNotFound)
        assertEquals("通勤节奏", harness.getPlaylist(id1)?.name)

        // 5. Renaming to match another existing playlist's name is allowed
        val duplicateOk = harness.repository.renamePlaylistInternal(
            playlistId = id2,
            rawName = "通勤节奏",
            runInTransaction = { it() }
        )
        assertEquals(RenamePlaylistResult.Renamed("通勤节奏"), duplicateOk)
        assertEquals("通勤节奏", harness.getPlaylist(id1)?.name)
        assertEquals("通勤节奏", harness.getPlaylist(id2)?.name)
    }

    @Test
    fun resolveLiveQueueSourceSyncsRenamedUserPlaylistAndKeepsOthersSafe() {
        val playlists = listOf(
            UserPlaylist(
                id = 10L,
                name = "改名后的歌单",
                coverUrl = null,
                description = "",
                sourceUrl = null,
                trackCount = 5,
                createdAt = 1_000L
            ),
            UserPlaylist(
                id = 20L,
                name = "另一个歌单",
                coverUrl = null,
                description = "",
                sourceUrl = null,
                trackCount = 2,
                createdAt = 2_000L
            )
        )

        // Null stays null
        assertNull(LibraryRepository.resolveLiveQueueSource(null, playlists))

        // Non-USER_PLAYLIST sources returned untouched (same instance)
        val nonUserSources = listOf(
            PlaybackQueueSource(QueueSourceType.UNKNOWN, ""),
            PlaybackQueueSource(QueueSourceType.FAVORITES, "我喜欢的"),
            PlaybackQueueSource(QueueSourceType.LOCAL, "本地音乐"),
            PlaybackQueueSource(QueueSourceType.DOWNLOADS, "离线下载"),
            PlaybackQueueSource(QueueSourceType.HISTORY, "最近播放"),
            PlaybackQueueSource(QueueSourceType.SEARCH, "搜索结果"),
            PlaybackQueueSource(
                type = QueueSourceType.ONLINE_PLAYLIST,
                title = "热歌精选",
                onlinePlaylist = OnlinePlaylist(id = "1", name = "热歌精选", source = MusicSource.WY)
            ),
            PlaybackQueueSource(
                type = QueueSourceType.LEADERBOARD,
                title = "飙升榜",
                leaderboard = LeaderboardItem(
                    id = "19723756",
                    bangId = "19723756",
                    name = "飙升榜",
                    source = MusicSource.WY
                )
            )
        )
        nonUserSources.forEach { src ->
            assertSame(src, LibraryRepository.resolveLiveQueueSource(src, playlists))
        }

        // Matching USER_PLAYLIST with stale title gets synced to live name
        val staleUserSource = PlaybackQueueSource(
            type = QueueSourceType.USER_PLAYLIST,
            title = "旧歌单名",
            userPlaylistId = 10L
        )
        val resolved = LibraryRepository.resolveLiveQueueSource(staleUserSource, playlists)
        assertEquals(
            PlaybackQueueSource(
                type = QueueSourceType.USER_PLAYLIST,
                title = "改名后的歌单",
                userPlaylistId = 10L
            ),
            resolved
        )

        // Matching USER_PLAYLIST with already up-to-date title returns original instance
        val syncedUserSource = PlaybackQueueSource(
            type = QueueSourceType.USER_PLAYLIST,
            title = "改名后的歌单",
            userPlaylistId = 10L
        )
        assertSame(syncedUserSource, LibraryRepository.resolveLiveQueueSource(syncedUserSource, playlists))

        // Deleted USER_PLAYLIST (ID missing from playlists) safely keeps original instance
        val deletedUserSource = PlaybackQueueSource(
            type = QueueSourceType.USER_PLAYLIST,
            title = "已删除歌单",
            userPlaylistId = 999L
        )
        assertSame(deletedUserSource, LibraryRepository.resolveLiveQueueSource(deletedUserSource, playlists))

        // USER_PLAYLIST with null userPlaylistId safely keeps original instance
        val nullIdSource = PlaybackQueueSource(
            type = QueueSourceType.USER_PLAYLIST,
            title = "无ID歌单",
            userPlaylistId = null
        )
        assertSame(nullIdSource, LibraryRepository.resolveLiveQueueSource(nullIdSource, playlists))
    }
}

private class FakeRenameDbHarness {
    private val playlistsMap = LinkedHashMap<Long, PlaylistEntity>()
    private val playlistTracksMap = LinkedHashMap<Long, MutableList<PlaylistTrackEntity>>()
    private var nextPlaylistId = 1L

    var updateNameCallCount = 0
        private set
    var updateMetaCallCount = 0
        private set
    var forceZeroRowsOnNextUpdateName = false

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
            updateMetaCallCount++
            val cur = playlistsMap[id] ?: return
            playlistsMap[id] = cur.copy(name = name, coverUrl = coverUrl)
        }
        override suspend fun updateName(id: Long, name: String): Int {
            updateNameCallCount++
            if (forceZeroRowsOnNextUpdateName) {
                forceZeroRowsOnNextUpdateName = false
                return 0
            }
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

    private val db: AppDatabase = object : AppDatabase() {
        override fun favoriteDao(): FavoriteDao = emptyDaoProxy(FavoriteDao::class.java)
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
            InvalidationTracker(this, emptyMap(), emptyMap(), "playlists", "playlist_tracks")
        override fun createOpenHelper(config: DatabaseConfiguration): SupportSQLiteOpenHelper =
            throw UnsupportedOperationException("Not used in unit test")
    }

    val repository = LibraryRepository(db)

    suspend fun seedPlaylist(
        name: String,
        coverUrl: String? = null,
        description: String = "",
        sourceUrl: String? = null,
        createdAt: Long = 1_000L,
        tracks: List<Track> = emptyList()
    ): Long {
        val id = fakePlaylistDao.insert(
            PlaylistEntity(
                name = name,
                coverUrl = coverUrl,
                description = description,
                sourceUrl = sourceUrl,
                createdAt = createdAt
            )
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

    suspend fun getPlaylist(id: Long): PlaylistEntity? = fakePlaylistDao.getById(id)

    suspend fun getTrackIds(playlistId: Long): List<String> =
        fakePlaylistDao.getTracksOnce(playlistId).map { it.trackId }
}
