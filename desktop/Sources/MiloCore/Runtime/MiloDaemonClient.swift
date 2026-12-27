import CMiloNative
import CryptoKit
import Foundation
import os
import Security

public enum NativeComputeKernel {
    public static var neonEnabled: Bool {
        milo_neon_enabled() != 0
    }

    public static func estimateTokens(_ text: String) -> Int {
        guard !text.isEmpty else { return 0 }
        if let fast = text.utf8.withContiguousStorageIfAvailable({ ptr -> Int in
            guard let base = ptr.baseAddress else { return 0 }
            return Int(milo_estimate_tokens_utf8(base, ptr.count))
        }) {
            return fast
        }
        var copy = text
        return copy.withUTF8 { ptr in
            guard let base = ptr.baseAddress else { return 0 }
            return Int(milo_estimate_tokens_utf8(base, ptr.count))
        }
    }

    public static func fnv1a64(_ data: Data) -> UInt64 {
        data.withUnsafeBytes { raw in
            let ptr = raw.bindMemory(to: UInt8.self).baseAddress
            return milo_fnv1a64(ptr, raw.count)
        }
    }

    public static func parseDiffStats(_ diffText: String) -> (files: Int, additions: Int, deletions: Int) {
        guard !diffText.isEmpty else { return (0, 0, 0) }
        var f: UInt32 = 0
        var a: UInt32 = 0
        var d: UInt32 = 0
        let ran = diffText.utf8.withContiguousStorageIfAvailable { ptr -> Bool in
            milo_parse_diff_stats(ptr.baseAddress, ptr.count, &f, &a, &d)
            return true
        }
        if ran == nil {
            var copy = diffText
            copy.withUTF8 { ptr in
                milo_parse_diff_stats(ptr.baseAddress, ptr.count, &f, &a, &d)
            }
        }
        return (Int(f), Int(a), Int(d))
    }

    public static func hkdfSha256(ikm: Data, salt: Data, info: Data) -> Data {
        var out = Data(count: 32)
        out.withUnsafeMutableBytes { outRaw in
            ikm.withUnsafeBytes { ikmRaw in
                salt.withUnsafeBytes { saltRaw in
                    info.withUnsafeBytes { infoRaw in
                        milo_hkdf_sha256(
                            ikmRaw.bindMemory(to: UInt8.self).baseAddress, ikm.count,
                            saltRaw.bindMemory(to: UInt8.self).baseAddress, salt.count,
                            infoRaw.bindMemory(to: UInt8.self).baseAddress, info.count,
                            outRaw.bindMemory(to: UInt8.self).baseAddress
                        )
                    }
                }
            }
        }
        return out
    }

    public static func x25519PublicKey(privateKey32: Data) -> Data? {
        guard privateKey32.count == 32 else { return nil }
        var pub = Data(count: 32)
        privateKey32.withUnsafeBytes { privRaw in
            pub.withUnsafeMutableBytes { pubRaw in
                milo_x25519_public_key(
                    privRaw.bindMemory(to: UInt8.self).baseAddress,
                    pubRaw.bindMemory(to: UInt8.self).baseAddress
                )
            }
        }
        return pub
    }

    public static func x25519SharedSecret(privateKey32: Data, peerPublicKey32: Data) -> Data? {
        guard privateKey32.count == 32, peerPublicKey32.count == 32 else { return nil }
        var shared = Data(count: 32)
        let ok = privateKey32.withUnsafeBytes { privRaw in
            peerPublicKey32.withUnsafeBytes { peerRaw in
                shared.withUnsafeMutableBytes { outRaw in
                    milo_x25519_shared_secret(
                        privRaw.bindMemory(to: UInt8.self).baseAddress,
                        peerRaw.bindMemory(to: UInt8.self).baseAddress,
                        outRaw.bindMemory(to: UInt8.self).baseAddress
                    )
                }
            }
        }
        return ok ? shared : nil
    }

    public static func sealChaCha20Poly1305(key: Data, nonce: Data, aad: Data = Data(), plaintext: Data) -> Data? {
        guard key.count == 32, nonce.count == 12 else { return nil }
        var out = Data(count: plaintext.count + 28)
        let written: Int = out.withUnsafeMutableBytes { outRaw in
            key.withUnsafeBytes { keyRaw in
                nonce.withUnsafeBytes { nonceRaw in
                    aad.withUnsafeBytes { aadRaw in
                        plaintext.withUnsafeBytes { ptRaw in
                            Int(milo_chacha20_poly1305_seal(
                                keyRaw.bindMemory(to: UInt8.self).baseAddress,
                                nonceRaw.bindMemory(to: UInt8.self).baseAddress,
                                aad.isEmpty ? nil : aadRaw.bindMemory(to: UInt8.self).baseAddress, aad.count,
                                plaintext.isEmpty ? nil : ptRaw.bindMemory(to: UInt8.self).baseAddress, plaintext.count,
                                outRaw.bindMemory(to: UInt8.self).baseAddress
                            ))
                        }
                    }
                }
            }
        }
        guard written > 0 else { return nil }
        return out.prefix(written)
    }

    public static func openChaCha20Poly1305(key: Data, aad: Data = Data(), packet: Data) -> Data? {
        guard key.count == 32, packet.count >= 28 else { return nil }
        var out = Data(count: packet.count - 28)
        let decLen: Int64 = out.withUnsafeMutableBytes { outRaw in
            key.withUnsafeBytes { keyRaw in
                aad.withUnsafeBytes { aadRaw in
                    packet.withUnsafeBytes { pktRaw in
                        milo_chacha20_poly1305_open(
                            keyRaw.bindMemory(to: UInt8.self).baseAddress,
                            aad.isEmpty ? nil : aadRaw.bindMemory(to: UInt8.self).baseAddress, aad.count,
                            pktRaw.bindMemory(to: UInt8.self).baseAddress, packet.count,
                            outRaw.bindMemory(to: UInt8.self).baseAddress
                        )
                    }
                }
            }
        }
        guard decLen >= 0 else { return nil }
        return out.prefix(Int(decLen))
    }

    public static func deriveDirectionalSession(
        rawShared32: Data,
        clientPub32: Data,
        hostPub32: Data,
        serverId: String
    ) -> (c2s: Data, s2c: Data, safetyCode: UInt32)? {
        guard rawShared32.count == 32, clientPub32.count == 32, hostPub32.count == 32 else { return nil }
        var c2s = Data(count: 32)
        var s2c = Data(count: 32)
        var safety: UInt32 = 0
        func invoke(sidBase: UnsafePointer<UInt8>?, sidCount: Int) {
            rawShared32.withUnsafeBytes { shRaw in
                clientPub32.withUnsafeBytes { cliRaw in
                    hostPub32.withUnsafeBytes { hostRaw in
                        c2s.withUnsafeMutableBytes { c2sRaw in
                            s2c.withUnsafeMutableBytes { s2cRaw in
                                milo_derive_directional_session(
                                    shRaw.bindMemory(to: UInt8.self).baseAddress,
                                    cliRaw.bindMemory(to: UInt8.self).baseAddress,
                                    hostRaw.bindMemory(to: UInt8.self).baseAddress,
                                    sidBase, sidCount,
                                    c2sRaw.bindMemory(to: UInt8.self).baseAddress,
                                    s2cRaw.bindMemory(to: UInt8.self).baseAddress,
                                    &safety
                                )
                            }
                        }
                    }
                }
            }
        }
        let ran = serverId.utf8.withContiguousStorageIfAvailable { sidPtr -> Bool in
            invoke(sidBase: sidPtr.baseAddress, sidCount: sidPtr.count)
            return true
        }
        if ran == nil {
            var sidCopy = serverId
            sidCopy.withUTF8 { sidPtr in
                invoke(sidBase: sidPtr.baseAddress, sidCount: sidPtr.count)
            }
        }
        return (c2s, s2c, safety)
    }

    public static func sealSessionCounter(
        key: Data,
        direction: UInt8,
        seq: UInt64,
        plaintext: Data
    ) -> Data? {
        guard key.count == 32, seq > 0 else { return nil }
        var out = Data(count: plaintext.count + 24)
        let written: Int = out.withUnsafeMutableBytes { outRaw in
            key.withUnsafeBytes { keyRaw in
                plaintext.withUnsafeBytes { ptRaw in
                    Int(milo_session_seal_counter(
                        keyRaw.bindMemory(to: UInt8.self).baseAddress,
                        direction,
                        seq,
                        plaintext.isEmpty ? nil : ptRaw.bindMemory(to: UInt8.self).baseAddress, plaintext.count,
                        outRaw.bindMemory(to: UInt8.self).baseAddress
                    ))
                }
            }
        }
        guard written > 0 else { return nil }
        return out.prefix(written)
    }

    public static func openSessionCounter(
        key: Data,
        direction: UInt8,
        maxSeq: inout UInt64,
        bitmap: inout UInt64,
        packet: Data
    ) -> Data? {
        guard key.count == 32, packet.count >= 24 else { return nil }
        var out = Data(count: packet.count - 24)
        var localMax = maxSeq
        var localBitmap = bitmap
        let decLen: Int64 = out.withUnsafeMutableBytes { outRaw in
            key.withUnsafeBytes { keyRaw in
                packet.withUnsafeBytes { pktRaw in
                    milo_session_open_counter(
                        keyRaw.bindMemory(to: UInt8.self).baseAddress,
                        direction,
                        &localMax,
                        &localBitmap,
                        pktRaw.bindMemory(to: UInt8.self).baseAddress, packet.count,
                        outRaw.bindMemory(to: UInt8.self).baseAddress
                    )
                }
            }
        }
        guard decLen >= 0 else { return nil }
        maxSeq = localMax
        bitmap = localBitmap
        return out.prefix(Int(decLen))
    }

    public static func encodeQRMatrix(_ text: String) -> (size: Int, modules: [UInt8])? {
        let byteCount = text.utf8.count
        guard byteCount > 0, byteCount <= 858 else { return nil }
        var modules = [UInt8](repeating: 0, count: 9409)
        let sz: Int32
        if let fast = text.utf8.withContiguousStorageIfAvailable({ inPtr -> Int32 in
            modules.withUnsafeMutableBufferPointer { outPtr in
                milo_qr_encode(inPtr.baseAddress, inPtr.count, outPtr.baseAddress, outPtr.count)
            }
        }) {
            sz = fast
        } else {
            var copy = text
            sz = copy.withUTF8 { inPtr in
                modules.withUnsafeMutableBufferPointer { outPtr in
                    milo_qr_encode(inPtr.baseAddress, inPtr.count, outPtr.baseAddress, outPtr.count)
                }
            }
        }
        guard sz > 0 else { return nil }
        let side = Int(sz)
        return (side, Array(modules.prefix(side * side)))
    }
}

// MARK: - Wire DTOs (strict null-array tolerant Codable mirror of daemon proto)

public struct WirePairedDevice: Codable, Sendable, Identifiable, Equatable {
    public var id: String { deviceId }
    public var deviceId: String
    public var deviceName: String
    public var platform: String?
    public var osKind: String?
    public var clientPubKey: String?
    public var safetyFingerprint: String?
    public var transport: String?
    public var remoteAddr: String?
    public var status: String
    public var approvalCode: String?
    public var pairedAtMs: Int64
    public var lastSeenAtMs: Int64

    enum CodingKeys: String, CodingKey {
        case deviceId, deviceName, platform, osKind, clientPubKey, safetyFingerprint, transport, remoteAddr, status, approvalCode, pairedAtMs, lastSeenAtMs
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        deviceId = try c.decodeIfPresent(String.self, forKey: .deviceId) ?? ""
        deviceName = try c.decodeIfPresent(String.self, forKey: .deviceName) ?? "Mobile"
        platform = try c.decodeIfPresent(String.self, forKey: .platform)
        osKind = try c.decodeIfPresent(String.self, forKey: .osKind)
        clientPubKey = try c.decodeIfPresent(String.self, forKey: .clientPubKey)
        safetyFingerprint = try c.decodeIfPresent(String.self, forKey: .safetyFingerprint)
        transport = try c.decodeIfPresent(String.self, forKey: .transport)
        remoteAddr = try c.decodeIfPresent(String.self, forKey: .remoteAddr)
        status = try c.decodeIfPresent(String.self, forKey: .status) ?? "APPROVED"
        approvalCode = try c.decodeIfPresent(String.self, forKey: .approvalCode)
        pairedAtMs = try c.decodeIfPresent(Int64.self, forKey: .pairedAtMs) ?? 0
        lastSeenAtMs = try c.decodeIfPresent(Int64.self, forKey: .lastSeenAtMs) ?? 0
    }
}

public struct WireHostInfo: Codable, Sendable {
    public var serverId: String
    public var name: String
    public var platform: String
    public var osKind: String
    public var listenAddr: String
    public var port: Int
    public var endpoints: [String]
    public var relayUrl: String?
    public var relayPublicKey: String?
    public var hostPublicKey: String?
    public var pairingOfferUri: String?
    public var tailscaleEndpoints: [String]
    public var tunnelUrl: String?
    public var tunnelStatus: String?
    public var requireDeviceApproval: Bool
    public var pairedDevices: [WirePairedDevice]
    public var version: String

    enum CodingKeys: String, CodingKey {
        case serverId, name, platform, osKind, listenAddr, port, endpoints, relayUrl, relayPublicKey
        case hostPublicKey, pairingOfferUri, tailscaleEndpoints, tunnelUrl, tunnelStatus, requireDeviceApproval, pairedDevices, version
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        serverId = try c.decodeIfPresent(String.self, forKey: .serverId) ?? ""
        name = try c.decodeIfPresent(String.self, forKey: .name) ?? ""
        platform = try c.decodeIfPresent(String.self, forKey: .platform) ?? ""
        osKind = try c.decodeIfPresent(String.self, forKey: .osKind) ?? "MACOS"
        listenAddr = try c.decodeIfPresent(String.self, forKey: .listenAddr) ?? ""
        port = try c.decodeIfPresent(Int.self, forKey: .port) ?? 8787
        endpoints = try c.decodeIfPresent([String].self, forKey: .endpoints) ?? []
        relayUrl = try c.decodeIfPresent(String.self, forKey: .relayUrl)
        relayPublicKey = try c.decodeIfPresent(String.self, forKey: .relayPublicKey)
        hostPublicKey = try c.decodeIfPresent(String.self, forKey: .hostPublicKey)
        pairingOfferUri = try c.decodeIfPresent(String.self, forKey: .pairingOfferUri)
        tailscaleEndpoints = try c.decodeIfPresent([String].self, forKey: .tailscaleEndpoints) ?? []
        tunnelUrl = try c.decodeIfPresent(String.self, forKey: .tunnelUrl)
        tunnelStatus = try c.decodeIfPresent(String.self, forKey: .tunnelStatus)
        requireDeviceApproval = try c.decodeIfPresent(Bool.self, forKey: .requireDeviceApproval) ?? false
        pairedDevices = try c.decodeIfPresent([WirePairedDevice].self, forKey: .pairedDevices) ?? []
        version = try c.decodeIfPresent(String.self, forKey: .version) ?? ""
    }
}

public struct WireConnectedHost: Codable, Sendable {
    public var id: String
    public var name: String
    public var platform: String
    public var statusLabel: String
    public var isCurrent: Bool
    public var osKind: String
    public var endpoint: String?
    public var serverId: String?

    public func toDomain() -> ConnectedDevice {
        ConnectedDevice(
            id: id,
            name: name,
            platform: platform,
            statusLabel: statusLabel,
            isCurrent: isCurrent,
            osKind: HostOsKind(rawValue: osKind) ?? .MACOS
        )
    }

    public static func fromDomain(_ d: ConnectedDevice) -> WireConnectedHost {
        WireConnectedHost(id: d.id, name: d.name, platform: d.platform, statusLabel: d.statusLabel, isCurrent: d.isCurrent, osKind: d.osKind.rawValue, endpoint: nil, serverId: nil)
    }

    public init(id: String, name: String, platform: String, statusLabel: String, isCurrent: Bool, osKind: String, endpoint: String?, serverId: String?) {
        self.id = id; self.name = name; self.platform = platform; self.statusLabel = statusLabel; self.isCurrent = isCurrent; self.osKind = osKind; self.endpoint = endpoint; self.serverId = serverId
    }
}

public struct WireAttachment: Codable, Sendable {
    public var id: String
    public var kind: String
    public var name: String
    public var uriString: String?
    public var remotePath: String?
    public var mimeType: String?
    public var sizeBytes: Int64?

    public init(
        id: String,
        kind: String,
        name: String,
        uriString: String? = nil,
        remotePath: String? = nil,
        mimeType: String? = nil,
        sizeBytes: Int64? = nil
    ) {
        self.id = id
        self.kind = kind
        self.name = name
        self.uriString = uriString
        self.remotePath = remotePath
        self.mimeType = mimeType
        self.sizeBytes = sizeBytes
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id) ?? ""
        kind = try c.decodeIfPresent(String.self, forKey: .kind) ?? "FILE"
        name = try c.decodeIfPresent(String.self, forKey: .name) ?? ""
        uriString = try c.decodeIfPresent(String.self, forKey: .uriString)
        remotePath = try c.decodeIfPresent(String.self, forKey: .remotePath)
        mimeType = try c.decodeIfPresent(String.self, forKey: .mimeType)
        sizeBytes = try c.decodeIfPresent(Int64.self, forKey: .sizeBytes)
    }

    public func toDomain() -> ComposerAttachment {
        ComposerAttachment(
            id: id,
            kind: AttachmentKind(rawValue: kind) ?? .FILE,
            name: name,
            uriString: uriString,
            remotePath: remotePath,
            mimeType: mimeType,
            sizeBytes: sizeBytes
        )
    }

    public static func fromDomain(_ a: ComposerAttachment) -> WireAttachment {
        WireAttachment(
            id: a.id,
            kind: a.kind.rawValue,
            name: a.name,
            uriString: a.uriString,
            remotePath: a.remotePath,
            mimeType: a.mimeType,
            sizeBytes: a.sizeBytes
        )
    }
}

public struct WireProjectDiffFile: Codable, Sendable {
    public var uid: String?
    public var path: String
    public var status: String
    public var additions: Int
    public var deletions: Int
    public var turnScope: String
    public var hunk: String

    public func toDomain() -> ProjectDiffFile {
        ProjectDiffFile(
            path: path,
            status: ProjectDiffStatus(rawValue: status.lowercased()) ?? .modified,
            additions: additions,
            deletions: deletions,
            turnScope: ProjectDiffTurnScope(rawValue: turnScope.lowercased()) ?? .last_turn,
            hunk: hunk,
            uid: uid
        )
    }
}

public struct WireProject: Codable, Sendable {
    public var id: String
    public var name: String
    public var branch: String
    public var subtitle: String
    public var accentColor: String
    public var isPinned: Bool
    public var workspacePath: String
    public var diffFiles: [WireProjectDiffFile]
    public var sectionName: String?

    enum CodingKeys: String, CodingKey {
        case id, name, branch, subtitle, accentColor, isPinned, workspacePath, diffFiles, sectionName
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id) ?? ""
        name = try c.decodeIfPresent(String.self, forKey: .name) ?? ""
        branch = try c.decodeIfPresent(String.self, forKey: .branch) ?? "main"
        subtitle = try c.decodeIfPresent(String.self, forKey: .subtitle) ?? ""
        accentColor = try c.decodeIfPresent(String.self, forKey: .accentColor) ?? "#1F6F58"
        isPinned = try c.decodeIfPresent(Bool.self, forKey: .isPinned) ?? false
        workspacePath = try c.decodeIfPresent(String.self, forKey: .workspacePath) ?? ""
        diffFiles = try c.decodeIfPresent([WireProjectDiffFile].self, forKey: .diffFiles) ?? []
        sectionName = try c.decodeIfPresent(String.self, forKey: .sectionName)
    }

    public init(domain p: ProjectItem) {
        id = p.id; name = p.name; branch = p.branch; subtitle = p.subtitle; accentColor = p.accentColor
        isPinned = p.isPinned; workspacePath = p.workspacePath
        diffFiles = p.diffFiles.map {
            WireProjectDiffFile(uid: $0.uid, path: $0.path, status: $0.status.rawValue, additions: $0.additions, deletions: $0.deletions, turnScope: $0.turnScope == .branch ? "branch" : "last_turn", hunk: $0.hunk)
        }
        sectionName = p.sectionName
    }

    public func toDomain() -> ProjectItem {
        ProjectItem(
            id: id,
            name: name,
            branch: branch,
            subtitle: subtitle,
            accentColor: accentColor,
            isPinned: isPinned,
            workspacePath: workspacePath,
            diffFiles: diffFiles.map { $0.toDomain() },
            sectionName: sectionName
        )
    }
}

public struct WireChatMessage: Codable, Sendable {
    public var id: String
    public var isUser: Bool
    public var text: String
    public var timestamp: String
    public var codeSnippet: String?
    public var codeLanguage: String?
    public var modelTag: String?
    public var attachments: [WireAttachment]
    public var providerName: String?
    public var modelName: String?
    public var effortLabel: String?
    public var thinkingText: String?
    public var processSteps: [BotProcessStep]
    public var approvalCard: BotApprovalCard?
    public var runDiffCard: BotRunDiffCard?

    enum CodingKeys: String, CodingKey {
        case id, isUser, text, timestamp, codeSnippet, codeLanguage, modelTag, attachments, providerName, modelName, effortLabel
        case thinkingText, processSteps, approvalCard, runDiffCard
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id) ?? ""
        isUser = try c.decodeIfPresent(Bool.self, forKey: .isUser) ?? false
        text = try c.decodeIfPresent(String.self, forKey: .text) ?? ""
        timestamp = try c.decodeIfPresent(String.self, forKey: .timestamp) ?? "刚刚"
        codeSnippet = try c.decodeIfPresent(String.self, forKey: .codeSnippet)
        codeLanguage = try c.decodeIfPresent(String.self, forKey: .codeLanguage)
        modelTag = try c.decodeIfPresent(String.self, forKey: .modelTag)
        attachments = try c.decodeIfPresent([WireAttachment].self, forKey: .attachments) ?? []
        providerName = try c.decodeIfPresent(String.self, forKey: .providerName)
        modelName = try c.decodeIfPresent(String.self, forKey: .modelName)
        effortLabel = try c.decodeIfPresent(String.self, forKey: .effortLabel)
        thinkingText = try c.decodeIfPresent(String.self, forKey: .thinkingText)
        processSteps = try c.decodeIfPresent([BotProcessStep].self, forKey: .processSteps) ?? []
        approvalCard = try c.decodeIfPresent(BotApprovalCard.self, forKey: .approvalCard)
        runDiffCard = try c.decodeIfPresent(BotRunDiffCard.self, forKey: .runDiffCard)
    }

    public init(domain m: ChatMessage) {
        id = m.id; isUser = m.isUser; text = m.text; timestamp = m.timestamp
        codeSnippet = m.codeSnippet; codeLanguage = m.codeLanguage; modelTag = m.modelTag
        attachments = m.attachments.map(WireAttachment.fromDomain)
        providerName = m.providerName; modelName = m.modelName; effortLabel = m.effortLabel
        thinkingText = m.thinkingText; processSteps = m.processSteps
        approvalCard = m.approvalCard; runDiffCard = m.runDiffCard
    }

    public func toDomain() -> ChatMessage {
        ChatMessage(
            id: id,
            isUser: isUser,
            text: text,
            timestamp: timestamp,
            codeSnippet: codeSnippet,
            codeLanguage: codeLanguage,
            modelTag: modelTag,
            attachments: attachments.map { $0.toDomain() },
            providerName: providerName,
            modelName: modelName,
            effortLabel: effortLabel,
            thinkingText: thinkingText,
            processSteps: processSteps,
            approvalCard: approvalCard,
            runDiffCard: runDiffCard
        )
    }
}

public struct WireChatSession: Codable, Sendable {
    public var id: String
    public var title: String
    public var projectId: String?
    public var groupLabel: String
    public var modelName: String
    public var updatedAt: String
    public var messages: [WireChatMessage]
    public var providerName: String
    public var reasoningEffort: String
    public var permission: String
    public var fastMode: Bool
    public var planMode: Bool
    public var multiAgentMode: Bool
    public var forkedFromLabel: String?
    public var compactedTokensSaved: Int
    public var isPinned: Bool
    public var isArchived: Bool
    public var isLocked: Bool
    public var isRunning: Bool
    public var activeMessageId: String?
    public var hasUnreadCompletion: Bool
    public var parentSessionId: String?
    public var subagentStatus: String
    public var subagentRoleBadge: String?
    public var isolationBadge: String?
    public var diffAdded: Int
    public var diffRemoved: Int
    public var durationLabel: String?
    public var draftText: String
    public var stagedAttachments: [WireAttachment]
    public var hasCustomTitle: Bool
    public var messageSeq: Int
    public var sectionName: String?
    public var worktreeStrategy: String?
    public var queuedPrompts: [WireBotQueuedPrompt]
    public var diffFiles: [WireProjectDiffFile]
    public var providerSessionId: String?
    public var updatedAtMs: Int64?

    enum CodingKeys: String, CodingKey {
        case id, title, projectId, groupLabel, modelName, updatedAt, messages, providerName, reasoningEffort, permission
        case fastMode, planMode, multiAgentMode, forkedFromLabel, compactedTokensSaved, isPinned, isArchived, isLocked
        case isRunning, activeMessageId, hasUnreadCompletion, parentSessionId, subagentStatus, subagentRoleBadge, isolationBadge
        case diffAdded, diffRemoved, durationLabel, draftText, stagedAttachments, hasCustomTitle, messageSeq, sectionName
        case worktreeStrategy, queuedPrompts, diffFiles, providerSessionId, updatedAtMs
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id) ?? ""
        title = try c.decodeIfPresent(String.self, forKey: .title) ?? "新对话"
        projectId = try c.decodeIfPresent(String.self, forKey: .projectId)
        groupLabel = try c.decodeIfPresent(String.self, forKey: .groupLabel) ?? "今天"
        modelName = try c.decodeIfPresent(String.self, forKey: .modelName) ?? "Claude 4.6 Sonnet"
        updatedAt = try c.decodeIfPresent(String.self, forKey: .updatedAt) ?? "刚刚"
        messages = try c.decodeIfPresent([WireChatMessage].self, forKey: .messages) ?? []
        providerName = try c.decodeIfPresent(String.self, forKey: .providerName) ?? "Claude"
        reasoningEffort = try c.decodeIfPresent(String.self, forKey: .reasoningEffort) ?? "HIGH"
        permission = try c.decodeIfPresent(String.self, forKey: .permission) ?? "AUTO_EDIT"
        fastMode = try c.decodeIfPresent(Bool.self, forKey: .fastMode) ?? false
        planMode = try c.decodeIfPresent(Bool.self, forKey: .planMode) ?? false
        multiAgentMode = try c.decodeIfPresent(Bool.self, forKey: .multiAgentMode) ?? false
        forkedFromLabel = try c.decodeIfPresent(String.self, forKey: .forkedFromLabel)
        compactedTokensSaved = try c.decodeIfPresent(Int.self, forKey: .compactedTokensSaved) ?? 0
        isPinned = try c.decodeIfPresent(Bool.self, forKey: .isPinned) ?? false
        isArchived = try c.decodeIfPresent(Bool.self, forKey: .isArchived) ?? false
        isLocked = try c.decodeIfPresent(Bool.self, forKey: .isLocked) ?? false
        isRunning = try c.decodeIfPresent(Bool.self, forKey: .isRunning) ?? false
        activeMessageId = try c.decodeIfPresent(String.self, forKey: .activeMessageId)
        hasUnreadCompletion = try c.decodeIfPresent(Bool.self, forKey: .hasUnreadCompletion) ?? false
        parentSessionId = try c.decodeIfPresent(String.self, forKey: .parentSessionId)
        subagentStatus = try c.decodeIfPresent(String.self, forKey: .subagentStatus) ?? "COMPLETED"
        subagentRoleBadge = try c.decodeIfPresent(String.self, forKey: .subagentRoleBadge)
        isolationBadge = try c.decodeIfPresent(String.self, forKey: .isolationBadge)
        diffAdded = try c.decodeIfPresent(Int.self, forKey: .diffAdded) ?? 0
        diffRemoved = try c.decodeIfPresent(Int.self, forKey: .diffRemoved) ?? 0
        durationLabel = try c.decodeIfPresent(String.self, forKey: .durationLabel)
        draftText = try c.decodeIfPresent(String.self, forKey: .draftText) ?? ""
        stagedAttachments = try c.decodeIfPresent([WireAttachment].self, forKey: .stagedAttachments) ?? []
        hasCustomTitle = try c.decodeIfPresent(Bool.self, forKey: .hasCustomTitle) ?? false
        messageSeq = try c.decodeIfPresent(Int.self, forKey: .messageSeq) ?? 0
        sectionName = try c.decodeIfPresent(String.self, forKey: .sectionName)
        worktreeStrategy = try c.decodeIfPresent(String.self, forKey: .worktreeStrategy)
        queuedPrompts = try c.decodeIfPresent([WireBotQueuedPrompt].self, forKey: .queuedPrompts) ?? []
        diffFiles = try c.decodeIfPresent([WireProjectDiffFile].self, forKey: .diffFiles) ?? []
        providerSessionId = try c.decodeIfPresent(String.self, forKey: .providerSessionId)
        updatedAtMs = try c.decodeIfPresent(Int64.self, forKey: .updatedAtMs)
    }

    public init(domain s: ChatSession) {
        id = s.id; title = s.title; projectId = s.projectId; groupLabel = s.groupLabel; modelName = s.modelName
        updatedAt = s.updatedAt; messages = s.messages.map(WireChatMessage.init(domain:))
        providerName = s.providerName; reasoningEffort = s.reasoningEffort.rawValue; permission = s.permission.rawValue
        fastMode = s.fastMode; planMode = s.planMode; multiAgentMode = s.multiAgentMode; forkedFromLabel = s.forkedFromLabel
        compactedTokensSaved = s.compactedTokensSaved; isPinned = s.isPinned; isArchived = s.isArchived; isLocked = s.isLocked
        isRunning = s.isRunning; activeMessageId = s.activeMessageId; hasUnreadCompletion = s.hasUnreadCompletion; parentSessionId = s.parentSessionId
        subagentStatus = s.subagentStatus.rawValue; subagentRoleBadge = s.subagentRoleBadge; isolationBadge = s.isolationBadge
        diffAdded = s.diffAdded; diffRemoved = s.diffRemoved; durationLabel = s.durationLabel; draftText = ""
        stagedAttachments = s.stagedAttachments.map(WireAttachment.fromDomain); hasCustomTitle = s.hasCustomTitle
        messageSeq = s.messageSeq; sectionName = s.sectionName
        worktreeStrategy = s.worktreeStrategy
        queuedPrompts = s.queuedPrompts.map(WireBotQueuedPrompt.init(domain:))
        diffFiles = s.diffFiles.map {
            WireProjectDiffFile(uid: $0.uid, path: $0.path, status: $0.status.rawValue, additions: $0.additions, deletions: $0.deletions, turnScope: $0.turnScope == .branch ? "branch" : "last_turn", hunk: $0.hunk)
        }
        providerSessionId = s.providerSessionId
        updatedAtMs = s.updatedAtMs
    }

    public func toDomain() -> ChatSession {
        ChatSession(
            id: id,
            title: title,
            projectId: projectId,
            groupLabel: groupLabel,
            modelName: modelName,
            updatedAt: updatedAt,
            messages: messages.map { $0.toDomain() },
            providerName: providerName,
            reasoningEffort: ReasoningEffort(rawValue: reasoningEffort.uppercased()) ?? .HIGH,
            permission: ModelPermission(rawValue: permission) ?? .AUTO_EDIT,
            fastMode: fastMode,
            planMode: planMode,
            multiAgentMode: multiAgentMode,
            forkedFromLabel: forkedFromLabel,
            compactedTokensSaved: compactedTokensSaved,
            isPinned: isPinned,
            isArchived: isArchived,
            isLocked: isLocked,
            isRunning: isRunning,
            activeMessageId: activeMessageId,
            hasUnreadCompletion: hasUnreadCompletion,
            parentSessionId: parentSessionId,
            subagentStatus: SubAgentStatus(rawValue: subagentStatus) ?? .COMPLETED,
            subagentRoleBadge: subagentRoleBadge,
            isolationBadge: isolationBadge,
            diffAdded: diffAdded,
            diffRemoved: diffRemoved,
            durationLabel: durationLabel,
            draftText: draftText,
            stagedAttachments: stagedAttachments.map { $0.toDomain() },
            hasCustomTitle: hasCustomTitle,
            messageSeq: messageSeq,
            sectionName: sectionName,
            worktreeStrategy: worktreeStrategy,
            queuedPrompts: queuedPrompts.map { $0.toDomain() },
            diffFiles: diffFiles.map { $0.toDomain() },
            providerSessionId: providerSessionId,
            updatedAtMs: updatedAtMs
        )
    }
}

public struct WireBotChatBubble: Codable, Sendable {
    public var id: String
    public var isFromUser: Bool
    public var text: String
    public var timestamp: String
    public var miniProgramTag: String?
    public var speakerBotId: String?
    public var engineBadge: String?
    public var deliveryStatus: String
    public var thinkingText: String?
    public var activityLabel: String?
    public var reactions: [BotBubbleReaction]
    public var processSteps: [BotProcessStep]
    public var isProcessExpanded: Bool
    public var approvalCard: BotApprovalCard?
    public var questionCard: BotQuestionCard?
    public var runDiffCard: BotRunDiffCard?
    public var takeoverCard: BotTakeoverCard?
    public var isContextResetMarker: Bool
    public var attachments: [WireAttachment]
    public var replyQuote: BotReplyQuote?
    public var forwardRecord: BotForwardRecord?
    public var proactiveKind: String?
    public var createdAtMs: Int64

