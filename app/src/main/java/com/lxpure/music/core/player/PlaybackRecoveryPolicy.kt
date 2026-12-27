package com.lxpure.music.core.player

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.HttpDataSource
import com.lxpure.music.core.musicsdk.MusicAggregator
import com.lxpure.music.domain.model.RepeatMode
import java.io.File
import java.nio.charset.StandardCharsets
import kotlin.math.abs

enum class PlaybackErrorKind {
    TRANSIENT_NETWORK,
    EXPIRED_OR_DENIED_URL,
    STREAM_OR_SOURCE_BROKEN
}

data class PlaybackRecoveryPlan(
    val kind: PlaybackErrorKind,
    val excludeCurrentSource: Boolean,
    val excludeResolvedTrack: Boolean,
    val evictStreamCache: Boolean,
    val preferSameSourceFirst: Boolean,
    val preservePosition: Boolean,
    val backoffMs: Long
)

sealed class AutoSkipDecision {
    data class SkipTo(
        val targetIndex: Int,
        val noticeMessage: String
    ) : AutoSkipDecision()

    data class Stop(
        val noticeMessage: String,
        val promptImportSource: Boolean = false
    ) : AutoSkipDecision()
}

data class PendingNetworkRecovery(
    val trackId: String,
    val queueIndex: Int,
    val resumePositionMs: Long,
    val armedAtMs: Long
)

/**
 * Outcome of an external Play request (notification / lock screen / Bluetooth / SystemUI) that
 * arrives while the current track needs a fresh reload.
 */
enum class ExternalPlayResolution {
    /** Media3's own fallback play right after a failed playback resumption; intentionally ignored. */
    SUPPRESSED_AFTER_RESUMPTION_FAILURE,

    /** A load is already in flight: re-assert its BUFFERING projection instead of silently returning. */
    REASSERT_IN_FLIGHT_LOAD,

    /** The controller already plays the expected item; nothing to do. */
    ALREADY_PLAYING_EXPECTED,

    /** Reload and play the current queue item. */
    RELOAD_CURRENT,

    /** Empty queue / no current index. */
    NOTHING_TO_PLAY
}

/** Who initiated a foreground notification update in PlaybackService. */
enum class NotificationUpdateOrigin {
    /** Media3 itself asked for foreground (startInForegroundRequired = true). */
    MEDIA3_REQUESTED_FOREGROUND,

    /** Media3 asked for no foreground but the service escalates to hold FGS during a transition. */
    SERVICE_ESCALATION,

    /** The service's own forced refresh (post-Play recheck, projection start). */
    SERVICE_DIRECT
}

enum class ProbeAudioContainer {
    FLAC,
    MP3,
    MP4,
    UNKNOWN
}

enum class StreamTrackMatchVerdict {
    MATCH_OR_UNKNOWN,
    WRONG_ARTIST_OR_VARIANT,
    SEVERE_DURATION_MISMATCH
}

data class AudioHeaderInspection(
    val container: ProbeAudioContainer = ProbeAudioContainer.UNKNOWN,
    val durationMs: Long? = null,
    val bitrateKbps: Int? = null,
    val sampleRateHz: Int? = null,
    val audioDataOffsetBytes: Long = 0L,
    val embeddedTitle: String? = null,
    val embeddedArtist: String? = null
)

object PlaybackRecoveryPolicy {
    const val MAX_RUNTIME_RETRIES = 4
    const val MAX_AUTO_SKIP_CHAIN = 10
    const val BUFFERING_STALL_WATCHDOG_MS = 15_000L
    const val NETWORK_AUTO_RESUME_WINDOW_MS = 120_000L
    const val FGS_HANDOFF_TIMEOUT_MS = 6_000L
    const val MIN_EXPECTED_DURATION_FOR_PREVIEW_CHECK_MS = 90_000L
    const val MAX_PREVIEW_ACTUAL_DURATION_MS = 75_000L
    const val PREVIEW_DURATION_RATIO_THRESHOLD = 0.55
    const val MIN_STREAM_BYTES_PER_SECOND_FLOOR = 5_500L
    const val MIN_EXPECTED_DURATION_FOR_NOTICE_STUB_CHECK_MS = 15_000L
    const val MAX_NOTICE_STUB_ACTUAL_DURATION_MS = 15_000L
    const val NOTICE_STUB_DURATION_RATIO_THRESHOLD = 0.40
    const val MIN_NOTICE_STUB_DURATION_GAP_MS = 12_000L
    const val MAX_NOTICE_STUB_AUDIO_BYTES = 192_000L
    const val MIN_NOTICE_STUB_BYTES_PER_SECOND_FLOOR = 3_500L
    const val STREAM_PROBE_RANGE_BYTES = 16_384
    const val MIN_DURATION_FOR_TRUNCATED_EOF_CHECK_MS = 60_000L
    const val MIN_REMAINING_FOR_TRUNCATED_EOF_MS = 20_000L
    const val TRUNCATED_EOF_COMPLETION_RATIO_THRESHOLD = 0.85

    private const val AUDIO_DEVICE_TYPE_WIRED_HEADSET = 3
    private const val AUDIO_DEVICE_TYPE_WIRED_HEADPHONES = 4
    private const val AUDIO_DEVICE_TYPE_BLUETOOTH_A2DP = 8
    private const val AUDIO_DEVICE_TYPE_USB_DEVICE = 11
    private const val AUDIO_DEVICE_TYPE_USB_HEADSET = 22
    private const val AUDIO_DEVICE_TYPE_HEARING_AID = 23
    private const val AUDIO_DEVICE_TYPE_BLE_HEADSET = 26
    private const val AUDIO_DEVICE_TYPE_BLE_SPEAKER = 27

    private val transientNetworkCauseNames = setOf(
        "UnknownHostException",
        "SocketTimeoutException",
        "ConnectException",
        "SocketException",
        "EOFException",
        "InterruptedIOException",
        "NoRouteToHostException",
        "StreamResetException",
        "ConnectionShutdownException",
        "ProtocolException"
    )

    fun classifyPlaybackException(error: PlaybackException): PlaybackErrorKind {
        var cause: Throwable? = error.cause
        var httpStatusCode: Int? = null
        var matchedClassName: String? = null
        var matchedMessage: String? = error.message
        var depth = 0
        while (cause != null && depth < 6) {
            if (cause is HttpDataSource.InvalidResponseCodeException) {
                httpStatusCode = cause.responseCode
            }
            val simpleName = cause.javaClass.simpleName
            if (simpleName in transientNetworkCauseNames) {
                matchedClassName = simpleName
                matchedMessage = cause.message
                break
            }
            if (matchedClassName == null) {
                matchedClassName = simpleName
                matchedMessage = cause.message
            }
            cause = cause.cause
            depth++
        }
        return classifyError(
            errorCode = error.errorCode,
            httpStatusCode = httpStatusCode,
            rootCauseClassName = matchedClassName,
            rootCauseMessage = matchedMessage
        )
    }

    fun classifyError(
        errorCode: Int,
        httpStatusCode: Int? = null,
        rootCauseClassName: String? = null,
        rootCauseMessage: String? = null
    ): PlaybackErrorKind {
        if (httpStatusCode != null) {
            return when (httpStatusCode) {
                401, 403, 410 -> PlaybackErrorKind.EXPIRED_OR_DENIED_URL
                408, 429 -> PlaybackErrorKind.TRANSIENT_NETWORK
                else -> PlaybackErrorKind.STREAM_OR_SOURCE_BROKEN
            }
        }
        if (errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) {
            return PlaybackErrorKind.EXPIRED_OR_DENIED_URL
        }
        if (errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
            errorCode == PlaybackException.ERROR_CODE_TIMEOUT
        ) {
            return PlaybackErrorKind.TRANSIENT_NETWORK
        }
        if (!rootCauseClassName.isNullOrBlank() && rootCauseClassName in transientNetworkCauseNames) {
            return PlaybackErrorKind.TRANSIENT_NETWORK
        }
        val msg = rootCauseMessage.orEmpty()
        if (msg.contains("UnknownHostException", ignoreCase = true) ||
            msg.contains("no network", ignoreCase = true) ||
            msg.contains("timed out", ignoreCase = true) ||
            msg.contains("connection reset", ignoreCase = true) ||
            msg.contains("connection abort", ignoreCase = true)
        ) {
            return PlaybackErrorKind.TRANSIENT_NETWORK
        }
        return PlaybackErrorKind.STREAM_OR_SOURCE_BROKEN
    }

