package com.lxpure.music.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lxpure.music.core.icon.AppIconManager
import com.lxpure.music.domain.model.AppIconTier
import com.lxpure.music.domain.model.DynamicIconMode
import com.lxpure.music.domain.model.DynamicIconStatus
import com.lxpure.music.ui.theme.LocalLxColors
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppIconPickerSheet(
    mode: DynamicIconMode,
    frostDormancyEnabled: Boolean,
    status: DynamicIconStatus,
    onSelectMode: (DynamicIconMode) -> Unit,
    onToggleFrostDormancy: (Boolean) -> Unit,
    onSelectTier: (AppIconTier) -> Unit,
    onLockedTierTap: (AppIconTier) -> Unit,
    onDismiss: () -> Unit
) {
    val lxColors = LocalLxColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = lxColors.surface,
        contentColor = lxColors.textPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Hero summary card
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = lxColors.background,
                border = BorderStroke(1.dp, lxColors.hairline)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Image(
                        painter = painterResource(AppIconManager.previewDrawableRes(status.activeTier)),
                        contentDescription = status.activeTier.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(64.dp)
                            .clip(RoundedCornerShape(16.dp))
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = status.activeTier.title,
                                style = MaterialTheme.typography.titleLarge,
                                color = lxColors.textPrimary
                            )
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = Color(status.activeTier.accentHex).copy(alpha = 0.16f)
                            ) {
                                Text(
                                    text = mode.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(status.activeTier.accentHex),
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                        Text(
                            text = status.activeTier.subtitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = lxColors.textSecondary
                        )
                        Text(
                            text = formatProgressSummary(status),
                            style = MaterialTheme.typography.labelMedium,
                            color = lxColors.textTertiary
                        )
                    }
                }
            }

            // Mode switcher + Frost dormancy toggle
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = lxColors.background,
                border = BorderStroke(1.dp, lxColors.hairline)
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = lxColors.accent,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "动态演化模式",
                                style = MaterialTheme.typography.titleMedium,
                                color = lxColors.textPrimary
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            DynamicIconMode.entries.forEach { item ->
                                val selected = mode == item
                                Surface(
                                    onClick = { onSelectMode(item) },
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (selected) lxColors.accent else lxColors.surface,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Box(
                                        modifier = Modifier.padding(vertical = 9.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = item.label,
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = if (selected) MaterialTheme.colorScheme.onPrimary else lxColors.textSecondary
                                        )
                                    }
                                }
                            }
                        }
                        val nextHint = status.nextTier?.let { next ->
                            "下一阶「${next.title}」：${next.unlockHint}"
                        } ?: "已解锁全部演化形态，感谢长情相伴"
                        Text(
                            text = if (mode == DynamicIconMode.AUTO) {
                                "自动模式将按听歌时长与连续天数进阶（退出后台且未播歌时静默切换，绝不打断听歌）· $nextHint"
                            } else {
                                "手动固定为下方任意已解锁图标 · $nextHint"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = lxColors.textSecondary
                        )
                    }

                    if (mode == DynamicIconMode.AUTO) {
                        HorizontalDivider(color = lxColors.hairline)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "久未听歌自动沉霜",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = lxColors.textPrimary
                                )
                                Text(
                                    text = "连续 ${AppIconTier.DORMANT_IDLE_DAYS_THRESHOLD} 天未听歌时蒙霜休眠，播歌后自动焕亮",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = lxColors.textSecondary
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Switch(
                                checked = frostDormancyEnabled,
                                onCheckedChange = onToggleFrostDormancy,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                                    checkedTrackColor = lxColors.accent
                                )
                            )
                        }
                    }
                }
            }

            // 6-Tier Icon Evolution Gallery (2 columns x 3 rows)
            Text(
                text = "图标演化图鉴（点击已解锁图标可立即切换）",
                style = MaterialTheme.typography.labelMedium,
                color = lxColors.textSecondary,
                modifier = Modifier.padding(start = 2.dp)
            )

            val rows = AppIconTier.entries.chunked(2)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                rows.forEach { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        pair.forEach { tier ->
                            val isUnlocked = tier in status.unlockedTiers
                            val isActive = tier == status.activeTier
                            val accentColor = Color(tier.accentHex)
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = if (isActive) accentColor.copy(alpha = 0.12f) else lxColors.background,
                                border = BorderStroke(
                                    width = if (isActive) 1.5.dp else 1.dp,
                                    color = if (isActive) accentColor.copy(alpha = 0.72f) else lxColors.hairline
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable {
                                        if (isUnlocked) onSelectTier(tier) else onLockedTierTap(tier)
                                    }
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Box {
                                            Image(
                                                painter = painterResource(AppIconManager.previewDrawableRes(tier)),
                                                contentDescription = tier.title,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier
                                                    .size(48.dp)
                                                    .clip(RoundedCornerShape(12.dp))
                                                    .alpha(if (isUnlocked) 1f else 0.45f)
                                            )
                                            if (!isUnlocked) {
                                                Box(
                                                    modifier = Modifier
                                                        .align(Alignment.BottomEnd)
                                                        .size(20.dp)
                                                        .clip(CircleShape)
                                                        .background(lxColors.surface.copy(alpha = 0.92f)),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Lock,
                                                        contentDescription = "未解锁",
                                                        tint = lxColors.textSecondary,
                                                        modifier = Modifier.size(12.dp)
                                                    )
                                                }
                                            }
                                        }

                                        if (isActive) {
                                            Icon(
                                                imageVector = Icons.Rounded.CheckCircle,
                                                contentDescription = "当前生效",
                                                tint = accentColor,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        } else {
                                            Text(
                                                text = when {
                                                    tier.isDormantState -> "彩蛋"
                                                    isUnlocked -> "已解锁"
                                                    else -> "未解锁"
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (isUnlocked) accentColor else lxColors.textTertiary
                                            )
                                        }
                                    }

                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            text = tier.title,
                                            style = MaterialTheme.typography.titleMedium,
                                            color = if (isUnlocked) lxColors.textPrimary else lxColors.textSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = tier.unlockHint,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = lxColors.textTertiary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatProgressSummary(status: DynamicIconStatus): String {
    val hoursText = String.format(Locale.US, "%.1f", status.totalListenedHours)
    val base = "累计 ${hoursText}h · 当前连听 ${status.currentStreakDays} 天 · 最长 ${status.longestStreakDays} 天"
    return if (status.isDormantFrost && status.daysSinceLastListen != null) {
        "$base · 已 ${status.daysSinceLastListen} 天未听歌"
    } else {
        base
    }
}
