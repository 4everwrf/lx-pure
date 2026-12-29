import SwiftUI

enum LibraryCollectionType: String, Hashable, Identifiable {
    case favorites
    case local
    case downloads
    case history

    var id: String { rawValue }

    var title: String {
        switch self {
        case .favorites: return "我喜欢的"
        case .local: return "本地音乐"
        case .downloads: return "离线下载"
        case .history: return "最近播放"
        }
    }
}

private enum PlaylistImportMode: String, CaseIterable, Identifiable {
    case link
    case backupFile

    var id: String { rawValue }

    var label: String {
        switch self {
        case .link: return "歌单链接"
        case .backupFile: return "备份文件"
        }
    }

    var systemImage: String {
        switch self {
        case .link: return "link"
        case .backupFile: return "folder"
        }
    }
}

struct LibraryView: View {
    let hasReadySource: Bool
    let favoritesCount: Int
    let localCount: Int
    let downloadsCount: Int
    let recentHistory: [Track]
    let playlists: [UserPlaylist]
    let isImportingPlaylist: Bool
    let bottomInset: CGFloat
    let onOpenListeningReport: () -> Void
    let onOpenSettings: () -> Void
    let onOpenSourceManager: () -> Void
    let onOpenCollection: (LibraryCollectionType) -> Void
    let onOpenPlaylist: (UserPlaylist) -> Void
    let onPlayTrack: (Track) -> Void
    let onCreatePlaylist: (String) -> Void
    let onImportExternalPlaylist: (String) -> Void
    var onImportBackupFile: () -> Void = {}
    var onRenamePlaylist: (UserPlaylist, String) -> Void = { _, _ in }
    let onDeletePlaylist: (UserPlaylist) -> Void

