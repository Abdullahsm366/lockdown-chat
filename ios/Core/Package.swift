// swift-tools-version: 6.2
import PackageDescription

let package = Package(
    name: "LockdownCore",
    platforms: [.iOS(.v26), .macOS(.v26)],
    products: [.library(name: "LockdownCore", targets: ["LockdownCore"])],
    targets: [
        .target(name: "LockdownCore", linkerSettings: [.linkedLibrary("sqlite3")]),
        .testTarget(name: "LockdownCoreTests", dependencies: ["LockdownCore"], resources: [.copy("Resources/test-vectors.json")]),
    ],
    swiftLanguageModes: [.v5]
)
