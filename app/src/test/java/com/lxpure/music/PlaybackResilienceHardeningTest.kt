package com.lxpure.music

import android.content.BroadcastReceiver
import android.media.AudioDeviceInfo
import androidx.media3.common.Player
import androidx.media3.session.MediaButtonReceiver
import com.google.common.util.concurrent.ListenableFuture
import com.lxpure.music.core.musicsdk.MusicAggregator
import com.lxpure.music.core.player.AudioHeaderInspection
import com.lxpure.music.core.player.PendingNetworkRecovery
import com.lxpure.music.core.player.PlaybackForwardingPlayer
import com.lxpure.music.core.player.PlaybackRecoveryPolicy
import com.lxpure.music.core.player.PlaybackService
import com.lxpure.music.core.player.PlayerController
import com.lxpure.music.core.player.ProbeAudioContainer
import com.lxpure.music.core.userapi.UserApiManager
import com.lxpure.music.domain.model.AudioQuality
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import com.lxpure.music.domain.model.UserApiRuntimeStatus
import com.lxpure.music.domain.model.UserApiSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Pure JVM unit tests for Android playback-interruption hardening:
 * - Item 1a: Enlarged anti-jitter ExoPlayer buffer constants (keeping 700ms fast start)
 * - Item 1b: 15s buffering stall watchdog gating policy
 * - Item 1c: Weak-network 2-minute pending auto-resume arming & trigger boundaries
 * - Item 2: FGS handoff guard (`isAwaitingPlaybackStart` & deadline boundary)
 * - Item 3: `MediaButtonReceiver` manifest wiring, `requestPlaybackResumption` contract,
 *           and `PlaybackForwardingPlayer` play/prepare delegation without double reload.
 */
class PlaybackResilienceHardeningTest {

    // =========================================================================
    // Item 1a: Anti-jitter buffer window constants
    // =========================================================================

    @Test
    fun playbackServiceBufferConstantsPreserveFastStartAndEnlargeAntiJitterWindow() {
        assertEquals(700, PlaybackService.BUFFER_FOR_PLAYBACK_MS)
        assertEquals(30_000, PlaybackService.MIN_BUFFER_MS)
        assertEquals(90_000, PlaybackService.MAX_BUFFER_MS)
        assertEquals(3_000, PlaybackService.BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS)
        assertEquals(20 * 1024 * 1024, PlaybackService.TARGET_BUFFER_BYTES)
        assertTrue(PlaybackService.MIN_BUFFER_MS >= PlaybackService.BUFFER_FOR_PLAYBACK_MS)
        assertTrue(PlaybackService.MIN_BUFFER_MS >= PlaybackService.BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS)
        assertTrue(PlaybackService.MAX_BUFFER_MS >= PlaybackService.MIN_BUFFER_MS)
    }

    // =========================================================================
    // Item 1b: Buffering stall watchdog gating
    // =========================================================================

    @Test
    fun bufferingWatchdogArmsOnlyForActiveUnsuppressedRemoteBufferingStreams() {
        assertEquals(15_000L, PlaybackRecoveryPolicy.BUFFERING_STALL_WATCHDOG_MS)

        // Baseline: remote non-cached track actively buffering with playWhenReady=true and no suppression -> true
        assertTrue(
            PlaybackRecoveryPolicy.shouldArmBufferingWatchdog(
                isRemoteTrack = true,
                isOfflineCached = false,
                isAwaitingMediaLoad = false,
                isRecoveringError = false,
                isErrorRecoverySuppressed = false,
                playWhenReady = true,
                playbackState = Player.STATE_BUFFERING,
                isPlaying = false,
                playbackSuppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_NONE
            )
        )

        // Transient audio focus loss or unsuitable audio output suppression -> must NOT arm
        assertFalse(
            PlaybackRecoveryPolicy.shouldArmBufferingWatchdog(
                isRemoteTrack = true,
                isOfflineCached = false,
                isAwaitingMediaLoad = false,
                isRecoveringError = false,
                isErrorRecoverySuppressed = false,
                playWhenReady = true,
                playbackState = Player.STATE_BUFFERING,
                isPlaying = false,
                playbackSuppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
            )
        )
        assertFalse(
            PlaybackRecoveryPolicy.shouldArmBufferingWatchdog(
                isRemoteTrack = true,
                isOfflineCached = false,
                isAwaitingMediaLoad = false,
                isRecoveringError = false,
                isErrorRecoverySuppressed = false,
                playWhenReady = true,
                playbackState = Player.STATE_BUFFERING,
                isPlaying = false,
                playbackSuppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT
            )
        )

        // Local track -> false
        assertFalse(
            PlaybackRecoveryPolicy.shouldArmBufferingWatchdog(
                isRemoteTrack = false,
                isOfflineCached = false,
                isAwaitingMediaLoad = false,
                isRecoveringError = false,
                isErrorRecoverySuppressed = false,
                playWhenReady = true,
                playbackState = Player.STATE_BUFFERING,
                isPlaying = false,
                playbackSuppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_NONE
            )
        )

        // Offline cached file -> false
        assertFalse(
            PlaybackRecoveryPolicy.shouldArmBufferingWatchdog(
                isRemoteTrack = true,
                isOfflineCached = true,
                isAwaitingMediaLoad = false,
                isRecoveringError = false,
                isErrorRecoverySuppressed = false,
                playWhenReady = true,
                playbackState = Player.STATE_BUFFERING,
                isPlaying = false,
                playbackSuppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_NONE
            )
        )

        // Paused (playWhenReady = false) -> false
        assertFalse(
            PlaybackRecoveryPolicy.shouldArmBufferingWatchdog(
                isRemoteTrack = true,
                isOfflineCached = false,
                isAwaitingMediaLoad = false,
                isRecoveringError = false,
                isErrorRecoverySuppressed = false,
                playWhenReady = false,
                playbackState = Player.STATE_BUFFERING,
                isPlaying = false,
                playbackSuppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_NONE
            )
        )

        // Already playing -> false
        assertFalse(
            PlaybackRecoveryPolicy.shouldArmBufferingWatchdog(
                isRemoteTrack = true,
                isOfflineCached = false,
                isAwaitingMediaLoad = false,
                isRecoveringError = false,
                isErrorRecoverySuppressed = false,
                playWhenReady = true,
                playbackState = Player.STATE_BUFFERING,
                isPlaying = true,
                playbackSuppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_NONE
            )
        )

        // Non-buffering states (READY, IDLE, ENDED) -> false
        for (state in listOf(Player.STATE_READY, Player.STATE_IDLE, Player.STATE_ENDED)) {
            assertFalse(
                "State $state must not arm watchdog",
                PlaybackRecoveryPolicy.shouldArmBufferingWatchdog(
                    isRemoteTrack = true,
                    isOfflineCached = false,
                    isAwaitingMediaLoad = false,
                    isRecoveringError = false,
                    isErrorRecoverySuppressed = false,
                    playWhenReady = true,
                    playbackState = state,
                    isPlaying = false,
                    playbackSuppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_NONE
                )
            )
        }

        // Awaiting media load / recovering error / error recovery suppressed -> false
        assertFalse(
            PlaybackRecoveryPolicy.shouldArmBufferingWatchdog(
                isRemoteTrack = true,
                isOfflineCached = false,
                isAwaitingMediaLoad = true,
                isRecoveringError = false,
                isErrorRecoverySuppressed = false,
                playWhenReady = true,
                playbackState = Player.STATE_BUFFERING,
                isPlaying = false,
                playbackSuppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_NONE
            )
        )
        assertFalse(
            PlaybackRecoveryPolicy.shouldArmBufferingWatchdog(
                isRemoteTrack = true,
                isOfflineCached = false,
                isAwaitingMediaLoad = false,
                isRecoveringError = true,
                isErrorRecoverySuppressed = false,
                playWhenReady = true,
                playbackState = Player.STATE_BUFFERING,
                isPlaying = false,
                playbackSuppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_NONE
            )
        )
        assertFalse(
            PlaybackRecoveryPolicy.shouldArmBufferingWatchdog(
                isRemoteTrack = true,
                isOfflineCached = false,
                isAwaitingMediaLoad = false,
                isRecoveringError = false,
                isErrorRecoverySuppressed = true,
                playWhenReady = true,
                playbackState = Player.STATE_BUFFERING,
                isPlaying = false,
                playbackSuppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_NONE
            )
        )
    }

