import Foundation

enum QueueNavigationOutcome: Equatable, Sendable {
    case switchTo(Int)
    case restartCurrent(message: String?)
    case stayAtBoundary(message: String)
    case stopAtEnd(message: String?)
    case noOp
}

private struct BoxedRandomNumberGenerator: RandomNumberGenerator {
    private var base: any RandomNumberGenerator

    init(_ base: any RandomNumberGenerator) {
        self.base = base
    }

    mutating func next() -> UInt64 {
        base.next()
    }
}

/// Pure playback queue navigation state machine shared by FloatingMiniPlayer, FullPlayerView,
/// lock-screen remote commands, and gapless preloading.
final class QueueNavigator {
    static let maxShuffleHistoryBehind = 200

    private var shuffleTimeline: [Int] = []
    private var shuffleCursor: Int = -1
    private var rng: BoxedRandomNumberGenerator

    init(rng: any RandomNumberGenerator = SystemRandomNumberGenerator()) {
        self.rng = BoxedRandomNumberGenerator(rng)
    }

    var shuffleHistoryDepth: Int {
        shuffleCursor > 0 ? shuffleCursor : 0
    }

    func reset() {
        shuffleTimeline.removeAll()
        shuffleCursor = -1
    }

    func onQueueReplaced(queueSize: Int, startIndex: Int, mode: RepeatMode) {
        reset()
        if mode == .shuffle && queueSize > 0 && startIndex >= 0 && startIndex < queueSize {
            buildFreshShuffleTimeline(queueSize: queueSize, startIndex: startIndex)
        }
    }

    func onModeChanged(queueSize: Int, currentIndex: Int, newMode: RepeatMode) {
        if newMode == .shuffle && queueSize > 0 && currentIndex >= 0 && currentIndex < queueSize {
            if isShuffleTimelineValid(queueSize: queueSize) && shuffleTimeline[shuffleCursor] == currentIndex {
                return
            }
            buildFreshShuffleTimeline(queueSize: queueSize, startIndex: currentIndex)
        } else {
            reset()
        }
    }

    func onManualSelectIndex(queueSize: Int, targetIndex: Int, mode: RepeatMode) {
        guard mode == .shuffle else { return }
        guard queueSize > 0 && targetIndex >= 0 && targetIndex < queueSize else {
            reset()
            return
        }
        guard isShuffleTimelineValid(queueSize: queueSize) else {
            buildFreshShuffleTimeline(queueSize: queueSize, startIndex: targetIndex)
            return
        }
        if shuffleTimeline[shuffleCursor] == targetIndex { return }

        var historyPrefix = Array(shuffleTimeline[0...shuffleCursor])
        historyPrefix.append(targetIndex)
        let upcoming = buildShuffledCycle(queueSize: queueSize, excludeIndex: targetIndex)
        shuffleTimeline = historyPrefix + upcoming
        shuffleCursor = historyPrefix.count - 1
        trimHistoryIfNeeded()
    }

    func onPromotedPreloadedNext(queueSize: Int, promotedIndex: Int, mode: RepeatMode) {
        guard mode == .shuffle else { return }
        guard queueSize > 0 && promotedIndex >= 0 && promotedIndex < queueSize else {
            reset()
            return
        }
        if isShuffleTimelineValid(queueSize: queueSize),
           shuffleCursor + 1 < shuffleTimeline.count,
           shuffleTimeline[shuffleCursor + 1] == promotedIndex {
            shuffleCursor += 1
            trimHistoryIfNeeded()
        } else {
            onManualSelectIndex(queueSize: queueSize, targetIndex: promotedIndex, mode: mode)
        }
    }