    @Environment(\.lxPalette) private var lx
    @State private var showCreateAlert = false
    @State private var newPlaylistName = ""
    @State private var showImportSheet = false
    @State private var importMode: PlaylistImportMode = .link
    @State private var pendingImportBackupAfterDismiss = false
    @State private var importInput = ""
    @State private var pendingRenamePlaylist: UserPlaylist?
    @State private var renamePlaylistInput = ""
    @State private var pendingDeletePlaylist: UserPlaylist?

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 0) {
                // Header
                HStack(alignment: .center) {
                    Text("音乐库")
                        .font(.system(size: 28, weight: .bold))
                        .foregroundColor(lx.textPrimary)
                    Spacer()
                    HStack(spacing: 6) {
                        Button(action: onOpenListeningReport) {
                            Image(systemName: "sparkles")
                                .font(.system(size: 18, weight: .medium))
                                .foregroundColor(lx.textPrimary)
                                .frame(width: 36, height: 36)
                        }
                        .accessibilityLabel("聆听报告")

                        Button {
                            if !isImportingPlaylist { showImportSheet = true }
                        } label: {
                            if isImportingPlaylist {
                                ProgressView()
                                    .tint(lx.accent)
                                    .frame(width: 36, height: 36)
                            } else {
                                Image(systemName: "link")
                                    .font(.system(size: 18, weight: .medium))
                                    .foregroundColor(lx.textPrimary)
                                    .frame(width: 36, height: 36)
                            }
                        }
                        .disabled(isImportingPlaylist)
                        .accessibilityLabel("导入歌单")

                        Button(action: onOpenSettings) {
                            Image(systemName: "gearshape")
                                .font(.system(size: 19, weight: .medium))
                                .foregroundColor(lx.textPrimary)
                                .frame(width: 36, height: 36)
                        }
                        .accessibilityLabel("设置")
                    }
                }
                .padding(.horizontal, 20)
                .padding(.top, 10)
                .padding(.bottom, 20)

                // Cold-Start Source Onboarding Banner
                if !hasReadySource {
                    Button(action: onOpenSourceManager) {
                        GlassCard(cornerRadius: 20) {
                            HStack(spacing: 14) {
                                ZStack {
                                    Circle()
                                        .fill(lx.accent.opacity(0.20))
                                        .frame(width: 40, height: 40)
                                    Image(systemName: "bolt.fill")
                                        .font(.system(size: 18, weight: .semibold))
                                        .foregroundColor(lx.accent)
                                }
                                VStack(alignment: .leading, spacing: 3) {
                                    Text("导入洛雪自定义源 (.js)")
                                        .font(.system(size: 15, weight: .semibold))
                                        .foregroundColor(lx.textPrimary)
                                    Text("兼容洛雪 .js 自定义源协议，导入本地文件、脚本代码或自定义链接即可使用")
                                        .font(.system(size: 12))
                                        .foregroundColor(lx.textSecondary)
                                        .multilineTextAlignment(.leading)
                                }
                                Spacer(minLength: 4)
                                Image(systemName: "chevron.right")
                                    .font(.system(size: 13, weight: .semibold))
                                    .foregroundColor(lx.textTertiary)
                            }
                            .padding(16)
                            .background(
                                LinearGradient(
                                    colors: [lx.accent.opacity(0.16), Color(hex: 0x818CF8, alpha: 0.10)],
                                    startPoint: .leading,
                                    endPoint: .trailing
                                )
                            )
                        }
                    }
                    .buttonStyle(.plain)
                    .padding(.horizontal, 18)
                    .padding(.bottom, 20)
                }

                // 2x2 Minimalist Bento Grid
                VStack(spacing: 12) {
                    HStack(spacing: 12) {
                        bentoCard(
                            title: "我喜欢的",
                            subtitle: "\(favoritesCount) 首歌曲",
                            icon: "heart.fill",
                            accent: Color(hex: 0xFB7185)
                        ) { onOpenCollection(.favorites) }

                        bentoCard(
                            title: "本地音乐",
                            subtitle: "\(localCount) 首音频",
                            icon: "folder.fill",
                            accent: Color(hex: 0x38BDF8)
                        ) { onOpenCollection(.local) }
                    }
                    HStack(spacing: 12) {
                        bentoCard(
                            title: "离线下载",
                            subtitle: "\(downloadsCount) 首离线",
                            icon: "arrow.down.circle.fill",
                            accent: Color(hex: 0x34D399)
                        ) { onOpenCollection(.downloads) }

                        bentoCard(
                            title: "最近播放",
                            subtitle: "\(recentHistory.count) 条记录",
                            icon: "clock.arrow.circlepath",
                            accent: Color(hex: 0xA78BFA)
                        ) { onOpenCollection(.history) }
                    }
                }
                .padding(.horizontal, 18)
                .padding(.bottom, 20)

                // Continue Listening Strip
                if !recentHistory.isEmpty {
                    VStack(alignment: .leading, spacing: 12) {
                        Text("继续聆听")
                            .font(.system(size: 18, weight: .semibold))
                            .foregroundColor(lx.textPrimary)
                            .padding(.horizontal, 20)

                        ScrollView(.horizontal, showsIndicators: false) {
                            LazyHStack(spacing: 12) {
                                ForEach(recentHistory.prefix(10)) { track in
                                    Button {
                                        onPlayTrack(track)
                                    } label: {
                                        VStack(alignment: .leading, spacing: 6) {
                                            AlbumArtworkView(url: track.coverUrl, size: 124, cornerRadius: 16)
                                            Text(track.title)
                                                .font(.system(size: 14, weight: .semibold))
                                                .foregroundColor(lx.textPrimary)
                                                .lineLimit(1)
                                            Text(track.artist)
                                                .font(.system(size: 12))
                                                .foregroundColor(lx.textSecondary)
                                                .lineLimit(1)
                                        }
                                        .frame(width: 124, alignment: .leading)
                                    }
                                    .buttonStyle(.plain)
                                }
                            }
                            .padding(.horizontal, 18)
                        }
                    }
                    .padding(.bottom, 20)
                }

                // My Playlists Header
                HStack(spacing: 8) {
                    Text("我的歌单")
                        .font(.system(size: 18, weight: .semibold))
                        .foregroundColor(lx.textPrimary)
                    Spacer()
                    Button {
                        newPlaylistName = ""
                        showCreateAlert = true
                    } label: {
                        HStack(spacing: 4) {
                            Image(systemName: "plus")
                            Text("新建")
                        }
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundColor(lx.accent)
                        .padding(.horizontal, 12)
                        .padding(.vertical, 6)
                        .background(lx.accentSoft)
                        .clipShape(Capsule())
                    }
                }
                .padding(.horizontal, 20)
                .padding(.bottom, 12)

                // Flattened directly into the top-level LazyVStack for true iOS 16+ row virtualization
                if playlists.isEmpty {
                    GlassCard(cornerRadius: 18) {
                        VStack(spacing: 6) {
                            Text("还没有歌单")
                                .font(.system(size: 15, weight: .semibold))
                                .foregroundColor(lx.textPrimary)
                            Text("点击右上角“新建”创建歌单，或点击顶部导入图标添加外部歌单与备份")
                                .font(.system(size: 12))
                                .foregroundColor(lx.textSecondary)
                                .multilineTextAlignment(.center)
                        }
                        .frame(maxWidth: .infinity)
                        .padding(.horizontal, 20)
                        .padding(.vertical, 24)
                    }
                    .padding(.horizontal, 18)
                } else {
                    ForEach(playlists) { pl in
                        let isExternal = !LibraryStore.isCustomPlaylist(sourceUrl: pl.sourceUrl)
                        Button {
                            onOpenPlaylist(pl)
                        } label: {
                            GlassCard(cornerRadius: 16) {
                                HStack(spacing: 12) {
                                    AlbumArtworkView(url: pl.coverUrl, size: 52, cornerRadius: 12)
                                    VStack(alignment: .leading, spacing: 4) {
                                        Text(pl.name)
                                            .font(.system(size: 15, weight: .semibold))
                                            .foregroundColor(lx.textPrimary)
                                            .lineLimit(1)
                                        Text(isExternal ? "\(pl.trackCount) 首歌曲 · 外部导入" : "\(pl.trackCount) 首歌曲")
                                            .font(.system(size: 12))
                                            .foregroundColor(lx.textSecondary)
                                    }
                                    Spacer()
                                    Image(systemName: "chevron.right")
                                        .font(.system(size: 13))
                                        .foregroundColor(lx.textTertiary)
                                }
                                .padding(12)
                            }
                        }
                        .buttonStyle(.plain)
                        .contextMenu {
                            Button {
                                pendingDeletePlaylist = nil
                                renamePlaylistInput = pl.name
                                pendingRenamePlaylist = pl
                            } label: {
                                Label("重命名歌单", systemImage: "pencil")
                            }
                            Button(role: .destructive) {
                                pendingRenamePlaylist = nil
                                pendingDeletePlaylist = pl
                            } label: {
                                Label("删除歌单", systemImage: "trash")
                            }
                        }
                        .padding(.horizontal, 18)
                        .padding(.bottom, 10)
                    }
                }
            }
            .padding(.bottom, playlists.isEmpty ? bottomInset : max(bottomInset - 10, 0))
        }
        .background {
            playlistAlertHosts
        }
        .sheet(
            isPresented: $showImportSheet,
            onDismiss: {
                importMode = .link
                if pendingImportBackupAfterDismiss {
                    pendingImportBackupAfterDismiss = false
                    onImportBackupFile()
                }
            }
        ) {
            importPlaylistSheetContent
        }
    }

    private var playlistAlertHosts: some View {
        ZStack {
            Color.clear
                .alert("新建歌单", isPresented: $showCreateAlert) {
                    TextField("歌单名称", text: $newPlaylistName)
                    Button("取消", role: .cancel) {}
                    Button("创建") {
                        let name = newPlaylistName.trimmingCharacters(in: .whitespacesAndNewlines)
                        if !name.isEmpty { onCreatePlaylist(name) }
                    }
                }

            Color.clear
                .alert(
                    "重命名歌单",
                    isPresented: Binding(
                        get: { pendingRenamePlaylist != nil },
                        set: { if !$0 { pendingRenamePlaylist = nil } }
                    ),
                    presenting: pendingRenamePlaylist
                ) { target in
                    TextField("输入新的歌单名称", text: $renamePlaylistInput)
                    Button("取消", role: .cancel) {
                        pendingRenamePlaylist = nil
                        renamePlaylistInput = ""
                    }
                    Button("保存") {
                        let input = renamePlaylistInput
                        pendingRenamePlaylist = nil
                        renamePlaylistInput = ""
                        onRenamePlaylist(target, input)
                    }
                }

            Color.clear
                .alert(
                    "删除歌单",
                    isPresented: Binding(
                        get: { pendingDeletePlaylist != nil },
                        set: { if !$0 { pendingDeletePlaylist = nil } }
                    ),
                    presenting: pendingDeletePlaylist
                ) { target in
                    Button("取消", role: .cancel) {
                        pendingDeletePlaylist = nil
                    }
                    Button("删除", role: .destructive) {
                        pendingDeletePlaylist = nil
                        onDeletePlaylist(target)
                    }
                } message: { target in
                    Text("确定要删除歌单「\(target.name)」吗？此操作不可撤销。")
                }
        }
        .allowsHitTesting(false)
    }

    private var importPlaylistSheetContent: some View {
        NavigationStack {
            VStack(alignment: .leading, spacing: 14) {
                Text("从外部平台链接或本地备份文件导入到音乐库")
                    .font(.system(size: 13))
                    .foregroundColor(lx.textSecondary)

                // Unified Segmented Mode Switcher (matches SettingsView quality/theme pills)
                HStack(spacing: 4) {
                    ForEach(PlaylistImportMode.allCases) { mode in
                        let active = importMode == mode
                        Button {
                            if importMode != mode {
                                importMode = mode
                                if mode == .backupFile {
                                    UIApplication.shared.sendAction(
                                        #selector(UIResponder.resignFirstResponder),
                                        to: nil,
                                        from: nil,
                                        for: nil
                                    )
                                }
                            }
                        } label: {
                            HStack(spacing: 6) {
                                Image(systemName: mode.systemImage)
                                    .font(.system(size: 13, weight: .semibold))
                                Text(mode.label)
                                    .font(.system(size: 13, weight: active ? .semibold : .medium))
                            }
                            .foregroundColor(active ? lx.onAccent : lx.textSecondary)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 9)
                            .background(active ? lx.accent : Color.clear)
                            .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(4)
                .background(lx.surfaceElevated)
                .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: 14, style: .continuous)
                        .stroke(lx.hairline, lineWidth: 0.8)
                )

                if importMode == .link {
                    importLinkModeBody
                } else {
                    importBackupFileModeBody
                }

                Spacer(minLength: 0)
            }
            .padding(18)
            .background(lx.background)
            .navigationTitle("导入歌单")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { showImportSheet = false }
                }
            }
        }
        .preferredColorScheme(lx.isDark ? .dark : .light)
        .presentationDetents([.medium])
        .presentationDragIndicator(.visible)
    }

    @ViewBuilder
    private var importLinkModeBody: some View {
        ZStack(alignment: .topLeading) {
            if importInput.isEmpty {
                Text("粘贴网易云 / QQ 音乐 / 酷我歌单链接或完整分享文案")
                    .font(.system(size: 14))
                    .foregroundColor(lx.textTertiary)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 16)
                    .allowsHitTesting(false)
            }
            TextEditor(text: $importInput)
                .scrollContentBackground(.hidden)
                .font(.system(size: 14))
                .foregroundColor(lx.textPrimary)
                .padding(.horizontal, 10)
                .padding(.vertical, 8)
                .padding(.trailing, importInput.isEmpty ? 0 : 24)
        }
        .frame(height: 132)
        .background(lx.surfaceElevated)
        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .stroke(lx.hairline, lineWidth: 0.8)
        )
        .overlay(alignment: .topTrailing) {
            if !importInput.isEmpty {
                Button {
                    importInput = ""
                } label: {
                    Image(systemName: "xmark.circle.fill")
                        .font(.system(size: 16))
                        .foregroundColor(lx.textTertiary)
                        .padding(12)
                }
                .buttonStyle(.plain)
                .accessibilityLabel("清空输入")
            }
        }

        Text("支持直接粘贴完整的 App 分享文本，自动识别短链并拉取全部曲目")
            .font(.system(size: 12))
            .foregroundColor(lx.textTertiary)

        let trimmedInput = importInput.trimmingCharacters(in: .whitespacesAndNewlines)
        let canSubmit = !trimmedInput.isEmpty && !isImportingPlaylist
        Button {
            guard canSubmit else { return }
            let val = trimmedInput
            showImportSheet = false
            importInput = ""
            onImportExternalPlaylist(val)
        } label: {
            Text("立即导入歌单")
                .font(.system(size: 15, weight: .semibold))
                .foregroundColor(lx.onAccent.opacity(canSubmit ? 1.0 : 0.65))
                .frame(maxWidth: .infinity)
                .frame(height: 48)
                .background(lx.accent.opacity(canSubmit ? 1.0 : 0.30))
                .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
        .buttonStyle(.plain)
        .disabled(!canSubmit)
    }

    @ViewBuilder
    private var importBackupFileModeBody: some View {
        Button {
            guard !isImportingPlaylist else { return }
            pendingImportBackupAfterDismiss = true
            showImportSheet = false
        } label: {
            VStack(spacing: 8) {
                ZStack {
                    Circle()
                        .fill(lx.accentSoft)
                        .frame(width: 44, height: 44)
                    Image(systemName: "folder.fill")
                        .font(.system(size: 19, weight: .semibold))
                        .foregroundColor(lx.accent)
                }
                Text("选择 .json / .lxmc 备份文件")
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundColor(lx.textPrimary)
                Text("兼容轻雪与原版洛雪音乐（LX Music）单歌单及全量备份")
                    .font(.system(size: 12))
                    .foregroundColor(lx.textSecondary)
                    .multilineTextAlignment(.center)
                    .lineLimit(1)
            }
            .padding(.horizontal, 16)
            .frame(maxWidth: .infinity)
            .frame(height: 132)
            .background(lx.surfaceElevated)
            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .stroke(lx.hairline, lineWidth: 0.8)
            )
        }
        .buttonStyle(.plain)
        .disabled(isImportingPlaylist)

        Text("非破坏性合并恢复：保留已有曲目，自动去重合并收藏与同名歌单")
            .font(.system(size: 12))
            .foregroundColor(lx.textTertiary)

        Button {
            guard !isImportingPlaylist else { return }
            pendingImportBackupAfterDismiss = true
            showImportSheet = false
        } label: {
            Text("选择备份文件")
                .font(.system(size: 15, weight: .semibold))
                .foregroundColor(lx.onAccent)
                .frame(maxWidth: .infinity)
                .frame(height: 48)
                .background(lx.accent)
                .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
        .buttonStyle(.plain)
        .disabled(isImportingPlaylist)
    }

    private func bentoCard(
        title: String,
        subtitle: String,
        icon: String,
        accent: Color,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            GlassCard(cornerRadius: 18) {
                VStack(alignment: .leading, spacing: 10) {
                    ZStack {
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .fill(accent.opacity(0.18))
                            .frame(width: 34, height: 34)
                        Image(systemName: icon)
                            .font(.system(size: 16, weight: .semibold))
                            .foregroundColor(accent)
                    }
                    VStack(alignment: .leading, spacing: 2) {
                        Text(title)
                            .font(.system(size: 15, weight: .semibold))
                            .foregroundColor(lx.textPrimary)
                        Text(subtitle)
                            .font(.system(size: 12))
                            .foregroundColor(lx.textSecondary)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(14)
            }
        }
        .buttonStyle(.plain)
    }
}
