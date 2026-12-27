@preconcurrency import AVFoundation
import Foundation
import Observation
@preconcurrency import Speech

/// Native macOS speech recognition & TTS controller for Voice Studio and dictation.
@MainActor
@Observable
public final class MacSpeechController {
    public private(set) var isListening: Bool = false
    public private(set) var isSpeaking: Bool = false
    public private(set) var statusText: String = L("待命就绪", "Ready")
    public private(set) var lastTranscript: String = ""

    private var audioEngine: AVAudioEngine?
    private var hasInstalledAudioTap: Bool = false
    private var audioConfigChangeObserver: NSObjectProtocol?
    private var recognitionRequest: SFSpeechAudioBufferRecognitionRequest?
    private var recognitionTask: SFSpeechRecognitionTask?
    private let synthesizer = AVSpeechSynthesizer()
    private var synthDelegateProxy: SynthDelegateProxy?
    private var activeUtteranceId: ObjectIdentifier?
    private var listenGeneration: UInt64 = 0
    private var onFinalTranscript: ((String) -> Void)?

    // MARK: - Nonisolated Bridges (Prevent Swift 6 @MainActor executor assertion crashes on TCC/CoreAudio/Speech threads)

    private nonisolated static func requestSpeechAuthorizationOffMain(
        _ onStatus: @escaping @Sendable (SFSpeechRecognizerAuthorizationStatus) -> Void
    ) {
        SFSpeechRecognizer.requestAuthorization { auth in
            onStatus(auth)
        }
    }

    private nonisolated static func installAudioTapOffMain(
        on inputNode: AVAudioInputNode,
        format: AVAudioFormat?,
        request: SFSpeechAudioBufferRecognitionRequest
    ) {
        inputNode.installTap(onBus: 0, bufferSize: 1024, format: format) { buffer, _ in
            guard buffer.frameLength > 0 else { return }
            request.append(buffer)
        }
    }

    private nonisolated static func startRecognitionTaskOffMain(
        recognizer: SFSpeechRecognizer,
        request: SFSpeechAudioBufferRecognitionRequest,
        onEvent: @escaping @Sendable (String?, Bool, String?) -> Void
    ) -> SFSpeechRecognitionTask {
        recognizer.recognitionTask(with: request) { result, err in
            if let result {
                onEvent(result.bestTranscription.formattedString, result.isFinal, nil)
            } else if let err {
                onEvent(nil, false, err.localizedDescription)
            }
        }
    }

    private final class SynthDelegateProxy: NSObject, AVSpeechSynthesizerDelegate, @unchecked Sendable {
        var onEnd: (@Sendable (ObjectIdentifier) -> Void)?

        func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didFinish utterance: AVSpeechUtterance) {
            onEnd?(ObjectIdentifier(utterance))
        }

