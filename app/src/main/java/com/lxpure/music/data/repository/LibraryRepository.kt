package com.lxpure.music.data.repository

import androidx.room.withTransaction
import com.lxpure.music.data.backup.ParsedPlaylistBackup
import com.lxpure.music.data.backup.PlaylistBackupCodec
import com.lxpure.music.data.local.AppDatabase
import com.lxpure.music.data.local.FavoriteEntity
import com.lxpure.music.data.local.HistoryEntity
import com.lxpure.music.data.local.ListeningEventDao
import com.lxpure.music.data.local.ListeningEventEntity
import com.lxpure.music.data.local.ListeningLegacySnapshotDao
import com.lxpure.music.data.local.ListeningSnapshotMetaEntity
import com.lxpure.music.data.local.PlaylistEntity
import com.lxpure.music.data.local.PlaylistTrackEntity
import com.lxpure.music.data.local.SearchHistoryEntity
import com.lxpure.music.data.local.roomJson
import com.lxpure.music.domain.model.DownloadRecord
import com.lxpure.music.domain.model.LegacyHistoryRecord
import com.lxpure.music.domain.model.ListeningEvent
import com.lxpure.music.domain.model.ListeningIconSummary
import com.lxpure.music.domain.model.ListeningReport
import com.lxpure.music.domain.model.ListeningReportBuilder
import com.lxpure.music.domain.model.ListeningReportPeriod
import com.lxpure.music.domain.model.MAX_STORED_EVENTS
import com.lxpure.music.domain.model.PlaybackQueueSource
import com.lxpure.music.domain.model.QueueSourceType
import com.lxpure.music.domain.model.Track
import com.lxpure.music.domain.model.UserPlaylist
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

sealed class CreatePlaylistResult {
    data class Created(
        val playlistId: Long,
        val addedTrackCount: Int = 0,
        val truncatedTrackCount: Int = 0
    ) : CreatePlaylistResult()
    data class LimitReached(val maxAllowed: Int) : CreatePlaylistResult()
}

sealed class RenamePlaylistResult {
    data class Renamed(val newName: String) : RenamePlaylistResult()
    data object Unchanged : RenamePlaylistResult()
    data object InvalidName : RenamePlaylistResult()
    data object NotFound : RenamePlaylistResult()
}

data class AddTracksResult(
    val addedCount: Int,
    val duplicateCount: Int,
    val skippedLimitCount: Int = 0
)

data class ImportPlaylistBackupSummary(
    val hasAnyContent: Boolean,
    val addedFavoritesCount: Int = 0,
    val createdPlaylistsCount: Int = 0,
    val mergedPlaylistsCount: Int = 0,
    val addedPlaylistTracksCount: Int = 0,
    val truncatedTracksCount: Int = 0,
    val skippedPlaylistLimitCount: Int = 0
) {
    fun formatUserMessage(): String {
        if (!hasAnyContent) {
            return "备份文件中没有可导入的歌单或曲目"
        }
        if (addedFavoritesCount == 0 &&
            createdPlaylistsCount == 0 &&
            mergedPlaylistsCount == 0 &&
            skippedPlaylistLimitCount == 0 &&
            truncatedTracksCount == 0
        ) {
            return "备份中的歌单与曲目均已存在，无需重复导入"
        }
        val parts = mutableListOf<String>()
        if (addedFavoritesCount > 0) {
            parts.add("新增 $addedFavoritesCount 首喜欢")
        }
        if (createdPlaylistsCount > 0) {
            parts.add("新建 $createdPlaylistsCount 个歌单")
        }
        if (mergedPlaylistsCount > 0) {
            parts.add("合并更新 $mergedPlaylistsCount 个同名歌单")
        }
        val base = if (parts.isNotEmpty()) {
            "导入完成：${parts.joinToString("，")}"
        } else {
            "未导入新增内容"
        }
        val notices = mutableListOf<String>()
        if (truncatedTracksCount > 0) {
            notices.add("超出单列表上限截断 $truncatedTracksCount 首")
        }
        if (skippedPlaylistLimitCount > 0) {
            notices.add("歌单总数达上限跳过 $skippedPlaylistLimitCount 个")
        }
        return if (notices.isEmpty()) base else "$base（${notices.joinToString("，")}）"
    }
}

class LibraryRepository(private val db: AppDatabase) {

