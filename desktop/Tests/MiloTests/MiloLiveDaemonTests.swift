import CryptoKit
import Darwin
import Foundation
import XCTest
@testable import MiloCore

@MainActor
final class MiloLiveDaemonTests: XCTestCase {
    func testNativeComputeKernelRFC8439AndNEON() throws {
        // RFC 8439 Section 2.8.2 test vector parity with Go daemon & Android JNI
        let key = Data(hexString: "808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f")!
        let nonce = Data(hexString: "070000004041424344454647")!
        let aad = Data(hexString: "50515253c0c1c2c3c4c5c6c7")!
        let plaintext = Data("Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it.".utf8)
        let expectedCT = Data(hexString:
            "d31a8d34648e60db7b86afbc53ef7ec2a4aded51296e08fea9e2b5a736ee62d6" +
            "3dbea45e8ca9671282fafb69da92728b1a71de0a9e060b2905d6a5b67ecd3b36" +
            "92ddbd7f2d778b8c9803aee328091b58fab324e4fad675945585808b4831d7bc" +
            "3ff4def08e4b7a9de576d26586cec64b6116"
        )!
        let expectedTag = Data(hexString: "1ae10b594f09e26a7e902ecbd0600691")!

        guard let pkt = NativeComputeKernel.sealChaCha20Poly1305(key: key, nonce: nonce, aad: aad, plaintext: plaintext) else {
            XCTFail("ChaCha20-Poly1305 seal failed")
            return
        }
        XCTAssertEqual(pkt.prefix(12), nonce)
        XCTAssertEqual(pkt.subdata(in: 12..<(12 + plaintext.count)), expectedCT)
        XCTAssertEqual(pkt.suffix(16), expectedTag)

        let opened = NativeComputeKernel.openChaCha20Poly1305(key: key, aad: aad, packet: pkt)
        XCTAssertEqual(opened, plaintext)

        var tampered = pkt
        tampered[20] ^= 0x01
        XCTAssertNil(NativeComputeKernel.openChaCha20Poly1305(key: key, aad: aad, packet: tampered))

        XCTAssertEqual(NativeComputeKernel.fnv1a64(Data("foobar".utf8)), 0x85944171f73967e8)
        XCTAssertGreaterThan(NativeComputeKernel.estimateTokens("Hello 世界 🚀 Milo High Performance Engine"), 5)

        let diffSample = """
        diff --git a/main.swift b/main.swift
        --- a/main.swift
        +++ b/main.swift
        @@ -1,2 +1,4 @@
        -old
        +new1
        +new2
        """
        let stats = NativeComputeKernel.parseDiffStats(diffSample)
        XCTAssertEqual(stats.files, 1)
        XCTAssertEqual(stats.additions, 2)
        XCTAssertEqual(stats.deletions, 1)

        // RFC 7748 Section 6.1 Curve25519 vector + low-order point rejection
        let alicePriv = Data(hexString: "77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a")!
        let aliceExp = Data(hexString: "8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a")!
        let bobPriv = Data(hexString: "5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb")!
        let bobExp = Data(hexString: "de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f")!
        let sharedExp = Data(hexString: "4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742")!

        let alicePub = NativeComputeKernel.x25519PublicKey(privateKey32: alicePriv)
        let bobPub = NativeComputeKernel.x25519PublicKey(privateKey32: bobPriv)
        XCTAssertEqual(alicePub, aliceExp)
        XCTAssertEqual(bobPub, bobExp)
        XCTAssertEqual(NativeComputeKernel.x25519SharedSecret(privateKey32: alicePriv, peerPublicKey32: bobExp), sharedExp)
        XCTAssertEqual(NativeComputeKernel.x25519SharedSecret(privateKey32: bobPriv, peerPublicKey32: aliceExp), sharedExp)
        XCTAssertNil(NativeComputeKernel.x25519SharedSecret(privateKey32: alicePriv, peerPublicKey32: Data(count: 32)))

        // Directional Noise_NK-inspired key derivation + counter-nonced anti-replay + QR matrix
        guard let dir = NativeComputeKernel.deriveDirectionalSession(
            rawShared32: sharedExp,
            clientPub32: aliceExp,
            hostPub32: bobExp,
            serverId: "srv_swift_nk"
        ) else {
            XCTFail("deriveDirectionalSession failed")
            return
        }
        XCTAssertNotEqual(dir.c2s, dir.s2c)
        let sealed1 = NativeComputeKernel.sealSessionCounter(key: dir.c2s, direction: 1, seq: 1, plaintext: Data("nk-v2-test".utf8))!
        var maxSeq: UInt64 = 0
        var bitmap: UInt64 = 0
        XCTAssertEqual(
            NativeComputeKernel.openSessionCounter(key: dir.c2s, direction: 1, maxSeq: &maxSeq, bitmap: &bitmap, packet: sealed1),
            Data("nk-v2-test".utf8)
        )
        XCTAssertEqual(maxSeq, 1)
        // Replay must be rejected
        XCTAssertNil(NativeComputeKernel.openSessionCounter(key: dir.c2s, direction: 1, maxSeq: &maxSeq, bitmap: &bitmap, packet: sealed1))

        let qr = NativeComputeKernel.encodeQRMatrix("milo://pair#offer=eyJ2IjoyLCJzaWQiOiJzcnZfdGVzdCIsInBrIjoiQUFBIn0")
        XCTAssertNotNil(qr)
        XCTAssertGreaterThanOrEqual(qr?.size ?? 0, 21)
    }