        func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didCancel utterance: AVSpeechUtterance) {
            onEnd?(ObjectIdentifier(utterance))
        }
    }

    public init() {
        let proxy = SynthDelegateProxy()
        proxy.onEnd = { [weak self] uttId in
            Task { @MainActor [weak self] in
                guard let self, self.activeUtteranceId == uttId else { return }
                self.activeUtteranceId = nil
                self.isSpeaking = false
            }
        }
        self.synthDelegateProxy = proxy
        self.synthesizer.delegate = proxy
    }

    public func toggleListening(
        onPartial: @escaping @MainActor (String) -> Void,
        onFinal: @escaping @MainActor (String) -> Void
    ) {
        if isListening {
            stopListening()
            return
        }
        startListening(onPartial: onPartial, onFinal: onFinal)
    }

    public func startListening(
        onPartial: @escaping @MainActor (String) -> Void,
        onFinal: @escaping @MainActor (String) -> Void
    ) {
        // Guard against macOS TCC SIGABRT when run as an unbundled SwiftPM binary without Info.plist keys
        guard Bundle.main.object(forInfoDictionaryKey: "NSSpeechRecognitionUsageDescription") != nil,
              Bundle.main.object(forInfoDictionaryKey: "NSMicrophoneUsageDescription") != nil else {
            statusText = L("请通过 Milo.app 启动以启用系统麦克风与听写（或直接输入文字）", "Launch via Milo.app to enable microphone & dictation (or type directly)")
            isListening = false
            return
        }

        listenGeneration &+= 1
        let gen = listenGeneration
        self.onFinalTranscript = onFinal
        statusText = L("正在申请语音权限…", "Requesting speech permission…")

        Self.requestSpeechAuthorizationOffMain { [weak self] auth in
            Task { @MainActor [weak self] in
                guard let self, self.listenGeneration == gen else { return }
                guard auth == .authorized else {
                    self.statusText = L("未获得语音识别权限，请在系统设置 -> 隐私中允许 Milo", "Speech recognition not authorized. Enable Milo in System Settings -> Privacy.")
                    self.isListening = false
                    return
                }
                self.beginAudioCapture(generation: gen, onPartial: onPartial, onFinal: onFinal)
            }
        }
    }

    private func beginAudioCapture(
        generation gen: UInt64,
        onPartial: @escaping @MainActor (String) -> Void,
        onFinal: @escaping @MainActor (String) -> Void
    ) {
        cleanupAudioSession()
        guard listenGeneration == gen else { return }
        let speechLocale = Locale(identifier: MiloL10n.current.speechLocaleIdentifier)
        guard let recognizer = SFSpeechRecognizer(locale: speechLocale) ?? SFSpeechRecognizer(),
              recognizer.isAvailable else {
            statusText = L("当前系统语音识别引擎暂不可用", "System speech recognition is currently unavailable")
            isListening = false
            return
        }
        let engine = AVAudioEngine()
        let request = SFSpeechAudioBufferRecognitionRequest()
        request.shouldReportPartialResults = true
        let inputNode = engine.inputNode
        let hwFormat = inputNode.inputFormat(forBus: 0)
        let format = inputNode.outputFormat(forBus: 0)
        guard format.sampleRate > 0 && format.channelCount > 0,
              hwFormat.sampleRate > 0 && hwFormat.channelCount > 0 else {
            statusText = L("当前音频输入不可用，请检查系统麦克风设备", "Audio input unavailable — check system microphone")
            isListening = false
            return
        }
        // Pass nil format so AVAudioEngine uses the live hardware input bus format and never throws
        // an uncaught ObjC NSException on device sample-rate transitions.
        Self.installAudioTapOffMain(on: inputNode, format: nil, request: request)
        hasInstalledAudioTap = true
        engine.prepare()
        do {
            try engine.start()
        } catch {
            statusText = L("麦克风启动失败：\(error.localizedDescription)", "Failed to start microphone: \(error.localizedDescription)")
            isListening = false
            if hasInstalledAudioTap {
                inputNode.removeTap(onBus: 0)
                hasInstalledAudioTap = false
            }
            return
        }

        self.audioEngine = engine
        self.recognitionRequest = request
        self.isListening = true
        self.statusText = L("正在聆听…", "Listening…")
        self.audioConfigChangeObserver = NotificationCenter.default.addObserver(
            forName: .AVAudioEngineConfigurationChange,
            object: engine,
            queue: nil
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self, self.listenGeneration == gen, self.isListening else { return }
                self.stopListening(preservingStatus: L("音频输入设备已变更，请重新点击开始聆听", "Audio input device changed — tap to listen again"))
            }
        }

        self.recognitionTask = Self.startRecognitionTaskOffMain(recognizer: recognizer, request: request) { [weak self] transcript, isFinal, errMessage in
            Task { @MainActor [weak self] in
                guard let self, self.listenGeneration == gen else { return }
                if let text = transcript {
                    self.lastTranscript = text
                    onPartial(text)
                    if isFinal {
                        self.stopListening()
                        onFinal(text)
                    }
                } else if let errMessage {
                    let wasListening = self.isListening
                    self.cleanupAudioSession()
                    self.isListening = false
                    if wasListening {
                        self.statusText = L("语音识别中断：\(errMessage)", "Speech recognition interrupted: \(errMessage)")
                    }
                }
            }
        }
    }

    private func cleanupAudioSession() {
        if let obs = audioConfigChangeObserver {
            NotificationCenter.default.removeObserver(obs)
            audioConfigChangeObserver = nil
        }
        audioEngine?.stop()
        if hasInstalledAudioTap {
            audioEngine?.inputNode.removeTap(onBus: 0)
            hasInstalledAudioTap = false
        }
        recognitionRequest?.endAudio()
        recognitionTask?.cancel()
        audioEngine = nil
        recognitionRequest = nil
        recognitionTask = nil
    }

    public func stopListening(preservingStatus: String? = nil) {
        listenGeneration &+= 1
        cleanupAudioSession()
        let wasListening = isListening
        isListening = false
        if let preservingStatus {
            statusText = preservingStatus
        } else if wasListening || statusText == "正在申请语音权限…" || statusText == "Requesting speech permission…" {
            statusText = L("待命就绪", "Ready")
        }
    }

    public func speak(_ text: String) {
        let clean = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return }
        if synthesizer.isSpeaking {
            synthesizer.stopSpeaking(at: .immediate)
        }
        let utterance = AVSpeechUtterance(string: clean)
        utterance.voice = AVSpeechSynthesisVoice(language: clean.unicodeScalars.contains(where: { $0.value > 0x2E80 }) ? "zh-CN" : "en-US")
        utterance.rate = AVSpeechUtteranceDefaultSpeechRate
        activeUtteranceId = ObjectIdentifier(utterance)
        isSpeaking = true
        synthesizer.speak(utterance)
    }

    public func stopSpeaking() {
        activeUtteranceId = nil
        if synthesizer.isSpeaking {
            synthesizer.stopSpeaking(at: .immediate)
        }
        isSpeaking = false
    }
}