    companion object {
        const val MAX_TOTAL_PLAYLISTS = 200
        const val MAX_TRACKS_PER_PLAYLIST = 5_000
        const val MAX_PLAYLIST_NAME_LENGTH = 60

        fun isCustomPlaylist(sourceUrl: String?): Boolean = sourceUrl.isNullOrBlank()

        fun customPlaylistCount(playlists: List<UserPlaylist>): Int =
            playlists.count { isCustomPlaylist(it.sourceUrl) }

        fun canCreatePlaylist(playlists: List<UserPlaylist>): Boolean =
            playlists.size < MAX_TOTAL_PLAYLISTS

        fun normalizePlaylistName(rawName: String): String =
            rawName.trim().take(MAX_PLAYLIST_NAME_LENGTH).trim().ifBlank { "未命名歌单" }

        fun normalizeRenamePlaylistName(rawName: String): String? {
            val truncated = rawName.trim().take(MAX_PLAYLIST_NAME_LENGTH)
            val safe = if (truncated.isNotEmpty() && truncated.last().isHighSurrogate()) {
                truncated.dropLast(1)
            } else {
                truncated
            }
            return safe.trim().ifEmpty { null }
        }

        fun resolveLiveQueueSource(
            queueSource: PlaybackQueueSource?,
            playlists: List<UserPlaylist>
        ): PlaybackQueueSource? {
            if (queueSource == null || queueSource.type != QueueSourceType.USER_PLAYLIST) {
                return queueSource
            }
            val playlistId = queueSource.userPlaylistId ?: return queueSource
            val live = playlists.firstOrNull { it.id == playlistId } ?: return queueSource
            return if (live.name != queueSource.title) {
                queueSource.copy(title = live.name)
            } else {
                queueSource
            }
        }

        /**
         * Computes the starting `position` value for inserting [insertCount] tracks.
         * Prepending assigns strictly smaller negative positions (`minPosition - insertCount`)
         * so `ORDER BY position ASC` places newly added songs at #1 in O(1) without rewriting rows.
         */
        fun computeInsertStartPosition(
            minPosition: Int,
            maxPosition: Int,
            insertCount: Int,
            prepend: Boolean
        ): Int = if (prepend) minPosition - insertCount else maxPosition + 1

        /**
         * Filters out tracks already present in a playlist (and duplicates within [tracksToAdd]),
         * preserving insertion order and returning both the unique additions and duplicate count.
         */
        fun filterNewTracksForPlaylist(
            existingTrackIds: Set<String>,
            tracksToAdd: List<Track>
        ): Pair<List<Track>, Int> {
            val seen = HashSet(existingTrackIds)
            val uniqueNew = mutableListOf<Track>()
            var duplicateCount = 0
            tracksToAdd.forEach { track ->
                if (seen.add(track.id)) {
                    uniqueNew.add(track)
                } else {
                    duplicateCount++
                }
            }
            return uniqueNew to duplicateCount
        }

        /**
         * Applies deduplication first and then enforces the per-playlist safety ceiling
         * ([maxTracksPerPlaylist]) so oversized imports or long-term accumulation never
         * cause excessive JSON deserialization, CursorWindow pressure, or OOM spikes.
         */
        fun planPlaylistTrackAdditions(
            existingTrackIds: Set<String>,
            tracksToAdd: List<Track>,
            maxTracksPerPlaylist: Int = MAX_TRACKS_PER_PLAYLIST
        ): Triple<List<Track>, Int, Int> {
            val (uniqueNew, duplicateCount) = filterNewTracksForPlaylist(existingTrackIds, tracksToAdd)
            val remainingCapacity = (maxTracksPerPlaylist - existingTrackIds.size).coerceAtLeast(0)
            if (uniqueNew.size <= remainingCapacity) {
                return Triple(uniqueNew, duplicateCount, 0)
            }
            val accepted = if (remainingCapacity == 0) emptyList() else uniqueNew.take(remainingCapacity)
            val skippedLimit = uniqueNew.size - accepted.size
            return Triple(accepted, duplicateCount, skippedLimit)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val listeningEventDispatcher = Dispatchers.IO.limitedParallelism(1)

    private val _listeningEventsVersion = MutableStateFlow(0)
    val listeningEventsVersion: StateFlow<Int> = _listeningEventsVersion.asStateFlow()

    val favorites: Flow<List<Track>> = db.favoriteDao().observeAll().map { list ->
        list.mapNotNull { it.toTrackOrNull() }
    }.flowOn(Dispatchers.Default)

    val favoriteIds: Flow<Set<String>> = db.favoriteDao().observeIds().map { it.toSet() }
        .flowOn(Dispatchers.Default)

    val recentHistory: Flow<List<Track>> = db.historyDao().observeRecent().map { list ->
        list.mapNotNull { it.toTrackOrNull() }
    }.flowOn(Dispatchers.Default)

    val searchHistory: Flow<List<String>> = db.searchHistoryDao().observeRecent().map { list ->
        list.map { it.query }
    }.flowOn(Dispatchers.Default)

    val downloads: Flow<List<DownloadRecord>> = db.downloadDao().observeAll().map { list ->
        list.mapNotNull { entity ->
            val track = entity.toTrackOrNull() ?: return@mapNotNull null
            DownloadRecord(
                trackId = entity.trackId,
                track = track,
                quality = entity.toQuality(),
                status = entity.toStatus(),
                progress = entity.progress,
                filePath = entity.filePath,
                totalBytes = entity.totalBytes,
                errorMessage = entity.errorMessage,
                updatedAt = entity.updatedAt
            )
        }
    }.flowOn(Dispatchers.Default)

    val userPlaylists: Flow<List<UserPlaylist>> = db.playlistDao().observePlaylistsWithCounts().map { rows ->
        rows.map { row ->
            val p = row.playlist
            UserPlaylist(
                id = p.id,
                name = p.name,
                coverUrl = p.coverUrl,
                description = p.description,
                sourceUrl = p.sourceUrl,
                trackCount = row.trackCount,
                createdAt = p.createdAt
            )
        }
    }.flowOn(Dispatchers.Default)

    suspend fun toggleFavorite(track: Track): Boolean = withContext(Dispatchers.IO) {
        db.withTransaction {
            val exists = db.favoriteDao().isFavorite(track.id)
            if (exists) {
                db.favoriteDao().delete(track.id)
                false
            } else {
                db.favoriteDao().upsert(FavoriteEntity.fromTrack(track))
                true
            }
        }
    }

    private suspend fun ensureLegacySnapshotInitializedInTransaction(
        nowEpochMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        snapshotDaoProvider: () -> ListeningLegacySnapshotDao = { db.listeningLegacySnapshotDao() }
    ): ListeningSnapshotMetaEntity {
        val dao = snapshotDaoProvider()
        dao.getMetaOnce()?.let { return it }
        val nowZoned = Instant.ofEpochMilli(nowEpochMs).atZone(zoneId)
        val meta = ListeningSnapshotMetaEntity(
            id = 1,
            initialized = true,
            snapshotYear = nowZoned.year,
            snapshotMonthKey = "%04d-%02d".format(Locale.US, nowZoned.year, nowZoned.monthValue),
            snapshotTakenAt = nowEpochMs,
            clearedByUser = false
        )
        dao.upsertMeta(meta)
        return meta
    }

    internal suspend fun ensureLegacySnapshotInitializedInternal(
        nowEpochMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        runInTransaction: suspend (suspend () -> ListeningSnapshotMetaEntity) -> ListeningSnapshotMetaEntity = { block ->
            db.withTransaction { block() }
        },
        snapshotDaoProvider: () -> ListeningLegacySnapshotDao = { db.listeningLegacySnapshotDao() }
    ): ListeningSnapshotMetaEntity = withContext(Dispatchers.IO) {
        snapshotDaoProvider().getMetaOnce()?.let { return@withContext it }
        runInTransaction {
            ensureLegacySnapshotInitializedInTransaction(
                nowEpochMs = nowEpochMs,
                zoneId = zoneId,
                snapshotDaoProvider = snapshotDaoProvider
            )
        }
    }

    suspend fun ensureLegacySnapshotInitialized(
        nowEpochMs: Long = System.currentTimeMillis()
    ): ListeningSnapshotMetaEntity = ensureLegacySnapshotInitializedInternal(nowEpochMs = nowEpochMs)

    suspend fun recordPlay(track: Track) = withContext(Dispatchers.IO) {
        db.withTransaction {
            ensureLegacySnapshotInitializedInTransaction()
            val existing = db.historyDao().getById(track.id)
            db.historyDao().upsert(
                HistoryEntity(
                    trackId = track.id,
                    trackJson = roomJson.encodeToString(track),
                    playedAt = System.currentTimeMillis(),
                    playCount = (existing?.playCount ?: 0) + 1
                )
            )
            db.historyDao().pruneOlderThan(keepLimit = 200)
        }
    }

    suspend fun clearHistory() = db.historyDao().clear()

    suspend fun createPlaylist(
        name: String,
        description: String = "",
        coverUrl: String? = null,
        sourceUrl: String? = null,
        tracks: List<Track> = emptyList()
    ): CreatePlaylistResult = withContext(Dispatchers.IO) {
        db.withTransaction {
            if (db.playlistDao().countAllPlaylists() >= MAX_TOTAL_PLAYLISTS) {
                return@withTransaction CreatePlaylistResult.LimitReached(MAX_TOTAL_PLAYLISTS)
            }
            val (acceptedTracks, _, skippedLimit) = planPlaylistTrackAdditions(
                existingTrackIds = emptySet(),
                tracksToAdd = tracks
            )
            val explicitCover = coverUrl?.trim()?.takeIf { it.isNotEmpty() }
            val cover = explicitCover ?: acceptedTracks.firstOrNull { !it.coverUrl.isNullOrBlank() }?.coverUrl
            val id = db.playlistDao().insert(
                PlaylistEntity(
                    name = normalizePlaylistName(name),
                    coverUrl = cover,
                    description = description,
                    sourceUrl = sourceUrl?.trim()?.takeIf { it.isNotEmpty() }
                )
            )
            val addRes = if (acceptedTracks.isNotEmpty()) {
                addTracksToPlaylistInternal(id, acceptedTracks, prepend = false)
            } else {
                AddTracksResult(0, 0, 0)
            }
            CreatePlaylistResult.Created(
                playlistId = id,
                addedTrackCount = addRes.addedCount,
                truncatedTrackCount = skippedLimit + addRes.skippedLimitCount
            )
        }
    }

    /**
     * Adds unique tracks to a playlist up to [MAX_TRACKS_PER_PLAYLIST].
     * When [prepend] is true (default for manually adding songs from the player or track menu),
     * newly added songs are placed at the very top of the playlist using O(1) negative positions
     * without rewriting existing rows. When [prepend] is false (importing an external playlist),
     * original track order is preserved.
     */
    suspend fun addTracksToPlaylist(
        playlistId: Long,
        tracks: List<Track>,
        prepend: Boolean = true
    ): AddTracksResult = withContext(Dispatchers.IO) {
        db.withTransaction {
            addTracksToPlaylistInternal(playlistId, tracks, prepend)
        }
    }

    private suspend fun addTracksToPlaylistInternal(
        playlistId: Long,
        tracks: List<Track>,
        prepend: Boolean
    ): AddTracksResult {
        val playlist = db.playlistDao().getById(playlistId) ?: return AddTracksResult(0, 0, 0)
        val existingIds = db.playlistDao().getTrackIdsOnce(playlistId).toHashSet()
        val (uniqueNew, duplicateCount, skippedLimitCount) = planPlaylistTrackAdditions(existingIds, tracks)
        if (uniqueNew.isNotEmpty()) {
            val startPosition = computeInsertStartPosition(
                minPosition = if (prepend) db.playlistDao().getMinPosition(playlistId) else 0,
                maxPosition = if (prepend) 0 else db.playlistDao().getMaxPosition(playlistId),
                insertCount = uniqueNew.size,
                prepend = prepend
            )
            val entities = uniqueNew.mapIndexed { idx, track ->
                PlaylistTrackEntity(
                    playlistId = playlistId,
                    trackId = track.id,
                    trackJson = roomJson.encodeToString(track),
                    position = startPosition + idx
                )
            }
            // Batch SQLite inserts to support large up-to-5,000 track playlists cleanly
            entities.chunked(500).forEach { batch ->
                db.playlistDao().insertTracks(batch)
            }
            if (playlist.coverUrl.isNullOrBlank()) {
                val cover = uniqueNew.firstOrNull { !it.coverUrl.isNullOrBlank() }?.coverUrl
                if (cover != null) {
                    db.playlistDao().updateMeta(playlistId, playlist.name, cover)
                }
            }
        }
        return AddTracksResult(
            addedCount = uniqueNew.size,
            duplicateCount = duplicateCount,
            skippedLimitCount = skippedLimitCount
        )
    }

    fun observePlaylistIdsForTrack(trackId: String): Flow<Set<Long>> =
        db.playlistDao().observePlaylistIdsContainingTrack(trackId).map { it.toSet() }

    suspend fun removeTrackFromPlaylist(playlistId: Long, trackId: String) {
        db.playlistDao().removeTrack(playlistId, trackId)
    }

    internal suspend fun renamePlaylistInternal(
        playlistId: Long,
        rawName: String,
        runInTransaction: suspend (suspend () -> RenamePlaylistResult) -> RenamePlaylistResult = { block ->
            db.withTransaction { block() }
        }
    ): RenamePlaylistResult = withContext(Dispatchers.IO) {
        val normalized = normalizeRenamePlaylistName(rawName)
            ?: return@withContext RenamePlaylistResult.InvalidName
        runInTransaction {
            val existing = db.playlistDao().getById(playlistId)
                ?: return@runInTransaction RenamePlaylistResult.NotFound
            if (existing.name == normalized) {
                return@runInTransaction RenamePlaylistResult.Unchanged
            }
            val updatedRows = db.playlistDao().updateName(playlistId, normalized)
            if (updatedRows <= 0) {
                RenamePlaylistResult.NotFound
            } else {
                RenamePlaylistResult.Renamed(normalized)
            }
        }
    }

    suspend fun renamePlaylist(playlistId: Long, rawName: String): RenamePlaylistResult =
        renamePlaylistInternal(playlistId, rawName)

    suspend fun deletePlaylist(playlistId: Long) = withContext(Dispatchers.IO) {
        db.withTransaction {
            db.playlistDao().clearPlaylistTracks(playlistId)
            db.playlistDao().deletePlaylist(playlistId)
        }
    }

    suspend fun getPlaylistMeta(playlistId: Long): PlaylistEntity? = db.playlistDao().getById(playlistId)

    fun observePlaylistTracks(playlistId: Long): Flow<List<Track>> =
        db.playlistDao().observeTracks(playlistId).map { list -> list.mapNotNull { it.toTrackOrNull() } }
            .flowOn(Dispatchers.Default)

    suspend fun exportFavoritesPlaylistJson(): Result<String> = withContext(Dispatchers.IO) {
        val tracks = db.favoriteDao().getAllOnce().mapNotNull { it.toTrackOrNull() }
        if (tracks.isEmpty()) {
            Result.failure(IllegalArgumentException("“我喜欢的”中还没有可导出的歌曲"))
        } else {
            Result.success(PlaylistBackupCodec.buildFavoritesPlaylistJson(tracks))
        }
    }

    internal suspend fun exportUserPlaylistJsonInternal(
        playlistId: Long,
        runInTransaction: suspend (suspend () -> Result<Pair<UserPlaylist, List<Track>>>) -> Result<Pair<UserPlaylist, List<Track>>> = { block ->
            db.withTransaction { block() }
        }
    ): Result<Pair<UserPlaylist, String>> = withContext(Dispatchers.IO) {
        val snapshot = runInTransaction {
            val entity = db.playlistDao().getById(playlistId)
                ?: return@runInTransaction Result.failure(IllegalArgumentException("未找到该歌单"))
            val tracks = db.playlistDao().getTracksOnce(playlistId).mapNotNull { it.toTrackOrNull() }
            val playlist = UserPlaylist(
                id = entity.id,
                name = entity.name,
                coverUrl = entity.coverUrl,
                description = entity.description,
                sourceUrl = entity.sourceUrl,
                trackCount = tracks.size,
                createdAt = entity.createdAt
            )
            Result.success(playlist to tracks)
        }.getOrElse { return@withContext Result.failure(it) }
        val (playlist, tracks) = snapshot
        Result.success(playlist to PlaylistBackupCodec.buildSingleUserPlaylistJson(playlist, tracks))
    }

    suspend fun exportUserPlaylistJson(playlistId: Long): Result<Pair<UserPlaylist, String>> =
        exportUserPlaylistJsonInternal(playlistId)

    internal suspend fun exportAllPlaylistsBackupJsonInternal(
        runInTransaction: suspend (suspend () -> Pair<List<Track>, List<Pair<UserPlaylist, List<Track>>>>) -> Pair<List<Track>, List<Pair<UserPlaylist, List<Track>>>> = { block ->
            db.withTransaction { block() }
        }
    ): Result<String> = withContext(Dispatchers.IO) {
        val (favoritesList, playlistsWithTracks) = runInTransaction {
            val favs = db.favoriteDao().getAllOnce().mapNotNull { it.toTrackOrNull() }
            val playlistEntities = db.playlistDao().getAllPlaylistsOnce()
            val pairs = playlistEntities.map { entity ->
                val tracks = db.playlistDao().getTracksOnce(entity.id).mapNotNull { it.toTrackOrNull() }
                val domain = UserPlaylist(
                    id = entity.id,
                    name = entity.name,
                    coverUrl = entity.coverUrl,
                    description = entity.description,
                    sourceUrl = entity.sourceUrl,
                    trackCount = tracks.size,
                    createdAt = entity.createdAt
                )
                domain to tracks
            }
            favs to pairs
        }
        PlaylistBackupCodec.buildFullBackupJson(favoritesList, playlistsWithTracks)
    }

    suspend fun exportAllPlaylistsBackupJson(): Result<String> =
        exportAllPlaylistsBackupJsonInternal()

    internal suspend fun importPlaylistBackupInternal(
        parsed: ParsedPlaylistBackup,
        nowEpochMs: Long = System.currentTimeMillis(),
        runInTransaction: suspend (suspend () -> ImportPlaylistBackupSummary) -> ImportPlaylistBackupSummary = { block ->
            db.withTransaction { block() }
        }
    ): ImportPlaylistBackupSummary = withContext(Dispatchers.IO) {
        if (!parsed.hasAnyContent) {
            return@withContext ImportPlaylistBackupSummary(hasAnyContent = false)
        }
        runInTransaction {
            var truncatedTracksCount = 0

            // 1. Non-destructive merge into Favorites (cap total <= 10,000; preserve [F1, F2, ...] at top)
            val existingFavEntities = db.favoriteDao().getAllOnce()
            val existingFavIds = existingFavEntities.mapTo(HashSet(existingFavEntities.size)) { it.trackId }
            val uniqueNewFavorites = ArrayList<Track>()
            for (track in parsed.favoritesTracks) {
                if (existingFavIds.add(track.id)) {
                    uniqueNewFavorites.add(track)
                }
            }
            val favRemaining = (PlaylistBackupCodec.MAX_FAVORITES_TRACKS - existingFavEntities.size).coerceAtLeast(0)
            val acceptedFavorites = if (uniqueNewFavorites.size <= favRemaining) {
                uniqueNewFavorites
            } else {
                uniqueNewFavorites.take(favRemaining)
            }
            truncatedTracksCount += (uniqueNewFavorites.size - acceptedFavorites.size).coerceAtLeast(0)

            if (acceptedFavorites.isNotEmpty()) {
                val maxExistingFavTime = existingFavEntities.maxOfOrNull { it.addedAt } ?: 0L
                val favBaseNow = maxOf(nowEpochMs, maxExistingFavTime + 1L)
                val favEntities = acceptedFavorites.mapIndexed { idx, track ->
                    FavoriteEntity(
                        trackId = track.id,
                        trackJson = roomJson.encodeToString(track),
                        addedAt = favBaseNow + (acceptedFavorites.size - 1 - idx)
                    )
                }
                favEntities.chunked(500).forEach { batch ->
                    db.favoriteDao().upsertAll(batch)
                }
            }

            // 2. Non-destructive merge / creation of User Playlists (preserve [P1, P2, ...] order)
            val existingPlaylists = db.playlistDao().getAllPlaylistsOnce()
            val playlistByName = LinkedHashMap<String, PlaylistEntity>(existingPlaylists.size + parsed.userPlaylists.size)
            for (entity in existingPlaylists) {
                val norm = normalizePlaylistName(entity.name)
                if (!playlistByName.containsKey(norm)) {
                    playlistByName[norm] = entity
                }
            }

            var simulatedTotal = existingPlaylists.size
            val plannedNewNames = HashSet<String>()
            for (imported in parsed.userPlaylists) {
                val normName = normalizePlaylistName(imported.name)
                if (!playlistByName.containsKey(normName) && !plannedNewNames.contains(normName)) {
                    if (simulatedTotal < MAX_TOTAL_PLAYLISTS) {
                        plannedNewNames.add(normName)
                        simulatedTotal++
                    }
                }
            }
            val newPlaylistsCount = plannedNewNames.size
            val maxExistingPlaylistTime = existingPlaylists.maxOfOrNull { it.createdAt } ?: 0L
            val plBaseNow = maxOf(nowEpochMs, maxExistingPlaylistTime + 1L)

            var currentTotalPlaylists = existingPlaylists.size
            var createIdx = 0
            var addedPlaylistTracksCount = 0
            var skippedPlaylistLimitCount = 0
            val newlyCreatedIds = HashSet<Long>()
            val mergedPlaylistIds = HashSet<Long>()

            for (imported in parsed.userPlaylists) {
                val normName = normalizePlaylistName(imported.name)
                val existing = playlistByName[normName]
                if (existing != null) {
                    val wasCoverBlank = existing.coverUrl.isNullOrBlank()
                    val wasDescBlank = existing.description.isBlank()
                    val wasSourceBlank = existing.sourceUrl.isNullOrBlank()

                    val addRes = addTracksToPlaylistInternal(
                        playlistId = existing.id,
                        tracks = imported.tracks,
                        prepend = false
                    )
                    addedPlaylistTracksCount += addRes.addedCount
                    truncatedTracksCount += addRes.skippedLimitCount

                    val currentDbCover = db.playlistDao().getById(existing.id)?.coverUrl
                    val nextCover = if (wasCoverBlank) {
                        imported.coverUrl?.trim()?.takeIf { it.isNotEmpty() }
                            ?: currentDbCover?.takeIf { it.isNotBlank() }
                    } else {
                        existing.coverUrl
                    }
                    val nextDesc = if (wasDescBlank && imported.description.isNotBlank()) {
                        imported.description
                    } else {
                        existing.description
                    }
                    val importedSource = imported.sourceUrl?.trim()?.takeIf { it.isNotEmpty() }
                    val nextSource = if (wasSourceBlank && importedSource != null) {
                        importedSource
                    } else {
                        existing.sourceUrl
                    }

                    val metaFilled = (wasCoverBlank && !nextCover.isNullOrBlank()) ||
                        (wasDescBlank && nextDesc.isNotBlank()) ||
                        (wasSourceBlank && !nextSource.isNullOrBlank())

                    if (metaFilled || nextCover != currentDbCover) {
                        db.playlistDao().updateImportMetadata(
                            id = existing.id,
                            coverUrl = nextCover,
                            description = nextDesc,
                            sourceUrl = nextSource
                        )
                        playlistByName[normName] = existing.copy(
                            coverUrl = nextCover,
                            description = nextDesc,
                            sourceUrl = nextSource
                        )
                    }

                    if (existing.id !in newlyCreatedIds && (addRes.addedCount > 0 || metaFilled)) {
                        mergedPlaylistIds.add(existing.id)
                    }
                } else {
                    if (currentTotalPlaylists < MAX_TOTAL_PLAYLISTS) {
                        val assignedCreatedAt = plBaseNow + (newPlaylistsCount - 1 - createIdx).coerceAtLeast(0)
                        createIdx++
                        currentTotalPlaylists++

                        val (acceptedTracks, _, skippedLimit) = planPlaylistTrackAdditions(
                            existingTrackIds = emptySet(),
                            tracksToAdd = imported.tracks
                        )
                        truncatedTracksCount += skippedLimit

                        val explicitCover = imported.coverUrl?.trim()?.takeIf { it.isNotEmpty() }
                        val cover = explicitCover
                            ?: acceptedTracks.firstOrNull { !it.coverUrl.isNullOrBlank() }?.coverUrl

                        val entityToInsert = PlaylistEntity(
                            name = normName,
                            coverUrl = cover,
                            description = imported.description,
                            sourceUrl = imported.sourceUrl?.trim()?.takeIf { it.isNotEmpty() },
                            createdAt = assignedCreatedAt
                        )
                        val newId = db.playlistDao().insert(entityToInsert)
                        newlyCreatedIds.add(newId)
                        playlistByName[normName] = entityToInsert.copy(id = newId)

                        if (acceptedTracks.isNotEmpty()) {
                            val addRes = addTracksToPlaylistInternal(
                                playlistId = newId,
                                tracks = acceptedTracks,
                                prepend = false
                            )
                            addedPlaylistTracksCount += addRes.addedCount
                            truncatedTracksCount += addRes.skippedLimitCount
                        }
                    } else {
                        skippedPlaylistLimitCount++
                    }
                }
            }

            ImportPlaylistBackupSummary(
                hasAnyContent = true,
                addedFavoritesCount = acceptedFavorites.size,
                createdPlaylistsCount = newlyCreatedIds.size,
                mergedPlaylistsCount = mergedPlaylistIds.size,
                addedPlaylistTracksCount = addedPlaylistTracksCount,
                truncatedTracksCount = truncatedTracksCount,
                skippedPlaylistLimitCount = skippedPlaylistLimitCount
            )
        }
    }

    suspend fun importPlaylistBackup(parsed: ParsedPlaylistBackup): ImportPlaylistBackupSummary =
        importPlaylistBackupInternal(parsed)

    suspend fun saveSearchQuery(query: String) = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isNotEmpty()) {
            db.withTransaction {
                db.searchHistoryDao().upsert(SearchHistoryEntity(trimmed))
                db.searchHistoryDao().pruneOlderThan(keepLimit = 50)
            }
        }
    }

