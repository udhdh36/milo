// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "MiloDesktop",
    platforms: [
        .macOS(.v14)
    ],
    products: [
        .library(
            name: "MiloCore",
            targets: ["MiloCore"]
        ),
        .executable(
            name: "MiloMac",
            targets: ["MiloMac"]
        )
    ],
    targets: [
        .target(
            name: "CMiloNative",
            path: "Sources/CMiloNative",
            publicHeadersPath: "include"
        ),
        .target(
            name: "MiloCore",
            dependencies: ["CMiloNative"],
            path: "Sources/MiloCore"
        ),
        .executableTarget(
            name: "MiloMac",
            dependencies: ["MiloCore"],
            path: "Sources/MiloMac"
        ),
        .testTarget(
            name: "MiloTests",
            dependencies: ["MiloCore", "CMiloNative"],
            path: "Tests/MiloTests"
        )
    ],
    cxxLanguageStandard: .cxx20
)