    /**
     * Computes a deterministic recovery plan that:
     * - Preserves playback position across mid-song recoveries.
     * - Never bans a healthy source on transient network loss.
     * - Never bans the primary track ID (so backup sources can rescue the same song).
     * - Evicts potentially truncated/corrupted disk cache entries when a stream or codec breaks.
     */
    fun decideRecovery(
        kind: PlaybackErrorKind,
        retryAttemptIndex: Int,
        primaryTrackId: String,
        resolvedTrackId: String?,
        wasReady: Boolean = true
    ): PlaybackRecoveryPlan {
        val isCrossPlatformAlternate = !resolvedTrackId.isNullOrBlank() && resolvedTrackId != primaryTrackId
        return when (kind) {
            PlaybackErrorKind.TRANSIENT_NETWORK -> {
                val keepSameSource = if (wasReady) retryAttemptIndex <= 1 else retryAttemptIndex == 0
                if (keepSameSource) {
                    PlaybackRecoveryPlan(
                        kind = kind,
                        excludeCurrentSource = false,
                        excludeResolvedTrack = false,
                        evictStreamCache = false,
                        preferSameSourceFirst = true,
                        preservePosition = true,
                        backoffMs = if (retryAttemptIndex == 0) (if (wasReady) 1_200L else 800L) else 2_500L
                    )
                } else {
                    PlaybackRecoveryPlan(
                        kind = kind,
                        excludeCurrentSource = true,
                        excludeResolvedTrack = isCrossPlatformAlternate,
                        evictStreamCache = false,
                        preferSameSourceFirst = false,
                        preservePosition = true,
                        backoffMs = if (wasReady) 1_500L else 1_000L
                    )
                }
            }
            PlaybackErrorKind.EXPIRED_OR_DENIED_URL -> {
                // Only refresh the exact same source first when a URL expired mid-song (wasReady == true).
                // If a freshly resolved URL immediately returned 401/403/410 at startup, switch source right away.
                if (retryAttemptIndex == 0 && wasReady) {
                    PlaybackRecoveryPlan(
                        kind = kind,
                        excludeCurrentSource = false,
                        excludeResolvedTrack = false,
                        evictStreamCache = false,
                        preferSameSourceFirst = true,
                        preservePosition = true,
                        backoffMs = 300L
                    )
                } else {
                    PlaybackRecoveryPlan(
                        kind = kind,
                        excludeCurrentSource = true,
                        excludeResolvedTrack = isCrossPlatformAlternate,
                        evictStreamCache = true,
                        preferSameSourceFirst = false,
                        preservePosition = true,
                        backoffMs = 200L
                    )
                }
            }
            PlaybackErrorKind.STREAM_OR_SOURCE_BROKEN -> {
                PlaybackRecoveryPlan(
                    kind = kind,
                    excludeCurrentSource = true,
                    excludeResolvedTrack = isCrossPlatformAlternate,
                    evictStreamCache = true,
                    preferSameSourceFirst = false,
                    preservePosition = true,
                    backoffMs = 250L
                )
            }
        }
    }

    fun isFgsHandoffActive(handoffUntilMs: Long, nowMs: Long): Boolean =
        handoffUntilMs > 0L && nowMs < handoffUntilMs

    /**
     * Returns true when a `playWhenReady = false` transition should immediately release the
     * FGS handoff guard. Intentionally excludes [Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST]
     * because `PlaybackService.silenceForTransition()` pauses via `USER_REQUEST` while keeping FGS
     * alive; explicit user pauses clear the guard directly in their action handlers.
     */
    fun shouldClearFgsHandoffOnPlayWhenReadyFalse(reason: Int): Boolean =
        reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY ||
            reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS ||
            reason == Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE

    /**
     * Returns true for external headphone, Bluetooth, USB, or hearing-aid audio output devices
     * whose removal while stopped offline must disarm pending weak-network auto-resume so audio
     * never blasts from the built-in speaker when network returns.
     */
    fun isExternalAudioOutputDeviceType(deviceType: Int): Boolean = when (deviceType) {
        AUDIO_DEVICE_TYPE_WIRED_HEADSET,
        AUDIO_DEVICE_TYPE_WIRED_HEADPHONES,
        AUDIO_DEVICE_TYPE_BLUETOOTH_A2DP,
        AUDIO_DEVICE_TYPE_USB_DEVICE,
        AUDIO_DEVICE_TYPE_USB_HEADSET,
        AUDIO_DEVICE_TYPE_HEARING_AID,
        AUDIO_DEVICE_TYPE_BLE_HEADSET,
        AUDIO_DEVICE_TYPE_BLE_SPEAKER -> true
        else -> false
    }

    /** Delays after an external Play request at which PlaybackService re-checks foreground state. */
    val FOREGROUND_RECHECK_DELAYS_AFTER_PLAY_MS: List<Long> = listOf(250L, 1_500L)

    private const val FGS_START_NOT_ALLOWED_CLASS = "android.app.ForegroundServiceStartNotAllowedException"

    /**
     * Same branch order as the original `resumeOrReloadCurrent`, except an in-flight load is no
     * longer a silent no-op: an identical re-broadcast produces no Media3 state diff, so the
     * notification is never refreshed and a pending `startForegroundService()` ends in a
     * background ANR ("did not then call Service.startForeground()").
     */
    fun resolveExternalPlayWhenReloadNeeded(
        suppressResumptionFailureFallbackPlay: Boolean,
        isAwaitingMediaLoad: Boolean,
        controllerAlreadyPlayingExpectedMedia: Boolean,
        currentIndex: Int
    ): ExternalPlayResolution = when {
        suppressResumptionFailureFallbackPlay -> ExternalPlayResolution.SUPPRESSED_AFTER_RESUMPTION_FAILURE
        isAwaitingMediaLoad -> ExternalPlayResolution.REASSERT_IN_FLIGHT_LOAD
        controllerAlreadyPlayingExpectedMedia -> ExternalPlayResolution.ALREADY_PLAYING_EXPECTED
        currentIndex >= 0 -> ExternalPlayResolution.RELOAD_CURRENT
        else -> ExternalPlayResolution.NOTHING_TO_PLAY
    }

    /**
     * After an external Play request, force Media3 to post its own notification in foreground
     * only when the service is not yet foreground but the session presents media that wants to
     * play (BUFFERING/READY). Never forces foreground for paused, idle, or ended states.
     */
    fun shouldForceForegroundAfterPlayRequest(
        isPlaybackOngoing: Boolean,
        playWhenReady: Boolean,
        playbackState: Int,
        hasPresentableMedia: Boolean
    ): Boolean {
        if (isPlaybackOngoing || !playWhenReady || !hasPresentableMedia) return false
        return playbackState == Player.STATE_BUFFERING || playbackState == Player.STATE_READY
    }

    /**
     * Matches `ForegroundServiceStartNotAllowedException` (API 31+) by class name so the check
     * never references a class missing on older devices.
     */
    fun isForegroundServiceStartNotAllowedClass(className: String, sdkInt: Int): Boolean =
        sdkInt >= 31 && className == FGS_START_NOT_ALLOWED_CLASS

    /**
     * A foreground denial may only be swallowed (degrading to a plain notification) for updates
     * this app started itself. Media3-requested foreground must propagate so Media3 can report it
     * and, on Android 12/12L, drop the play instead of playing in background without FGS.
     */
    fun shouldSwallowForegroundDenial(origin: NotificationUpdateOrigin): Boolean =
        origin != NotificationUpdateOrigin.MEDIA3_REQUESTED_FOREGROUND

    /**
     * Prevents Media3 MediaSessionService from calling stopForeground() during brief async
     * track transitions, FGS handoff windows, or mid-stream error recovery while playback is
     * active in background. Dropping foreground status in background causes Android 12-16 to
     * reject re-promotion with ForegroundServiceStartNotAllowedException and revoke background
     * network access.
     */
    fun shouldHoldForegroundDuringTransition(
        isPlaybackOngoing: Boolean,
        isTransitioningOrRecovering: Boolean,
        playbackState: Int,
        playWhenReady: Boolean,
        willAutoAdvanceOnEnd: Boolean,
        hasPlayerError: Boolean,
        canAutoRecoverFromError: Boolean,
        isAwaitingPlaybackStart: Boolean = false
    ): Boolean {
        if (!isPlaybackOngoing) return false
        if (isTransitioningOrRecovering || isAwaitingPlaybackStart) return true
        if (playbackState == Player.STATE_ENDED && playWhenReady && willAutoAdvanceOnEnd) return true
        if (hasPlayerError && canAutoRecoverFromError) return true
        return false
    }

    /**
     * Determines whether a 15s buffering stall watchdog should be armed for the active remote
     * stream so indefinite silent socket/CDN stalls trigger runtime recovery automatically.
     */
    fun shouldArmBufferingWatchdog(
        isRemoteTrack: Boolean,
        isOfflineCached: Boolean,
        isAwaitingMediaLoad: Boolean,
        isRecoveringError: Boolean,
        isErrorRecoverySuppressed: Boolean,
        playWhenReady: Boolean,
        playbackState: Int,
        isPlaying: Boolean,
        playbackSuppressionReason: Int
    ): Boolean {
        if (!isRemoteTrack || isOfflineCached) return false
        if (isAwaitingMediaLoad || isRecoveringError || isErrorRecoverySuppressed) return false
        if (!playWhenReady || isPlaying) return false
        if (playbackState != Player.STATE_BUFFERING) return false
        if (playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) return false
        return true
    }

    /**
     * Arms weak-network pending auto-resume only when a remote track with at least one ready
     * custom source stopped due to network loss without explicit user pause or manual switch.
     */
    fun shouldArmNetworkAutoResume(
        isLocalTrack: Boolean,
        hasReadySource: Boolean,
        isNetworkConnected: Boolean,
        isUserPausedOrSuppressed: Boolean,
        preserveExclusions: Boolean
    ): Boolean {
        if (isLocalTrack) return false
        if (!hasReadySource) return false
        if (isNetworkConnected) return false
        if (isUserPausedOrSuppressed) return false
        if (preserveExclusions) return false
        return true
    }

    /**
     * Evaluates whether a previously armed [PendingNetworkRecovery] should trigger auto-resume
     * when network connectivity returns within [windowMs].
     */
    fun shouldTriggerNetworkAutoResume(
        pending: PendingNetworkRecovery?,
        isNetworkConnected: Boolean,
        currentTrackId: String?,
        isPlaying: Boolean,
        isBuffering: Boolean,
        isTransitioningOrRecovering: Boolean,
        nowMs: Long,
        windowMs: Long = NETWORK_AUTO_RESUME_WINDOW_MS,
        hasReadySource: Boolean = true
    ): Boolean {
        if (pending == null) return false
        if (!hasReadySource) return false
        if (!isNetworkConnected) return false
        if (currentTrackId == null || currentTrackId != pending.trackId) return false
        if (isPlaying || isBuffering || isTransitioningOrRecovering) return false
        val elapsedMs = nowMs - pending.armedAtMs
        if (elapsedMs < 0L || elapsedMs > windowMs) return false
        return true
    }

