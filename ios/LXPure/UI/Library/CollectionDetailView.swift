import SwiftUI
import UniformTypeIdentifiers

struct IndexedPlaylistTrack: Identifiable, Hashable, Sendable {
    let originalIndex: Int
    let track: Track

    var id: String { "\(track.id)_\(originalIndex)" }
}

enum PlaylistTrackSearchHelper {
    static func normalizeQuery(_ query: String) -> String {
        query.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    static func matches(track: Track, normalizedQuery: String) -> Bool {
        if track.title.localizedCaseInsensitiveContains(normalizedQuery) {
            return true
        }
        if track.artist.localizedCaseInsensitiveContains(normalizedQuery) {
            return true
        }
        if track.album.localizedCaseInsensitiveContains(normalizedQuery) {
            return true
        }
        return track.artistNames.contains { $0.localizedCaseInsensitiveContains(normalizedQuery) }
    }

    static func filter(tracks: [Track], query: String) -> [IndexedPlaylistTrack] {
        let normalized = normalizeQuery(query)
        if normalized.isEmpty {
            return tracks.enumerated().map { offset, track in
                IndexedPlaylistTrack(originalIndex: offset, track: track)
            }
        }

        var matched: [IndexedPlaylistTrack] = []
        for (offset, track) in tracks.enumerated() where matches(track: track, normalizedQuery: normalized) {
            matched.append(IndexedPlaylistTrack(originalIndex: offset, track: track))
        }
        return matched
    }
}

struct CollectionDetailView: View {
    let title: String
    let subtitle: String
    let tracks: [Track]
    let currentTrackId: String?
    let isPlaying: Bool
    let isLocalCollection: Bool
    let isScanningLocal: Bool
    let canClearHistory: Bool
    let canDeleteTracks: Bool
    let bottomInset: CGFloat
    var enableTrackSearch: Bool = false
    var searchScopeKey: String = ""
    let onPlayTracks: ([Track], Int) -> Void
    let onTrackMore: (Track) -> Void
    var onScanLocal: (() -> Void)? = nil
    var onImportLocalFiles: (([URL]) -> Void)? = nil
    var onClearHistory: (() -> Void)? = nil
    var onRemoveTrack: ((Track) -> Void)? = nil
    var onDeletePlaylist: (() -> Void)? = nil

    @Environment(\.lxPalette) private var lx
    @State private var showAudioFileImporter = false
    @State private var showDeletePlaylistConfirm = false
    @State private var isSearchActive = false
    @State private var searchQuery = ""
    @FocusState private var isSearchFocused: Bool

    private var normalizedQuery: String {
        enableTrackSearch ? PlaylistTrackSearchHelper.normalizeQuery(searchQuery) : ""
    }

    private var isFilteringActive: Bool {
        enableTrackSearch && !normalizedQuery.isEmpty
    }

    private var displayedTracks: [IndexedPlaylistTrack] {
        let effectiveQuery = enableTrackSearch ? searchQuery : ""
        return PlaylistTrackSearchHelper.filter(tracks: tracks, query: effectiveQuery)
    }

