package com.lxpure.music.data.backup

import com.lxpure.music.data.repository.LibraryRepository
import com.lxpure.music.domain.model.ArtistParser
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.QualityInfo
import com.lxpure.music.domain.model.Track
import com.lxpure.music.domain.model.UserPlaylist
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.GZIPInputStream

data class ImportedUserPlaylist(
    val name: String,
    val description: String = "",
    val coverUrl: String? = null,
    val sourceUrl: String? = null,
    val tracks: List<Track> = emptyList()
)

data class ParsedPlaylistBackup(
    val favoritesTracks: List<Track>,
    val userPlaylists: List<ImportedUserPlaylist>,
    val isSingleList: Boolean,
    val sourceFormat: String
) {
    val hasAnyContent: Boolean
        get() = favoritesTracks.isNotEmpty() || userPlaylists.isNotEmpty()
}

object PlaylistBackupCodec {

    const val MAX_IMPORT_COMPRESSED_BYTES: Int = 8 * 1024 * 1024
    const val MAX_IMPORT_PLAIN_JSON_BYTES: Int = 16 * 1024 * 1024
    const val MAX_IMPORT_DECOMPRESSED_BYTES: Int = 16 * 1024 * 1024
    const val MAX_FAVORITES_TRACKS: Int = 10_000

    private const val MAX_SHAREABLE_URL_LENGTH = 1024
    private const val MAX_COVER_URL_LENGTH = 2048
    private const val MAX_LOCAL_URI_LENGTH = 512
    private const val MAX_PLAYLIST_DESCRIPTION_LENGTH = 1000
    private const val MAX_TRACK_DURATION_MS: Long = 86_400_000L * 30L

    private val unsafeFileCharsRegex = Regex("[/\\\\:*?\"<>|\\u0000-\\u001F]")
    private val multiWhitespaceRegex = Regex("\\s+")
    private val lineBreakOrTabRegex = Regex("[\\r\\n\\t]+")
    private val multiSpacesRegex = Regex(" {2,}")
    private val embeddedHttpUrlRegex = Regex("(?i)https?://[^\\s\"'<>，。；！）)】\\]]+")
    private val platformIdSourceRegex = Regex("^([A-Za-z]+):([A-Za-z0-9_-]+)$")
    private val strictMediaStoreUriRegex = Regex("^content://media/[A-Za-z0-9/_.-]+$")
    private val lxOfficialSourceCodes = setOf("wy", "tx", "kw", "kg", "mg")

    private val exportJson = Json {
        prettyPrint = false
        encodeDefaults = true
    }

    private val importJson = Json {
        ignoreUnknownKeys = true
    }

    fun isGzipHeader(firstByte: Int, secondByte: Int): Boolean =
        firstByte == 0x1F && secondByte == 0x8B

    fun sanitizeFileName(raw: String): String {
        val cleaned = raw
            .replace(unsafeFileCharsRegex, "_")
            .replace(multiWhitespaceRegex, " ")
            .trim { it == ' ' || it == '.' || it == '_' || it.isWhitespace() }
            .take(48)
            .trim { it == ' ' || it == '.' || it == '_' || it.isWhitespace() }
        return cleaned.ifBlank { "playlist" }
    }

    fun defaultPlainTextFileName(playlistName: String): String =
        "${sanitizeFileName(playlistName)}.txt"

    fun defaultSinglePlaylistJsonFileName(playlistName: String): String =
        "lx_list_part_${sanitizeFileName(playlistName)}.json"

    fun defaultFullBackupFileName(date: LocalDate = LocalDate.now()): String =
        "lx_list_backup_${date.format(DateTimeFormatter.BASIC_ISO_DATE)}.json"

    fun formatPlainTextTrackList(tracks: List<Track>): String {
        if (tracks.isEmpty()) return ""
        return tracks.mapNotNull { track ->
            val cleanTitle = track.title
                .replace(lineBreakOrTabRegex, " ")
                .replace(multiSpacesRegex, " ")
                .trim()
            if (cleanTitle.isEmpty()) return@mapNotNull null

            val cleanArtist = track.artist
                .replace(lineBreakOrTabRegex, " ")
                .replace(multiSpacesRegex, " ")
                .trim()
            if (cleanArtist.isEmpty() || ArtistParser.isUnknownPlaceholder(cleanArtist)) {
                cleanTitle
            } else {
                "$cleanTitle - $cleanArtist"
            }
        }.joinToString("\n")
    }

