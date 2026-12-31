// swift-tools-version: 6.2
import PackageDescription

let package = Package(
    name: "LockdownCore",
    platforms: [.iOS(.v26), .macOS(.v26)],
    products: [.library(name: "LockdownCore", targets: ["LockdownCore"])],
    // Encrypts the whole database, and brings its own SQLite. This is 4.22.0
    dependencies: [.package(url: "https://github.com/sqlcipher/SQLCipher.swift.git", revision: "356aa093b6b29a66b015f6adb11cf08663504a48")],
    targets: [
        .target(name: "LockdownCore", dependencies: [.product(name: "SQLCipher", package: "SQLCipher.swift")]),
        .testTarget(name: "LockdownCoreTests", dependencies: ["LockdownCore"], resources: [.copy("Resources/test-vectors.json"), .copy("Resources/direct-vector.json"), .copy("Resources/device-vectors.json"), .copy("Resources/reports-valid.json"), .copy("Resources/reports-invalid.json")]),
    ],
    swiftLanguageModes: [.v5]
)