    /**
     * Computes the next candidate queue index when auto-skipping after all sources fail.
     * Critically, for [RepeatMode.SINGLE_LOOP] with `queueSize > 1`, advances to `(currentIndex + 1) % queueSize`
     * instead of restarting the unplayable track.
     */
    fun computeAutoSkipNextIndex(
        queueSize: Int,
        currentIndex: Int,
        mode: RepeatMode,
        queueNavigator: QueueNavigator
    ): Int? {
        if (queueSize <= 1 || currentIndex !in 0 until queueSize) return null
        return when (mode) {
            RepeatMode.SEQUENTIAL -> if (currentIndex + 1 < queueSize) currentIndex + 1 else null
            RepeatMode.LIST_LOOP, RepeatMode.SINGLE_LOOP -> (currentIndex + 1) % queueSize
            RepeatMode.SHUFFLE -> queueNavigator.peekNextIndexForAutoAdvance(queueSize, currentIndex, mode)
        }
    }

    /**
     * Resolves whether auto-skip on failure is permitted for the current playback load.
     * Explicit manual source switches (`preserveExclusions = true` or `allowAutoSkipOnFailure = false`)
     * disable auto-skip for the entire load, including across subsequent runtime fallback retries.
     */
    fun resolveAllowAutoSkipForLoad(
        currentAllowAutoSkip: Boolean,
        isRuntimeFallbackRetry: Boolean,
        preserveExclusions: Boolean,
        allowAutoSkipOnFailure: Boolean
    ): Boolean = if (isRuntimeFallbackRetry) {
        currentAllowAutoSkip
    } else {
        !preserveExclusions && allowAutoSkipOnFailure
    }

    /**
     * Unified R3 decision for both stream-resolution failure and exhausted runtime playback retries.
     */
    fun decideAutoSkipOnFailure(
        trackTitle: String,
        isLocalTrack: Boolean,
        hasReadySource: Boolean,
        isNetworkConnected: Boolean,
        preserveExclusions: Boolean,
        allowAutoSkip: Boolean = !preserveExclusions,
        queueSize: Int,
        currentIndex: Int,
        mode: RepeatMode,
        autoSkippedIndices: Set<Int>,
        queueNavigator: QueueNavigator,
        fallbackErrorMessage: String? = null,
        preferFallbackErrorOnStop: Boolean = false,
        isTransientNetworkFailure: Boolean = false
    ): AutoSkipDecision {
        if (!hasReadySource && !isLocalTrack) {
            return AutoSkipDecision.Stop(
                noticeMessage = fallbackErrorMessage ?: "当前无可用自定义音源，请检查音源状态或导入音源",
                promptImportSource = true
            )
        }
        if (preserveExclusions) {
            return AutoSkipDecision.Stop(
                noticeMessage = "暂无其他可用音源或平台，点击播放可重新尝试默认音源",
                promptImportSource = false
            )
        }
        if (!allowAutoSkip) {
            return AutoSkipDecision.Stop(
                noticeMessage = fallbackErrorMessage ?: "《$trackTitle》暂无可用音源，已停止播放",
                promptImportSource = false
            )
        }
        if (isLocalTrack) {
            return AutoSkipDecision.Stop(
                noticeMessage = fallbackErrorMessage ?: "无法播放本地音频《$trackTitle》",
                promptImportSource = false
            )
        }
        if (!isNetworkConnected) {
            return AutoSkipDecision.Stop(
                noticeMessage = fallbackErrorMessage ?: "网络连接不可用，请恢复网络后重试",
                promptImportSource = false
            )
        }
        if (isTransientNetworkFailure) {
            return AutoSkipDecision.Stop(
                noticeMessage = fallbackErrorMessage ?: "网络信号较弱，解析超时，点击播放重试",
                promptImportSource = false
            )
        }

        val stopNotice = if (preferFallbackErrorOnStop && !fallbackErrorMessage.isNullOrBlank()) {
            fallbackErrorMessage
        } else {
            "《$trackTitle》暂无可用音源，已停止播放"
        }

        val updatedSkipped = autoSkippedIndices + currentIndex
        val maxChain = minOf(queueSize, MAX_AUTO_SKIP_CHAIN)
        if (queueSize <= 1 || updatedSkipped.size >= maxChain) {
            return AutoSkipDecision.Stop(
                noticeMessage = stopNotice,
                promptImportSource = false
            )
        }

        val targetIndex = computeAutoSkipNextIndex(
            queueSize = queueSize,
            currentIndex = currentIndex,
            mode = mode,
            queueNavigator = queueNavigator
        )
        if (targetIndex == null || targetIndex in updatedSkipped || targetIndex == currentIndex) {
            return AutoSkipDecision.Stop(
                noticeMessage = stopNotice,
                promptImportSource = false
            )
        }

        return AutoSkipDecision.SkipTo(
            targetIndex = targetIndex,
            noticeMessage = "《$trackTitle》暂无可用音源，已自动跳至下一首"
        )
    }

    /**
     * Extracts total stream byte length from an HTTP probe response without ever mistaking
     * a 206 Partial Content slice `Content-Length` (e.g. 128 bytes) for the full file size.
     */
    fun parseTotalStreamBytes(
        statusCode: Int,
        contentRangeHeader: String?,
        contentLengthHeader: String?
    ): Long? = when (statusCode) {
        206 -> {
            val raw = contentRangeHeader?.trim().orEmpty()
            val slashIdx = raw.lastIndexOf('/')
            if (slashIdx < 0 || slashIdx == raw.lastIndex) {
                null
            } else {
                val totalPart = raw.substring(slashIdx + 1).trim()
                if (totalPart == "*") {
                    null
                } else {
                    totalPart.toLongOrNull()?.takeIf { it > 0L }
                }
            }
        }
        200 -> contentLengthHeader?.trim()?.toLongOrNull()?.takeIf { it > 0L }
        else -> null
    }

    /**
     * Layer 1 (probe-time) VIP preview filter: flags a stream whose total byte size is
     * impossibly small for [expectedDurationMs] even at a conservative 44 kbps floor.
     */
    fun isSuspectedPreviewByByteSize(
        expectedDurationMs: Long,
        totalBytes: Long?
    ): Boolean {
        if (expectedDurationMs < MIN_EXPECTED_DURATION_FOR_PREVIEW_CHECK_MS ||
            totalBytes == null ||
            totalBytes <= 0L
        ) {
            return false
        }
        val expectedSec = expectedDurationMs / 1_000L
        if (expectedSec > Long.MAX_VALUE / MIN_STREAM_BYTES_PER_SECOND_FLOOR) {
            return false
        }
        val minExpectedBytes = expectedSec * MIN_STREAM_BYTES_PER_SECOND_FLOOR
        return totalBytes < minExpectedBytes
    }

    /**
     * Layer 2 (runtime) safety net: flags a decoded remote stream whose duration looks like a
     * VIP trial clip (<= 75s) and is far shorter than [expectedDurationMs] (< 55%).
     */
    fun isSuspectedPreviewOrTruncatedDuration(
        expectedDurationMs: Long,
        actualDurationMs: Long,
        isLocalOrOfflineTrack: Boolean
    ): Boolean {
        if (isLocalOrOfflineTrack ||
            expectedDurationMs < MIN_EXPECTED_DURATION_FOR_PREVIEW_CHECK_MS ||
            actualDurationMs <= 0L ||
            actualDurationMs > MAX_PREVIEW_ACTUAL_DURATION_MS
        ) {
            return false
        }
        return actualDurationMs < (expectedDurationMs.toDouble() * PREVIEW_DURATION_RATIO_THRESHOLD).toLong()
    }

    /**
     * Detects ultra-short spoken voice notices / error audio stubs (e.g. a 2.6s "未登录" or
     * copyright prompt) even on short tracks (15s–89s) that sit below the 90s VIP preview floor.
     */
    fun isSuspectedNoticeOrErrorAudioDuration(
        expectedDurationMs: Long,
        actualDurationMs: Long,
        isLocalOrOfflineTrack: Boolean
    ): Boolean {
        if (isLocalOrOfflineTrack ||
            expectedDurationMs < MIN_EXPECTED_DURATION_FOR_NOTICE_STUB_CHECK_MS ||
            actualDurationMs <= 0L ||
            actualDurationMs > MAX_NOTICE_STUB_ACTUAL_DURATION_MS
        ) {
            return false
        }
        val gapMs = expectedDurationMs - actualDurationMs
        if (gapMs < MIN_NOTICE_STUB_DURATION_GAP_MS) {
            return false
        }
        return actualDurationMs < (expectedDurationMs.toDouble() * NOTICE_STUB_DURATION_RATIO_THRESHOLD).toLong()
    }