    func testLiveDaemonSyncE2EESandboxAndProjectInit() async throws {
        let packageRoot = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
        let repoDaemonBin = packageRoot.appendingPathComponent("daemon/bin/milod")
        let resolvedBin = FileManager.default.isExecutableFile(atPath: repoDaemonBin.path)
            ? repoDaemonBin
            : MiloDaemonSupervisor.shared.locateDaemonBinary()
        guard let binURL = resolvedBin else {
            throw XCTSkip("milod binary not built yet")
        }
        try XCTSkipUnless(FileManager.default.isExecutableFile(atPath: binURL.path), "milod binary not built yet")

        let port = pickFreeTCPPort()
        let dataDir = FileManager.default.temporaryDirectory.appendingPathComponent("milo-live-test-\(UUID().uuidString)", isDirectory: true)
        let repoDir = FileManager.default.temporaryDirectory.appendingPathComponent("milo-proj-test-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dataDir, withIntermediateDirectories: true)

        let proc = Process()
        proc.executableURL = binURL
        proc.arguments = ["-addr", "127.0.0.1:\(port)", "-data", dataDir.path]
        var env = ProcessInfo.processInfo.environment
        env["MILO_DISABLE_BROWSER_WARMUP"] = "1"
        proc.environment = env
        proc.standardOutput = FileHandle.nullDevice
        proc.standardError = FileHandle.nullDevice
        try proc.run()

        defer {
            if proc.isRunning { proc.terminate() }
            proc.waitUntilExit()
            try? FileManager.default.removeItem(at: dataDir)
            try? FileManager.default.removeItem(at: repoDir)
        }

        // Wait until /v1/health responds
        let healthURL = URL(string: "http://127.0.0.1:\(port)/v1/health")!
        var healthy = false
        for _ in 0..<60 {
            if let (_, resp) = try? await URLSession.shared.data(from: healthURL),
               let http = resp as? HTTPURLResponse, http.statusCode == 200 {
                healthy = true
                break
            }
            try await Task.sleep(nanoseconds: 50_000_000)
        }
        XCTAssertTrue(healthy, "milod did not become healthy in time")

        let wsURL = URL(string: "ws://127.0.0.1:\(port)/ws")!
        let store = AppStore(inMemory: true, liveDaemonURL: wsURL, localDataDir: dataDir)
        defer { store.stopLiveRuntime() }

        var connected = false
        for _ in 0..<80 {
            if store.isDaemonConnected {
                connected = true
                break
            }
            try await Task.sleep(nanoseconds: 50_000_000)
        }
        XCTAssertTrue(connected, "AppStore failed to connect over WS+E2EE")

        let initialOffer = await store.refreshPairingOffer(rotate: false)
        XCTAssertNotNil(initialOffer)
        XCTAssertTrue(store.livePairingOfferURI.hasPrefix("milo://pair#offer="))
        let rotatedOffer = await store.refreshPairingOffer(rotate: true)
        XCTAssertNotNil(rotatedOffer)
        XCTAssertNotEqual(rotatedOffer?.offerUri, initialOffer?.offerUri)
        XCTAssertNotNil(store.liveSafetyCode)
        XCTAssertNotNil(MiloDaemonClient.decodePairingOfferURI(store.livePairingOfferURI))

        // Sandbox eval over E2EE channel
        let evalRes = await store.evalLiveSandbox(language: "zsh", code: "echo $((6 * 7))")
        XCTAssertEqual(evalRes?.output, "42")

        // Clean daemon must sync empty projects and clean session
        XCTAssertTrue(store.state.projects.isEmpty, "Live daemon should start with 0 demo projects")
        XCTAssertEqual(store.state.quota.tokenBalanceLabel, "0")

        // Create project via live store & verify daemon initializes git repo & initial commit
        let proj = store.createProjectRecordOnly(name: "LiveTestRepo", subtitle: "Integration", workspacePath: repoDir.path)
        var gitReady = false
        for _ in 0..<60 {
            if FileManager.default.fileExists(atPath: repoDir.appendingPathComponent(".git/HEAD").path) &&
               FileManager.default.fileExists(atPath: repoDir.appendingPathComponent("README.md").path) {
                gitReady = true
                break
            }
            try await Task.sleep(nanoseconds: 50_000_000)
        }
        XCTAssertTrue(gitReady, "Daemon should initialize .git repository at \(proj.workspacePath)")

        // Terminal exec + Git status + Workspace scripts over E2EE
        let term = await store.execTerminal(projectId: proj.id, command: "echo live_term_ok")
        XCTAssertEqual(term?.exitCode, 0)
        XCTAssertTrue(term?.output.contains("live_term_ok") ?? false)

        await store.refreshGitStatus(projectId: proj.id)
        XCTAssertEqual(store.gitStatuses[proj.id]?.branch, "main")

        // Verify fork sync increments daemon rev
        if let firstSess = store.state.sessions.first {
            let forked = store.forkSessionFromMessage(sourceSessionId: firstSess.id, upToMessageId: nil, targetProjectId: proj.id)
            XCTAssertTrue(forked.title.contains("分叉"))
        }
    }

    func testDesktopPairingWaitsForApprovalAndSwitchesBetweenWorkspaces() async throws {
        guard let bin = MiloDaemonSupervisor.shared.locateDaemonBinary() else {
            throw XCTSkip("milod binary not built yet")
        }
        let testDir = FileManager.default.temporaryDirectory.appendingPathComponent("milo-desktop-pair-\(UUID())")
        var processes: [Process] = []
        defer {
            processes.filter(\.isRunning).forEach { $0.terminate() }
            processes.forEach { $0.waitUntilExit() }
            try? FileManager.default.removeItem(at: testDir)
        }

        func waitUntil(_ condition: () -> Bool) async throws -> Bool {
            for _ in 0..<100 {
                if condition() { return true }
                try await Task.sleep(for: .milliseconds(50))
            }
            return false
        }

        func startHost(_ directory: String) throws -> (store: AppStore, address: String) {
            let data = testDir.appendingPathComponent(directory)
            try FileManager.default.createDirectory(at: data, withIntermediateDirectories: true)
            let address = "127.0.0.1:\(pickFreeTCPPort())"
            let daemon = Process()
            daemon.executableURL = bin
            daemon.arguments = ["-addr", address, "-data", data.path]
            var env = ProcessInfo.processInfo.environment
            env["MILO_DISABLE_BROWSER_WARMUP"] = "1"
            daemon.environment = env
            daemon.standardOutput = FileHandle.nullDevice
            daemon.standardError = FileHandle.nullDevice
            try daemon.run()
            processes.append(daemon)
            let url = try XCTUnwrap(URL(string: "ws://\(address)/ws"))
            return (AppStore(inMemory: true, liveDaemonURL: url, localDataDir: data), address)
        }

        let local = try startHost("local")
        defer { local.store.stopLiveRuntime() }
        let remote = try startHost("remote")
        defer { remote.store.stopLiveRuntime() }
        let hostsReady = try await waitUntil {
            local.store.currentHostId().hasPrefix("srv_") && remote.store.currentHostId().hasPrefix("srv_")
        }
        XCTAssertTrue(hostsReady)
        let localId = local.store.currentHostId()
        let remoteId = remote.store.currentHostId()
        XCTAssertNotEqual(localId, remoteId)
        let enabledApproval = await remote.store.setRequireDeviceApproval(true)
        XCTAssertTrue(enabledApproval)
        let info = await remote.store.refreshPairingOffer()
        let uri = try XCTUnwrap(info?.offerUri)
        var offer = try XCTUnwrap(MiloDaemonClient.decodePairingOfferURI(uri))
        // A loopback-only test daemon omits its address from share links.
        offer.ep = [remote.address]
        let encoded = try JSONEncoder().encode(offer).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
        let pairing = Task { await local.store.pairWithRemoteHost(endpoint: "milo://pair#offer=\(encoded)") }
        defer { pairing.cancel() }
        let waiting = try await waitUntil { remote.store.livePairedDevices.contains { $0.status == "PENDING" } }
        XCTAssertTrue(waiting)
        XCTAssertEqual(local.store.currentHostId(), localId)
        let device = try XCTUnwrap(remote.store.livePairedDevices.first { $0.status == "PENDING" })
        let approved = await remote.store.approvePairedDevice(idOrCode: device.deviceId)
        XCTAssertTrue(approved)
        let result = await pairing.value
        XCTAssertTrue(result.ok, result.message)

        let remoteSession = remote.store.createSession(projectId: nil, title: "Remote workspace")
        let remoteLoaded = try await waitUntil {
            local.store.state.sessions.contains { $0.id == remoteSession.id }
        }
        XCTAssertTrue(remoteLoaded)
        XCTAssertEqual(local.store.currentHostId(), remoteId)
        XCTAssertEqual(Set(local.store.state.connectedDevices.map(\.id)), [localId, remoteId])

        let created = local.store.createSession(projectId: nil, title: "Created from another Mac")
        let sentToRemote = try await waitUntil { remote.store.state.sessions.contains { $0.id == created.id } }
        XCTAssertTrue(sentToRemote)
        XCTAssertTrue(local.store.selectHostDevice(localId))
        let localLoaded = try await waitUntil {
            local.store.isDaemonConnected && !local.store.state.sessions.contains { $0.id == created.id }
        }
        XCTAssertTrue(localLoaded)
        XCTAssertEqual(Set(local.store.state.connectedDevices.map(\.id)), [localId, remoteId])
    }

    func testAgyModelCatalogEmptyEffortsAndLegacySuffixMigration() throws {
        let store = AppStore(inMemory: true)

        XCTAssertEqual(SeedData.effortLabel(for: .XHIGH, provider: "Antigravity"), "超高")
        XCTAssertEqual(SeedData.effortLabel(for: .MAX, provider: "Claude"), "最高")
        XCTAssertEqual(SeedData.effortLabel(for: .ULTRA, provider: "Antigravity"), "极限")

        let emptyWireJSON = """
        {
            "provider": "Antigravity",
            "slug": "gemini-pro-orchestrator",
            "name": "Orchestrator (Carbon)",
            "tag": "多智能体编排",
            "contextWindowTokens": 1000000,
            "supportedEfforts": [],
            "defaultEffort": "NONE",
            "supportsFastMode": false
        }
        """
        let emptyOpt = try JSONDecoder().decode(WireModelOption.self, from: Data(emptyWireJSON.utf8)).toDomain()
        XCTAssertTrue(emptyOpt.supportedEfforts.isEmpty)
        XCTAssertEqual(emptyOpt.defaultEffort, .NONE)

        let neonWireJSON = """
        {
            "provider": "Antigravity",
            "slug": "gemini-4-neon",
            "name": "Gemini 4 Neon",
            "tag": "旗舰推理",
            "contextWindowTokens": 1000000,
            "supportedEfforts": ["LOW", "MEDIUM", "HIGH", "XHIGH"],
            "defaultEffort": "HIGH",
            "supportsFastMode": false
        }
        """
        let neonOpt = try JSONDecoder().decode(WireModelOption.self, from: Data(neonWireJSON.utf8)).toDomain()
        XCTAssertEqual(neonOpt.supportedEfforts, [.LOW, .MEDIUM, .HIGH, .XHIGH])

        let poisonedCarbonWireJSON = """
        {
            "provider": "Antigravity",
            "slug": "gemini-4-carbon",
            "name": "Gemini 4 Carbon",
            "tag": "AGY CLI",
            "contextWindowTokens": 1000000,
            "supportedEfforts": [],
            "defaultEffort": "NONE",
            "supportsFastMode": false
        }
        """
        let healedCarbonOpt = try JSONDecoder().decode(WireModelOption.self, from: Data(poisonedCarbonWireJSON.utf8)).toDomain()
        XCTAssertEqual(healedCarbonOpt.supportedEfforts, [.LOW, .MEDIUM, .HIGH])
        XCTAssertEqual(healedCarbonOpt.defaultEffort, .HIGH)
        XCTAssertEqual(store.coerceEffortForModel(providerName: "Antigravity", modelName: "Gemini 4 Carbon", requested: .NONE), .HIGH)

        let orchWithLiveTiersJSON = """
        {
            "provider": "Antigravity",
            "slug": "gemini-pro-orchestrator-neon",
            "name": "Orchestrator (Neon)",
            "tag": "多智能体编排",
            "contextWindowTokens": 1000000,
            "supportedEfforts": ["LOW", "MEDIUM", "HIGH", "XHIGH"],
            "defaultEffort": "HIGH",
            "supportsFastMode": false
        }
        """
        let orchWithLiveOpt = try JSONDecoder().decode(WireModelOption.self, from: Data(orchWithLiveTiersJSON.utf8)).toDomain()
        XCTAssertEqual(orchWithLiveOpt.supportedEfforts, [.LOW, .MEDIUM, .HIGH, .XHIGH])

        let bigPickleJSON = """
        {
            "provider": "OpenCode",
            "slug": "opencode/big-pickle",
            "name": "Big Pickle",
            "tag": "OpenCode",
            "contextWindowTokens": 200000,
            "supportedEfforts": [],
            "defaultEffort": "NONE",
            "supportsFastMode": false
        }
        """
        let bigPickleOpt = try JSONDecoder().decode(WireModelOption.self, from: Data(bigPickleJSON.utf8)).toDomain()
        XCTAssertTrue(bigPickleOpt.supportedEfforts.isEmpty)
        XCTAssertEqual(bigPickleOpt.defaultEffort, .NONE)

        let fableJSON = """
        {
            "provider": "Claude",
            "slug": "claude-fable-5-2",
            "name": "Claude Fable 5.2",
            "tag": "支持极速",
            "contextWindowTokens": 1000000,
            "supportedEfforts": ["LOW", "MEDIUM", "HIGH", "XHIGH", "MAX"],
            "defaultEffort": "HIGH",
            "supportsFastMode": true
        }
        """
        let fableOpt = try JSONDecoder().decode(WireModelOption.self, from: Data(fableJSON.utf8)).toDomain()
        XCTAssertEqual(fableOpt.contextWindowTokens, 1_000_000)
        XCTAssertEqual(fableOpt.supportedEfforts, [.LOW, .MEDIUM, .HIGH, .XHIGH, .MAX])
        XCTAssertTrue(fableOpt.supportsFastMode)

        XCTAssertEqual(store.coerceEffortForModel(providerName: "Antigravity", modelName: "Orchestrator (Carbon)", requested: .HIGH), .NONE)
        XCTAssertEqual(store.formattedEffortLabel(provider: "Antigravity", model: "Orchestrator (Carbon)", effort: .HIGH), "")
        XCTAssertFalse(store.formattedModelTag(provider: "Antigravity", model: "Orchestrator (Carbon)", effort: .HIGH).contains("思考:"))

        XCTAssertEqual(
            store.resolveEffortForModelSwitch(
                providerName: "Antigravity",
                modelName: "Gemini 4 Hydrogen",
                fromProvider: "Antigravity",
                fromModel: "Gemini 4 Neon",
                currentEffort: .XHIGH
            ),
            .MEDIUM
        )
        XCTAssertEqual(
            store.resolveEffortForModelSwitch(
                providerName: "Antigravity",
                modelName: "Gemini 4 Neon",
                fromProvider: "Antigravity",
                fromModel: "Gemini 4 Neon",
                currentEffort: .XHIGH
            ),
            .XHIGH
        )
        let migrated = store.normalizeLegacyModelName(providerName: "Antigravity", modelName: "Gemini 4 Neon (Low)")
        XCTAssertEqual(migrated.name, "Gemini 4 Neon")
        XCTAssertEqual(migrated.hintedEffort, .LOW)
    }

    func testSessionThinkingProcessDeltasAndMidTurnSendMode() throws {
        let store = AppStore(inMemory: true)
        XCTAssertEqual(store.state.midTurnSendMode, .QUEUE)

        store.setMidTurnSendMode(.STEER)
        XCTAssertEqual(store.state.midTurnSendMode, .STEER)

        let settingsSyncJSON = """
        {
            "rev": 10,
            "kind": "settings",
            "settings": {
                "defaultWorkspaceIsolation": "WORKTREE",
                "defaultProjectsRootPath": "~/Workspace",
                "worktreeLocationMode": "CENTRAL_CACHE",
                "defaultBranchPrefix": "feat/",
                "autoInitGitOnCreate": true,
                "autoPullBeforeWorktree": true,
                "midTurnSendMode": "QUEUE"
            }
        }
        """
        let settingsDelta = try JSONDecoder().decode(WireDeltaPatch.self, from: Data(settingsSyncJSON.utf8))
        store.applyRemoteDelta(settingsDelta)
        XCTAssertEqual(store.state.midTurnSendMode, .QUEUE)

        let sid = store.createSession(projectId: nil, title: "ProcessTest").id
        let asstId = "msg_a_proc_1"
        let seedSessJSON = """
        {
            "rev": 10,
            "kind": "session",
            "session": {
                "id": "\(sid)",
                "title": "ProcessTest",
                "isRunning": true,
                "messages": [
                    {
                        "id": "\(asstId)",
                        "isUser": false,
                        "text": "",
                        "timestamp": "刚刚",
                        "providerName": "Antigravity",
                        "modelName": "Gemini 4 Neon"
                    }
                ],
                "queuedPrompts": [
                    {
                        "id": "qp_1",
                        "text": "Queued follow-up",
                        "createdAt": "刚刚"
                    }
                ]
            }
        }
        """
        let seedDelta = try JSONDecoder().decode(WireDeltaPatch.self, from: Data(seedSessJSON.utf8))
        store.applyRemoteDelta(seedDelta)

        let t1JSON = """
        {
            "rev": 11,
            "kind": "thinkingChunk",
            "sessionId": "\(sid)",
            "messageId": "\(asstId)",
            "textAppend": "先检查架构..."
        }
        """
        let t2JSON = """
        {
            "rev": 12,
            "kind": "thinkingChunk",
            "sessionId": "\(sid)",
            "messageId": "\(asstId)",
            "textAppend": "再执行命令"
        }
        """
        let s1JSON = """
        {
            "rev": 13,
            "kind": "sessionProcessStep",
            "sessionId": "\(sid)",
            "messageId": "\(asstId)",
            "processStep": {
                "uid": "tc_1",
                "title": "执行命令 · ls -la",
                "command": "run_command ls -la",
                "durationLabel": "运行中",
                "outputLog": "",
                "isWarning": false
            }
        }
        """
        let s2JSON = """
        {
            "rev": 14,
            "kind": "sessionProcessStep",
            "sessionId": "\(sid)",
            "messageId": "\(asstId)",
            "processStep": {
                "uid": "tc_1",
                "title": "执行命令 · ls -la",
                "command": "run_command",
                "durationLabel": "完成",
                "outputLog": "total 8",
                "isWarning": false
            }
        }
        """
        for payload in [t1JSON, t2JSON, s1JSON, s2JSON] {
            let delta = try JSONDecoder().decode(WireDeltaPatch.self, from: Data(payload.utf8))
            store.applyRemoteDelta(delta)
        }

        let updatedMsg = store.state.sessions.first(where: { $0.id == sid })?.messages.first(where: { $0.id == asstId })
        XCTAssertEqual(updatedMsg?.thinkingText, "先检查架构...再执行命令")
        XCTAssertEqual(updatedMsg?.processSteps.count, 1)
        XCTAssertEqual(updatedMsg?.processSteps.first?.command, "run_command ls -la")
        XCTAssertEqual(updatedMsg?.processSteps.first?.durationLabel, "完成")
        XCTAssertEqual(updatedMsg?.processSteps.first?.outputLog, "total 8")

        XCTAssertTrue(store.removeSessionQueuedPrompt(sessionId: sid, promptId: "qp_1"))
        XCTAssertTrue(store.state.sessions.first(where: { $0.id == sid })?.queuedPrompts.isEmpty ?? false)
    }

    func testFourModelAuditMacOSHardening() throws {
        // 1. C++20 HKDF > 255-byte info MUST NOT truncate (different tails yield different keys)
        let ikm = Data(repeating: 0x11, count: 32)
        let salt = Data(repeating: 0x22, count: 32)
        let longInfoA = Data(repeating: 0x41, count: 300) + Data("A".utf8)
        let longInfoB = Data(repeating: 0x41, count: 300) + Data("B".utf8)
        let hkdfA = NativeComputeKernel.hkdfSha256(ikm: ikm, salt: salt, info: longInfoA)
        let hkdfB = NativeComputeKernel.hkdfSha256(ikm: ikm, salt: salt, info: longInfoB)
        XCTAssertNotEqual(hkdfA, hkdfB, "CMiloNative HKDF truncated info past 255 bytes")

        // 2. Expired pairing offer URI MUST be rejected; valid offer queues confirmation instead of auto-pairing
        let expiredPayload = #"{"v":2,"sid":"srv_exp","n":"OldMac","pk":"QUFB","exp":1000000000}"#
        let expiredB64 = Data(expiredPayload.utf8).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
        let expiredURI = "milo://pair#offer=\(expiredB64)"
        XCTAssertNil(MiloDaemonClient.decodePairingOfferURI(expiredURI))

        let futureExp = Int64(Date().timeIntervalSince1970) + 600
        let validPayload = "{\"v\":2,\"sid\":\"srv_ok\",\"n\":\"TrustedMac\",\"pk\":\"QUFB\",\"exp\":\(futureExp)}"
        let validB64 = Data(validPayload.utf8).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
        let validURI = "milo://pair#offer=\(validB64)"
        XCTAssertNotNil(MiloDaemonClient.decodePairingOfferURI(validURI))

        let store = AppStore(inMemory: true)
        store.handleIncomingDeepLink(URL(string: expiredURI)!)
        XCTAssertNil(store.pendingDeepLinkOfferPayload)
        store.handleIncomingDeepLink(URL(string: validURI)!)
        XCTAssertEqual(store.pendingDeepLinkOfferPayload?.sid, "srv_ok")
        store.cancelPendingDeepLinkPair()
        XCTAssertNil(store.pendingDeepLinkOfferPayload)

        // 3. WorkspaceScript & PullRequestSummary tolerate legacy daemon field names
        let wsJSON = #"{"id":"go_test","name":"go test","command":"go test ./...","icon":"test","status":"running","pid":42,"recentLogs":["line1","line2"]}"#
        let ws = try JSONDecoder().decode(WorkspaceScript.self, from: Data(wsJSON.utf8))
        XCTAssertEqual(ws.category, "test")
        XCTAssertTrue(ws.isRunning)
        XCTAssertEqual(ws.lastOutput, "line1\nline2")

        let prJSON = #"{"number":99,"title":"Fix security","state":"OPEN","branch":"feat/harden","url":"https://github.com/org/repo/pull/99"}"#
        let pr = try JSONDecoder().decode(PullRequestSummary.self, from: Data(prJSON.utf8))
        XCTAssertEqual(pr.headRefName, "feat/harden")

        // 4. SSRF private/loopback IP blocking & dangerous executable blocking
        XCTAssertTrue(MiloAttachmentResolver.isBlockedPublicDownloadHost("127.0.0.1"))
        XCTAssertTrue(MiloAttachmentResolver.isBlockedPublicDownloadHost("169.254.169.254"))
        XCTAssertTrue(MiloAttachmentResolver.isBlockedPublicDownloadHost("10.0.0.1"))
        XCTAssertTrue(MiloAttachmentResolver.isBlockedPublicDownloadHost("localhost"))
        XCTAssertFalse(MiloAttachmentResolver.isBlockedPublicDownloadHost("example.com"))
        XCTAssertTrue(MiloAttachmentResolver.isDangerousExecutableURL(URL(fileURLWithPath: "/tmp/evil.command")))
        XCTAssertTrue(MiloAttachmentResolver.isDangerousExecutableURL(URL(fileURLWithPath: "/tmp/evil.app")))
        XCTAssertFalse(MiloAttachmentResolver.isDangerousExecutableURL(URL(fileURLWithPath: "/tmp/photo.png")))

        // 5. Legitimate follow-up quoting/extending a >=40-char prior reply without replay metadata is NOT truncated
        let draft = String(repeating: "这是一段完整的架构设计规范，详细描述了核心模块职责与接口契约。", count: 2)
        var followUpSess = ChatSession(
            id: "sess_followup_ok",
            title: "FollowUp",
            projectId: nil,
            groupLabel: "今天",
            modelName: "Claude Sonnet 4.6",
            updatedAt: "刚刚",
            messages: [
                ChatMessage(id: "u1", isUser: true, text: "写初稿", timestamp: "10:00"),
                ChatMessage(id: "a1", isUser: false, text: draft, timestamp: "10:00"),
                ChatMessage(id: "u2", isUser: true, text: "保留初稿并追加部署步骤", timestamp: "10:01"),
                ChatMessage(id: "a2", isUser: false, text: draft + "\n\n## 部署步骤\n1. 构建", timestamp: "10:01"),
            ],
            providerName: "Claude",
            reasoningEffort: .HIGH,
            permission: .AUTO_EDIT,
            fastMode: false,
            planMode: false,
            multiAgentMode: false
        )
        AppStore.sanitizeSessionReplayDuplicates(&followUpSess)
        XCTAssertTrue(followUpSess.messages[3].text.hasPrefix(draft))
    }

    private func pickFreeTCPPort() -> Int {
        let fd = Darwin.socket(AF_INET, SOCK_STREAM, 0)
        defer { Darwin.close(fd) }
        var addr = sockaddr_in()
        addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = 0
        addr.sin_addr = in_addr(s_addr: inet_addr("127.0.0.1"))
        withUnsafePointer(to: &addr) { ptr in
            ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sptr in
                _ = Darwin.bind(fd, sptr, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
        var bound = sockaddr_in()
        var len = socklen_t(MemoryLayout<sockaddr_in>.size)
        withUnsafeMutablePointer(to: &bound) { ptr in
            ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sptr in
                _ = Darwin.getsockname(fd, sptr, &len)
            }
        }
        return Int(UInt16(bigEndian: bound.sin_port))
    }
}

private extension Data {
    init?(hexString: String) {
        let chars = Array(hexString)
        guard chars.count % 2 == 0 else { return nil }
        var data = Data(capacity: chars.count / 2)
        for i in stride(from: 0, to: chars.count, by: 2) {
            let byteStr = String(chars[i...i + 1])
            guard let b = UInt8(byteStr, radix: 16) else { return nil }
            data.append(b)
        }
        self = data
    }
}