    func onTrackInsertedAsPlayNext(
        oldRemovedIndex: Int?,
        insertedIndex: Int,
        newCurrentIndex: Int,
        newQueueSize: Int,
        mode: RepeatMode
    ) {
        guard mode == .shuffle else { return }
        guard newQueueSize > 0,
              newCurrentIndex >= 0 && newCurrentIndex < newQueueSize,
              insertedIndex >= 0 && insertedIndex < newQueueSize else {
            reset()
            return
        }
        if shuffleTimeline.isEmpty ||
            shuffleCursor < 0 ||
            shuffleCursor >= shuffleTimeline.count ||
            (oldRemovedIndex != nil && (oldRemovedIndex! < 0 || oldRemovedIndex! >= newQueueSize)) {
            buildFreshShuffleTimeline(queueSize: newQueueSize, startIndex: newCurrentIndex)
            placePlayNextInShuffle(insertedIndex: insertedIndex)
            return
        }

        var remapped: [Int] = []
        remapped.reserveCapacity(shuffleTimeline.count + 1)
        var newCursor = shuffleCursor
        for i in 0..<shuffleTimeline.count {
            var idx = shuffleTimeline[i]
            if let removed = oldRemovedIndex {
                if idx == removed {
                    if i < shuffleCursor {
                        remapped.append(insertedIndex)
                    } else if i == shuffleCursor {
                        newCursor -= 1
                    }
                    continue
                }
                if idx > removed { idx -= 1 }
            }
            if idx >= insertedIndex { idx += 1 }
            if idx >= 0 && idx < newQueueSize {
                remapped.append(idx)
            } else if i <= shuffleCursor {
                newCursor -= 1
            }
        }

        shuffleTimeline = remapped
        shuffleCursor = newCursor
        collapseAdjacentDuplicates()

        if shuffleCursor < 0 || shuffleCursor >= shuffleTimeline.count || shuffleTimeline[shuffleCursor] != newCurrentIndex {
            buildFreshShuffleTimeline(queueSize: newQueueSize, startIndex: newCurrentIndex)
        }
        placePlayNextInShuffle(insertedIndex: insertedIndex)
        trimForwardIfNeeded(queueSize: newQueueSize)
    }

    func onTrackAppendedToQueue(
        appendedIndex: Int,
        currentIndex: Int,
        newQueueSize: Int,
        mode: RepeatMode
    ) {
        guard mode == .shuffle else { return }
        guard newQueueSize > 0,
              currentIndex >= 0 && currentIndex < newQueueSize,
              appendedIndex >= 0 && appendedIndex < newQueueSize else {
            reset()
            return
        }
        if newQueueSize <= 1 ||
            appendedIndex == currentIndex ||
            !isShuffleTimelineValid(queueSize: newQueueSize) ||
            shuffleTimeline[shuffleCursor] != currentIndex ||
            shuffleTimeline.contains(appendedIndex) {
            buildFreshShuffleTimeline(queueSize: newQueueSize, startIndex: currentIndex)
            return
        }
        let maxAhead = max(newQueueSize, Self.maxShuffleHistoryBehind)
        let upperBound = min(shuffleTimeline.count, shuffleCursor + maxAhead)
        let insertPos: Int
        if shuffleCursor + 1 >= upperBound {
            insertPos = upperBound
        } else {
            insertPos = Int.random(in: (shuffleCursor + 1)...upperBound, using: &rng)
        }
        shuffleTimeline.insert(appendedIndex, at: insertPos)
        trimForwardIfNeeded(queueSize: newQueueSize)
    }

    func onTrackRemovedFromQueue(
        removedIndex: Int,
        newCurrentIndex: Int,
        newQueueSize: Int,
        mode: RepeatMode
    ) {
        guard newQueueSize > 0 && newCurrentIndex >= 0 && newCurrentIndex < newQueueSize else {
            reset()
            return
        }
        guard mode == .shuffle else { return }
        if removedIndex < 0 || removedIndex > newQueueSize ||
            shuffleTimeline.isEmpty ||
            shuffleCursor < 0 ||
            shuffleCursor >= shuffleTimeline.count {
            buildFreshShuffleTimeline(queueSize: newQueueSize, startIndex: newCurrentIndex)
            return
        }

        var remapped: [Int] = []
        remapped.reserveCapacity(shuffleTimeline.count)
        var newCursor = shuffleCursor
        for i in 0..<shuffleTimeline.count {
            let idx = shuffleTimeline[i]
            if idx == removedIndex {
                if i <= shuffleCursor { newCursor -= 1 }
            } else {
                let mapped = idx > removedIndex ? (idx - 1) : idx
                if mapped >= 0 && mapped < newQueueSize {
                    remapped.append(mapped)
                } else if i <= shuffleCursor {
                    newCursor -= 1
                }
            }
        }

        shuffleTimeline = remapped
        shuffleCursor = newCursor
        collapseAdjacentDuplicates()

        if shuffleTimeline.isEmpty || shuffleCursor < 0 {
            buildFreshShuffleTimeline(queueSize: newQueueSize, startIndex: newCurrentIndex)
            return
        }

        if shuffleCursor >= shuffleTimeline.count {
            shuffleCursor = shuffleTimeline.count - 1
        }
        if shuffleTimeline[shuffleCursor] != newCurrentIndex {
            var preservedHistory: [Int] = []
            preservedHistory.reserveCapacity(shuffleCursor + 2)
            for i in 0...shuffleCursor {
                preservedHistory.append(shuffleTimeline[i])
            }
            if preservedHistory.last != newCurrentIndex {
                preservedHistory.append(newCurrentIndex)
            }
            let upcoming = buildShuffledCycle(queueSize: newQueueSize, excludeIndex: newCurrentIndex)
            shuffleTimeline = preservedHistory + upcoming
            shuffleCursor = preservedHistory.count - 1
            collapseAdjacentDuplicates()
            trimHistoryIfNeeded()
        }
        trimForwardIfNeeded(queueSize: newQueueSize)
    }