    /**
     * Combined runtime duration guard catching both >=90s VIP trial previews and <=15s voice
     * notices / error audio stubs on tracks >=15s.
     */
    fun isSuspectedPreviewOrNoticeDuration(
        expectedDurationMs: Long,
        actualDurationMs: Long,
        isLocalOrOfflineTrack: Boolean
    ): Boolean = isSuspectedPreviewOrTruncatedDuration(
        expectedDurationMs = expectedDurationMs,
        actualDurationMs = actualDurationMs,
        isLocalOrOfflineTrack = isLocalOrOfflineTrack
    ) || isSuspectedNoticeOrErrorAudioDuration(
        expectedDurationMs = expectedDurationMs,
        actualDurationMs = actualDurationMs,
        isLocalOrOfflineTrack = isLocalOrOfflineTrack
    )

    private val kuwoKnownNoticeAssetPaths = listOf(
        "/resource/n1/31/97/939056485.mp3", // Kuwo login-expired voice prompt (~6.3s, 101 KB)
        "/resource/n1/69/32/588957081.mp3", // Kuwo mobile-app-only / VIP voice prompt (~11.3s, 181 KB)
        "/resource/n3/49/43/1325645003.mp3", // Kuwo unlogged voice prompt MP3 (~2.6s, 16 KB)
        "/resource/a1/61/83/2180771819.aac" // Kuwo unlogged voice prompt AAC (~2.6s, 15.7 KB)
    )

    private fun extractKuwoQueryParam(lowerUrl: String, key: String): String? {
        val queryStart = lowerUrl.indexOf('?')
        if (queryStart < 0 || queryStart >= lowerUrl.lastIndex) return null
        val queryEnd = lowerUrl.indexOf('#', queryStart + 1).let { if (it < 0) lowerUrl.length else it }
        val query = lowerUrl.substring(queryStart + 1, queryEnd)
        for (prefix in listOf("$key\$", "$key=")) {
            var searchFrom = 0
            while (searchFrom < query.length) {
                val idx = query.indexOf(prefix, searchFrom)
                if (idx < 0) break
                val prevOk = idx == 0 || query[idx - 1] == '&'
                if (prevOk) {
                    val valStart = idx + prefix.length
                    var valEnd = valStart
                    while (valEnd < query.length && query[valEnd] != '&') {
                        valEnd++
                    }
                    return query.substring(valStart, valEnd)
                }
                searchFrom = idx + prefix.length
            }
        }
        return null
    }

    /**
     * Identifies known platform unlogged/expired/VIP voice-notice audio URLs:
     * 1. Verified Kuwo CDN system voice-notice asset paths (query-independent, survives 302 proxies).
     * 2. Kuwo `convert_url2` / `convert_url_with_sign` URLs with impossible sentinel bitrates (`1..16`)
     *    and unauthenticated markers (`user$0` or empty `loginUid$`).
     */
    fun isSuspectedNoticeOrErrorStreamUrl(url: String?): Boolean {
        val lower = url?.trim()?.lowercase().orEmpty()
        if (lower.isEmpty()) return false
        val pathAndHost = lower.substringBefore('?').substringBefore('#')
        if (!pathAndHost.contains("kuwo.cn/")) return false
        if (kuwoKnownNoticeAssetPaths.any { pathAndHost.endsWith(it) }) return true

        val typeParam = extractKuwoQueryParam(lower, "type")
        val isConvertType = typeParam == "convert_url2" || typeParam == "convert_url_with_sign"
        if (!isConvertType) return false

        val bitrate = extractKuwoQueryParam(lower, "bitrate")?.toIntOrNull() ?: return false
        if (bitrate !in 1..16) return false

        val userParam = extractKuwoQueryParam(lower, "user")
        val loginUidParam = extractKuwoQueryParam(lower, "loginuid")
        return userParam == "0" || (loginUidParam != null && loginUidParam.isEmpty())
    }

    private data class MpegFrameHeader(
        val versionId: Int,
        val layerBits: Int,
        val bitrateKbps: Int,
        val sampleRateHz: Int,
        val samplesPerFrame: Int,
        val frameSize: Int,
        val channelMode: Int
    )

    private val mpeg1Layer1Bitrates = intArrayOf(
        0, 32, 64, 96, 128, 160, 192, 224, 256, 288, 320, 352, 384, 416, 448, 0
    )
    private val mpeg1Layer2Bitrates = intArrayOf(
        0, 32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384, 0
    )
    private val mpeg1Layer3Bitrates = intArrayOf(
        0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0
    )
    private val mpeg2Layer1Bitrates = intArrayOf(
        0, 32, 48, 56, 64, 80, 96, 112, 128, 144, 160, 176, 192, 224, 256, 0
    )
    private val mpeg2Layer23Bitrates = intArrayOf(
        0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0
    )

    private val mpeg1SampleRates = intArrayOf(44_100, 48_000, 32_000)
    private val mpeg2SampleRates = intArrayOf(22_050, 24_000, 16_000)
    private val mpeg25SampleRates = intArrayOf(11_025, 12_000, 8_000)

    private fun matchesAscii4(bytes: ByteArray, offset: Int, c0: Char, c1: Char, c2: Char, c3: Char): Boolean =
        offset >= 0 &&
            offset + 4 <= bytes.size &&
            bytes[offset].toInt() == c0.code &&
            bytes[offset + 1].toInt() == c1.code &&
            bytes[offset + 2].toInt() == c2.code &&
            bytes[offset + 3].toInt() == c3.code

