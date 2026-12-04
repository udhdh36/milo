package com.nexusai.app.core

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Native Android speech-to-text (SpeechRecognizer) and text-to-speech (TextToSpeech) controller.
 */
class MiloSpeechController(context: Context) {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var listenGeneration: Long = 0L
    private var pendingDestroyRunnable: Runnable? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingSpeakText: String? = null
    private var pendingSpeakOnDone: (() -> Unit)? = null

    @Volatile
    var isListening: Boolean = false
        private set

    @Volatile
    var isSpeaking: Boolean = false
        private set

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun destroyRecognizerImmediate() {
        pendingDestroyRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingDestroyRunnable = null
        val old = recognizer
        recognizer = null
        isListening = false
        if (old != null) {
            runCatching { old.cancel() }
            runCatching { old.destroy() }
        }
    }

    fun startListening(
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onError: (String) -> Unit,
    ) {
        runOnMain {
            if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
                isListening = false
                onError(L("当前设备未启用系统语音识别服务", "System speech recognition is unavailable on this device"))
                return@runOnMain
            }
            // Clean up any previous recognizer synchronously BEFORE creating the new one.
            listenGeneration += 1L
            val activeGen = listenGeneration
            destroyRecognizerImmediate()

            val sr = runCatching { SpeechRecognizer.createSpeechRecognizer(appContext) }.getOrNull()
            if (sr == null) {
                isListening = false
                onError(L("无法初始化语音识别器", "Unable to initialize speech recognizer"))
                return@runOnMain
            }
            recognizer = sr
            isListening = true
            sr.setRecognitionListener(
                object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) = Unit
                    override fun onBeginningOfSpeech() = Unit
                    override fun onRmsChanged(rmsdB: Float) = Unit
                    override fun onBufferReceived(buffer: ByteArray?) = Unit
                    override fun onEndOfSpeech() {
                        if (activeGen == listenGeneration) {
                            isListening = false
                        }
                    }

                    override fun onError(error: Int) {
                        if (activeGen != listenGeneration) return
                        destroyRecognizerImmediate()
                        val msg = when (error) {
                            SpeechRecognizer.ERROR_AUDIO -> L("麦克风音频采集失败", "Microphone capture failed")
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> L("请授予麦克风录音权限", "Please grant microphone permission")
                            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> L("语音识别网络超时", "Speech recognition network timeout")
                            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> L("未检测到清晰语音输入", "No clear speech detected")
                            else -> L("语音识别失败 (code=$error)", "Speech recognition failed (code=$error)")
                        }
                        onError(msg)
                    }

                    override fun onResults(results: Bundle?) {
                        if (activeGen != listenGeneration) return
                        destroyRecognizerImmediate()
                        val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
                        if (text.isNotEmpty()) {
                            onFinal(text)
                        } else {
                            onError(L("未识别到有效语音内容", "No speech content recognized"))
                        }
                    }

                    override fun onPartialResults(partialResults: Bundle?) {
                        if (activeGen != listenGeneration) return
                        val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
                        if (text.isNotEmpty()) {
                            onPartial(text)
                        }
                    }

                    override fun onEvent(eventType: Int, params: Bundle?) = Unit
                },
            )
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, MiloL10n.current.speechLocaleTag)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            runCatching { sr.startListening(intent) }.onFailure { err ->
                destroyRecognizerImmediate()
                onError(L("语音启动失败：${err.message ?: "未知错误"}", "Failed to start voice input: ${err.message ?: "Unknown error"}"))
            }
        }
    }

    /**
     * Signals the recognizer to finish capturing audio and deliver final results via [onFinal] / [onError].
     * Does NOT destroy immediately so buffered trailing audio can be transcribed.
     */
    fun stopListening() {
        runOnMain {
            isListening = false
            val sr = recognizer ?: return@runOnMain
            val activeGen = listenGeneration
            runCatching { sr.stopListening() }
            pendingDestroyRunnable?.let { mainHandler.removeCallbacks(it) }
            val safety = Runnable {
                if (activeGen == listenGeneration && recognizer === sr) {
                    destroyRecognizerImmediate()
                }
            }
            pendingDestroyRunnable = safety
            mainHandler.postDelayed(safety, 3000L)
        }
    }

    /** Immediately cancels listening and destroys the recognizer without waiting for results. */
    fun cancelListening() {
        runOnMain {
            listenGeneration += 1L
            destroyRecognizerImmediate()
        }
    }

    fun cancel() = cancelListening()

    fun speak(text: String, onDone: (() -> Unit)? = null) {
        val clean = text.trim()
        if (clean.isEmpty()) {
            runOnMain { onDone?.invoke() }
            return
        }
        runOnMain {
            if (tts == null) {
                pendingSpeakText = clean
                pendingSpeakOnDone = onDone
                var createdEngine: TextToSpeech? = null
                createdEngine = TextToSpeech(appContext) { status ->
                    mainHandler.post {
                        if (tts !== createdEngine) {
                            runCatching { createdEngine?.shutdown() }
                            return@post
                        }
                        if (status == TextToSpeech.SUCCESS) {
                            ttsReady = true
                            val toSpeak = pendingSpeakText ?: clean
                            val cb = pendingSpeakOnDone
                            pendingSpeakText = null
                            pendingSpeakOnDone = null
                            doSpeak(toSpeak, cb)
                        } else {
                            // Reset tts = null so future speak() calls can retry initialization cleanly.
                            runCatching { tts?.shutdown() }
                            tts = null
                            ttsReady = false
                            isSpeaking = false
                            val cb = pendingSpeakOnDone
                            pendingSpeakText = null
                            pendingSpeakOnDone = null
                            cb?.invoke()
                        }
                    }
                }
                tts = createdEngine
            } else if (ttsReady) {
                doSpeak(clean, onDone)
            } else {
                // Still initializing — queue the latest utterance.
                pendingSpeakText = clean
                pendingSpeakOnDone = onDone
            }
        }
    }

    private fun doSpeak(text: String, onDone: (() -> Unit)?) {
        val engine = tts ?: run {
            isSpeaking = false
            mainHandler.post { onDone?.invoke() }
            return
        }
        val hasCjk = text.any { it.code > 0x2E80 }
        runCatching { engine.setLanguage(if (hasCjk) Locale.SIMPLIFIED_CHINESE else Locale.US) }
        val uttId = "milo_tts_${System.currentTimeMillis()}"
        engine.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    isSpeaking = true
                }

                override fun onDone(utteranceId: String?) {
                    isSpeaking = false
                    mainHandler.post { onDone?.invoke() }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    isSpeaking = false
                    mainHandler.post { onDone?.invoke() }
                }
            },
        )
        isSpeaking = true
        val rc = runCatching { engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, uttId) }.getOrDefault(TextToSpeech.ERROR)
        if (rc == TextToSpeech.ERROR) {
            isSpeaking = false
            mainHandler.post { onDone?.invoke() }
        }
    }

    fun stopSpeaking() {
        runOnMain {
            isSpeaking = false
            pendingSpeakText = null
            pendingSpeakOnDone = null
            runCatching { tts?.stop() }
        }
    }

    fun release() {
        runOnMain {
            listenGeneration += 1L
            destroyRecognizerImmediate()
            isSpeaking = false
            pendingSpeakText = null
            pendingSpeakOnDone = null
            runCatching { tts?.stop() }
            runCatching { tts?.shutdown() }
            tts = null
            ttsReady = false
        }
    }
}