    enum CodingKeys: String, CodingKey {
        case id, isFromUser, text, timestamp, miniProgramTag, speakerBotId, engineBadge, deliveryStatus
        case thinkingText, activityLabel, reactions, processSteps, isProcessExpanded, approvalCard, questionCard, runDiffCard, takeoverCard
        case isContextResetMarker, attachments, replyQuote, forwardRecord, proactiveKind, createdAtMs
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id) ?? ""
        isFromUser = try c.decodeIfPresent(Bool.self, forKey: .isFromUser) ?? false
        text = try c.decodeIfPresent(String.self, forKey: .text) ?? ""
        timestamp = try c.decodeIfPresent(String.self, forKey: .timestamp) ?? "刚刚"
        miniProgramTag = try c.decodeIfPresent(String.self, forKey: .miniProgramTag)
        speakerBotId = try c.decodeIfPresent(String.self, forKey: .speakerBotId)
        engineBadge = try c.decodeIfPresent(String.self, forKey: .engineBadge)
        deliveryStatus = try c.decodeIfPresent(String.self, forKey: .deliveryStatus) ?? "REPLIED"
        thinkingText = try c.decodeIfPresent(String.self, forKey: .thinkingText)
        activityLabel = try c.decodeIfPresent(String.self, forKey: .activityLabel)
        reactions = try c.decodeIfPresent([BotBubbleReaction].self, forKey: .reactions) ?? []
        processSteps = try c.decodeIfPresent([BotProcessStep].self, forKey: .processSteps) ?? []
        isProcessExpanded = try c.decodeIfPresent(Bool.self, forKey: .isProcessExpanded) ?? false
        approvalCard = try c.decodeIfPresent(BotApprovalCard.self, forKey: .approvalCard)
        questionCard = try c.decodeIfPresent(BotQuestionCard.self, forKey: .questionCard)
        runDiffCard = try c.decodeIfPresent(BotRunDiffCard.self, forKey: .runDiffCard)
        takeoverCard = try c.decodeIfPresent(BotTakeoverCard.self, forKey: .takeoverCard)
        isContextResetMarker = try c.decodeIfPresent(Bool.self, forKey: .isContextResetMarker) ?? false
        attachments = try c.decodeIfPresent([WireAttachment].self, forKey: .attachments) ?? []
        replyQuote = try c.decodeIfPresent(BotReplyQuote.self, forKey: .replyQuote)
        forwardRecord = try c.decodeIfPresent(BotForwardRecord.self, forKey: .forwardRecord)
        proactiveKind = try c.decodeIfPresent(String.self, forKey: .proactiveKind)
        createdAtMs = try c.decodeIfPresent(Int64.self, forKey: .createdAtMs) ?? 0
    }

    public init(domain b: BotChatBubble) {
        id = b.id; isFromUser = b.isFromUser; text = b.text; timestamp = b.timestamp
        miniProgramTag = b.miniProgramTag; speakerBotId = b.speakerBotId; engineBadge = b.engineBadge
        deliveryStatus = b.deliveryStatus.rawValue
        thinkingText = b.thinkingText; activityLabel = b.activityLabel; reactions = b.reactions
        processSteps = b.processSteps; isProcessExpanded = b.isProcessExpanded
        approvalCard = b.approvalCard; questionCard = b.questionCard; runDiffCard = b.runDiffCard
        takeoverCard = b.takeoverCard; isContextResetMarker = b.isContextResetMarker
        attachments = b.attachments.map(WireAttachment.fromDomain); replyQuote = b.replyQuote
        forwardRecord = b.forwardRecord; proactiveKind = b.proactiveKind; createdAtMs = b.createdAtMs
    }

    public func toDomain() -> BotChatBubble {
        BotChatBubble(
            id: id,
            isFromUser: isFromUser,
            text: text,
            timestamp: timestamp,
            miniProgramTag: miniProgramTag,
            speakerBotId: speakerBotId,
            engineBadge: engineBadge,
            deliveryStatus: BotDeliveryStatus(rawValue: deliveryStatus) ?? .REPLIED,
            thinkingText: thinkingText,
            activityLabel: activityLabel,
            reactions: reactions,
            processSteps: processSteps,
            isProcessExpanded: isProcessExpanded,
            approvalCard: approvalCard,
            questionCard: questionCard,
            runDiffCard: runDiffCard,
            takeoverCard: takeoverCard,
            isContextResetMarker: isContextResetMarker,
            attachments: attachments.map { $0.toDomain() },
            replyQuote: replyQuote,
            forwardRecord: forwardRecord,
            proactiveKind: proactiveKind,
            createdAtMs: createdAtMs > 0 ? createdAtMs : nil
        )
    }
}

public struct WireBotGroupTopic: Codable, Sendable {
    public var id: String
    public var title: String
    public var messages: [WireBotChatBubble]
    public var draftText: String
    public var hasUnread: Bool

    enum CodingKeys: String, CodingKey { case id, title, messages, draftText, hasUnread }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id) ?? ""
        title = try c.decodeIfPresent(String.self, forKey: .title) ?? ""
        messages = try c.decodeIfPresent([WireBotChatBubble].self, forKey: .messages) ?? []
        draftText = try c.decodeIfPresent(String.self, forKey: .draftText) ?? ""
        hasUnread = try c.decodeIfPresent(Bool.self, forKey: .hasUnread) ?? false
    }
    public init(domain t: BotGroupTopic) {
        id = t.id; title = t.title; messages = t.messages.map(WireBotChatBubble.init(domain:)); draftText = ""; hasUnread = t.hasUnread
    }
    public func toDomain() -> BotGroupTopic {
        BotGroupTopic(id: id, title: title, messages: messages.map { $0.toDomain() }, draftText: draftText, hasUnread: hasUnread)
    }
}

public struct WireBotSideChat: Codable, Sendable {
    public var id: String
    public var title: String
    public var messages: [WireBotChatBubble]
    public var draftText: String
    public var soulPrompt: String
    public var hasUnread: Bool

    enum CodingKeys: String, CodingKey { case id, title, messages, draftText, soulPrompt, hasUnread }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id) ?? ""
        title = try c.decodeIfPresent(String.self, forKey: .title) ?? ""
        messages = try c.decodeIfPresent([WireBotChatBubble].self, forKey: .messages) ?? []
        draftText = try c.decodeIfPresent(String.self, forKey: .draftText) ?? ""
        soulPrompt = try c.decodeIfPresent(String.self, forKey: .soulPrompt) ?? ""
        hasUnread = try c.decodeIfPresent(Bool.self, forKey: .hasUnread) ?? false
    }
    public init(domain s: BotSideChat) {
        id = s.id; title = s.title; messages = s.messages.map(WireBotChatBubble.init(domain:)); draftText = ""; soulPrompt = s.soulPrompt; hasUnread = s.hasUnread
    }
    public func toDomain() -> BotSideChat {
        BotSideChat(id: id, title: title, messages: messages.map { $0.toDomain() }, draftText: draftText, soulPrompt: soulPrompt, hasUnread: hasUnread)
    }
}

public struct WireBotQueuedPrompt: Codable, Sendable {
    public var id: String
    public var text: String
    public var createdAt: String
    public var isLockedDispatched: Bool
    public var bubbleId: String?
    public var topicId: String?
    public var sideChatId: String?
    public var attachments: [WireAttachment]
    public var replyQuote: BotReplyQuote?

    enum CodingKeys: String, CodingKey { case id, text, createdAt, isLockedDispatched, bubbleId, topicId, sideChatId, attachments, replyQuote }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id) ?? ""
        text = try c.decodeIfPresent(String.self, forKey: .text) ?? ""
        createdAt = try c.decodeIfPresent(String.self, forKey: .createdAt) ?? "刚刚"
        isLockedDispatched = try c.decodeIfPresent(Bool.self, forKey: .isLockedDispatched) ?? false
        bubbleId = try c.decodeIfPresent(String.self, forKey: .bubbleId)
        topicId = try c.decodeIfPresent(String.self, forKey: .topicId)
        sideChatId = try c.decodeIfPresent(String.self, forKey: .sideChatId)
        attachments = try c.decodeIfPresent([WireAttachment].self, forKey: .attachments) ?? []
        replyQuote = try c.decodeIfPresent(BotReplyQuote.self, forKey: .replyQuote)
    }
    public init(domain q: BotQueuedPrompt) {
        id = q.id; text = q.text; createdAt = q.createdAt; isLockedDispatched = q.isLockedDispatched
        bubbleId = q.bubbleId; topicId = q.topicId; sideChatId = q.sideChatId; attachments = q.attachments.map(WireAttachment.fromDomain); replyQuote = q.replyQuote
    }
    public func toDomain() -> BotQueuedPrompt {
        BotQueuedPrompt(id: id, text: text, createdAt: createdAt, isLockedDispatched: isLockedDispatched, bubbleId: bubbleId, topicId: topicId, sideChatId: sideChatId, attachments: attachments.map { $0.toDomain() }, replyQuote: replyQuote)
    }
}

public struct WireBotContact: Codable, Sendable {
    public var id: String
    public var name: String
    public var roleTag: String
    public var category: String
    public var model: String
    public var avatarColor: String
    public var avatarGlyph: String
    public var isStarred: Bool
    public var statusText: String
    public var handle: String
    public var hostId: String
    public var providerName: String
    public var fallbackModel: String
    public var effort: String
    public var permission: String
    public var roleKind: String
    public var workspacePath: String
    public var runState: String
    public var skills: [String]
    public var memories: [String]
    public var cronLabel: String?
    public var authorizedPeerIds: [String]
    public var avatarStyle: String
    public var soulPrompt: String
    public var fastMode: Bool
    public var memoryMarkdown: String
    public var autoUpdateMemory: Bool
    public var memoryUpdatedAt: String
    public var replyRhythm: String?
    public var proactiveMode: String?
    public var proactiveDailyLimit: Int?
    public var proactiveScoutProvider: String?
    public var proactiveScoutModel: String?
    public var proactiveScoutEffort: String?
    public var proactiveScoutPermission: String?
    public var proactiveScoutFastMode: Bool?
    public var proactiveQuietHours: String?
    public var proactiveFocus: String?
    public var proactiveTodaySent: Int?
    public var proactiveLastSentAtMs: Int64?
    public var proactiveLastStatus: String?

    enum CodingKeys: String, CodingKey {
        case id, name, roleTag, category, model, avatarColor, avatarGlyph, isStarred, statusText, handle, hostId
        case providerName, fallbackModel, effort, permission, roleKind, workspacePath, runState, skills, memories
        case cronLabel, authorizedPeerIds, avatarStyle, soulPrompt, fastMode, memoryMarkdown, autoUpdateMemory, memoryUpdatedAt, replyRhythm
        case proactiveMode, proactiveDailyLimit, proactiveScoutProvider, proactiveScoutModel
        case proactiveScoutEffort, proactiveScoutPermission, proactiveScoutFastMode, proactiveQuietHours
        case proactiveFocus, proactiveTodaySent, proactiveLastSentAtMs, proactiveLastStatus
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id) ?? ""
        name = try c.decodeIfPresent(String.self, forKey: .name) ?? ""
        roleTag = try c.decodeIfPresent(String.self, forKey: .roleTag) ?? ""
        category = try c.decodeIfPresent(String.self, forKey: .category) ?? ""
        model = try c.decodeIfPresent(String.self, forKey: .model) ?? "Claude 4.6 Opus"
        avatarColor = try c.decodeIfPresent(String.self, forKey: .avatarColor) ?? "#171922"
        avatarGlyph = try c.decodeIfPresent(String.self, forKey: .avatarGlyph) ?? "M"
        isStarred = try c.decodeIfPresent(Bool.self, forKey: .isStarred) ?? false
        statusText = try c.decodeIfPresent(String.self, forKey: .statusText) ?? "在线"
        handle = try c.decodeIfPresent(String.self, forKey: .handle) ?? "@bot"
        hostId = try c.decodeIfPresent(String.self, forKey: .hostId) ?? "dev_macbook_host"
        providerName = try c.decodeIfPresent(String.self, forKey: .providerName) ?? "Claude"
        fallbackModel = try c.decodeIfPresent(String.self, forKey: .fallbackModel) ?? "GPT-5.4 Pro"
        effort = try c.decodeIfPresent(String.self, forKey: .effort) ?? "HIGH"
        permission = try c.decodeIfPresent(String.self, forKey: .permission) ?? "AUTO_EDIT"
        roleKind = try c.decodeIfPresent(String.self, forKey: .roleKind) ?? "SPECIALIST"
        workspacePath = try c.decodeIfPresent(String.self, forKey: .workspacePath) ?? "~/Workspace"
        runState = try c.decodeIfPresent(String.self, forKey: .runState) ?? "IDLE"
        skills = try c.decodeIfPresent([String].self, forKey: .skills) ?? []
        memories = try c.decodeIfPresent([String].self, forKey: .memories) ?? []
        cronLabel = try c.decodeIfPresent(String.self, forKey: .cronLabel)
        authorizedPeerIds = try c.decodeIfPresent([String].self, forKey: .authorizedPeerIds) ?? []
        avatarStyle = try c.decodeIfPresent(String.self, forKey: .avatarStyle) ?? "WISE_OWL"
        soulPrompt = try c.decodeIfPresent(String.self, forKey: .soulPrompt) ?? ""
        fastMode = try c.decodeIfPresent(Bool.self, forKey: .fastMode) ?? false
        memoryMarkdown = try c.decodeIfPresent(String.self, forKey: .memoryMarkdown) ?? ""
        autoUpdateMemory = try c.decodeIfPresent(Bool.self, forKey: .autoUpdateMemory) ?? true
        memoryUpdatedAt = try c.decodeIfPresent(String.self, forKey: .memoryUpdatedAt) ?? ""
        replyRhythm = try c.decodeIfPresent(String.self, forKey: .replyRhythm)
        proactiveMode = try c.decodeIfPresent(String.self, forKey: .proactiveMode)
        proactiveDailyLimit = try c.decodeIfPresent(Int.self, forKey: .proactiveDailyLimit)
        proactiveScoutProvider = try c.decodeIfPresent(String.self, forKey: .proactiveScoutProvider)
        proactiveScoutModel = try c.decodeIfPresent(String.self, forKey: .proactiveScoutModel)
        proactiveScoutEffort = try c.decodeIfPresent(String.self, forKey: .proactiveScoutEffort)
        proactiveScoutPermission = try c.decodeIfPresent(String.self, forKey: .proactiveScoutPermission)
        proactiveScoutFastMode = try c.decodeIfPresent(Bool.self, forKey: .proactiveScoutFastMode)
        proactiveQuietHours = try c.decodeIfPresent(String.self, forKey: .proactiveQuietHours)
        proactiveFocus = try c.decodeIfPresent(String.self, forKey: .proactiveFocus)
        proactiveTodaySent = try c.decodeIfPresent(Int.self, forKey: .proactiveTodaySent)
        proactiveLastSentAtMs = try c.decodeIfPresent(Int64.self, forKey: .proactiveLastSentAtMs)
        proactiveLastStatus = try c.decodeIfPresent(String.self, forKey: .proactiveLastStatus)
    }

    public init(domain b: BotContact) {
        id = b.id; name = b.name; roleTag = b.roleTag; category = b.category; model = b.model
        avatarColor = b.avatarColor; avatarGlyph = b.avatarGlyph; isStarred = b.isStarred; statusText = b.statusText
        handle = b.handle; hostId = b.hostId; providerName = b.providerName; fallbackModel = b.fallbackModel
        effort = b.effort.rawValue; permission = b.permission.rawValue; roleKind = b.roleKind.rawValue
        workspacePath = b.workspacePath; runState = b.runState.rawValue; skills = b.skills; memories = b.memories
        cronLabel = b.cronLabel; authorizedPeerIds = b.authorizedPeerIds; avatarStyle = b.avatarStyle.rawValue
        soulPrompt = b.soulPrompt; fastMode = b.fastMode; memoryMarkdown = b.memoryMarkdown
        autoUpdateMemory = b.autoUpdateMemory; memoryUpdatedAt = b.memoryUpdatedAt
        replyRhythm = b.replyRhythm.rawValue
        proactiveMode = b.proactiveMode.rawValue
        proactiveDailyLimit = b.proactiveDailyLimit
        proactiveScoutProvider = b.proactiveScoutProvider
        proactiveScoutModel = b.proactiveScoutModel
        proactiveScoutEffort = b.proactiveScoutEffort.rawValue
        proactiveScoutPermission = b.proactiveScoutPermission.rawValue
        proactiveScoutFastMode = b.proactiveScoutFastMode
        proactiveQuietHours = b.proactiveQuietHours
        proactiveFocus = b.proactiveFocus
        proactiveTodaySent = b.proactiveTodaySent
        proactiveLastSentAtMs = b.proactiveLastSentAtMs
        proactiveLastStatus = b.proactiveLastStatus
    }

    public func toDomain() -> BotContact {
        let rk = BotRoleKind(rawValue: roleKind) ?? .SPECIALIST
        let defaultPM: BotProactiveMode = (rk == .DISPATCHER || id == "bot_chief") ? .SMART : .OFF
        let resolvedPM = proactiveMode.flatMap { BotProactiveMode(rawValue: $0.uppercased()) } ?? defaultPM
        return BotContact(
            id: id, name: name, roleTag: roleTag, category: category, model: model, avatarColor: avatarColor,
            avatarGlyph: avatarGlyph, isStarred: isStarred, statusText: statusText, handle: handle, hostId: hostId,
            providerName: providerName, fallbackModel: fallbackModel,
            effort: ReasoningEffort(rawValue: effort.uppercased()) ?? .HIGH,
            permission: ModelPermission(rawValue: permission) ?? .AUTO_EDIT,
            roleKind: rk,
            workspacePath: workspacePath,
            runState: BotRunState(rawValue: runState) ?? .IDLE,
            skills: skills, memories: memories, cronLabel: cronLabel, authorizedPeerIds: authorizedPeerIds,
            avatarStyle: BotAvatarStyle(rawValue: avatarStyle) ?? .WISE_OWL,
            soulPrompt: soulPrompt, fastMode: fastMode, memoryMarkdown: memoryMarkdown,
            autoUpdateMemory: autoUpdateMemory, memoryUpdatedAt: memoryUpdatedAt,
            replyRhythm: replyRhythm.flatMap { BotReplyRhythm(rawValue: $0.uppercased()) } ?? .EFFICIENT,
            proactiveMode: resolvedPM,
            proactiveDailyLimit: (proactiveDailyLimit ?? 0) > 0 ? (proactiveDailyLimit ?? 2) : 2,
            proactiveScoutProvider: proactiveScoutProvider ?? "",
            proactiveScoutModel: proactiveScoutModel ?? "",
            proactiveScoutEffort: proactiveScoutEffort.flatMap { ReasoningEffort(rawValue: $0.uppercased()) } ?? .LOW,
            proactiveScoutPermission: proactiveScoutPermission.flatMap { ModelPermission(rawValue: $0.uppercased()) } ?? .READ_ONLY,
            proactiveScoutFastMode: proactiveScoutFastMode ?? false,
            proactiveQuietHours: (proactiveQuietHours?.isEmpty == false) ? (proactiveQuietHours ?? "22:30-08:30") : "22:30-08:30",
            proactiveFocus: proactiveFocus ?? "",
            proactiveTodaySent: proactiveTodaySent ?? 0,
            proactiveLastSentAtMs: proactiveLastSentAtMs ?? 0,
            proactiveLastStatus: proactiveLastStatus ?? ""
        )
    }
}

public struct WireBotConversation: Codable, Sendable {
    public var botId: String
    public var unreadCount: Int
    public var lastTime: String
    public var messages: [WireBotChatBubble]
    public var id: String
    public var title: String
    public var kind: String
    public var memberBotIds: [String]
    public var hostId: String
    public var projectId: String?
    public var isPinned: Bool
    public var isMuted: Bool
    public var runState: String
    public var liveStatusText: String?
    public var liveEmoji: String?
    public var liveAction: String?
    public var liveEye: String?
    public var discussionMode: String
    public var topics: [WireBotGroupTopic]
    public var activeTopicId: String?
    public var tickets: [BotTicketItem]
    public var queuedPrompts: [WireBotQueuedPrompt]
    public var draftText: String
    public var sessionModelOverride: String?
    public var sessionEffortOverride: String?
    public var orderSeq: Int
    public var soulPrompt: String
    public var hasCustomTitle: Bool
    public var sideChats: [WireBotSideChat]
    public var activeSideChatId: String?
    public var sessionProviderOverride: String?
    public var sessionPermissionOverride: String?
    public var sessionFastModeOverride: Bool?
    public var readSeq: Int64
    public var lastReadBubbleId: String
    public var messageSeq: Int64
    public var updatedAtMs: Int64?

    enum CodingKeys: String, CodingKey {
        case botId, unreadCount, lastTime, updatedAtMs, messages, id, title, kind, memberBotIds, hostId, projectId
        case isPinned, isMuted, runState, liveStatusText, liveEmoji, liveAction, liveEye, discussionMode, topics, activeTopicId, tickets, queuedPrompts
        case draftText, sessionModelOverride, sessionEffortOverride, orderSeq, soulPrompt, hasCustomTitle
        case sideChats, activeSideChatId, sessionProviderOverride, sessionPermissionOverride, sessionFastModeOverride
        case readSeq, lastReadBubbleId, messageSeq
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        botId = try c.decodeIfPresent(String.self, forKey: .botId) ?? ""
        unreadCount = try c.decodeIfPresent(Int.self, forKey: .unreadCount) ?? 0
        lastTime = try c.decodeIfPresent(String.self, forKey: .lastTime) ?? "刚刚"
        messages = try c.decodeIfPresent([WireBotChatBubble].self, forKey: .messages) ?? []
        id = try c.decodeIfPresent(String.self, forKey: .id) ?? ""
        title = try c.decodeIfPresent(String.self, forKey: .title) ?? ""
        kind = try c.decodeIfPresent(String.self, forKey: .kind) ?? "DIRECT"
        memberBotIds = try c.decodeIfPresent([String].self, forKey: .memberBotIds) ?? []
        hostId = try c.decodeIfPresent(String.self, forKey: .hostId) ?? "dev_macbook_host"
        projectId = try c.decodeIfPresent(String.self, forKey: .projectId)
        isPinned = try c.decodeIfPresent(Bool.self, forKey: .isPinned) ?? false
        isMuted = try c.decodeIfPresent(Bool.self, forKey: .isMuted) ?? false
        runState = try c.decodeIfPresent(String.self, forKey: .runState) ?? "IDLE"
        liveStatusText = try c.decodeIfPresent(String.self, forKey: .liveStatusText)
        liveEmoji = try c.decodeIfPresent(String.self, forKey: .liveEmoji)
        liveAction = try c.decodeIfPresent(String.self, forKey: .liveAction)
        liveEye = try c.decodeIfPresent(String.self, forKey: .liveEye)
        discussionMode = try c.decodeIfPresent(String.self, forKey: .discussionMode) ?? "MENTION_ONLY"
        topics = try c.decodeIfPresent([WireBotGroupTopic].self, forKey: .topics) ?? []
        activeTopicId = try c.decodeIfPresent(String.self, forKey: .activeTopicId)
        tickets = try c.decodeIfPresent([BotTicketItem].self, forKey: .tickets) ?? []
        queuedPrompts = try c.decodeIfPresent([WireBotQueuedPrompt].self, forKey: .queuedPrompts) ?? []
        draftText = try c.decodeIfPresent(String.self, forKey: .draftText) ?? ""
        sessionModelOverride = try c.decodeIfPresent(String.self, forKey: .sessionModelOverride)
        sessionEffortOverride = try c.decodeIfPresent(String.self, forKey: .sessionEffortOverride)
        orderSeq = try c.decodeIfPresent(Int.self, forKey: .orderSeq) ?? 0
        soulPrompt = try c.decodeIfPresent(String.self, forKey: .soulPrompt) ?? ""
        hasCustomTitle = try c.decodeIfPresent(Bool.self, forKey: .hasCustomTitle) ?? false
        sideChats = try c.decodeIfPresent([WireBotSideChat].self, forKey: .sideChats) ?? []
        activeSideChatId = try c.decodeIfPresent(String.self, forKey: .activeSideChatId)
        sessionProviderOverride = try c.decodeIfPresent(String.self, forKey: .sessionProviderOverride)
        sessionPermissionOverride = try c.decodeIfPresent(String.self, forKey: .sessionPermissionOverride)
        sessionFastModeOverride = try c.decodeIfPresent(Bool.self, forKey: .sessionFastModeOverride)
        readSeq = try c.decodeIfPresent(Int64.self, forKey: .readSeq) ?? 0
        lastReadBubbleId = try c.decodeIfPresent(String.self, forKey: .lastReadBubbleId) ?? ""
        messageSeq = try c.decodeIfPresent(Int64.self, forKey: .messageSeq) ?? 0
        updatedAtMs = try c.decodeIfPresent(Int64.self, forKey: .updatedAtMs)
    }

    public init(domain b: BotConversation) {
        botId = b.botId; unreadCount = b.unreadCount; lastTime = b.lastTime; updatedAtMs = b.updatedAtMs; messages = b.messages.map(WireBotChatBubble.init(domain:))
        id = b.id; title = b.title; kind = b.kind.rawValue; memberBotIds = b.memberBotIds; hostId = b.hostId
        projectId = b.projectId; isPinned = b.isPinned; isMuted = b.isMuted; runState = b.runState.rawValue
        liveStatusText = b.liveStatusText
        liveEmoji = b.liveEmoji
        liveAction = b.liveAction
        liveEye = b.liveEye
        discussionMode = b.discussionMode.rawValue; topics = b.topics.map(WireBotGroupTopic.init(domain:)); activeTopicId = b.activeTopicId
        tickets = b.tickets; queuedPrompts = b.queuedPrompts.map(WireBotQueuedPrompt.init(domain:)); draftText = ""
        sessionModelOverride = b.sessionModelOverride; sessionEffortOverride = b.sessionEffortOverride?.rawValue
        orderSeq = b.orderSeq; soulPrompt = b.soulPrompt; hasCustomTitle = b.hasCustomTitle
        sideChats = b.sideChats.map(WireBotSideChat.init(domain:)); activeSideChatId = b.activeSideChatId
        sessionProviderOverride = b.sessionProviderOverride; sessionPermissionOverride = b.sessionPermissionOverride?.rawValue
        sessionFastModeOverride = b.sessionFastModeOverride
        readSeq = b.readSeq
        lastReadBubbleId = b.lastReadBubbleId
        messageSeq = b.messageSeq
    }

    public func toDomain() -> BotConversation {
        BotConversation(
            botId: botId, unreadCount: unreadCount, lastTime: lastTime, messages: messages.map { $0.toDomain() },
            id: id, title: title, kind: BotConvKind(rawValue: kind) ?? .DIRECT, memberBotIds: memberBotIds,
            hostId: hostId, projectId: projectId, isPinned: isPinned, isMuted: isMuted,
            runState: BotRunState(rawValue: runState) ?? .IDLE,
            liveStatusText: liveStatusText,
            liveEmoji: liveEmoji,
            liveAction: liveAction,
            liveEye: liveEye,
            discussionMode: GroupDiscussionMode(rawValue: discussionMode) ?? .MENTION_ONLY,
            topics: topics.map { $0.toDomain() }, activeTopicId: activeTopicId, tickets: tickets,
            queuedPrompts: queuedPrompts.map { $0.toDomain() }, draftText: draftText,
            sessionModelOverride: sessionModelOverride,
            sessionEffortOverride: sessionEffortOverride.flatMap { ReasoningEffort(rawValue: $0.uppercased()) },
            orderSeq: orderSeq, soulPrompt: soulPrompt, hasCustomTitle: hasCustomTitle,
            sideChats: sideChats.map { $0.toDomain() }, activeSideChatId: activeSideChatId,
            sessionProviderOverride: sessionProviderOverride,
            sessionPermissionOverride: sessionPermissionOverride.flatMap(ModelPermission.init(rawValue:)),
            sessionFastModeOverride: sessionFastModeOverride,
            readSeq: readSeq,
            lastReadBubbleId: lastReadBubbleId,
            messageSeq: messageSeq,
            updatedAtMs: updatedAtMs
        )
    }
}

public struct WireScheduledTask: Codable, Sendable {
    public var id: String
    public var sessionId: String
    public var title: String
    public var prompt: String
    public var cadence: String
    public var timeLabel: String
    public var modelName: String
    public var isEnabled: Bool
    public var nextRunLabel: String
    public var lastRunLabel: String?

    public init(domain t: ScheduledTaskItem) {
        id = t.id; sessionId = t.sessionId; title = t.title; prompt = t.prompt; cadence = t.cadence.rawValue
        timeLabel = t.timeLabel; modelName = t.modelName; isEnabled = t.isEnabled; nextRunLabel = t.nextRunLabel; lastRunLabel = t.lastRunLabel
    }

    public func toDomain() -> ScheduledTaskItem {
        ScheduledTaskItem(
            id: id, sessionId: sessionId, title: title, prompt: prompt,
            cadence: TaskRepeatCadence(rawValue: cadence) ?? .DAILY,
            timeLabel: timeLabel, modelName: modelName, isEnabled: isEnabled,
            nextRunLabel: nextRunLabel, lastRunLabel: lastRunLabel
        )
    }
}

public struct WireModelOption: Codable, Sendable {
    public var provider: String
    public var slug: String?
    public var name: String
    public var tag: String
    public var contextWindowTokens: Int
    public var supportedEfforts: [String]
    public var defaultEffort: String
    public var supportsFastMode: Bool
    public var fastModeHint: String?
    public var hasExplicitSupportedEfforts: Bool = true

    enum CodingKeys: String, CodingKey {
        case provider, slug, name, tag, contextWindowTokens, supportedEfforts, defaultEffort, supportsFastMode, fastModeHint
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        provider = try c.decodeIfPresent(String.self, forKey: .provider) ?? "ChatGPT"
        slug = try c.decodeIfPresent(String.self, forKey: .slug)
        name = try c.decodeIfPresent(String.self, forKey: .name) ?? ""
        tag = try c.decodeIfPresent(String.self, forKey: .tag) ?? ""
        contextWindowTokens = try c.decodeIfPresent(Int.self, forKey: .contextWindowTokens) ?? 200_000
        let decodedEfforts = try c.decodeIfPresent([String].self, forKey: .supportedEfforts)
        hasExplicitSupportedEfforts = decodedEfforts != nil
        supportedEfforts = decodedEfforts ?? []
        let fallbackDefault = (decodedEfforts?.isEmpty == true) ? "NONE" : "HIGH"
        defaultEffort = try c.decodeIfPresent(String.self, forKey: .defaultEffort) ?? fallbackDefault
        supportsFastMode = try c.decodeIfPresent(Bool.self, forKey: .supportsFastMode) ?? false
        fastModeHint = try c.decodeIfPresent(String.self, forKey: .fastModeHint)
    }

    public func toDomain() -> ModelOption {
        let efforts = supportedEfforts.compactMap {
            ReasoningEffort(rawValue: $0.trimmingCharacters(in: .whitespacesAndNewlines).uppercased())
        }
        let resolvedEfforts: [ReasoningEffort] = supportedEfforts.isEmpty
            ? []
            : efforts
        let parsedDef = ReasoningEffort(rawValue: defaultEffort.trimmingCharacters(in: .whitespacesAndNewlines).uppercased())
        let defEff: ReasoningEffort = resolvedEfforts.isEmpty
            ? (parsedDef ?? .NONE)
            : (parsedDef.flatMap { resolvedEfforts.contains($0) ? $0 : nil } ?? resolvedEfforts.first ?? .HIGH)
        return ModelOption(
            provider: provider,
            slug: slug,
            name: name,
            tag: tag,
            contextWindowTokens: contextWindowTokens,
            supportedEfforts: resolvedEfforts,
            defaultEffort: defEff,
            supportsFastMode: supportsFastMode,
            fastModeHint: fastModeHint
        ).sanitized(preserveExplicitEmpty: hasExplicitSupportedEfforts)
    }
}

public struct WireProviderSubscription: Codable, Sendable {
    public var provider: String
    public var cliLabel: String
    public var planLabel: String
    public var windowRemainingPercent: Int
    public var windowResetLabel: String
    public var quotaWindows: [QuotaWindowItem]
    public var isEnabled: Bool
    public var installed: Bool
    public var authenticated: Bool
    public var hasQuotaWindow: Bool
    public var versionLabel: String
    public var authDetail: String
    public var hasApiKey: Bool
    public var baseUrl: String
    public var authMode: String
    public var cliDisplayName: String
    public var latestVersion: String
    public var updateStatus: String
    public var usageStats: ProviderUsageStats?
    public var balanceLabel: String

    enum CodingKeys: String, CodingKey {
        case provider, cliLabel, planLabel, windowRemainingPercent, windowResetLabel, quotaWindows, isEnabled
        case installed, authenticated, hasQuotaWindow, versionLabel, authDetail, hasApiKey, baseUrl
        case authMode, cliDisplayName, latestVersion, updateStatus, usageStats, balanceLabel
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        provider = try c.decodeIfPresent(String.self, forKey: .provider) ?? ""
        cliLabel = try c.decodeIfPresent(String.self, forKey: .cliLabel) ?? ""
        planLabel = try c.decodeIfPresent(String.self, forKey: .planLabel) ?? ""
        windowRemainingPercent = try c.decodeIfPresent(Int.self, forKey: .windowRemainingPercent) ?? 100
        windowResetLabel = try c.decodeIfPresent(String.self, forKey: .windowResetLabel) ?? ""
        quotaWindows = try c.decodeIfPresent([QuotaWindowItem].self, forKey: .quotaWindows) ?? []
        isEnabled = try c.decodeIfPresent(Bool.self, forKey: .isEnabled) ?? true
        installed = try c.decodeIfPresent(Bool.self, forKey: .installed) ?? false
        authenticated = try c.decodeIfPresent(Bool.self, forKey: .authenticated) ?? installed
        hasQuotaWindow = try c.decodeIfPresent(Bool.self, forKey: .hasQuotaWindow) ?? false
        versionLabel = try c.decodeIfPresent(String.self, forKey: .versionLabel) ?? ""
        authDetail = try c.decodeIfPresent(String.self, forKey: .authDetail) ?? ""
        hasApiKey = try c.decodeIfPresent(Bool.self, forKey: .hasApiKey) ?? false
        baseUrl = try c.decodeIfPresent(String.self, forKey: .baseUrl) ?? ""
        authMode = try c.decodeIfPresent(String.self, forKey: .authMode) ?? ""
        cliDisplayName = try c.decodeIfPresent(String.self, forKey: .cliDisplayName) ?? ""
        latestVersion = try c.decodeIfPresent(String.self, forKey: .latestVersion) ?? ""
        updateStatus = try c.decodeIfPresent(String.self, forKey: .updateStatus) ?? ""
        usageStats = try c.decodeIfPresent(ProviderUsageStats.self, forKey: .usageStats)
        balanceLabel = try c.decodeIfPresent(String.self, forKey: .balanceLabel) ?? ""
    }

