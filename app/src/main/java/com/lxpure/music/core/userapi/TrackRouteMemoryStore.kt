package com.lxpure.music.core.userapi

import android.util.Log
import com.lxpure.music.domain.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

@Serializable
data class TrackRouteHint(
    val trackId: String,
    val sourceId: String,
    val resolvedTrack: Track,
    val savedAtMs: Long
)

@Serializable
private data class TrackRouteMemorySnapshot(
    val version: Int = 1,
    val entries: List<TrackRouteHint> = emptyList()
)

class TrackRouteMemoryStore(
    private val baseDir: File?,
    private val maxEntries: Int = MAX_ENTRIES,
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val nowMs: () -> Long = System::currentTimeMillis
) {
    companion object {
        private const val TAG = "TrackRouteMemoryStore"
        const val FILE_NAME = "track_route_memory_v1.json"
        const val MAX_ENTRIES = 300
        const val DEFAULT_TTL_MS = 30L * 24 * 60 * 60 * 1000L
        private const val FUTURE_SKEW_TOLERANCE_MS = 86_400_000L
        private const val PERSIST_DEBOUNCE_MS = 250L
    }

    private val effectiveMaxEntries = maxEntries.coerceAtLeast(1)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val lock = ReentrantLock()
    private val diskWriteLock = ReentrantLock()

    // accessOrder = true keeps least-recently-used entries at the head for O(1) LRU eviction.
    private val entries = LinkedHashMap<String, TrackRouteHint>(16, 0.75f, true)
    private var loaded = false

    private val dirtyGeneration = AtomicLong(0L)
    private val persistedGeneration = AtomicLong(0L)
    private var pendingPersistJob: Job? = null

    private val persistScope: CoroutineScope? by lazy {
        if (baseDir == null) {
            null
        } else {
            CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
        }
    }

    fun get(trackId: String): TrackRouteHint? {
        if (trackId.isBlank()) return null
        return lock.withLock {
            ensureLoadedLocked()
            val hint = entries[trackId] ?: return@withLock null
            if (isExpired(hint, nowMs())) {
                entries.remove(trackId)
                schedulePersistLocked()
                return@withLock null
            }
            hint
        }
    }

    fun record(trackId: String, sourceId: String, resolvedTrack: Track) {
        if (trackId.isBlank() || sourceId.isBlank()) return
        lock.withLock {
            ensureLoadedLocked()
            val now = nowMs()
            pruneExpiredLocked(now)
            val sanitizedTrack = resolvedTrack.copy(alternates = emptyList())
            entries[trackId] = TrackRouteHint(
                trackId = trackId,
                sourceId = sourceId,
                resolvedTrack = sanitizedTrack,
                savedAtMs = now
            )
            trimToMaxEntriesLocked()
            schedulePersistLocked()
        }
    }

    fun remove(trackId: String) {
        if (trackId.isBlank()) return
        lock.withLock {
            ensureLoadedLocked()
            if (entries.remove(trackId) != null) {
                schedulePersistLocked()
            }
        }
    }

    fun removeBySourceId(sourceId: String) {
        if (sourceId.isBlank()) return
        lock.withLock {
            ensureLoadedLocked()
            var changed = false
            val it = entries.entries.iterator()
            while (it.hasNext()) {
                if (it.next().value.sourceId == sourceId) {
                    it.remove()
                    changed = true
                }
            }
            if (changed) {
                schedulePersistLocked()
            }
        }
    }

    fun clear() {
        lock.withLock {
            loaded = true
            val hadEntries = entries.isNotEmpty()
            entries.clear()
            if (hadEntries || (baseDir != null && File(baseDir, FILE_NAME).exists())) {
                schedulePersistLocked()
            }
        }
    }

    internal fun persistNow() {
        val dir = baseDir ?: return
        val targetGen: Long
        val snapshot: TrackRouteMemorySnapshot
        lock.withLock {
            ensureLoadedLocked()
            pendingPersistJob?.cancel()
            pendingPersistJob = null
            targetGen = dirtyGeneration.get()
            snapshot = TrackRouteMemorySnapshot(version = 1, entries = entries.values.toList())
        }
        writeSnapshotAtomic(dir, snapshot, targetGen, skipIfAlreadyPersisted = false)
    }

    internal fun flushForTesting() = persistNow()

    private fun isExpired(hint: TrackRouteHint, now: Long): Boolean {
        if (hint.savedAtMs > now + FUTURE_SKEW_TOLERANCE_MS) return true
        return (now - hint.savedAtMs) > ttlMs
    }

    private fun pruneExpiredLocked(now: Long) {
        val it = entries.entries.iterator()
        while (it.hasNext()) {
            if (isExpired(it.next().value, now)) {
                it.remove()
            }
        }
    }

    private fun trimToMaxEntriesLocked() {
        while (entries.size > effectiveMaxEntries) {
            val it = entries.entries.iterator()
            if (!it.hasNext()) break
            it.next()
            it.remove()
        }
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        val dir = baseDir ?: return
        val file = File(dir, FILE_NAME)
        if (!file.exists() || !file.isFile) return
        val now = nowMs()
        val parsed = try {
            val raw = file.readText(StandardCharsets.UTF_8)
            if (raw.isBlank()) null else json.decodeFromString<TrackRouteMemorySnapshot>(raw)
        } catch (t: Throwable) {
            runCatching { Log.w(TAG, "Ignoring corrupt route memory file: ${t.message}") }
            null
        } ?: return

        val deduped = LinkedHashMap<String, TrackRouteHint>()
        parsed.entries
            .asSequence()
            .filter { it.trackId.isNotBlank() && it.sourceId.isNotBlank() && !isExpired(it, now) }
            .sortedBy { it.savedAtMs }
            .forEach { hint ->
                deduped.remove(hint.trackId)
                deduped[hint.trackId] = hint.copy(
                    resolvedTrack = hint.resolvedTrack.copy(alternates = emptyList())
                )
            }

        entries.clear()
        for (hint in deduped.values.toList().takeLast(effectiveMaxEntries)) {
            entries[hint.trackId] = hint
        }
    }

    private fun schedulePersistLocked() {
        if (baseDir == null) return
        dirtyGeneration.incrementAndGet()
        if (pendingPersistJob?.isActive == true) return
        val scope = persistScope ?: return
        pendingPersistJob = scope.launch {
            delay(PERSIST_DEBOUNCE_MS)
            flushPendingWrites()
        }
    }

    private fun flushPendingWrites() {
        val dir = baseDir ?: return
        while (true) {
            val targetGen: Long
            val snapshot: TrackRouteMemorySnapshot
            lock.withLock {
                targetGen = dirtyGeneration.get()
                if (targetGen <= persistedGeneration.get()) {
                    pendingPersistJob = null
                    return
                }
                snapshot = TrackRouteMemorySnapshot(version = 1, entries = entries.values.toList())
            }
            val written = writeSnapshotAtomic(dir, snapshot, targetGen, skipIfAlreadyPersisted = true)
            lock.withLock {
                if (!written || dirtyGeneration.get() <= persistedGeneration.get()) {
                    pendingPersistJob = null
                    return
                }
            }
        }
    }

    private fun writeSnapshotAtomic(
        dir: File,
        snapshot: TrackRouteMemorySnapshot,
        targetGen: Long,
        skipIfAlreadyPersisted: Boolean
    ): Boolean =
        diskWriteLock.withLock {
            val currentPersisted = persistedGeneration.get()
            if (targetGen < currentPersisted || (skipIfAlreadyPersisted && targetGen <= currentPersisted)) {
                return@withLock false
            }
            val tmpFile = File(dir, "$FILE_NAME.tmp")
            val targetFile = File(dir, FILE_NAME)
            try {
                if (!dir.exists() && !dir.mkdirs() && !dir.exists()) {
                    return@withLock false
                }
                val payload = json.encodeToString(snapshot)
                tmpFile.writeText(payload, StandardCharsets.UTF_8)
                try {
                    Files.move(
                        tmpFile.toPath(),
                        targetFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE
                    )
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(
                        tmpFile.toPath(),
                        targetFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING
                    )
                }
                persistedGeneration.accumulateAndGet(targetGen, ::maxOf)
                true
            } catch (t: Throwable) {
                runCatching { Log.w(TAG, "Failed to persist route memory: ${t.message}") }
                runCatching { if (tmpFile.exists()) tmpFile.delete() }
                false
            }
        }
}