    suspend fun deleteSearchQuery(query: String) = db.searchHistoryDao().delete(query)

    suspend fun clearSearchHistory() = db.searchHistoryDao().clear()

    private fun mergeListeningTextField(
        existingValue: String,
        incomingValue: String,
        placeholder: String?,
        isStale: Boolean
    ): String {
        val existingTrimmed = existingValue.trim()
        val incomingTrimmed = incomingValue.trim()
        val existingIsMissing = existingTrimmed.isEmpty() || (placeholder != null && existingTrimmed == placeholder)
        val incomingIsValid = incomingTrimmed.isNotEmpty() && (placeholder == null || incomingTrimmed != placeholder)
        return if (isStale) {
            if (existingIsMissing && incomingIsValid) incomingValue
            else if (existingTrimmed.isEmpty() && incomingTrimmed.isNotEmpty()) incomingValue
            else existingValue
        } else {
            if (incomingIsValid) incomingValue
            else if (existingTrimmed.isEmpty() && incomingTrimmed.isNotEmpty()) incomingValue
            else existingValue
        }
    }

    private fun mergeListeningCoverUrl(
        existingCover: String?,
        incomingCover: String?,
        isStale: Boolean
    ): String? {
        val existingValid = existingCover?.takeIf { it.isNotBlank() }
        val incomingValid = incomingCover?.takeIf { it.isNotBlank() }
        return if (isStale) {
            existingValid ?: incomingValid
        } else {
            incomingValid ?: existingValid
        }
    }