    public func toDomain() -> ProviderSubscriptionState {
        ProviderSubscriptionState(
            provider: provider,
            cliLabel: cliLabel,
            planLabel: planLabel,
            windowRemainingPercent: windowRemainingPercent,
            windowResetLabel: windowResetLabel,
            isEnabled: isEnabled,
            authenticated: authenticated,
            hasQuotaWindow: hasQuotaWindow,
            versionLabel: versionLabel,
            authDetail: authDetail,
            quotaWindows: quotaWindows,
            hasApiKey: hasApiKey,
            baseUrl: baseUrl,
            authMode: authMode,
            cliDisplayName: cliDisplayName,
            latestVersion: latestVersion,
            updateStatus: updateStatus,
            usageStats: usageStats,
            balanceLabel: balanceLabel
        )
    }
}

public struct WireExecutionSettings: Codable, Sendable {
    public var defaultWorkspaceIsolation: String
    public var defaultProjectsRootPath: String
    public var worktreeLocationMode: String
    public var defaultBranchPrefix: String
    public var autoInitGitOnCreate: Bool
    public var autoPullBeforeWorktree: Bool
    public var midTurnSendMode: String?
    public var defaultProviderName: String?
    public var defaultModelName: String?
    public var defaultReasoningEffort: String?
    public var defaultModelPermission: String?
    public var defaultFastMode: Bool?
    public var appLanguage: String?

    public init(
        defaultWorkspaceIsolation: String,
        defaultProjectsRootPath: String,
        worktreeLocationMode: String,
        defaultBranchPrefix: String,
        autoInitGitOnCreate: Bool,
        autoPullBeforeWorktree: Bool,
        midTurnSendMode: String? = "QUEUE",
        defaultProviderName: String? = nil,
        defaultModelName: String? = nil,
        defaultReasoningEffort: String? = nil,
        defaultModelPermission: String? = nil,
        defaultFastMode: Bool? = nil,
        appLanguage: String? = nil
    ) {
        self.defaultWorkspaceIsolation = defaultWorkspaceIsolation
        self.defaultProjectsRootPath = defaultProjectsRootPath
        self.worktreeLocationMode = worktreeLocationMode
        self.defaultBranchPrefix = defaultBranchPrefix
        self.autoInitGitOnCreate = autoInitGitOnCreate
        self.autoPullBeforeWorktree = autoPullBeforeWorktree
        self.midTurnSendMode = midTurnSendMode
        self.defaultProviderName = defaultProviderName
        self.defaultModelName = defaultModelName
        self.defaultReasoningEffort = defaultReasoningEffort
        self.defaultModelPermission = defaultModelPermission
        self.defaultFastMode = defaultFastMode
        self.appLanguage = appLanguage
    }
}

public struct WireStudioArtwork: Codable, Sendable {
    public var id: String
    public var prompt: String
    public var style: String
    public var ratio: String
    public var fileName: String
    public var downloadPath: String
    public var localPath: String?
    public var providerUsed: String?
    public var createdAtMs: Int64

    enum CodingKeys: String, CodingKey {
        case id, prompt, style, ratio, fileName, downloadPath, localPath, providerUsed, createdAtMs
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id) ?? ""
        prompt = try c.decodeIfPresent(String.self, forKey: .prompt) ?? ""
        style = try c.decodeIfPresent(String.self, forKey: .style) ?? ""
        ratio = try c.decodeIfPresent(String.self, forKey: .ratio) ?? ""
        fileName = try c.decodeIfPresent(String.self, forKey: .fileName) ?? ""
        downloadPath = try c.decodeIfPresent(String.self, forKey: .downloadPath) ?? ""
        localPath = try c.decodeIfPresent(String.self, forKey: .localPath)
        providerUsed = try c.decodeIfPresent(String.self, forKey: .providerUsed)
        createdAtMs = try c.decodeIfPresent(Int64.self, forKey: .createdAtMs) ?? 0
    }

    public init(
        id: String,
        prompt: String,
        style: String,
        ratio: String,
        fileName: String,
        downloadPath: String,
        localPath: String? = nil,
        providerUsed: String? = nil,
        createdAtMs: Int64 = 0
    ) {
        self.id = id
        self.prompt = prompt
        self.style = style
        self.ratio = ratio
        self.fileName = fileName
        self.downloadPath = downloadPath
        self.localPath = localPath
        self.providerUsed = providerUsed
        self.createdAtMs = createdAtMs
    }
}

public struct WireWorkspaceSnapshot: Codable, Sendable {
    public var rev: UInt64
    public var stateHash: String
    public var hostInfo: WireHostInfo
    public var projects: [WireProject]
    public var sessions: [WireChatSession]
    public var bots: [WireBotContact]
    public var botConversations: [WireBotConversation]
    public var scheduledTasks: [WireScheduledTask]
    public var providerSubscriptions: [WireProviderSubscription]
    public var modelCatalog: [WireModelOption]
    public var quota: QuotaSnapshot
    public var connectedHosts: [WireConnectedHost]
    public var settings: WireExecutionSettings
    public var plugins: [PluginExtension]?
    public var providerConfigs: [String: ProviderUserConfig]?
    public var studioArtworks: [WireStudioArtwork]?

    enum CodingKeys: String, CodingKey {
        case rev, stateHash, hostInfo, projects, sessions, bots, botConversations, scheduledTasks
        case providerSubscriptions, modelCatalog, quota, connectedHosts, settings, plugins, providerConfigs, studioArtworks
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        rev = try c.decodeIfPresent(UInt64.self, forKey: .rev) ?? 0
        stateHash = try c.decodeIfPresent(String.self, forKey: .stateHash) ?? ""
        hostInfo = try c.decode(WireHostInfo.self, forKey: .hostInfo)
        projects = try c.decodeIfPresent([WireProject].self, forKey: .projects) ?? []
        sessions = try c.decodeIfPresent([WireChatSession].self, forKey: .sessions) ?? []
        bots = try c.decodeIfPresent([WireBotContact].self, forKey: .bots) ?? []
        botConversations = try c.decodeIfPresent([WireBotConversation].self, forKey: .botConversations) ?? []
        scheduledTasks = try c.decodeIfPresent([WireScheduledTask].self, forKey: .scheduledTasks) ?? []
        providerSubscriptions = try c.decodeIfPresent([WireProviderSubscription].self, forKey: .providerSubscriptions) ?? []
        modelCatalog = try c.decodeIfPresent([WireModelOption].self, forKey: .modelCatalog) ?? []
        quota = try c.decode(QuotaSnapshot.self, forKey: .quota)
        connectedHosts = try c.decodeIfPresent([WireConnectedHost].self, forKey: .connectedHosts) ?? []
        settings = try c.decode(WireExecutionSettings.self, forKey: .settings)
        plugins = try c.decodeIfPresent([PluginExtension].self, forKey: .plugins)
        providerConfigs = try c.decodeIfPresent([String: ProviderUserConfig].self, forKey: .providerConfigs)
        studioArtworks = try c.decodeIfPresent([WireStudioArtwork].self, forKey: .studioArtworks)
    }

    public init(
        rev: UInt64, stateHash: String, hostInfo: WireHostInfo, projects: [WireProject], sessions: [WireChatSession],
        bots: [WireBotContact], botConversations: [WireBotConversation], scheduledTasks: [WireScheduledTask],
        providerSubscriptions: [WireProviderSubscription], modelCatalog: [WireModelOption] = [], quota: QuotaSnapshot,
        connectedHosts: [WireConnectedHost], settings: WireExecutionSettings, plugins: [PluginExtension]? = nil,
        providerConfigs: [String: ProviderUserConfig]? = nil, studioArtworks: [WireStudioArtwork]? = nil
    ) {
        self.rev = rev; self.stateHash = stateHash; self.hostInfo = hostInfo; self.projects = projects
        self.sessions = sessions; self.bots = bots; self.botConversations = botConversations
        self.scheduledTasks = scheduledTasks; self.providerSubscriptions = providerSubscriptions
        self.modelCatalog = modelCatalog; self.quota = quota; self.connectedHosts = connectedHosts
        self.settings = settings; self.plugins = plugins; self.providerConfigs = providerConfigs
        self.studioArtworks = studioArtworks
    }
}

public struct WireDeltaPatch: Codable, Sendable {
    public var rev: UInt64
    public var kind: String
    public var session: WireChatSession?
    public var sessions: [WireChatSession]?
    public var deletedSessionId: String?
    public var sessionId: String?
    public var messageId: String?
    public var textAppend: String?
    public var textReplace: String?
    public var isRunning: Bool?
    public var project: WireProject?
    public var deletedProjectId: String?
    public var bot: WireBotContact?
    public var deletedBotId: String?
    public var botConv: WireBotConversation?
    public var deletedBotConvId: String?
    public var botConvId: String?
    public var topicId: String?
    public var sideChatId: String?
    public var bubbleId: String?
    public var activityLabel: String?
    public var liveStatusText: String?
    public var liveEmoji: String?
    public var liveAction: String?
    public var liveEye: String?
    public var processStep: BotProcessStep?
    public var attachment: WireAttachment?
    public var scheduledTask: WireScheduledTask?
    public var deletedTaskId: String?
    public var providerSubscriptions: [WireProviderSubscription]?
    public var modelCatalog: [WireModelOption]?
    public var connectedHosts: [WireConnectedHost]?
    public var quota: QuotaSnapshot?
    public var plugins: [PluginExtension]?
    public var providerConfigs: [String: ProviderUserConfig]?
    public var settings: WireExecutionSettings?
    public var hostInfo: WireHostInfo?
    public var studioArtwork: WireStudioArtwork?
    public var studioArtworks: [WireStudioArtwork]?
    public var deletedArtworkId: String?

    public init(
        rev: UInt64 = 0,
        kind: String = "",
        session: WireChatSession? = nil,
        sessions: [WireChatSession]? = nil,
        deletedSessionId: String? = nil,
        sessionId: String? = nil,
        messageId: String? = nil,
        textAppend: String? = nil,
        textReplace: String? = nil,
        isRunning: Bool? = nil,
        project: WireProject? = nil,
        deletedProjectId: String? = nil,
        bot: WireBotContact? = nil,
        deletedBotId: String? = nil,
        botConv: WireBotConversation? = nil,
        deletedBotConvId: String? = nil,
        botConvId: String? = nil,
        topicId: String? = nil,
        sideChatId: String? = nil,
        bubbleId: String? = nil,
        activityLabel: String? = nil,
        liveStatusText: String? = nil,
        liveEmoji: String? = nil,
        liveAction: String? = nil,
        liveEye: String? = nil,
        processStep: BotProcessStep? = nil,
        attachment: WireAttachment? = nil,
        scheduledTask: WireScheduledTask? = nil,
        deletedTaskId: String? = nil,
        providerSubscriptions: [WireProviderSubscription]? = nil,
        modelCatalog: [WireModelOption]? = nil,
        connectedHosts: [WireConnectedHost]? = nil,
        quota: QuotaSnapshot? = nil,
        plugins: [PluginExtension]? = nil,
        providerConfigs: [String: ProviderUserConfig]? = nil,
        settings: WireExecutionSettings? = nil,
        hostInfo: WireHostInfo? = nil,
        studioArtwork: WireStudioArtwork? = nil,
        studioArtworks: [WireStudioArtwork]? = nil,
        deletedArtworkId: String? = nil
    ) {
        self.rev = rev
        self.kind = kind
        self.session = session
        self.sessions = sessions
        self.deletedSessionId = deletedSessionId
        self.sessionId = sessionId
        self.messageId = messageId
        self.textAppend = textAppend
        self.textReplace = textReplace
        self.isRunning = isRunning
        self.project = project
        self.deletedProjectId = deletedProjectId
        self.bot = bot
        self.deletedBotId = deletedBotId
        self.botConv = botConv
        self.deletedBotConvId = deletedBotConvId
        self.botConvId = botConvId
        self.topicId = topicId
        self.sideChatId = sideChatId
        self.bubbleId = bubbleId
        self.activityLabel = activityLabel
        self.liveStatusText = liveStatusText
        self.liveEmoji = liveEmoji
        self.liveAction = liveAction
        self.liveEye = liveEye
        self.processStep = processStep
        self.attachment = attachment
        self.scheduledTask = scheduledTask
        self.deletedTaskId = deletedTaskId
        self.providerSubscriptions = providerSubscriptions
        self.modelCatalog = modelCatalog
        self.connectedHosts = connectedHosts
        self.quota = quota
        self.plugins = plugins
        self.providerConfigs = providerConfigs
        self.settings = settings
        self.hostInfo = hostInfo
        self.studioArtwork = studioArtwork
        self.studioArtworks = studioArtworks
        self.deletedArtworkId = deletedArtworkId
    }
}

public struct WireNotifyEvent: Codable, Sendable {
    public var kind: String
    public var title: String
    public var body: String
    public var targetId: String
    public var targetType: String?
    public var senderId: String?
    public var senderName: String?
    public var senderAvatarStyle: String?
    public var senderAvatarColor: String?
    public var conversationName: String?
    public var topicId: String?
    public var sideChatId: String?
    public var bubbleId: String?
    public var projectId: String?
    public var isGroup: Bool?

    public init(
        kind: String,
        title: String,
        body: String,
        targetId: String,
        targetType: String? = nil,
        senderId: String? = nil,
        senderName: String? = nil,
        senderAvatarStyle: String? = nil,
        senderAvatarColor: String? = nil,
        conversationName: String? = nil,
        topicId: String? = nil,
        sideChatId: String? = nil,
        bubbleId: String? = nil,
        projectId: String? = nil,
        isGroup: Bool? = nil
    ) {
        self.kind = kind
        self.title = title
        self.body = body
        self.targetId = targetId
        self.targetType = targetType
        self.senderId = senderId
        self.senderName = senderName
        self.senderAvatarStyle = senderAvatarStyle
        self.senderAvatarColor = senderAvatarColor
        self.conversationName = conversationName
        self.topicId = topicId
        self.sideChatId = sideChatId
        self.bubbleId = bubbleId
        self.projectId = projectId
        self.isGroup = isGroup
    }
}

public struct WirePairInfo: Codable, Sendable {
    public var serverId: String
    public var endpoints: [String]
    public var pubKey: String
    public var offerUri: String?
    public var tailscaleEndpoints: [String]?
    public var tunnelUrl: String?
    public var relayUrl: String?
    public var expiresAtUnix: Int64?

    enum CodingKeys: String, CodingKey {
        case serverId, endpoints, pubKey, hostPublicKey, offerUri, pairingOfferUri, tailscaleEndpoints, tunnelUrl, relayUrl, expiresAtUnix
    }

    public init(
        serverId: String,
        endpoints: [String] = [],
        pubKey: String = "",
        offerUri: String? = nil,
        tailscaleEndpoints: [String]? = nil,
        tunnelUrl: String? = nil,
        relayUrl: String? = nil,
        expiresAtUnix: Int64? = nil
    ) {
        self.serverId = serverId
        self.endpoints = endpoints
        self.pubKey = pubKey
        self.offerUri = offerUri
        self.tailscaleEndpoints = tailscaleEndpoints
        self.tunnelUrl = tunnelUrl
        self.relayUrl = relayUrl
        self.expiresAtUnix = expiresAtUnix
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        serverId = (try? c.decodeIfPresent(String.self, forKey: .serverId)) ?? ""
        endpoints = (try? c.decodeIfPresent([String].self, forKey: .endpoints)) ?? []
        pubKey = (try? c.decodeIfPresent(String.self, forKey: .pubKey))
            ?? (try? c.decodeIfPresent(String.self, forKey: .hostPublicKey))
            ?? ""
        offerUri = (try? c.decodeIfPresent(String.self, forKey: .offerUri))
            ?? (try? c.decodeIfPresent(String.self, forKey: .pairingOfferUri))
        tailscaleEndpoints = try? c.decodeIfPresent([String].self, forKey: .tailscaleEndpoints)
        tunnelUrl = try? c.decodeIfPresent(String.self, forKey: .tunnelUrl)
        relayUrl = try? c.decodeIfPresent(String.self, forKey: .relayUrl)
        expiresAtUnix = try? c.decodeIfPresent(Int64.self, forKey: .expiresAtUnix)
    }

    public func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(serverId, forKey: .serverId)
        try c.encode(endpoints, forKey: .endpoints)
        try c.encode(pubKey, forKey: .pubKey)
        try c.encodeIfPresent(offerUri, forKey: .offerUri)
        try c.encodeIfPresent(tailscaleEndpoints, forKey: .tailscaleEndpoints)
        try c.encodeIfPresent(tunnelUrl, forKey: .tunnelUrl)
        try c.encodeIfPresent(relayUrl, forKey: .relayUrl)
        try c.encodeIfPresent(expiresAtUnix, forKey: .expiresAtUnix)
    }
}

public struct WirePairingOfferPayload: Codable, Sendable {
    public var v: Int?
    public var sid: String
    public var n: String?
    public var os: String?
    public var pk: String
    public var ot: String?
    public var exp: Int64?
    public var ep: [String]?
    public var ts: [String]?
    public var tu: String?
    public var ru: String?
    public var isExpired: Bool {
        guard let exp, exp > 0 else { return false }
        return Int64(Date().timeIntervalSince1970) > exp
    }
}

public struct WireBrowserFrameEvent: Codable, Sendable, Equatable {
    public var sessionId: String
    public var seq: UInt64
    public var data: String?
    public var width: Int
    public var height: Int
    public var viewportWidth: Int
    public var viewportHeight: Int
    public var viewportMode: String
    public var controlMode: String
    public var pageUrl: String
    public var pageTitle: String
    public var focusedInputKind: String
    public var focusedInputLabel: String
    public var hasPasswordField: Bool
    public var canGoBack: Bool
    public var canGoForward: Bool
    public var isLoading: Bool
    public var timestampMs: Int64
    public var rawJpegData: Data? = nil

    enum CodingKeys: String, CodingKey {
        case sessionId, seq, data, width, height, viewportWidth, viewportHeight
        case viewportMode, controlMode, pageUrl, pageTitle
        case focusedInputKind, focusedInputLabel, hasPasswordField
        case canGoBack, canGoForward, isLoading, timestampMs
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        sessionId = try c.decodeIfPresent(String.self, forKey: .sessionId) ?? ""
        seq = try c.decodeIfPresent(UInt64.self, forKey: .seq) ?? 0
        data = try c.decodeIfPresent(String.self, forKey: .data)
        width = try c.decodeIfPresent(Int.self, forKey: .width) ?? 390
        height = try c.decodeIfPresent(Int.self, forKey: .height) ?? 760
        viewportWidth = try c.decodeIfPresent(Int.self, forKey: .viewportWidth) ?? 390
        viewportHeight = try c.decodeIfPresent(Int.self, forKey: .viewportHeight) ?? 760
        viewportMode = try c.decodeIfPresent(String.self, forKey: .viewportMode) ?? "MOBILE"
        controlMode = try c.decodeIfPresent(String.self, forKey: .controlMode) ?? "USER"
        pageUrl = try c.decodeIfPresent(String.self, forKey: .pageUrl) ?? ""
        pageTitle = try c.decodeIfPresent(String.self, forKey: .pageTitle) ?? ""
        focusedInputKind = try c.decodeIfPresent(String.self, forKey: .focusedInputKind) ?? ""
        focusedInputLabel = try c.decodeIfPresent(String.self, forKey: .focusedInputLabel) ?? ""
        hasPasswordField = try c.decodeIfPresent(Bool.self, forKey: .hasPasswordField) ?? false
        canGoBack = try c.decodeIfPresent(Bool.self, forKey: .canGoBack) ?? false
        canGoForward = try c.decodeIfPresent(Bool.self, forKey: .canGoForward) ?? false
        isLoading = try c.decodeIfPresent(Bool.self, forKey: .isLoading) ?? false
        timestampMs = try c.decodeIfPresent(Int64.self, forKey: .timestampMs) ?? 0
    }
}

public struct WireBrowserTakeoverState: Codable, Sendable, Equatable {
    public var sessionId: String
    public var pageUrl: String
    public var pageTitle: String
    public var viewportMode: String
    public var controlMode: String
    public var viewportWidth: Int
    public var viewportHeight: Int
    public var frameBase64: String?
    public var frameWidth: Int
    public var frameHeight: Int
    public var seq: UInt64
    public var focusedInputKind: String
    public var focusedInputLabel: String
    public var hasPasswordField: Bool
    public var canGoBack: Bool
    public var canGoForward: Bool
    public var isLoading: Bool
    public var selectedText: String?

    enum CodingKeys: String, CodingKey {
        case sessionId, pageUrl, pageTitle, viewportMode, controlMode
        case viewportWidth, viewportHeight, frameBase64, frameWidth, frameHeight, seq
        case focusedInputKind, focusedInputLabel, hasPasswordField
        case canGoBack, canGoForward, isLoading, selectedText
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        sessionId = try c.decodeIfPresent(String.self, forKey: .sessionId) ?? ""
        pageUrl = try c.decodeIfPresent(String.self, forKey: .pageUrl) ?? ""
        pageTitle = try c.decodeIfPresent(String.self, forKey: .pageTitle) ?? ""
        viewportMode = try c.decodeIfPresent(String.self, forKey: .viewportMode) ?? "MOBILE"
        controlMode = try c.decodeIfPresent(String.self, forKey: .controlMode) ?? "USER"
        viewportWidth = try c.decodeIfPresent(Int.self, forKey: .viewportWidth) ?? 390
        viewportHeight = try c.decodeIfPresent(Int.self, forKey: .viewportHeight) ?? 760
        frameBase64 = try c.decodeIfPresent(String.self, forKey: .frameBase64)
        frameWidth = try c.decodeIfPresent(Int.self, forKey: .frameWidth) ?? viewportWidth
        frameHeight = try c.decodeIfPresent(Int.self, forKey: .frameHeight) ?? viewportHeight
        seq = try c.decodeIfPresent(UInt64.self, forKey: .seq) ?? 0
        focusedInputKind = try c.decodeIfPresent(String.self, forKey: .focusedInputKind) ?? ""
        focusedInputLabel = try c.decodeIfPresent(String.self, forKey: .focusedInputLabel) ?? ""
        hasPasswordField = try c.decodeIfPresent(Bool.self, forKey: .hasPasswordField) ?? false
        canGoBack = try c.decodeIfPresent(Bool.self, forKey: .canGoBack) ?? false
        canGoForward = try c.decodeIfPresent(Bool.self, forKey: .canGoForward) ?? false
        isLoading = try c.decodeIfPresent(Bool.self, forKey: .isLoading) ?? false
        selectedText = try c.decodeIfPresent(String.self, forKey: .selectedText)
    }
}

public struct WireTurnPhaseEvent: Codable, Sendable, Equatable {
    public var targetType: String
    public var phase: String
    public var sessionId: String?
    public var messageId: String?
    public var botConvId: String?
    public var topicId: String?
    public var sideChatId: String?
    public var bubbleId: String?

    public init(
        targetType: String = "",
        phase: String = "",
        sessionId: String? = nil,
        messageId: String? = nil,
        botConvId: String? = nil,
        topicId: String? = nil,
        sideChatId: String? = nil,
        bubbleId: String? = nil
    ) {
        self.targetType = targetType
        self.phase = phase
        self.sessionId = sessionId
        self.messageId = messageId
        self.botConvId = botConvId
        self.topicId = topicId
        self.sideChatId = sideChatId
        self.bubbleId = bubbleId
    }
}

public struct WireRpcEnvelope: Codable, Sendable {
    public var id: String?
    public var type: String?
    public var method: String?
    public var params: WireAnyJSON?
    public var ok: Bool?
    public var error: String?
    public var result: WireAnyJSON?
    public var delta: WireDeltaPatch?
    public var deltas: [WireDeltaPatch]?
    public var notify: WireNotifyEvent?
    public var snapshot: WireWorkspaceSnapshot?
    public var browserFrame: WireBrowserFrameEvent?
    public var turnPhase: WireTurnPhaseEvent?
    public var timestampMs: Int64?

    enum CodingKeys: String, CodingKey {
        case id, type, method, params, ok, error, result
        case delta, deltas, notify, snapshot, browserFrame, turnPhase, timestampMs
    }

    public init(
        id: String? = nil,
        type: String? = nil,
        method: String? = nil,
        params: WireAnyJSON? = nil,
        ok: Bool? = nil,
        error: String? = nil,
        result: WireAnyJSON? = nil,
        delta: WireDeltaPatch? = nil,
        deltas: [WireDeltaPatch]? = nil,
        notify: WireNotifyEvent? = nil,
        snapshot: WireWorkspaceSnapshot? = nil,
        browserFrame: WireBrowserFrameEvent? = nil,
        turnPhase: WireTurnPhaseEvent? = nil,
        timestampMs: Int64? = nil
    ) {
        self.id = id
        self.type = type
        self.method = method
        self.params = params
        self.ok = ok
        self.error = error
        self.result = result
        self.delta = delta
        self.deltas = deltas
        self.notify = notify
        self.snapshot = snapshot
        self.browserFrame = browserFrame
        self.turnPhase = turnPhase
        self.timestampMs = timestampMs
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id)
        type = try c.decodeIfPresent(String.self, forKey: .type)
        method = try c.decodeIfPresent(String.self, forKey: .method)
        params = try c.decodeIfPresent(WireAnyJSON.self, forKey: .params)
        ok = try c.decodeIfPresent(Bool.self, forKey: .ok)
        error = try c.decodeIfPresent(String.self, forKey: .error)
        result = try c.decodeIfPresent(WireAnyJSON.self, forKey: .result)
        delta = try c.decodeIfPresent(WireDeltaPatch.self, forKey: .delta)
        deltas = try c.decodeIfPresent([WireDeltaPatch].self, forKey: .deltas)
        notify = try c.decodeIfPresent(WireNotifyEvent.self, forKey: .notify)
        snapshot = try c.decodeIfPresent(WireWorkspaceSnapshot.self, forKey: .snapshot)
        turnPhase = try c.decodeIfPresent(WireTurnPhaseEvent.self, forKey: .turnPhase)
        timestampMs = try c.decodeIfPresent(Int64.self, forKey: .timestampMs)
        if let nested = try c.decodeIfPresent(WireBrowserFrameEvent.self, forKey: .browserFrame) {
            browserFrame = nested
        } else if type == "browser.frame" {
            browserFrame = try? WireBrowserFrameEvent(from: decoder)
        } else {
            browserFrame = nil
        }
    }
}

public enum WireAnyJSON: Codable, Sendable {
    case object([String: WireAnyJSON])
    case array([WireAnyJSON])
    case string(String)
    case number(Double)
    case bool(Bool)
    case null

    public init(from decoder: Decoder) throws {
        let c = try decoder.singleValueContainer()
        if c.decodeNil() { self = .null }
        else if let b = try? c.decode(Bool.self) { self = .bool(b) }
        else if let n = try? c.decode(Double.self) { self = .number(n) }
        else if let s = try? c.decode(String.self) { self = .string(s) }
        else if let a = try? c.decode([WireAnyJSON].self) { self = .array(a) }
        else if let o = try? c.decode([String: WireAnyJSON].self) { self = .object(o) }
        else { self = .null }
    }

    public func encode(to encoder: Encoder) throws {
        var c = encoder.singleValueContainer()
        switch self {
        case .object(let o): try c.encode(o)
        case .array(let a): try c.encode(a)
        case .string(let s): try c.encode(s)
        case .number(let n): try c.encode(n)
        case .bool(let b): try c.encode(b)
        case .null: try c.encodeNil()
        }
    }
}

private struct AnyEncodable: Encodable {
    let encodeFn: (Encoder) throws -> Void
    init<T: Encodable>(_ value: T) { encodeFn = value.encode }
    func encode(to encoder: Encoder) throws { try encodeFn(encoder) }
}

private struct OutgoingRPCRequest<P: Encodable>: Encodable {
    let id: String
    let method: String
    let params: P
}

private struct E2EEBox: Codable {
    let e2ee: String?
    let e2ee2: String?
}

internal struct RelayControlEnvelope: Codable, Sendable {
    let type: String?
    let serverId: String?
    let pubKey: String?
    let payload: String?
    let error: String?
}

private struct PreE2EECheckEnvelope: Decodable {
    let id: String?
    let type: String?
}

private struct OKOnlyEnvelope: Decodable {
    let ok: Bool?
    let error: String?
}

private struct TypedRPCEnvelope<R: Decodable>: Decodable {
    let ok: Bool?
    let error: String?
    let result: R?

    enum CodingKeys: String, CodingKey {
        case ok, error, result
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        ok = try c.decodeIfPresent(Bool.self, forKey: .ok)
        error = try c.decodeIfPresent(String.self, forKey: .error)
        result = try? c.decodeIfPresent(R.self, forKey: .result)
    }
}

/// Lightweight WS frame envelope that skips decoding unused `params`/`result` trees
/// and only decodes the specific payload matching `type`.
private struct IncomingFrameEnvelope: Decodable {
    let id: String?
    let type: String?
    let delta: WireDeltaPatch?
    let deltas: [WireDeltaPatch]?
    let notify: WireNotifyEvent?
    let snapshot: WireWorkspaceSnapshot?
    let browserFrame: WireBrowserFrameEvent?

    enum CodingKeys: String, CodingKey {
        case id, type, delta, deltas, notify, snapshot, browserFrame
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id)
        type = try c.decodeIfPresent(String.self, forKey: .type)
        switch type {
        case "sync.snapshot":
            snapshot = try c.decodeIfPresent(WireWorkspaceSnapshot.self, forKey: .snapshot)
            delta = nil
            deltas = nil
            notify = nil
            browserFrame = nil
        case "sync.delta":
            delta = try c.decodeIfPresent(WireDeltaPatch.self, forKey: .delta)
            deltas = nil
            notify = nil
            snapshot = nil
            browserFrame = nil
        case "sync.delta_batch":
            deltas = try c.decodeIfPresent([WireDeltaPatch].self, forKey: .deltas)
            delta = nil
            notify = nil
            snapshot = nil
            browserFrame = nil
        case "notify":
            notify = try c.decodeIfPresent(WireNotifyEvent.self, forKey: .notify)
            delta = nil
            deltas = nil
            snapshot = nil
            browserFrame = nil
        case "browser.frame":
            delta = nil
            deltas = nil
            notify = nil
            snapshot = nil
            if let nested = try c.decodeIfPresent(WireBrowserFrameEvent.self, forKey: .browserFrame) {
                browserFrame = nested
            } else {
                browserFrame = try? WireBrowserFrameEvent(from: decoder)
            }
        default:
            delta = nil
            deltas = nil
            notify = nil
            snapshot = nil
            browserFrame = nil
        }
    }
}

// MARK: - Live WebSocket + E2EE Client

public final class MiloDaemonClient: @unchecked Sendable {
    public static let shared = MiloDaemonClient()
    public static let defaultSupervisedPort: Int = 8787

    private static let clientIdentityKeychainService = "com.nexusai.milo.desktop.identity"
    private static let clientIdentityKeychainAccount = "client_x25519_v1"
    private static let clientDeviceIdDefaultsKey = "com.nexusai.milo.desktop.clientDeviceId"

    private var onSnapshotHandler: (@Sendable (WireWorkspaceSnapshot) -> Void)?
    private var onDeltaHandler: (@Sendable (WireDeltaPatch) -> Void)?
    private var onDeltaBatchHandler: (@Sendable ([WireDeltaPatch]) -> Void)?
    private var onNotifyHandler: (@Sendable (WireNotifyEvent) -> Void)?
    private var onConnectionChangedHandler: (@Sendable (Bool, WireHostInfo?) -> Void)?
    private var browserFrameListeners: [String: @Sendable (WireBrowserFrameEvent) -> Void] = [:]
    private var seedProvider: (@Sendable () -> WireWorkspaceSnapshot?)?
    private var pendingCallbacks: [String: @Sendable (Result<Data, Error>) -> Void] = [:]

    private struct SessionChunkKey: Hashable {
        let sessionId: String
        let messageId: String
    }

    private struct BotChunkKey: Hashable {
        let botConvId: String
        let topicId: String
        let sideChatId: String
        let bubbleId: String
    }

    private let lock = NSLock()
    private let identityKeyLock = NSLock()
    /// Dedicated receive-path locks so ChaCha20-Poly1305 AEAD decrypt and JSON decoding NEVER contend
    /// with `@MainActor` callers querying `isConnected` / `sendRPC` under `self.lock`.
    private let recvCryptoLock = NSLock()
    private let incomingDecodeLock = NSLock()
    // Keep timer drains and inbound commits ordered through delivery to the store.
    private let inboundEmitLock = NSRecursiveLock()
    private let incomingDecoder = JSONDecoder()
    private let chunkFlushQueue = DispatchQueue(label: "com.milo.daemon.ws.chunks", qos: .userInteractive)
    private let sendQueue = DispatchQueue(label: "com.milo.daemon.ws.send", qos: .userInitiated)
    private let session: URLSession
    private var task: URLSessionWebSocketTask?
    private var activeWSURL: URL?
    private var activeHTTPURL: URL?
    private var started = false
    private var connected = false
    private var reconnectAttempt: Int = 0
    private var lastRev: UInt64 = 0
    private var lastStateHash: String = ""
    private var reqCounter: UInt64 = 0
    private var e2eeRequired: Bool = true
    private var pendingUpgradeReqID: String?
    private var relayMode = false
    private var relayClientPub: Data?
    private var pendingRelayReadyHandler: (@Sendable (Result<RelayControlEnvelope, Error>) -> Void)?
    private var bufferedRelayReadyResult: Result<RelayControlEnvelope, Error>?
    private var e2eeKey: Data?
    private var nkV2 = false
    private var c2sKey: Data?
    private var s2cKey: Data?
    private var sendSeq: UInt64 = 0
    private var recvMaxSeq: UInt64 = 0
    private var recvBitmap: UInt64 = 0
    private var safetyCode: String?
    private var authToken: String?
    private var cachedLoopbackAuthToken: String?
    private var cachedLoopbackAuthDir: URL?
    private var expectedHostPubKey: String?
    private var localDataDir: URL?
    private var localSupervisedPort: Int = 8787
    private var cachedClientIdentityKey: Curve25519.KeyAgreement.PrivateKey?
    private var cachedClientDeviceId: String?
    private var hostInfoCache: WireHostInfo?
    private var sessionThinkingChunks: [SessionChunkKey: String] = [:]
    private var sessionThinkingOrder: [SessionChunkKey] = []
    private var sessionMessageChunks: [SessionChunkKey: String] = [:]
    private var sessionMessageOrder: [SessionChunkKey] = []
    private var botThinkingChunks: [BotChunkKey: String] = [:]
    private var botThinkingOrder: [BotChunkKey] = []
    private var botBubbleChunks: [BotChunkKey: String] = [:]
    private var botBubbleOrder: [BotChunkKey] = []
    private var chunkFlushTimer: DispatchSourceTimer?
    private var lastChunkFlushUptime: TimeInterval = 0
    private static let chunkCoalesceIntervalSec: TimeInterval = 0.024
    private var resyncInFlight = false
    private var resyncFailureCount = 0
    private var lastResyncAt: Date = .distantPast
    private var pendingResyncTimer: DispatchSourceTimer?
    private let uploadProgressDelegate = MiloAttachmentUploadDelegate()
    private let uploadSession: URLSession
    private let downloadDelegate = MiloAttachmentDownloadDelegate()
    private let downloadSession: URLSession
    private var activeHTTPUploadTasks: [String: URLSessionUploadTask] = [:]
    private var cancelledUploadIDs: Set<String> = []
    internal private(set) var debugPreE2EERejectedFrameCount: Int = 0
    private var debugRecordTransientOutboxOnly: Bool = false
    private var debugRecordedTransientFrames: [String] = []