    var body: some View {
        let items = displayedTracks
        let currentIdx = currentTrackId.flatMap { id in
            items.firstIndex(where: { $0.track.id == id })
        }
        let showHeaderBar = !(isFilteringActive && items.isEmpty) || isLocalCollection || (canClearHistory && !tracks.isEmpty)

        VStack(spacing: 0) {
            if enableTrackSearch && isSearchActive && !tracks.isEmpty {
                pinnedSearchBar
            }

            ScrollViewReader { proxy in
                ZStack(alignment: .bottomTrailing) {
                    ScrollView {
                        LazyVStack(spacing: 4) {
                            Color.clear
                                .frame(height: 0)
                                .id("list_top")

                            if showHeaderBar {
                                actionHeaderBar(displayedCount: items.count)
                            }

                            if tracks.isEmpty {
                                emptyCollectionCard
                            } else if items.isEmpty {
                                searchEmptyCard
                            } else {
                                ForEach(items) { item in
                                    trackRow(for: item)
                                }

                                // Include MiniPlayer + fast-scroller quick-jump dock clearance INSIDE LazyVStack
                                // so jumping to bottom never hides the last 2–3 rows behind FloatingMiniPlayer or quick-jump buttons.
                                Color.clear
                                    .frame(height: bottomInset + (items.count >= 15 ? 148 : 0))
                                    .id("list_bottom")
                            }
                        }
                    }

                    TrackListFastScrollerOverlay(
                        trackCount: items.count,
                        currentTrackIndex: currentIdx,
                        bottomInset: bottomInset,
                        onJumpTop: {
                            proxy.scrollTo("list_top", anchor: .top)
                        },
                        onJumpBottom: {
                            proxy.scrollTo("list_bottom", anchor: .bottom)
                        },
                        onJumpToIndex: { idx in
                            guard idx >= 0 && idx < items.count else { return }
                            if idx == items.count - 1 {
                                proxy.scrollTo("list_bottom", anchor: .bottom)
                            } else {
                                proxy.scrollTo(items[idx].id, anchor: .center)
                            }
                        }
                    )
                }
                .onChange(of: normalizedQuery) { _ in
                    proxy.scrollTo("list_top", anchor: .top)
                }
            }
        }
        .background(lx.background)
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if (enableTrackSearch && !tracks.isEmpty) || onDeletePlaylist != nil {
                ToolbarItemGroup(placement: .navigationBarTrailing) {
                    if enableTrackSearch && !tracks.isEmpty {
                        Button {
                            toggleSearch()
                        } label: {
                            Image(systemName: "magnifyingglass")
                                .foregroundColor(isSearchActive ? lx.accent : lx.textPrimary)
                        }
                        .accessibilityLabel("搜索歌单内歌曲")
                    }
                    if onDeletePlaylist != nil {
                        Button(role: .destructive) {
                            showDeletePlaylistConfirm = true
                        } label: {
                            Image(systemName: "trash")
                                .foregroundColor(lx.danger)
                        }
                        .accessibilityLabel("删除歌单")
                    }
                }
            }
        }
        .onChange(of: searchScopeKey) { _ in
            closeSearch()
        }
        .onChange(of: tracks.isEmpty) { isEmpty in
            if isEmpty {
                closeSearch()
            }
        }
        .task(id: isSearchActive) {
            guard isSearchActive else { return }
            try? await Task.sleep(nanoseconds: 50_000_000)
            if !Task.isCancelled && isSearchActive {
                isSearchFocused = true
            }
        }
        .alert("删除歌单", isPresented: $showDeletePlaylistConfirm) {
            Button("取消", role: .cancel) {}
            Button("删除", role: .destructive) {
                onDeletePlaylist?()
            }
        } message: {
            Text("确定要删除歌单「\(title)」吗？此操作不可撤销。")
        }
        .fileImporter(
            isPresented: $showAudioFileImporter,
            allowedContentTypes: [.audio, .mp3, .mpeg4Audio, .wav, .aiff],
            allowsMultipleSelection: true
        ) { result in
            if case .success(let urls) = result {
                onImportLocalFiles?(urls)
            }
        }
    }

    private var pinnedSearchBar: some View {
        HStack(spacing: 10) {
            HStack(spacing: 10) {
                Image(systemName: "magnifyingglass")
                    .font(.system(size: 16, weight: .medium))
                    .foregroundColor(lx.textTertiary)

                TextField("搜索歌单内歌曲、歌手或专辑", text: $searchQuery)
                    .font(.system(size: 15))
                    .foregroundColor(lx.textPrimary)
                    .submitLabel(.search)
                    .focused($isSearchFocused)
                    .onSubmit {
                        isSearchFocused = false
                    }

                if !searchQuery.isEmpty {
                    Button {
                        searchQuery = ""
                    } label: {
                        Image(systemName: "xmark.circle.fill")
                            .font(.system(size: 16))
                            .foregroundColor(lx.textTertiary)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("清空搜索")
                }
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            .background(lx.surfaceElevated)
            .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 18, style: .continuous)
                    .stroke(lx.hairline, lineWidth: 0.8)
            )

            Button("取消") {
                closeSearch()
            }
            .font(.system(size: 14, weight: .medium))
            .foregroundColor(lx.accent)
            .buttonStyle(.plain)
        }
        .padding(.horizontal, 18)
        .padding(.top, 10)
        .padding(.bottom, 6)
    }

