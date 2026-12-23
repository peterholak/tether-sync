import SwiftUI
import TetherSyncCore

extension Quality {
    var label: String {
        switch self {
        case .good: "Good connection"
        case .slow: "Slow connection"
        case .down: "No internet"
        case .unknown: "Phone not connected"
        }
    }

    var color: Color {
        switch self {
        case .good: .green
        case .slow: .orange
        case .down: .red
        case .unknown: .secondary
        }
    }
}

extension SavedRecording {
    var formattedDate: String {
        Date(milliseconds: summary.start).formatted(date: .abbreviated, time: .shortened)
    }

    var title: String { summary.name.isEmpty ? formattedDate : summary.name }
}
