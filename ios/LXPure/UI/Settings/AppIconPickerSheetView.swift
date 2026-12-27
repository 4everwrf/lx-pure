import SwiftUI

struct AppIconPickerSheetView: View {
    let mode: DynamicIconMode
    let frostDormancyEnabled: Bool
    let status: DynamicIconStatus
    let onSelectMode: (DynamicIconMode) -> Void
    let onToggleFrostDormancy: (Bool) -> Void
    let onSelectTier: (AppIconTier) -> Void
    let onLockedTierTap: (AppIconTier) -> Void
    let onDismiss: () -> Void

    @Environment(\.lxPalette) private var lx

    private let columns = [
        GridItem(.flexible(), spacing: 10),
        GridItem(.flexible(), spacing: 10)
    ]

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    heroSummaryCard
                    modeControlCard

                    Text("图标演化图鉴（点击已解锁图标可立即切换）")
                        .font(.system(size: 12, weight: .medium))
                        .foregroundColor(lx.textSecondary)
                        .padding(.leading, 2)

                    LazyVGrid(columns: columns, spacing: 10) {
                        ForEach(AppIconTier.allCases) { tier in
                            tierCard(for: tier)
                        }
                    }
                }
                .padding(.horizontal, 18)
                .padding(.vertical, 14)
            }
            .background(lx.background.ignoresSafeArea())
            .navigationTitle("应用图标")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("完成", action: onDismiss)
                        .foregroundColor(lx.accent)
                }
            }
        }
    }

    private var heroSummaryCard: some View {
        let accent = Color(hex: status.activeTier.accentHex)
        return HStack(spacing: 14) {
            Image(status.activeTier.previewAssetName)
                .resizable()
                .scaledToFill()
                .frame(width: 64, height: 64)
                .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                        .stroke(lx.hairline, lineWidth: 1)
                )

            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 8) {
                    Text(status.activeTier.title)
                        .font(.system(size: 18, weight: .bold))
                        .foregroundColor(lx.textPrimary)
                    Text(mode.label)
                        .font(.system(size: 10, weight: .semibold))
                        .foregroundColor(accent)
                        .padding(.horizontal, 8)
                        .padding(.vertical, 3)
                        .background(accent.opacity(0.16))
                        .clipShape(Capsule())
                }
                Text(status.activeTier.subtitle)
                    .font(.system(size: 13))
                    .foregroundColor(lx.textSecondary)
                Text(formatProgressSummary(status))
                    .font(.system(size: 11, weight: .medium))
                    .foregroundColor(lx.textTertiary)
            }
            Spacer(minLength: 0)
        }
        .padding(16)
        .background(lx.surface)
        .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 20, style: .continuous)
                .stroke(lx.hairline, lineWidth: 1)
        )
    }

    private var modeControlCard: some View {
        VStack(alignment: .leading, spacing: 0) {
            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 6) {
                    Image(systemName: "sparkles")
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundColor(lx.accent)
                    Text("动态演化模式")
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundColor(lx.textPrimary)
                }

                HStack(spacing: 8) {
                    ForEach(DynamicIconMode.allCases) { item in
                        let selected = mode == item
                        Button {
                            onSelectMode(item)
                        } label: {
                            Text(item.label)
                                .font(.system(size: 12, weight: .semibold))
                                .foregroundColor(selected ? lx.onAccent : lx.textSecondary)
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 9)
                                .background(selected ? lx.accent : lx.background)
                                .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                        }
                        .buttonStyle(.plain)
                    }
                }

                let nextHint: String = {
                    if let next = status.nextTier {
                        return "下一阶「\(next.title)」：\(next.unlockHint)"
                    }
                    return "已解锁全部演化形态，感谢长情相伴"
                }()

                Text(
                    mode == .auto
                        ? "自动模式将按听歌时长与连续天数进阶演化 · \(nextHint)"
                        : "手动固定为下方任意已解锁图标 · \(nextHint)"
                )
                .font(.system(size: 12))
                .foregroundColor(lx.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
            }
            .padding(14)

            if mode == .auto {
                Divider().overlay(lx.hairline)
                HStack(spacing: 12) {
                    VStack(alignment: .leading, spacing: 3) {
                        Text("久未听歌自动沉霜")
                            .font(.system(size: 15, weight: .semibold))
                            .foregroundColor(lx.textPrimary)
                        Text("连续 \(AppIconTier.dormantIdleDaysThreshold) 天未听歌时蒙霜休眠，播歌后自动焕亮")
                            .font(.system(size: 12))
                            .foregroundColor(lx.textSecondary)
                    }
                    Spacer()
                    Toggle("", isOn: Binding(get: { frostDormancyEnabled }, set: onToggleFrostDormancy))
                        .labelsHidden()
                        .tint(lx.accent)
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 12)
            }
        }
        .background(lx.surface)
        .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 18, style: .continuous)
                .stroke(lx.hairline, lineWidth: 1)
        )
    }

    private func tierCard(for tier: AppIconTier) -> some View {
        let isUnlocked = status.unlockedTiers.contains(tier)
        let isActive = status.activeTier == tier
        let accent = Color(hex: tier.accentHex)

        return Button {
            if isUnlocked {
                onSelectTier(tier)
            } else {
                onLockedTierTap(tier)
            }
        } label: {
            VStack(alignment: .leading, spacing: 8) {
                HStack(alignment: .top) {
                    ZStack(alignment: .bottomTrailing) {
                        Image(tier.previewAssetName)
                            .resizable()
                            .scaledToFill()
                            .frame(width: 48, height: 48)
                            .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                            .opacity(isUnlocked ? 1.0 : 0.45)

                        if !isUnlocked {
                            Image(systemName: "lock.fill")
                                .font(.system(size: 9, weight: .bold))
                                .foregroundColor(lx.textSecondary)
                                .frame(width: 20, height: 20)
                                .background(lx.surface.opacity(0.94))
                                .clipShape(Circle())
                        }
                    }

                    Spacer()

                    if isActive {
                        Image(systemName: "checkmark.circle.fill")
                            .font(.system(size: 18))
                            .foregroundColor(accent)
                    } else {
                        Text(tier.isDormantState ? "彩蛋" : (isUnlocked ? "已解锁" : "未解锁"))
                            .font(.system(size: 10, weight: .semibold))
                            .foregroundColor(isUnlocked ? accent : lx.textTertiary)
                    }
                }

                VStack(alignment: .leading, spacing: 3) {
                    Text(tier.title)
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundColor(isUnlocked ? lx.textPrimary : lx.textSecondary)
                        .lineLimit(1)
                    Text(tier.unlockHint)
                        .font(.system(size: 10.5))
                        .foregroundColor(lx.textTertiary)
                        .lineLimit(2)
                        .multilineTextAlignment(.leading)
                }
            }
            .padding(12)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(isActive ? accent.opacity(0.12) : lx.surface)
            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .stroke(isActive ? accent.opacity(0.72) : lx.hairline, lineWidth: isActive ? 1.5 : 1)
            )
        }
        .buttonStyle(.plain)
    }

    private func formatProgressSummary(_ status: DynamicIconStatus) -> String {
        let hours = String(format: "%.1f", status.totalListenedHours)
        let base = "累计 \(hours)h · 当前连听 \(status.currentStreakDays) 天 · 最长 \(status.longestStreakDays) 天"
        if status.isDormantFrost, let idle = status.daysSinceLastListen {
            return "\(base) · 已 \(idle) 天未听歌"
        }
        return base
    }
}
