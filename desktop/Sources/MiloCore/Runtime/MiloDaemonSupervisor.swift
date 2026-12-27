import Foundation
import os

public final class MiloDaemonSupervisor: @unchecked Sendable {
    public static let shared = MiloDaemonSupervisor()

    private struct State: @unchecked Sendable {
        var ownedProcess: Process?
        var activePort: Int = 8787
        var supervisedPort: Int? = nil
        var starting = false
    }

    private let stateLock = OSAllocatedUnfairLock(initialState: State())

    private init() {}

    public func currentPort() -> Int {
        stateLock.withLock { $0.activePort }
    }

    public func baseHTTPURL(port: Int? = nil) -> URL {
        let p = port ?? currentPort()
        return URL(string: "http://127.0.0.1:\(p)")!
    }

    public func baseWSURL(port: Int? = nil) -> URL {
        let p = port ?? currentPort()
        return URL(string: "ws://127.0.0.1:\(p)/ws")!
    }

    public func ensureRunning(port: Int = 8787) async -> Bool {
        stateLock.withLock {
            $0.activePort = port
            $0.supervisedPort = port
        }

        if await isHealthy(port: port) {
            return true
        }

        let alreadyStarting: Bool = stateLock.withLock { st in
            if st.starting {
                return true
            }
            st.starting = true
            return false
        }
        if alreadyStarting {
            return await waitUntilHealthy(port: port, timeoutSeconds: 3.5)
        }

        defer {
            stateLock.withLock { $0.starting = false }
        }

        if let binURL = locateDaemonBinary() {
            spawnProcess(executableURL: binURL, port: port)
            if await waitUntilHealthy(port: port, timeoutSeconds: 4.0) {
                return true
            }
        }
        return await isHealthy(port: port)
    }

    public func ensureRunningIfSupervised(for url: URL) async {
        let host = (url.host ?? "").lowercased()
        let isLoopback = host == "127.0.0.1" || host == "localhost" || host == "::1"
        guard isLoopback else { return }
        let targetPort = url.port ?? 8787
        let matchesSupervised = stateLock.withLock { $0.supervisedPort == targetPort }
        guard matchesSupervised else { return }
        _ = await ensureRunning(port: targetPort)
    }

    public func terminateIfOwned() {
        let proc: Process? = stateLock.withLock { st in
            let p = st.ownedProcess
            st.ownedProcess = nil
            return p
        }
        if let proc, proc.isRunning {
            proc.terminate()
        }
    }

    private func spawnProcess(executableURL: URL, port: Int) {
        stateLock.withLock { st in
            if let existing = st.ownedProcess, existing.isRunning {
                return
            }
            let process = Process()
            process.executableURL = executableURL
            process.arguments = ["-addr", "0.0.0.0:\(port)"]
            var env = ProcessInfo.processInfo.environment
            let home = FileManager.default.homeDirectoryForCurrentUser.path
            let existingPath = env["PATH"] ?? "/usr/bin:/bin"
            env["PATH"] = "\(home)/.local/bin:/opt/homebrew/bin:/usr/local/bin:\(existingPath)"
            process.environment = env

            let logDir = FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent(".milo", isDirectory: true)
            let logFile = Self.prepareSecureDaemonLogFile(in: logDir)
            var openedLogHandle: FileHandle? = nil
            if let handle = try? FileHandle(forWritingTo: logFile) {
                _ = try? handle.seekToEnd()
                process.standardOutput = handle
                process.standardError = handle
                openedLogHandle = handle
            } else {
                process.standardOutput = FileHandle.nullDevice
                process.standardError = FileHandle.nullDevice
            }

            do {
                try process.run()
                st.ownedProcess = process
            } catch {
                st.ownedProcess = nil
            }
            try? openedLogHandle?.close()
        }
    }

    internal static func prepareSecureDaemonLogFile(in logDir: URL) -> URL {
        let fm = FileManager.default
        try? fm.createDirectory(
            at: logDir,
            withIntermediateDirectories: true,
            attributes: [.posixPermissions: 0o700]
        )
        try? fm.setAttributes([.posixPermissions: 0o700], ofItemAtPath: logDir.path)
        let logFile = logDir.appendingPathComponent("milod.log")
        if !fm.fileExists(atPath: logFile.path) {
            fm.createFile(
                atPath: logFile.path,
                contents: nil,
                attributes: [.posixPermissions: 0o600]
            )
        }
        try? fm.setAttributes([.posixPermissions: 0o600], ofItemAtPath: logFile.path)
        return logFile
    }

    private func waitUntilHealthy(port: Int, timeoutSeconds: TimeInterval) async -> Bool {
        let deadline = Date().addingTimeInterval(timeoutSeconds)
        while Date() < deadline {
            if await isHealthy(port: port) {
                return true
            }
            try? await Task.sleep(nanoseconds: 50_000_000)
        }
        return false
    }

    public func isHealthy(port: Int = 8787) async -> Bool {
        guard let url = URL(string: "http://127.0.0.1:\(port)/v1/health") else { return false }
        var req = URLRequest(url: url)
        req.timeoutInterval = 0.8
        do {
            let (_, resp) = try await URLSession.shared.data(for: req)
            if let http = resp as? HTTPURLResponse {
                return (200...299).contains(http.statusCode)
            }
        } catch {}
        return false
    }

    public func locateDaemonBinary() -> URL? {
        let fm = FileManager.default
        let home = fm.homeDirectoryForCurrentUser
        var candidates: [URL] = []
        let isAppBundle = Bundle.main.bundlePath.hasSuffix(".app")

        if let execURL = Bundle.main.executableURL {
            candidates.append(execURL.deletingLastPathComponent().appendingPathComponent("milod"))
        }
        if !isAppBundle {
            if let envBin = ProcessInfo.processInfo.environment["MILO_DAEMON_BIN"], !envBin.isEmpty {
                candidates.append(URL(fileURLWithPath: envBin))
            }
            let cwd = URL(fileURLWithPath: fm.currentDirectoryPath, isDirectory: true)
            var ancestor = cwd
            for _ in 0..<4 {
                candidates.append(ancestor.appendingPathComponent("daemon/bin/milod"))
                candidates.append(ancestor.appendingPathComponent("bin/milod"))
                ancestor = ancestor.deletingLastPathComponent()
            }
        }
        candidates.append(home.appendingPathComponent(".local/bin/milod"))
        candidates.append(URL(fileURLWithPath: "/opt/homebrew/bin/milod"))
        candidates.append(URL(fileURLWithPath: "/usr/local/bin/milod"))

        for c in candidates {
            if fm.isExecutableFile(atPath: c.path) {
                return c
            }
        }
        return nil
    }
}
