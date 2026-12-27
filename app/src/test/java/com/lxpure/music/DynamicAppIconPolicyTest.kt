package com.lxpure.music

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.lxpure.music.data.local.SettingsDataStore
import com.lxpure.music.domain.model.AppIconTier
import com.lxpure.music.domain.model.DynamicIconEvaluator
import com.lxpure.music.domain.model.DynamicIconMode
import com.lxpure.music.domain.model.ListeningIconSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.LocalDate

class DynamicAppIconPolicyTest {

    private val today = LocalDate.of(2026, 12, 27)

    private fun consecutiveDaysEndingAt(endDay: LocalDate, count: Int): Set<String> =
        (0 until count).map { endDay.minusDays(it.toLong()).toString() }.toSet()

    @Test
    fun freshUser_hasDefaultIconAndNoDormantFrost() {
        val status = DynamicIconEvaluator.evaluateForDate(
            summary = ListeningIconSummary(),
            mode = DynamicIconMode.AUTO,
            frostDormancyEnabled = true,
            manualTier = AppIconTier.DEFAULT,
            today = today
        )

        assertEquals(AppIconTier.DEFAULT, status.activeTier)
        assertEquals(AppIconTier.DEFAULT, status.highestEarnedTier)
        assertEquals(AppIconTier.AURORA, status.nextTier)
        assertEquals(0, status.currentStreakDays)
        assertEquals(0, status.longestStreakDays)
        assertNull(status.daysSinceLastListen)
        assertFalse(status.isDormantFrost)
        assertEquals(setOf(AppIconTier.DEFAULT, AppIconTier.FROST), status.unlockedTiers)
    }

    @Test
    fun progressionByStreakDays_unlocksEveryTierAtExactBoundaries() {
        // 2 days -> still DEFAULT
        val d2 = DynamicIconEvaluator.evaluateForDate(
            summary = ListeningIconSummary(60_000L, consecutiveDaysEndingAt(today, 2)),
            mode = DynamicIconMode.AUTO,
            frostDormancyEnabled = true,
            manualTier = AppIconTier.DEFAULT,
            today = today
        )
        assertEquals(AppIconTier.DEFAULT, d2.activeTier)
        assertEquals(2, d2.currentStreakDays)

        // 3 days -> AURORA
        val d3 = DynamicIconEvaluator.evaluateForDate(
            summary = ListeningIconSummary(60_000L, consecutiveDaysEndingAt(today, 3)),
            mode = DynamicIconMode.AUTO,
            frostDormancyEnabled = true,
            manualTier = AppIconTier.DEFAULT,
            today = today
        )
        assertEquals(AppIconTier.AURORA, d3.activeTier)
        assertEquals(AppIconTier.NEBULA, d3.nextTier)

        // 7 days -> NEBULA
        val d7 = DynamicIconEvaluator.evaluateForDate(
            summary = ListeningIconSummary(60_000L, consecutiveDaysEndingAt(today, 7)),
            mode = DynamicIconMode.AUTO,
            frostDormancyEnabled = true,
            manualTier = AppIconTier.DEFAULT,
            today = today
        )
        assertEquals(AppIconTier.NEBULA, d7.activeTier)
        assertEquals(AppIconTier.EMBER, d7.nextTier)

        // 15 days -> EMBER
        val d15 = DynamicIconEvaluator.evaluateForDate(
            summary = ListeningIconSummary(60_000L, consecutiveDaysEndingAt(today, 15)),
            mode = DynamicIconMode.AUTO,
            frostDormancyEnabled = true,
            manualTier = AppIconTier.DEFAULT,
            today = today
        )
        assertEquals(AppIconTier.EMBER, d15.activeTier)
        assertEquals(AppIconTier.GILDED, d15.nextTier)

        // 30 days -> GILDED (max tier)
        val d30 = DynamicIconEvaluator.evaluateForDate(
            summary = ListeningIconSummary(60_000L, consecutiveDaysEndingAt(today, 30)),
            mode = DynamicIconMode.AUTO,
            frostDormancyEnabled = true,
            manualTier = AppIconTier.DEFAULT,
            today = today
        )
        assertEquals(AppIconTier.GILDED, d30.activeTier)
        assertNull(d30.nextTier)
        assertEquals(AppIconTier.entries.toSet(), d30.unlockedTiers)
    }