    // =========================================================================
    // Item 1c: Weak-network pending auto-resume arming & trigger policy
    // =========================================================================

    @Test
    fun shouldArmNetworkAutoResumeRequiresOfflineRemoteTrackWithReadySourceAndNoUserOverride() {
        // Offline remote track with ready source, not paused/suppressed, not manual alt-source switch -> true
        assertTrue(
            PlaybackRecoveryPolicy.shouldArmNetworkAutoResume(
                isLocalTrack = false,
                hasReadySource = true,
                isNetworkConnected = false,
                isUserPausedOrSuppressed = false,
                preserveExclusions = false
            )
        )

        // Online -> false
        assertFalse(
            PlaybackRecoveryPolicy.shouldArmNetworkAutoResume(
                isLocalTrack = false,
                hasReadySource = true,
                isNetworkConnected = true,
                isUserPausedOrSuppressed = false,
                preserveExclusions = false
            )
        )

        // Local track -> false
        assertFalse(
            PlaybackRecoveryPolicy.shouldArmNetworkAutoResume(
                isLocalTrack = true,
                hasReadySource = true,
                isNetworkConnected = false,
                isUserPausedOrSuppressed = false,
                preserveExclusions = false
            )
        )

        // No ready source -> false
        assertFalse(
            PlaybackRecoveryPolicy.shouldArmNetworkAutoResume(
                isLocalTrack = false,
                hasReadySource = false,
                isNetworkConnected = false,
                isUserPausedOrSuppressed = false,
                preserveExclusions = false
            )
        )

        // User paused or suppressed -> false
        assertFalse(
            PlaybackRecoveryPolicy.shouldArmNetworkAutoResume(
                isLocalTrack = false,
                hasReadySource = true,
                isNetworkConnected = false,
                isUserPausedOrSuppressed = true,
                preserveExclusions = false
            )
        )

        // Manual alternate source switch (preserveExclusions = true) -> false
        assertFalse(
            PlaybackRecoveryPolicy.shouldArmNetworkAutoResume(
                isLocalTrack = false,
                hasReadySource = true,
                isNetworkConnected = false,
                isUserPausedOrSuppressed = false,
                preserveExclusions = true
            )
        )
    }

    @Test
    fun shouldTriggerNetworkAutoResumeEnforcesTwoMinuteWindowAndLiveStateGuards() {
        assertEquals(120_000L, PlaybackRecoveryPolicy.NETWORK_AUTO_RESUME_WINDOW_MS)
        val armedAt = 500_000L
        val pending = PendingNetworkRecovery(
            trackId = "wy_2026",
            queueIndex = 3,
            resumePositionMs = 42_500L,
            armedAtMs = armedAt
        )

        // Within 2-minute window -> true
        assertTrue(
            PlaybackRecoveryPolicy.shouldTriggerNetworkAutoResume(
                pending = pending,
                isNetworkConnected = true,
                currentTrackId = "wy_2026",
                isPlaying = false,
                isBuffering = false,
                isTransitioningOrRecovering = false,
                nowMs = armedAt + 30_000L
            )
        )

        // Exact 120_000ms boundary -> true
        assertTrue(
            PlaybackRecoveryPolicy.shouldTriggerNetworkAutoResume(
                pending = pending,
                isNetworkConnected = true,
                currentTrackId = "wy_2026",
                isPlaying = false,
                isBuffering = false,
                isTransitioningOrRecovering = false,
                nowMs = armedAt + 120_000L
            )
        )

        // 120_001ms (expired) -> false
        assertFalse(
            PlaybackRecoveryPolicy.shouldTriggerNetworkAutoResume(
                pending = pending,
                isNetworkConnected = true,
                currentTrackId = "wy_2026",
                isPlaying = false,
                isBuffering = false,
                isTransitioningOrRecovering = false,
                nowMs = armedAt + 120_001L
            )
        )

        // Clock skew (nowMs < armedAtMs) -> false
        assertFalse(
            PlaybackRecoveryPolicy.shouldTriggerNetworkAutoResume(
                pending = pending,
                isNetworkConnected = true,
                currentTrackId = "wy_2026",
                isPlaying = false,
                isBuffering = false,
                isTransitioningOrRecovering = false,
                nowMs = armedAt - 1L
            )
        )

        // Track switched or null -> false
        assertFalse(
            PlaybackRecoveryPolicy.shouldTriggerNetworkAutoResume(
                pending = pending,
                isNetworkConnected = true,
                currentTrackId = "tx_9999",
                isPlaying = false,
                isBuffering = false,
                isTransitioningOrRecovering = false,
                nowMs = armedAt + 5_000L
            )
        )
        assertFalse(
            PlaybackRecoveryPolicy.shouldTriggerNetworkAutoResume(
                pending = pending,
                isNetworkConnected = true,
                currentTrackId = null,
                isPlaying = false,
                isBuffering = false,
                isTransitioningOrRecovering = false,
                nowMs = armedAt + 5_000L
            )
        )

        // Already playing / buffering / transitioning -> false
        assertFalse(
            PlaybackRecoveryPolicy.shouldTriggerNetworkAutoResume(
                pending = pending,
                isNetworkConnected = true,
                currentTrackId = "wy_2026",
                isPlaying = true,
                isBuffering = false,
                isTransitioningOrRecovering = false,
                nowMs = armedAt + 5_000L
            )
        )
        assertFalse(
            PlaybackRecoveryPolicy.shouldTriggerNetworkAutoResume(
                pending = pending,
                isNetworkConnected = true,
                currentTrackId = "wy_2026",
                isPlaying = false,
                isBuffering = true,
                isTransitioningOrRecovering = false,
                nowMs = armedAt + 5_000L
            )
        )
        assertFalse(
            PlaybackRecoveryPolicy.shouldTriggerNetworkAutoResume(
                pending = pending,
                isNetworkConnected = true,
                currentTrackId = "wy_2026",
                isPlaying = false,
                isBuffering = false,
                isTransitioningOrRecovering = true,
                nowMs = armedAt + 5_000L
            )
        )

        // Still offline -> false
        assertFalse(
            PlaybackRecoveryPolicy.shouldTriggerNetworkAutoResume(
                pending = pending,
                isNetworkConnected = false,
                currentTrackId = "wy_2026",
                isPlaying = false,
                isBuffering = false,
                isTransitioningOrRecovering = false,
                nowMs = armedAt + 5_000L
            )
        )

        // Null pending -> false
        assertFalse(
            PlaybackRecoveryPolicy.shouldTriggerNetworkAutoResume(
                pending = null,
                isNetworkConnected = true,
                currentTrackId = "wy_2026",
                isPlaying = false,
                isBuffering = false,
                isTransitioningOrRecovering = false,
                nowMs = armedAt + 5_000L
            )
        )

        // All sources disabled/removed while offline (hasReadySource = false) -> false
        assertFalse(
            PlaybackRecoveryPolicy.shouldTriggerNetworkAutoResume(
                pending = pending,
                isNetworkConnected = true,
                currentTrackId = "wy_2026",
                isPlaying = false,
                isBuffering = false,
                isTransitioningOrRecovering = false,
                nowMs = armedAt + 5_000L,
                hasReadySource = false
            )
        )
    }

    @Test
    fun externalAudioOutputDeviceClassificationIdentifiesHeadphonesBluetoothAndUsbOnly() {
        val externalTypes = listOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            23, // AudioDeviceInfo.TYPE_HEARING_AID (API 28)
            26, // AudioDeviceInfo.TYPE_BLE_HEADSET (API 31)
            27  // AudioDeviceInfo.TYPE_BLE_SPEAKER (API 31)
        )
        for (type in externalTypes) {
            assertTrue(
                "External audio output device type $type must disarm pending auto-resume on removal",
                PlaybackRecoveryPolicy.isExternalAudioOutputDeviceType(type)
            )
        }

