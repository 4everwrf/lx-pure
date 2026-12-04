import Foundation
import Network

struct EffectiveQualityDecision: Equatable, Sendable {
    let quality: AudioQuality
    let downgradedForCellular: Bool
}

final class NetworkQualityAdvisor: @unchecked Sendable {
    private var monitor: NWPathMonitor?
    private let queue = DispatchQueue(label: "com.lxpure.network.monitor")
    private let lock = NSLock()

    private var _isConnected = true
    private var _isMetered = false
    private var connectivityObservers: [UUID: @Sendable (Bool) -> Void] = [:]

    init(
        startMonitoring: Bool = true,
        initialConnected: Bool = true,
        initialMetered: Bool = false
    ) {
        self._isConnected = initialConnected
        self._isMetered = initialMetered
        if startMonitoring {
            let pathMonitor = NWPathMonitor()
            pathMonitor.pathUpdateHandler = { [weak self] path in
                guard let self else { return }
                let newConnected = (path.status == .satisfied)
                let usesWifiOrWired = path.usesInterfaceType(.wifi) || path.usesInterfaceType(.wiredEthernet)
                let newMetered: Bool
                if usesWifiOrWired {
                    newMetered = path.isExpensive || path.isConstrained
                } else {
                    newMetered = path.usesInterfaceType(.cellular) || path.isExpensive || path.isConstrained
                }
                self.lock.lock()
                let changed = (newConnected != self._isConnected)
                self._isConnected = newConnected
                self._isMetered = newMetered
                let handlers = changed ? Array(self.connectivityObservers.values) : []
                self.lock.unlock()
                for handler in handlers {
                    handler(newConnected)
                }
            }
            self.monitor = pathMonitor
            pathMonitor.start(queue: queue)
        }
    }

    deinit {
        monitor?.pathUpdateHandler = nil
        monitor?.cancel()
        lock.lock()
        connectivityObservers.removeAll()
        lock.unlock()
    }

    @discardableResult
    func addConnectivityObserver(_ handler: @escaping @Sendable (Bool) -> Void) -> UUID {
        let token = UUID()
        lock.lock()
        connectivityObservers[token] = handler
        lock.unlock()
        return token
    }

    func removeConnectivityObserver(_ token: UUID) {
        lock.lock()
        connectivityObservers.removeValue(forKey: token)
        lock.unlock()
    }

    func simulateConnectivityChangeForTesting(isConnected: Bool, isMetered: Bool? = nil) {
        lock.lock()
        let changed = (isConnected != _isConnected)
        _isConnected = isConnected
        if let isMetered {
            _isMetered = isMetered
        }
        let handlers = changed ? Array(connectivityObservers.values) : []
        lock.unlock()
        for handler in handlers {
            handler(isConnected)
        }
    }

    func isNetworkConnected() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        return _isConnected
    }

    func isMeteredNetwork() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        return _isMetered
    }

    func decideQuality(preferred: AudioQuality, cellularDataSaverEnabled: Bool) -> EffectiveQualityDecision {
        Self.decideQualityForNetwork(
            preferred: preferred,
            cellularDataSaverEnabled: cellularDataSaverEnabled,
            isMetered: isMeteredNetwork()
        )
    }

    static func decideQualityForNetwork(
        preferred: AudioQuality,
        cellularDataSaverEnabled: Bool,
        isMetered: Bool
    ) -> EffectiveQualityDecision {
        if cellularDataSaverEnabled && isMetered && preferred.priority > AudioQuality.q128k.priority {
            return EffectiveQualityDecision(quality: .q128k, downgradedForCellular: true)
        }
        return EffectiveQualityDecision(quality: preferred, downgradedForCellular: false)
    }
}