    @Test
    fun progressionByTotalDuration_unlocksEveryTierAtExactHours() {
        val hour = 3_600_000L
        val singleDay = setOf(today.toString())

        val below5h = DynamicIconEvaluator.evaluateForDate(
            summary = ListeningIconSummary(5 * hour - 1L, singleDay),
            mode = DynamicIconMode.AUTO,
            frostDormancyEnabled = true,
            manualTier = AppIconTier.DEFAULT,
            today = today
        )
        assertEquals(AppIconTier.DEFAULT, below5h.activeTier)

        assertEquals(
            AppIconTier.AURORA,
            DynamicIconEvaluator.evaluateForDate(
                ListeningIconSummary(5 * hour, singleDay),
                DynamicIconMode.AUTO, true, AppIconTier.DEFAULT, today
            ).activeTier
        )
        assertEquals(
            AppIconTier.NEBULA,
            DynamicIconEvaluator.evaluateForDate(
                ListeningIconSummary(20 * hour, singleDay),
                DynamicIconMode.AUTO, true, AppIconTier.DEFAULT, today
            ).activeTier
        )
        assertEquals(
            AppIconTier.EMBER,
            DynamicIconEvaluator.evaluateForDate(
                ListeningIconSummary(50 * hour, singleDay),
                DynamicIconMode.AUTO, true, AppIconTier.DEFAULT, today
            ).activeTier
        )
        assertEquals(
            AppIconTier.GILDED,
            DynamicIconEvaluator.evaluateForDate(
                ListeningIconSummary(100 * hour, singleDay),
                DynamicIconMode.AUTO, true, AppIconTier.DEFAULT, today
            ).activeTier
        )
    }

    @Test
    fun yesterdayGracePeriod_preservesCurrentStreakAndAvoidsFrost() {
        val yesterday = today.minusDays(1)
        val status = DynamicIconEvaluator.evaluateForDate(
            summary = ListeningIconSummary(60_000L, consecutiveDaysEndingAt(yesterday, 4)),
            mode = DynamicIconMode.AUTO,
            frostDormancyEnabled = true,
            manualTier = AppIconTier.DEFAULT,
            today = today
        )

        assertEquals(4, status.currentStreakDays)
        assertEquals(1, status.daysSinceLastListen)
        assertFalse(status.isDormantFrost)
        assertEquals(AppIconTier.AURORA, status.activeTier)
    }

    @Test
    fun idleThreeDays_triggersDormantFrostAndWakesUpOnNewPlay() {
        val threeDaysAgo = today.minusDays(3)
        val earnedDays = consecutiveDaysEndingAt(threeDaysAgo, 10) // earned NEBULA

        // 2 days idle -> still NEBULA
        val twoDaysIdle = DynamicIconEvaluator.evaluateForDate(
            summary = ListeningIconSummary(600_000L, consecutiveDaysEndingAt(today.minusDays(2), 10)),
            mode = DynamicIconMode.AUTO,
            frostDormancyEnabled = true,
            manualTier = AppIconTier.DEFAULT,
            today = today
        )
        assertFalse(twoDaysIdle.isDormantFrost)
        assertEquals(AppIconTier.NEBULA, twoDaysIdle.activeTier)

        // 3 days idle with dormancy enabled -> FROST while preserving earned NEBULA unlock
        val dormant = DynamicIconEvaluator.evaluateForDate(
            summary = ListeningIconSummary(600_000L, earnedDays),
            mode = DynamicIconMode.AUTO,
            frostDormancyEnabled = true,
            manualTier = AppIconTier.DEFAULT,
            today = today
        )
        assertTrue(dormant.isDormantFrost)
        assertEquals(3, dormant.daysSinceLastListen)
        assertEquals(AppIconTier.NEBULA, dormant.highestEarnedTier)
        assertEquals(AppIconTier.FROST, dormant.activeTier)

        // Turning off frost dormancy restores NEBULA immediately
        val dormancyDisabled = DynamicIconEvaluator.evaluateForDate(
            summary = ListeningIconSummary(600_000L, earnedDays),
            mode = DynamicIconMode.AUTO,
            frostDormancyEnabled = false,
            manualTier = AppIconTier.DEFAULT,
            today = today
        )
        assertTrue(dormancyDisabled.isDormantFrost)
        assertEquals(AppIconTier.NEBULA, dormancyDisabled.activeTier)

        // Listening again today wakes up from FROST back to earned NEBULA
        val wokenUp = DynamicIconEvaluator.evaluateForDate(
            summary = ListeningIconSummary(660_000L, earnedDays + today.toString()),
            mode = DynamicIconMode.AUTO,
            frostDormancyEnabled = true,
            manualTier = AppIconTier.DEFAULT,
            today = today
        )
        assertFalse(wokenUp.isDormantFrost)
        assertEquals(0, wokenUp.daysSinceLastListen)
        assertEquals(1, wokenUp.currentStreakDays)
        assertEquals(AppIconTier.NEBULA, wokenUp.activeTier)
    }

