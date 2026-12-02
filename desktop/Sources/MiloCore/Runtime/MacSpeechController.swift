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
    private var recognitionRequest: SFSpeechAudioBufferRecognitionRequest?
    private var recognitionTask: SFSpeechRecognitionTask?
    private let synthesizer = AVSpeechSynthesizer()
    private var synthDelegateProxy: SynthDelegateProxy?
    private var activeUtteranceId: ObjectIdentifier?
    private var listenGeneration: UInt64 = 0
    private var onFinalTranscript: ((String) -> Void)?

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

        SFSpeechRecognizer.requestAuthorization { [weak self] auth in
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
        inputNode.removeTap(onBus: 0)
        let format = inputNode.outputFormat(forBus: 0)
        inputNode.installTap(onBus: 0, bufferSize: 1024, format: format) { buffer, _ in
            request.append(buffer)
        }
        engine.prepare()
        do {
            try engine.start()
        } catch {
            statusText = L("麦克风启动失败：\(error.localizedDescription)", "Failed to start microphone: \(error.localizedDescription)")
            isListening = false
            inputNode.removeTap(onBus: 0)
            return
        }

        self.audioEngine = engine
        self.recognitionRequest = request
        self.isListening = true
        self.statusText = L("正在聆听…", "Listening…")

        self.recognitionTask = recognizer.recognitionTask(with: request) { [weak self] result, err in
            Task { @MainActor [weak self] in
                guard let self, self.listenGeneration == gen else { return }
                if let result {
                    let text = result.bestTranscription.formattedString
                    self.lastTranscript = text
                    onPartial(text)
                    if result.isFinal {
                        self.stopListening()
                        onFinal(text)
                    }
                } else if let err {
                    let wasListening = self.isListening
                    self.cleanupAudioSession()
                    self.isListening = false
                    if wasListening {
                        self.statusText = L("语音识别中断：\(err.localizedDescription)", "Speech recognition interrupted: \(err.localizedDescription)")
                    }
                }
            }
        }
    }

    private func cleanupAudioSession() {
        audioEngine?.stop()
        audioEngine?.inputNode.removeTap(onBus: 0)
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
