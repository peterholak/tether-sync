import Foundation

public struct SavedRecording: Identifiable, Equatable, Sendable {
    public var url: URL
    public var summary: RecordingSummary

    public var id: String { url.lastPathComponent }
}

/// The folder of recordings, with one `.jsonl` file for each.
public struct RecordingStore: Sendable {
    public let directory: URL

    public init(directory: URL) {
        self.directory = directory
    }

    /// Lists all recordings, newest first. Reads every file, so don't call it on the main thread.
    public func list() -> [SavedRecording] {
        let files = (try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)) ?? []
        return files
            .filter { $0.pathExtension == "jsonl" }
            .compactMap { url in
                guard let contents = try? Data(contentsOf: url) else { return nil }
                return summarize(parseRecording(contents)).map { SavedRecording(url: url, summary: $0) }
            }
            .sorted { $0.summary.start > $1.summary.start }
    }

    public func loadRoute(of recording: SavedRecording) throws -> [RouteStretch] {
        route(of: parseRecording(try Data(contentsOf: recording.url)))
    }

    /// Creates an empty file for a new recording. Fails instead of overwriting an existing one.
    func createFile(at time: Date) throws -> URL {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let name = time.formatted(Date.ISO8601FormatStyle(includingFractionalSeconds: true))
            .replacing(":", with: "-")
            .replacing(".", with: "-")
        let url = directory.appending(path: "\(name).jsonl")
        try Data().write(to: url, options: .withoutOverwriting)
        return url
    }
}
