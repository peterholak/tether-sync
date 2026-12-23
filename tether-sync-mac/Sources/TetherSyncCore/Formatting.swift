public func formatDuration(_ duration: Milliseconds) -> String {
    let seconds = (duration + 500) / 1000
    let minutes = seconds / 60
    let hours = minutes / 60
    if hours > 0 { return "\(hours) h \(minutes % 60) min" }
    if minutes > 0 { return "\(minutes) min \(seconds % 60) s" }
    return "\(seconds) s"
}