    internal suspend fun recordListeningEventInternal(
        event: ListeningEvent,
        notifyVersion: Boolean = true,
        runInTransaction: suspend (suspend () -> Unit) -> Unit = { block -> db.withTransaction { block() } },
        daoProvider: () -> ListeningEventDao = { db.listeningEventDao() }
    ) = withContext(listeningEventDispatcher) {
        runInTransaction {
            val dao = daoProvider()
            val existing = dao.findBySession(event.trackId, event.startedAt)
            val entity = if (existing != null) {
                val isStale = event.listenedMs < existing.listenedMs
                val mergedDurationMs = if (isStale) {
                    if (existing.durationMs > 0L) existing.durationMs else event.durationMs
                } else {
                    if (event.durationMs > 0L) event.durationMs else existing.durationMs
                }
                val mergedTitle = mergeListeningTextField(
                    existingValue = existing.title,
                    incomingValue = event.title,
                    placeholder = "未知曲目",
                    isStale = isStale
                )
                val mergedArtist = mergeListeningTextField(
                    existingValue = existing.artist,
                    incomingValue = event.artist,
                    placeholder = "未知歌手",
                    isStale = isStale
                )
                val mergedAlbum = mergeListeningTextField(
                    existingValue = existing.album,
                    incomingValue = event.album,
                    placeholder = null,
                    isStale = isStale
                )
                val mergedCoverUrl = mergeListeningCoverUrl(
                    existingCover = existing.coverUrl,
                    incomingCover = event.coverUrl,
                    isStale = isStale
                )
                ListeningEventEntity.fromDomain(event).copy(
                    id = existing.id,
                    listenedMs = maxOf(existing.listenedMs, event.listenedMs),
                    durationMs = mergedDurationMs,
                    title = mergedTitle,
                    artist = mergedArtist,
                    album = mergedAlbum,
                    coverUrl = mergedCoverUrl,
                    sourceCode = event.sourceCode.ifBlank { existing.sourceCode }
                )
            } else {
                ListeningEventEntity.fromDomain(event).copy(id = 0L)
            }
            dao.insert(entity)
            if (existing == null && dao.countAll() > MAX_STORED_EVENTS) {
                dao.pruneOlderThan(MAX_STORED_EVENTS)
            }
        }
        if (notifyVersion) {
            _listeningEventsVersion.update { it + 1 }
        }
    }

