package com.lxpure.music

import android.content.BroadcastReceiver
import android.media.AudioDeviceInfo
import androidx.media3.common.Player
import androidx.media3.session.MediaButtonReceiver
import com.google.common.util.concurrent.ListenableFuture
import com.lxpure.music.core.player.PendingNetworkRecovery
import com.lxpure.music.core.player.PlaybackForwardingPlayer
import com.lxpure.music.core.player.PlaybackRecoveryPolicy
import com.lxpure.music.core.player.PlaybackService
import com.lxpure.music.core.player.PlayerController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList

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
}