    @Test
    fun manualMode_respectsUnlockedSelectionAndGuardsLockedTier() {
        val summary = ListeningIconSummary(10L * 3_600_000L, setOf(today.toString())) // AURORA unlocked, GILDED locked

        val manualUnlocked = DynamicIconEvaluator.evaluateForDate(
            summary = summary,
            mode = DynamicIconMode.MANUAL,
            frostDormancyEnabled = true,
            manualTier = AppIconTier.AURORA,
            today = today
        )
        assertEquals(AppIconTier.AURORA, manualUnlocked.activeTier)

        val manualLocked = DynamicIconEvaluator.evaluateForDate(
            summary = summary,
            mode = DynamicIconMode.MANUAL,
            frostDormancyEnabled = true,
            manualTier = AppIconTier.GILDED,
            today = today
        )
        assertEquals(AppIconTier.DEFAULT, manualLocked.activeTier)

        // Manual Frost preview works anytime
        val manualFrost = DynamicIconEvaluator.evaluateForDate(
            summary = summary,
            mode = DynamicIconMode.MANUAL,
            frostDormancyEnabled = true,
            manualTier = AppIconTier.FROST,
            today = today
        )
        assertEquals(AppIconTier.FROST, manualFrost.activeTier)
    }

    @Test
    fun malformedAndFutureDayKeys_areSafelyIgnored() {
        val status = DynamicIconEvaluator.evaluateForDate(
            summary = ListeningIconSummary(
                totalListenedMs = -500L,
                activeDayKeys = setOf("not-a-date", "", "2026-02-30", today.plusDays(5).toString(), today.toString())
            ),
            mode = DynamicIconMode.AUTO,
            frostDormancyEnabled = true,
            manualTier = AppIconTier.DEFAULT,
            today = today
        )

        assertEquals(0L, status.totalListenedMs)
        assertEquals(1, status.currentStreakDays)
        assertEquals(0, status.daysSinceLastListen)
        assertEquals(AppIconTier.DEFAULT, status.activeTier)
    }

    @Test
    fun settingsDataStore_defaultsAndPersistsDynamicIconPreferencesBackwardCompatibly() = runBlocking {
        val tmpDir = Files.createTempDirectory("lx_icon_prefs").toFile()
        val dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val dataStore = PreferenceDataStoreFactory.create(
                scope = dsScope,
                produceFile = { File(tmpDir, "settings.preferences_pb") }
            )
            // Simulate legacy user prefs lacking dynamic icon keys
            dataStore.edit { prefs ->
                prefs[stringPreferencesKey("preferred_quality")] = "flac"
            }

            val store = SettingsDataStore(dataStore)
            val legacyLoaded = store.settings.first()
            assertEquals(DynamicIconMode.AUTO, legacyLoaded.dynamicIconMode)
            assertTrue(legacyLoaded.dynamicIconFrostDormancy)
            assertEquals(AppIconTier.DEFAULT, legacyLoaded.manualIconTier)

            store.setDynamicIconMode(DynamicIconMode.MANUAL)
            store.setDynamicIconFrostDormancy(false)
            store.setManualIconTier(AppIconTier.EMBER)

            val updated = store.settings.first()
            assertEquals(DynamicIconMode.MANUAL, updated.dynamicIconMode)
            assertFalse(updated.dynamicIconFrostDormancy)
            assertEquals(AppIconTier.EMBER, updated.manualIconTier)
        } finally {
            dsScope.cancel()
            tmpDir.deleteRecursively()
        }
    }
}