    suspend fun recordListeningEvent(
        event: ListeningEvent,
        notifyVersion: Boolean = true
    ) = recordListeningEventInternal(event = event, notifyVersion = notifyVersion)

    internal suspend fun clearListeningDataInternal(
        nowEpochMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        runInTransaction: suspend (suspend () -> Unit) -> Unit = { block -> db.withTransaction { block() } },
        eventDaoProvider: () -> ListeningEventDao = { db.listeningEventDao() },
        snapshotDaoProvider: () -> ListeningLegacySnapshotDao = { db.listeningLegacySnapshotDao() }
    ) = withContext(listeningEventDispatcher) {
        val nowZoned = Instant.ofEpochMilli(nowEpochMs).atZone(zoneId)
        val currentMonthKey = "%04d-%02d".format(Locale.US, nowZoned.year, nowZoned.monthValue)
        runInTransaction {
            eventDaoProvider().clearAll()
            val snapshotDao = snapshotDaoProvider()
            snapshotDao.clearAll()
            snapshotDao.upsertMeta(
                ListeningSnapshotMetaEntity(
                    id = 1,
                    initialized = true,
                    snapshotYear = nowZoned.year,
                    snapshotMonthKey = currentMonthKey,
                    snapshotTakenAt = nowEpochMs,
                    clearedByUser = true
                )
            )
        }
        _listeningEventsVersion.update { it + 1 }
    }