    @ViewBuilder
    private func actionHeaderBar(displayedCount: Int) -> some View {
        HStack(spacing: 10) {
            if !tracks.isEmpty {
                if isFilteringActive {
                    if displayedCount > 0 {
                        Text("找到 \(displayedCount) 首匹配歌曲 · 点击播放将保留完整歌单队列")
                            .font(.system(size: 12, weight: .medium))
                            .foregroundColor(lx.textSecondary)
                    }
                } else {
                    Button {
                        onPlayTracks(tracks, 0)
                    } label: {
                        HStack(spacing: 6) {
                            Image(systemName: "play.fill")
                            Text("播放全部 (\(tracks.count))")
                        }
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundColor(lx.onAccent)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 9)
                        .background(lx.accent)
                        .clipShape(Capsule())
                    }
                }
            }

            if isLocalCollection {
                Button {
                    showAudioFileImporter = true
                } label: {
                    HStack(spacing: 5) {
                        Image(systemName: "plus")
                        Text("导入音频")
                    }
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundColor(lx.accent)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 9)
                    .background(lx.accentSoft)
                    .clipShape(Capsule())
                }

                Button {
                    onScanLocal?()
                } label: {
                    if isScanningLocal {
                        ProgressView().tint(lx.accent).frame(width: 32, height: 32)
                    } else {
                        Image(systemName: "arrow.clockwise")
                            .font(.system(size: 14, weight: .semibold))
                            .foregroundColor(lx.textPrimary)
                            .frame(width: 34, height: 34)
                            .background(lx.surfaceElevated)
                            .clipShape(Circle())
                    }
                }
            }

            Spacer()

            if canClearHistory && !tracks.isEmpty {
                Button("清空", role: .destructive) {
                    onClearHistory?()
                }
                .font(.system(size: 13, weight: .medium))
                .foregroundColor(lx.danger)
            }
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 12)
    }

    private var emptyCollectionCard: some View {
        GlassCard(cornerRadius: 18) {
            VStack(spacing: 8) {
                Image(systemName: isLocalCollection ? "folder.badge.plus" : "music.note.list")
                    .font(.system(size: 32))
                    .foregroundColor(lx.textTertiary)
                Text(isLocalCollection ? "尚未导入本地音频" : "暂无歌曲")
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundColor(lx.textPrimary)
                Text(
                    isLocalCollection
                        ? "点击上方“导入音频”从“文件”导入 FLAC / MP3 / M4A，或在“文件 → 我的 iPhone → 轻雪音乐 → LocalMusic”中放入音频后点刷新。"
                        : subtitle
                )
                .font(.system(size: 12))
                .foregroundColor(lx.textSecondary)
                .multilineTextAlignment(.center)
            }
            .frame(maxWidth: .infinity)
            .padding(28)
        }
        .padding(.horizontal, 18)
        .padding(.top, 20)
    }

    private var searchEmptyCard: some View {
        GlassCard(cornerRadius: 18) {
            VStack(spacing: 10) {
                Image(systemName: "magnifyingglass")
                    .font(.system(size: 28))
                    .foregroundColor(lx.textTertiary)
                Text("未找到匹配的歌曲")
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundColor(lx.textPrimary)
                Text("可尝试更换歌名、歌手或专辑关键词")
                    .font(.system(size: 12))
                    .foregroundColor(lx.textSecondary)
                    .multilineTextAlignment(.center)
                Button("清空搜索") {
                    searchQuery = ""
                }
                .font(.system(size: 13, weight: .semibold))
                .foregroundColor(lx.accent)
                .padding(.horizontal, 16)
                .padding(.vertical, 7)
                .background(lx.accentSoft)
                .clipShape(Capsule())
                .buttonStyle(.plain)
            }
            .frame(maxWidth: .infinity)
            .padding(28)
        }
        .padding(.horizontal, 18)
        .padding(.top, 20)
    }

    private func trackRow(for item: IndexedPlaylistTrack) -> some View {
        TrackListRow(
            track: item.track,
            index: item.originalIndex,
            isCurrent: item.track.id == currentTrackId,
            isPlaying: isPlaying,
            onTap: {
                isSearchFocused = false
                onPlayTracks(tracks, item.originalIndex)
            },
            onMore: {
                isSearchFocused = false
                onTrackMore(item.track)
            }
        )
        .id(item.id)
        .contextMenu {
            if canDeleteTracks, let onRemoveTrack {
                Button(role: .destructive) {
                    onRemoveTrack(item.track)
                } label: {
                    Label(isLocalCollection ? "删除本地文件" : "移出歌单", systemImage: "trash")
                }
            }
        }
    }

    private func toggleSearch() {
        if isSearchActive {
            closeSearch()
        } else {
            isSearchActive = true
            isSearchFocused = true
        }
    }

    private func closeSearch() {
        searchQuery = ""
        isSearchActive = false
        isSearchFocused = false
    }
}