    fun sanitizeHttpCoverUrl(raw: String?): String? {
        if (raw == null) return null
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_COVER_URL_LENGTH) return null
        if (trimmed.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) return null
        val isHttp = trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        if (!isHttp) return null
        val rest = trimmed.substringAfter("://", "")
        if (rest.isEmpty()) return null
        return trimmed
    }

    fun resolveShareableSourceUrl(rawSourceUrl: String?): String? {
        if (rawSourceUrl.isNullOrBlank()) return null
        val trimmed = rawSourceUrl.trim()

        val urlMatch = embeddedHttpUrlRegex.find(trimmed)
        if (urlMatch != null) {
            val cleanedUrl = urlMatch.value.trimEnd { ch ->
                ch == ')' || ch == ']' || ch == ',' || ch == '.' || ch == ';' || ch == '!' ||
                    ch == '，' || ch == '。' || ch == '；' || ch == '！' || ch == '）' || ch == '】'
            }
            val bodyAfterScheme = cleanedUrl.substringAfter("://", "")
            if (cleanedUrl.length <= MAX_SHAREABLE_URL_LENGTH && bodyAfterScheme.isNotBlank() && '.' in bodyAfterScheme) {
                return cleanedUrl
            }
        }

        val platformMatch = platformIdSourceRegex.matchEntire(trimmed) ?: return null
        val platform = platformMatch.groupValues[1].lowercase(Locale.ROOT)
        val id = platformMatch.groupValues[2]
        return when (platform) {
            "wy" -> "https://music.163.com/#/playlist?id=$id"
            "tx" -> "https://y.qq.com/n/ryqq/playlist/$id"
            "kw" -> "https://www.kuwo.cn/playlist_detail/$id"
            else -> null
        }
    }

    fun buildFavoritesPlaylistJson(favorites: List<Track>): String {
        val payload = buildJsonObject {
            put("type", "playListPart_v2")
            put("data", buildFavoritesListObject(favorites))
        }
        return exportJson.encodeToString(JsonObject.serializer(), payload)
    }

    fun buildSingleUserPlaylistJson(playlist: UserPlaylist, tracks: List<Track>): String {
        val payload = buildJsonObject {
            put("type", "playListPart_v2")
            put("data", buildUserPlaylistObject(playlist, tracks))
        }
        return exportJson.encodeToString(JsonObject.serializer(), payload)
    }

    fun buildFullBackupJson(
        favorites: List<Track>,
        playlists: List<Pair<UserPlaylist, List<Track>>>
    ): Result<String> {
        if (favorites.isEmpty() && playlists.isEmpty()) {
            return Result.failure(IllegalArgumentException("当前没有可导出的收藏或歌单"))
        }
        val payload = buildJsonObject {
            put("type", "playList_v2")
            put("data", buildJsonArray {
                if (favorites.isNotEmpty()) {
                    add(buildFavoritesListObject(favorites))
                }
                playlists.forEach { (playlist, tracks) ->
                    add(buildUserPlaylistObject(playlist, tracks))
                }
            })
        }
        return Result.success(exportJson.encodeToString(JsonObject.serializer(), payload))
    }

    fun trackToLxV2MusicInfo(track: Track): JsonObject {
        val sourceCode = track.source.code
        val effectiveSongmid = track.songmid.ifBlank {
            track.id.removePrefix("${sourceCode}_")
        }
        val baseId = track.id.ifBlank {
            "${sourceCode}_$effectiveSongmid"
        }
        // Original LX Music uses `<audioId>_<hash>` (without `kg_` prefix) for Kugou tracks.
        val exportedId = if (
            track.source == MusicSource.KG &&
            baseId.length > 3 &&
            baseId.startsWith("kg_", ignoreCase = true)
        ) {
            baseId.substring(3)
        } else {
            baseId
        }
        val formattedInterval = track.formattedDuration
        val safeCoverUrl = sanitizeHttpCoverUrl(track.coverUrl) ?: ""

        return buildJsonObject {
            put("id", exportedId)
            put("name", track.title)
            put("singer", track.artist)
            put("source", sourceCode)
            if (formattedInterval.isNotBlank()) {
                put("interval", formattedInterval)
            } else {
                put("interval", JsonNull)
            }
            put("meta", buildJsonObject {
                put("albumName", track.album)
                put("picUrl", safeCoverUrl)

                if (track.source == MusicSource.LOCAL) {
                    val localFile = track.localUri?.takeIf { it.isNotBlank() } ?: effectiveSongmid
                    put("songId", localFile)
                    put("filePath", localFile)
                    val ext = localFile
                        .substringAfterLast('.', "")
                        .lowercase(Locale.ROOT)
                        .takeIf { it.length in 1..8 && it.all(Char::isLetterOrDigit) }
                        ?: ""
                    put("ext", ext)
                } else {
                    val numericWyId = if (track.source == MusicSource.WY) {
                        effectiveSongmid.toLongOrNull()
                    } else {
                        null
                    }
                    if (numericWyId != null) {
                        put("songId", numericWyId)
                    } else {
                        put("songId", effectiveSongmid)
                    }

                    val effectiveQualities = track.qualities
                        .filter { it.type.isNotBlank() }
                        .ifEmpty {
                            listOf(
                                QualityInfo("128k"),
                                QualityInfo("320k"),
                                QualityInfo("flac")
                            )
                        }

                    put("qualitys", buildJsonArray {
                        effectiveQualities.forEach { q ->
                            add(buildJsonObject {
                                put("type", q.type)
                                put("size", q.size)
                                if (!q.hash.isNullOrBlank()) put("hash", q.hash)
                            })
                        }
                    })

                    put("_qualitys", buildJsonObject {
                        effectiveQualities.forEach { q ->
                            put(q.type, buildJsonObject {
                                put("size", q.size)
                                if (!q.hash.isNullOrBlank()) put("hash", q.hash)
                            })
                        }
                    })

                    if (!track.albumId.isNullOrBlank()) put("albumId", track.albumId)
                    if (!track.albumMid.isNullOrBlank()) put("albumMid", track.albumMid)
                    if (!track.strMediaMid.isNullOrBlank()) put("strMediaMid", track.strMediaMid)
                    if (!track.hash.isNullOrBlank()) put("hash", track.hash)
                    if (!track.songId.isNullOrBlank()) {
                        track.songId.toLongOrNull()?.let { put("id", it) } ?: put("id", track.songId)
                        put("lxPureSongId", track.songId)
                    }
                    if (track.source == MusicSource.MG) {
                        put("copyrightId", effectiveSongmid)
                    }
                }

                if (track.durationMs > 0L) {
                    put("lxPureDurationMs", track.durationMs)
                }
                if (track.artistNames.isNotEmpty()) {
                    put("lxPureArtistNames", buildJsonArray {
                        track.artistNames.forEach { artistName ->
                            add(JsonPrimitive(artistName))
                        }
                    })
                }
                if (track.songmid.isNotBlank()) {
                    put("lxPureSongmid", track.songmid)
                }
            })
        }
    }

    private fun buildFavoritesListObject(favorites: List<Track>): JsonObject = buildJsonObject {
        put("id", "love")
        put("name", "我喜欢的")
        put("list", buildJsonArray {
            favorites.forEach { track ->
                add(trackToLxV2MusicInfo(track))
            }
        })
    }

    private fun buildUserPlaylistObject(playlist: UserPlaylist, tracks: List<Track>): JsonObject = buildJsonObject {
        put("id", "userlist_${playlist.id}")
        put("name", playlist.name)
        put("locationUpdateTime", playlist.createdAt)

        val trimmedSourceUrl = playlist.sourceUrl?.trim()
        if (!trimmedSourceUrl.isNullOrEmpty()) {
            val match = platformIdSourceRegex.matchEntire(trimmedSourceUrl)
            if (match != null) {
                val src = match.groupValues[1].lowercase(Locale.ROOT)
                val listId = match.groupValues[2]
                if (src in lxOfficialSourceCodes) {
                    put("source", src)
                    put("sourceListId", listId)
                }
            }
            put("lxPureSourceUrl", trimmedSourceUrl)
        }
        if (playlist.description.isNotBlank()) {
            put("lxPureDescription", playlist.description)
        }
        val safeCover = sanitizeHttpCoverUrl(playlist.coverUrl)
        if (safeCover != null) {
            put("lxPureCoverUrl", safeCover)
        }
        put("list", buildJsonArray {
            tracks.forEach { track ->
                add(trackToLxV2MusicInfo(track))
            }
        })
    }

    fun parseBackupPayload(rawBytes: ByteArray): Result<ParsedPlaylistBackup> {
        if (rawBytes.isEmpty()) {
            return Result.failure(IllegalArgumentException("备份文件内容为空"))
        }

        val isGzip = rawBytes.size >= 2 &&
            isGzipHeader(rawBytes[0].toInt() and 0xFF, rawBytes[1].toInt() and 0xFF)

        if (isGzip) {
            if (rawBytes.size > MAX_IMPORT_COMPRESSED_BYTES) {
                return Result.failure(IllegalArgumentException("压缩备份文件过大（上限 8 MB）"))
            }
        } else {
            if (rawBytes.size > MAX_IMPORT_PLAIN_JSON_BYTES) {
                return Result.failure(IllegalArgumentException("JSON 备份文件过大（上限 16 MB）"))
            }
        }

        val jsonBytes = if (isGzip) {
            decompressGzipBounded(rawBytes).getOrElse { return Result.failure(it) }
        } else {
            if (rawBytes.any { it == 0.toByte() }) {
                return Result.failure(IllegalArgumentException("不是有效的歌单 JSON 或洛雪 .lxmc 备份文件"))
            }
            rawBytes
        }

        if (jsonBytes.isEmpty()) {
            return Result.failure(IllegalArgumentException("备份文件内容为空"))
        }
        if (jsonBytes.any { it == 0.toByte() }) {
            return Result.failure(IllegalArgumentException("不是有效的歌单 JSON 或洛雪 .lxmc 备份文件"))
        }

        val rawText = String(jsonBytes, StandardCharsets.UTF_8)
            .removePrefix("\uFEFF")
            .trim()
        if (rawText.isEmpty()) {
            return Result.failure(IllegalArgumentException("备份文件内容为空"))
        }

        var rootElement = runCatching { importJson.parseToJsonElement(rawText) }.getOrElse {
            return Result.failure(IllegalArgumentException("不是有效的歌单 JSON 或洛雪 .lxmc 备份文件"))
        }
        if (rootElement is JsonPrimitive && rootElement.isString) {
            val innerText = rootElement.content.removePrefix("\uFEFF").trim()
            if (innerText.startsWith("{")) {
                rootElement = runCatching { importJson.parseToJsonElement(innerText) }.getOrElse {
                    return Result.failure(IllegalArgumentException("不是有效的歌单 JSON 或洛雪 .lxmc 备份文件"))
                }
            }
        }

        val rootObj = rootElement as? JsonObject
            ?: return Result.failure(IllegalArgumentException("不是有效的歌单 JSON 或洛雪 .lxmc 备份文件"))

        val envelopeType = rootObj.stringOrNull("type")?.trim()?.takeIf { it.isNotEmpty() }
        if (envelopeType == null) {
            if (rootObj["scripts"] is JsonArray || rootObj["sources"] is JsonArray) {
                return Result.failure(IllegalArgumentException("这是音源脚本包，请前往「自定义音源管理」导入"))
            }
            return Result.failure(IllegalArgumentException("不支持的歌单备份格式"))
        }

        val isV2: Boolean
        val isSingleList: Boolean
        val rawListObjects: List<JsonObject>

        when (envelopeType) {
            "lx-sources" ->
                return Result.failure(IllegalArgumentException("这是音源脚本包，请前往「自定义音源管理」导入"))

            "setting", "setting_v2" ->
                return Result.failure(IllegalArgumentException("这是洛雪设置备份文件，不包含歌单数据"))

            "playListPart_v2" -> {
                isV2 = true
                isSingleList = true
                val dataObj = rootObj["data"] as? JsonObject
                    ?: return Result.failure(IllegalArgumentException("不支持的歌单备份格式"))
                rawListObjects = extractListObjectsFromObject(dataObj, fallbackId = null)
            }

            "playListPart", "defautlList", "defaultList" -> {
                isV2 = false
                isSingleList = true
                val fallbackId = if (envelopeType == "defautlList" || envelopeType == "defaultList") {
                    "default"
                } else {
                    null
                }
                val dataElem = rootObj["data"]
                rawListObjects = when (dataElem) {
                    is JsonObject -> extractListObjectsFromObject(dataElem, fallbackId = fallbackId)
                    is JsonArray -> if (fallbackId != null) {
                        listOf(buildJsonObject {
                            put("id", fallbackId)
                            put("list", dataElem)
                        })
                    } else {
                        return Result.failure(IllegalArgumentException("不支持的歌单备份格式"))
                    }
                    else -> return Result.failure(IllegalArgumentException("不支持的歌单备份格式"))
                }
            }

            "playList_v2" -> {
                isV2 = true
                isSingleList = false
                val dataArr = rootObj["data"] as? JsonArray
                    ?: return Result.failure(IllegalArgumentException("不支持的歌单备份格式"))
                rawListObjects = dataArr.mapNotNull { it as? JsonObject }
            }

            "playList" -> {
                isV2 = false
                isSingleList = false
                val dataElem = rootObj["data"]
                rawListObjects = when (dataElem) {
                    is JsonArray -> dataElem.mapNotNull { it as? JsonObject }
                    is JsonObject -> extractListObjectsFromObject(dataElem, fallbackId = null)
                    else -> return Result.failure(IllegalArgumentException("不支持的歌单备份格式"))
                }
            }

            "allData_v2" -> {
                isV2 = true
                isSingleList = false
                val playListArr = (rootObj["playList"] as? JsonArray)
                    ?: ((rootObj["data"] as? JsonObject)?.get("playList") as? JsonArray)
                    ?: return Result.failure(IllegalArgumentException("不支持的歌单备份格式"))
                rawListObjects = playListArr.mapNotNull { it as? JsonObject }
            }

            "allData" -> {
                isV2 = false
                isSingleList = false
                val containerObj = (rootObj["data"] as? JsonObject)?.takeIf {
                    rootObj["playList"] == null &&
                        rootObj["defaultList"] == null &&
                        rootObj["defautlList"] == null
                } ?: rootObj
                val playListElem = containerObj["playList"]
                when (playListElem) {
                    is JsonArray -> rawListObjects = playListElem.mapNotNull { it as? JsonObject }
                    is JsonObject -> rawListObjects = extractListObjectsFromObject(playListElem, fallbackId = null)
                    else -> {
                        val defaultElem = containerObj["defaultList"] ?: containerObj["defautlList"]
                        val userListArr = containerObj["userList"] as? JsonArray
                        if (defaultElem !is JsonObject && defaultElem !is JsonArray && userListArr == null) {
                            return Result.failure(IllegalArgumentException("不支持的歌单备份格式"))
                        }
                        val collected = ArrayList<JsonObject>()
                        when (defaultElem) {
                            is JsonObject -> collected.addAll(
                                extractListObjectsFromObject(defaultElem, fallbackId = "default")
                            )
                            is JsonArray -> collected.add(buildJsonObject {
                                put("id", "default")
                                put("list", defaultElem)
                            })
                            else -> Unit
                        }
                        userListArr?.forEach { item ->
                            if (item is JsonObject) collected.add(item)
                        }
                        rawListObjects = collected
                    }
                }
            }

            else -> return Result.failure(IllegalArgumentException("不支持的歌单备份格式"))
        }

        val favoritesSeenIds = HashSet<String>()
        val favoritesTracks = ArrayList<Track>()
        val userPlaylists = ArrayList<ImportedUserPlaylist>()

        for (listObj in rawListObjects) {
            val rawId = canonicalizeLegacyListKey(listObj.primitiveStringOrNull("id")?.trim().orEmpty())
            val rawName = listObj.primitiveStringOrNull("name")?.trim().orEmpty()
            val listArray = listObj["list"] as? JsonArray

            if (rawId.isEmpty() && rawName.isEmpty() && listArray == null) {
                continue
            }

            val tracks = parseDeduplicatedTracks(listArray, isV2)

            when (rawId) {
                "love" -> {
                    for (track in tracks) {
                        if (favoritesSeenIds.add(track.id)) {
                            favoritesTracks.add(track)
                        }
                    }
                }

                "default" -> {
                    if (!isSingleList && tracks.isEmpty()) {
                        continue
                    }
                    val displayName = if (
                        rawName.isEmpty() ||
                        rawName.equals("default", ignoreCase = true) ||
                        rawName == "list__name_default"
                    ) {
                        "试听列表"
                    } else {
                        translateLxInternalListName(rawName)
                    }
                    userPlaylists.add(
                        ImportedUserPlaylist(
                            name = LibraryRepository.normalizePlaylistName(displayName),
                            description = recoverPlaylistDescription(listObj),
                            coverUrl = recoverPlaylistCoverUrl(listObj),
                            sourceUrl = recoverPlaylistSourceUrl(listObj),
                            tracks = tracks
                        )
                    )
                }

                "temp" -> {
                    if (tracks.isEmpty()) {
                        continue
                    }
                    val displayName = if (
                        rawName.isEmpty() ||
                        rawName.equals("temp", ignoreCase = true) ||
                        rawName == "list__name_temp"
                    ) {
                        "临时列表"
                    } else {
                        translateLxInternalListName(rawName)
                    }
                    userPlaylists.add(
                        ImportedUserPlaylist(
                            name = LibraryRepository.normalizePlaylistName(displayName),
                            description = recoverPlaylistDescription(listObj),
                            coverUrl = recoverPlaylistCoverUrl(listObj),
                            sourceUrl = recoverPlaylistSourceUrl(listObj),
                            tracks = tracks
                        )
                    )
                }

                else -> {
                    val translatedName = translateLxInternalListName(rawName)
                    userPlaylists.add(
                        ImportedUserPlaylist(
                            name = LibraryRepository.normalizePlaylistName(translatedName),
                            description = recoverPlaylistDescription(listObj),
                            coverUrl = recoverPlaylistCoverUrl(listObj),
                            sourceUrl = recoverPlaylistSourceUrl(listObj),
                            tracks = tracks
                        )
                    )
                }
            }
        }

        return Result.success(
            ParsedPlaylistBackup(
                favoritesTracks = favoritesTracks,
                userPlaylists = userPlaylists,
                isSingleList = isSingleList,
                sourceFormat = envelopeType
            )
        )
    }

    private fun decompressGzipBounded(rawBytes: ByteArray): Result<ByteArray> {
        return try {
            GZIPInputStream(ByteArrayInputStream(rawBytes)).use { gzipIn ->
                val out = ByteArrayOutputStream(minOf(rawBytes.size * 2, 256 * 1024))
                val buffer = ByteArray(16 * 1024)
                var totalRead = 0
                while (true) {
                    val read = gzipIn.read(buffer)
                    if (read == -1) break
                    totalRead += read
                    if (totalRead > MAX_IMPORT_DECOMPRESSED_BYTES) {
                        return Result.failure(
                            IllegalArgumentException("备份文件解压后体积超出安全上限（16 MB）")
                        )
                    }
                    out.write(buffer, 0, read)
                }
                Result.success(out.toByteArray())
            }
        } catch (_: IOException) {
            Result.failure(IllegalArgumentException("无法解压 .lxmc 备份文件，文件可能已损坏"))
        } catch (_: RuntimeException) {
            Result.failure(IllegalArgumentException("无法解压 .lxmc 备份文件，文件可能已损坏"))
        }
    }

    private fun canonicalizeLegacyListKey(rawKey: String): String = when (rawKey) {
        "loveList" -> "love"
        "defaultList", "defautlList" -> "default"
        "tempList" -> "temp"
        else -> rawKey
    }

    private fun extractListObjectsFromObject(obj: JsonObject, fallbackId: String?): List<JsonObject> {
        if ("list" in obj || "id" in obj || "name" in obj) {
            if (fallbackId != null && obj.primitiveStringOrNull("id").isNullOrBlank()) {
                val patched = JsonObject(obj + ("id" to JsonPrimitive(fallbackId)))
                return listOf(patched)
            }
            return listOf(obj)
        }
        val nested = ArrayList<JsonObject>()
        for ((key, value) in obj) {
            if (key == "userList" && value is JsonArray) {
                value.forEach { item ->
                    if (item is JsonObject) nested.add(item)
                }
                continue
            }
            val canonicalId = canonicalizeLegacyListKey(key)
            when (value) {
                is JsonObject -> {
                    if ("list" in value || "id" in value || "name" in value) {
                        val existingId = value.primitiveStringOrNull("id")?.trim().orEmpty()
                        val patched = if (existingId.isEmpty()) {
                            JsonObject(value + ("id" to JsonPrimitive(canonicalId)))
                        } else {
                            val normExisting = canonicalizeLegacyListKey(existingId)
                            if (normExisting != existingId) {
                                JsonObject(value + ("id" to JsonPrimitive(normExisting)))
                            } else {
                                value
                            }
                        }
                        nested.add(patched)
                    }
                }
                is JsonArray -> {
                    nested.add(buildJsonObject {
                        put("id", canonicalId)
                        put("list", value)
                    })
                }
                else -> Unit
            }
        }
        return nested
    }

    private fun translateLxInternalListName(rawName: String): String = when (rawName) {
        "list__name_love" -> "我喜欢的"
        "list__name_default" -> "试听列表"
        "list__name_temp" -> "临时列表"
        else -> rawName
    }

    private fun recoverPlaylistSourceUrl(listObj: JsonObject): String? {
        val directUrl = (
            listObj.stringOrNull("lxPureSourceUrl")?.trim()?.takeIf { it.isNotEmpty() }
                ?: listObj.stringOrNull("sourceUrl")?.trim()?.takeIf { it.isNotEmpty() }
            )?.takeIf { it.length <= MAX_SHAREABLE_URL_LENGTH }
        if (directUrl != null) return directUrl

        val source = listObj.stringOrNull("source")?.trim()?.takeIf { it.isNotEmpty() }
        val sourceListId = listObj.primitiveStringOrNull("sourceListId")?.trim()?.takeIf { it.isNotEmpty() }
        if (source != null && sourceListId != null) {
            val lowerSource = source.lowercase(Locale.ROOT)
            val combined = when {
                sourceListId.startsWith("http://", ignoreCase = true) ||
                    sourceListId.startsWith("https://", ignoreCase = true) -> sourceListId
                sourceListId.startsWith("$lowerSource:", ignoreCase = true) ->
                    "$lowerSource:${sourceListId.substringAfter(':')}"
                else -> "$lowerSource:$sourceListId"
            }
            return combined.takeIf { it.length <= MAX_SHAREABLE_URL_LENGTH }
        }
        return null
    }

    private fun recoverPlaylistDescription(listObj: JsonObject): String {
        val raw = listObj.stringOrNull("lxPureDescription")
            ?: listObj.stringOrNull("desc")
            ?: listObj.stringOrNull("description")
            ?: ""
        return if (raw.length <= MAX_PLAYLIST_DESCRIPTION_LENGTH) {
            raw
        } else {
            raw.take(MAX_PLAYLIST_DESCRIPTION_LENGTH)
        }
    }

    private fun recoverPlaylistCoverUrl(listObj: JsonObject): String? =
        sanitizeHttpCoverUrl(listObj.stringOrNull("lxPureCoverUrl"))
            ?: sanitizeHttpCoverUrl(listObj.stringOrNull("picUrl"))
            ?: sanitizeHttpCoverUrl(listObj.stringOrNull("coverUrl"))
            ?: sanitizeHttpCoverUrl(listObj.stringOrNull("img"))

    private fun parseDeduplicatedTracks(listArray: JsonArray?, isV2: Boolean): List<Track> {
        if (listArray == null || listArray.isEmpty()) return emptyList()
        val seenTrackIds = HashSet<String>(listArray.size)
        val result = ArrayList<Track>(listArray.size)
        for (element in listArray) {
            val track = parseTrackElement(element, isV2) ?: continue
            if (seenTrackIds.add(track.id)) {
                result.add(track)
            }
        }
        return result
    }

    private fun parseTrackElement(element: JsonElement, @Suppress("UNUSED_PARAMETER") isV2: Boolean): Track? {
        val rawObj = element as? JsonObject ?: return null
        val trackObj = if (rawObj["name"] == null && rawObj["musicInfo"] is JsonObject) {
            rawObj["musicInfo"] as JsonObject
        } else {
            rawObj
        }

        val title = trackObj.primitiveStringOrNull("name")?.trim().orEmpty()
        if (title.isEmpty()) return null

        val artist = trackObj.primitiveStringOrNull("singer")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: "未知歌手"

        val rawSource = trackObj.primitiveStringOrNull("source")?.trim()
        val source = parseKnownSource(rawSource) ?: return null
        val meta = trackObj["meta"] as? JsonObject
        val rawId = trackObj.primitiveStringOrNull("id")?.trim().orEmpty()
        val hash = (meta?.primitiveStringOrNull("hash") ?: trackObj.primitiveStringOrNull("hash"))
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

        val idWithoutPrefix = if (rawId.startsWith("${source.code}_", ignoreCase = true)) {
            rawId.substring(source.code.length + 1)
        } else {
            rawId
        }
        val fallbackMidFromId = if (
            source == MusicSource.KG &&
            !hash.isNullOrBlank() &&
            idWithoutPrefix.endsWith("_$hash", ignoreCase = true)
        ) {
            idWithoutPrefix.dropLast(hash.length + 1).trim()
        } else {
            idWithoutPrefix.trim()
        }

        val candidateSongmid = listOfNotNull(
            meta?.primitiveStringOrNull("lxPureSongmid")?.trim(),
            meta?.primitiveStringOrNull("songId")?.trim(),
            trackObj.primitiveStringOrNull("songmid")?.trim(),
            meta?.primitiveStringOrNull("copyrightId")?.trim(),
            trackObj.primitiveStringOrNull("copyrightId")?.trim()
        ).firstOrNull { it.isNotEmpty() }
            ?: fallbackMidFromId

        val id: String
        val songmid: String
        if (source == MusicSource.KG) {
            when {
                rawId.isNotEmpty() -> {
                    id = if (rawId.startsWith("kg_", ignoreCase = true)) {
                        "kg_${rawId.substring(3)}"
                    } else {
                        "kg_$rawId"
                    }
                    songmid = candidateSongmid
                }
                candidateSongmid.isNotEmpty() && !hash.isNullOrBlank() -> {
                    id = "kg_${candidateSongmid}_$hash"
                    songmid = candidateSongmid
                }
                candidateSongmid.isNotEmpty() -> {
                    id = "kg_$candidateSongmid"
                    songmid = candidateSongmid
                }
                !hash.isNullOrBlank() -> {
                    id = "kg_$hash"
                    songmid = hash
                }
                else -> return null
            }
        } else {
            when {
                rawId.isNotEmpty() -> {
                    id = rawId
                    songmid = candidateSongmid
                }
                candidateSongmid.isNotEmpty() -> {
                    id = "${source.code}_$candidateSongmid"
                    songmid = candidateSongmid
                }
                else -> return null
            }
        }

        val album = (meta?.primitiveStringOrNull("albumName") ?: trackObj.primitiveStringOrNull("albumName"))
            ?.trim()
            .orEmpty()

        val coverUrl = sanitizeHttpCoverUrl(meta?.primitiveStringOrNull("picUrl"))
            ?: sanitizeHttpCoverUrl(trackObj.primitiveStringOrNull("img"))
            ?: sanitizeHttpCoverUrl(trackObj.primitiveStringOrNull("picUrl"))
            ?: sanitizeHttpCoverUrl(meta?.primitiveStringOrNull("img"))
            ?: sanitizeHttpCoverUrl(trackObj.primitiveStringOrNull("coverUrl"))

        val explicitDurationMs = meta?.longOrNull("lxPureDurationMs")
            ?.takeIf { it > 0L }
            ?.coerceIn(0L, MAX_TRACK_DURATION_MS)
        val durationMs = explicitDurationMs
            ?: parseIntervalToMs(trackObj.primitiveStringOrNull("interval")).coerceIn(0L, MAX_TRACK_DURATION_MS)

        val qualities = parseTrackQualities(trackObj, meta)

        val albumId = (meta?.primitiveStringOrNull("albumId") ?: trackObj.primitiveStringOrNull("albumId"))
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val albumMid = (meta?.primitiveStringOrNull("albumMid") ?: trackObj.primitiveStringOrNull("albumMid"))
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val strMediaMid = (meta?.primitiveStringOrNull("strMediaMid") ?: trackObj.primitiveStringOrNull("strMediaMid"))
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val extraSongId = (
            meta?.primitiveStringOrNull("lxPureSongId")
                ?: meta?.primitiveStringOrNull("id")
                ?: trackObj.primitiveStringOrNull("songId")
            )?.trim()?.takeIf { it.isNotEmpty() }

        val artistNames = (meta?.get("lxPureArtistNames") as? JsonArray)
            ?.mapNotNull { elem ->
                val prim = elem as? JsonPrimitive ?: return@mapNotNull null
                if (prim is JsonNull || !prim.isString) return@mapNotNull null
                prim.content.trim().takeIf { it.isNotEmpty() }
            }
            ?: emptyList()

        val sanitizedLocalUri = if (source == MusicSource.LOCAL) {
            val rawLocalPath = (
                meta?.primitiveStringOrNull("filePath")
                    ?: trackObj.primitiveStringOrNull("filePath")
                    ?: trackObj.primitiveStringOrNull("localUri")
                    ?: meta?.primitiveStringOrNull("songId")
                )?.trim()
            rawLocalPath?.takeIf { candidate ->
                candidate.length <= MAX_LOCAL_URI_LENGTH &&
                    !candidate.contains("..") &&
                    strictMediaStoreUriRegex.matches(candidate)
            }
        } else {
            null
        }

        return Track(
            id = id,
            title = title,
            artist = artist,
            album = album,
            source = source,
            songmid = songmid,
            durationMs = durationMs,
            coverUrl = coverUrl,
            albumId = albumId,
            albumMid = albumMid,
            hash = hash,
            strMediaMid = strMediaMid,
            songId = extraSongId,
            qualities = qualities,
            localUri = sanitizedLocalUri,
            cachedFilePath = null,
            artistNames = artistNames
        )
    }

    private fun parseKnownSource(rawCode: String?): MusicSource? {
        if (rawCode.isNullOrBlank()) return null
        return MusicSource.entries.firstOrNull { it.code.equals(rawCode, ignoreCase = true) }
    }

    private fun normalizeQualityType(rawType: String): String {
        val lower = rawType.trim().lowercase(Locale.ROOT)
        return if (lower == "flac32bit") "flac24bit" else lower
    }

    private fun parseTrackQualities(trackObj: JsonObject, meta: JsonObject?): List<QualityInfo> {
        val seenTypes = HashSet<String>()
        val fromArray = ArrayList<QualityInfo>()
        val rawQualitiesArray = (meta?.get("qualitys") as? JsonArray)?.takeIf { it.isNotEmpty() }
            ?: (trackObj["types"] as? JsonArray)?.takeIf { it.isNotEmpty() }
        rawQualitiesArray?.forEach { qElement ->
            val qObj = qElement as? JsonObject ?: return@forEach
            val normalizedType = normalizeQualityType(qObj.primitiveStringOrNull("type").orEmpty())
            if (normalizedType.isEmpty()) return@forEach
            if (seenTypes.add(normalizedType)) {
                val size = qObj.primitiveStringOrNull("size")?.trim().orEmpty()
                val qHash = qObj.primitiveStringOrNull("hash")?.trim()?.takeIf { it.isNotEmpty() }
                fromArray.add(QualityInfo(type = normalizedType, size = size, hash = qHash))
            }
        }
        if (fromArray.isNotEmpty()) return fromArray

        val fallbackMap = (meta?.get("_qualitys") as? JsonObject)?.takeIf { it.isNotEmpty() }
            ?: (trackObj["_types"] as? JsonObject)?.takeIf { it.isNotEmpty() }
            ?: return emptyList()
        val fromMap = ArrayList<QualityInfo>(fallbackMap.size)
        for ((key, valElem) in fallbackMap) {
            val normalizedType = normalizeQualityType(key)
            if (normalizedType.isEmpty()) continue
            if (valElem is JsonNull) continue
            if (valElem is JsonPrimitive && valElem.content.equals("false", ignoreCase = true)) continue
            if (seenTypes.add(normalizedType)) {
                val valObj = valElem as? JsonObject
                val size = valObj?.primitiveStringOrNull("size")?.trim().orEmpty()
                val qHash = valObj?.primitiveStringOrNull("hash")?.trim()?.takeIf { it.isNotEmpty() }
                fromMap.add(QualityInfo(type = normalizedType, size = size, hash = qHash))
            }
        }
        return fromMap
    }

    internal fun parseIntervalToMs(rawInterval: String?): Long {
        if (rawInterval.isNullOrBlank()) return 0L
        val parts = rawInterval.trim().split(':')
        return when (parts.size) {
            2 -> {
                val minutes = parts[0].trim().toLongOrNull() ?: return 0L
                val seconds = parts[1].trim().toLongOrNull() ?: return 0L
                if (minutes < 0L || seconds < 0L) return 0L
                val totalSeconds = (minutes.coerceAtMost(100_000L) * 60L) + seconds.coerceAtMost(59_999L)
                (totalSeconds * 1000L).coerceAtLeast(0L)
            }
            3 -> {
                val hours = parts[0].trim().toLongOrNull() ?: return 0L
                val minutes = parts[1].trim().toLongOrNull() ?: return 0L
                val seconds = parts[2].trim().toLongOrNull() ?: return 0L
                if (hours < 0L || minutes < 0L || seconds < 0L) return 0L
                val totalSeconds = (hours.coerceAtMost(10_000L) * 3600L) +
                    (minutes.coerceAtMost(100_000L) * 60L) +
                    seconds.coerceAtMost(59_999L)
                (totalSeconds * 1000L).coerceAtLeast(0L)
            }
            else -> 0L
        }
    }

    private fun JsonObject.stringOrNull(key: String): String? {
        val prim = this[key] as? JsonPrimitive ?: return null
        if (prim is JsonNull || !prim.isString) return null
        return prim.content
    }

    private fun JsonObject.primitiveStringOrNull(key: String): String? {
        val prim = this[key] as? JsonPrimitive ?: return null
        if (prim is JsonNull) return null
        if (!prim.isString) {
            val raw = prim.content
            if (raw.equals("true", ignoreCase = true) || raw.equals("false", ignoreCase = true)) {
                return null
            }
            return raw
        }
        return prim.content
    }

    private fun JsonObject.longOrNull(key: String): Long? {
        val prim = this[key] as? JsonPrimitive ?: return null
        if (prim is JsonNull) return null
        return prim.content.toLongOrNull()
    }
}