    suspend fun clearListeningData(nowEpochMs: Long = System.currentTimeMillis()) =
        clearListeningDataInternal(nowEpochMs = nowEpochMs)

    suspend fun loadListeningIconSummary(): ListeningIconSummary = withContext(Dispatchers.IO) {
        val dao = db.listeningEventDao()
        val totalMs = dao.getTotalListenedMsOnce().coerceAtLeast(0L)
        val dayKeys = dao.getDistinctActiveDayKeysOnce()
            .filter { it.isNotBlank() }
            .toSet()
        ListeningIconSummary(
            totalListenedMs = totalMs,
            activeDayKeys = dayKeys
        )
    }

    suspend fun loadListeningReport(
        period: ListeningReportPeriod,
        nowEpochMs: Long = System.currentTimeMillis()
    ): ListeningReport = withContext(Dispatchers.IO) {
        val zoneId = ZoneId.systemDefault()
        val nowZoned = Instant.ofEpochMilli(nowEpochMs).atZone(zoneId)
        val todayKey = nowZoned.toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE)
        val currentMonthKey = "%04d-%02d".format(Locale.US, nowZoned.year, nowZoned.monthValue)

        val meta = ensureLegacySnapshotInitialized(nowEpochMs)

        val eventEntities = when (period) {
            ListeningReportPeriod.TODAY -> db.listeningEventDao().getByDayOnce(todayKey)
            ListeningReportPeriod.MONTH -> db.listeningEventDao().getByMonthOnce(currentMonthKey)
            ListeningReportPeriod.YEAR -> db.listeningEventDao().getByYearOnce(nowZoned.year)
        }
        val events = eventEntities.map { it.toDomain() }