    func canSkipPrevious(queueSize: Int, currentIndex: Int, mode: RepeatMode) -> Bool {
        _ = mode
        return queueSize > 1 && currentIndex >= 0 && currentIndex < queueSize
    }

    func canSkipNext(queueSize: Int, currentIndex: Int, mode: RepeatMode) -> Bool {
        _ = mode
        return queueSize > 1 && currentIndex >= 0 && currentIndex < queueSize
    }

    func willAutoAdvanceOnEnd(queueSize: Int, currentIndex: Int, mode: RepeatMode) -> Bool {
        guard queueSize > 0 && currentIndex >= 0 && currentIndex < queueSize else { return false }
        switch mode {
        case .sequential:
            return currentIndex < queueSize - 1
        case .listLoop, .shuffle, .singleLoop:
            return true
        }
    }

    func peekNextIndexForAutoAdvance(queueSize: Int, currentIndex: Int, mode: RepeatMode) -> Int? {
        guard queueSize > 1 && currentIndex >= 0 && currentIndex < queueSize else { return nil }
        switch mode {
        case .singleLoop:
            return nil
        case .sequential:
            return (currentIndex + 1 < queueSize) ? (currentIndex + 1) : nil
        case .listLoop:
            return (currentIndex + 1) % queueSize
        case .shuffle:
            ensureUpcomingShuffleItem(queueSize: queueSize, currentIndex: currentIndex)
            let nextPos = shuffleCursor + 1
            return nextPos < shuffleTimeline.count ? shuffleTimeline[nextPos] : nil
        }
    }

    func peekNextIndexForFailureAutoSkip(queueSize: Int, currentIndex: Int, mode: RepeatMode) -> Int? {
        guard queueSize > 1 && currentIndex >= 0 && currentIndex < queueSize else { return nil }
        switch mode {
        case .sequential:
            return (currentIndex + 1 < queueSize) ? (currentIndex + 1) : nil
        case .listLoop, .singleLoop:
            return (currentIndex + 1) % queueSize
        case .shuffle:
            return peekNextIndexForAutoAdvance(queueSize: queueSize, currentIndex: currentIndex, mode: .shuffle)
        }
    }

    func navigateNextOnFailure(queueSize: Int, currentIndex: Int, mode: RepeatMode) -> QueueNavigationOutcome {
        guard queueSize > 1 && currentIndex >= 0 && currentIndex < queueSize else {
            return .stopAtEnd(message: nil)
        }
        switch mode {
        case .sequential:
            if currentIndex + 1 < queueSize {
                return .switchTo(currentIndex + 1)
            }
            return .stopAtEnd(message: nil)
        case .listLoop, .singleLoop:
            return .switchTo((currentIndex + 1) % queueSize)
        case .shuffle:
            ensureUpcomingShuffleItem(queueSize: queueSize, currentIndex: currentIndex)
            if shuffleCursor + 1 < shuffleTimeline.count {
                shuffleCursor += 1
                let target = shuffleTimeline[shuffleCursor]
                trimHistoryIfNeeded()
                return .switchTo(target)
            }
            return .stopAtEnd(message: nil)
        }
    }

