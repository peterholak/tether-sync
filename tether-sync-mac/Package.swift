// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "TetherSync",
    platforms: [.macOS(.v14)],
    targets: [
        // Everything that doesn't need a Mac framework
        .target(name: "TetherSyncCore"),
        .executableTarget(name: "TetherSync", dependencies: ["TetherSyncCore"]),
        .testTarget(name: "TetherSyncCoreTests", dependencies: ["TetherSyncCore"]),
        .testTarget(name: "TetherSyncTests", dependencies: ["TetherSync", "TetherSyncCore"]),
    ]
)
