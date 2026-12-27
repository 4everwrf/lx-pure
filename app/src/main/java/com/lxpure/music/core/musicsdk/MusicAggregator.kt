package com.lxpure.music.core.musicsdk

import com.lxpure.music.domain.model.ArtistParser
import com.lxpure.music.domain.model.LeaderboardItem
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.OnlinePlaylist
import com.lxpure.music.domain.model.ParsedLyrics
import com.lxpure.music.domain.model.Track
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.OkHttpClient
import java.util.Locale
import kotlin.math.abs

class MusicAggregator(httpClient: OkHttpClient) {
    companion object {
        private val cjkVariantMarkers = listOf(
            "伴奏", "纯音乐", "现场", "演唱会", "翻唱", "原唱", "伴唱",
            "钢琴", "吉他", "弹唱", "清唱", "女声", "男声", "女生版", "男生版",
            "烟嗓", "戏腔", "改编", "网友改编", "自白版", "混音", "变速", "加速版",
            "降调", "铃声", "片段", "口哨", "古筝", "笛子", "二胡", "萨克斯",
            "小提琴", "大提琴", "八音盒", "串烧"
        )
        private val asciiVariantMarkerRegexes = listOf(
            "instrumental", "dj", "remix", "live", "cover", "ktv", "beat", "bgm", "musicbox", "music\\s+box", "medley"
        ).map { marker -> Regex("(?i)(?<![a-z])$marker(?![a-z])") }
        private val vsVariantRegex = Regex(
            "(?i)(?:^|[\\s(（\\[\\-_])vs(?:$|[\\s)）\\]\\-_])|\\([^)]*vs[^)]*\\)|（[^）]*vs[^）]*）"
        )
        private val unofficialArtistMarkers = listOf("翻唱", "原唱", "网友", "翻自")
        private val unofficialArtistAsciiRegex = Regex("(?i)(?<![a-z])cover(?![a-z])")
        private val artistSplitRegex = Regex("[/／、,，&＆;；|｜]")
        private val stripCharsRegex = Regex("[\\s'.,，&\"、()（）`~\\-<>|/\\[\\]!！·]")
        private val unknownArtistTokens = setOf("未知歌手", "unknown", "unknownartist", "佚名", "未知")

        /**
         * Platform priority tuned by real-world playback success rate across community LX sources:
         * WY (4) > TX (3) > KW (2) > KG (1) > MG (0)
         */
        fun platformPriority(source: MusicSource): Int = when (source) {
            MusicSource.LOCAL -> 5
            MusicSource.WY -> 4
            MusicSource.TX -> 3
            MusicSource.KW -> 2
            MusicSource.KG -> 1
            MusicSource.MG -> 0
            MusicSource.SODA -> -1
        }

        /**
         * Picks the primary track and orders alternate platform tracks by real playback reliability first,
         * preserving original search rank within each platform so rank #1 is never demoted by an obscure remaster.
         */
        fun selectPrimaryAndAlternates(group: List<Track>): Track {
            val bestPerPlatform = group.distinctBy { it.source }
            val sorted = bestPerPlatform.sortedWith(
                compareByDescending<Track> { platformPriority(it.source) }
                    .thenByDescending { !it.coverUrl.isNullOrBlank() }
                    .thenByDescending { it.qualities.size }
            )
            val primary = sorted.first()
            val alternates = sorted.drop(1)
            val resolvedArtistNames = primary.artistNames.ifEmpty {
                alternates.firstOrNull { it.artistNames.isNotEmpty() }?.artistNames.orEmpty()
            }
            return primary.copy(alternates = alternates, artistNames = resolvedArtistNames)
        }

        internal fun normalizeText(str: String): String =
            str.lowercase(Locale.ROOT).replace(stripCharsRegex, "")

        internal fun extractBaseTitle(title: String): String {
            val trimmed = title.trim()
            if (trimmed.isEmpty()) return ""
            val splitIndices = listOf(
                trimmed.indexOf('('),
                trimmed.indexOf('（'),
                trimmed.indexOf('【'),
                trimmed.indexOf('['),
                trimmed.indexOf(" - "),
                trimmed.indexOf(" — "),
                trimmed.indexOf(" – "),
                trimmed.indexOf("-《"),
                trimmed.indexOf("—《"),
                trimmed.indexOf("–《"),
                trimmed.indexOf("《")
            ).filter { it > 0 }
            val cutIdx = splitIndices.minOrNull() ?: return trimmed
            val prefix = trimmed.substring(0, cutIdx).trim()
            return prefix.ifEmpty { trimmed }
        }

        internal fun isCjkChar(ch: Char): Boolean {
            val code = ch.code
            return (code in 0x4E00..0x9FFF) ||
                (code in 0x3400..0x4DBF) ||
                (code in 0xF900..0xFAFF) ||
                (code in 0x3040..0x30FF) ||
                (code in 0xAC00..0xD7AF)
        }

        internal fun containsCjk(str: String): Boolean = str.any { isCjkChar(it) }

        internal fun containsPlusMarker(str: String): Boolean =
            str.contains('+') || str.contains('＋')

        private fun isPureAsciiAlias(s: String): Boolean =
            s.length >= 2 && s.all { it in 'a'..'z' || it in '0'..'9' } && s.any { it in 'a'..'z' }

        private fun isPureCjk(s: String): Boolean =
            s.isNotEmpty() && s.all { isCjkChar(it) }

        internal fun artistTokens(artist: String): Set<String> =
            artist.split(artistSplitRegex)
                .map { normalizeText(it) }
                .filter { it.isNotEmpty() && it !in unknownArtistTokens }
                .toSet()

        internal fun isArtistTokenMatch(tokenA: String, tokenB: String): Boolean {
            if (tokenA.isEmpty() || tokenB.isEmpty()) return false
            if (tokenA == tokenB) return true
            val (shorter, longer) = if (tokenA.length <= tokenB.length) tokenA to tokenB else tokenB to tokenA
            if (shorter.length >= 2) {
                val remainder = when {
                    longer.startsWith(shorter) -> longer.removePrefix(shorter)
                    longer.endsWith(shorter) -> longer.removeSuffix(shorter)
                    else -> null
                }
                if (remainder != null) {
                    if (remainder.isEmpty()) return true
                    if ((isPureCjk(shorter) && isPureAsciiAlias(remainder)) ||
                        (isPureAsciiAlias(shorter) && isPureCjk(remainder))
                    ) {
                        return true
                    }
                }
            }
            // Reordered CJK + Latin alias parity (e.g. "G.E.M. 邓紫棋" vs "邓紫棋 (G.E.M.)", "周杰伦 (Jay Chou)" vs "Jay Chou (周杰伦)")
            val onlyCjkAndAsciiA = tokenA.all { isCjkChar(it) || it in 'a'..'z' || it in '0'..'9' }
            val onlyCjkAndAsciiB = tokenB.all { isCjkChar(it) || it in 'a'..'z' || it in '0'..'9' }
            if (onlyCjkAndAsciiA && onlyCjkAndAsciiB) {
                val cjkA = tokenA.filter { isCjkChar(it) }
                val cjkB = tokenB.filter { isCjkChar(it) }
                if (cjkA.length >= 2 && cjkA == cjkB) {
                    val nonCjkA = tokenA.filterNot { isCjkChar(it) }
                    val nonCjkB = tokenB.filterNot { isCjkChar(it) }
                    val validA = nonCjkA.isEmpty() || isPureAsciiAlias(nonCjkA)
                    val validB = nonCjkB.isEmpty() || isPureAsciiAlias(nonCjkB)
                    if (validA && validB) return true
                }
            }
            return false
        }

        internal fun hasUnofficialArtistMarker(artistA: String, artistB: String): Boolean {
            val aLower = artistA.lowercase(Locale.ROOT)
            val bLower = artistB.lowercase(Locale.ROOT)
            if (containsPlusMarker(artistA) != containsPlusMarker(artistB)) return true
            if (unofficialArtistMarkers.any { marker -> aLower.contains(marker) != bLower.contains(marker) }) {
                return true
            }
            if (unofficialArtistAsciiRegex.containsMatchIn(artistA) !=
                unofficialArtistAsciiRegex.containsMatchIn(artistB)
            ) {
                return true
            }
            return false
        }

        internal fun hasVariantMismatch(titleA: String, titleB: String): Boolean {
            val a = titleA.lowercase(Locale.ROOT)
            val b = titleB.lowercase(Locale.ROOT)
            if (cjkVariantMarkers.any { marker -> a.contains(marker) != b.contains(marker) }) {
                return true
            }
            if (asciiVariantMarkerRegexes.any { regex -> regex.containsMatchIn(titleA) != regex.containsMatchIn(titleB) }) {
                return true
            }
            return vsVariantRegex.containsMatchIn(titleA) != vsVariantRegex.containsMatchIn(titleB)
        }

        internal fun isTrackMatch(source: Track, candidate: Track, maxDurationDiffMs: Long = 7_000L): Boolean {
            val fTitle = normalizeText(source.title)
            val cTitle = normalizeText(candidate.title)
            if (fTitle.isEmpty() || cTitle.isEmpty()) return false
            if (hasVariantMismatch(source.title, candidate.title)) return false
            if (hasUnofficialArtistMarker(source.artist, candidate.artist)) return false
            if (containsPlusMarker(source.title) != containsPlusMarker(candidate.title)) return false

            val fBase = normalizeText(extractBaseTitle(source.title))
            val cBase = normalizeText(extractBaseTitle(candidate.title))
            val titleMatch = (cTitle == fTitle) || (fBase.isNotEmpty() && cBase.isNotEmpty() && cBase == fBase)
            if (!titleMatch) return false

            val fTokens = artistTokens(source.artist)
            val cTokens = artistTokens(candidate.artist)
            val artistMatch = when {
                fTokens.isNotEmpty() && cTokens.isEmpty() -> false
                fTokens.isEmpty() -> true
                else -> fTokens.any { ft -> cTokens.any { ct -> isArtistTokenMatch(ft, ct) } }
            }
            if (!artistMatch) return false

            return source.durationMs <= 0L || candidate.durationMs <= 0L ||
                abs(source.durationMs - candidate.durationMs) <= maxDurationDiffMs
        }
    }