    func navigateNext(
        queueSize: Int,
        currentIndex: Int,
        mode: RepeatMode,
        isAutoAdvance: Bool
    ) -> QueueNavigationOutcome {
        guard queueSize > 0 && currentIndex >= 0 && currentIndex < queueSize else {
            return .noOp
        }

        if queueSize == 1 {
            if isAutoAdvance && mode == .sequential {
                return .stopAtEnd(message: "顺序播放已结束")
            }
            return isAutoAdvance
                ? .restartCurrent(message: nil)
                : .restartCurrent(message: "当前队列仅 1 首，已重新播放")
        }

        switch mode {
        case .sequential:
            if currentIndex + 1 < queueSize {
                return .switchTo(currentIndex + 1)
            } else if isAutoAdvance {
                return .stopAtEnd(message: "顺序播放已结束")
            } else {
                return .switchTo(0)
            }
        case .listLoop:
            return .switchTo((currentIndex + 1) % queueSize)
        case .singleLoop:
            return isAutoAdvance
                ? .restartCurrent(message: nil)
                : .switchTo((currentIndex + 1) % queueSize)
        case .shuffle:
            ensureUpcomingShuffleItem(queueSize: queueSize, currentIndex: currentIndex)
            if shuffleCursor + 1 < shuffleTimeline.count {
                shuffleCursor += 1
                let target = shuffleTimeline[shuffleCursor]
                trimHistoryIfNeeded()
                return .switchTo(target)
            } else {
                return .restartCurrent(message: nil)
            }
        }
    }

    func navigatePrevious(
        queueSize: Int,
        currentIndex: Int,
        mode: RepeatMode,
        positionMs: Int64 = 0
    ) -> QueueNavigationOutcome {
        _ = positionMs
        guard queueSize > 0 && currentIndex >= 0 && currentIndex < queueSize else {
            return .noOp
        }

        if queueSize == 1 {
            return .restartCurrent(message: "当前队列仅 1 首，已重新播放")
        }

        switch mode {
        case .sequential, .listLoop, .singleLoop:
            let prevIdx = currentIndex <= 0 ? (queueSize - 1) : (currentIndex - 1)
            return .switchTo(prevIdx)
        case .shuffle:
            ensurePreviousShuffleItem(queueSize: queueSize, currentIndex: currentIndex)
            if shuffleCursor > 0 {
                shuffleCursor -= 1
                trimForwardIfNeeded(queueSize: queueSize)
                return .switchTo(shuffleTimeline[shuffleCursor])
            } else {
                return .restartCurrent(message: "当前队列仅 1 首，已重新播放")
            }
        }
    }

    private func isShuffleTimelineValid(queueSize: Int) -> Bool {
        guard !shuffleTimeline.isEmpty && shuffleCursor >= 0 && shuffleCursor < shuffleTimeline.count else {
            return false
        }
        return shuffleTimeline.allSatisfy { $0 >= 0 && $0 < queueSize }
    }

    private func ensureShuffleTimeline(queueSize: Int, currentIndex: Int) {
        if isShuffleTimelineValid(queueSize: queueSize) && shuffleTimeline[shuffleCursor] == currentIndex {
            return
        }
        buildFreshShuffleTimeline(queueSize: queueSize, startIndex: currentIndex)
    }

    private func ensureUpcomingShuffleItem(queueSize: Int, currentIndex: Int) {
        ensureShuffleTimeline(queueSize: queueSize, currentIndex: currentIndex)
        guard queueSize > 1 else { return }
        if shuffleCursor + 1 >= shuffleTimeline.count {
            let nextCycle = buildShuffledCycle(queueSize: queueSize, excludeFirst: currentIndex)
            shuffleTimeline.append(contentsOf: nextCycle)
            trimHistoryIfNeeded()
        }
    }

    private func ensurePreviousShuffleItem(queueSize: Int, currentIndex: Int) {
        ensureShuffleTimeline(queueSize: queueSize, currentIndex: currentIndex)
        guard queueSize > 1 else { return }
        if shuffleCursor <= 0 {
            let prevBatch = buildPreviousShuffleBatch(queueSize: queueSize, excludeLast: currentIndex)
            shuffleTimeline.insert(contentsOf: prevBatch, at: 0)
            shuffleCursor += prevBatch.count
        }
    }

    private func buildFreshShuffleTimeline(queueSize: Int, startIndex: Int) {
        shuffleTimeline = [startIndex]
        if queueSize > 1 {
            shuffleTimeline.append(contentsOf: buildShuffledCycle(queueSize: queueSize, excludeIndex: startIndex))
        }
        shuffleCursor = 0
    }