    public func setAuthToken(_ token: String?) {
        lock.withLock {
            let trimmed = token?.trimmingCharacters(in: .whitespacesAndNewlines)
            authToken = (trimmed?.isEmpty == false) ? trimmed : nil
        }
    }

    public func setExpectedHostPubKey(_ pubKey: String?) {
        lock.withLock {
            let trimmed = pubKey?.trimmingCharacters(in: .whitespacesAndNewlines)
            expectedHostPubKey = (trimmed?.isEmpty == false) ? trimmed : nil
        }
    }

    public func setE2EERequired(_ required: Bool) {
        lock.withLock {
            e2eeRequired = required
        }
    }

    public func setLocalSupervisedPort(_ port: Int) {
        guard port > 0 && port <= 65535 else { return }
        lock.withLock {
            localSupervisedPort = port
        }
    }

    public func setLocalDataDir(_ dir: URL?) {
        lock.withLock {
            localDataDir = dir
            cachedLoopbackAuthToken = nil
            cachedLoopbackAuthDir = nil
        }
        identityKeyLock.withLock {
            cachedClientIdentityKey = nil
            cachedClientDeviceId = nil
        }
    }

    private func invalidateCachedLoopbackAuthToken() {
        lock.withLock {
            cachedLoopbackAuthToken = nil
            cachedLoopbackAuthDir = nil
        }
    }

    public static func isLoopbackHost(_ host: String?) -> Bool {
        guard let raw = host?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(), !raw.isEmpty else {
            return false
        }
        let clean = raw.trimmingCharacters(in: CharacterSet(charactersIn: "[]"))
        return clean == "127.0.0.1" || clean == "localhost" || clean == "::1"
    }

    public static func isRelayWSURL(_ url: URL) -> Bool {
        url.path.lowercased().contains("/v1/relay/")
    }

    public static func isTLSOrLoopback(_ url: URL) -> Bool {
        let scheme = url.scheme?.lowercased() ?? ""
        if scheme == "wss" || scheme == "https" {
            return true
        }
        return isLoopbackHost(url.host)
    }

    public static func canUseDirectHTTPTransport(_ url: URL) -> Bool {
        !isRelayWSURL(url) && isTLSOrLoopback(url)
    }

