import MapKit
import SwiftUI
import TetherSyncCore

/// Draws recordings on a map, coloured by quality.
struct MapView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.controlActiveState) private var controlActiveState
    @State private var shownIDs: Set<SavedRecording.ID> = []
    @State private var routes: [SavedRecording.ID: LoadedRoute] = [:]
    @State private var camera: MapCameraPosition = .automatic
    @State private var isFirstLoad = true

    private struct LoadedRoute {
        var recording: SavedRecording
        var stretches: [RouteStretch]
    }

    /// Something to draw, in the order it's drawn in.
    private struct Line: Identifiable {
        var id: String
        var recording: SavedRecording
        var stretch: RouteStretch
    }

    var body: some View {
        NavigationSplitView {
            sidebar
                .navigationSplitViewColumnWidth(min: 220, ideal: 280)
        } detail: {
            map
        }
        .task { await refresh() }
        // Picks up new data when returning to this window
        .onChange(of: controlActiveState) { _, state in
            if state == .key { Task { await refresh() } }
        }
    }

    private var sidebar: some View {
        List(model.recordings) { recording in
            Toggle(isOn: isShown(recording)) {
                Text(recording.title)
                Text(details(of: recording)).lineLimit(2)
            }
            if shownIDs.contains(recording.id) {
                ForEach(recording.summary.dropouts, id: \.start) { dropout in
                    dropoutButton(dropout)
                }
            }
        }
        // Otherwise a new recording at the top ends up scrolled out of view
        .id(model.recordings.first?.id)
        .overlay {
            if model.recordings.isEmpty {
                ContentUnavailableView(
                    "Nothing recorded yet", systemImage: "map",
                    description: Text("Start a recording in the main window during a trip.")
                )
            }
        }
    }

    private func dropoutButton(_ dropout: Segment) -> some View {
        let positions = [dropout.from, dropout.to].compactMap { $0 }
        return Button {
            show(positions, minimumMeters: 1000)
        } label: {
            VStack(alignment: .leading) {
                Text("\(formatTime(dropout.start)), \(formatDuration(dropout.duration))"
                    + (positions.isEmpty ? " (unknown place)" : ""))
                if !dropout.networks.isEmpty {
                    Text(dropout.networks.joined(separator: ", "))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
        }
        .buttonStyle(.plain)
        .foregroundStyle(positions.isEmpty ? Color.secondary : .red)
        .disabled(positions.isEmpty)
        .padding(.leading, 20)
    }

    private var map: some View {
        let lines = lines
        return Map(position: $camera) {
            ForEach(lines) { line in
                MapPolyline(coordinates: line.stretch.points.map(\.coordinate))
                    .stroke(line.stretch.quality.color.opacity(0.8), style: line.stretch.quality.strokeStyle)
            }
            // Short dropouts, or ones without movement, would be too small to see as a line
            ForEach(lines.filter { $0.stretch.quality == .down }) { line in
                Annotation("", coordinate: line.stretch.points[0].coordinate) {
                    Circle()
                        .fill(.red)
                        .stroke(.white, lineWidth: 1.5)
                        .frame(width: 12, height: 12)
                        .help("\(line.recording.title): no internet, \(formatTime(line.stretch.start)), \(formatDuration(line.stretch.duration))")
                }
            }
        }
        .mapControls {
            MapZoomStepper()
            MapScaleView()
        }
        .overlay(alignment: .bottomLeading) { legend }
    }

    private var legend: some View {
        VStack(alignment: .leading, spacing: 6) {
            ForEach(Quality.drawingOrder.reversed(), id: \.self) { quality in
                HStack {
                    Path { $0.addLines([CGPoint(x: 0, y: 5), CGPoint(x: 24, y: 5)]) }
                        .stroke(quality.color, style: quality.strokeStyle)
                        .frame(width: 24, height: 10)
                    Text(quality.label)
                }
            }
        }
        .padding(10)
        .background(.regularMaterial, in: .rect(cornerRadius: 8))
        // Leaves room for Apple's logo and legal link
        .padding(.leading, 12)
        .padding(.bottom, 32)
    }

    /// The most important qualities come last, so that a dropout stays visible under other recordings.
    private var lines: [Line] {
        let all = shownIDs.sorted().compactMap { routes[$0] }.flatMap { route in
            route.stretches.enumerated().map { i, stretch in
                Line(id: "\(route.recording.id)/\(i)", recording: route.recording, stretch: stretch)
            }
        }
        return Quality.drawingOrder.flatMap { quality in all.filter { $0.stretch.quality == quality } }
    }

    private func isShown(_ recording: SavedRecording) -> Binding<Bool> {
        Binding {
            shownIDs.contains(recording.id)
        } set: { isShown in
            if isShown {
                shownIDs.insert(recording.id)
            } else {
                shownIDs.remove(recording.id)
            }
            Task {
                await loadRoutes()
                showAll()
            }
        }
    }

    private func refresh() async {
        await model.refreshRecordings()
        if isFirstLoad, let newest = model.recordings.first {
            isFirstLoad = false
            shownIDs = [newest.id]
            await loadRoutes()
            showAll()
        } else {
            await loadRoutes()
        }
    }

    /// Loads the shown routes that aren't loaded yet, or have grown because they're still being recorded.
    private func loadRoutes() async {
        let store = model.recorder.store
        for recording in model.recordings
        where shownIDs.contains(recording.id) && routes[recording.id]?.recording != recording {
            let stretches = await Task.detached { try? store.loadRoute(of: recording) }.value
            routes[recording.id] = LoadedRoute(recording: recording, stretches: stretches ?? [])
        }
    }

    private func showAll() {
        show(lines.flatMap(\.stretch.points), minimumMeters: 500)
    }

    private func show(_ positions: [Position], minimumMeters: Double) {
        guard let first = positions.first else { return }
        let bounds = positions
            .map { MKMapRect(origin: MKMapPoint($0.coordinate), size: MKMapSize()) }
            .reduce(MKMapRect.null) { $0.union($1) }
        let minimumSize = minimumMeters * MKMapPointsPerMeterAtLatitude(first.lat)
        let width = max(bounds.width * 1.2, minimumSize)
        let height = max(bounds.height * 1.2, minimumSize)
        withAnimation {
            camera = .rect(MKMapRect(x: bounds.midX - width / 2, y: bounds.midY - height / 2, width: width, height: height))
        }
    }

    private func details(of recording: SavedRecording) -> String {
        let summary = recording.summary
        return [
            summary.name.isEmpty ? nil : recording.formattedDate,
            formatDuration(summary.duration),
            "\(summary.dropouts.count) dropout\(summary.dropouts.count == 1 ? "" : "s")",
            summary.fixCount == 0 ? "no locations" : nil,
        ]
        .compactMap { $0 }
        .joined(separator: ", ")
    }

    private func formatTime(_ t: Milliseconds) -> String {
        Date(milliseconds: t).formatted(date: .omitted, time: .shortened)
    }
}

private extension Position {
    var coordinate: CLLocationCoordinate2D { CLLocationCoordinate2D(latitude: lat, longitude: lon) }
}

private extension Quality {
    static let drawingOrder: [Quality] = [.unknown, .good, .slow, .down]

    var strokeStyle: StrokeStyle {
        switch self {
        case .unknown: StrokeStyle(lineWidth: 3, lineCap: .round, dash: [4, 8])
        case .good: StrokeStyle(lineWidth: 4, lineCap: .round, lineJoin: .round)
        case .slow: StrokeStyle(lineWidth: 6, lineCap: .round, lineJoin: .round)
        case .down: StrokeStyle(lineWidth: 8, lineCap: .round, lineJoin: .round)
        }
    }
}