    /// Builds a bounded no-repeat backward shuffle batch of size `min(queueSize, maxShuffleHistoryBehind + 1)`
    /// whose last element is guaranteed to differ from `excludeLast`.
    /// Uses full Fisher-Yates for small queues and Robert Floyd's O(k) deterministic uniform sampling
    /// without replacement for large queues (> 201 tracks).
    private func buildPreviousShuffleBatch(queueSize: Int, excludeLast: Int) -> [Int] {
        let batchSize = min(queueSize, Self.maxShuffleHistoryBehind + 1)
        if batchSize == queueSize {
            return buildShuffledCycle(queueSize: queueSize, excludeLast: excludeLast)
        }
        var chosen = Set<Int>()
        chosen.reserveCapacity(batchSize * 2)
        var list: [Int] = []
        list.reserveCapacity(batchSize)
        for j in (queueSize - batchSize)..<queueSize {
            let t = Int.random(in: 0...j, using: &rng)
            if chosen.insert(t).inserted {
                list.append(t)
            } else {
                chosen.insert(j)
                list.append(j)
            }
        }
        if list.count > 1 {
            for i in stride(from: list.count - 1, through: 1, by: -1) {
                let j = Int.random(in: 0...i, using: &rng)
                if i != j {
                    list.swapAt(i, j)
                }
            }
            if list[list.count - 1] == excludeLast {
                let swapIdx = Int.random(in: 0..<(list.count - 1), using: &rng)
                list.swapAt(list.count - 1, swapIdx)
            }
        }
        return list
    }

    private func buildShuffledCycle(
        queueSize: Int,
        excludeIndex: Int? = nil,
        excludeFirst: Int? = nil,
        excludeLast: Int? = nil
    ) -> [Int] {
        var list: [Int] = []
        list.reserveCapacity(queueSize)
        for i in 0..<queueSize where i != excludeIndex {
            list.append(i)
        }
        if list.count > 1 {
            for i in stride(from: list.count - 1, through: 1, by: -1) {
                let j = Int.random(in: 0...i, using: &rng)
                if i != j {
                    list.swapAt(i, j)
                }
            }
        }
        if let excludeFirst, list.count > 1, list[0] == excludeFirst {
            let swapIdx = Int.random(in: 1..<list.count, using: &rng)
            list.swapAt(0, swapIdx)
        }
        if let excludeLast, list.count > 1, list[list.count - 1] == excludeLast {
            let swapIdx = Int.random(in: 0..<(list.count - 1), using: &rng)
            list.swapAt(list.count - 1, swapIdx)
        }
        return list
    }

    private func placePlayNextInShuffle(insertedIndex: Int) {
        guard shuffleCursor >= 0 && shuffleCursor < shuffleTimeline.count else { return }
        var i = shuffleTimeline.count - 1
        while i > shuffleCursor {
            if shuffleTimeline[i] == insertedIndex {
                shuffleTimeline.remove(at: i)
            }
            i -= 1
        }
        if shuffleTimeline[shuffleCursor] != insertedIndex {
            shuffleTimeline.insert(insertedIndex, at: shuffleCursor + 1)
        }
    }

    private func collapseAdjacentDuplicates() {
        guard shuffleTimeline.count > 1 else { return }
        var collapsed: [Int] = []
        collapsed.reserveCapacity(shuffleTimeline.count)
        var newCursor = shuffleCursor
        for i in 0..<shuffleTimeline.count {
            let v = shuffleTimeline[i]
            if let last = collapsed.last, last == v {
                if i <= shuffleCursor { newCursor -= 1 }
            } else {
                collapsed.append(v)
            }
        }
        shuffleTimeline = collapsed
        shuffleCursor = min(max(newCursor, -1), shuffleTimeline.count - 1)
    }

    private func trimHistoryIfNeeded() {
        if shuffleCursor > Self.maxShuffleHistoryBehind {
            let trimCount = shuffleCursor - Self.maxShuffleHistoryBehind
            shuffleTimeline.removeFirst(trimCount)
            shuffleCursor -= trimCount
        }
    }

    private func trimForwardIfNeeded(queueSize: Int) {
        let maxAhead = max(queueSize, Self.maxShuffleHistoryBehind)
        let maxAllowedCount = shuffleCursor + 1 + maxAhead
        if shuffleTimeline.count > maxAllowedCount {
            shuffleTimeline.removeLast(shuffleTimeline.count - maxAllowedCount)
        }
    }
}