    val netEase = NetEaseProvider(httpClient)
    val qq = QqMusicProvider(httpClient)
    val kuwo = KuwoProvider(httpClient)
    val kugou = KugouProvider(httpClient)
    val qishui = QishuiProvider(httpClient)

    suspend fun searchSinglePlatform(source: MusicSource, query: String, page: Int = 1, limit: Int = 25): List<Track> =
        when (source) {
            MusicSource.WY -> netEase.search(query, page, limit)
            MusicSource.TX -> qq.search(query, page, limit)
            MusicSource.KW -> kuwo.search(query, page, limit)
            MusicSource.KG -> kugou.search(query, page, limit)
            else -> emptyList()
        }

    /**
     * Queries WY, TX, KW, KG concurrently and deduplicates identical tracks while preserving
     * alternate platform tracks on the primary item for instant silent fallback.
     */
    suspend fun searchAggregated(query: String, limitPerPlatform: Int = 15): List<Track> = coroutineScope {
        val platforms = listOf(MusicSource.WY, MusicSource.TX, MusicSource.KW, MusicSource.KG)
        val batches = platforms.map { platform ->
            async { suspendRunCatching { searchSinglePlatform(platform, query, 1, limitPerPlatform) }.getOrDefault(emptyList()) }
        }.awaitAll()

        // Interleave by rank so top matches from all platforms surface fairly
        val interleaved = mutableListOf<Track>()
        val maxLen = batches.maxOfOrNull { it.size } ?: 0
        for (i in 0 until maxLen) {
            batches.forEach { batch ->
                if (i < batch.size) interleaved.add(batch[i])
            }
        }

        // Group only truly equivalent cross-platform tracks (never collapsing distinct durations or same-platform tracks)
        val groups = mutableListOf<MutableList<Track>>()
        val keyBuckets = HashMap<String, MutableList<MutableList<Track>>>()

        interleaved.forEach { track ->
            val key = normalizeKey(track.title, track.artist)
            val buckets = keyBuckets.getOrPut(key) { mutableListOf() }
            val matchingGroup = buckets.firstOrNull { group ->
                val head = group.first()
                group.none { it.source == track.source } &&
                    isTrackMatch(head, track, maxDurationDiffMs = 12_000L) &&
                    isTrackMatch(track, head, maxDurationDiffMs = 12_000L)
            }
            if (matchingGroup != null) {
                matchingGroup.add(track)
            } else {
                val newGroup = mutableListOf(track)
                buckets.add(newGroup)
                groups.add(newGroup)
            }
        }

        groups.map { group -> selectPrimaryAndAlternates(group) }
    }

