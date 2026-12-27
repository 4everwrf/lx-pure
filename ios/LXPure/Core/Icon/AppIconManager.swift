import Foundation
import UIKit

enum AppIconApplyError: LocalizedError {
    case unsupported
    case notActiveInForeground
    case systemError(String)

    var errorDescription: String? {
        switch self {
        case .unsupported:
            return "当前设备或签名环境暂不支持切换应用图标"
        case .notActiveInForeground:
            return "请在前台界面切换应用图标"
        case .systemError(let message):
            return message
        }
    }
}

@MainActor
final class AppIconManager {
    private var lastAutoAttemptedTier: AppIconTier?
    private var isApplying = false

    var supportsAlternateIcons: Bool {
        UIApplication.shared.supportsAlternateIcons
    }

    var currentAppliedTier: AppIconTier {
        guard let name = UIApplication.shared.alternateIconName else {
            return .default
        }
        return AppIconTier.allCases.first { $0.iosAlternateIconName == name } ?? .default
    }

    /// Quietly synchronizes the home-screen icon in AUTO mode when foreground-active.
    /// Strictly idempotent and de-duplicated per target tier to prevent repeated iOS prompts.
    func syncAutoTierIfNeeded(_ target: AppIconTier) {
        guard UIApplication.shared.supportsAlternateIcons else { return }
        guard UIApplication.shared.applicationState == .active else { return }
        guard !isApplying else { return }
        let targetName = target.iosAlternateIconName
        if UIApplication.shared.alternateIconName == targetName {
            lastAutoAttemptedTier = target
            return
        }
        if lastAutoAttemptedTier == target {
            return
        }
        lastAutoAttemptedTier = target
        Task { @MainActor [weak self] in
            _ = await self?.applyTier(target)
        }
    }

    /// Explicitly applies [target] on user interaction in Settings.
    func applyTier(_ target: AppIconTier) async -> Result<Void, AppIconApplyError> {
        guard UIApplication.shared.supportsAlternateIcons else {
            return .failure(.unsupported)
        }
        guard UIApplication.shared.applicationState == .active else {
            return .failure(.notActiveInForeground)
        }
        let targetName = target.iosAlternateIconName
        if UIApplication.shared.alternateIconName == targetName {
            lastAutoAttemptedTier = target
            return .success(())
        }
        guard !isApplying else {
            return .success(())
        }
        isApplying = true
        defer { isApplying = false }

        do {
            try await UIApplication.shared.setAlternateIconName(targetName)
            lastAutoAttemptedTier = target
            return .success(())
        } catch {
            return .failure(.systemError(error.localizedDescription))
        }
    }
}