    private fun readUInt32BE(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toInt() and 0xFF).toLong() shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF).toLong() shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF).toLong() shl 8) or
            (bytes[offset + 3].toInt() and 0xFF).toLong()

    private fun readUInt32LE(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toInt() and 0xFF).toLong() or
            ((bytes[offset + 1].toInt() and 0xFF).toLong() shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF).toLong() shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF).toLong() shl 24)

    private fun readUInt64BE(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toInt() and 0xFF).toLong() shl 56) or
            ((bytes[offset + 1].toInt() and 0xFF).toLong() shl 48) or
            ((bytes[offset + 2].toInt() and 0xFF).toLong() shl 40) or
            ((bytes[offset + 3].toInt() and 0xFF).toLong() shl 32) or
            ((bytes[offset + 4].toInt() and 0xFF).toLong() shl 24) or
            ((bytes[offset + 5].toInt() and 0xFF).toLong() shl 16) or
            ((bytes[offset + 6].toInt() and 0xFF).toLong() shl 8) or
            (bytes[offset + 7].toInt() and 0xFF).toLong()

    private fun isAsciiFrameIdChar(b: Int): Boolean =
        (b in 'A'.code..'Z'.code) || (b in '0'.code..'9'.code)

    private fun cleanDecodedTagText(raw: String): String? =
        raw.split('\u0000')
            .map { it.replace("\uFEFF", "").trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" / ")
            .takeIf { it.isNotBlank() }

    private fun decodeId3Text(bytes: ByteArray, start: Int, end: Int): String? {
        if (start < 0 || start >= end || end > bytes.size) return null
        val encoding = bytes[start].toInt() and 0xFF
        val payloadStart = start + 1
        val payloadLen = end - payloadStart
        if (payloadLen <= 0) return null
        val decoded = when (encoding) {
            0 -> String(bytes, payloadStart, payloadLen, StandardCharsets.ISO_8859_1)
            1 -> {
                if (payloadLen >= 2) {
                    val b0 = bytes[payloadStart].toInt() and 0xFF
                    val b1 = bytes[payloadStart + 1].toInt() and 0xFF
                    when {
                        b0 == 0xFF && b1 == 0xFE -> {
                            val evenLen = (payloadLen - 2) and 1.inv()
                            if (evenLen <= 0) return null
                            String(bytes, payloadStart + 2, evenLen, StandardCharsets.UTF_16LE)
                        }
                        b0 == 0xFE && b1 == 0xFF -> {
                            val evenLen = (payloadLen - 2) and 1.inv()
                            if (evenLen <= 0) return null
                            String(bytes, payloadStart + 2, evenLen, StandardCharsets.UTF_16BE)
                        }
                        else -> {
                            val evenLen = payloadLen and 1.inv()
                            if (evenLen <= 0) return null
                            String(bytes, payloadStart, evenLen, StandardCharsets.UTF_16)
                        }
                    }
                } else {
                    return null
                }
            }
            2 -> {
                val evenLen = payloadLen and 1.inv()
                if (evenLen <= 0) return null
                String(bytes, payloadStart, evenLen, StandardCharsets.UTF_16BE)
            }
            3 -> String(bytes, payloadStart, payloadLen, StandardCharsets.UTF_8)
            else -> return null
        }
        return cleanDecodedTagText(decoded)
    }

    private fun parseId3v2Metadata(
        bytes: ByteArray,
        version: Int,
        flags: Int,
        id3BodySize: Long
    ): Pair<String?, String?> {
        if (version != 3 && version != 4) return null to null
        if ((flags and 0x80) != 0) return null to null // Bail on header-level unsynchronisation
        val limit = minOf(bytes.size.toLong(), 10L + id3BodySize).toInt()
        if (limit <= 10) return null to null

        var offset = 10
        if ((flags and 0x40) != 0) {
            if (offset + 4 > limit) return null to null
            if (version == 3) {
                val extSize = readUInt32BE(bytes, offset)
                if (extSize < 0L || extSize > 16_384L) return null to null
                val next = offset.toLong() + 4L + extSize
                if (next > limit.toLong()) return null to null
                offset = next.toInt()
            } else {
                val b0 = bytes[offset].toInt() and 0xFF
                val b1 = bytes[offset + 1].toInt() and 0xFF
                val b2 = bytes[offset + 2].toInt() and 0xFF
                val b3 = bytes[offset + 3].toInt() and 0xFF
                if ((b0 and 0x80) != 0 || (b1 and 0x80) != 0 || (b2 and 0x80) != 0 || (b3 and 0x80) != 0) {
                    return null to null
                }
                val extSize = (b0.toLong() shl 21) or (b1.toLong() shl 14) or (b2.toLong() shl 7) or b3.toLong()
                if (extSize < 6L || extSize > 16_384L) return null to null
                val next = offset.toLong() + extSize
                if (next > limit.toLong()) return null to null
                offset = next.toInt()
            }
        }

        var title: String? = null
        var artist: String? = null
        var framesVisited = 0
        while (offset + 10 <= limit && framesVisited < 128) {
            framesVisited++
            val c0 = bytes[offset].toInt() and 0xFF
            if (c0 == 0) break // ID3 padding reached
            val c1 = bytes[offset + 1].toInt() and 0xFF
            val c2 = bytes[offset + 2].toInt() and 0xFF
            val c3 = bytes[offset + 3].toInt() and 0xFF
            if (!isAsciiFrameIdChar(c0) || !isAsciiFrameIdChar(c1) || !isAsciiFrameIdChar(c2) || !isAsciiFrameIdChar(c3)) {
                break
            }

            val frameSize = if (version == 4) {
                val s0 = bytes[offset + 4].toInt() and 0xFF
                val s1 = bytes[offset + 5].toInt() and 0xFF
                val s2 = bytes[offset + 6].toInt() and 0xFF
                val s3 = bytes[offset + 7].toInt() and 0xFF
                if ((s0 and 0x80) == 0 && (s1 and 0x80) == 0 && (s2 and 0x80) == 0 && (s3 and 0x80) == 0) {
                    (s0.toLong() shl 21) or (s1.toLong() shl 14) or (s2.toLong() shl 7) or s3.toLong()
                } else {
                    readUInt32BE(bytes, offset + 4)
                }
            } else {
                readUInt32BE(bytes, offset + 4)
            }
            if (frameSize <= 0L) break

            val payloadStart = offset + 10
            val payloadEndLong = payloadStart.toLong() + frameSize
            val flag2 = bytes[offset + 9].toInt() and 0xFF
            val isTitle = matchesAscii4(bytes, offset, 'T', 'I', 'T', '2')
            val isArtist = matchesAscii4(bytes, offset, 'T', 'P', 'E', '1')

            if ((isTitle || isArtist) && payloadEndLong <= limit.toLong() && frameSize <= 4_096L) {
                val isUnsupportedFrameEncoding = if (version == 3) {
                    (flag2 and 0xC0) != 0
                } else {
                    (flag2 and 0x0E) != 0 // compressed, encrypted, or per-frame unsynchronised
                }
                if (!isUnsupportedFrameEncoding) {
                    val textStart = if (version == 4 && (flag2 and 0x01) != 0) payloadStart + 4 else payloadStart
                    val decoded = decodeId3Text(bytes, textStart, payloadEndLong.toInt())
                    if (decoded != null) {
                        if (isTitle && title == null) title = decoded
                        if (isArtist && artist == null) artist = decoded
                    }
                }
            }

            if (title != null && artist != null) break
            if (payloadEndLong > limit.toLong()) break
            offset = payloadEndLong.toInt()
        }
        return title to artist
    }

    private fun parseFlacVorbisCommentMetadata(
        bytes: ByteArray,
        firstBlockOffset: Int,
        isFirstBlockLast: Boolean,
        firstBlockLen: Int
    ): Pair<String?, String?> {
        if (isFirstBlockLast) return null to null
        var posLong = firstBlockOffset.toLong() + 4L + firstBlockLen.toLong()
        var blocksVisited = 0
        while (posLong + 4L <= bytes.size.toLong() && blocksVisited < 32) {
            blocksVisited++
            val pos = posLong.toInt()
            val headerByte = bytes[pos].toInt() and 0xFF
            val isLast = (headerByte and 0x80) != 0
            val blockType = headerByte and 0x7F
            val blockLen = ((bytes[pos + 1].toInt() and 0xFF) shl 16) or
                ((bytes[pos + 2].toInt() and 0xFF) shl 8) or
                (bytes[pos + 3].toInt() and 0xFF)
            val bodyStart = pos + 4
            val bodyEndLong = bodyStart.toLong() + blockLen.toLong()

            if (blockType == 4 && bodyStart < bytes.size) {
                val bodyEnd = minOf(bodyEndLong, bytes.size.toLong()).toInt()
                var p = bodyStart
                if (p + 4 > bodyEnd) return null to null
                val vendorLen = readUInt32LE(bytes, p)
                p += 4
                if (vendorLen < 0L || p.toLong() + vendorLen > bodyEnd.toLong()) return null to null
                p = (p.toLong() + vendorLen).toInt()
                if (p + 4 > bodyEnd) return null to null
                val commentCount = readUInt32LE(bytes, p)
                p += 4
                val safeCount = minOf(commentCount, 256L).toInt()
                var title: String? = null
                val artists = mutableListOf<String>()
                for (i in 0 until safeCount) {
                    if (p + 4 > bodyEnd) break
                    val entryLen = readUInt32LE(bytes, p)
                    p += 4
                    if (entryLen < 0L || p.toLong() + entryLen > bodyEnd.toLong()) break
                    if (entryLen <= 4_096L) {
                        val entry = String(bytes, p, entryLen.toInt(), StandardCharsets.UTF_8)
                        val eqIdx = entry.indexOf('=')
                        if (eqIdx > 0 && eqIdx < entry.lastIndex) {
                            val key = entry.substring(0, eqIdx).trim()
                            val value = entry.substring(eqIdx + 1).replace("\u0000", "").trim()
                            if (value.isNotEmpty()) {
                                when {
                                    key.equals("TITLE", ignoreCase = true) && title == null -> title = value
                                    key.equals("ARTIST", ignoreCase = true) -> artists.add(value)
                                }
                            }
                        }
                    }
                    p = (p.toLong() + entryLen).toInt()
                }
                val artist = artists.distinct().joinToString(" / ").takeIf { it.isNotBlank() }
                return title to artist
            }

            if (isLast || bodyEndLong > bytes.size.toLong()) break
            posLong = bodyEndLong
        }
        return null to null
    }

    private data class Mp4ParseState(
        var durationMs: Long? = null,
        var title: String? = null,
        var artist: String? = null
    )

    private fun readIsoBoxBounds(bytes: ByteArray, offset: Int, limit: Int): Triple<Int, Int, Long>? {
        if (offset < 0 || offset + 8 > limit) return null
        val size32 = readUInt32BE(bytes, offset)
        val headerLen: Int
        val boxEndLong: Long
        when (size32) {
            0L -> {
                headerLen = 8
                boxEndLong = limit.toLong()
            }
            1L -> {
                if (offset + 16 > limit) return null
                headerLen = 16
                val size64 = readUInt64BE(bytes, offset + 8)
                if (size64 < 16L) return null
                val end = offset.toLong() + size64
                if (end <= offset.toLong()) return null // overflow guard
                boxEndLong = end
            }
            else -> {
                if (size32 < 8L) return null
                headerLen = 8
                boxEndLong = offset.toLong() + size32
            }
        }
        return Triple(offset + headerLen, headerLen, boxEndLong)
    }

    private fun parseMp4DataAtomText(bytes: ByteArray, start: Int, end: Int): String? {
        var pos = start
        var iter = 0
        while (pos + 8 <= end && iter < 16) {
            iter++
            val bounds = readIsoBoxBounds(bytes, pos, end) ?: break
            val (bodyStart, _, boxEndLong) = bounds
            if (matchesAscii4(bytes, pos + 4, 'd', 'a', 't', 'a')) {
                if (boxEndLong <= end.toLong() && bodyStart + 8 <= boxEndLong.toInt()) {
                    val dataEnd = boxEndLong.toInt()
                    val typeInd = readUInt32BE(bytes, bodyStart)
                    val textStart = bodyStart + 8
                    val textLen = dataEnd - textStart
                    if (textLen in 1..4_096) {
                        val decoded = when (typeInd) {
                            1L, 0L -> String(bytes, textStart, textLen, StandardCharsets.UTF_8)
                            2L -> String(bytes, textStart, textLen, StandardCharsets.UTF_16BE)
                            else -> null
                        }
                        if (decoded != null) return cleanDecodedTagText(decoded)
                    }
                }
                return null
            }
            if (boxEndLong > end.toLong() || boxEndLong <= pos.toLong()) break
            pos = boxEndLong.toInt()
        }
        return null
    }

    private fun walkMp4Container(bytes: ByteArray, start: Int, limit: Int, depth: Int, out: Mp4ParseState) {
        if (depth > 6 || start < 0 || start >= limit) return
        var pos = start
        var iter = 0
        while (pos + 8 <= limit && iter < 128) {
            iter++
            val bounds = readIsoBoxBounds(bytes, pos, limit) ?: break
            val (bodyStart, _, boxEndLong) = bounds
            val childScanLimit = minOf(boxEndLong, limit.toLong()).toInt()
            val t0 = bytes[pos + 4].toInt() and 0xFF
            val t1 = bytes[pos + 5].toInt() and 0xFF
            val t2 = bytes[pos + 6].toInt() and 0xFF
            val t3 = bytes[pos + 7].toInt() and 0xFF

            when {
                matchesAscii4(bytes, pos + 4, 'm', 'v', 'h', 'd') -> {
                    if (out.durationMs == null && bodyStart + 4 <= childScanLimit) {
                        val version = bytes[bodyStart].toInt() and 0xFF
                        if (version == 0 && bodyStart + 20 <= childScanLimit) {
                            val timescale = readUInt32BE(bytes, bodyStart + 12)
                            val duration = readUInt32BE(bytes, bodyStart + 16)
                            if (timescale > 0L && duration > 0L && duration != 0xFFFFFFFFL) {
                                out.durationMs = if (duration <= Long.MAX_VALUE / 1_000L) {
                                    (duration * 1_000L) / timescale
                                } else {
                                    val sec = duration / timescale
                                    if (sec <= Long.MAX_VALUE / 1_000L) sec * 1_000L else null
                                }
                            }
                        } else if (version == 1 && bodyStart + 32 <= childScanLimit) {
                            val timescale = readUInt32BE(bytes, bodyStart + 20)
                            val duration = readUInt64BE(bytes, bodyStart + 24)
                            if (timescale > 0L && duration > 0L && duration != -1L) {
                                out.durationMs = if (duration <= Long.MAX_VALUE / 1_000L) {
                                    (duration * 1_000L) / timescale
                                } else {
                                    val sec = duration / timescale
                                    if (sec <= Long.MAX_VALUE / 1_000L) sec * 1_000L else null
                                }
                            }
                        }
                    }
                }
                matchesAscii4(bytes, pos + 4, 'm', 'o', 'o', 'v') ||
                    matchesAscii4(bytes, pos + 4, 'u', 'd', 't', 'a') ||
                    matchesAscii4(bytes, pos + 4, 'i', 'l', 's', 't') -> {
                    walkMp4Container(bytes, bodyStart, childScanLimit, depth + 1, out)
                }
                matchesAscii4(bytes, pos + 4, 'm', 'e', 't', 'a') -> {
                    if (bodyStart + 8 <= childScanLimit) {
                        val directChild = matchesAscii4(bytes, bodyStart + 4, 'h', 'd', 'l', 'r') ||
                            matchesAscii4(bytes, bodyStart + 4, 'i', 'l', 's', 't')
                        val childStart = if (directChild) bodyStart else bodyStart + 4
                        if (childStart < childScanLimit) {
                            walkMp4Container(bytes, childStart, childScanLimit, depth + 1, out)
                        }
                    }
                }
                t0 == 0xA9 && t1 == 'n'.code && t2 == 'a'.code && t3 == 'm'.code -> {
                    if (out.title == null) {
                        out.title = parseMp4DataAtomText(bytes, bodyStart, childScanLimit)
                    }
                }
                t0 == 0xA9 && t1 == 'A'.code && t2 == 'R'.code && t3 == 'T'.code -> {
                    if (out.artist == null) {
                        out.artist = parseMp4DataAtomText(bytes, bodyStart, childScanLimit)
                    }
                }
            }

            if (out.durationMs != null && out.title != null && out.artist != null) break
            if (boxEndLong > limit.toLong() || boxEndLong <= pos.toLong()) break
            pos = boxEndLong.toInt()
        }
    }

    private fun inspectMp4Header(bytes: ByteArray): AudioHeaderInspection? {
        if (bytes.size < 12 || !matchesAscii4(bytes, 4, 'f', 't', 'y', 'p')) return null
        val firstBounds = readIsoBoxBounds(bytes, 0, bytes.size) ?: return null
        if (firstBounds.third < 12L) return null
        val state = Mp4ParseState()
        walkMp4Container(bytes, 0, bytes.size, depth = 0, out = state)
        return AudioHeaderInspection(
            container = ProbeAudioContainer.MP4,
            durationMs = state.durationMs,
            bitrateKbps = null,
            sampleRateHz = null,
            audioDataOffsetBytes = 0L,
            embeddedTitle = state.title,
            embeddedArtist = state.artist
        )
    }

    private fun parseMpegFrameHeader(bytes: ByteArray, offset: Int): MpegFrameHeader? {
        if (offset < 0 || offset + 4 > bytes.size) return null
        val b0 = bytes[offset].toInt() and 0xFF
        val b1 = bytes[offset + 1].toInt() and 0xFF
        if (b0 != 0xFF || (b1 and 0xE0) != 0xE0) return null

        val versionId = (b1 ushr 3) and 0x03
        val layerBits = (b1 ushr 1) and 0x03
        if (versionId == 1 || layerBits == 0) return null

        val b2 = bytes[offset + 2].toInt() and 0xFF
        val bitrateIdx = (b2 ushr 4) and 0x0F
        val sampleRateIdx = (b2 ushr 2) and 0x03
        val padding = (b2 ushr 1) and 0x01
        if (bitrateIdx !in 1..14 || sampleRateIdx !in 0..2) return null

        val bitrateKbps = when (versionId) {
            3 -> when (layerBits) {
                3 -> mpeg1Layer1Bitrates[bitrateIdx]
                2 -> mpeg1Layer2Bitrates[bitrateIdx]
                1 -> mpeg1Layer3Bitrates[bitrateIdx]
                else -> 0
            }
            2, 0 -> when (layerBits) {
                3 -> mpeg2Layer1Bitrates[bitrateIdx]
                2, 1 -> mpeg2Layer23Bitrates[bitrateIdx]
                else -> 0
            }
            else -> 0
        }
        if (bitrateKbps <= 0) return null

        val sampleRateHz = when (versionId) {
            3 -> mpeg1SampleRates[sampleRateIdx]
            2 -> mpeg2SampleRates[sampleRateIdx]
            0 -> mpeg25SampleRates[sampleRateIdx]
            else -> 0
        }
        if (sampleRateHz <= 0) return null

        val samplesPerFrame = when (layerBits) {
            3 -> 384
            2 -> 1152
            1 -> if (versionId == 3) 1152 else 576
            else -> return null
        }

        val frameSize = if (layerBits == 3) {
            ((12 * bitrateKbps * 1_000) / sampleRateHz + padding) * 4
        } else {
            ((samplesPerFrame / 8) * bitrateKbps * 1_000) / sampleRateHz + padding
        }
        if (frameSize < 24) return null

        val b3 = bytes[offset + 3].toInt() and 0xFF
        val channelMode = (b3 ushr 6) and 0x03
        return MpegFrameHeader(
            versionId = versionId,
            layerBits = layerBits,
            bitrateKbps = bitrateKbps,
            sampleRateHz = sampleRateHz,
            samplesPerFrame = samplesPerFrame,
            frameSize = frameSize,
            channelMode = channelMode
        )
    }

    /**
     * Pure binary probe inspector for the leading bytes (<= 16 KB) of an audio stream.
     * Extracts exact durations and embedded title/artist tags from FLAC (`STREAMINFO` + `VORBIS_COMMENT`),
     * MP4/M4A (`ftyp` + `moov`/`mvhd`/`©nam`/`©ART`), and MP3 (`ID3v2.3/2.4` `TIT2`/`TPE1` + `Xing`/`Info`/`VBRI`/CBR).
     */
    fun inspectAudioHeader(
        headerBytes: ByteArray,
        totalBytes: Long? = null
    ): AudioHeaderInspection {
        if (headerBytes.size < 4) return AudioHeaderInspection()

        var hasId3v2 = false
        var audioOffset = 0L
        var id3Title: String? = null
        var id3Artist: String? = null
        if (headerBytes.size >= 10 &&
            headerBytes[0].toInt() == 'I'.code &&
            headerBytes[1].toInt() == 'D'.code &&
            headerBytes[2].toInt() == '3'.code
        ) {
            val version = headerBytes[3].toInt() and 0xFF
            val revision = headerBytes[4].toInt() and 0xFF
            val s0 = headerBytes[6].toInt() and 0xFF
            val s1 = headerBytes[7].toInt() and 0xFF
            val s2 = headerBytes[8].toInt() and 0xFF
            val s3 = headerBytes[9].toInt() and 0xFF
            if (version <= 4 &&
                revision != 0xFF &&
                (s0 and 0x80) == 0 &&
                (s1 and 0x80) == 0 &&
                (s2 and 0x80) == 0 &&
                (s3 and 0x80) == 0
            ) {
                val id3BodySize = (s0.toLong() shl 21) or
                    (s1.toLong() shl 14) or
                    (s2.toLong() shl 7) or
                    s3.toLong()
                val flags = headerBytes[5].toInt() and 0xFF
                val footerSize = if ((flags and 0x10) != 0) 10L else 0L
                hasId3v2 = true
                audioOffset = 10L + id3BodySize + footerSize
                val (parsedTitle, parsedArtist) = parseId3v2Metadata(headerBytes, version, flags, id3BodySize)
                id3Title = parsedTitle
                id3Artist = parsedArtist
            }
        }

        // 1. FLAC (fLaC + STREAMINFO + optional VORBIS_COMMENT metadata block)
        if (audioOffset + 42L <= headerBytes.size.toLong()) {
            val pos = audioOffset.toInt()
            if (matchesAscii4(headerBytes, pos, 'f', 'L', 'a', 'C')) {
                val firstHeaderByte = headerBytes[pos + 4].toInt() and 0xFF
                val isLastBlock = (firstHeaderByte and 0x80) != 0
                val blockType = firstHeaderByte and 0x7F
                val blockLen = ((headerBytes[pos + 5].toInt() and 0xFF) shl 16) or
                    ((headerBytes[pos + 6].toInt() and 0xFF) shl 8) or
                    (headerBytes[pos + 7].toInt() and 0xFF)
                if (blockType == 0 && blockLen == 34) {
                    val b18 = headerBytes[pos + 18].toInt() and 0xFF
                    val b19 = headerBytes[pos + 19].toInt() and 0xFF
                    val b20 = headerBytes[pos + 20].toInt() and 0xFF
                    val sampleRate = (b18 shl 12) or (b19 shl 4) or (b20 ushr 4)
                    val totalSamples = ((headerBytes[pos + 21].toInt() and 0x0F).toLong() shl 32) or
                        ((headerBytes[pos + 22].toInt() and 0xFF).toLong() shl 24) or
                        ((headerBytes[pos + 23].toInt() and 0xFF).toLong() shl 16) or
                        ((headerBytes[pos + 24].toInt() and 0xFF).toLong() shl 8) or
                        (headerBytes[pos + 25].toInt() and 0xFF).toLong()
                    if (sampleRate <= 0) {
                        return AudioHeaderInspection(
                            container = ProbeAudioContainer.UNKNOWN,
                            durationMs = null,
                            bitrateKbps = null,
                            sampleRateHz = null,
                            audioDataOffsetBytes = 0L
                        )
                    }
                    val (vorbisTitle, vorbisArtist) = parseFlacVorbisCommentMetadata(
                        bytes = headerBytes,
                        firstBlockOffset = pos + 4,
                        isFirstBlockLast = isLastBlock,
                        firstBlockLen = blockLen
                    )
                    val resolvedTitle = vorbisTitle ?: id3Title
                    val resolvedArtist = vorbisArtist ?: id3Artist
                    if (totalSamples > 0L) {
                        val durationMs = (totalSamples * 1_000L) / sampleRate.toLong()
                        val audioBytes = if (totalBytes != null && totalBytes > audioOffset) {
                            totalBytes - audioOffset
                        } else {
                            0L
                        }
                        val bitrateKbps = if (
                            durationMs > 0L &&
                            audioBytes in 1L..(Long.MAX_VALUE / 8L)
                        ) {
                            val rawKbps = (audioBytes * 8L) / durationMs
                            if (rawKbps in 1L..Int.MAX_VALUE.toLong()) rawKbps.toInt() else null
                        } else {
                            null
                        }
                        return AudioHeaderInspection(
                            container = ProbeAudioContainer.FLAC,
                            durationMs = durationMs,
                            bitrateKbps = bitrateKbps,
                            sampleRateHz = sampleRate,
                            audioDataOffsetBytes = audioOffset,
                            embeddedTitle = resolvedTitle,
                            embeddedArtist = resolvedArtist
                        )
                    } else {
                        return AudioHeaderInspection(
                            container = ProbeAudioContainer.FLAC,
                            durationMs = null,
                            bitrateKbps = null,
                            sampleRateHz = sampleRate,
                            audioDataOffsetBytes = audioOffset,
                            embeddedTitle = resolvedTitle,
                            embeddedArtist = resolvedArtist
                        )
                    }
                }
            }
        }

        // 1b. MP4 / M4A (ISO BMFF ftyp + optional moov/mvhd/©nam/©ART)
        if (!hasId3v2) {
            inspectMp4Header(headerBytes)?.let { return it }
        }

        // 2. MP3 with large ID3v2 header extending beyond probe buffer (e.g. embedded cover art)
        if (hasId3v2 && audioOffset >= headerBytes.size.toLong()) {
            return AudioHeaderInspection(
                container = ProbeAudioContainer.MP3,
                durationMs = null,
                bitrateKbps = null,
                sampleRateHz = null,
                audioDataOffsetBytes = audioOffset,
                embeddedTitle = id3Title,
                embeddedArtist = id3Artist
            )
        }

        // 3. MP3 frame scan (MPEG-1 / 2 / 2.5, Layer I / II / III, Xing / Info / VBRI / CBR)
        val startPos = audioOffset.toInt()
        val scanLimit = minOf(headerBytes.size - 4, startPos + 2_048)
        for (i in startPos..scanLimit) {
            val header = parseMpegFrameHeader(headerBytes, i) ?: continue
            var hasVbrHeader = false
            var vbrDurationMs: Long? = null

            if (header.layerBits == 1) {
                val sideInfoSize = if (header.versionId == 3) {
                    if (header.channelMode == 3) 17 else 32
                } else {
                    if (header.channelMode == 3) 9 else 17
                }
                val xingOffset = i + 4 + sideInfoSize
                if (matchesAscii4(headerBytes, xingOffset, 'X', 'i', 'n', 'g') ||
                    matchesAscii4(headerBytes, xingOffset, 'I', 'n', 'f', 'o')
                ) {
                    hasVbrHeader = true
                    if (xingOffset + 12 <= headerBytes.size) {
                        val xingFlags = readUInt32BE(headerBytes, xingOffset + 4)
                        if ((xingFlags and 0x01L) != 0L) {
                            val totalFrames = readUInt32BE(headerBytes, xingOffset + 8)
                            if (totalFrames in 1L..10_000_000L) {
                                vbrDurationMs = (totalFrames * header.samplesPerFrame.toLong() * 1_000L) /
                                    header.sampleRateHz.toLong()
                            }
                        }
                    }
                }

                if (!hasVbrHeader) {
                    val vbriOffset = i + 4 + 32
                    if (vbriOffset + 18 <= headerBytes.size &&
                        matchesAscii4(headerBytes, vbriOffset, 'V', 'B', 'R', 'I')
                    ) {
                        hasVbrHeader = true
                        val totalFrames = readUInt32BE(headerBytes, vbriOffset + 14)
                        if (totalFrames in 1L..10_000_000L) {
                            vbrDurationMs = (totalFrames * header.samplesPerFrame.toLong() * 1_000L) /
                                header.sampleRateHz.toLong()
                        }
                    }
                }
            }

            if (!hasVbrHeader) {
                val nextOffset = i + header.frameSize
                if (nextOffset + 4 <= headerBytes.size) {
                    val nextHeader = parseMpegFrameHeader(headerBytes, nextOffset)
                    if (nextHeader == null ||
                        nextHeader.versionId != header.versionId ||
                        nextHeader.layerBits != header.layerBits
                    ) {
                        continue
                    }
                } else if (i != startPos) {
                    continue
                }
            }

            val durationMs = vbrDurationMs ?: run {
                val audioBytes = if (totalBytes != null && totalBytes > i.toLong()) {
                    totalBytes - i.toLong()
                } else {
                    0L
                }
                if (header.bitrateKbps > 0 && audioBytes in 1L..(Long.MAX_VALUE / 8L)) {
                    (audioBytes * 8L) / header.bitrateKbps.toLong()
                } else {
                    null
                }
            }

            return AudioHeaderInspection(
                container = ProbeAudioContainer.MP3,
                durationMs = durationMs,
                bitrateKbps = header.bitrateKbps,
                sampleRateHz = header.sampleRateHz,
                audioDataOffsetBytes = i.toLong(),
                embeddedTitle = id3Title,
                embeddedArtist = id3Artist
            )
        }

        if (hasId3v2) {
            return AudioHeaderInspection(
                container = ProbeAudioContainer.MP3,
                durationMs = null,
                bitrateKbps = null,
                sampleRateHz = null,
                audioDataOffsetBytes = audioOffset,
                embeddedTitle = id3Title,
                embeddedArtist = id3Artist
            )
        }

        return AudioHeaderInspection()
    }

    /**
     * Evaluates whether an inspected stream's embedded metadata or header duration conflicts with
     * the requested track (blocking rogue cover versions / wrong-singer streams while protecting
     * ASCII artist aliases like "Jay Chou" vs "周杰伦" from false positives).
     */
    fun evaluateStreamTrackMatch(
        expectedTitle: String,
        expectedArtist: String,
        expectedDurationMs: Long,
        inspection: AudioHeaderInspection
    ): StreamTrackMatchVerdict {
        val embTitle = inspection.embeddedTitle?.trim().orEmpty()
        val embArtist = inspection.embeddedArtist?.trim().orEmpty()

        // 1. Embedded title indicates a cover/instrumental/live/remix variant or medley '+' mismatch
        if (expectedTitle.isNotBlank() && embTitle.isNotBlank()) {
            if (MusicAggregator.hasVariantMismatch(expectedTitle, embTitle)) {
                return StreamTrackMatchVerdict.WRONG_ARTIST_OR_VARIANT
            }
            if (MusicAggregator.containsPlusMarker(embTitle) && !MusicAggregator.containsPlusMarker(expectedTitle)) {
                return StreamTrackMatchVerdict.WRONG_ARTIST_OR_VARIANT
            }
        }

        // 2. Embedded artist mismatch (strictly guarded for CJK-to-CJK so ASCII aliases like "Jay Chou" never false-reject)
        if (expectedArtist.isNotBlank() && embArtist.isNotBlank()) {
            if (MusicAggregator.hasUnofficialArtistMarker(expectedArtist, embArtist)) {
                return StreamTrackMatchVerdict.WRONG_ARTIST_OR_VARIANT
            }
            val expectedTokens = MusicAggregator.artistTokens(expectedArtist)
            val embeddedTokens = MusicAggregator.artistTokens(embArtist)
            val expectedHasCjk = expectedTokens.any { MusicAggregator.containsCjk(it) }
            val embeddedHasCjk = embeddedTokens.any { MusicAggregator.containsCjk(it) }
            if (expectedHasCjk && embeddedHasCjk) {
                val hasOverlap = expectedTokens.any { et ->
                    embeddedTokens.any { ct -> MusicAggregator.isArtistTokenMatch(et, ct) }
                }
                if (!hasOverlap) {
                    return StreamTrackMatchVerdict.WRONG_ARTIST_OR_VARIANT
                }
            }
        }

        // 3. Completely different CJK song title in embedded tag
        if (expectedTitle.isNotBlank() && embTitle.isNotBlank() &&
            MusicAggregator.containsCjk(expectedTitle) && MusicAggregator.containsCjk(embTitle)
        ) {
            val expNorm = MusicAggregator.normalizeText(expectedTitle)
            val expBase = MusicAggregator.normalizeText(MusicAggregator.extractBaseTitle(expectedTitle))
            val embFull = MusicAggregator.normalizeText(embTitle)
            val embBase = MusicAggregator.normalizeText(MusicAggregator.extractBaseTitle(embTitle))
            if (expNorm.length >= 2 && expBase.isNotEmpty() && embBase.isNotEmpty()) {
                val related = (embBase == expBase) ||
                    embBase.contains(expBase) ||
                    expBase.contains(embBase) ||
                    embFull.contains(expBase) ||
                    expNorm.contains(embBase)
                if (!related) {
                    return StreamTrackMatchVerdict.WRONG_ARTIST_OR_VARIANT
                }
            }
        }

        // 4. Severe duration mismatch (demoted below healthy accurate sources, never hard-blocking if no alternative exists)
        val inspectedDurationMs = inspection.durationMs
        if (expectedDurationMs >= MIN_EXPECTED_DURATION_FOR_PREVIEW_CHECK_MS &&
            inspectedDurationMs != null &&
            inspectedDurationMs > 0L
        ) {
            val diff = abs(inspectedDurationMs - expectedDurationMs)
            val threshold = maxOf(18_000L, (expectedDurationMs * 0.14).toLong())
            if (diff > threshold) {
                return StreamTrackMatchVerdict.SEVERE_DURATION_MISMATCH
            }
        }

        return StreamTrackMatchVerdict.MATCH_OR_UNKNOWN
    }

    /**
     * Unified Layer 1 probe decision combining binary header precision inspection with
     * ID3v2-adjusted total byte-size fallback.
     */
    fun isSuspectedPreviewProbeResult(
        expectedDurationMs: Long,
        totalBytes: Long?,
        headerInspection: AudioHeaderInspection
    ): Boolean {
        if (expectedDurationMs < MIN_EXPECTED_DURATION_FOR_PREVIEW_CHECK_MS) {
            return false
        }
        val inspectedDurationMs = headerInspection.durationMs
        if (inspectedDurationMs != null && inspectedDurationMs > 0L) {
            return isSuspectedPreviewOrTruncatedDuration(
                expectedDurationMs = expectedDurationMs,
                actualDurationMs = inspectedDurationMs,
                isLocalOrOfflineTrack = false
            )
        }
        if (totalBytes != null && totalBytes > 0L) {
            val effectiveAudioBytes = (totalBytes - headerInspection.audioDataOffsetBytes).coerceAtLeast(0L)
            if (headerInspection.audioDataOffsetBytes > 0L && effectiveAudioBytes == 0L) {
                return true
            }
            return isSuspectedPreviewByByteSize(expectedDurationMs, effectiveAudioBytes)
        }
        return false
    }

    /**
     * Layer 1 probe filter for ultra-short spoken voice notices / error audio stubs on tracks
     * >= 15s (covering 15s–89s tracks below the 90s VIP preview threshold as well as longer tracks).
     */
    fun isSuspectedNoticeOrErrorAudioStub(
        expectedDurationMs: Long,
        totalBytes: Long?,
        headerInspection: AudioHeaderInspection
    ): Boolean {
        if (expectedDurationMs < MIN_EXPECTED_DURATION_FOR_NOTICE_STUB_CHECK_MS) {
            return false
        }
        val inspectedDurationMs = headerInspection.durationMs
        if (inspectedDurationMs != null && inspectedDurationMs > 0L) {
            return isSuspectedNoticeOrErrorAudioDuration(
                expectedDurationMs = expectedDurationMs,
                actualDurationMs = inspectedDurationMs,
                isLocalOrOfflineTrack = false
            )
        }
        if (totalBytes != null && totalBytes > 0L) {
            val effectiveAudioBytes = (totalBytes - headerInspection.audioDataOffsetBytes).coerceAtLeast(0L)
            if (headerInspection.audioDataOffsetBytes > 0L && effectiveAudioBytes == 0L) {
                return true
            }
            if (effectiveAudioBytes > MAX_NOTICE_STUB_AUDIO_BYTES) {
                return false
            }
            val expectedSec = expectedDurationMs / 1_000L
            if (expectedSec > Long.MAX_VALUE / MIN_NOTICE_STUB_BYTES_PER_SECOND_FLOOR) {
                return false
            }
            return effectiveAudioBytes < expectedSec * MIN_NOTICE_STUB_BYTES_PER_SECOND_FLOOR
        }
        return false
    }

    /**
     * Combined Layer 1 probe decision catching both >=90s VIP trial clips and <=15s voice-notice /
     * error audio stubs on >=15s tracks.
     */
    fun isSuspectedPreviewOrNoticeProbeResult(
        expectedDurationMs: Long,
        totalBytes: Long?,
        headerInspection: AudioHeaderInspection
    ): Boolean = isSuspectedPreviewProbeResult(
        expectedDurationMs = expectedDurationMs,
        totalBytes = totalBytes,
        headerInspection = headerInspection
    ) || isSuspectedNoticeOrErrorAudioStub(
        expectedDurationMs = expectedDurationMs,
        totalBytes = totalBytes,
        headerInspection = headerInspection
    )

    /**
     * Detects premature mid-song EOF on remote streams (e.g. CDN connection silently closing
     * mid-track without raising an IO exception), using `min(expected, player)` duration so
     * VBR overestimates and shorter cross-platform edits never false-trigger.
     */
    fun isPrematureTruncatedEof(
        expectedDurationMs: Long,
        playerDurationMs: Long,
        endedPositionMs: Long,
        isLocalOrOfflineTrack: Boolean
    ): Boolean {
        if (isLocalOrOfflineTrack) return false
        val referenceDurationMs = when {
            expectedDurationMs > 0L && playerDurationMs > 0L -> minOf(expectedDurationMs, playerDurationMs)
            playerDurationMs > 0L -> playerDurationMs
            expectedDurationMs > 0L -> expectedDurationMs
            else -> return false
        }
        if (referenceDurationMs < MIN_DURATION_FOR_TRUNCATED_EOF_CHECK_MS) return false
        val clampedPos = endedPositionMs.coerceAtLeast(0L)
        val remainingMs = referenceDurationMs - clampedPos
        return remainingMs >= MIN_REMAINING_FOR_TRUNCATED_EOF_MS &&
            clampedPos < (referenceDurationMs.toDouble() * TRUNCATED_EOF_COMPLETION_RATIO_THRESHOLD).toLong()
    }

    /**
     * Pure helper inspecting a local/cached audio file's leading header bytes and total file size
     * against [expectedDurationMs] to identify VIP trial clips or truncated files.
     */
    fun isSuspectedPreviewAudioFile(
        headerBytes: ByteArray,
        fileSizeBytes: Long,
        expectedDurationMs: Long
    ): Boolean {
        val totalBytes = fileSizeBytes.takeIf { it > 0L }
        val inspection = inspectAudioHeader(headerBytes, totalBytes)
        return isSuspectedPreviewProbeResult(
            expectedDurationMs = expectedDurationMs,
            totalBytes = totalBytes,
            headerInspection = inspection
        )
    }

    /**
     * File-safe wrapper reading at most [STREAM_PROBE_RANGE_BYTES] bytes from [file] on disk
     * to check whether an offline download or cached file is a suspected preview clip.
     */
    fun isSuspectedPreviewLocalFile(
        file: File,
        expectedDurationMs: Long
    ): Boolean {
        if (expectedDurationMs < MIN_EXPECTED_DURATION_FOR_PREVIEW_CHECK_MS || !file.isFile) {
            return false
        }
        val fileSize = runCatching { file.length() }.getOrDefault(0L)
        if (fileSize <= 0L) return false
        val headerBytes = readLeadingFileHeaderBytes(file, fileSize) ?: return false
        return isSuspectedPreviewAudioFile(headerBytes, fileSize, expectedDurationMs)
    }

    /**
     * Combined local-file self-heal check catching both >=90s VIP trial clips and <=15s voice-notice
     * / error audio stubs on >=15s tracks.
     */
    fun isSuspectedPreviewOrNoticeLocalFile(
        file: File,
        expectedDurationMs: Long
    ): Boolean {
        if (expectedDurationMs < MIN_EXPECTED_DURATION_FOR_NOTICE_STUB_CHECK_MS || !file.isFile) {
            return false
        }
        val fileSize = runCatching { file.length() }.getOrDefault(0L)
        if (fileSize <= 0L) return false
        val headerBytes = readLeadingFileHeaderBytes(file, fileSize) ?: return false
        val totalBytes = fileSize.takeIf { it > 0L }
        val inspection = inspectAudioHeader(headerBytes, totalBytes)
        return isSuspectedPreviewOrNoticeProbeResult(
            expectedDurationMs = expectedDurationMs,
            totalBytes = totalBytes,
            headerInspection = inspection
        )
    }

    private fun readLeadingFileHeaderBytes(file: File, fileSize: Long): ByteArray? =
        runCatching {
            val maxRead = minOf(fileSize, STREAM_PROBE_RANGE_BYTES.toLong()).toInt()
            val buf = ByteArray(maxRead)
            file.inputStream().use { input ->
                var offset = 0
                while (offset < maxRead) {
                    val read = input.read(buf, offset, maxRead - offset)
                    if (read <= 0) break
                    offset += read
                }
                if (offset == maxRead) buf else buf.copyOf(offset)
            }
        }.getOrNull()?.takeIf { it.isNotEmpty() }
}
