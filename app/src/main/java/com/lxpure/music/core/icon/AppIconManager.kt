package com.lxpure.music.core.icon

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.annotation.DrawableRes
import com.lxpure.music.R
import com.lxpure.music.domain.model.AppIconTier
import java.util.concurrent.atomic.AtomicReference

/**
 * Safely switches Android launcher `<activity-alias>` components for dynamic app icons.
 *
 * Key safety invariants:
 * 1. `.MainActivity` is NEVER disabled; only `<activity-alias>` launcher entries are toggled.
 * 2. Strict idempotency: no-op when the target alias is already the sole enabled launcher alias.
 * 3. Target alias is always enabled BEFORE disabling other aliases so 0-icon states never happen.
 * 4. Automatic background updates can be staged via [stageAutoTier] and flushed only when the
 *    activity moves to background without active playback so OEM ROMs never interrupt audio.
 */
class AppIconManager(private val appContext: Context) {
    private val pendingAutoTier = AtomicReference<AppIconTier?>(null)

    fun currentAppliedTier(): AppIconTier {
        val pm = appContext.packageManager
        for (tier in AppIconTier.entries) {
            val state = runCatching {
                pm.getComponentEnabledSetting(componentNameFor(tier))
            }.getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
            if (state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                return tier
            }
        }
        return AppIconTier.DEFAULT
    }

    /**
     * Stages an automatic icon change to be applied safely when the UI goes to background
     * and audio playback is idle.
     */
    fun stageAutoTier(target: AppIconTier) {
        if (currentAppliedTier() == target) {
            pendingAutoTier.set(null)
        } else {
            pendingAutoTier.set(target)
        }
    }

    /**
     * Flushes a previously staged automatic icon change if safe (i.e. not currently playing).
     */
    fun flushStagedTierIfSafe(isPlaying: Boolean): Boolean {
        if (isPlaying) return false
        val target = pendingAutoTier.getAndSet(null) ?: return false
        return applyTierNow(target)
    }

    /**
     * Applies [target] immediately. Used for explicit user selection in Settings.
     * Returns `true` if the launcher alias changed or already matched cleanly.
     */
    fun applyTierNow(target: AppIconTier): Boolean {
        pendingAutoTier.set(null)
        val pm = appContext.packageManager
        if (isAlreadyExclusiveTarget(pm, target)) {
            return true
        }
        return runCatching {
            // Enable target FIRST so launcher always sees at least one active MAIN/LAUNCHER alias
            pm.setComponentEnabledSetting(
                componentNameFor(target),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )
            for (other in AppIconTier.entries) {
                if (other == target) continue
                val otherComp = componentNameFor(other)
                val otherState = pm.getComponentEnabledSetting(otherComp)
                val shouldDisable = otherState != PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                if (shouldDisable) {
                    pm.setComponentEnabledSetting(
                        otherComp,
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP
                    )
                }
            }
            true
        }.onFailure { err ->
            runCatching { Log.w(TAG, "Failed switching launcher alias to ${target.id}", err) }
        }.getOrDefault(false)
    }

    private fun isAlreadyExclusiveTarget(pm: PackageManager, target: AppIconTier): Boolean {
        for (tier in AppIconTier.entries) {
            val state = runCatching {
                pm.getComponentEnabledSetting(componentNameFor(tier))
            }.getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
            val isEnabled = when (state) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> tier == AppIconTier.DEFAULT
                else -> false
            }
            if (tier == target && !isEnabled) return false
            if (tier != target && isEnabled) return false
        }
        return true
    }

    private fun componentNameFor(tier: AppIconTier): ComponentName {
        val aliasClassName = when (tier) {
            AppIconTier.DEFAULT -> "$BASE_PACKAGE.LauncherDefault"
            AppIconTier.AURORA -> "$BASE_PACKAGE.LauncherAurora"
            AppIconTier.NEBULA -> "$BASE_PACKAGE.LauncherNebula"
            AppIconTier.EMBER -> "$BASE_PACKAGE.LauncherEmber"
            AppIconTier.GILDED -> "$BASE_PACKAGE.LauncherGilded"
            AppIconTier.FROST -> "$BASE_PACKAGE.LauncherFrost"
        }
        return ComponentName(appContext.packageName, aliasClassName)
    }

    companion object {
        private const val TAG = "AppIconManager"
        private const val BASE_PACKAGE = "com.lxpure.music"

        @DrawableRes
        fun previewDrawableRes(tier: AppIconTier): Int = when (tier) {
            AppIconTier.DEFAULT -> R.drawable.ic_app_preview_default
            AppIconTier.AURORA -> R.drawable.ic_app_preview_aurora
            AppIconTier.NEBULA -> R.drawable.ic_app_preview_nebula
            AppIconTier.EMBER -> R.drawable.ic_app_preview_ember
            AppIconTier.GILDED -> R.drawable.ic_app_preview_gilded
            AppIconTier.FROST -> R.drawable.ic_app_preview_frost
        }
    }
}
