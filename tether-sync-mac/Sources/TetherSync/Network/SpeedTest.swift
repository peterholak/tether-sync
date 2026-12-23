import Foundation

/// Downloads a small file to measure the speed of the connection.
final class SpeedTest: NSObject, URLSessionDataDelegate, @unchecked Sendable { // State is only used on `queue`
    private static let url = URL(string: "https://speed.cloudflare.com/__down?bytes=100000")!
    private static let timeout: TimeInterval = 10

    private let queue = OperationQueue()
    private var continuation: CheckedContinuation<Int?, Never>?
    private var session: URLSession?
    private var transferStart = ContinuousClock.now
    private var receivedBytes = 0

    /// Returns the speed in kbit/s, or nil if it could not be measured. A download that stalls
    /// counts with what it managed to transfer.
    static func run() async -> Int? {
        let test = SpeedTest()
        return await withCheckedContinuation { continuation in
            test.queue.addOperation { test.start(continuation) }
        }
    }

    private override init() {
        super.init()
        queue.maxConcurrentOperationCount = 1
    }

    private func start(_ continuation: CheckedContinuation<Int?, Never>) {
        self.continuation = continuation
        // A new session also means a new connection
        let configuration = URLSessionConfiguration.ephemeral
        configuration.urlCache = nil
        let session = URLSession(configuration: configuration, delegate: self, delegateQueue: queue)
        self.session = session
        session.dataTask(with: Self.url).resume()
        queue.schedule(after: .init(.now + Self.timeout)) { self.finish(self.speed) }
    }

    private var speed: Int {
        let milliseconds = max(transferStart.duration(to: .now) / .milliseconds(1), 1)
        return Int((Double(receivedBytes * 8) / milliseconds).rounded())
    }

    private func finish(_ kbps: Int?) {
        continuation?.resume(returning: kbps)
        continuation = nil
        session?.invalidateAndCancel()
        session = nil
    }

    func urlSession(
        _ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
        completionHandler: @escaping (URLSession.ResponseDisposition) -> Void
    ) {
        transferStart = .now
        completionHandler((response as? HTTPURLResponse)?.statusCode == 200 ? .allow : .cancel)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        receivedBytes += data.count
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: (any Error)?) {
        finish(error == nil ? speed : nil)
    }
}