    /**
     * Searches other platforms for equivalent tracks to enable silent cross-platform fallback.
     */
    suspend fun findAlternativeTracks(track: Track, allowedPlatformCodes: Set<String>): List<Track> = coroutineScope {
        val targetPlatforms = listOf(MusicSource.WY, MusicSource.TX, MusicSource.KW, MusicSource.KG)
            .filter { it != track.source && it.code in allowedPlatformCodes }
        if (targetPlatforms.isEmpty()) return@coroutineScope emptyList()

        val fTitle = normalizeText(track.title)
        if (fTitle.isEmpty()) return@coroutineScope emptyList()

        val primaryArtist = ArtistParser.extractArtists(track).firstOrNull().orEmpty()
        val query = "${track.title} $primaryArtist".trim()

        val candidates = targetPlatforms.map { platform ->
            async { suspendRunCatching { searchSinglePlatform(platform, query, 1, 10) }.getOrDefault(emptyList()) }
        }.awaitAll().flatten()

        candidates.filter { candidate ->
            isTrackMatch(track, candidate)
        }.sortedWith(
            compareBy<Track> { if (normalizeText(it.title) == fTitle) 0 else 1 }
                .thenByDescending { platformPriority(it.source) }
                .thenBy { candidate ->
                    if (track.durationMs > 0L && candidate.durationMs > 0L) {
                        abs(track.durationMs - candidate.durationMs)
                    } else {
                        3000L
                    }
                }
        )
    }

