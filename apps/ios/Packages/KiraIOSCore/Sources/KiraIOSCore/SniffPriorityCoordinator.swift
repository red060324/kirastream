import Foundation

public enum SniffPriorityError: Error, Equatable, Sendable {
    case preemptedByForeground
    case cancelled
}

/// Non-reentrant serial priority coordinator ensuring foreground anime playback sniffing
/// immediately preempts any in-flight background offline sniff and restores the background
/// queue once foreground sniffing completes.
///
/// Uses an explicit `NSLock` + FIFO `CheckedContinuation` queue instead of a bare Swift `actor`
/// to prevent `await` reentrancy races across concurrent foreground and background callers.
public final class SniffPriorityCoordinator: @unchecked Sendable {
    private let lock = NSLock()
    private var busy = false
    private var foregroundDemand = 0
    private var foregroundWaiters: [CheckedContinuation<Void, Never>] = []
    private var backgroundWaiters: [CheckedContinuation<Void, Never>] = []
    private var activeBackgroundPreempt: (() -> Void)?
    private var activeBackgroundWasPreempted = false

    public init() {}

    public var isForegroundPendingOrActive: Bool {
        lock.lock()
        defer { lock.unlock() }
        return foregroundDemand > 0
    }

    public func withForegroundPriority<T: Sendable>(
        _ operation: @Sendable () async throws -> T
    ) async throws -> T {
        await acquireForeground()
        defer { releaseForeground() }
        return try await operation()
    }

    public func withBackgroundSniff<T: Sendable>(
        onPreempted: (@Sendable () -> Void)? = nil,
        _ operation: @escaping @Sendable () async throws -> T
    ) async throws -> T {
        try await acquireBackground()
        if Task.isCancelled {
            releaseBackground()
            throw CancellationError()
        }

        let preemptFlag = PreemptFlag()
        let taskBox = CancellableTaskBox<T>()

        let alreadyPreempted = registerBackgroundPreempt {
            preemptFlag.markPreempted()
            taskBox.cancel()
            onPreempted?()
        }
        if alreadyPreempted {
            releaseBackground()
            onPreempted?()
            throw SniffPriorityError.preemptedByForeground
        }

        let innerTask = Task<T, Error> {
            try await operation()
        }
        taskBox.set(innerTask)

        defer {
            releaseBackground()
        }

        do {
            let value = try await withTaskCancellationHandler {
                try await innerTask.value
            } onCancel: {
                innerTask.cancel()
            }
            if preemptFlag.isPreempted {
                throw SniffPriorityError.preemptedByForeground
            }
            return value
        } catch {
            if preemptFlag.isPreempted {
                throw SniffPriorityError.preemptedByForeground
            }
            throw error
        }
    }

    private func registerBackgroundPreempt(_ handler: @escaping () -> Void) -> Bool {
        lock.withLock {
            if foregroundDemand > 0 {
                return true
            }
            activeBackgroundWasPreempted = false
            activeBackgroundPreempt = handler
            return false
        }
    }

    private func acquireForeground() async {
        await withCheckedContinuation { (cont: CheckedContinuation<Void, Never>) in
            lock.lock()
            foregroundDemand += 1
            let preempt = activeBackgroundPreempt
            if preempt != nil {
                activeBackgroundWasPreempted = true
            }
            if !busy {
                busy = true
                lock.unlock()
                preempt?()
                cont.resume()
            } else {
                foregroundWaiters.append(cont)
                lock.unlock()
                preempt?()
            }
        }
    }

    private func releaseForeground() {
        lock.lock()
        foregroundDemand = max(foregroundDemand - 1, 0)
        if !foregroundWaiters.isEmpty {
            let next = foregroundWaiters.removeFirst()
            lock.unlock()
            next.resume()
            return
        }
        if foregroundDemand == 0, !backgroundWaiters.isEmpty {
            let next = backgroundWaiters.removeFirst()
            lock.unlock()
            next.resume()
            return
        }
        busy = false
        lock.unlock()
    }

    private func acquireBackground() async throws {
        if Task.isCancelled { throw CancellationError() }
        await withCheckedContinuation { (cont: CheckedContinuation<Void, Never>) in
            lock.lock()
            if !busy && foregroundDemand == 0 {
                busy = true
                lock.unlock()
                cont.resume()
            } else {
                backgroundWaiters.append(cont)
                lock.unlock()
            }
        }
    }

    private func releaseBackground() {
        lock.lock()
        activeBackgroundPreempt = nil
        activeBackgroundWasPreempted = false
        if !foregroundWaiters.isEmpty {
            let next = foregroundWaiters.removeFirst()
            lock.unlock()
            next.resume()
            return
        }
        if foregroundDemand == 0, !backgroundWaiters.isEmpty {
            let next = backgroundWaiters.removeFirst()
            lock.unlock()
            next.resume()
            return
        }
        busy = false
        lock.unlock()
    }
}

private final class PreemptFlag: @unchecked Sendable {
    private let lock = NSLock()
    private var preempted = false

    func markPreempted() {
        lock.lock()
        preempted = true
        lock.unlock()
    }

    var isPreempted: Bool {
        lock.lock()
        defer { lock.unlock() }
        return preempted
    }
}

private final class CancellableTaskBox<T: Sendable>: @unchecked Sendable {
    private let lock = NSLock()
    private var task: Task<T, Error>?
    private var pendingCancel = false

    func set(_ task: Task<T, Error>) {
        lock.lock()
        self.task = task
        let shouldCancel = pendingCancel
        lock.unlock()
        if shouldCancel {
            task.cancel()
        }
    }

    func cancel() {
        lock.lock()
        pendingCancel = true
        let t = task
        lock.unlock()
        t?.cancel()
    }
}