        val legacySnapshot = if (period == ListeningReportPeriod.TODAY) {
            emptyList()
        } else {
            db.listeningLegacySnapshotDao().getAllOnce().mapNotNull { entity ->
                val track = entity.toTrackOrNull() ?: return@mapNotNull null
                LegacyHistoryRecord(
                    track = track,
                    playCount = entity.playCount.coerceAtLeast(1),
                    playedAt = entity.playedAt
                )
            }
        }
        val knownTracks = db.historyDao().getAllOnce().mapNotNull { it.toTrackOrNull() }
        val favoriteTracks = db.favoriteDao().getAllOnce().mapNotNull { it.toTrackOrNull() }
        val playlistsCount = db.playlistDao().countAllPlaylists()
        val totalPlaylistTracksCount = db.playlistDao().countAllPlaylistTracks()
        val downloadsCount = db.downloadDao().countCompletedOnce()

        ListeningReportBuilder.build(
            period = period,
            events = events,
            legacyHistory = legacySnapshot,
            favorites = favoriteTracks,
            playlistsCount = playlistsCount,
            totalPlaylistTracksCount = totalPlaylistTracksCount,
            downloadsCount = downloadsCount,
            nowEpochMs = nowEpochMs,
            zoneId = zoneId,
            legacySnapshotYear = meta.snapshotYear,
            legacySnapshotMonthKey = meta.snapshotMonthKey,
            knownTracks = knownTracks,
            allowColdStartFavorites = !meta.clearedByUser
        )
    }
}