    suspend fun getHotPlaylists(source: MusicSource, page: Int = 1): List<OnlinePlaylist> = when (source) {
        MusicSource.WY -> netEase.getHotPlaylists(page)
        MusicSource.TX -> qq.getHotPlaylists(page)
        MusicSource.KW -> kuwo.getHotPlaylists(page)
        MusicSource.SODA -> qishui.getHotPlaylists(page)
        else -> netEase.getHotPlaylists(page)
    }

    fun getLeaderboards(source: MusicSource): List<LeaderboardItem> = when (source) {
        MusicSource.WY -> netEase.leaderboards
        MusicSource.TX -> qq.leaderboards
        MusicSource.KW -> kuwo.leaderboards
        MusicSource.SODA -> qishui.leaderboards
        else -> netEase.leaderboards
    }

    suspend fun getPlaylistDetail(source: MusicSource, idOrUrl: String): Result<PlaylistDetailResult> = when (source) {
        MusicSource.WY -> netEase.getPlaylistDetail(idOrUrl)
        MusicSource.TX -> qq.getPlaylistDetail(idOrUrl)
        MusicSource.KW -> kuwo.getPlaylistDetail(idOrUrl)
        MusicSource.SODA -> qishui.getPlaylistDetail(idOrUrl)
        else -> Result.failure(IllegalArgumentException("暂不支持该平台歌单详情"))
    }

    suspend fun getLeaderboardDetail(board: LeaderboardItem): Result<PlaylistDetailResult> = when (board.source) {
        MusicSource.WY -> netEase.getPlaylistDetail(board.bangId)
        MusicSource.TX -> qq.getLeaderboardDetail(board)
        MusicSource.KW -> kuwo.getLeaderboardDetail(board)
        MusicSource.SODA -> qishui.getLeaderboardDetail(board)
        else -> Result.failure(IllegalArgumentException("暂不支持该平台榜单"))
    }