        val internalOrNonExternalTypes = listOf(
            AudioDeviceInfo.TYPE_UNKNOWN,
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_TELEPHONY,
            24, // AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE (API 30)
            -1
        )
        for (type in internalOrNonExternalTypes) {
            assertFalse(
                "Built-in/non-external device type $type must not be classified as external audio output",
                PlaybackRecoveryPolicy.isExternalAudioOutputDeviceType(type)
            )
        }
    }

    // =========================================================================
    // Item 2: FGS handoff guard & deadline boundaries
    // =========================================================================

    @Test
    fun fgsHandoffGuardHoldsForegroundAcrossAsyncIpcAndRespectsDeadlineBoundaries() {
        assertEquals(6_000L, PlaybackRecoveryPolicy.FGS_HANDOFF_TIMEOUT_MS)

        // isFgsHandoffActive boundary checks: 0, negative, before deadline, exact deadline, after deadline
        assertFalse(PlaybackRecoveryPolicy.isFgsHandoffActive(handoffUntilMs = 0L, nowMs = 0L))
        assertFalse(PlaybackRecoveryPolicy.isFgsHandoffActive(handoffUntilMs = 0L, nowMs = 1_000L))
        assertFalse(PlaybackRecoveryPolicy.isFgsHandoffActive(handoffUntilMs = -10L, nowMs = -20L))
        assertTrue(PlaybackRecoveryPolicy.isFgsHandoffActive(handoffUntilMs = 10_000L, nowMs = 9_999L))
        assertFalse(PlaybackRecoveryPolicy.isFgsHandoffActive(handoffUntilMs = 10_000L, nowMs = 10_000L))
        assertFalse(PlaybackRecoveryPolicy.isFgsHandoffActive(handoffUntilMs = 10_000L, nowMs = 10_001L))

        // Holding FGS during async IPC window while playWhenReady=false, not transitioning, STATE_IDLE
        assertTrue(
            PlaybackRecoveryPolicy.shouldHoldForegroundDuringTransition(
                isPlaybackOngoing = true,
                isTransitioningOrRecovering = false,
                playbackState = Player.STATE_IDLE,
                playWhenReady = false,
                willAutoAdvanceOnEnd = false,
                hasPlayerError = false,
                canAutoRecoverFromError = false,
                isAwaitingPlaybackStart = true
            )
        )

        // Releases FGS cleanly on pause/stop once isAwaitingPlaybackStart = false
        assertFalse(
            PlaybackRecoveryPolicy.shouldHoldForegroundDuringTransition(
                isPlaybackOngoing = true,
                isTransitioningOrRecovering = false,
                playbackState = Player.STATE_IDLE,
                playWhenReady = false,
                willAutoAdvanceOnEnd = false,
                hasPlayerError = false,
                canAutoRecoverFromError = false,
                isAwaitingPlaybackStart = false
            )
        )
        assertFalse(
            PlaybackRecoveryPolicy.shouldHoldForegroundDuringTransition(
                isPlaybackOngoing = true,
                isTransitioningOrRecovering = false,
                playbackState = Player.STATE_READY,
                playWhenReady = false,
                willAutoAdvanceOnEnd = true,
                hasPlayerError = false,
                canAutoRecoverFromError = false,
                isAwaitingPlaybackStart = false
            )
        )

        // Never holds when isPlaybackOngoing = false
        assertFalse(
            PlaybackRecoveryPolicy.shouldHoldForegroundDuringTransition(
                isPlaybackOngoing = false,
                isTransitioningOrRecovering = false,
                playbackState = Player.STATE_IDLE,
                playWhenReady = false,
                willAutoAdvanceOnEnd = true,
                hasPlayerError = false,
                canAutoRecoverFromError = true,
                isAwaitingPlaybackStart = true
            )
        )

        // Explicit STATE_ENDED at sequential queue end (willAutoAdvanceOnEnd=false, isAwaitingPlaybackStart=false) -> false
        assertFalse(
            PlaybackRecoveryPolicy.shouldHoldForegroundDuringTransition(
                isPlaybackOngoing = true,
                isTransitioningOrRecovering = false,
                playbackState = Player.STATE_ENDED,
                playWhenReady = true,
                willAutoAdvanceOnEnd = false,
                hasPlayerError = false,
                canAutoRecoverFromError = false,
                isAwaitingPlaybackStart = false
            )
        )
    }

    @Test
    fun shouldClearFgsHandoffOnPlayWhenReadyFalseDistinguishesSystemInterruptionsFromSilenceForTransition() {
        assertTrue(
            PlaybackRecoveryPolicy.shouldClearFgsHandoffOnPlayWhenReadyFalse(
                Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY
            )
        )
        assertTrue(
            PlaybackRecoveryPolicy.shouldClearFgsHandoffOnPlayWhenReadyFalse(
                Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS
            )
        )
        assertTrue(
            PlaybackRecoveryPolicy.shouldClearFgsHandoffOnPlayWhenReadyFalse(
                Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE
            )
        )
        // Must return false for USER_REQUEST so PlaybackService.silenceForTransition() never drops FGS
        assertFalse(
            PlaybackRecoveryPolicy.shouldClearFgsHandoffOnPlayWhenReadyFalse(
                Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
            )
        )
        assertFalse(
            PlaybackRecoveryPolicy.shouldClearFgsHandoffOnPlayWhenReadyFalse(
                Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM
            )
        )
    }

    // =========================================================================
    // Item 3: MediaButtonReceiver, requestPlaybackResumption & ForwardingPlayer
    // =========================================================================

    @Test
    fun playbackForwardingPlayerHandlesResumptionPlayAndReloadWithoutDoubleLoad() {
        val baseCalls = CopyOnWriteArrayList<String>()
        var simulatedState = Player.STATE_IDLE

        val fakeBasePlayer = Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "prepare" -> {
                    baseCalls.add("prepare")
                    simulatedState = Player.STATE_BUFFERING
                    null
                }
                "play" -> {
                    baseCalls.add("play")
                    null
                }
                "pause" -> {
                    baseCalls.add("pause")
                    null
                }
                "seekToDefaultPosition" -> {
                    baseCalls.add("seekToDefaultPosition")
                    null
                }
                "getPlaybackState" -> simulatedState
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> simulatedState
                    java.lang.Long.TYPE -> 0L
                    java.lang.Float.TYPE -> 1f
                    Player.Commands::class.java -> Player.Commands.EMPTY
                    else -> null
                }
            }
        } as Player

        var deferPrepare = false
        var needsReload = false
        var resumeOrReloadCalls = 0
        var externalPlayCalls = 0

        val forwarding = PlaybackForwardingPlayer(
            basePlayer = fakeBasePlayer,
            hasQueue = { true },
            canSkipPrevious = { true },
            canSkipNext = { true },
            shouldDeferPrepareOrSeekToPlay = { deferPrepare },
            needsReloadForCurrentTrack = { needsReload || fakeBasePlayer.playbackState == Player.STATE_IDLE },
            onExternalPlay = { externalPlayCalls++ },
            onResumeOrReload = { resumeOrReloadCalls++ },
            onNext = {},
            onPrevious = {}
        )

        // 1. After onPlaybackResumption returns a prepared MediaItem (deferPrepare=false, needsReload=false),
        // Media3 Util.handlePlayButtonAction calls prepare() -> transitions STATE_IDLE -> STATE_BUFFERING -> play()
        // must invoke basePlayer.play() directly and NEVER trigger onResumeOrReload double-load.
        forwarding.prepare()
        forwarding.play()
        assertEquals(listOf("prepare", "play"), baseCalls)
        assertEquals(1, externalPlayCalls)
        assertEquals(0, resumeOrReloadCalls)

        // 2. When track needs reload (e.g. cold/stopped state with deferPrepare=true, needsReload=true),
        // prepare() & seekToDefaultPosition() are deferred and play() routes cleanly to onResumeOrReload().
        baseCalls.clear()
        deferPrepare = true
        needsReload = true
        forwarding.prepare()
        forwarding.seekToDefaultPosition()
        forwarding.play()
        assertTrue("Deferred prepare/seek/play must not hit basePlayer directly", baseCalls.isEmpty())
        assertEquals(1, resumeOrReloadCalls)
        assertEquals(1, externalPlayCalls)
    }

    @Test
    fun mediaButtonReceiverAndResumptionEntrypointsAreWired() {
        // Verify Media3 MediaButtonReceiver is present on classpath and is a BroadcastReceiver
        assertTrue(BroadcastReceiver::class.java.isAssignableFrom(MediaButtonReceiver::class.java))

        // Verify PlayerController exposes requestPlaybackResumption() returning ListenableFuture
        val resumptionMethod = PlayerController::class.java.getDeclaredMethod("requestPlaybackResumption")
        assertNotNull(resumptionMethod)
        assertEquals(ListenableFuture::class.java, resumptionMethod.returnType)

        // Verify PlayerController exposes isAwaitingPlaybackStart() returning Boolean
        val handoffMethod = PlayerController::class.java.getDeclaredMethod("isAwaitingPlaybackStart")
        assertNotNull(handoffMethod)
        assertEquals(java.lang.Boolean.TYPE, handoffMethod.returnType)

        // Verify AndroidManifest.xml registers MediaButtonReceiver for ACTION_MEDIA_BUTTON
        val manifestFile = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml")
        ).firstOrNull { it.exists() }
        assertNotNull("AndroidManifest.xml must exist in module path", manifestFile)
        val manifestText = manifestFile!!.readText()
        assertTrue(
            "AndroidManifest.xml must declare androidx.media3.session.MediaButtonReceiver",
            manifestText.contains("androidx.media3.session.MediaButtonReceiver")
        )
        assertTrue(
            "AndroidManifest.xml must register android.intent.action.MEDIA_BUTTON intent filter",
            manifestText.contains("android.intent.action.MEDIA_BUTTON")
        )
    }

    // =========================================================================
    // Item 4: Dual-Layer VIP Preview / Truncated Stream Defense
    // =========================================================================

    @Test
    fun parseTotalStreamBytesHandles206ContentRange200ContentLengthAndErrorStatuses() {
        // 206 Partial Content with explicit total byte count
        assertEquals(
            480_640L,
            PlaybackRecoveryPolicy.parseTotalStreamBytes(
                statusCode = 206,
                contentRangeHeader = "bytes 0-127/480640",
                contentLengthHeader = "128"
            )
        )
        assertEquals(
            28_500_000L,
            PlaybackRecoveryPolicy.parseTotalStreamBytes(
                statusCode = 206,
                contentRangeHeader = " bytes 0-127/28500000 ",
                contentLengthHeader = "128"
            )
        )

        // 206 Partial Content with wildcard /* or missing/invalid Content-Range must NEVER fall back to Content-Length
        assertNull(
            PlaybackRecoveryPolicy.parseTotalStreamBytes(
                statusCode = 206,
                contentRangeHeader = "bytes 0-127/*",
                contentLengthHeader = "128"
            )
        )
        assertNull(
            PlaybackRecoveryPolicy.parseTotalStreamBytes(
                statusCode = 206,
                contentRangeHeader = null,
                contentLengthHeader = "128"
            )
        )
        assertNull(
            PlaybackRecoveryPolicy.parseTotalStreamBytes(
                statusCode = 206,
                contentRangeHeader = "bytes 0-127/0",
                contentLengthHeader = "128"
            )
        )
        assertNull(
            PlaybackRecoveryPolicy.parseTotalStreamBytes(
                statusCode = 206,
                contentRangeHeader = "bytes 0-127/notanumber",
                contentLengthHeader = "128"
            )
        )

        // 200 OK with Content-Length vs chunked (missing Content-Length)
        assertEquals(
            4_384_000L,
            PlaybackRecoveryPolicy.parseTotalStreamBytes(
                statusCode = 200,
                contentRangeHeader = null,
                contentLengthHeader = " 4384000 "
            )
        )
        assertNull(
            PlaybackRecoveryPolicy.parseTotalStreamBytes(
                statusCode = 200,
                contentRangeHeader = null,
                contentLengthHeader = null
            )
        )
        assertNull(
            PlaybackRecoveryPolicy.parseTotalStreamBytes(
                statusCode = 200,
                contentRangeHeader = null,
                contentLengthHeader = "0"
            )
        )

        // Non-200/206 status codes return null
        assertNull(
            PlaybackRecoveryPolicy.parseTotalStreamBytes(
                statusCode = 404,
                contentRangeHeader = "bytes 0-127/480640",
                contentLengthHeader = "480640"
            )
        )
        assertNull(
            PlaybackRecoveryPolicy.parseTotalStreamBytes(
                statusCode = 500,
                contentRangeHeader = null,
                contentLengthHeader = "1024"
            )
        )
    }

    @Test
    fun isSuspectedPreviewByByteSizeDistinguishesVipTrialClipsFromFullTracks() {
        assertEquals(90_000L, PlaybackRecoveryPolicy.MIN_EXPECTED_DURATION_FOR_PREVIEW_CHECK_MS)
        assertEquals(5_500L, PlaybackRecoveryPolicy.MIN_STREAM_BYTES_PER_SECOND_FLOOR)

        // 30s 128k MP3 (~480 KB) returned for 273.96s 《情非得已》 -> suspected preview
        assertTrue(
            PlaybackRecoveryPolicy.isSuspectedPreviewByByteSize(
                expectedDurationMs = 273_960L,
                totalBytes = 480_640L
            )
        )
        // 60s 128k MP3 (~960 KB) returned for 240s song -> suspected preview (min = 240 * 5_500 = 1_320_000)
        assertTrue(
            PlaybackRecoveryPolicy.isSuspectedPreviewByByteSize(
                expectedDurationMs = 240_000L,
                totalBytes = 960_000L
            )
        )

        // Real 64k AAC for 240s (~1.92 MB) -> NOT preview
        assertFalse(
            PlaybackRecoveryPolicy.isSuspectedPreviewByByteSize(
                expectedDurationMs = 240_000L,
                totalBytes = 1_920_000L
            )
        )
        // Real 128k MP3 for 273.96s (~4.38 MB) -> NOT preview
        assertFalse(
            PlaybackRecoveryPolicy.isSuspectedPreviewByByteSize(
                expectedDurationMs = 273_960L,
                totalBytes = 4_384_000L
            )
        )
        // Real short 45s song (< 90s threshold) -> NOT preview
        assertFalse(
            PlaybackRecoveryPolicy.isSuspectedPreviewByByteSize(
                expectedDurationMs = 45_000L,
                totalBytes = 480_640L
            )
        )
        // Exact boundary checks: 90s floor (90 * 5_500 = 495_000 bytes) and 89_999ms duration floor
        assertTrue(
            PlaybackRecoveryPolicy.isSuspectedPreviewByByteSize(
                expectedDurationMs = 90_000L,
                totalBytes = 494_999L
            )
        )
        assertFalse(
            PlaybackRecoveryPolicy.isSuspectedPreviewByByteSize(
                expectedDurationMs = 90_000L,
                totalBytes = 495_000L
            )
        )
        assertFalse(
            PlaybackRecoveryPolicy.isSuspectedPreviewByByteSize(
                expectedDurationMs = 89_999L,
                totalBytes = 480_640L
            )
        )
        // Unknown expected duration (0ms) -> NOT preview
        assertFalse(
            PlaybackRecoveryPolicy.isSuspectedPreviewByByteSize(
                expectedDurationMs = 0L,
                totalBytes = 480_640L
            )
        )
        // Unknown totalBytes (null or <= 0) -> NOT preview
        assertFalse(
            PlaybackRecoveryPolicy.isSuspectedPreviewByByteSize(
                expectedDurationMs = 273_960L,
                totalBytes = null
            )
        )
        assertFalse(
            PlaybackRecoveryPolicy.isSuspectedPreviewByByteSize(
                expectedDurationMs = 273_960L,
                totalBytes = 0L
            )
        )
    }

    @Test
    fun isSuspectedPreviewOrTruncatedDurationAppliesDurationRatioAndExclusions() {
        assertEquals(75_000L, PlaybackRecoveryPolicy.MAX_PREVIEW_ACTUAL_DURATION_MS)
        assertEquals(0.55, PlaybackRecoveryPolicy.PREVIEW_DURATION_RATIO_THRESHOLD, 1e-9)

        // 30.04s VIP clip vs 273.96s 《情非得已》 -> true
        assertTrue(
            PlaybackRecoveryPolicy.isSuspectedPreviewOrTruncatedDuration(
                expectedDurationMs = 273_960L,
                actualDurationMs = 30_040L,
                isLocalOrOfflineTrack = false
            )
        )
        // 60s preview vs 240s -> true
        assertTrue(
            PlaybackRecoveryPolicy.isSuspectedPreviewOrTruncatedDuration(
                expectedDurationMs = 240_000L,
                actualDurationMs = 60_000L,
                isLocalOrOfflineTrack = false
            )
        )
        // 45s preview vs 180s -> true
        assertTrue(
            PlaybackRecoveryPolicy.isSuspectedPreviewOrTruncatedDuration(
                expectedDurationMs = 180_000L,
                actualDurationMs = 45_000L,
                isLocalOrOfflineTrack = false
            )
        )

        // 195s live/radio edit vs 270s (> 75s cap) -> false
        assertFalse(
            PlaybackRecoveryPolicy.isSuspectedPreviewOrTruncatedDuration(
                expectedDurationMs = 270_000L,
                actualDurationMs = 195_000L,
                isLocalOrOfflineTrack = false
            )
        )
        // 65s vs 100s (65% >= 55% threshold) -> false
        assertFalse(
            PlaybackRecoveryPolicy.isSuspectedPreviewOrTruncatedDuration(
                expectedDurationMs = 100_000L,
                actualDurationMs = 65_000L,
                isLocalOrOfflineTrack = false
            )
        )
        // 30s vs 60s short song (< 90s expected floor) -> false
        assertFalse(
            PlaybackRecoveryPolicy.isSuspectedPreviewOrTruncatedDuration(
                expectedDurationMs = 60_000L,
                actualDurationMs = 30_000L,
                isLocalOrOfflineTrack = false
            )
        )
        // Exact boundary checks: 89_999ms expected floor, 75_000ms vs 75_001ms cap, 49_499ms vs 49_500ms ratio at 90s
        assertFalse(
            PlaybackRecoveryPolicy.isSuspectedPreviewOrTruncatedDuration(
                expectedDurationMs = 89_999L,
                actualDurationMs = 30_000L,
                isLocalOrOfflineTrack = false
            )
        )
        assertTrue(
            PlaybackRecoveryPolicy.isSuspectedPreviewOrTruncatedDuration(
                expectedDurationMs = 200_000L,
                actualDurationMs = 75_000L,
                isLocalOrOfflineTrack = false
            )
        )
        assertFalse(
            PlaybackRecoveryPolicy.isSuspectedPreviewOrTruncatedDuration(
                expectedDurationMs = 200_000L,
                actualDurationMs = 75_001L,
                isLocalOrOfflineTrack = false
            )
        )
        assertTrue(
            PlaybackRecoveryPolicy.isSuspectedPreviewOrTruncatedDuration(
                expectedDurationMs = 90_000L,
                actualDurationMs = 49_499L,
                isLocalOrOfflineTrack = false
            )
        )
        assertFalse(
            PlaybackRecoveryPolicy.isSuspectedPreviewOrTruncatedDuration(
                expectedDurationMs = 90_000L,
                actualDurationMs = 49_500L,
                isLocalOrOfflineTrack = false
            )
        )
        // Unknown expected duration (0ms) -> false
        assertFalse(
            PlaybackRecoveryPolicy.isSuspectedPreviewOrTruncatedDuration(
                expectedDurationMs = 0L,
                actualDurationMs = 30_040L,
                isLocalOrOfflineTrack = false
            )
        )
        // Local or offline cached track -> never flagged
        assertFalse(
            PlaybackRecoveryPolicy.isSuspectedPreviewOrTruncatedDuration(
                expectedDurationMs = 273_960L,
                actualDurationMs = 30_040L,
                isLocalOrOfflineTrack = true
            )
        )
    }

    @Test
    fun httpProbeRejectsVipPreviewByContentRangeWhileAcceptingFullWildcardAndShortSongs() = runBlocking {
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
                        val audioSlice = ByteArray(128) { 0x49 }
                        val contentRange = when {
                            requestLine.contains("/preview480k.mp3") -> "bytes 0-127/480640"
                            requestLine.contains("/full28m.flac") -> "bytes 0-127/28500000"
                            requestLine.contains("/wildcard.mp3") -> "bytes 0-127/*"
                            else -> "bytes 0-127/480640"
                        }
                        val headers = "HTTP/1.1 206 Partial Content\r\n" +
                            "Content-Type: audio/mpeg\r\n" +
                            "Content-Range: $contentRange\r\n" +
                            "Content-Length: ${audioSlice.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        val out = s.getOutputStream()
                        out.write(headers.toByteArray())
                        out.write(audioSlice)
                        out.flush()
                    }
                }
            }
        }

        val probeClient = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .build()

        try {
            val baseUrl = "http://127.0.0.1:${server.localPort}"

            // 1. 206 + Content-Range: bytes 0-127/480640 for 273.96s song -> rejected
            assertFalse(
                "30s VIP trial clip (480640 bytes) must be rejected for 273.96s song",
                UserApiManager.verifyPlayableAudioUrlWithClient(
                    client = probeClient,
                    url = "$baseUrl/preview480k.mp3",
                    expectedDurationMs = 273_960L
                )
            )

            // 2. 206 + Content-Range: bytes 0-127/28500000 for 273.96s song -> accepted
            assertTrue(
                "Full FLAC stream (28.5 MB) must be accepted for 273.96s song",
                UserApiManager.verifyPlayableAudioUrlWithClient(
                    client = probeClient,
                    url = "$baseUrl/full28m.flac",
                    expectedDurationMs = 273_960L
                )
            )

            // 3. 206 + Content-Range: bytes 0-127/* for 273.96s song -> accepted (Layer 2 handles runtime)
            assertTrue(
                "Unknown total size (/*) must pass probe cleanly",
                UserApiManager.verifyPlayableAudioUrlWithClient(
                    client = probeClient,
                    url = "$baseUrl/wildcard.mp3",
                    expectedDurationMs = 273_960L
                )
            )

            // 4. 206 + Content-Range: bytes 0-127/480640 for real 45s short song -> accepted
            assertTrue(
                "Real short 45s track must not be rejected as preview",
                UserApiManager.verifyPlayableAudioUrlWithClient(
                    client = probeClient,
                    url = "$baseUrl/preview480k.mp3",
                    expectedDurationMs = 45_000L
                )
            )
        } finally {
            runCatching { server.close() }
            serverThread.join(1_000L)
        }
    }

    @Test
    fun multiSourceRaceRejectsFastVipPreviewFromPriorityZeroAndLetsFullFlacBackupWin() = runBlocking {
        val requestedPaths = CopyOnWriteArrayList<String>()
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
                        val path = requestLine.split(" ").getOrNull(1).orEmpty()
                        requestedPaths.add(path)
                        val audioSlice = ByteArray(128) { 0x49 }
                        val (contentType, contentRange) = if (path == "/full.flac") {
                            "audio/flac" to "bytes 0-127/28500000"
                        } else {
                            "audio/mpeg" to "bytes 0-127/480640"
                        }
                        val headers = "HTTP/1.1 206 Partial Content\r\n" +
                            "Content-Type: $contentType\r\n" +
                            "Content-Range: $contentRange\r\n" +
                            "Content-Length: ${audioSlice.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        val out = s.getOutputStream()
                        out.write(headers.toByteArray())
                        out.write(audioSlice)
                        out.flush()
                    }
                }
            }
        }

        val httpClient = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .build()

        try {
            val baseUrl = "http://127.0.0.1:${server.localPort}"
            val fullTrack = Track(
                id = "wy_273960",
                title = "情非得已",
                artist = "庾澄庆",
                source = MusicSource.WY,
                durationMs = 273_960L
            )
            val priorityZeroPreviewSource = UserApiSource(
                id = "vip_preview_priority0",
                name = "VipPreviewPriority0",
                description = "",
                version = "1.0.0",
                author = "test",
                homepage = "",
                script = "/* vip_preview_priority0 */",
                sourceUrl = null,
                enabled = true,
                priority = 0,
                status = UserApiRuntimeStatus.READY,
                supportedPlatforms = mapOf("wy" to listOf("128k", "320k", "flac"))
            )
            val priorityOneFullSource = UserApiSource(
                id = "full_backup_priority1",
                name = "FullBackupPriority1",
                description = "",
                version = "1.0.0",
                author = "test",
                homepage = "",
                script = "/* full_backup_priority1 */",
                sourceUrl = null,
                enabled = true,
                priority = 1,
                status = UserApiRuntimeStatus.READY,
                supportedPlatforms = mapOf("wy" to listOf("128k", "320k", "flac"))
            )

            val manager = UserApiManager.createForTesting(
                httpClient = httpClient,
                aggregator = MusicAggregator(httpClient),
                sources = listOf(priorityZeroPreviewSource, priorityOneFullSource),
                fetchStreamUrl = { candidate, _ ->
                    if (candidate.source.id == "vip_preview_priority0") {
                        // Fast Priority #0 returns a 30s VIP trial clip immediately
                        Result.success("$baseUrl/preview30s.mp3")
                    } else {
                        // Healthy Priority #1 returns the real 28.5 MB FLAC slightly later
                        delay(80L)
                        Result.success("$baseUrl/full.flac")
                    }
                },
                verifyStreamUrl = null // Exercise real UserApiManager HTTP probe with track.durationMs
            )

            val result = manager.resolveStream(
                track = fullTrack,
                preferredQuality = AudioQuality.FLAC,
                allowCrossPlatformFallback = false
            )
            assertTrue("Expected full backup source to win race, got $result", result.isSuccess)
            val resolved = result.getOrThrow()
            assertEquals("full_backup_priority1", resolved.sourceId)
            assertEquals("FullBackupPriority1", resolved.providerName)
            assertEquals("$baseUrl/full.flac", resolved.url)
            assertEquals(AudioQuality.FLAC, resolved.quality)
            assertTrue(
                "Priority #0 preview URL must have been probed and rejected",
                requestedPaths.contains("/preview30s.mp3")
            )
            assertTrue(
                "Priority #1 full FLAC URL must have been probed and accepted",
                requestedPaths.contains("/full.flac")
            )
        } finally {
            runCatching { server.close() }
            serverThread.join(1_000L)
        }
    }

    // =========================================================================
    // Item 5: Probe-Time FLAC / MP3 Binary Header Precision Inspection
    // =========================================================================

    private fun buildFlacHeader(
        sampleRate: Int,
        totalSamples: Long,
        channels: Int = 2,
        bitsPerSample: Int = 16
    ): ByteArray {
        val out = ByteArray(42)
        out[0] = 'f'.code.toByte()
        out[1] = 'L'.code.toByte()
        out[2] = 'a'.code.toByte()
        out[3] = 'C'.code.toByte()
        out[4] = 0x00 // block type 0 (STREAMINFO)
        out[5] = 0x00
        out[6] = 0x00
        out[7] = 34 // STREAMINFO length = 34 bytes
        out[8] = 0x10
        out[10] = 0x10
        out[18] = ((sampleRate ushr 12) and 0xFF).toByte()
        out[19] = ((sampleRate ushr 4) and 0xFF).toByte()
        out[20] = (
            ((sampleRate and 0x0F) shl 4) or
                (((channels - 1) and 0x07) shl 1) or
                (((bitsPerSample - 1) ushr 4) and 0x01)
            ).toByte()
        out[21] = (
            (((bitsPerSample - 1) and 0x0F) shl 4) or
                ((totalSamples ushr 32) and 0x0FL).toInt()
            ).toByte()
        out[22] = ((totalSamples ushr 24) and 0xFFL).toInt().toByte()
        out[23] = ((totalSamples ushr 16) and 0xFFL).toInt().toByte()
        out[24] = ((totalSamples ushr 8) and 0xFFL).toInt().toByte()
        out[25] = (totalSamples and 0xFFL).toInt().toByte()
        return out
    }

    private fun mpeg1Layer3BitrateIndex(bitrateKbps: Int): Int = when (bitrateKbps) {
        32 -> 1
        40 -> 2
        48 -> 3
        56 -> 4
        64 -> 5
        80 -> 6
        96 -> 7
        112 -> 8
        128 -> 9
        160 -> 10
        192 -> 11
        224 -> 12
        256 -> 13
        320 -> 14
        else -> error("Unsupported test bitrate: $bitrateKbps")
    }

    private fun mpeg1SampleRateIndex(sampleRateHz: Int): Int = when (sampleRateHz) {
        44_100 -> 0
        48_000 -> 1
        32_000 -> 2
        else -> error("Unsupported test sample rate: $sampleRateHz")
    }

    private fun writeMpeg1Layer3FrameHeader(
        buf: ByteArray,
        offset: Int,
        bitrateKbps: Int,
        sampleRateHz: Int,
        isMono: Boolean = false
    ) {
        val brIdx = mpeg1Layer3BitrateIndex(bitrateKbps)
        val srIdx = mpeg1SampleRateIndex(sampleRateHz)
        buf[offset] = 0xFF.toByte()
        buf[offset + 1] = 0xFB.toByte() // MPEG-1, Layer III, no CRC
        buf[offset + 2] = ((brIdx shl 4) or (srIdx shl 2)).toByte()
        buf[offset + 3] = if (isMono) 0xC0.toByte() else 0x00.toByte()
    }

    private fun buildMp3CbrFrames(
        bitrateKbps: Int,
        sampleRateHz: Int = 44_100,
        frameCount: Int = 3,
        isMono: Boolean = false
    ): ByteArray {
        val frameSize = (144 * bitrateKbps * 1_000) / sampleRateHz
        val out = ByteArray(frameSize * frameCount)
        for (idx in 0 until frameCount) {
            writeMpeg1Layer3FrameHeader(out, idx * frameSize, bitrateKbps, sampleRateHz, isMono)
        }
        return out
    }

    private fun buildMp3XingFrame(
        totalFrames: Long,
        bitrateKbps: Int = 128,
        sampleRateHz: Int = 44_100,
        tag: String = "Xing",
        isMono: Boolean = false
    ): ByteArray {
        val frameSize = (144 * bitrateKbps * 1_000) / sampleRateHz
        val out = ByteArray(frameSize)
        writeMpeg1Layer3FrameHeader(out, 0, bitrateKbps, sampleRateHz, isMono)
        val sideInfo = if (isMono) 17 else 32
        val xingPos = 4 + sideInfo
        for (i in 0 until 4) {
            out[xingPos + i] = tag[i].code.toByte()
        }
        // Flags = 0x01 (FRAMES_FLAG)
        out[xingPos + 4] = 0x00
        out[xingPos + 5] = 0x00
        out[xingPos + 6] = 0x00
        out[xingPos + 7] = 0x01
        // Total frames (32-bit big-endian)
        out[xingPos + 8] = ((totalFrames ushr 24) and 0xFFL).toInt().toByte()
        out[xingPos + 9] = ((totalFrames ushr 16) and 0xFFL).toInt().toByte()
        out[xingPos + 10] = ((totalFrames ushr 8) and 0xFFL).toInt().toByte()
        out[xingPos + 11] = (totalFrames and 0xFFL).toInt().toByte()
        return out
    }

    private fun buildMp3VbriFrame(
        totalFrames: Long,
        bitrateKbps: Int = 128,
        sampleRateHz: Int = 44_100
    ): ByteArray {
        val frameSize = (144 * bitrateKbps * 1_000) / sampleRateHz
        val out = ByteArray(frameSize)
        writeMpeg1Layer3FrameHeader(out, 0, bitrateKbps, sampleRateHz, isMono = false)
        val vbriPos = 4 + 32
        out[vbriPos] = 'V'.code.toByte()
        out[vbriPos + 1] = 'B'.code.toByte()
        out[vbriPos + 2] = 'R'.code.toByte()
        out[vbriPos + 3] = 'I'.code.toByte()
        out[vbriPos + 14] = ((totalFrames ushr 24) and 0xFFL).toInt().toByte()
        out[vbriPos + 15] = ((totalFrames ushr 16) and 0xFFL).toInt().toByte()
        out[vbriPos + 16] = ((totalFrames ushr 8) and 0xFFL).toInt().toByte()
        out[vbriPos + 17] = (totalFrames and 0xFFL).toInt().toByte()
        return out
    }

    private fun prependId3v2Tag(
        bodySize: Int,
        payload: ByteArray,
        includeBodyBytes: Boolean = true
    ): ByteArray {
        val header = ByteArray(10)
        header[0] = 'I'.code.toByte()
        header[1] = 'D'.code.toByte()
        header[2] = '3'.code.toByte()
        header[3] = 3 // ID3v2.3
        header[4] = 0
        header[5] = 0
        header[6] = ((bodySize ushr 21) and 0x7F).toByte()
        header[7] = ((bodySize ushr 14) and 0x7F).toByte()
        header[8] = ((bodySize ushr 7) and 0x7F).toByte()
        header[9] = (bodySize and 0x7F).toByte()
        return if (includeBodyBytes) {
            header + ByteArray(bodySize) + payload
        } else {
            val prefix = ByteArray(PlaybackRecoveryPolicy.STREAM_PROBE_RANGE_BYTES) { 0x55 }
            System.arraycopy(header, 0, prefix, 0, header.size)
            prefix
        }
    }

    @Test
    fun binaryHeaderInspectionAccuratelyDetectsFlacAndMp3PreviewsIncludingLargeId3CoverArt() {
        assertEquals(4_096, PlaybackRecoveryPolicy.STREAM_PROBE_RANGE_BYTES)

        // 1. FLAC 30s VIP preview (~3.5 MB) beats the 5.5 KB/s byte floor, yet STREAMINFO rejects it!
        val flac30sHeader = buildFlacHeader(sampleRate = 44_100, totalSamples = 1_323_000L)
        val flac30sTotalBytes = 3_500_000L
        assertFalse(
            "3.5 MB beats naive 5.5 KB/s floor for 274s song, proving header inspection is required",
            PlaybackRecoveryPolicy.isSuspectedPreviewByByteSize(273_960L, flac30sTotalBytes)
        )
        val flac30sInspection = PlaybackRecoveryPolicy.inspectAudioHeader(flac30sHeader, flac30sTotalBytes)
        assertEquals(ProbeAudioContainer.FLAC, flac30sInspection.container)
        assertEquals(30_000L, flac30sInspection.durationMs)
        assertEquals(44_100, flac30sInspection.sampleRateHz)
        assertEquals(0L, flac30sInspection.audioDataOffsetBytes)
        assertTrue(
            PlaybackRecoveryPolicy.isSuspectedPreviewProbeResult(
                expectedDurationMs = 273_960L,
                totalBytes = flac30sTotalBytes,
                headerInspection = flac30sInspection
            )
        )

        // 2. FLAC full song (273,960ms) -> ACCEPTED
        val flacFullHeader = buildFlacHeader(sampleRate = 44_100, totalSamples = 12_081_636L)
        val flacFullInspection = PlaybackRecoveryPolicy.inspectAudioHeader(flacFullHeader, 28_500_000L)
        assertEquals(ProbeAudioContainer.FLAC, flacFullInspection.container)
        assertEquals(273_960L, flacFullInspection.durationMs)
        assertEquals(44_100, flacFullInspection.sampleRateHz)
        assertFalse(
            PlaybackRecoveryPolicy.isSuspectedPreviewProbeResult(
                expectedDurationMs = 273_960L,
                totalBytes = 28_500_000L,
                headerInspection = flacFullInspection
            )
        )

        // 3. MP3 30.04s Xing & Info & VBRI previews even with totalBytes == null (Content-Range: /*) -> REJECTED
        for (tag in listOf("Xing", "Info")) {
            val mp3Xing30s = buildMp3XingFrame(totalFrames = 1_150L, tag = tag)
            val xingInspection = PlaybackRecoveryPolicy.inspectAudioHeader(mp3Xing30s, totalBytes = null)
            assertEquals("Tag $tag must parse as MP3", ProbeAudioContainer.MP3, xingInspection.container)
            assertEquals("Tag $tag must yield 30040ms", 30_040L, xingInspection.durationMs)
            assertEquals(128, xingInspection.bitrateKbps)
            assertEquals(44_100, xingInspection.sampleRateHz)
            assertTrue(
                "Tag $tag 30.04s preview must be rejected even when totalBytes is null",
                PlaybackRecoveryPolicy.isSuspectedPreviewProbeResult(
                    expectedDurationMs = 273_960L,
                    totalBytes = null,
                    headerInspection = xingInspection
                )
            )
        }
        val mp3Vbri30s = buildMp3VbriFrame(totalFrames = 1_150L)
        val vbriInspection = PlaybackRecoveryPolicy.inspectAudioHeader(mp3Vbri30s, totalBytes = null)
        assertEquals(ProbeAudioContainer.MP3, vbriInspection.container)
        assertEquals(30_040L, vbriInspection.durationMs)
        assertTrue(
            PlaybackRecoveryPolicy.isSuspectedPreviewProbeResult(
                expectedDurationMs = 273_960L,
                totalBytes = null,
                headerInspection = vbriInspection
            )
        )

        // 4. MP3 30s 320kbps CBR preview (1.2 MB for 180s song beats 5.5 KB/s floor = 990 KB) -> CBR rejects it!
        val mp3Cbr320 = buildMp3CbrFrames(bitrateKbps = 320, sampleRateHz = 44_100, frameCount = 3)
        val mp3Cbr320TotalBytes = 1_200_000L
        assertFalse(
            "1.2 MB beats 5.5 KB/s byte floor for 180s song, proving CBR header math is required",
            PlaybackRecoveryPolicy.isSuspectedPreviewByByteSize(180_000L, mp3Cbr320TotalBytes)
        )
        val cbr320Inspection = PlaybackRecoveryPolicy.inspectAudioHeader(mp3Cbr320, mp3Cbr320TotalBytes)
        assertEquals(ProbeAudioContainer.MP3, cbr320Inspection.container)
        assertEquals(30_000L, cbr320Inspection.durationMs)
        assertEquals(320, cbr320Inspection.bitrateKbps)
        assertTrue(
            PlaybackRecoveryPolicy.isSuspectedPreviewProbeResult(
                expectedDurationMs = 180_000L,
                totalBytes = mp3Cbr320TotalBytes,
                headerInspection = cbr320Inspection
            )
        )

        // 5. MP3 30s preview hiding behind a 1.2 MB ID3v2 embedded cover JPEG (totalBytes = 1.68 MB) -> REJECTED
        val hugeCoverId3Prefix = prependId3v2Tag(
            bodySize = 1_200_000,
            payload = ByteArray(0),
            includeBodyBytes = false
        )
        val hugeCoverTotalBytes = 1_680_010L // 10 + 1_200_000 cover + 480_000 audio
        assertFalse(
            "1.68 MB total exceeds 5.5 KB/s floor for 274s song before subtracting ID3v2 cover",
            PlaybackRecoveryPolicy.isSuspectedPreviewByByteSize(273_960L, hugeCoverTotalBytes)
        )
        val hugeCoverInspection = PlaybackRecoveryPolicy.inspectAudioHeader(hugeCoverId3Prefix, hugeCoverTotalBytes)
        assertEquals(ProbeAudioContainer.MP3, hugeCoverInspection.container)
        assertNull(hugeCoverInspection.durationMs)
        assertEquals(1_200_010L, hugeCoverInspection.audioDataOffsetBytes)
        assertTrue(
            "After subtracting 1.2 MB ID3v2 cover, remaining 480 KB audio payload must be rejected",
            PlaybackRecoveryPolicy.isSuspectedPreviewProbeResult(
                expectedDurationMs = 273_960L,
                totalBytes = hugeCoverTotalBytes,
                headerInspection = hugeCoverInspection
            )
        )
        // Edge case: corrupted ID3v2 size >= totalBytes leaves 0 effective audio bytes -> REJECTED
        assertTrue(
            PlaybackRecoveryPolicy.isSuspectedPreviewProbeResult(
                expectedDurationMs = 273_960L,
                totalBytes = 1_200_010L,
                headerInspection = hugeCoverInspection
            )
        )

        // 6. Full MP3 songs (249s CBR 128k & 274s Xing) and real short 45s FLAC/MP3 -> ACCEPTED (0 false positives)
        val mp3FullCbr = prependId3v2Tag(bodySize = 128, payload = buildMp3CbrFrames(bitrateKbps = 128))
        val mp3FullCbrTotalBytes = 138L + 3_984_000L // 249s at 128kbps
        val mp3FullCbrInspection = PlaybackRecoveryPolicy.inspectAudioHeader(mp3FullCbr, mp3FullCbrTotalBytes)
        assertEquals(ProbeAudioContainer.MP3, mp3FullCbrInspection.container)
        assertEquals(249_000L, mp3FullCbrInspection.durationMs)
        assertFalse(
            PlaybackRecoveryPolicy.isSuspectedPreviewProbeResult(
                expectedDurationMs = 250_000L,
                totalBytes = mp3FullCbrTotalBytes,
                headerInspection = mp3FullCbrInspection
            )
        )

        val mp3FullXing = buildMp3XingFrame(totalFrames = 10_488L) // ~273,972ms
        val mp3FullXingInspection = PlaybackRecoveryPolicy.inspectAudioHeader(mp3FullXing, totalBytes = null)
        assertEquals(ProbeAudioContainer.MP3, mp3FullXingInspection.container)
        assertEquals(273_972L, mp3FullXingInspection.durationMs)
        assertFalse(
            PlaybackRecoveryPolicy.isSuspectedPreviewProbeResult(
                expectedDurationMs = 273_960L,
                totalBytes = null,
                headerInspection = mp3FullXingInspection
            )
        )

        // Real short 45s FLAC and 45s MP3 -> ACCEPTED
        val shortFlac45s = buildFlacHeader(sampleRate = 44_100, totalSamples = 1_984_500L)
        val shortFlacInspection = PlaybackRecoveryPolicy.inspectAudioHeader(shortFlac45s, 4_200_000L)
        assertEquals(45_000L, shortFlacInspection.durationMs)
        assertFalse(
            PlaybackRecoveryPolicy.isSuspectedPreviewProbeResult(
                expectedDurationMs = 45_000L,
                totalBytes = 4_200_000L,
                headerInspection = shortFlacInspection
            )
        )
        val shortMp345s = buildMp3XingFrame(totalFrames = 1_722L) // ~44,982ms
        val shortMp3Inspection = PlaybackRecoveryPolicy.inspectAudioHeader(shortMp345s, 720_000L)
        assertFalse(
            PlaybackRecoveryPolicy.isSuspectedPreviewProbeResult(
                expectedDurationMs = 45_000L,
                totalBytes = 720_000L,
                headerInspection = shortMp3Inspection
            )
        )

        // Anti-false-sync: random garbage with stray 0xFF 0xFB bytes does not misclassify as MP3
        val straySyncNoise = ByteArray(128) { 0x11 }.apply {
            this[10] = 0xFF.toByte()
            this[11] = 0xFB.toByte()
            this[12] = 0x90.toByte()
            this[13] = 0x00
        }
        val noiseInspection = PlaybackRecoveryPolicy.inspectAudioHeader(straySyncNoise, 4_000_000L)
        assertEquals(AudioHeaderInspection(), noiseInspection)
    }

    @Test
    fun loopbackHttpProbeAndRaceRejectLargeFlacPreviewAndWildcardXingPreviewViaBinaryHeaders() = runBlocking {
        val observedRangeHeaders = CopyOnWriteArrayList<String>()
        val requestedPaths = CopyOnWriteArrayList<String>()

        val flac30sBody = buildFlacHeader(sampleRate = 44_100, totalSamples = 1_323_000L) + ByteArray(512)
        val flacFullBody = buildFlacHeader(sampleRate = 44_100, totalSamples = 12_081_636L) + ByteArray(512)
        val mp3Xing30sBody = buildMp3XingFrame(totalFrames = 1_150L, tag = "Xing") + ByteArray(512)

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
                            if (line.startsWith("Range:", ignoreCase = true)) {
                                observedRangeHeaders.add(line.substringAfter(':').trim())
                            }
                        }
                        val path = requestLine.split(" ").getOrNull(1).orEmpty()
                        requestedPaths.add(path)
                        val (contentType, contentRange, body) = when (path) {
                            "/preview30s.flac" -> Triple(
                                "audio/flac",
                                "bytes 0-${flac30sBody.size - 1}/3500000",
                                flac30sBody
                            )
                            "/preview30s_wildcard_xing.mp3" -> Triple(
                                "audio/mpeg",
                                "bytes 0-${mp3Xing30sBody.size - 1}/*",
                                mp3Xing30sBody
                            )
                            else -> Triple(
                                "audio/flac",
                                "bytes 0-${flacFullBody.size - 1}/28500000",
                                flacFullBody
                            )
                        }
                        val headers = "HTTP/1.1 206 Partial Content\r\n" +
                            "Content-Type: $contentType\r\n" +
                            "Content-Range: $contentRange\r\n" +
                            "Content-Length: ${body.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        val out = s.getOutputStream()
                        out.write(headers.toByteArray())
                        out.write(body)
                        out.flush()
                    }
                }
            }
        }

        val httpClient = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .build()

        try {
            val baseUrl = "http://127.0.0.1:${server.localPort}"
            val fullTrack = Track(
                id = "wy_273960_hdr",
                title = "情非得已",
                artist = "庾澄庆",
                source = MusicSource.WY,
                durationMs = 273_960L
            )

            // Direct probe checks
            assertFalse(
                "3.5 MB 30s FLAC VIP preview must be rejected via STREAMINFO header",
                UserApiManager.verifyPlayableAudioUrlWithClient(
                    client = httpClient,
                    url = "$baseUrl/preview30s.flac",
                    expectedDurationMs = fullTrack.durationMs
                )
            )
            assertFalse(
                "Wildcard Content-Range (/*) 30.04s MP3 Xing preview must be rejected via Xing header",
                UserApiManager.verifyPlayableAudioUrlWithClient(
                    client = httpClient,
                    url = "$baseUrl/preview30s_wildcard_xing.mp3",
                    expectedDurationMs = fullTrack.durationMs
                )
            )
            assertTrue(
                "Full 274s FLAC stream must be accepted via STREAMINFO header",
                UserApiManager.verifyPlayableAudioUrlWithClient(
                    client = httpClient,
                    url = "$baseUrl/full274s.flac",
                    expectedDurationMs = fullTrack.durationMs
                )
            )
            assertTrue(
                "Probe requests must send Range: bytes=0-4095",
                observedRangeHeaders.any { it == "bytes=0-4095" }
            )

            val priorityZeroPreview = UserApiSource(
                id = "vip_preview_priority0",
                name = "VipPreviewPriority0",
                description = "",
                version = "1.0.0",
                author = "test",
                homepage = "",
                script = "/* vip_preview_priority0 */",
                sourceUrl = null,
                enabled = true,
                priority = 0,
                status = UserApiRuntimeStatus.READY,
                supportedPlatforms = mapOf("wy" to listOf("128k", "320k", "flac"))
            )
            val priorityOneFull = UserApiSource(
                id = "full_backup_priority1",
                name = "FullBackupPriority1",
                description = "",
                version = "1.0.0",
                author = "test",
                homepage = "",
                script = "/* full_backup_priority1 */",
                sourceUrl = null,
                enabled = true,
                priority = 1,
                status = UserApiRuntimeStatus.READY,
                supportedPlatforms = mapOf("wy" to listOf("128k", "320k", "flac"))
            )

            // Race 1: Priority #0 serves 3.5 MB 30s FLAC preview; Priority #1 serves full 274s FLAC -> #1 wins!
            requestedPaths.clear()
            val flacRaceManager = UserApiManager.createForTesting(
                httpClient = httpClient,
                aggregator = MusicAggregator(httpClient),
                sources = listOf(priorityZeroPreview, priorityOneFull),
                fetchStreamUrl = { candidate, _ ->
                    if (candidate.source.id == "vip_preview_priority0") {
                        Result.success("$baseUrl/preview30s.flac")
                    } else {
                        delay(80L)
                        Result.success("$baseUrl/full274s.flac")
                    }
                },
                verifyStreamUrl = null
            )
            val flacRaceRes = flacRaceManager.resolveStream(
                track = fullTrack,
                preferredQuality = AudioQuality.FLAC,
                allowCrossPlatformFallback = false
            )
            assertTrue("Expected full backup source to win FLAC header race", flacRaceRes.isSuccess)
            assertEquals("full_backup_priority1", flacRaceRes.getOrThrow().sourceId)
            assertEquals("$baseUrl/full274s.flac", flacRaceRes.getOrThrow().url)
            assertTrue(requestedPaths.contains("/preview30s.flac"))
            assertTrue(requestedPaths.contains("/full274s.flac"))

            // Race 2: Priority #0 serves wildcard-size (/*) 30.04s MP3 Xing preview; Priority #1 serves full FLAC -> #1 wins!
            requestedPaths.clear()
            val xingRaceManager = UserApiManager.createForTesting(
                httpClient = httpClient,
                aggregator = MusicAggregator(httpClient),
                sources = listOf(priorityZeroPreview, priorityOneFull),
                fetchStreamUrl = { candidate, _ ->
                    if (candidate.source.id == "vip_preview_priority0") {
                        Result.success("$baseUrl/preview30s_wildcard_xing.mp3")
                    } else {
                        delay(80L)
                        Result.success("$baseUrl/full274s.flac")
                    }
                },
                verifyStreamUrl = null
            )
            val xingRaceRes = xingRaceManager.resolveStream(
                track = fullTrack,
                preferredQuality = AudioQuality.FLAC,
                allowCrossPlatformFallback = false
            )
            assertTrue("Expected full backup source to win wildcard Xing race", xingRaceRes.isSuccess)
            assertEquals("full_backup_priority1", xingRaceRes.getOrThrow().sourceId)
            assertEquals("$baseUrl/full274s.flac", xingRaceRes.getOrThrow().url)
            assertTrue(requestedPaths.contains("/preview30s_wildcard_xing.mp3"))
            assertTrue(requestedPaths.contains("/full274s.flac"))
        } finally {
            runCatching { server.close() }
            serverThread.join(1_000L)
        }
    }
}