    public static func buildRelayClientWSURL(rawRelayURL: String, serverId: String) -> URL? {
        var clean = rawRelayURL.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanSid = serverId.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return nil }
        let lower = clean.lowercased()
        if lower.hasPrefix("https://") {
            clean = "wss://" + clean.dropFirst(8)
        } else if lower.hasPrefix("http://") {
            clean = "ws://" + clean.dropFirst(7)
        } else if !lower.hasPrefix("wss://") && !lower.hasPrefix("ws://") {
            clean = "wss://" + clean
        }
        guard var comps = URLComponents(string: clean), let host = comps.host, !host.isEmpty else {
            return nil
        }
        if comps.path.contains("/v1/relay/host") {
            comps.path = comps.path.replacingOccurrences(of: "/v1/relay/host", with: "/v1/relay/client")
        } else if !comps.path.lowercased().contains("/v1/relay/") {
            var base = comps.path
            while base.hasSuffix("/") { base.removeLast() }
            if base.lowercased().hasSuffix("/ws") {
                base = String(base.dropLast(3))
            }
            comps.path = base + "/v1/relay/client"
        }
        if !cleanSid.isEmpty {
            var items = (comps.queryItems ?? []).filter { $0.name != "serverId" }
            items.append(URLQueryItem(name: "serverId", value: cleanSid))
            comps.queryItems = items
        }
        return comps.url
    }

    internal static func wallClockSeededSendSeq() -> UInt64 {
        let nowMs = max(Int64(1), Int64(Date().timeIntervalSince1970 * 1000.0))
        return UInt64(nowMs) << 16
    }

    private func loadLoopbackAuthTokenLocked() -> String? {
        let dir = localDataDir ?? FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent(".milo", isDirectory: true)
        if let cached = cachedLoopbackAuthToken, cachedLoopbackAuthDir == dir {
            return cached
        }
        let tokenFile = dir.appendingPathComponent("local_auth_token")
        guard let raw = try? String(contentsOf: tokenFile, encoding: .utf8) else { return nil }
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        cachedLoopbackAuthToken = trimmed
        cachedLoopbackAuthDir = dir
        return trimmed
    }

    internal func effectiveBearerToken(for url: URL) -> String? {
        guard Self.canUseDirectHTTPTransport(url) else {
            return nil
        }
        return lock.withLock {
            if let ws = activeWSURL, Self.isRelayWSURL(ws) {
                let wsHost = ws.host?.lowercased() ?? ""
                let reqHost = url.host?.lowercased() ?? ""
                let wsDefaultPort = (ws.scheme?.lowercased() == "wss") ? 443 : 80
                let reqDefaultPort = (url.scheme?.lowercased() == "https") ? 443 : 80
                if !wsHost.isEmpty && wsHost == reqHost && (ws.port ?? wsDefaultPort) == (url.port ?? reqDefaultPort) {
                    return nil
                }
            }
            if let tok = authToken, !tok.isEmpty {
                return tok
            }
            let scheme = url.scheme?.lowercased() ?? ""
            let isPlainLoopbackScheme = scheme == "http" || scheme == "ws" || scheme.isEmpty
            if Self.isLoopbackHost(url.host),
               isPlainLoopbackScheme,
               (url.port ?? Self.defaultSupervisedPort) == localSupervisedPort,
               (expectedHostPubKey ?? "").isEmpty {
                return loadLoopbackAuthTokenLocked()
            }
            return nil
        }
    }

    private func canUseActiveDirectHTTP(base: URL) -> Bool {
        guard Self.canUseDirectHTTPTransport(base) else { return false }
        let activeWS = lock.withLock { activeWSURL }
        if let activeWS, Self.isRelayWSURL(activeWS) {
            return false
        }
        return true
    }

    private static func readKeychainClientIdentityKeyData() -> Data? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: clientIdentityKeychainService,
            kSecAttrAccount as String: clientIdentityKeychainAccount,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne
        ]
        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)
        guard status == errSecSuccess, let data = item as? Data, data.count == 32 else { return nil }
        return data
    }

    @discardableResult
    private static func writeKeychainClientIdentityKeyData(_ data: Data) -> Bool {
        guard data.count == 32 else { return false }
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: clientIdentityKeychainService,
            kSecAttrAccount as String: clientIdentityKeychainAccount
        ]
        let attrs: [String: Any] = [
            kSecValueData as String: data,
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        ]
        if SecItemUpdate(query as CFDictionary, attrs as CFDictionary) == errSecSuccess {
            return true
        }
        var addQuery = query
        for (k, v) in attrs { addQuery[k] = v }
        return SecItemAdd(addQuery as CFDictionary, nil) == errSecSuccess
    }

    private static func writeSecure0600File(at fileURL: URL, contents: Data) {
        let fm = FileManager.default
        let dir = fileURL.deletingLastPathComponent()
        try? fm.createDirectory(at: dir, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
        try? fm.setAttributes([.posixPermissions: 0o700], ofItemAtPath: dir.path)
        let tmp = dir.appendingPathComponent(".\(fileURL.lastPathComponent).\(UUID().uuidString).tmp")
        _ = fm.createFile(atPath: tmp.path, contents: contents, attributes: [.posixPermissions: 0o600])
        try? fm.setAttributes([.posixPermissions: 0o600], ofItemAtPath: tmp.path)
        if fm.fileExists(atPath: fileURL.path) {
            _ = try? fm.replaceItemAt(fileURL, withItemAt: tmp)
        } else {
            try? fm.moveItem(at: tmp, to: fileURL)
        }
        try? fm.removeItem(at: tmp)
        try? fm.setAttributes([.posixPermissions: 0o600], ofItemAtPath: fileURL.path)
    }

    private static func fallbackIdentityKeyFileURL() -> URL? {
        guard let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first else {
            return nil
        }
        return appSupport
            .appendingPathComponent("MiloDesktop", isDirectory: true)
            .appendingPathComponent("client_x25519.key")
    }

    internal func loadOrCreateClientIdentityKey() -> Curve25519.KeyAgreement.PrivateKey {
        let overrideDir = lock.withLock { localDataDir }
        return identityKeyLock.withLock {
            if let cached = cachedClientIdentityKey {
                return cached
            }
            if let overrideDir {
                let keyFile = overrideDir.appendingPathComponent("client_x25519.key")
                if let rawStr = try? String(contentsOf: keyFile, encoding: .utf8),
                   let rawData = Data(base64Encoded: rawStr.trimmingCharacters(in: .whitespacesAndNewlines)),
                   rawData.count == 32,
                   let loaded = try? Curve25519.KeyAgreement.PrivateKey(rawRepresentation: rawData) {
                    cachedClientIdentityKey = loaded
                    return loaded
                }
                let fresh = Curve25519.KeyAgreement.PrivateKey()
                let encoded = Data(fresh.rawRepresentation.base64EncodedString().utf8)
                Self.writeSecure0600File(at: keyFile, contents: encoded)
                cachedClientIdentityKey = fresh
                return fresh
            }

            if let kcRaw = Self.readKeychainClientIdentityKeyData(),
               let loaded = try? Curve25519.KeyAgreement.PrivateKey(rawRepresentation: kcRaw) {
                cachedClientIdentityKey = loaded
                return loaded
            }
            if let fallbackURL = Self.fallbackIdentityKeyFileURL(),
               let rawStr = try? String(contentsOf: fallbackURL, encoding: .utf8),
               let rawData = Data(base64Encoded: rawStr.trimmingCharacters(in: .whitespacesAndNewlines)),
               rawData.count == 32,
               let loaded = try? Curve25519.KeyAgreement.PrivateKey(rawRepresentation: rawData) {
                if Self.writeKeychainClientIdentityKeyData(rawData) {
                    try? FileManager.default.removeItem(at: fallbackURL)
                }
                cachedClientIdentityKey = loaded
                return loaded
            }

            let fresh = Curve25519.KeyAgreement.PrivateKey()
            let raw32 = fresh.rawRepresentation
            if !Self.writeKeychainClientIdentityKeyData(raw32),
               let fallbackURL = Self.fallbackIdentityKeyFileURL() {
                Self.writeSecure0600File(at: fallbackURL, contents: Data(raw32.base64EncodedString().utf8))
            }
            cachedClientIdentityKey = fresh
            return fresh
        }
    }

    public func clientIdentityPublicKeyBase64() -> String {
        loadOrCreateClientIdentityKey().publicKey.rawRepresentation.base64EncodedString()
    }

    internal func loadOrCreateClientDeviceId() -> String {
        let overrideDir = lock.withLock { localDataDir }
        return identityKeyLock.withLock {
            if let cached = cachedClientDeviceId, !cached.isEmpty {
                return cached
            }
            if let overrideDir {
                let idFile = overrideDir.appendingPathComponent("client_device_id")
                if let existing = (try? String(contentsOf: idFile, encoding: .utf8))?.trimmingCharacters(in: .whitespacesAndNewlines),
                   !existing.isEmpty {
                    cachedClientDeviceId = existing
                    return existing
                }
                let generated = "mac_" + String(UUID().uuidString.replacingOccurrences(of: "-", with: "").lowercased().prefix(12))
                Self.writeSecure0600File(at: idFile, contents: Data(generated.utf8))
                cachedClientDeviceId = generated
                return generated
            }
            if let existing = UserDefaults.standard.string(forKey: Self.clientDeviceIdDefaultsKey)?.trimmingCharacters(in: .whitespacesAndNewlines),
               !existing.isEmpty {
                cachedClientDeviceId = existing
                return existing
            }
            let generated = "mac_" + String(UUID().uuidString.replacingOccurrences(of: "-", with: "").lowercased().prefix(12))
            UserDefaults.standard.set(generated, forKey: Self.clientDeviceIdDefaultsKey)
            cachedClientDeviceId = generated
            return generated
        }
    }

    private static func randomNonceBase64URL(byteCount: Int = 32) -> String? {
        var buf = Data(count: byteCount)
        let status = buf.withUnsafeMutableBytes { raw -> OSStatus in
            guard let base = raw.baseAddress else { return errSecParam }
            return SecRandomCopyBytes(kSecRandomDefault, byteCount, base)
        }
        guard status == errSecSuccess else { return nil }
        return buf.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    public init() {
        let cfg = URLSessionConfiguration.default
        cfg.waitsForConnectivity = false
        cfg.timeoutIntervalForRequest = 10
        self.session = URLSession(configuration: cfg)
        let upCfg = URLSessionConfiguration.default
        upCfg.waitsForConnectivity = false
        upCfg.timeoutIntervalForRequest = 120
        upCfg.timeoutIntervalForResource = 600
        self.uploadSession = URLSession(configuration: upCfg, delegate: uploadProgressDelegate, delegateQueue: nil)
        let dlCfg = URLSessionConfiguration.default
        dlCfg.waitsForConnectivity = false
        dlCfg.timeoutIntervalForRequest = 180
        dlCfg.timeoutIntervalForResource = 600
        self.downloadSession = URLSession(configuration: dlCfg, delegate: downloadDelegate, delegateQueue: nil)
    }

    /// Cleanly tears down all timers, pending callbacks, uploads, downloads, and underlying URLSessions.
    public func invalidate() {
        stop()
        let uploads: [URLSessionUploadTask] = lock.withLock {
            let tasks = Array(activeHTTPUploadTasks.values)
            activeHTTPUploadTasks.removeAll()
            return tasks
        }
        uploads.forEach { $0.cancel() }
        session.invalidateAndCancel()
        uploadSession.invalidateAndCancel()
        downloadSession.invalidateAndCancel()
    }

    public var isConnectedToLoopbackHost: Bool {
        lock.withLock {
            guard let base = activeHTTPURL else { return true }
            return Self.isLoopbackHost(base.host)
        }
    }

    public var currentCacheNamespace: String {
        lock.withLock {
            let base = activeHTTPURL ?? URL(string: "http://127.0.0.1:8787")!
            let isLocal = (activeHTTPURL == nil) || Self.isLoopbackHost(base.host)
            let raw = (hostInfoCache?.serverId.trimmingCharacters(in: .whitespacesAndNewlines)).flatMap { $0.isEmpty ? nil : $0 }
                ?? (isLocal ? "local" : (base.host ?? "remote"))
            return raw
                .replacingOccurrences(of: "/", with: "_")
                .replacingOccurrences(of: "\\", with: "_")
                .replacingOccurrences(of: "..", with: "_")
                .replacingOccurrences(of: ":", with: "_")
        }
    }

    public var isConnected: Bool {
        lock.withLock { connected }
    }

    public var currentHostInfo: WireHostInfo? {
        lock.withLock { hostInfoCache }
    }

    public var currentSafetyCode: String? {
        lock.withLock { safetyCode }
    }

    public func configure(
        onSnapshot: @escaping @Sendable (WireWorkspaceSnapshot) -> Void,
        onDelta: @escaping @Sendable (WireDeltaPatch) -> Void,
        onDeltaBatch: (@Sendable ([WireDeltaPatch]) -> Void)? = nil,
        onNotify: @escaping @Sendable (WireNotifyEvent) -> Void,
        onConnectionChanged: @escaping @Sendable (Bool, WireHostInfo?) -> Void,
        seedProvider: @escaping @Sendable () -> WireWorkspaceSnapshot?
    ) {
        lock.withLock {
            self.onSnapshotHandler = onSnapshot
            self.onDeltaHandler = onDelta
            self.onDeltaBatchHandler = onDeltaBatch
            self.onNotifyHandler = onNotify
            self.onConnectionChangedHandler = onConnectionChanged
            self.seedProvider = seedProvider
        }
    }

    internal var currentLastStateHash: String {
        lock.withLock { lastStateHash }
    }

    internal struct HelloParams: Encodable, Sendable {
        let lastRev: UInt64
        let stateHash: String?
        let seedImport: WireWorkspaceSnapshot?
    }

    internal static func buildHelloParams(lastRev: UInt64, lastStateHash: String) -> HelloParams {
        let cleanHash = lastStateHash.trimmingCharacters(in: .whitespacesAndNewlines)
        return HelloParams(
            lastRev: lastRev,
            stateHash: (lastRev > 0 && !cleanHash.isEmpty) ? cleanHash : nil,
            seedImport: nil
        )
    }

    internal static func validateE2EEUpgradeFields(
        protocolName: String?,
        hostPubKey: String?,
        serverId: String?,
        serverNonce: String?,
        pinnedPubKey: String?,
        requireNonEmptyServerNonce: Bool
    ) -> (hostPubB64: String, hostPubData: Data, serverId: String, serverNonce: String)? {
        guard protocolName == "nk-v2" else { return nil }
        let cleanHostPub = (hostPubKey ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanServerId = (serverId ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanNonce = (serverNonce ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanHostPub.isEmpty,
              let hostPubData = Data(base64Encoded: cleanHostPub),
              hostPubData.count == 32,
              !cleanServerId.isEmpty else {
            return nil
        }
        if let pinned = pinnedPubKey?.trimmingCharacters(in: .whitespacesAndNewlines),
           !pinned.isEmpty,
           cleanHostPub != pinned {
            return nil
        }
        if requireNonEmptyServerNonce && cleanNonce.isEmpty {
            return nil
        }
        return (cleanHostPub, hostPubData, cleanServerId, cleanNonce)
    }

    internal static func sealRelayV2Envelope(
        c2sKey: Data,
        clientPub32: Data,
        seq: UInt64,
        plaintext: Data
    ) -> String? {
        guard clientPub32.count == 32,
              let pkt = NativeComputeKernel.sealSessionCounter(key: c2sKey, direction: 1, seq: seq, plaintext: plaintext) else {
            return nil
        }
        var relayPkt = Data(capacity: 32 + pkt.count)
        relayPkt.append(clientPub32)
        relayPkt.append(pkt)
        return "{\"type\":\"relay.msg2\",\"payload\":\"" + relayPkt.base64EncodedString() + "\"}"
    }

    internal func debugConfigureForUnitTesting(
        connected: Bool = false,
        e2eeRequired: Bool = true,
        expectedHostPubKey: String? = nil,
        pendingUpgradeReqID: String? = nil,
        nkV2: Bool = false,
        c2sKey: Data? = nil,
        s2cKey: Data? = nil,
        relayMode: Bool = false,
        relayClientPub: Data? = nil,
        activeWSURL: URL? = nil,
        recordTransientOutboxOnly: Bool = false
    ) {
        lock.withLock {
            self.connected = connected
            self.e2eeRequired = e2eeRequired
            let trimmedPk = expectedHostPubKey?.trimmingCharacters(in: .whitespacesAndNewlines)
            self.expectedHostPubKey = (trimmedPk?.isEmpty == false) ? trimmedPk : nil
            self.pendingUpgradeReqID = pendingUpgradeReqID
            self.nkV2 = nkV2
            self.c2sKey = c2sKey
            self.s2cKey = s2cKey
            self.e2eeKey = nil
            self.relayMode = relayMode
            self.relayClientPub = relayClientPub
            self.activeWSURL = activeWSURL
            self.activeHTTPURL = activeWSURL.map { deriveHTTPBase(from: $0) }
            self.sendSeq = 0
            self.recvCryptoLock.withLock {
                self.recvMaxSeq = 0
                self.recvBitmap = 0
            }
            self.debugPreE2EERejectedFrameCount = 0
            self.debugRecordTransientOutboxOnly = recordTransientOutboxOnly
            self.debugRecordedTransientFrames.removeAll()
        }
    }

    internal func debugFlushSendQueueAndDrainTransientOutbox() -> [String] {
        sendQueue.sync {}
        return lock.withLock {
            let frames = debugRecordedTransientFrames
            debugRecordedTransientFrames.removeAll()
            return frames
        }
    }

    public func start(wsURL: URL) {
        let (alreadyRunning, dropTimer, relayCb): (
            Bool,
            DispatchSourceTimer?,
            (@Sendable (Result<RelayControlEnvelope, Error>) -> Void)?
        ) = lock.withLock {
            if started && activeWSURL == wsURL { return (true, nil, nil) }
            if activeWSURL != wsURL {
                lastRev = 0
                lastStateHash = ""
                hostInfoCache = nil
            }
            started = true
            connected = false
            reconnectAttempt = 0
            activeWSURL = wsURL
            activeHTTPURL = deriveHTTPBase(from: wsURL)
            e2eeKey = nil
            nkV2 = false
            c2sKey = nil
            s2cKey = nil
            relayMode = Self.isRelayWSURL(wsURL)
            relayClientPub = nil
            pendingUpgradeReqID = nil
            bufferedRelayReadyResult = nil
            let rcb = pendingRelayReadyHandler
            pendingRelayReadyHandler = nil
            sendSeq = 0
            recvCryptoLock.withLock {
                recvMaxSeq = 0
                recvBitmap = 0
            }
            safetyCode = nil
            resyncInFlight = false
            resyncFailureCount = 0
            pendingResyncTimer?.cancel()
            pendingResyncTimer = nil
            return (false, clearChunkBuffersLocked(), rcb)
        }
        dropTimer?.cancel()
        relayCb?(.failure(NSError(domain: "MiloDaemonClient", code: -1, userInfo: [NSLocalizedDescriptionKey: "Restarting connection"])))
        if alreadyRunning { return }
        connectOnce(url: wsURL)
    }

    public func stop() {
        let (t, cb, cbs, relayCb, timer): (
            URLSessionWebSocketTask?,
            (@Sendable (Bool, WireHostInfo?) -> Void)?,
            [String: @Sendable (Result<Data, Error>) -> Void],
            (@Sendable (Result<RelayControlEnvelope, Error>) -> Void)?,
            DispatchSourceTimer?
        ) = lock.withLock {
            started = false
            connected = false
            lastRev = 0
            lastStateHash = ""
            hostInfoCache = nil
            e2eeKey = nil
            nkV2 = false
            c2sKey = nil
            s2cKey = nil
            relayMode = false
            relayClientPub = nil
            pendingUpgradeReqID = nil
            bufferedRelayReadyResult = nil
            let rcb = pendingRelayReadyHandler
            pendingRelayReadyHandler = nil
            sendSeq = 0
            recvCryptoLock.withLock {
                recvMaxSeq = 0
                recvBitmap = 0
            }
            safetyCode = nil
            resyncInFlight = false
            resyncFailureCount = 0
            pendingResyncTimer?.cancel()
            pendingResyncTimer = nil
            let tm = clearChunkBuffersLocked()
            let t = task
            task = nil
            let cb = onConnectionChangedHandler
            let cbs = pendingCallbacks
            pendingCallbacks.removeAll()
            return (t, cb, cbs, rcb, tm)
        }
        timer?.cancel()
        t?.cancel(with: .goingAway, reason: nil)
        let err = NSError(domain: "MiloDaemonClient", code: -1, userInfo: [NSLocalizedDescriptionKey: "Disconnected"])
        relayCb?(.failure(err))
        cbs.values.forEach { $0(.failure(err)) }
        cb?(false, nil)
    }

    private func clearChunkBuffersLocked() -> DispatchSourceTimer? {
        sessionThinkingChunks.removeAll()
        sessionThinkingOrder.removeAll()
        sessionMessageChunks.removeAll()
        sessionMessageOrder.removeAll()
        botThinkingChunks.removeAll()
        botThinkingOrder.removeAll()
        botBubbleChunks.removeAll()
        botBubbleOrder.removeAll()
        lastChunkFlushUptime = 0
        let tm = chunkFlushTimer
        chunkFlushTimer = nil
        return tm
    }

    /// Leading-edge 0ms TTFT + 12ms single-frame trailing coalescer:
    /// returns patches immediately on the leading edge (when idle >= 12ms) so the very first token
    /// reaches SwiftUI with 0ms artificial delay; subsequent bursts coalesce cleanly at 12ms.
    private func scheduleOrFlushLeadingChunkLocked() -> (
        [WireDeltaPatch],
        (@Sendable ([WireDeltaPatch]) -> Void)?,
        (@Sendable (WireDeltaPatch) -> Void)?
    ) {
        let now = ProcessInfo.processInfo.systemUptime
        if chunkFlushTimer == nil && (now - lastChunkFlushUptime) >= Self.chunkCoalesceIntervalSec {
            lastChunkFlushUptime = now
            let (drained, _) = drainChunkBuffersLocked()
            return (drained, onDeltaBatchHandler, onDeltaHandler)
        }
        scheduleChunkFlushLocked()
        return ([], nil, nil)
    }

    private func scheduleChunkFlushLocked() {
        guard chunkFlushTimer == nil else { return }
        let timer = DispatchSource.makeTimerSource(queue: chunkFlushQueue)
        timer.schedule(deadline: .now() + .milliseconds(24), leeway: .milliseconds(4))
        timer.setEventHandler { [weak self] in
            self?.flushBufferedChunksNow()
        }
        chunkFlushTimer = timer
        timer.resume()
    }

    private func drainChunkBuffersLocked() -> ([WireDeltaPatch], DispatchSourceTimer?) {
        let tm = chunkFlushTimer
        chunkFlushTimer = nil
        guard !sessionThinkingOrder.isEmpty || !sessionMessageOrder.isEmpty || !botThinkingOrder.isEmpty || !botBubbleOrder.isEmpty else {
            return ([], tm)
        }
        var patches: [WireDeltaPatch] = []
        patches.reserveCapacity(sessionThinkingOrder.count + sessionMessageOrder.count + botThinkingOrder.count + botBubbleOrder.count)
        // Causal flush order: thinkingChunk -> messageChunk -> botThinkingChunk -> botBubbleChunk
        for k in sessionThinkingOrder {
            if let text = sessionThinkingChunks[k], !text.isEmpty {
                patches.append(WireDeltaPatch(rev: 0, kind: "thinkingChunk", sessionId: k.sessionId, messageId: k.messageId, textAppend: text))
            }
        }
        for k in sessionMessageOrder {
            if let text = sessionMessageChunks[k], !text.isEmpty {
                patches.append(WireDeltaPatch(rev: 0, kind: "messageChunk", sessionId: k.sessionId, messageId: k.messageId, textAppend: text))
            }
        }
        for k in botThinkingOrder {
            if let text = botThinkingChunks[k], !text.isEmpty {
                patches.append(WireDeltaPatch(
                    rev: 0,
                    kind: "botThinkingChunk",
                    textAppend: text,
                    botConvId: k.botConvId,
                    topicId: k.topicId.isEmpty ? nil : k.topicId,
                    sideChatId: k.sideChatId.isEmpty ? nil : k.sideChatId,
                    bubbleId: k.bubbleId
                ))
            }
        }
        for k in botBubbleOrder {
            if let text = botBubbleChunks[k], !text.isEmpty {
                patches.append(WireDeltaPatch(
                    rev: 0,
                    kind: "botBubbleChunk",
                    textAppend: text,
                    botConvId: k.botConvId,
                    topicId: k.topicId.isEmpty ? nil : k.topicId,
                    sideChatId: k.sideChatId.isEmpty ? nil : k.sideChatId,
                    bubbleId: k.bubbleId
                ))
            }
        }
        sessionThinkingChunks.removeAll(keepingCapacity: true)
        sessionThinkingOrder.removeAll(keepingCapacity: true)
        sessionMessageChunks.removeAll(keepingCapacity: true)
        sessionMessageOrder.removeAll(keepingCapacity: true)
        botThinkingChunks.removeAll(keepingCapacity: true)
        botThinkingOrder.removeAll(keepingCapacity: true)
        botBubbleChunks.removeAll(keepingCapacity: true)
        botBubbleOrder.removeAll(keepingCapacity: true)
        return (patches, tm)
    }

    private func emitDeltas(
        _ patches: [WireDeltaPatch],
        batchCb: (@Sendable ([WireDeltaPatch]) -> Void)?,
        singleCb: (@Sendable (WireDeltaPatch) -> Void)?
    ) {
        guard !patches.isEmpty else { return }
        if let batchCb {
            batchCb(patches)
        } else if let singleCb {
            for patch in patches {
                singleCb(patch)
            }
        }
    }

    private func flushBufferedChunksNow() {
        inboundEmitLock.lock()
        defer { inboundEmitLock.unlock() }
        let (patches, batchCb, singleCb, timer): (
            [WireDeltaPatch],
            (@Sendable ([WireDeltaPatch]) -> Void)?,
            (@Sendable (WireDeltaPatch) -> Void)?,
            DispatchSourceTimer?
        ) = lock.withLock {
            lastChunkFlushUptime = ProcessInfo.processInfo.systemUptime
            let (drained, tm) = drainChunkBuffersLocked()
            return (drained, onDeltaBatchHandler, onDeltaHandler, tm)
        }
        timer?.cancel()
        emitDeltas(patches, batchCb: batchCb, singleCb: singleCb)
    }

    private func deriveHTTPBase(from wsURL: URL) -> URL {
        var comp = URLComponents(url: wsURL, resolvingAgainstBaseURL: false) ?? URLComponents()
        comp.scheme = (wsURL.scheme == "wss") ? "https" : "http"
        comp.path = ""
        comp.query = nil
        return comp.url ?? URL(string: "http://127.0.0.1:8787")!
    }

    private func connectOnce(url: URL) {
        let isRelay = Self.isRelayWSURL(url)
        let (shouldContinue, old, relayCb, timer): (
            Bool,
            URLSessionWebSocketTask?,
            (@Sendable (Result<RelayControlEnvelope, Error>) -> Void)?,
            DispatchSourceTimer?
        ) = lock.withLock {
            guard started, activeWSURL == url else { return (false, nil, nil, nil) }
            let old = task
            connected = false
            e2eeKey = nil
            nkV2 = false
            c2sKey = nil
            s2cKey = nil
            relayMode = isRelay
            relayClientPub = nil
            pendingUpgradeReqID = nil
            bufferedRelayReadyResult = nil
            let rcb = pendingRelayReadyHandler
            pendingRelayReadyHandler = nil
            sendSeq = 0
            recvCryptoLock.withLock {
                recvMaxSeq = 0
                recvBitmap = 0
            }
            safetyCode = nil
            resyncInFlight = false
            resyncFailureCount = 0
            pendingResyncTimer?.cancel()
            pendingResyncTimer = nil
            let tm = clearChunkBuffersLocked()
            return (true, old, rcb, tm)
        }
        timer?.cancel()
        relayCb?(.failure(NSError(domain: "MiloDaemonClient", code: -1, userInfo: [NSLocalizedDescriptionKey: "Reconnecting"])))
        old?.cancel(with: .normalClosure, reason: nil)
        guard shouldContinue else { return }

        var dialURL = url
        if !isRelay && (url.path == "/ws" || url.path.hasSuffix("/ws")) && !(url.query ?? "").contains("e2ee=") {
            var comp = URLComponents(url: url, resolvingAgainstBaseURL: false)
            var items = comp?.queryItems ?? []
            items.append(URLQueryItem(name: "e2ee", value: "1"))
            comp?.queryItems = items
            if let u = comp?.url {
                dialURL = u
            }
        }

        let useHTTPBearer = Self.canUseDirectHTTPTransport(dialURL)
        let headerTok = useHTTPBearer ? effectiveBearerToken(for: dialURL) : nil
        var req = URLRequest(url: dialURL)
        if let headerTok, !headerTok.isEmpty {
            req.setValue("Bearer \(headerTok)", forHTTPHeaderField: "Authorization")
        }
        let deferredAuthToken: String? = useHTTPBearer ? nil : lock.withLock { authToken }
        let newTask = session.webSocketTask(with: req)
        newTask.maximumMessageSize = 64 * 1024 * 1024
        let accepted = lock.withLock {
            guard started, activeWSURL == url, task === old else { return false }
            task = newTask
            return true
        }
        guard accepted else { return }
        newTask.resume()
        receiveLoop(for: newTask, url: url)

        Task.detached { [weak self] in
            guard let self else { return }
            await self.performHandshakeAndHello(task: newTask, url: url, deferredAuthToken: deferredAuthToken)
        }
    }

    private func waitForRelayReady(on requestedTask: URLSessionWebSocketTask, timeoutSeconds: TimeInterval) async throws -> RelayControlEnvelope {
        return try await withCheckedThrowingContinuation { cont in
            let timer = DispatchSource.makeTimerSource(queue: DispatchQueue.global(qos: .utility))
            let client = self
            let immediate: Result<RelayControlEnvelope, Error>? = lock.withLock {
                guard self.task === requestedTask else {
                    return .failure(NSError(domain: "MiloDaemonClient", code: 503, userInfo: [NSLocalizedDescriptionKey: "Relay WebSocket cancelled"]))
                }
                if let buffered = bufferedRelayReadyResult {
                    bufferedRelayReadyResult = nil
                    return buffered
                }
                pendingRelayReadyHandler = { res in
                    timer.cancel()
                    cont.resume(with: res)
                }
                return nil
            }
            if let immediate {
                cont.resume(with: immediate)
                return
            }
            timer.schedule(deadline: .now() + timeoutSeconds)
            timer.setEventHandler {
                let pending: (@Sendable (Result<RelayControlEnvelope, Error>) -> Void)? = client.lock.withLock {
                    let cb = client.pendingRelayReadyHandler
                    client.pendingRelayReadyHandler = nil
                    return cb
                }
                pending?(.failure(NSError(domain: "MiloDaemonClient", code: 408, userInfo: [NSLocalizedDescriptionKey: "Relay handshake timeout"])))
                timer.cancel()
            }
            timer.resume()
        }
    }

    private func performHandshakeAndHello(task: URLSessionWebSocketTask, url: URL, deferredAuthToken: String?) async {
        let isRelay = Self.isRelayWSURL(url)
        let (pinnedPubKey, mustRequireNonce): (String?, Bool) = lock.withLock {
            (expectedHostPubKey, e2eeRequired || !(expectedHostPubKey ?? "").isEmpty)
        }
        var upgraded = false

        if isRelay {
            let expectedQuerySid = URLComponents(url: url, resolvingAgainstBaseURL: false)?
                .queryItems?
                .first(where: { $0.name == "serverId" })?
                .value?
                .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            if let ready = try? await waitForRelayReady(on: task, timeoutSeconds: 6.0),
               ready.type == "relay.ready" {
                let hostPubB64 = (ready.pubKey ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                let serverId = (ready.serverId ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                let sidOK = !serverId.isEmpty && (expectedQuerySid.isEmpty || expectedQuerySid == serverId)
                let pinOK: Bool
                if let pinned = pinnedPubKey?.trimmingCharacters(in: .whitespacesAndNewlines), !pinned.isEmpty {
                    pinOK = (hostPubB64 == pinned)
                } else {
                    pinOK = true
                }
                // Fresh ephemeral keypair per active session when authenticating via `pair.auth { deviceToken }`;
                // persistent client identity keypair + wall-clock-seeded counter when relying on pubkey identity.
                let useEphemeral = !(deferredAuthToken ?? "").isEmpty
                let priv = useEphemeral ? Curve25519.KeyAgreement.PrivateKey() : loadOrCreateClientIdentityKey()
                let initialSeq: UInt64 = useEphemeral ? 0 : Self.wallClockSeededSendSeq()
                let cliPubData = priv.publicKey.rawRepresentation
                if sidOK,
                   pinOK,
                   !hostPubB64.isEmpty,
                   let hostPubData = Data(base64Encoded: hostPubB64),
                   hostPubData.count == 32,
                   let peerPub = try? Curve25519.KeyAgreement.PublicKey(rawRepresentation: hostPubData),
                   let sharedSecret = try? priv.sharedSecretFromKeyAgreement(with: peerPub) {
                    let ikm = sharedSecret.withUnsafeBytes { Data($0) }
                    if !ikm.allSatisfy({ $0 == 0 }),
                       let derived = NativeComputeKernel.deriveDirectionalSession(
                           rawShared32: ikm,
                           clientPub32: cliPubData,
                           hostPub32: hostPubData,
                           serverId: serverId
                       ) {
                        let sStr = String(format: "%03d-%03d", (derived.safetyCode % 1_000_000) / 1000, derived.safetyCode % 1000)
                        lock.withLock {
                            if self.task === task {
                                if let prevSid = self.hostInfoCache?.serverId, !prevSid.isEmpty, prevSid != serverId {
                                    self.lastRev = 0
                                    self.lastStateHash = ""
                                }
                                self.c2sKey = derived.c2s
                                self.s2cKey = derived.s2c
                                self.nkV2 = true
                                self.relayMode = true
                                self.relayClientPub = cliPubData
                                self.sendSeq = initialSeq
                                self.recvCryptoLock.withLock {
                                    self.recvMaxSeq = 0
                                    self.recvBitmap = 0
                                }
                                self.safetyCode = sStr
                                upgraded = true
                            }
                        }
                    }
                }
            }
        } else {
            // Paseo Noise_NK-inspired directional X25519 + bilateral nonces + ChaCha20-Poly1305 E2EE upgrade (fail-closed).
            let priv = Curve25519.KeyAgreement.PrivateKey()
            let cliPubData = priv.publicKey.rawRepresentation
            let cliPubB64 = cliPubData.base64EncodedString()
            guard let clientNonce = Self.randomNonceBase64URL(byteCount: 32) else {
                let wsURLOpt: URL? = lock.withLock { self.task === task ? activeWSURL : nil }
                task.cancel(with: .policyViolation, reason: nil)
                if let wsURLOpt { handleDisconnect(wsTask: task, url: wsURLOpt) }
                return
            }
            struct UpgradeParams: Encodable, Sendable {
                let clientPubKey: String
                let protocolName: String
                let clientNonce: String
                let binaryFrames: Bool
                enum CodingKeys: String, CodingKey {
                    case clientPubKey
                    case protocolName = "protocol"
                    case clientNonce
                    case binaryFrames
                }
            }
            struct UpgradeResult: Decodable {
                let hostPubKey: String?
                let serverId: String?
                let protocolName: String?
                let serverNonce: String?
                enum CodingKeys: String, CodingKey {
                    case hostPubKey, serverId, serverNonce
                    case protocolName = "protocol"
                }
            }
            if let raw = try? await callRawRPC(
                   method: "e2ee.upgrade",
                   params: UpgradeParams(clientPubKey: cliPubB64, protocolName: "nk-v2", clientNonce: clientNonce, binaryFrames: true),
                   timeoutSeconds: 2.5,
                   on: task
               ),
               let env = try? JSONDecoder().decode(TypedRPCEnvelope<UpgradeResult>.self, from: raw),
               env.ok == true,
               let res = env.result,
               let validated = Self.validateE2EEUpgradeFields(
                   protocolName: res.protocolName,
                   hostPubKey: res.hostPubKey,
                   serverId: res.serverId,
                   serverNonce: res.serverNonce,
                   pinnedPubKey: pinnedPubKey,
                   requireNonEmptyServerNonce: true || mustRequireNonce
               ),
               let peerPub = try? Curve25519.KeyAgreement.PublicKey(rawRepresentation: validated.hostPubData),
               let sharedSecret = try? priv.sharedSecretFromKeyAgreement(with: peerPub) {
                let ikm = sharedSecret.withUnsafeBytes { Data($0) }
                let sessionCtx = validated.serverNonce.isEmpty
                    ? validated.serverId
                    : "\(validated.serverId)|\(clientNonce)|\(validated.serverNonce)"
                if !ikm.allSatisfy({ $0 == 0 }),
                   let derived = NativeComputeKernel.deriveDirectionalSession(
                       rawShared32: ikm,
                       clientPub32: cliPubData,
                       hostPub32: validated.hostPubData,
                       serverId: sessionCtx
                   ) {
                    let sStr = String(format: "%03d-%03d", (derived.safetyCode % 1_000_000) / 1000, derived.safetyCode % 1000)
                    lock.withLock {
                        if self.task === task {
                            if let prevSid = self.hostInfoCache?.serverId, !prevSid.isEmpty, prevSid != validated.serverId {
                                self.lastRev = 0
                                self.lastStateHash = ""
                            }
                            self.c2sKey = derived.c2s
                            self.s2cKey = derived.s2c
                            self.nkV2 = true
                            self.relayMode = false
                            self.relayClientPub = nil
                            self.pendingUpgradeReqID = nil
                            self.sendSeq = 0
                            self.recvCryptoLock.withLock {
                                self.recvMaxSeq = 0
                                self.recvBitmap = 0
                            }
                            self.safetyCode = sStr
                            upgraded = true
                        }
                    }
                }
            }
        }
        guard upgraded else {
            invalidateCachedLoopbackAuthToken()
            let wsURLOpt: URL? = lock.withLock { self.task === task ? activeWSURL : nil }
            task.cancel(with: .policyViolation, reason: nil)
            if let wsURLOpt {
                handleDisconnect(wsTask: task, url: wsURLOpt)
            }
            return
        }

        if let deferredAuthToken, !deferredAuthToken.isEmpty {
            struct PairAuthParams: Encodable, Sendable { let deviceToken: String }
            guard let authRaw = try? await callRawRPC(method: "pair.auth", params: PairAuthParams(deviceToken: deferredAuthToken), timeoutSeconds: 4.0, on: task),
                  let authEnv = try? JSONDecoder().decode(OKOnlyEnvelope.self, from: authRaw),
                  authEnv.ok == true else {
                invalidateCachedLoopbackAuthToken()
                let wsURLOpt: URL? = lock.withLock { self.task === task ? activeWSURL : nil }
                task.cancel(with: .policyViolation, reason: nil)
                if let wsURLOpt {
                    handleDisconnect(wsTask: task, url: wsURLOpt)
                }
                return
            }
        }

        let (curRev, curHash): (UInt64, String) = lock.withLock { (lastRev, lastStateHash) }
        let helloParams = Self.buildHelloParams(lastRev: curRev, lastStateHash: curHash)
        do {
            let raw = try await callRawRPC(method: "hello", params: helloParams, timeoutSeconds: 6.0, on: task)
            // receiveLoop already passed this frame through handleDecodedEnvelope (applying snapshot/delta once).
            // Decode ONLY the lightweight `ok` flag instead of re-decoding the entire multi-MB snapshot!
            if let env = try? JSONDecoder().decode(OKOnlyEnvelope.self, from: raw), env.ok == false {
                let wsURLOpt: URL? = lock.withLock { self.task === task ? activeWSURL : nil }
                task.cancel(with: .goingAway, reason: nil)
                if let wsURLOpt {
                    handleDisconnect(wsTask: task, url: wsURLOpt)
                }
            }
        } catch {
            let wsURLOpt: URL? = lock.withLock { self.task === task ? activeWSURL : nil }
            task.cancel(with: .goingAway, reason: nil)
            if let wsURLOpt {
                handleDisconnect(wsTask: task, url: wsURLOpt)
            }
        }
    }

    private func receiveLoop(for wsTask: URLSessionWebSocketTask, url: URL) {
        wsTask.receive { [weak self] result in
            guard let self, self.lock.withLock({ self.task === wsTask }) else { return }
            switch result {
            case .failure:
                self.handleDisconnect(wsTask: wsTask, url: url)
            case .success(let message):
                switch message {
                case .string(let txt):
                    if let d = txt.data(using: .utf8) {
                        self.handleIncomingPayload(d, isBinaryMessage: false)
                    }
                case .data(let d):
                    self.handleIncomingPayload(d, isBinaryMessage: true)
                @unknown default:
                    break
                }
                self.receiveLoop(for: wsTask, url: url)
            }
        }
    }

    private func handleDisconnect(wsTask: URLSessionWebSocketTask, url: URL) {
        flushBufferedChunksNow()
        let (matched, stillStarted, attempt, cb, cbs, relayCb, timer): (
            Bool,
            Bool,
            Int,
            (@Sendable (Bool, WireHostInfo?) -> Void)?,
            [String: @Sendable (Result<Data, Error>) -> Void],
            (@Sendable (Result<RelayControlEnvelope, Error>) -> Void)?,
            DispatchSourceTimer?
        ) = lock.withLock {
            guard self.task === wsTask else { return (false, false, 0, nil, [:], nil, nil) }
            self.task = nil
            connected = false
            e2eeKey = nil
            nkV2 = false
            c2sKey = nil
            s2cKey = nil
            relayMode = false
            relayClientPub = nil
            pendingUpgradeReqID = nil
            bufferedRelayReadyResult = nil
            let rcb = pendingRelayReadyHandler
            pendingRelayReadyHandler = nil
            sendSeq = 0
            recvCryptoLock.withLock {
                recvMaxSeq = 0
                recvBitmap = 0
            }
            safetyCode = nil
            resyncInFlight = false
            resyncFailureCount = 0
            pendingResyncTimer?.cancel()
            pendingResyncTimer = nil
            cachedLoopbackAuthToken = nil
            cachedLoopbackAuthDir = nil
            let curAttempt = reconnectAttempt
            reconnectAttempt = min(reconnectAttempt + 1, 12)
            let tm = clearChunkBuffersLocked()
            let pending = pendingCallbacks
            pendingCallbacks.removeAll()
            return (true, started && activeWSURL == url, curAttempt, onConnectionChangedHandler, pending, rcb, tm)
        }
        timer?.cancel()
        guard matched else { return }
        let disconnectErr = NSError(domain: "MiloDaemonClient", code: -1, userInfo: [NSLocalizedDescriptionKey: L("守护进程连接已断开", "Daemon connection lost")])
        relayCb?(.failure(disconnectErr))
        cbs.values.forEach { $0(.failure(disconnectErr)) }
        cb?(false, nil)

        if stillStarted {
            let backoffSec = min(30.0, 1.0 * pow(1.6, Double(min(attempt, 8))))
            DispatchQueue.global(qos: .utility).asyncAfter(deadline: .now() + backoffSec) { [weak self] in
                guard let self else { return }
                let go = self.lock.withLock { self.started && self.activeWSURL == url }
                if go {
                    Task.detached { [weak self] in
                        await MiloDaemonSupervisor.shared.ensureRunningIfSupervised(for: url)
                        guard let self else { return }
                        let stillGo = self.lock.withLock { self.started && self.activeWSURL == url }
                        if stillGo {
                            self.connectOnce(url: url)
                        }
                    }
                }
            }
        }
    }

    internal func handleIncomingPayload(_ raw: Data, isBinaryMessage: Bool = false) {
        var jsonData = raw
        let (isV2, s2c, v1Key, isRelay, e2eeReq, expPub, pendingUpgId, wsTaskOpt, wsURLOpt): (
            Bool,
            Data?,
            Data?,
            Bool,
            Bool,
            String?,
            String?,
            URLSessionWebSocketTask?,
            URL?
        ) = lock.withLock {
            (nkV2, s2cKey, e2eeKey, relayMode, e2eeRequired, expectedHostPubKey, pendingUpgradeReqID, task, activeWSURL)
        }

        if isV2, let s2c {
            let b64Data: Data?
            if isRelay {
                if let ctrl = incomingDecodeLock.withLock({ try? incomingDecoder.decode(RelayControlEnvelope.self, from: raw) }),
                   ctrl.type == "relay.msg2",
                   let payload = ctrl.payload {
                    b64Data = Data(base64Encoded: payload)
                } else {
                    b64Data = nil
                }
            } else if isBinaryMessage && raw.count >= 24 && raw.first != 0x7B {
                // Direct raw binary NK-v2 frame (e.g. 0xBF zero-Base64 live browser JPEG frame!)
                b64Data = raw
            } else if raw.count > 12,
               raw.starts(with: [0x7B, 0x22, 0x65, 0x32, 0x65, 0x65, 0x32, 0x22, 0x3A, 0x22]),
               raw[raw.index(raw.endIndex, offsetBy: -2)] == 0x22,
               raw[raw.index(raw.endIndex, offsetBy: -1)] == 0x7D {
                let slice = raw[raw.index(raw.startIndex, offsetBy: 10)..<raw.index(raw.endIndex, offsetBy: -2)]
                b64Data = Data(base64Encoded: slice)
            } else if let box = incomingDecodeLock.withLock({ try? incomingDecoder.decode(E2EEBox.self, from: raw) }), let e2 = box.e2ee2 {
                b64Data = Data(base64Encoded: e2)
            } else {
                b64Data = nil
            }
            if let pkt = b64Data {
                let plainOpt: Data? = recvCryptoLock.withLock {
                    var mx = self.recvMaxSeq
                    var bm = self.recvBitmap
                    let plain = NativeComputeKernel.openSessionCounter(key: s2c, direction: 2, maxSeq: &mx, bitmap: &bm, packet: pkt)
                    if plain != nil {
                        self.recvMaxSeq = mx
                        self.recvBitmap = bm
                    }
                    return plain
                }
                if let plain = plainOpt {
                    if plain.count > 5, plain[plain.startIndex] == 0xBF {
                        let s0 = plain.startIndex
                        let metaLen = (Int(plain[s0 + 1]) << 24) |
                            (Int(plain[s0 + 2]) << 16) |
                            (Int(plain[s0 + 3]) << 8) |
                            Int(plain[s0 + 4])
                        if metaLen > 0 && (5 + metaLen) < plain.count {
                            let metaSlice = plain.subdata(in: (s0 + 5)..<(s0 + 5 + metaLen))
                            let jpegSlice = plain.subdata(in: (s0 + 5 + metaLen)..<plain.endIndex)
                            if var bf = incomingDecodeLock.withLock({ try? incomingDecoder.decode(WireBrowserFrameEvent.self, from: metaSlice) }) {
                                bf.rawJpegData = jpegSlice
                                let listeners: [@Sendable (WireBrowserFrameEvent) -> Void] = lock.withLock {
                                    Array(browserFrameListeners.values)
                                }
                                for cb in listeners {
                                    cb(bf)
                                }
                            }
                        }
                        return
                    }
                    jsonData = plain
                } else {
                    // Fail-closed: bad AEAD tag or replay attack tears down socket immediately.
                    wsTaskOpt?.cancel(with: .policyViolation, reason: nil)
                    if let wsTaskOpt, let wsURLOpt {
                        handleDisconnect(wsTask: wsTaskOpt, url: wsURLOpt)
                    }
                    return
                }
            } else {
                // Fail-closed: plaintext or malformed frame received after nk-v2 upgrade.
                wsTaskOpt?.cancel(with: .policyViolation, reason: nil)
                if let wsTaskOpt, let wsURLOpt {
                    handleDisconnect(wsTask: wsTaskOpt, url: wsURLOpt)
                }
                return
            }
        } else if let key = v1Key {
            if isRelay {
                wsTaskOpt?.cancel(with: .policyViolation, reason: nil)
                if let wsTaskOpt, let wsURLOpt {
                    handleDisconnect(wsTask: wsTaskOpt, url: wsURLOpt)
                }
                return
            }
            let b64Data: Data?
            // Fast path for canonical {"e2ee":"<base64>"} wire envelope emitted by milod SendBytes
            if raw.count > 11,
               raw.starts(with: [0x7B, 0x22, 0x65, 0x32, 0x65, 0x65, 0x22, 0x3A, 0x22]),
               raw[raw.index(raw.endIndex, offsetBy: -2)] == 0x22,
               raw[raw.index(raw.endIndex, offsetBy: -1)] == 0x7D {
                let slice = raw[raw.index(raw.startIndex, offsetBy: 9)..<raw.index(raw.endIndex, offsetBy: -2)]
                b64Data = Data(base64Encoded: slice)
            } else if let box = incomingDecodeLock.withLock({ try? incomingDecoder.decode(E2EEBox.self, from: raw) }), let e1 = box.e2ee {
                b64Data = Data(base64Encoded: e1)
            } else {
                b64Data = nil
            }
            if let pkt = b64Data,
               let plain = NativeComputeKernel.openChaCha20Poly1305(key: key, packet: pkt) {
                jsonData = plain
            } else {
                // Fail-closed: never fall through to plaintext processing once v1 E2EE is enabled.
                wsTaskOpt?.cancel(with: .policyViolation, reason: nil)
                if let wsTaskOpt, let wsURLOpt {
                    handleDisconnect(wsTask: wsTaskOpt, url: wsURLOpt)
                }
                return
            }
        } else {
            // Pre-E2EE fail-closed gate: before directional keys are installed, NEVER process
            // unencrypted sync.snapshot, sync.delta, sync.delta_batch, notify, or stray RPC frames.
            if isRelay {
                if !isBinaryMessage,
                   let ctrl = incomingDecodeLock.withLock({ try? incomingDecoder.decode(RelayControlEnvelope.self, from: raw) }),
                   ctrl.type == "relay.ready" {
                    let cb: (@Sendable (Result<RelayControlEnvelope, Error>) -> Void)? = lock.withLock {
                        if let handler = pendingRelayReadyHandler {
                            pendingRelayReadyHandler = nil
                            return handler
                        }
                        bufferedRelayReadyResult = .success(ctrl)
                        return nil
                    }
                    cb?(.success(ctrl))
                    return
                }
                let errMsg: String
                if !isBinaryMessage,
                   let ctrl = incomingDecodeLock.withLock({ try? incomingDecoder.decode(RelayControlEnvelope.self, from: raw) }),
                   (ctrl.type == "relay.error" || ctrl.type == "relay.peer_offline") {
                    errMsg = ctrl.error ?? L("宿主机当前离线或中继不可达", "Host offline or relay unreachable")
                } else {
                    errMsg = L("中继在加密建立前发送了非法明文帧", "Relay pushed unexpected plaintext frame before E2EE")
                }
                let err = NSError(domain: "MiloDaemonClient", code: 403, userInfo: [NSLocalizedDescriptionKey: errMsg])
                let cb: (@Sendable (Result<RelayControlEnvelope, Error>) -> Void)? = lock.withLock {
                    debugPreE2EERejectedFrameCount += 1
                    if let handler = pendingRelayReadyHandler {
                        pendingRelayReadyHandler = nil
                        return handler
                    }
                    bufferedRelayReadyResult = .failure(err)
                    return nil
                }
                cb?(.failure(err))
                wsTaskOpt?.cancel(with: .policyViolation, reason: nil)
                if let wsTaskOpt, let wsURLOpt {
                    handleDisconnect(wsTask: wsTaskOpt, url: wsURLOpt)
                }
                return
            }

            let isRemoteHost = wsURLOpt.map { !Self.isLoopbackHost($0.host) } ?? false
            let mustGatePreE2EE = e2eeReq || !(expPub ?? "").isEmpty || isRemoteHost
            if mustGatePreE2EE {
                let allowedUpgradeReply: Bool = {
                    guard !isBinaryMessage,
                          let upgId = pendingUpgId,
                          !upgId.isEmpty,
                          let check = incomingDecodeLock.withLock({ try? incomingDecoder.decode(PreE2EECheckEnvelope.self, from: raw) }) else {
                        return false
                    }
                    return check.type == "rpc.result" && check.id == upgId
                }()
                if !allowedUpgradeReply {
                    lock.withLock {
                        debugPreE2EERejectedFrameCount += 1
                    }
                    wsTaskOpt?.cancel(with: .policyViolation, reason: nil)
                    if let wsTaskOpt, let wsURLOpt {
                        handleDisconnect(wsTask: wsTaskOpt, url: wsURLOpt)
                    }
                    return
                }
            }
        }
        handleDecodedEnvelope(rawData: jsonData)
    }

    internal static func isValidResyncHelloResponse(_ raw: Data) -> Bool {
        struct ResyncEnvelopeCheck: Decodable {
            let ok: Bool?
            let type: String?
        }
        guard let env = try? JSONDecoder().decode(ResyncEnvelopeCheck.self, from: raw) else {
            return false
        }
        if let ok = env.ok, !ok {
            return false
        }
        if let t = env.type, !t.isEmpty {
            return t == "sync.snapshot" || t == "sync.delta_batch" || env.ok == true
        }
        return env.ok == true
    }

    private func triggerSnapshotResync() {
        let action: (fireNow: Bool, targetTask: URLSessionWebSocketTask?) = lock.withLock {
            guard connected, let activeTask = task else { return (false, nil) }
            let elapsed = Date().timeIntervalSince(lastResyncAt)
            if !resyncInFlight && elapsed >= 1.2 {
                resyncInFlight = true
                lastResyncAt = Date()
                pendingResyncTimer?.cancel()
                pendingResyncTimer = nil
                return (true, activeTask)
            }
            if pendingResyncTimer == nil {
                let remaining = max(250, Int((1.25 - elapsed) * 1000))
                let timer = DispatchSource.makeTimerSource(queue: DispatchQueue.global(qos: .utility))
                timer.schedule(deadline: .now() + .milliseconds(remaining))
                timer.setEventHandler { [weak self] in
                    self?.lock.withLock { self?.pendingResyncTimer = nil }
                    self?.triggerSnapshotResync()
                }
                pendingResyncTimer = timer
                timer.resume()
            }
            return (false, nil)
        }
        guard action.fireNow, let targetTask = action.targetTask else { return }
        Task.detached { [weak self] in
            guard let self else { return }
            struct ResyncHello: Encodable, Sendable { let lastRev: UInt64 }
            var succeeded = false
            do {
                // receiveLoop applies the returned sync.snapshot frame once inside handleDecodedEnvelope.
                let raw = try await self.callRawRPC(method: "hello", params: ResyncHello(lastRev: 0), timeoutSeconds: 10.0, on: targetTask)
                succeeded = Self.isValidResyncHelloResponse(raw)
            } catch {
                succeeded = false
            }
            let nextAction: (retry: Bool, forceDisconnectURL: URL?) = self.lock.withLock {
                self.resyncInFlight = false
                guard self.connected, self.task === targetTask else {
                    return (false, nil)
                }
                if succeeded {
                    self.resyncFailureCount = 0
                    return (false, nil)
                }
                self.resyncFailureCount += 1
                if self.resyncFailureCount >= 3 {
                    return (false, self.activeWSURL)
                }
                return (true, nil)
            }
            if let url = nextAction.forceDisconnectURL {
                targetTask.cancel(with: .policyViolation, reason: nil)
                self.handleDisconnect(wsTask: targetTask, url: url)
            } else if nextAction.retry {
                self.triggerSnapshotResync()
            }
        }
    }

    internal func handleDecodedEnvelope(rawData: Data) {
        guard let env = incomingDecodeLock.withLock({ try? incomingDecoder.decode(IncomingFrameEnvelope.self, from: rawData) }) else {
            return
        }
        let pendingCb: (@Sendable (Result<Data, Error>) -> Void)?
        if let rid = env.id, !rid.isEmpty {
            pendingCb = lock.withLock { pendingCallbacks.removeValue(forKey: rid) }
        } else {
            pendingCb = nil
        }
        defer {
            pendingCb?(.success(rawData))
        }

        let ordered = env.type?.hasPrefix("sync.") == true || env.type == "notify"
        if ordered { inboundEmitLock.lock() }
        defer { if ordered { inboundEmitLock.unlock() } }
        switch env.type {
        case "sync.snapshot":
            let dropTm: DispatchSourceTimer? = lock.withLock {
                clearChunkBuffersLocked()
            }
            dropTm?.cancel()
            if let snap = env.snapshot {
                let (wasConnected, snapCb, connCb, resyncTm): (Bool, (@Sendable (WireWorkspaceSnapshot) -> Void)?, (@Sendable (Bool, WireHostInfo?) -> Void)?, DispatchSourceTimer?) = lock.withLock {
                    lastRev = snap.rev
                    lastStateHash = snap.stateHash
                    hostInfoCache = snap.hostInfo
                    reconnectAttempt = 0
                    resyncFailureCount = 0
                    let rtm = pendingResyncTimer
                    pendingResyncTimer = nil
                    let was = connected
                    connected = true
                    return (was, onSnapshotHandler, onConnectionChangedHandler, rtm)
                }
                resyncTm?.cancel()
                snapCb?(snap)
                if !wasConnected {
                    connCb?(true, snap.hostInfo)
                }
            }
        case "sync.delta":
            if let delta = env.delta {
                let isAppendOnly = (delta.textReplace == nil)
                if isAppendOnly && delta.kind == "thinkingChunk",
                   let sid = delta.sessionId,
                   let mid = delta.messageId,
                   let appendText = delta.textAppend,
                   !appendText.isEmpty {
                    let key = SessionChunkKey(sessionId: sid, messageId: mid)
                    let (gapDetected, stale, immediate, batchCb, singleCb): (
                        Bool,
                        Bool,
                        [WireDeltaPatch],
                        (@Sendable ([WireDeltaPatch]) -> Void)?,
                        (@Sendable (WireDeltaPatch) -> Void)?
                    ) = lock.withLock {
                        if delta.rev > 0 && lastRev > 0 && delta.rev <= lastRev {
                            return (false, true, [], nil, nil)
                        }
                        if lastRev > 0 && delta.rev > lastRev && (delta.rev - lastRev) > 1 {
                            return (true, false, [], nil, nil)
                        }
                        if delta.rev > lastRev { lastRev = delta.rev }
                        if sessionThinkingChunks[key] == nil {
                            sessionThinkingOrder.append(key)
                        }
                        sessionThinkingChunks[key, default: ""] += appendText
                        let (patches, bcb, scb) = scheduleOrFlushLeadingChunkLocked()
                        return (false, false, patches, bcb, scb)
                    }
                    if stale { return }
                    emitDeltas(immediate, batchCb: batchCb, singleCb: singleCb)
                    if gapDetected { triggerSnapshotResync() }
                    return
                }
                if isAppendOnly && delta.kind == "messageChunk",
                   let sid = delta.sessionId,
                   let mid = delta.messageId,
                   let appendText = delta.textAppend,
                   !appendText.isEmpty {
                    let key = SessionChunkKey(sessionId: sid, messageId: mid)
                    let (gapDetected, stale, immediate, batchCb, singleCb): (
                        Bool,
                        Bool,
                        [WireDeltaPatch],
                        (@Sendable ([WireDeltaPatch]) -> Void)?,
                        (@Sendable (WireDeltaPatch) -> Void)?
                    ) = lock.withLock {
                        if delta.rev > 0 && lastRev > 0 && delta.rev <= lastRev {
                            return (false, true, [], nil, nil)
                        }
                        if lastRev > 0 && delta.rev > lastRev && (delta.rev - lastRev) > 1 {
                            return (true, false, [], nil, nil)
                        }
                        if delta.rev > lastRev { lastRev = delta.rev }
                        if sessionMessageChunks[key] == nil {
                            sessionMessageOrder.append(key)
                        }
                        sessionMessageChunks[key, default: ""] += appendText
                        let (patches, bcb, scb) = scheduleOrFlushLeadingChunkLocked()
                        return (false, false, patches, bcb, scb)
                    }
                    if stale { return }
                    emitDeltas(immediate, batchCb: batchCb, singleCb: singleCb)
                    if gapDetected { triggerSnapshotResync() }
                    return
                }
                if isAppendOnly && delta.kind == "botThinkingChunk",
                   let cid = delta.botConvId,
                   let bid = delta.bubbleId,
                   let appendText = delta.textAppend,
                   !appendText.isEmpty {
                    let key = BotChunkKey(
                        botConvId: cid,
                        topicId: delta.topicId ?? "",
                        sideChatId: delta.sideChatId ?? "",
                        bubbleId: bid
                    )
                    let (gapDetected, stale, immediate, batchCb, singleCb): (
                        Bool,
                        Bool,
                        [WireDeltaPatch],
                        (@Sendable ([WireDeltaPatch]) -> Void)?,
                        (@Sendable (WireDeltaPatch) -> Void)?
                    ) = lock.withLock {
                        if delta.rev > 0 && lastRev > 0 && delta.rev <= lastRev {
                            return (false, true, [], nil, nil)
                        }
                        if lastRev > 0 && delta.rev > lastRev && (delta.rev - lastRev) > 1 {
                            return (true, false, [], nil, nil)
                        }
                        if delta.rev > lastRev { lastRev = delta.rev }
                        if botThinkingChunks[key] == nil {
                            botThinkingOrder.append(key)
                        }
                        botThinkingChunks[key, default: ""] += appendText
                        let (patches, bcb, scb) = scheduleOrFlushLeadingChunkLocked()
                        return (false, false, patches, bcb, scb)
                    }
                    if stale { return }
                    emitDeltas(immediate, batchCb: batchCb, singleCb: singleCb)
                    if gapDetected { triggerSnapshotResync() }
                    return
                }
                if isAppendOnly && delta.kind == "botBubbleChunk",
                   let cid = delta.botConvId,
                   let bid = delta.bubbleId,
                   let appendText = delta.textAppend,
                   !appendText.isEmpty {
                    let key = BotChunkKey(
                        botConvId: cid,
                        topicId: delta.topicId ?? "",
                        sideChatId: delta.sideChatId ?? "",
                        bubbleId: bid
                    )
                    let (gapDetected, stale, immediate, batchCb, singleCb): (
                        Bool,
                        Bool,
                        [WireDeltaPatch],
                        (@Sendable ([WireDeltaPatch]) -> Void)?,
                        (@Sendable (WireDeltaPatch) -> Void)?
                    ) = lock.withLock {
                        if delta.rev > 0 && lastRev > 0 && delta.rev <= lastRev {
                            return (false, true, [], nil, nil)
                        }
                        if lastRev > 0 && delta.rev > lastRev && (delta.rev - lastRev) > 1 {
                            return (true, false, [], nil, nil)
                        }
                        if delta.rev > lastRev { lastRev = delta.rev }
                        if botBubbleChunks[key] == nil {
                            botBubbleOrder.append(key)
                        }
                        botBubbleChunks[key, default: ""] += appendText
                        let (patches, bcb, scb) = scheduleOrFlushLeadingChunkLocked()
                        return (false, false, patches, bcb, scb)
                    }
                    if stale { return }
                    emitDeltas(immediate, batchCb: batchCb, singleCb: singleCb)
                    if gapDetected { triggerSnapshotResync() }
                    return
                }

                let (patches, batchCb, singleCb, gapDetected, timer): (
                    [WireDeltaPatch],
                    (@Sendable ([WireDeltaPatch]) -> Void)?,
                    (@Sendable (WireDeltaPatch) -> Void)?,
                    Bool,
                    DispatchSourceTimer?
                ) = lock.withLock {
                    if delta.rev > 0 && lastRev > 0 && delta.rev <= lastRev {
                        return ([], nil, nil, false, nil)
                    }
                    var (drained, tm) = drainChunkBuffersLocked()
                    if lastRev > 0 && delta.rev > lastRev && (delta.rev - lastRev) > 1 {
                        return (drained, onDeltaBatchHandler, onDeltaHandler, true, tm)
                    }
                    if delta.rev > lastRev { lastRev = delta.rev }
                    drained.append(delta)
                    return (drained, onDeltaBatchHandler, onDeltaHandler, false, tm)
                }
                timer?.cancel()
                if !patches.isEmpty {
                    emitDeltas(patches, batchCb: batchCb, singleCb: singleCb)
                }
                if gapDetected { triggerSnapshotResync() }
            }
        case "sync.delta_batch":
            let deltas = env.deltas ?? []
            let (wasConnected, patches, batchGap, batchCb, singleCb, connCb, hi, timer): (
                Bool,
                [WireDeltaPatch],
                Bool,
                (@Sendable ([WireDeltaPatch]) -> Void)?,
                (@Sendable (WireDeltaPatch) -> Void)?,
                (@Sendable (Bool, WireHostInfo?) -> Void)?,
                WireHostInfo?,
                DispatchSourceTimer?
            ) = lock.withLock {
                let was = connected
                connected = true
                reconnectAttempt = 0
                var (combined, tm) = drainChunkBuffersLocked()
                combined.reserveCapacity(combined.count + deltas.count)
                var gap = false
                for d in deltas {
                    if d.rev > 0 && lastRev > 0 && d.rev <= lastRev {
                        continue
                    }
                    if lastRev > 0 && d.rev > lastRev && (d.rev - lastRev) > 1 {
                        gap = true
                        break
                    }
                    if d.rev > lastRev { lastRev = d.rev }
                    combined.append(d)
                }
                return (was, combined, gap, onDeltaBatchHandler, onDeltaHandler, onConnectionChangedHandler, hostInfoCache, tm)
            }
            timer?.cancel()
            emitDeltas(patches, batchCb: batchCb, singleCb: singleCb)
            if !wasConnected { connCb?(true, hi) }
            if batchGap { triggerSnapshotResync() }
        case "notify":
            flushBufferedChunksNow()
            if let n = env.notify {
                let cb: (@Sendable (WireNotifyEvent) -> Void)? = lock.withLock { onNotifyHandler }
                cb?(n)
            }
        case "browser.frame":
            if let bf = env.browserFrame {
                let listeners: [@Sendable (WireBrowserFrameEvent) -> Void] = lock.withLock {
                    Array(browserFrameListeners.values)
                }
                for cb in listeners {
                    cb(bf)
                }
            }
        case "turn.phase":
            // Transient lifecycle signal (e.g. model handshake connected); ignored on desktop rev stream.
            break
        default:
            break
        }
    }

    @discardableResult
    public func callRawRPC<P: Encodable & Sendable>(method: String, params: P, timeoutSeconds: TimeInterval = 5.0) async throws -> Data {
        let wsTask = lock.withLock { task }
        return try await callRawRPC(method: method, params: params, timeoutSeconds: timeoutSeconds, on: wsTask)
    }

    private func callRawRPC<P: Encodable & Sendable>(
        method: String, params: P, timeoutSeconds: TimeInterval, on requestedTask: URLSessionWebSocketTask?
    ) async throws -> Data {
        let reqID: String = lock.withLock {
            reqCounter += 1
            let id = "rpc_\(reqCounter)"
            if method == "e2ee.upgrade" {
                pendingUpgradeReqID = id
            }
            return id
        }
        let bodyData = try JSONEncoder().encode(OutgoingRPCRequest(id: reqID, method: method, params: params))

        return try await withCheckedThrowingContinuation { cont in
            let timer = DispatchSource.makeTimerSource(queue: DispatchQueue.global(qos: .utility))
            let client = self
            timer.schedule(deadline: .now() + timeoutSeconds)
            timer.setEventHandler {
                let pending = client.removePendingCallback(reqID)
                pending?(.failure(NSError(domain: "MiloDaemonClient", code: 408, userInfo: [NSLocalizedDescriptionKey: "RPC \(method) timeout"])))
                timer.cancel()
            }
            timer.resume()

            setPendingCallback(reqID) { res in
                timer.cancel()
                cont.resume(with: res)
            }

            // Serialize counter increment + AEAD seal + wsTask.send on sendQueue so counter frames remain strictly monotonic.
            sendQueue.async {
                let (wsTaskOpt, isV2, c2s, seq, v1Key, isRelay, relayCliPub): (
                    URLSessionWebSocketTask?,
                    Bool,
                    Data?,
                    UInt64,
                    Data?,
                    Bool,
                    Data?
                ) = client.lock.withLock {
                    guard let requestedTask, client.task === requestedTask else {
                        return (nil, false, nil, 0, nil, false, nil)
                    }
                    var nextSeq: UInt64 = 0
                    if client.nkV2 {
                        client.sendSeq += 1
                        nextSeq = client.sendSeq
                    }
                    return (client.task, client.nkV2, client.c2sKey, nextSeq, client.e2eeKey, client.relayMode, client.relayClientPub)
                }
                guard let wsTask = wsTaskOpt else {
                    let pending = client.removePendingCallback(reqID)
                    timer.cancel()
                    pending?(.failure(NSError(domain: "MiloDaemonClient", code: 503, userInfo: [NSLocalizedDescriptionKey: "WebSocket not connected"])))
                    return
                }

                let wireText: String
                if isV2 {
                    guard let c2s, seq > 0 else {
                        let pending = client.removePendingCallback(reqID)
                        timer.cancel()
                        pending?(.failure(NSError(domain: "MiloDaemonClient", code: 500, userInfo: [NSLocalizedDescriptionKey: "E2EE v2 seal failed"])))
                        return
                    }
                    if isRelay {
                        guard let relayCliPub,
                              let relayWire = Self.sealRelayV2Envelope(c2sKey: c2s, clientPub32: relayCliPub, seq: seq, plaintext: bodyData) else {
                            let pending = client.removePendingCallback(reqID)
                            timer.cancel()
                            pending?(.failure(NSError(domain: "MiloDaemonClient", code: 500, userInfo: [NSLocalizedDescriptionKey: "Relay E2EE v2 seal failed"])))
                            return
                        }
                        wireText = relayWire
                    } else {
                        guard let pkt = NativeComputeKernel.sealSessionCounter(key: c2s, direction: 1, seq: seq, plaintext: bodyData) else {
                            let pending = client.removePendingCallback(reqID)
                            timer.cancel()
                            pending?(.failure(NSError(domain: "MiloDaemonClient", code: 500, userInfo: [NSLocalizedDescriptionKey: "E2EE v2 seal failed"])))
                            return
                        }
                        wireText = "{\"e2ee2\":\"" + pkt.base64EncodedString() + "\"}"
                    }
                } else if let key = v1Key, !isRelay {
                    var nonce = Data(count: 12)
                    let rngStatus = nonce.withUnsafeMutableBytes { ptr -> OSStatus in
                        guard let base = ptr.baseAddress else { return errSecParam }
                        return SecRandomCopyBytes(kSecRandomDefault, 12, base)
                    }
                    guard rngStatus == errSecSuccess,
                          let pkt = NativeComputeKernel.sealChaCha20Poly1305(key: key, nonce: nonce, plaintext: bodyData) else {
                        let pending = client.removePendingCallback(reqID)
                        timer.cancel()
                        pending?(.failure(NSError(domain: "MiloDaemonClient", code: 500, userInfo: [NSLocalizedDescriptionKey: "E2EE v1 seal failed"])))
                        return
                    }
                    wireText = "{\"e2ee\":\"" + pkt.base64EncodedString() + "\"}"
                } else {
                    guard !isRelay && method == "e2ee.upgrade" else {
                        let pending = client.removePendingCallback(reqID)
                        timer.cancel()
                        pending?(.failure(NSError(domain: "MiloDaemonClient", code: 426, userInfo: [NSLocalizedDescriptionKey: "E2EE handshake required before RPC \(method)"])))
                        return
                    }
                    wireText = String(data: bodyData, encoding: .utf8) ?? ""
                }

                wsTask.send(.string(wireText)) { err in
                    if let err {
                        let pending = client.removePendingCallback(reqID)
                        timer.cancel()
                        pending?(.failure(err))
                    }
                }
            }
        }
    }

    private func setPendingCallback(_ id: String, cb: @escaping @Sendable (Result<Data, Error>) -> Void) {
        lock.withLock {
            pendingCallbacks[id] = cb
        }
    }

    private func removePendingCallback(_ id: String) -> (@Sendable (Result<Data, Error>) -> Void)? {
        lock.withLock {
            pendingCallbacks.removeValue(forKey: id)
        }
    }

    public func fireRPC<P: Encodable & Sendable>(method: String, params: P) {
        let wsTask = lock.withLock { task }
        Task.detached { [weak self] in
            _ = try? await self?.callRawRPC(method: method, params: params, timeoutSeconds: 4.0, on: wsTask)
        }
    }

    public func sendTransientRPC<P: Encodable & Sendable>(method: String, params: P) {
        guard let bodyData = try? JSONEncoder().encode(OutgoingRPCRequest(id: "", method: method, params: params)) else { return }
        let client = self
        sendQueue.async {
            let (wsTaskOpt, isV2, c2s, seq, v1Key, isRelay, relayCliPub, mustEncrypt, recordOnly, isConn): (
                URLSessionWebSocketTask?,
                Bool,
                Data?,
                UInt64,
                Data?,
                Bool,
                Data?,
                Bool,
                Bool,
                Bool
            ) = client.lock.withLock {
                let record = client.debugRecordTransientOutboxOnly
                guard client.connected, (record || client.task != nil) else {
                    return (nil, false, nil, 0, nil, false, nil, true, false, false)
                }
                let mustEnc = client.e2eeRequired || !(client.expectedHostPubKey ?? "").isEmpty || client.relayMode
                var nextSeq: UInt64 = 0
                if client.nkV2 {
                    client.sendSeq += 1
                    nextSeq = client.sendSeq
                }
                return (
                    client.task,
                    client.nkV2,
                    client.c2sKey,
                    nextSeq,
                    client.e2eeKey,
                    client.relayMode,
                    client.relayClientPub,
                    mustEnc,
                    record,
                    true
                )
            }
            guard isConn else { return }
            let wireText: String
            if isV2 {
                guard let c2s, seq > 0 else { return }
                if isRelay {
                    guard let relayCliPub,
                          let relayWire = Self.sealRelayV2Envelope(c2sKey: c2s, clientPub32: relayCliPub, seq: seq, plaintext: bodyData) else {
                        return
                    }
                    wireText = relayWire
                } else {
                    guard let pkt = NativeComputeKernel.sealSessionCounter(key: c2s, direction: 1, seq: seq, plaintext: bodyData) else {
                        return
                    }
                    wireText = "{\"e2ee2\":\"" + pkt.base64EncodedString() + "\"}"
                }
            } else if let key = v1Key, !isRelay {
                var nonce = Data(count: 12)
                let rngStatus = nonce.withUnsafeMutableBytes { ptr -> OSStatus in
                    guard let base = ptr.baseAddress else { return errSecParam }
                    return SecRandomCopyBytes(kSecRandomDefault, 12, base)
                }
                guard rngStatus == errSecSuccess,
                      let pkt = NativeComputeKernel.sealChaCha20Poly1305(key: key, nonce: nonce, plaintext: bodyData) else { return }
                wireText = "{\"e2ee\":\"" + pkt.base64EncodedString() + "\"}"
            } else {
                // Fail-closed: never send transient RPC frames in plaintext when E2EE is required or host key is pinned.
                if mustEncrypt { return }
                wireText = String(data: bodyData, encoding: .utf8) ?? ""
            }
            guard !wireText.isEmpty else { return }
            if recordOnly {
                client.lock.withLock {
                    client.debugRecordedTransientFrames.append(wireText)
                }
            } else {
                wsTaskOpt?.send(.string(wireText)) { _ in }
            }
        }
    }

    public func addBrowserFrameListener(_ listener: @escaping @Sendable (WireBrowserFrameEvent) -> Void) -> String {
        let token = UUID().uuidString
        lock.withLock {
            browserFrameListeners[token] = listener
        }
        return token
    }

    public func removeBrowserFrameListener(_ token: String?) {
        guard let token, !token.isEmpty else { return }
        lock.withLock {
            _ = browserFrameListeners.removeValue(forKey: token)
        }
    }

    public func attachBrowserTakeover(
        sessionId: String,
        mode: String = "fullscreen",
        url: String = "",
        viewportMode: String = "MOBILE",
        width: Int = 390,
        height: Int = 780,
        controlMode: String = "USER"
    ) async -> MiloRPCOutcome<WireBrowserTakeoverState> {
        struct Params: Encodable, Sendable {
            let sessionId: String
            let mode: String
            let url: String?
            let viewportMode: String
            let width: Int
            let height: Int
            let controlMode: String
            let transportHint: String
            let binaryFrames: Bool
        }
        let cleanUrl = url.trimmingCharacters(in: .whitespacesAndNewlines)
        let activeHost = (lock.withLock { activeWSURL?.host } ?? "").lowercased()
        let isLocal = activeHost == "127.0.0.1" || activeHost == "localhost" || activeHost == "::1"
        return await callRPCOutcome(
            method: "browser.takeover.attach",
            params: Params(
                sessionId: sessionId,
                mode: mode,
                url: cleanUrl.isEmpty ? nil : cleanUrl,
                viewportMode: viewportMode,
                width: width,
                height: height,
                controlMode: controlMode,
                transportHint: isLocal ? "lan" : "fast",
                binaryFrames: true
            ),
            as: WireBrowserTakeoverState.self,
            timeoutSeconds: 18.0
        )
    }

    public func detachBrowserTakeover(sessionId: String) {
        struct Params: Encodable, Sendable { let sessionId: String }
        sendTransientRPC(method: "browser.takeover.detach", params: Params(sessionId: sessionId))
    }

    public func ackBrowserTakeoverFrame(sessionId: String, seq: UInt64) {
        guard seq > 0 else { return }
        struct Params: Encodable, Sendable { let sessionId: String; let seq: UInt64 }
        sendTransientRPC(method: "browser.takeover.ack", params: Params(sessionId: sessionId, seq: seq))
    }

    public func sendBrowserTakeoverInputTransient(
        sessionId: String,
        action: String,
        x: Double? = nil,
        y: Double? = nil,
        deltaX: Double? = nil,
        deltaY: Double? = nil,
        text: String? = nil,
        key: String? = nil,
        url: String? = nil
    ) {
        struct Params: Encodable, Sendable {
            let sessionId: String
            let action: String
            let x: Double?
            let y: Double?
            let deltaX: Double?
            let deltaY: Double?
            let text: String?
            let key: String?
            let url: String?
        }
        sendTransientRPC(
            method: "browser.takeover.input",
            params: Params(sessionId: sessionId, action: action, x: x, y: y, deltaX: deltaX, deltaY: deltaY, text: text, key: key, url: url)
        )
    }

    public func sendBrowserTakeoverInput(
        sessionId: String,
        action: String,
        x: Double? = nil,
        y: Double? = nil,
        deltaX: Double? = nil,
        deltaY: Double? = nil,
        text: String? = nil,
        key: String? = nil,
        url: String? = nil,
        fireAndForget: Bool = false
    ) async -> WireBrowserTakeoverState? {
        struct Params: Encodable, Sendable {
            let sessionId: String
            let action: String
            let x: Double?
            let y: Double?
            let deltaX: Double?
            let deltaY: Double?
            let text: String?
            let key: String?
            let url: String?
        }
        let p = Params(sessionId: sessionId, action: action, x: x, y: y, deltaX: deltaX, deltaY: deltaY, text: text, key: key, url: url)
        if fireAndForget {
            sendTransientRPC(method: "browser.takeover.input", params: p)
            return nil
        }
        return await decodeRPCResult(method: "browser.takeover.input", params: p, as: WireBrowserTakeoverState.self, timeoutSeconds: 10.0)
    }

    public func setBrowserTakeoverControl(
        sessionId: String,
        controlMode: String,
        conversationId: String = "",
        bubbleId: String = ""
    ) async -> WireBrowserTakeoverState? {
        struct Params: Encodable, Sendable {
            let sessionId: String
            let controlMode: String
            let conversationId: String?
            let bubbleId: String?
        }
        return await decodeRPCResult(
            method: "browser.takeover.setControl",
            params: Params(
                sessionId: sessionId,
                controlMode: controlMode,
                conversationId: conversationId.isEmpty ? nil : conversationId,
                bubbleId: bubbleId.isEmpty ? nil : bubbleId
            ),
            as: WireBrowserTakeoverState.self,
            timeoutSeconds: 8.0
        )
    }

    public func fillBrowserTakeoverCredentials(
        sessionId: String,
        username: String,
        password: String,
        otp: String,
        autoSubmit: Bool
    ) async -> (ok: Bool, summary: String) {
        struct Params: Encodable, Sendable {
            let sessionId: String
            let username: String?
            let password: String?
            let otp: String?
            let autoSubmit: Bool
        }
        struct Res: Decodable {
            let ok: Bool?
            let filledUsername: Bool?
            let filledPassword: Bool?
            let filledOtp: Bool?
            let submitted: Bool?
        }
        switch await callRPCOutcome(
            method: "browser.takeover.fillCredentials",
            params: Params(
                sessionId: sessionId,
                username: username.isEmpty ? nil : username,
                password: password.isEmpty ? nil : password,
                otp: otp.isEmpty ? nil : otp,
                autoSubmit: autoSubmit
            ),
            as: Res.self,
            timeoutSeconds: 8.0
        ) {
        case .success(let r):
            var parts: [String] = []
            if r.filledUsername == true { parts.append(L("账号", "Account")) }
            if r.filledPassword == true { parts.append(L("密码", "Password")) }
            if r.filledOtp == true { parts.append(L("验证码", "OTP")) }
            if r.submitted == true { parts.append(L("已提交", "Submitted")) }
            if parts.isEmpty {
                return (false, L("未找到可见登录输入框，请先点击网页内的登录区域", "No visible login inputs found on this page"))
            }
            return (true, L("已加密填入：\(parts.joined(separator: " · "))", "Encrypted autofill: \(parts.joined(separator: " · "))"))
        case .rpcError(let err, _):
            return (false, err)
        case .disconnected:
            return (false, L("守护进程未连接", "Daemon disconnected"))
        }
    }

    public func fetchPairInfo(rotate: Bool = false) async -> WirePairInfo? {
        struct PairOfferParams: Encodable, Sendable {
            let rotate: Bool
        }
        if isConnected {
            if let info = await decodeRPCResult(
                method: "pair.offer",
                params: PairOfferParams(rotate: rotate),
                as: WirePairInfo.self,
                timeoutSeconds: 6.0
            ), !info.serverId.isEmpty || !(info.offerUri ?? "").isEmpty {
                return info
            }
        }
        let (wsOpt, baseOpt, supPort) = lock.withLock { (activeWSURL, activeHTTPURL, localSupervisedPort) }
        if let wsOpt, !Self.canUseDirectHTTPTransport(wsOpt) {
            return nil
        }
        let base = baseOpt ?? URL(string: "http://127.0.0.1:\(supPort)")!
        guard canUseActiveDirectHTTP(base: base) else { return nil }
        let tok = effectiveBearerToken(for: base)
        var req = URLRequest(url: base.appendingPathComponent("v1/pair/offer"))
        req.httpMethod = rotate ? "POST" : "GET"
        if let tok, !tok.isEmpty { req.setValue("Bearer \(tok)", forHTTPHeaderField: "Authorization") }
        req.timeoutInterval = 2.5
        guard let (data, resp) = try? await session.data(for: req) else { return nil }
        if let http = resp as? HTTPURLResponse {
            if http.statusCode == 401 || http.statusCode == 403 {
                invalidateCachedLoopbackAuthToken()
                return nil
            }
            guard (200..<300).contains(http.statusCode) else { return nil }
        }
        return try? JSONDecoder().decode(WirePairInfo.self, from: data)
    }

    public func probeHealth(baseHTTP: URL, timeoutSeconds: TimeInterval = 2.0) async -> Bool {
        guard !Self.isRelayWSURL(baseHTTP) else { return false }
        var req = URLRequest(url: baseHTTP.appendingPathComponent("v1/health"))
        req.httpMethod = "GET"
        req.timeoutInterval = timeoutSeconds
        guard let (_, resp) = try? await session.data(for: req),
              let http = resp as? HTTPURLResponse else {
            return false
        }
        return (200..<400).contains(http.statusCode)
    }

    public static func isPairingOfferInput(_ input: String) -> Bool {
        let trimmed = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return false }
        let lower = trimmed.lowercased()
        if lower.hasPrefix("milo://") {
            let rest = String(lower.dropFirst("milo://".count))
            guard rest.hasPrefix("pair") else { return false }
            if rest.count == 4 { return true }
            let boundary = rest[rest.index(rest.startIndex, offsetBy: 4)]
            return boundary == "#" || boundary == "?" || boundary == "/"
        }
        return lower.contains("#offer=") ||
            lower.contains("?offer=") ||
            lower.contains("&offer=") ||
            lower.hasPrefix("offer=")
    }

    public static func decodePairingOfferURI(_ input: String, rejectExpired: Bool = true) -> WirePairingOfferPayload? {
        let trimmed = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        if trimmed.lowercased().hasPrefix("milo://") && !isPairingOfferInput(trimmed) {
            return nil
        }
        var encoded = trimmed
        if let range = trimmed.range(of: "#offer=") {
            encoded = String(trimmed[range.upperBound...])
        } else if let range = trimmed.range(of: "offer=") {
            encoded = String(trimmed[range.upperBound...])
        }
        if let amp = encoded.firstIndex(of: "&") {
            encoded = String(encoded[..<amp])
        }
        encoded = encoded
            .replacingOccurrences(of: "-", with: "+")
            .replacingOccurrences(of: "_", with: "/")
        let rem = encoded.count % 4
        if rem != 0 {
            encoded += String(repeating: "=", count: 4 - rem)
        }
        guard let raw = Data(base64Encoded: encoded),
              let payload = try? JSONDecoder().decode(WirePairingOfferPayload.self, from: raw) else {
            return nil
        }
        if rejectExpired && payload.isExpired {
            return nil
        }
        return payload
    }

    public struct PairExchangeResult: Decodable, Sendable {
        public let ok: Bool?
        public let status: String?
        public let pendingApproval: Bool?
        public let approvalCode: String?
        public let deviceId: String?
        public let deviceToken: String?
        public let serverId: String?
        public let hostName: String?
        public let osKind: String?
        public let endpoints: [String]?
        public let tailscaleEndpoints: [String]?
        public let tunnelUrl: String?
        public let relayUrl: String?
        public let hostPubKey: String?
        public let safetyFingerprint: String?
        public let error: String?
        public var isSecurityFailure: Bool? = nil

        enum CodingKeys: String, CodingKey {
            case ok, status, pendingApproval, approvalCode, deviceId, deviceToken, serverId, hostName
            case osKind, endpoints, tailscaleEndpoints, tunnelUrl, relayUrl, hostPubKey, safetyFingerprint, error
        }

        public init(
            ok: Bool? = nil,
            status: String? = nil,
            pendingApproval: Bool? = nil,
            approvalCode: String? = nil,
            deviceId: String? = nil,
            deviceToken: String? = nil,
            serverId: String? = nil,
            hostName: String? = nil,
            osKind: String? = nil,
            endpoints: [String]? = nil,
            tailscaleEndpoints: [String]? = nil,
            tunnelUrl: String? = nil,
            relayUrl: String? = nil,
            hostPubKey: String? = nil,
            safetyFingerprint: String? = nil,
            error: String? = nil,
            isSecurityFailure: Bool? = nil
        ) {
            self.ok = ok
            self.status = status
            self.pendingApproval = pendingApproval
            self.approvalCode = approvalCode
            self.deviceId = deviceId
            self.deviceToken = deviceToken
            self.serverId = serverId
            self.hostName = hostName
            self.osKind = osKind
            self.endpoints = endpoints
            self.tailscaleEndpoints = tailscaleEndpoints
            self.tunnelUrl = tunnelUrl
            self.relayUrl = relayUrl
            self.hostPubKey = hostPubKey
            self.safetyFingerprint = safetyFingerprint
            self.error = error
            self.isSecurityFailure = isSecurityFailure
        }

        fileprivate func withFallbackHostFields(hostPubKey fallbackPub: String, serverId fallbackSid: String) -> PairExchangeResult {
            let resolvedPub = (hostPubKey?.trimmingCharacters(in: .whitespacesAndNewlines)).flatMap { $0.isEmpty ? nil : $0 } ?? fallbackPub
            let resolvedSid = (serverId?.trimmingCharacters(in: .whitespacesAndNewlines)).flatMap { $0.isEmpty ? nil : $0 } ?? fallbackSid
            return PairExchangeResult(
                ok: ok,
                status: status,
                pendingApproval: pendingApproval,
                approvalCode: approvalCode,
                deviceId: deviceId,
                deviceToken: deviceToken,
                serverId: resolvedSid,
                hostName: hostName,
                osKind: osKind,
                endpoints: endpoints,
                tailscaleEndpoints: tailscaleEndpoints,
                tunnelUrl: tunnelUrl,
                relayUrl: relayUrl,
                hostPubKey: resolvedPub,
                safetyFingerprint: safetyFingerprint,
                error: error,
                isSecurityFailure: isSecurityFailure
            )
        }
    }

    private enum TempPairWSOutcome: Sendable {
        case success(PairExchangeResult)
        case securityFailure(String)
        case rpcRejected(String)
        case transportError(String)
    }

    private static func deriveWSURL(from baseURL: URL) -> URL {
        let scheme = baseURL.scheme?.lowercased() ?? ""
        if scheme == "ws" || scheme == "wss" {
            return baseURL
        }
        var comp = URLComponents(url: baseURL, resolvingAgainstBaseURL: false) ?? URLComponents()
        comp.scheme = (scheme == "https") ? "wss" : "ws"
        if comp.path.isEmpty || comp.path == "/" {
            comp.path = "/ws"
        }
        return comp.url ?? baseURL
    }

    private func performTemporaryEncryptedPairRPC<P: Encodable & Sendable>(
        wsURL: URL,
        method: String,
        params: P,
        expectedHostPubKey: String?,
        expectedServerId: String?,
        timeoutSeconds: TimeInterval
    ) async -> TempPairWSOutcome {
        let cleanExpPk = (expectedHostPubKey ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let querySid = URLComponents(url: wsURL, resolvingAgainstBaseURL: false)?
            .queryItems?
            .first(where: { $0.name == "serverId" })?
            .value?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let rawExpSid = (expectedServerId ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanExpSid = !rawExpSid.isEmpty ? rawExpSid : querySid
        let isRelay = Self.isRelayWSURL(wsURL)

        var dialURL = wsURL
        if !isRelay && (wsURL.path == "/ws" || wsURL.path.hasSuffix("/ws")) && !(wsURL.query ?? "").contains("e2ee=") {
            var comp = URLComponents(url: wsURL, resolvingAgainstBaseURL: false)
            var items = comp?.queryItems ?? []
            items.append(URLQueryItem(name: "e2ee", value: "1"))
            comp?.queryItems = items
            if let u = comp?.url {
                dialURL = u
            }
        }

        // Never attach Authorization: Bearer on pairing/polling WebSockets.
        let req = URLRequest(url: dialURL)
        let tempTask = session.webSocketTask(with: req)
        tempTask.maximumMessageSize = 8 * 1024 * 1024

        let deadlineTimer = DispatchSource.makeTimerSource(queue: DispatchQueue.global(qos: .utility))
        let taskToCancel = tempTask
        deadlineTimer.schedule(deadline: .now() + timeoutSeconds)
        deadlineTimer.setEventHandler {
            taskToCancel.cancel(with: .goingAway, reason: nil)
        }
        deadlineTimer.resume()
        defer {
            deadlineTimer.cancel()
            tempTask.cancel(with: .normalClosure, reason: nil)
        }
        tempTask.resume()

        func receiveFrame() async throws -> (data: Data, isBinary: Bool) {
            let msg = try await tempTask.receive()
            switch msg {
            case .string(let txt):
                guard let d = txt.data(using: .utf8) else {
                    throw NSError(domain: "MiloDaemonClient", code: 422, userInfo: [NSLocalizedDescriptionKey: "Invalid UTF-8 frame"])
                }
                return (d, false)
            case .data(let d):
                return (d, true)
            @unknown default:
                throw NSError(domain: "MiloDaemonClient", code: 422, userInfo: [NSLocalizedDescriptionKey: "Unsupported WS frame"])
            }
        }

        let c2sKey: Data
        let s2cKey: Data
        let verifiedHostPubB64: String
        let verifiedServerId: String
        var sendCounter: UInt64
        var relayCliPub32: Data? = nil

        do {
            if isRelay {
                var readyCtrl: RelayControlEnvelope? = nil
                for _ in 0..<8 {
                    let (raw, isBin) = try await receiveFrame()
                    guard !isBin,
                          let ctrl = try? JSONDecoder().decode(RelayControlEnvelope.self, from: raw) else {
                        return .securityFailure(L("中继返回了非法的明文帧（Fail-Closed）", "Relay returned unexpected unencrypted frame (Fail-Closed)"))
                    }
                    if ctrl.type == "relay.ready" {
                        readyCtrl = ctrl
                        break
                    }
                    if ctrl.type == "relay.error" || ctrl.type == "relay.peer_offline" {
                        return .transportError(ctrl.error ?? L("宿主机当前离线或中继不可达", "Host offline or relay unreachable"))
                    }
                    return .securityFailure(L("中继在加密建立前返回了非法控制帧（Fail-Closed）", "Relay returned unexpected control frame before E2EE (Fail-Closed)"))
                }
                guard let ready = readyCtrl else {
                    return .transportError(L("中继握手超时", "Relay handshake timed out"))
                }
                let hostPubB64 = (ready.pubKey ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                let srvId = (ready.serverId ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                guard !hostPubB64.isEmpty,
                      let hostPubData = Data(base64Encoded: hostPubB64),
                      hostPubData.count == 32 else {
                    return .securityFailure(L("目标电脑未返回有效公钥（Fail-Closed）", "Target computer did not return a valid public key (Fail-Closed)"))
                }
                guard !srvId.isEmpty else {
                    return .securityFailure(L("中继缺少宿主机标识（Fail-Closed）", "Relay missing host serverId (Fail-Closed)"))
                }
                if !cleanExpSid.isEmpty && srvId != cleanExpSid {
                    return .securityFailure(L("目标电脑标识与连接链接不匹配（Fail-Closed）", "Target computer serverId does not match pairing link (Fail-Closed)"))
                }
                if !cleanExpPk.isEmpty && hostPubB64 != cleanExpPk {
                    return .securityFailure(L("目标电脑公钥与连接链接不匹配（Fail-Closed）", "Target computer public key does not match pairing link (Fail-Closed)"))
                }
                let idPriv = loadOrCreateClientIdentityKey()
                let cliPubData = idPriv.publicKey.rawRepresentation
                guard let peerPub = try? Curve25519.KeyAgreement.PublicKey(rawRepresentation: hostPubData),
                      let sharedSecret = try? idPriv.sharedSecretFromKeyAgreement(with: peerPub) else {
                    return .securityFailure(L("密钥协商失败（Fail-Closed）", "Key agreement failed (Fail-Closed)"))
                }
                let ikm = sharedSecret.withUnsafeBytes { Data($0) }
                guard !ikm.allSatisfy({ $0 == 0 }),
                      let derived = NativeComputeKernel.deriveDirectionalSession(
                          rawShared32: ikm,
                          clientPub32: cliPubData,
                          hostPub32: hostPubData,
                          serverId: srvId
                      ) else {
                    return .securityFailure(L("密钥派生失败（Fail-Closed）", "Key derivation failed (Fail-Closed)"))
                }
                c2sKey = derived.c2s
                s2cKey = derived.s2c
                verifiedHostPubB64 = hostPubB64
                verifiedServerId = srvId
                sendCounter = Self.wallClockSeededSendSeq()
                relayCliPub32 = cliPubData
            } else {
                struct UpgradeParams: Encodable, Sendable {
                    let clientPubKey: String
                    let protocolName: String
                    let clientNonce: String
                    let binaryFrames: Bool
                    enum CodingKeys: String, CodingKey {
                        case clientPubKey
                        case protocolName = "protocol"
                        case clientNonce
                        case binaryFrames
                    }
                }
                struct UpgradeResult: Decodable {
                    let hostPubKey: String?
                    let serverId: String?
                    let protocolName: String?
                    let serverNonce: String?
                    enum CodingKeys: String, CodingKey {
                        case hostPubKey, serverId, serverNonce
                        case protocolName = "protocol"
                    }
                }
                let idPriv = loadOrCreateClientIdentityKey()
                let cliPubData = idPriv.publicKey.rawRepresentation
                let cliPubB64 = cliPubData.base64EncodedString()
                guard let clientNonce = Self.randomNonceBase64URL(byteCount: 32) else {
                    return .transportError(L("无法生成随机挑战数", "Failed to generate client nonce"))
                }
                let upgId = "pair_upg_1"
                let upgBytes = try JSONEncoder().encode(
                    OutgoingRPCRequest(
                        id: upgId,
                        method: "e2ee.upgrade",
                        params: UpgradeParams(clientPubKey: cliPubB64, protocolName: "nk-v2", clientNonce: clientNonce, binaryFrames: true)
                    )
                )
                guard let upgText = String(data: upgBytes, encoding: .utf8) else {
                    return .transportError(L("序列化握手请求失败", "Failed to encode handshake request"))
                }
                try await tempTask.send(.string(upgText))

                let (rawUpg, isBin) = try await receiveFrame()
                guard !isBin,
                      let preCheck = try? JSONDecoder().decode(PreE2EECheckEnvelope.self, from: rawUpg),
                      preCheck.type == "rpc.result",
                      preCheck.id == upgId else {
                    return .securityFailure(L("目标电脑在加密握手完成前推送了未加密数据（Fail-Closed）", "Target computer pushed unencrypted frame before E2EE handshake (Fail-Closed)"))
                }
                guard let upgEnv = try? JSONDecoder().decode(TypedRPCEnvelope<UpgradeResult>.self, from: rawUpg),
                      upgEnv.ok == true,
                      let res = upgEnv.result else {
                    return .securityFailure(L("目标电脑未启用安全加密通道（Fail-Closed）", "Target computer rejected E2EE upgrade (Fail-Closed)"))
                }
                let rawHostPub = (res.hostPubKey ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                let rawSid = (res.serverId ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                if !cleanExpPk.isEmpty && rawHostPub != cleanExpPk {
                    return .securityFailure(L("目标电脑公钥与连接链接不匹配（Fail-Closed）", "Target computer public key does not match pairing link (Fail-Closed)"))
                }
                if !cleanExpSid.isEmpty && rawSid != cleanExpSid {
                    return .securityFailure(L("目标电脑标识与连接链接不匹配（Fail-Closed）", "Target computer serverId does not match pairing link (Fail-Closed)"))
                }
                guard let validated = Self.validateE2EEUpgradeFields(
                    protocolName: res.protocolName,
                    hostPubKey: res.hostPubKey,
                    serverId: res.serverId,
                    serverNonce: res.serverNonce,
                    pinnedPubKey: cleanExpPk,
                    requireNonEmptyServerNonce: true
                ) else {
                    return .securityFailure(L("目标电脑加密握手参数不完整或缺少 serverNonce（Fail-Closed）", "Incomplete E2EE handshake or missing serverNonce (Fail-Closed)"))
                }
                guard let peerPub = try? Curve25519.KeyAgreement.PublicKey(rawRepresentation: validated.hostPubData),
                      let sharedSecret = try? idPriv.sharedSecretFromKeyAgreement(with: peerPub) else {
                    return .securityFailure(L("密钥协商失败（Fail-Closed）", "Key agreement failed (Fail-Closed)"))
                }
                let ikm = sharedSecret.withUnsafeBytes { Data($0) }
                let sessionCtx = "\(validated.serverId)|\(clientNonce)|\(validated.serverNonce)"
                guard !ikm.allSatisfy({ $0 == 0 }),
                      let derived = NativeComputeKernel.deriveDirectionalSession(
                          rawShared32: ikm,
                          clientPub32: cliPubData,
                          hostPub32: validated.hostPubData,
                          serverId: sessionCtx
                      ) else {
                    return .securityFailure(L("密钥派生失败（Fail-Closed）", "Key derivation failed (Fail-Closed)"))
                }
                c2sKey = derived.c2s
                s2cKey = derived.s2c
                verifiedHostPubB64 = validated.hostPubB64
                verifiedServerId = validated.serverId
                sendCounter = 0
            }

            let reqId = "pair_rpc_1"
            let reqBytes = try JSONEncoder().encode(OutgoingRPCRequest(id: reqId, method: method, params: params))
            sendCounter += 1
            let wireOut: String
            if isRelay {
                guard let cliPub32 = relayCliPub32,
                      let relayWire = Self.sealRelayV2Envelope(c2sKey: c2sKey, clientPub32: cliPub32, seq: sendCounter, plaintext: reqBytes) else {
                    return .transportError(L("加密配对请求失败", "Failed to encrypt relay pairing request"))
                }
                wireOut = relayWire
            } else {
                guard let pkt = NativeComputeKernel.sealSessionCounter(key: c2sKey, direction: 1, seq: sendCounter, plaintext: reqBytes) else {
                    return .transportError(L("加密配对请求失败", "Failed to encrypt pairing request"))
                }
                wireOut = "{\"e2ee2\":\"" + pkt.base64EncodedString() + "\"}"
            }
            try await tempTask.send(.string(wireOut))

            var recvMax: UInt64 = 0
            var recvBitmap: UInt64 = 0
            for _ in 0..<32 {
                let (rawIn, isBin) = try await receiveFrame()
                let cipherPkt: Data?
                if isRelay {
                    guard !isBin,
                          let ctrl = try? JSONDecoder().decode(RelayControlEnvelope.self, from: rawIn) else {
                        return .securityFailure(L("中继返回了非法的响应帧（Fail-Closed）", "Relay returned malformed encrypted response (Fail-Closed)"))
                    }
                    if ctrl.type == "relay.error" || ctrl.type == "relay.peer_offline" {
                        return .transportError(ctrl.error ?? L("宿主机当前离线或中继不可达", "Host offline or relay unreachable"))
                    }
                    guard ctrl.type == "relay.msg2", let payload = ctrl.payload else {
                        return .securityFailure(L("中继返回了未加密响应帧（Fail-Closed）", "Relay returned unencrypted response frame (Fail-Closed)"))
                    }
                    cipherPkt = Data(base64Encoded: payload)
                } else if isBin && rawIn.count >= 24 && rawIn.first != 0x7B {
                    cipherPkt = rawIn
                } else if let box = try? JSONDecoder().decode(E2EEBox.self, from: rawIn), let e2 = box.e2ee2 {
                    cipherPkt = Data(base64Encoded: e2)
                } else {
                    cipherPkt = nil
                }

                guard let pkt = cipherPkt,
                      let plain = NativeComputeKernel.openSessionCounter(
                          key: s2cKey,
                          direction: 2,
                          maxSeq: &recvMax,
                          bitmap: &recvBitmap,
                          packet: pkt
                      ) else {
                    return .securityFailure(L("加密响应校验失败（Fail-Closed）", "Encrypted pairing response failed AEAD verification (Fail-Closed)"))
                }
                if plain.first == 0xBF {
                    continue
                }
                guard let idCheck = try? JSONDecoder().decode(PreE2EECheckEnvelope.self, from: plain) else {
                    continue
                }
                guard idCheck.id == reqId else {
                    continue
                }
                guard let repEnv = try? JSONDecoder().decode(TypedRPCEnvelope<PairExchangeResult>.self, from: plain) else {
                    return .transportError(L("解析配对响应失败", "Failed to decode pairing response"))
                }
                if repEnv.ok == true, let parsed = repEnv.result {
                    let enriched = parsed.withFallbackHostFields(hostPubKey: verifiedHostPubB64, serverId: verifiedServerId)
                    if !cleanExpPk.isEmpty, let gotPk = enriched.hostPubKey, gotPk != cleanExpPk {
                        return .securityFailure(L("目标电脑公钥与连接链接不匹配（Fail-Closed）", "Target computer public key does not match pairing link (Fail-Closed)"))
                    }
                    if !cleanExpSid.isEmpty, let gotSid = enriched.serverId, !gotSid.isEmpty, gotSid != cleanExpSid {
                        return .securityFailure(L("目标电脑标识与连接链接不匹配（Fail-Closed）", "Target computer serverId does not match pairing link (Fail-Closed)"))
                    }
                    return .success(enriched)
                }
                if let pending = repEnv.result, pending.pendingApproval == true {
                    let enriched = pending.withFallbackHostFields(hostPubKey: verifiedHostPubB64, serverId: verifiedServerId)
                    return .success(enriched)
                }
                let errMsg = (repEnv.error ?? repEnv.result?.error ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                return .rpcRejected(errMsg.isEmpty ? L("连接请求被拒绝", "Pairing request rejected") : errMsg)
            }
            return .transportError(L("等待加密配对响应超时", "Timed out waiting for encrypted pairing response"))
        } catch {
            return .transportError(error.localizedDescription)
        }
    }

    public func exchangePairOffer(
        baseHTTP: URL,
        wsURL: URL? = nil,
        offerToken: String = "",
        deviceName: String,
        expectedHostPubKey: String? = nil,
        expectedServerId: String? = nil
    ) async -> PairExchangeResult? {
        struct Req: Encodable, Sendable {
            let offerToken: String
            let deviceId: String
            let deviceName: String
            let platform: String
            let osKind: String
            let clientPubKey: String
        }
        let clientPubKey = clientIdentityPublicKeyBase64()
        let deviceId = loadOrCreateClientDeviceId()
        let reqPayload = Req(
            offerToken: offerToken,
            deviceId: deviceId,
            deviceName: deviceName,
            platform: "macOS",
            osKind: "MACOS",
            clientPubKey: clientPubKey
        )
        let targetWS = wsURL ?? Self.deriveWSURL(from: baseHTTP)
        let cleanExpPk = (expectedHostPubKey ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanExpSid = (expectedServerId ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let canDirectHTTP = Self.canUseDirectHTTPTransport(targetWS) && Self.canUseDirectHTTPTransport(baseHTTP)

        // Always execute over Noise_NK-v2 encrypted WebSocket on non-loopback ws:// or Relay,
        // and whenever an offer's hostPubKey is known so we verify hostPubKey BEFORE sending offerToken!
        if !canDirectHTTP || !cleanExpPk.isEmpty {
            switch await performTemporaryEncryptedPairRPC(
                wsURL: targetWS,
                method: "pair.exchange",
                params: reqPayload,
                expectedHostPubKey: cleanExpPk,
                expectedServerId: cleanExpSid,
                timeoutSeconds: 8.0
            ) {
            case .success(let res):
                return res
            case .securityFailure(let msg):
                return PairExchangeResult(ok: false, error: msg, isSecurityFailure: true)
            case .rpcRejected(let msg):
                return PairExchangeResult(ok: false, error: msg)
            case .transportError:
                // Never fall back to cleartext HTTP on ws:// or Relay, and never leak a non-empty offerToken without pre-verifying cleanExpPk.
                if !canDirectHTTP || !offerToken.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    return nil
                }
            }
        }

        guard canDirectHTTP else { return nil }
        var req = URLRequest(url: baseHTTP.appendingPathComponent("v1/pair/exchange"))
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.timeoutInterval = 5.0
        req.httpBody = try? JSONEncoder().encode(reqPayload)
        guard let (data, _) = try? await session.data(for: req),
              let decoded = try? JSONDecoder().decode(PairExchangeResult.self, from: data) else {
            return nil
        }
        if !cleanExpPk.isEmpty {
            let gotPk = (decoded.hostPubKey ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            if gotPk.isEmpty || gotPk != cleanExpPk {
                return PairExchangeResult(
                    ok: false,
                    error: L("目标电脑公钥与连接链接不匹配（Fail-Closed）", "Target computer public key does not match pairing link (Fail-Closed)"),
                    isSecurityFailure: true
                )
            }
        }
        if !cleanExpSid.isEmpty {
            let gotSid = (decoded.serverId ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            if !gotSid.isEmpty && gotSid != cleanExpSid {
                return PairExchangeResult(
                    ok: false,
                    error: L("目标电脑标识与连接链接不匹配（Fail-Closed）", "Target computer serverId does not match pairing link (Fail-Closed)"),
                    isSecurityFailure: true
                )
            }
        }
        return decoded
    }

    public func pollPairApprovalStatus(
        baseHTTP: URL,
        wsURL: URL? = nil,
        deviceId: String,
        approvalCode: String,
        expectedHostPubKey: String? = nil,
        expectedServerId: String? = nil
    ) async -> PairExchangeResult? {
        struct PairStatusParams: Encodable, Sendable {
            let deviceId: String
            let approvalCode: String
        }
        let targetWS = wsURL ?? Self.deriveWSURL(from: baseHTTP)
        let cleanExpPk = (expectedHostPubKey ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanExpSid = (expectedServerId ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let canDirectHTTP = Self.canUseDirectHTTPTransport(targetWS) && Self.canUseDirectHTTPTransport(baseHTTP)

        if !canDirectHTTP || !cleanExpPk.isEmpty {
            switch await performTemporaryEncryptedPairRPC(
                wsURL: targetWS,
                method: "pair.status",
                params: PairStatusParams(deviceId: deviceId, approvalCode: approvalCode),
                expectedHostPubKey: cleanExpPk,
                expectedServerId: cleanExpSid,
                timeoutSeconds: 6.0
            ) {
            case .success(let res):
                return res
            case .securityFailure(let msg):
                return PairExchangeResult(ok: false, status: "REJECTED", error: msg, isSecurityFailure: true)
            case .rpcRejected(let msg):
                return PairExchangeResult(ok: false, error: msg)
            case .transportError:
                if !canDirectHTTP || !cleanExpPk.isEmpty {
                    return nil
                }
            }
        }

        guard canDirectHTTP else { return nil }
        var comp = URLComponents(url: baseHTTP.appendingPathComponent("v1/pair/status"), resolvingAgainstBaseURL: false)
        comp?.queryItems = [
            URLQueryItem(name: "deviceId", value: deviceId),
            URLQueryItem(name: "approvalCode", value: approvalCode),
        ]
        guard let url = comp?.url else { return nil }
        var req = URLRequest(url: url)
        req.timeoutInterval = 3.0
        guard let (data, _) = try? await session.data(for: req),
              let decoded = try? JSONDecoder().decode(PairExchangeResult.self, from: data) else {
            return nil
        }
        return decoded
    }

    public func approvePairedDevice(idOrCode: String) async -> Bool {
        struct Params: Encodable, Sendable { let deviceIdOrCode: String }
        struct Res: Decodable { let ok: Bool? }
        return await decodeRPCResult(method: "device.approve", params: Params(deviceIdOrCode: idOrCode), as: Res.self, timeoutSeconds: 5.0)?.ok ?? false
    }

    public func revokePairedDevice(deviceId: String) async -> Bool {
        struct Params: Encodable, Sendable { let deviceId: String }
        struct Res: Decodable { let ok: Bool? }
        return await decodeRPCResult(method: "device.revoke", params: Params(deviceId: deviceId), as: Res.self, timeoutSeconds: 5.0)?.ok ?? false
    }

    public func setRequireDeviceApproval(_ require: Bool) async -> Bool {
        struct Params: Encodable, Sendable { let require: Bool }
        struct Res: Decodable { let ok: Bool? }
        return await decodeRPCResult(method: "device.setApprovalPolicy", params: Params(require: require), as: Res.self, timeoutSeconds: 5.0)?.ok ?? false
    }

    public struct TunnelStatusPayload: Decodable, Sendable {
        public let status: String?
        public let provider: String?
        public let publicWsUrl: String?
        public let cloudflaredInstalled: Bool?
        public let error: String?
    }

    public func startQuickTunnel() async -> (ok: Bool, status: String, publicWsUrl: String, error: String) {
        struct EmptyParams: Encodable, Sendable {}
        switch await callRPCOutcome(method: "tunnel.start", params: EmptyParams(), as: TunnelStatusPayload.self, timeoutSeconds: 10.0) {
        case .success(let st):
            return (true, st.status ?? "error", st.publicWsUrl ?? "", st.error ?? "")
        case .rpcError(let err, let st):
            return (false, st?.status ?? "error", st?.publicWsUrl ?? "", err.isEmpty ? (st?.error ?? L("启动失败", "Failed to start")) : err)
        case .disconnected:
            return (false, "error", "", L("守护进程未连接", "Daemon disconnected"))
        }
    }

    public func stopTunnel() async -> Bool {
        struct EmptyParams: Encodable, Sendable {}
        return await decodeRPCResult(method: "tunnel.stop", params: EmptyParams(), as: TunnelStatusPayload.self, timeoutSeconds: 6.0) != nil
    }

    public func configureCustomTunnel(tunnelUrl: String) async -> (ok: Bool, publicWsUrl: String, error: String) {
        struct Params: Encodable, Sendable { let tunnelUrl: String }
        switch await callRPCOutcome(method: "tunnel.configure", params: Params(tunnelUrl: tunnelUrl), as: TunnelStatusPayload.self, timeoutSeconds: 6.0) {
        case .success(let st):
            return (true, st.publicWsUrl ?? "", "")
        case .rpcError(let err, _):
            return (false, "", err.isEmpty ? L("隧道地址无效", "Invalid tunnel URL") : err)
        case .disconnected:
            return (false, "", L("守护进程未连接", "Daemon disconnected"))
        }
    }

    public struct EmbeddedTailscaleStatusPayload: Decodable, Sendable, Equatable {
        public let enabled: Bool
        public let running: Bool
        public let backendState: String
        public let selfIp: String
        public let dnsName: String
        public let tailnetName: String
        public let loginName: String
        public let hostname: String
        public let controlUrl: String
        public let authUrl: String
        public let endpoints: [String]
        public let error: String

        enum CodingKeys: String, CodingKey {
            case enabled, running, backendState, selfIp, dnsName, tailnetName, loginName, hostname, controlUrl, authUrl, endpoints, error
        }

        public init(
            enabled: Bool = false,
            running: Bool = false,
            backendState: String = "Stopped",
            selfIp: String = "",
            dnsName: String = "",
            tailnetName: String = "",
            loginName: String = "",
            hostname: String = "",
            controlUrl: String = "",
            authUrl: String = "",
            endpoints: [String] = [],
            error: String = ""
        ) {
            self.enabled = enabled
            self.running = running
            self.backendState = backendState
            self.selfIp = selfIp
            self.dnsName = dnsName
            self.tailnetName = tailnetName
            self.loginName = loginName
            self.hostname = hostname
            self.controlUrl = controlUrl
            self.authUrl = authUrl
            self.endpoints = endpoints
            self.error = error
        }

        public init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            enabled = try c.decodeIfPresent(Bool.self, forKey: .enabled) ?? false
            running = try c.decodeIfPresent(Bool.self, forKey: .running) ?? false
            backendState = try c.decodeIfPresent(String.self, forKey: .backendState) ?? "Stopped"
            selfIp = try c.decodeIfPresent(String.self, forKey: .selfIp) ?? ""
            dnsName = try c.decodeIfPresent(String.self, forKey: .dnsName) ?? ""
            tailnetName = try c.decodeIfPresent(String.self, forKey: .tailnetName) ?? ""
            loginName = try c.decodeIfPresent(String.self, forKey: .loginName) ?? ""
            hostname = try c.decodeIfPresent(String.self, forKey: .hostname) ?? ""
            controlUrl = try c.decodeIfPresent(String.self, forKey: .controlUrl) ?? ""
            authUrl = try c.decodeIfPresent(String.self, forKey: .authUrl) ?? ""
            endpoints = try c.decodeIfPresent([String].self, forKey: .endpoints) ?? []
            error = try c.decodeIfPresent(String.self, forKey: .error) ?? ""
        }
    }

    public func fetchEmbeddedTailscaleStatus() async -> EmbeddedTailscaleStatusPayload? {
        struct EmptyParams: Encodable, Sendable {}
        struct Res: Decodable, Sendable {
            let embedded: EmbeddedTailscaleStatusPayload?
        }
        return await decodeRPCResult(method: "tailscale.status", params: EmptyParams(), as: Res.self, timeoutSeconds: 6.0)?.embedded
    }

    public func startEmbeddedTailscale(
        controlUrl: String = "",
        authKey: String = "",
        hostname: String = "",
        interactive: Bool = true
    ) async -> (ok: Bool, status: EmbeddedTailscaleStatusPayload?, error: String) {
        struct Params: Encodable, Sendable {
            let controlUrl: String
            let authKey: String
            let hostname: String
            let interactive: Bool
        }
        let p = Params(controlUrl: controlUrl, authKey: authKey, hostname: hostname, interactive: interactive)
        switch await callRPCOutcome(method: "tailscale.start", params: p, as: EmbeddedTailscaleStatusPayload.self, timeoutSeconds: 12.0) {
        case .success(let st):
            return (true, st, st.error)
        case .rpcError(let err, let st):
            return (false, st, err.isEmpty ? (st?.error ?? L("启动失败", "Failed to start")) : err)
        case .disconnected:
            return (false, nil, L("守护进程未连接", "Daemon disconnected"))
        }
    }

    public func stopEmbeddedTailscale() async -> EmbeddedTailscaleStatusPayload? {
        struct EmptyParams: Encodable, Sendable {}
        return await decodeRPCResult(method: "tailscale.stop", params: EmptyParams(), as: EmbeddedTailscaleStatusPayload.self, timeoutSeconds: 6.0)
    }

    public func logoutEmbeddedTailscale() async -> EmbeddedTailscaleStatusPayload? {
        struct EmptyParams: Encodable, Sendable {}
        return await decodeRPCResult(method: "tailscale.logout", params: EmptyParams(), as: EmbeddedTailscaleStatusPayload.self, timeoutSeconds: 8.0)
    }

    public static let maxAttachmentBytes: Int64 = 512 * 1024 * 1024

    public struct UploadedAttachmentResult: Sendable {
        public let fileName: String
        public let localPath: String
        public let downloadPath: String
        public let sizeBytes: Int64
        public let mimeType: String
    }

    public enum AttachmentUploadOutcome: Sendable {
        case success(UploadedAttachmentResult)
        case cancelled
        case failure(String)
    }

    /// Cancels an in-flight upload (HTTP task or WS chunk stream) and asks the daemon to discard partial chunks.
    public func cancelAttachmentUpload(uploadID: String) {
        let trimmed = uploadID.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        let httpTask: URLSessionUploadTask? = lock.withLock {
            cancelledUploadIDs.insert(trimmed)
            return activeHTTPUploadTasks.removeValue(forKey: trimmed)
        }
        httpTask?.cancel()
        struct AbortParams: Encodable, Sendable { let uploadId: String }
        if isConnected {
            fireRPC(method: "attachment.uploadAbort", params: AbortParams(uploadId: trimmed))
        }
    }

    private func isUploadCancelled(_ uploadID: String) -> Bool {
        lock.withLock { cancelledUploadIDs.contains(uploadID) }
    }

    private func clearUploadTracking(_ uploadID: String) {
        lock.withLock {
            activeHTTPUploadTasks.removeValue(forKey: uploadID)
            cancelledUploadIDs.remove(uploadID)
        }
    }

    /// Reads one chunk of a local file synchronously so file handles close immediately per chunk.
    private static func readFileChunk(url: URL, offset: Int64, maxLength: Int) -> Data? {
        guard let fh = try? FileHandle(forReadingFrom: url) else { return nil }
        defer { try? fh.close() }
        do {
            try fh.seek(toOffset: UInt64(max(0, offset)))
            return try fh.read(upToCount: maxLength) ?? Data()
        } catch {
            return nil
        }
    }

    /// Writes a chunk at the specified byte offset into a temporary file synchronously.
    private static func writeFileChunk(url: URL, offset: Int64, data: Data) -> Bool {
        if !FileManager.default.fileExists(atPath: url.path) {
            guard FileManager.default.createFile(atPath: url.path, contents: nil) else { return false }
        }
        guard let fh = try? FileHandle(forWritingTo: url) else { return false }
        defer { try? fh.close() }
        do {
            try fh.seek(toOffset: UInt64(max(0, offset)))
            try fh.write(contentsOf: data)
            return true
        } catch {
            return false
        }
    }

    /// Uploads a local attachment via streaming HTTP POST, falling back to chunked WebSocket RPC when HTTP is unavailable.
    public func uploadAttachment(fileURL: URL, name: String, kind: String) async -> UploadedAttachmentResult? {
        let uid = "up_\(UUID().uuidString.replacingOccurrences(of: "-", with: ""))"
        switch await uploadAttachmentWithProgress(fileURL: fileURL, name: name, kind: kind, uploadID: uid, onProgress: { _, _ in }) {
        case .success(let res): return res
        case .cancelled, .failure: return nil
        }
    }

    public func uploadAttachmentWithProgress(
        fileURL: URL,
        name: String,
        kind: String,
        uploadID: String,
        onProgress: @escaping @Sendable (Int64, Int64) -> Void
    ) async -> AttachmentUploadOutcome {
        defer { clearUploadTracking(uploadID) }
        guard let attrs = try? FileManager.default.attributesOfItem(atPath: fileURL.path),
              let sizeNum = attrs[.size] as? NSNumber else {
            return .failure(L("文件不存在或无法读取", "File not found or unreadable"))
        }
        let fileSize = sizeNum.int64Value
        if fileSize <= 0 {
            return .failure(L("文件内容为空", "File is empty"))
        }
        if fileSize > Self.maxAttachmentBytes {
            return .failure(L("文件超过 512 MB 上限", "File exceeds the 512 MB limit"))
        }
        if isUploadCancelled(uploadID) || Task.isCancelled {
            return .cancelled
        }

        struct UploadResp: Decodable {
            let ok: Bool?
            let done: Bool?
            let error: String?
            let fileName: String?
            let localPath: String?
            let downloadPath: String?
            let sizeBytes: Int64?
            let mimeType: String?
        }

        let (baseOpt, isWSConnected, supPort) = lock.withLock { (activeHTTPURL, connected, localSupervisedPort) }
        let base = baseOpt ?? URL(string: "http://127.0.0.1:\(supPort)")!
        let allowHTTP = canUseActiveDirectHTTP(base: base)
        let tok = allowHTTP ? effectiveBearerToken(for: base) : nil
        var lastError: String? = nil

        if allowHTTP, var comp = URLComponents(url: base.appendingPathComponent("v1/attachments"), resolvingAgainstBaseURL: false) {
            comp.queryItems = [
                URLQueryItem(name: "name", value: name),
                URLQueryItem(name: "kind", value: kind),
            ]
            if let targetURL = comp.url {
                var req = URLRequest(url: targetURL)
                req.httpMethod = "POST"
                req.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
                req.setValue("raw", forHTTPHeaderField: "X-Milo-Upload-Mode")
                req.setValue(String(fileSize), forHTTPHeaderField: "Content-Length")
                if let tok, !tok.isEmpty { req.setValue("Bearer \(tok)", forHTTPHeaderField: "Authorization") }
                req.timeoutInterval = max(120.0, min(600.0, Double(fileSize) / (256.0 * 1024.0)))

                onProgress(0, fileSize)
                let httpResult: Result<(Data, HTTPURLResponse), Error> = await withCheckedContinuation { cont in
                    let task = uploadSession.uploadTask(with: req, fromFile: fileURL)
                    self.lock.withLock { self.activeHTTPUploadTasks[uploadID] = task }
                    self.uploadProgressDelegate.register(
                        taskID: task.taskIdentifier,
                        totalBytes: fileSize,
                        onProgress: onProgress
                    ) { data, resp, err in
                        if let err {
                            cont.resume(returning: .failure(err))
                            return
                        }
                        guard let httpResp = resp as? HTTPURLResponse else {
                            cont.resume(returning: .failure(NSError(domain: "MiloUpload", code: -1, userInfo: [NSLocalizedDescriptionKey: L("无效 HTTP 响应", "Invalid HTTP response")])))
                            return
                        }
                        cont.resume(returning: .success((data, httpResp)))
                    }
                    task.resume()
                }
                self.lock.withLock { _ = self.activeHTTPUploadTasks.removeValue(forKey: uploadID) }

                if isUploadCancelled(uploadID) || Task.isCancelled {
                    return .cancelled
                }
                switch httpResult {
                case .success(let (data, httpResp)):
                    if (200..<300).contains(httpResp.statusCode),
                       let dec = try? JSONDecoder().decode(UploadResp.self, from: data),
                       dec.ok == true,
                       let lp = dec.localPath,
                       let fn = dec.fileName,
                       let dp = dec.downloadPath {
                        onProgress(fileSize, fileSize)
                        return .success(UploadedAttachmentResult(
                            fileName: fn,
                            localPath: lp,
                            downloadPath: dp,
                            sizeBytes: dec.sizeBytes ?? fileSize,
                            mimeType: dec.mimeType ?? ""
                        ))
                    }
                    if let dec = try? JSONDecoder().decode(UploadResp.self, from: data),
                       let errMsg = dec.error, !errMsg.isEmpty {
                        if httpResp.statusCode == 401 || httpResp.statusCode == 403 {
                            invalidateCachedLoopbackAuthToken()
                        }
                        lastError = errMsg
                    } else if httpResp.statusCode == 401 || httpResp.statusCode == 403 {
                        invalidateCachedLoopbackAuthToken()
                        return .failure(L("鉴权失败，请重新连接宿主机", "Authentication failed. Reconnect to the host."))
                    } else {
                        lastError = "HTTP \(httpResp.statusCode)"
                    }
                case .failure(let err):
                    if (err as NSError).code == NSURLErrorCancelled || isUploadCancelled(uploadID) {
                        return .cancelled
                    }
                    lastError = err.localizedDescription
                }
            }
        }

        guard isWSConnected else {
            return .failure(lastError ?? L("未连接到宿主机", "Not connected to host"))
        }
        return await uploadAttachmentViaWSChunks(
            fileURL: fileURL,
            name: name,
            kind: kind,
            fileSize: fileSize,
            uploadID: uploadID,
            onProgress: onProgress
        )
    }

    // A read may be short. Never commit an empty or oversized chunk after a file changes.
    static func validUploadRead(count: Int, offset: Int64, total: Int64) -> Bool {
        count > 0 && offset >= 0 && offset < total && Int64(count) <= total - offset
    }

    private func uploadAttachmentViaWSChunks(
        fileURL: URL,
        name: String,
        kind: String,
        fileSize: Int64,
        uploadID: String,
        onProgress: @escaping @Sendable (Int64, Int64) -> Void
    ) async -> AttachmentUploadOutcome {
        struct UploadChunkParams: Encodable, Sendable {
            let uploadId: String
            let name: String
            let kind: String
            let offset: Int64
            let dataBase64: String
            let eof: Bool
        }
        struct UploadChunkResp: Decodable {
            let ok: Bool?
            let done: Bool?
            let error: String?
            let fileName: String?
            let localPath: String?
            let downloadPath: String?
            let sizeBytes: Int64?
            let mimeType: String?
        }

        let chunkSize = 512 * 1024
        var offset: Int64 = 0
        onProgress(0, fileSize)

        while true {
            if isUploadCancelled(uploadID) || Task.isCancelled {
                cancelAttachmentUpload(uploadID: uploadID)
                return .cancelled
            }
            guard let chunk = Self.readFileChunk(url: fileURL, offset: offset, maxLength: chunkSize),
                  Self.validUploadRead(count: chunk.count, offset: offset, total: fileSize) else {
                cancelAttachmentUpload(uploadID: uploadID)
                return .failure(L("读取本地文件失败", "Failed to read local file"))
            }
            let eof = (offset + Int64(chunk.count)) >= fileSize
            let params = UploadChunkParams(
                uploadId: uploadID,
                name: name,
                kind: kind,
                offset: offset,
                dataBase64: chunk.base64EncodedString(),
                eof: eof
            )
            let outcome = await callRPCOutcome(method: "attachment.uploadChunk", params: params, as: UploadChunkResp.self, timeoutSeconds: 45.0)
            if isUploadCancelled(uploadID) || Task.isCancelled {
                cancelAttachmentUpload(uploadID: uploadID)
                return .cancelled
            }
            switch outcome {
            case .disconnected(let msg):
                return .failure(msg.isEmpty ? L("与宿主机连接已断开", "Disconnected from host") : msg)
            case .rpcError(let msg, _):
                return .failure(msg.isEmpty ? L("分片上传失败", "Chunk upload failed") : msg)
            case .success(let res):
                guard res.ok == true else {
                    return .failure(res.error ?? L("分片上传被拒绝", "Chunk upload rejected"))
                }
                offset += Int64(chunk.count)
                onProgress(min(offset, fileSize), fileSize)
                if eof || res.done == true {
                    guard let fn = res.fileName, let lp = res.localPath, let dp = res.downloadPath else {
                        return .failure(L("服务端未返回附件路径", "Server did not return attachment path"))
                    }
                    onProgress(fileSize, fileSize)
                    return .success(UploadedAttachmentResult(
                        fileName: fn,
                        localPath: lp,
                        downloadPath: dp,
                        sizeBytes: res.sizeBytes ?? fileSize,
                        mimeType: res.mimeType ?? ""
                    ))
                }
            }
        }
    }

    /// Fetches a lightweight JPEG thumbnail + optional video duration from the daemon (HTTP or WS RPC).
    public func fetchAttachmentThumb(remotePathOrName: String, maxDim: Int = 480) async -> (imageData: Data, durationMs: Int64)? {
        let trimmed = remotePathOrName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        let noQuery = trimmed.split(separator: "?").first.map(String.init) ?? trimmed
        let fileName: String = {
            if noQuery.contains("://"), let u = URL(string: noQuery) { return u.lastPathComponent }
            return URL(fileURLWithPath: noQuery).lastPathComponent
        }()
        guard !fileName.isEmpty, fileName != ".", fileName != "..", !fileName.hasPrefix(".part_") else { return nil }

        let fm = FileManager.default
        let safeNamespace = currentCacheNamespace
        if let cachesDir = fm.urls(for: .cachesDirectory, in: .userDomainMask).first {
            let thumbDir = cachesDir
                .appendingPathComponent("Milo", isDirectory: true)
                .appendingPathComponent("RemoteAttachments", isDirectory: true)
                .appendingPathComponent(safeNamespace, isDirectory: true)
                .appendingPathComponent(".thumbs", isDirectory: true)
            try? fm.createDirectory(at: thumbDir, withIntermediateDirectories: true)
            // Bump filename suffix to _v2 so stale cached black video posters or unrotated EXIF thumbs refresh cleanly.
            let cachedThumb = thumbDir.appendingPathComponent("\(fileName)_\(maxDim)_v2.jpg")
            let durFile = thumbDir.appendingPathComponent("\(fileName)_\(maxDim)_v2.dur")
            if let data = try? Data(contentsOf: cachedThumb), !data.isEmpty {
                let dur = (try? String(contentsOf: durFile, encoding: .utf8)).flatMap { Int64($0.trimmingCharacters(in: .whitespacesAndNewlines)) } ?? 0
                return (data, dur)
            }

            let (baseOpt, isWSConnected, supPort) = lock.withLock { (activeHTTPURL, connected, localSupervisedPort) }
            let base = baseOpt ?? URL(string: "http://127.0.0.1:\(supPort)")!
            let allowHTTP = canUseActiveDirectHTTP(base: base)
            let tok = allowHTTP ? effectiveBearerToken(for: base) : nil
            if allowHTTP,
               var comp = URLComponents(
                   url: base.appendingPathComponent("v1").appendingPathComponent("attachments").appendingPathComponent(fileName).appendingPathComponent("thumb"),
                   resolvingAgainstBaseURL: false
               ) {
                comp.queryItems = [URLQueryItem(name: "maxDim", value: String(maxDim))]
                if let url = comp.url {
                    var req = URLRequest(url: url)
                    req.httpMethod = "GET"
                    req.timeoutInterval = 12
                    if let tok, !tok.isEmpty { req.setValue("Bearer \(tok)", forHTTPHeaderField: "Authorization") }
                    if let (data, resp) = try? await session.data(for: req),
                       let httpResp = resp as? HTTPURLResponse {
                        if httpResp.statusCode == 401 || httpResp.statusCode == 403 {
                            invalidateCachedLoopbackAuthToken()
                        } else if (200..<300).contains(httpResp.statusCode), !data.isEmpty {
                            let dur = httpResp.value(forHTTPHeaderField: "X-Milo-Duration-Ms").flatMap { Int64($0) } ?? 0
                            try? data.write(to: cachedThumb, options: .atomic)
                            if dur > 0 {
                                try? String(dur).write(to: durFile, atomically: true, encoding: .utf8)
                            }
                            return (data, dur)
                        }
                    }
                }
            }

            if isWSConnected {
                struct ThumbParams: Encodable, Sendable {
                    let fileName: String
                    let path: String
                    let maxDim: Int
                }
                struct ThumbResp: Decodable {
                    let ok: Bool?
                    let durationMs: Int64?
                    let dataBase64: String?
                }
                if let res = await decodeRPCResult(
                    method: "attachment.thumb",
                    params: ThumbParams(fileName: fileName, path: trimmed, maxDim: maxDim),
                    as: ThumbResp.self,
                    timeoutSeconds: 15.0
                ), res.ok == true, let b64 = res.dataBase64, let data = Data(base64Encoded: b64), !data.isEmpty {
                    let dur = res.durationMs ?? 0
                    try? data.write(to: cachedThumb, options: .atomic)
                    if dur > 0 {
                        try? String(dur).write(to: durFile, atomically: true, encoding: .utf8)
                    }
                    return (data, dur)
                }
            }
        }
        return nil
    }

    /// Resolves an attachment to `~/.milo/uploads`, local cache, HTTP GET, or chunked WS RPC, with optional byte progress reporting.
    public func downloadAttachmentToCache(
        remotePathOrName: String,
        preferredName: String? = nil,
        onProgress: (@Sendable (Int64, Int64) -> Void)? = nil
    ) async -> URL? {
        let trimmed = remotePathOrName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }

        let strippedQuery = trimmed.split(separator: "?").first.map(String.init) ?? trimmed
        let extractedName: String = {
            if strippedQuery.contains("://"), let url = URL(string: strippedQuery) {
                return url.lastPathComponent
            }
            return URL(fileURLWithPath: strippedQuery).lastPathComponent
        }()
        let fileName = extractedName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !fileName.isEmpty,
              fileName != ".",
              fileName != "..",
              !fileName.hasPrefix(".part_") else {
            return nil
        }

        let fm = FileManager.default
        let (baseOpt, isWSConnected, supPort, hasRemotePin) = lock.withLock {
            (activeHTTPURL, connected, localSupervisedPort, !(expectedHostPubKey ?? "").isEmpty)
        }
        let base = baseOpt ?? URL(string: "http://127.0.0.1:\(supPort)")!
        let isLocalHostTarget = (baseOpt == nil)
            || (Self.isLoopbackHost(base.host) && (base.port ?? Self.defaultSupervisedPort) == supPort && !hasRemotePin)
        if isLocalHostTarget {
            let localUploads = fm.homeDirectoryForCurrentUser
                .appendingPathComponent(".milo", isDirectory: true)
                .appendingPathComponent("uploads", isDirectory: true)
                .appendingPathComponent(fileName)
            if fm.fileExists(atPath: localUploads.path) {
                let sz = ((try? fm.attributesOfItem(atPath: localUploads.path))?[.size] as? NSNumber)?.int64Value ?? 0
                if sz > 0 { onProgress?(sz, sz) }
                return localUploads
            }
        }

        let safeNamespace = currentCacheNamespace
        guard let cachesDir = fm.urls(for: .cachesDirectory, in: .userDomainMask).first else { return nil }
        let cacheFolder = cachesDir
            .appendingPathComponent("Milo", isDirectory: true)
            .appendingPathComponent("RemoteAttachments", isDirectory: true)
            .appendingPathComponent(safeNamespace, isDirectory: true)
        try? fm.createDirectory(at: cacheFolder, withIntermediateDirectories: true)
        let cachedURL = cacheFolder.appendingPathComponent(fileName)
        if fm.fileExists(atPath: cachedURL.path),
           let attrs = try? fm.attributesOfItem(atPath: cachedURL.path),
           let sz = (attrs[.size] as? NSNumber)?.int64Value, sz > 0 {
            onProgress?(sz, sz)
            return cachedURL
        }

        let allowHTTP = canUseActiveDirectHTTP(base: base)
        let tok = allowHTTP ? effectiveBearerToken(for: base) : nil
        if allowHTTP {
            let httpTarget = base
                .appendingPathComponent("v1")
                .appendingPathComponent("attachments")
                .appendingPathComponent(fileName)
            var req = URLRequest(url: httpTarget)
            req.httpMethod = "GET"
            if let tok, !tok.isEmpty { req.setValue("Bearer \(tok)", forHTTPHeaderField: "Authorization") }
            req.timeoutInterval = 180.0
            let partURL = cacheFolder.appendingPathComponent(".dl_\(UUID().uuidString)_\(fileName)")
            defer { try? fm.removeItem(at: partURL) }
            let dlTask = downloadSession.downloadTask(with: req)
            let dlOutcome: (statusCode: Int, moved: Bool, bytes: Int64) = await withTaskCancellationHandler {
                await withCheckedContinuation { cont in
                    downloadDelegate.register(
                        taskID: dlTask.taskIdentifier,
                        destinationURL: partURL,
                        onProgress: onProgress
                    ) { statusCode, moved, bytes in
                        cont.resume(returning: (statusCode, moved, bytes))
                    }
                    dlTask.resume()
                }
            } onCancel: {
                dlTask.cancel()
            }
            if dlOutcome.statusCode == 401 || dlOutcome.statusCode == 403 {
                invalidateCachedLoopbackAuthToken()
            } else if (200..<300).contains(dlOutcome.statusCode), dlOutcome.moved, dlOutcome.bytes > 0 {
                onProgress?(dlOutcome.bytes, dlOutcome.bytes)
                if fm.fileExists(atPath: cachedURL.path) {
                    return cachedURL
                }
                do {
                    try fm.moveItem(at: partURL, to: cachedURL)
                    return cachedURL
                } catch {
                    if fm.fileExists(atPath: cachedURL.path) { return cachedURL }
                }
            }
        }

        guard isWSConnected else { return nil }
        struct FetchChunkParams: Encodable, Sendable {
            let fileName: String
            let path: String
            let offset: Int64
            let length: Int64
        }
        struct FetchChunkResp: Decodable {
            let ok: Bool?
            let eof: Bool?
            let dataBase64: String?
            let totalBytes: Int64?
        }

        let partURL = cacheFolder.appendingPathComponent(".part_\(UUID().uuidString)_\(fileName)")
        defer { try? fm.removeItem(at: partURL) }
        var offset: Int64 = 0
        let chunkLen: Int64 = 512 * 1024
        while true {
            if Task.isCancelled { return nil }
            let params = FetchChunkParams(fileName: fileName, path: strippedQuery, offset: offset, length: chunkLen)
            guard let res = await decodeRPCResult(method: "attachment.fetchChunk", params: params, as: FetchChunkResp.self, timeoutSeconds: 45.0),
                  res.ok == true,
                  let b64 = res.dataBase64,
                  let data = Data(base64Encoded: b64) else {
                return nil
            }
            if !Self.writeFileChunk(url: partURL, offset: offset, data: data) {
                return nil
            }
            offset += Int64(data.count)
            onProgress?(offset, res.totalBytes ?? offset)
            if res.eof == true || (data.isEmpty && (res.totalBytes ?? 0) <= offset) {
                if fm.fileExists(atPath: cachedURL.path) {
                    return cachedURL
                }
                do {
                    try fm.moveItem(at: partURL, to: cachedURL)
                    return cachedURL
                } catch {
                    if fm.fileExists(atPath: cachedURL.path) {
                        return cachedURL
                    }
                    return nil
                }
            }
            if data.isEmpty { return nil }
        }
    }

    public enum MiloRPCOutcome<R> {
        case success(R)
        case rpcError(String, payload: R?)
        case disconnected(String)
    }

    public static func parseRPCEnvelope<R: Decodable>(_ raw: Data, as type: R.Type) -> MiloRPCOutcome<R> {
        guard let env = try? JSONDecoder().decode(TypedRPCEnvelope<R>.self, from: raw) else {
            return .rpcError(L("守护进程返回了无效响应", "Daemon returned an invalid response"), payload: nil)
        }
        if env.ok == true {
            if let decoded = env.result {
                return .success(decoded)
            }
            return .rpcError(env.error ?? L("响应数据格式异常", "Malformed response payload"), payload: nil)
        }
        let msg = (env.error ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        return .rpcError(msg.isEmpty ? L("操作失败", "Operation failed") : msg, payload: env.result)
    }

    private func callRPCOutcome<P: Encodable & Sendable, R: Decodable>(
        method: String,
        params: P,
        as type: R.Type,
        timeoutSeconds: TimeInterval = 20.0
    ) async -> MiloRPCOutcome<R> {
        let raw: Data
        do {
            raw = try await callRawRPC(method: method, params: params, timeoutSeconds: timeoutSeconds)
        } catch {
            return .disconnected(error.localizedDescription)
        }
        return Self.parseRPCEnvelope(raw, as: type)
    }

    private func decodeRPCResult<P: Encodable & Sendable, R: Decodable>(method: String, params: P, as type: R.Type, timeoutSeconds: TimeInterval = 20.0) async -> R? {
        switch await callRPCOutcome(method: method, params: params, as: type, timeoutSeconds: timeoutSeconds) {
        case .success(let value):
            return value
        case .rpcError, .disconnected:
            return nil
        }
    }

    public func configureProvider(provider: String, apiKey: String?, baseUrl: String?, defaultModel: String?, customModels: [String], clearApiKey: Bool = false) async -> Bool {
        let res = await configureProviderDetailed(provider: provider, apiKey: apiKey, baseUrl: baseUrl, defaultModel: defaultModel, customModels: customModels, clearApiKey: clearApiKey)
        return res.ok
    }

    public func configureProviderDetailed(provider: String, apiKey: String?, baseUrl: String?, defaultModel: String?, customModels: [String], clearApiKey: Bool = false, enabled: Bool? = nil) async -> (ok: Bool, error: String?) {
        struct Params: Encodable, Sendable {
            let provider: String
            let apiKey: String?
            let baseUrl: String?
            let defaultModel: String?
            let customModels: [String]
            let clearApiKey: Bool?
            let enabled: Bool?
        }
        struct Res: Decodable { let ok: Bool?; let error: String? }
        switch await callRPCOutcome(
            method: "provider.configure",
            params: Params(
                provider: provider,
                apiKey: apiKey,
                baseUrl: baseUrl,
                defaultModel: defaultModel,
                customModels: customModels,
                clearApiKey: clearApiKey ? true : nil,
                enabled: enabled
            ),
            as: Res.self,
            timeoutSeconds: 12.0
        ) {
        case .success(let r):
            let ok = r.ok ?? true
            return (ok, ok ? nil : (r.error ?? L("配置失败", "Configuration failed")))
        case .rpcError(let err, _):
            return (false, err)
        case .disconnected:
            return (false, L("守护进程未连接", "Daemon disconnected"))
        }
    }

    public func checkProviderUpdate(provider: String) async -> ProviderUpdateCheckResult {
        struct Params: Encodable, Sendable { let provider: String }
        struct Res: Decodable {
            let ok: Bool?
            let currentVersion: String?
            let latestVersion: String?
            let updateStatus: String?
        }
        switch await callRPCOutcome(method: "provider.checkUpdate", params: Params(provider: provider), as: Res.self, timeoutSeconds: 10.0) {
        case .success(let r):
            return ProviderUpdateCheckResult(
                ok: r.ok ?? true,
                provider: provider,
                currentVersion: r.currentVersion ?? "",
                latestVersion: r.latestVersion ?? "",
                updateStatus: r.updateStatus ?? "unchecked",
                error: nil
            )
        case .rpcError(let err, let r):
            return ProviderUpdateCheckResult(
                ok: false,
                provider: provider,
                currentVersion: r?.currentVersion ?? "",
                latestVersion: r?.latestVersion ?? "",
                updateStatus: r?.updateStatus ?? "unchecked",
                error: err
            )
        case .disconnected:
            return ProviderUpdateCheckResult(ok: false, provider: provider, currentVersion: "", latestVersion: "", updateStatus: "unchecked", error: L("守护进程未连接", "Daemon disconnected"))
        }
    }

    public func updateProviderCLI(provider: String) async -> (ok: Bool, previousVersion: String, currentVersion: String, error: String?) {
        struct Params: Encodable, Sendable { let provider: String }
        struct Res: Decodable {
            let ok: Bool?
            let previousVersion: String?
            let currentVersion: String?
            let output: String?
        }
        switch await callRPCOutcome(method: "provider.updateCli", params: Params(provider: provider), as: Res.self, timeoutSeconds: 125.0) {
        case .success(let r):
            return (r.ok ?? true, r.previousVersion ?? "", r.currentVersion ?? "", nil)
        case .rpcError(let err, let r):
            return (false, r?.previousVersion ?? "", r?.currentVersion ?? "", err)
        case .disconnected:
            return (false, "", "", L("守护进程未连接", "Daemon disconnected"))
        }
    }

    public func runProviderAuthAction(provider: String, action: String) async -> ProviderAuthActionResult {
        struct Params: Encodable, Sendable { let provider: String; let action: String }
        struct Res: Decodable {
            let ok: Bool?
            let started: Bool?
            let authUrl: String?
            let command: String?
            let message: String?
        }
        switch await callRPCOutcome(method: "provider.authAction", params: Params(provider: provider, action: action), as: Res.self, timeoutSeconds: 12.0) {
        case .success(let r):
            return ProviderAuthActionResult(
                ok: r.ok ?? true,
                provider: provider,
                action: action,
                started: r.started ?? false,
                authUrl: r.authUrl ?? "",
                command: r.command ?? "",
                message: r.message ?? "",
                error: nil
            )
        case .rpcError(let err, let r):
            return ProviderAuthActionResult(
                ok: false,
                provider: provider,
                action: action,
                started: r?.started ?? false,
                authUrl: r?.authUrl ?? "",
                command: r?.command ?? "",
                message: r?.message ?? "",
                error: err
            )
        case .disconnected:
            return ProviderAuthActionResult(ok: false, provider: provider, action: action, started: false, authUrl: "", command: "", message: "", error: L("守护进程未连接", "Daemon disconnected"))
        }
    }

    public func fetchOpenCodeConfig() async -> OpenCodeModelConfig? {
        struct EmptyParams: Encodable, Sendable {}
        struct Res: Decodable {
            let configPath: String?
            let model: String?
            let smallModel: String?
            let availableModels: [String]?
        }
        guard let r = await decodeRPCResult(method: "provider.opencodeConfig.get", params: EmptyParams(), as: Res.self, timeoutSeconds: 8.0) else {
            return nil
        }
        return OpenCodeModelConfig(
            configPath: r.configPath ?? "",
            model: r.model ?? "",
            smallModel: r.smallModel ?? "",
            availableModels: r.availableModels ?? []
        )
    }

    public func saveOpenCodeConfig(model: String, smallModel: String) async -> (ok: Bool, config: OpenCodeModelConfig?, error: String?) {
        struct Params: Encodable, Sendable { let model: String; let smallModel: String }
        struct Res: Decodable {
            let ok: Bool?
            let configPath: String?
            let model: String?
            let smallModel: String?
            let availableModels: [String]?
        }
        switch await callRPCOutcome(method: "provider.opencodeConfig.set", params: Params(model: model, smallModel: smallModel), as: Res.self, timeoutSeconds: 12.0) {
        case .success(let r):
            let cfg = OpenCodeModelConfig(
                configPath: r.configPath ?? "",
                model: r.model ?? model,
                smallModel: r.smallModel ?? smallModel,
                availableModels: r.availableModels ?? []
            )
            return (r.ok ?? true, cfg, nil)
        case .rpcError(let err, _):
            return (false, nil, err)
        case .disconnected:
            return (false, nil, L("守护进程未连接", "Daemon disconnected"))
        }
    }

    public func configureRelay(relayUrl: String) async -> Bool {
        struct Params: Encodable, Sendable { let relayUrl: String }
        struct Res: Decodable { let ok: Bool? }
        return await decodeRPCResult(method: "relay.configure", params: Params(relayUrl: relayUrl), as: Res.self, timeoutSeconds: 6.0)?.ok ?? false
    }

    public func execTerminal(projectId: String?, sessionId: String?, workdir: String? = nil, command: String) async -> (output: String, elapsedMs: Int64, exitCode: Int, error: String)? {
        struct Params: Encodable, Sendable { let projectId: String?; let sessionId: String?; let workdir: String?; let command: String }
        struct Res: Decodable { let output: String?; let elapsedMs: Int64?; let exitCode: Int?; let error: String? }
        switch await callRPCOutcome(method: "terminal.exec", params: Params(projectId: projectId, sessionId: sessionId, workdir: workdir, command: command), as: Res.self, timeoutSeconds: 30.0) {
        case .success(let r):
            return (r.output ?? "", r.elapsedMs ?? 0, r.exitCode ?? 0, r.error ?? "")
        case .rpcError(let err, let r):
            return (r?.output ?? "", r?.elapsedMs ?? 0, r?.exitCode ?? -1, err)
        case .disconnected:
            return nil
        }
    }

    public func listWorkspaceScripts(projectId: String, workdir: String? = nil) async -> [WorkspaceScript] {
        struct Params: Encodable, Sendable { let projectId: String; let workdir: String? }
        struct FlexibleScripts: Decodable {
            let scripts: [WorkspaceScript]
            enum CodingKeys: String, CodingKey { case scripts }
            init(from decoder: Decoder) throws {
                if let arr = try? decoder.singleValueContainer().decode([WorkspaceScript].self) {
                    scripts = arr
                } else {
                    let c = try decoder.container(keyedBy: CodingKeys.self)
                    scripts = (try? c.decodeIfPresent([WorkspaceScript].self, forKey: .scripts)) ?? []
                }
            }
        }
        return await decodeRPCResult(
            method: "workspace.scripts.list",
            params: Params(projectId: projectId, workdir: workdir),
            as: FlexibleScripts.self,
            timeoutSeconds: 6.0
        )?.scripts ?? []
    }

    public func startWorkspaceScript(projectId: String, scriptId: String, command: String? = nil) async -> (ok: Bool, pid: Int, error: String?) {
        struct Params: Encodable, Sendable { let projectId: String; let scriptId: String; let command: String? }
        struct Res: Decodable { let ok: Bool?; let pid: Int?; let error: String? }
        switch await callRPCOutcome(method: "workspace.scripts.start", params: Params(projectId: projectId, scriptId: scriptId, command: command), as: Res.self, timeoutSeconds: 6.0) {
        case .success(let r):
            let ok = r.ok ?? true
            return (ok, r.pid ?? 0, ok ? nil : (r.error ?? L("脚本启动失败", "Failed to start script")))
        case .rpcError(let err, let r):
            return (false, r?.pid ?? 0, err)
        case .disconnected:
            return (false, 0, L("守护进程未连接", "Daemon disconnected"))
        }
    }

    public func stopWorkspaceScript(projectId: String, scriptId: String) async -> Bool {
        struct Params: Encodable, Sendable { let projectId: String; let scriptId: String }
        struct Res: Decodable { let ok: Bool?; let stopped: Bool? }
        switch await callRPCOutcome(method: "workspace.scripts.stop", params: Params(projectId: projectId, scriptId: scriptId), as: Res.self, timeoutSeconds: 6.0) {
        case .success(let r):
            return r.ok ?? r.stopped ?? true
        case .rpcError, .disconnected:
            return false
        }
    }

    public func fetchGitStatus(projectId: String, workdir: String? = nil) async -> GitStatusSummary? {
        struct Params: Encodable, Sendable { let projectId: String; let workdir: String? }
        return await decodeRPCResult(method: "git.status", params: Params(projectId: projectId, workdir: workdir), as: GitStatusSummary.self, timeoutSeconds: 8.0)
    }

    public func checkoutGitBranch(projectId: String, branch: String, create: Bool, workdir: String? = nil) async -> (ok: Bool, branch: String, error: String?) {
        struct Params: Encodable, Sendable { let projectId: String; let branch: String; let create: Bool; let workdir: String? }
        struct Res: Decodable { let ok: Bool?; let branch: String?; let error: String? }
        switch await callRPCOutcome(method: "git.checkout", params: Params(projectId: projectId, branch: branch, create: create, workdir: workdir), as: Res.self, timeoutSeconds: 10.0) {
        case .success(let r):
            let ok = r.ok ?? true
            return (ok, r.branch ?? branch, ok ? nil : (r.error ?? L("切换分支失败", "Failed to switch branch")))
        case .rpcError(let err, let r):
            return (false, r?.branch ?? branch, err)
        case .disconnected:
            return (false, branch, L("守护进程未连接", "Daemon disconnected"))
        }
    }

    public func commitGitChanges(projectId: String, message: String, push: Bool, workdir: String? = nil) async -> (ok: Bool, output: String, error: String?) {
        struct Params: Encodable, Sendable { let projectId: String; let message: String; let push: Bool; let workdir: String? }
        struct Res: Decodable { let ok: Bool?; let output: String?; let error: String? }
        switch await callRPCOutcome(method: "git.commit", params: Params(projectId: projectId, message: message, push: push, workdir: workdir), as: Res.self, timeoutSeconds: 20.0) {
        case .success(let r):
            let ok = r.ok ?? true
            return (ok, r.output ?? "", ok ? nil : (r.error ?? L("提交失败", "Commit failed")))
        case .rpcError(let err, let r):
            return (false, r?.output ?? "", err)
        case .disconnected:
            return (false, "", L("守护进程未连接", "Daemon disconnected"))
        }
    }

    public func listPullRequests(projectId: String) async -> [PullRequestSummary] {
        struct Params: Encodable, Sendable { let projectId: String }
        struct FlexiblePRs: Decodable {
            let pullRequests: [PullRequestSummary]
            enum CodingKeys: String, CodingKey { case pullRequests }
            init(from decoder: Decoder) throws {
                if let arr = try? decoder.singleValueContainer().decode([PullRequestSummary].self) {
                    pullRequests = arr
                } else {
                    let c = try decoder.container(keyedBy: CodingKeys.self)
                    pullRequests = (try? c.decodeIfPresent([PullRequestSummary].self, forKey: .pullRequests)) ?? []
                }
            }
        }
        return await decodeRPCResult(
            method: "git.pr.list",
            params: Params(projectId: projectId),
            as: FlexiblePRs.self,
            timeoutSeconds: 12.0
        )?.pullRequests ?? []
    }

    public func createPullRequest(projectId: String, title: String, body: String, base: String) async -> (ok: Bool, url: String, error: String?) {
        struct Params: Encodable, Sendable { let projectId: String; let title: String; let body: String; let base: String }
        struct Res: Decodable { let ok: Bool?; let url: String?; let error: String? }
        switch await callRPCOutcome(method: "git.pr.create", params: Params(projectId: projectId, title: title, body: body, base: base), as: Res.self, timeoutSeconds: 20.0) {
        case .success(let r):
            let ok = r.ok ?? true
            return (ok, r.url ?? "", ok ? nil : (r.error ?? L("创建 PR 失败", "Failed to create PR")))
        case .rpcError(let err, let r):
            return (false, r?.url ?? "", err)
        case .disconnected:
            return (false, "", L("守护进程未连接", "Daemon disconnected"))
        }
    }

    public func listIssues(projectId: String) async -> [IssueSummary] {
        struct Params: Encodable, Sendable { let projectId: String }
        struct FlexibleIssues: Decodable {
            let issues: [IssueSummary]
            enum CodingKeys: String, CodingKey { case issues }
            init(from decoder: Decoder) throws {
                if let arr = try? decoder.singleValueContainer().decode([IssueSummary].self) {
                    issues = arr
                } else {
                    let c = try decoder.container(keyedBy: CodingKeys.self)
                    issues = (try? c.decodeIfPresent([IssueSummary].self, forKey: .issues)) ?? []
                }
            }
        }
        return await decodeRPCResult(
            method: "git.issues.list",
            params: Params(projectId: projectId),
            as: FlexibleIssues.self,
            timeoutSeconds: 12.0
        )?.issues ?? []
    }

    public func mergeSubagentWorktree(subagentSessionId: String) async -> (ok: Bool, summary: String, error: String?) {
        struct Params: Encodable, Sendable { let sessionId: String; let subagentId: String }
        struct Res: Decodable { let ok: Bool?; let summary: String?; let output: String?; let error: String? }
        switch await callRPCOutcome(method: "session.mergeSubagent", params: Params(sessionId: subagentSessionId, subagentId: subagentSessionId), as: Res.self, timeoutSeconds: 15.0) {
        case .success(let r):
            let ok = r.ok ?? true
            return (ok, r.summary ?? r.output ?? "", ok ? nil : (r.error ?? L("合并失败", "Merge failed")))
        case .rpcError(let err, let r):
            return (false, r?.summary ?? r?.output ?? "", err)
        case .disconnected:
            return (false, "", L("守护进程未连接", "Daemon disconnected"))
        }
    }

    public func compactChatSession(sessionId: String) async -> (savedTokens: Int, summary: String)? {
        struct Params: Encodable, Sendable { let sessionId: String }
        struct Res: Decodable { let ok: Bool?; let savedTokens: Int?; let summary: String? }
        guard let r = await decodeRPCResult(method: "chat.compact", params: Params(sessionId: sessionId), as: Res.self, timeoutSeconds: 25.0) else { return nil }
        return (r.savedTokens ?? 0, r.summary ?? "")
    }

    public func generateStudioImage(prompt: String, style: String, ratio: String, providerName: String) async -> (localPath: String, downloadPath: String, providerUsed: String, error: String)? {
        struct Params: Encodable, Sendable { let prompt: String; let style: String; let ratio: String; let providerName: String }
        struct Res: Decodable { let ok: Bool?; let localPath: String?; let downloadPath: String?; let providerUsed: String?; let error: String? }
        switch await callRPCOutcome(method: "studio.generateImage", params: Params(prompt: prompt, style: style, ratio: ratio, providerName: providerName), as: Res.self, timeoutSeconds: 45.0) {
        case .success(let r):
            return (r.localPath ?? "", r.downloadPath ?? "", r.providerUsed ?? "", r.error ?? "")
        case .rpcError(let err, let r):
            return (r?.localPath ?? "", r?.downloadPath ?? "", r?.providerUsed ?? "", err)
        case .disconnected:
            return nil
        }
    }

    public func runQuickLLM(task: String, input: String, targetLang: String = "", providerName: String = "", modelName: String = "") async -> (text: String, providerUsed: String, error: String)? {
        struct Params: Encodable, Sendable { let task: String; let input: String; let targetLang: String; let providerName: String; let modelName: String }
        struct Res: Decodable { let ok: Bool?; let text: String?; let providerUsed: String?; let error: String? }
        switch await callRPCOutcome(method: "llm.quick", params: Params(task: task, input: input, targetLang: targetLang, providerName: providerName, modelName: modelName), as: Res.self, timeoutSeconds: 45.0) {
        case .success(let r):
            return (r.text ?? "", r.providerUsed ?? "", r.error ?? "")
        case .rpcError(let err, let r):
            return (r?.text ?? "", r?.providerUsed ?? "", err)
        case .disconnected:
            return nil
        }
    }

    public func executeHTTPProxy(method: String, url: String, headers: [String: String], body: String) async -> (status: Int, body: String, elapsedMs: Int64, error: String)? {
        struct Params: Encodable, Sendable { let method: String; let url: String; let headers: [String: String]; let body: String }
        enum FlexibleStatus: Decodable {
            case int(Int)
            case string(String)
            init(from decoder: Decoder) throws {
                let c = try decoder.singleValueContainer()
                if let i = try? c.decode(Int.self) { self = .int(i); return }
                if let s = try? c.decode(String.self) { self = .string(s); return }
                self = .int(0)
            }
            var code: Int? {
                switch self {
                case .int(let i): return i
                case .string(let s): return Int(s.split(separator: " ").first ?? "")
                }
            }
        }
        struct Res: Decodable { let ok: Bool?; let statusCode: Int?; let status: FlexibleStatus?; let body: String?; let elapsedMs: Int64?; let error: String? }
        switch await callRPCOutcome(method: "http.proxy", params: Params(method: method, url: url, headers: headers, body: body), as: Res.self, timeoutSeconds: 20.0) {
        case .success(let r):
            let code = r.statusCode ?? r.status?.code ?? 0
            return (code, r.body ?? "", r.elapsedMs ?? 0, r.error ?? "")
        case .rpcError(let err, let r):
            let code = r?.statusCode ?? r?.status?.code ?? 0
            return (code, r?.body ?? "", r?.elapsedMs ?? 0, err)
        case .disconnected:
            return nil
        }
    }

    func changeChatQueue(sessionId: String, promptId: String, promote: Bool) async -> Bool {
        struct Params: Encodable, Sendable { let sessionId: String; let promptId: String }
        struct Result: Decodable { let promoted: Bool?; let removed: Bool? }
        let outcome = await callRPCOutcome(
            method: promote ? "chat.queuePromoteSteer" : "chat.queueRemove",
            params: Params(sessionId: sessionId, promptId: promptId),
            as: Result.self,
            timeoutSeconds: 15
        )
        guard case .success(let result) = outcome else { return false }
        return (promote ? result.promoted : result.removed) == true
    }

    public func editResendChat(
        sessionId: String,
        userMessageId: String,
        newText: String,
        newUserMessageId: String,
        assistantMessageId: String,
        attachments: [ComposerAttachment] = []
    ) async -> Bool {
        struct Params: Encodable, Sendable {
            let sessionId: String
            let userMessageId: String
            let newText: String
            let newUserMessageId: String
            let assistantMessageId: String
            let attachments: [WireAttachment]
        }
        struct Result: Decodable { let assistantMessageId: String }
        let outcome = await callRPCOutcome(method: "chat.editResend", params: Params(
            sessionId: sessionId,
            userMessageId: userMessageId,
            newText: newText,
            newUserMessageId: newUserMessageId,
            assistantMessageId: assistantMessageId,
            attachments: attachments.map(WireAttachment.fromDomain)
        ), as: Result.self, timeoutSeconds: 15)
        guard case .success(let result) = outcome else { return false }
        return result.assistantMessageId == assistantMessageId
    }

    public func regenerateChat(sessionId: String, assistantMessageId: String) async -> (ok: Bool, error: String?) {
        struct Params: Encodable, Sendable {
            let sessionId: String
            let assistantMessageId: String
        }
        struct Res: Decodable { let assistantMessageId: String? }
        switch await callRPCOutcome(
            method: "chat.regenerate",
            params: Params(sessionId: sessionId, assistantMessageId: assistantMessageId),
            as: Res.self,
            timeoutSeconds: 15.0
        ) {
        case .success:
            return (true, nil)
        case .rpcError(let err, _):
            return (false, err)
        case .disconnected(let err):
            return (false, err)
        }
    }

    public func evalSandbox(language: String, code: String) async -> (output: String, elapsedMs: Int64, error: String)? {
        struct SandboxParams: Encodable { let language: String; let code: String }
        struct SandboxRes: Decodable { let output: String?; let elapsedMs: Int64?; let error: String? }
        switch await callRPCOutcome(method: "sandbox.eval", params: SandboxParams(language: language, code: code), as: SandboxRes.self, timeoutSeconds: 15.0) {
        case .success(let r):
            return (r.output ?? "", r.elapsedMs ?? 0, r.error ?? "")
        case .rpcError(let err, let r):
            return (r?.output ?? "", r?.elapsedMs ?? 0, err)
        case .disconnected:
            return nil
        }
    }
}

private final class MiloAttachmentUploadDelegate: NSObject, URLSessionDataDelegate, URLSessionTaskDelegate, @unchecked Sendable {
    private struct Entry {
        let totalBytes: Int64
        let onProgress: @Sendable (Int64, Int64) -> Void
        let onComplete: (Data, URLResponse?, Error?) -> Void
        var buffer: Data = Data()
    }

    private let lock = NSLock()
    private var entries: [Int: Entry] = [:]

    func register(
        taskID: Int,
        totalBytes: Int64,
        onProgress: @escaping @Sendable (Int64, Int64) -> Void,
        onComplete: @escaping (Data, URLResponse?, Error?) -> Void
    ) {
        lock.withLock {
            entries[taskID] = Entry(totalBytes: totalBytes, onProgress: onProgress, onComplete: onComplete)
        }
    }

    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        didSendBodyData bytesSent: Int64,
        totalBytesSent: Int64,
        totalBytesExpectedToSend: Int64
    ) {
        let cb: (@Sendable (Int64, Int64) -> Void, Int64)? = lock.withLock {
            guard let entry = entries[task.taskIdentifier] else { return nil }
            let expected = totalBytesExpectedToSend > 0 ? totalBytesExpectedToSend : entry.totalBytes
            return (entry.onProgress, expected)
        }
        if let (onProgress, expected) = cb {
            onProgress(totalBytesSent, expected)
        }
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        lock.withLock {
            entries[dataTask.taskIdentifier]?.buffer.append(data)
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        let entry: Entry? = lock.withLock {
            entries.removeValue(forKey: task.taskIdentifier)
        }
        entry?.onComplete(entry?.buffer ?? Data(), task.response, error)
    }
}

private final class MiloAttachmentDownloadDelegate: NSObject, URLSessionDownloadDelegate, URLSessionTaskDelegate, @unchecked Sendable {
    private struct Entry {
        let destinationURL: URL
        let onProgress: (@Sendable (Int64, Int64) -> Void)?
        let onComplete: (Int, Bool, Int64) -> Void
        var moved: Bool = false
        var finalBytes: Int64 = 0
        var statusCode: Int = 0
    }

    private let lock = NSLock()
    private var entries: [Int: Entry] = [:]

    func register(
        taskID: Int,
        destinationURL: URL,
        onProgress: (@Sendable (Int64, Int64) -> Void)?,
        onComplete: @escaping (Int, Bool, Int64) -> Void
    ) {
        lock.withLock {
            entries[taskID] = Entry(destinationURL: destinationURL, onProgress: onProgress, onComplete: onComplete)
        }
    }

    func urlSession(
        _ session: URLSession,
        downloadTask: URLSessionDownloadTask,
        didWriteData bytesWritten: Int64,
        totalBytesWritten: Int64,
        totalBytesExpectedToWrite: Int64
    ) {
        let cb: (@Sendable (Int64, Int64) -> Void)? = lock.withLock {
            entries[downloadTask.taskIdentifier]?.onProgress
        }
        let expected = totalBytesExpectedToWrite > 0 ? totalBytesExpectedToWrite : 0
        cb?(totalBytesWritten, expected)
    }

    func urlSession(
        _ session: URLSession,
        downloadTask: URLSessionDownloadTask,
        didFinishDownloadingTo location: URL
    ) {
        let statusCode = (downloadTask.response as? HTTPURLResponse)?.statusCode ?? 0
        let dest: URL? = lock.withLock {
            guard var entry = entries[downloadTask.taskIdentifier] else { return nil }
            entry.statusCode = statusCode
            entries[downloadTask.taskIdentifier] = entry
            return entry.destinationURL
        }
        guard let dest, (200..<300).contains(statusCode) else { return }
        let fm = FileManager.default
        try? fm.removeItem(at: dest)
        do {
            try fm.moveItem(at: location, to: dest)
            let sz = ((try? fm.attributesOfItem(atPath: dest.path))?[.size] as? NSNumber)?.int64Value ?? 0
            lock.withLock {
                if var entry = entries[downloadTask.taskIdentifier] {
                    entry.moved = true
                    entry.finalBytes = sz
                    entries[downloadTask.taskIdentifier] = entry
                }
            }
        } catch {
            // Best effort; didCompleteWithError will report moved == false
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        let entry: Entry? = lock.withLock {
            entries.removeValue(forKey: task.taskIdentifier)
        }
        guard let entry else { return }
        let status = entry.statusCode != 0 ? entry.statusCode : ((task.response as? HTTPURLResponse)?.statusCode ?? 0)
        if error != nil {
            entry.onComplete(status, false, 0)
        } else {
            entry.onComplete(status, entry.moved, entry.finalBytes)
        }
    }
}