    /**
     * Auto-detects platform from any pasted share copy or playlist URL (NetEase / QQ / Kuwo).
     */
    suspend fun importExternalPlaylist(rawInput: String, preferredSource: MusicSource? = null): Result<PlaylistDetailResult> {
        val text = rawInput.trim()
        if (text.isEmpty()) return Result.failure(IllegalArgumentException("请粘贴歌单链接或歌单 ID"))

        val detected = when {
            text.contains("163.com", ignoreCase = true) || text.contains("163cn.tv", ignoreCase = true) -> MusicSource.WY
            text.contains("qq.com", ignoreCase = true) -> MusicSource.TX
            text.contains("kuwo.cn", ignoreCase = true) -> MusicSource.KW
            preferredSource != null -> preferredSource
            else -> MusicSource.WY
        }
        return getPlaylistDetail(detected, text)
    }

    suspend fun fetchLyrics(track: Track, resolvedTrack: Track? = null): ParsedLyrics {
        val attemptedKeys = HashSet<String>()

        suspend fun fetchDirect(target: Track): ParsedLyrics {
            if (target.isLocal || target.source == MusicSource.MG) {
                return ParsedLyrics()
            }
            val directIdentifier = target.songmid.trim().ifEmpty {
                if (target.source == MusicSource.KG) target.hash?.trim().orEmpty() else ""
            }
            if (directIdentifier.isEmpty()) {
                return ParsedLyrics()
            }
            val key = "${target.source.code}:$directIdentifier"
            if (!attemptedKeys.add(key)) return ParsedLyrics()
            return when (target.source) {
                MusicSource.WY -> netEase.getLyric(target.songmid)
                MusicSource.TX -> qq.getLyric(target.songmid)
                MusicSource.KW -> kuwo.getLyric(target.songmid)
                MusicSource.KG -> kugou.getLyric(target)
                MusicSource.SODA -> qishui.getLyric(target.songmid)
                else -> ParsedLyrics()
            }
        }

        // Step 1: Original track direct fetch
        val direct = fetchDirect(track)
        if (!direct.isEmpty) return direct

        // Step 2: Cross-platform resolvedTrack & track.alternates (deduplicated)
        val crossPlatformCandidates = listOfNotNull(resolvedTrack) + track.alternates
        for (candidate in crossPlatformCandidates) {
            val parsed = fetchDirect(candidate)
            if (!parsed.isEmpty) return parsed
        }

        // Step 3: Concurrent NetEase & QQ Music search fallback (bounded top 2 per platform)
        if (track.title.isBlank()) return ParsedLyrics()
        val primaryArtist = ArtistParser.extractArtists(track).firstOrNull().orEmpty()
        val query = "${track.title} $primaryArtist".trim()
        if (query.isEmpty()) return ParsedLyrics()

        val (wyCandidates, txCandidates) = coroutineScope {
            val wyDeferred = async {
                suspendRunCatching { netEase.search(query, 1, 5) }.getOrDefault(emptyList())
            }
            val txDeferred = async {
                suspendRunCatching { qq.search(query, 1, 5) }.getOrDefault(emptyList())
            }
            wyDeferred.await() to txDeferred.await()
        }

        val wyMatched = wyCandidates.filter { cand ->
            cand.songmid.isNotBlank() &&
                "${cand.source.code}:${cand.songmid}" !in attemptedKeys &&
                isTrackMatch(track, cand, maxDurationDiffMs = 10_000L)
        }.take(2)
        for (cand in wyMatched) {
            val parsed = fetchDirect(cand)
            if (!parsed.isEmpty) return parsed
        }

        val txMatched = txCandidates.filter { cand ->
            cand.songmid.isNotBlank() &&
                "${cand.source.code}:${cand.songmid}" !in attemptedKeys &&
                isTrackMatch(track, cand, maxDurationDiffMs = 10_000L)
        }.take(2)
        for (cand in txMatched) {
            val parsed = fetchDirect(cand)
            if (!parsed.isEmpty) return parsed
        }

        return ParsedLyrics()
    }

    suspend fun resolveCoverIfNeeded(track: Track): String? {
        if (!track.coverUrl.isNullOrBlank()) return track.coverUrl
        if (track.source == MusicSource.KW) {
            return kuwo.resolveCover(track.songmid)
        }
        return null
    }

    private fun normalizeKey(title: String, artist: String): String {
        val sortedArtists = artistTokens(artist).sorted().joinToString("_")
        return "${normalizeText(title)}_$sortedArtists"
    }
}
