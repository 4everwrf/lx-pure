package com.lxpure.music.domain.model

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

enum class DynamicIconMode(val id: String, val label: String) {
    AUTO("auto", "自动演化"),
    MANUAL("manual", "手动固定");

    companion object {
        fun fromId(id: String?): DynamicIconMode =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: AUTO
    }
}

enum class AppIconTier(
    val id: String,
    val title: String,
    val subtitle: String,
    val unlockHint: String,
    val requiredStreakDays: Int,
    val requiredListenedMs: Long,
    val accentHex: Long,
    val isDormantState: Boolean = false
) {
    DEFAULT(
        id = "default",
        title = "初雪·冰绸",
        subtitle = "默认初始形态",
        unlockHint = "默认已解锁",
        requiredStreakDays = 0,
        requiredListenedMs = 0L,
        accentHex = 0xFF7DD3FC
    ),
    AURORA(
        id = "aurora",
        title = "极光·青岚",
        subtitle = "初见极光，微风轻扬",
        unlockHint = "连续听歌 3 天 或 累计 5 小时",
        requiredStreakDays = 3,
        requiredListenedMs = 5L * 3_600_000L,
        accentHex = 0xFF2DD4BF
    ),
    NEBULA(
        id = "nebula",
        title = "星夜·霓虹",
        subtitle = "星云流转，夜色沉醉",
        unlockHint = "连续听歌 7 天 或 累计 20 小时",
        requiredStreakDays = 7,
        requiredListenedMs = 20L * 3_600_000L,
        accentHex = 0xFFC084FC
    ),
    EMBER(
        id = "ember",
        title = "绯焰·暖雪",
        subtitle = "炽热相伴，雪夜生暖",
        unlockHint = "连续听歌 15 天 或 累计 50 小时",
        requiredStreakDays = 15,
        requiredListenedMs = 50L * 3_600_000L,
        accentHex = 0xFFFB7185
    ),
    GILDED(
        id = "gilded",
        title = "臻金·殿堂",
        subtitle = "殿堂典藏，长情陪伴",
        unlockHint = "连续听歌 30 天 或 累计 100 小时",
        requiredStreakDays = 30,
        requiredListenedMs = 100L * 3_600_000L,
        accentHex = 0xFFFBBF24
    ),
    FROST(
        id = "frost",
        title = "休眠·沉霜",
        subtitle = "久别蒙霜，播歌即醒",
        unlockHint = "连续 3 天未听歌自动触发（亦可手动体验）",
        requiredStreakDays = 0,
        requiredListenedMs = 0L,
        accentHex = 0xFF94A3B8,
        isDormantState = true
    );

    companion object {
        const val DORMANT_IDLE_DAYS_THRESHOLD: Int = 3

        val progressionOrder: List<AppIconTier> = listOf(DEFAULT, AURORA, NEBULA, EMBER, GILDED)

        fun fromId(id: String?): AppIconTier =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: DEFAULT
    }
}

data class ListeningIconSummary(
    val totalListenedMs: Long = 0L,
    val activeDayKeys: Set<String> = emptySet()
)

data class DynamicIconStatus(
    val totalListenedMs: Long,
    val currentStreakDays: Int,
    val longestStreakDays: Int,
    val daysSinceLastListen: Int?,
    val isDormantFrost: Boolean,
    val highestEarnedTier: AppIconTier,
    val unlockedTiers: Set<AppIconTier>,
    val activeTier: AppIconTier,
    val nextTier: AppIconTier?
) {
    val totalListenedHours: Double
        get() = totalListenedMs.coerceAtLeast(0L) / 3_600_000.0
}

object DynamicIconEvaluator {
    private val dayFormatter: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE

    fun evaluate(
        summary: ListeningIconSummary,
        mode: DynamicIconMode,
        frostDormancyEnabled: Boolean,
        manualTier: AppIconTier,
        nowEpochMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): DynamicIconStatus {
        val today = Instant.ofEpochMilli(nowEpochMs).atZone(zoneId).toLocalDate()
        return evaluateForDate(
            summary = summary,
            mode = mode,
            frostDormancyEnabled = frostDormancyEnabled,
            manualTier = manualTier,
            today = today
        )
    }

    fun evaluateForDate(
        summary: ListeningIconSummary,
        mode: DynamicIconMode,
        frostDormancyEnabled: Boolean,
        manualTier: AppIconTier,
        today: LocalDate
    ): DynamicIconStatus {
        val safeListenedMs = summary.totalListenedMs.coerceAtLeast(0L)
        val parsedDays = summary.activeDayKeys
            .mapNotNull { key -> runCatching { LocalDate.parse(key, dayFormatter) }.getOrNull() }
            .filter { !it.isAfter(today) }
            .toSortedSet()

        val hasHistory = parsedDays.isNotEmpty() || safeListenedMs > 0L
        val latestDay = parsedDays.lastOrNull()
        val daysSinceLastListen = latestDay?.let {
            ChronoUnit.DAYS.between(it, today).coerceAtLeast(0L).toInt()
        }

        val currentStreak = computeCurrentStreakDays(parsedDays, today)
        val longestStreak = computeLongestStreakDays(parsedDays)

        val unlocked = linkedSetOf(AppIconTier.DEFAULT, AppIconTier.FROST)
        var highestEarned = AppIconTier.DEFAULT
        for (tier in AppIconTier.progressionOrder) {
            if (tier == AppIconTier.DEFAULT) continue
            val reached = longestStreak >= tier.requiredStreakDays ||
                safeListenedMs >= tier.requiredListenedMs
            if (reached) {
                unlocked.add(tier)
                highestEarned = tier
            }
        }

        val isDormantFrost = hasHistory &&
            daysSinceLastListen != null &&
            daysSinceLastListen >= AppIconTier.DORMANT_IDLE_DAYS_THRESHOLD

        val activeTier = when (mode) {
            DynamicIconMode.AUTO -> {
                if (frostDormancyEnabled && isDormantFrost) {
                    AppIconTier.FROST
                } else {
                    highestEarned
                }
            }
            DynamicIconMode.MANUAL -> {
                if (manualTier in unlocked) manualTier else AppIconTier.DEFAULT
            }
        }

        val nextTier = AppIconTier.progressionOrder.firstOrNull { it !in unlocked }

        return DynamicIconStatus(
            totalListenedMs = safeListenedMs,
            currentStreakDays = currentStreak,
            longestStreakDays = longestStreak,
            daysSinceLastListen = daysSinceLastListen,
            isDormantFrost = isDormantFrost,
            highestEarnedTier = highestEarned,
            unlockedTiers = unlocked,
            activeTier = activeTier,
            nextTier = nextTier
        )
    }

    private fun computeCurrentStreakDays(sortedDays: Set<LocalDate>, today: LocalDate): Int {
        if (sortedDays.isEmpty()) return 0
        val startDay = when {
            today in sortedDays -> today
            today.minusDays(1) in sortedDays -> today.minusDays(1)
            else -> return 0
        }
        var streak = 0
        var cursor = startDay
        while (cursor in sortedDays) {
            streak++
            cursor = cursor.minusDays(1)
        }
        return streak
    }

    private fun computeLongestStreakDays(sortedDays: Collection<LocalDate>): Int {
        if (sortedDays.isEmpty()) return 0
        var best = 1
        var run = 1
        var prev: LocalDate? = null
        for (day in sortedDays) {
            if (prev != null) {
                if (ChronoUnit.DAYS.between(prev, day) == 1L) {
                    run++
                    if (run > best) best = run
                } else if (day != prev) {
                    run = 1
                }
            }
            prev = day
        }
        return best
    }
}
