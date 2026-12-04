package com.example.core.platform.speech

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.util.Log
import com.shivapeddi.simpbook.core.domain.model.AppLanguage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

private const val TAG = "AndroidSpeechService"

sealed interface SpeechListenState {
    data object Idle : SpeechListenState
    data class Listening(val partialText: String, val language: AppLanguage) : SpeechListenState
    data class Completed(val finalText: String, val language: AppLanguage) : SpeechListenState
    data class Error(val reason: String) : SpeechListenState
}

interface SpeechController {
    val listenState: StateFlow<SpeechListenState>
    fun setTtsLanguage(language: AppLanguage)
    fun speakConfirmation(message: String, language: AppLanguage, enabled: Boolean = true)
    fun startListening(language: AppLanguage)
    fun stopListening()
    fun resetState()
    fun shutdown()
}

/**
 * Platform-specific Speech-to-Text (`SpeechRecognizer`) and Text-to-Speech (`TextToSpeech`)
 * engine supporting English (`en-IN`), Hindi (`hi-IN`), and Telugu (`te-IN`).
 *
 * Gracefully checks device recognition availability and never falsely claims offline speech
 * support on devices where the speech service is absent.
 */
class AndroidSpeechService(private val context: Context) : SpeechController {

    private var speechRecognizer: SpeechRecognizer? = null
    private var textToSpeech: TextToSpeech? = null
    @Volatile
    private var isTtsReady = false
    @Volatile
    private var isShutdown = false
    private var currentListenLanguage: AppLanguage = AppLanguage.ENGLISH

    private val _listenState = MutableStateFlow<SpeechListenState>(SpeechListenState.Idle)
    override val listenState: StateFlow<SpeechListenState> = _listenState.asStateFlow()

    val isSpeechRecognitionAvailable: Boolean
        get() = try {
            SpeechRecognizer.isRecognitionAvailable(context)
        } catch (e: Exception) {
            false
        }

    init {
        initTextToSpeech()
    }

    private fun initTextToSpeech() {
        try {
            var createdTts: TextToSpeech? = null
            createdTts = TextToSpeech(context.applicationContext) { status ->
                if (isShutdown) {
                    isTtsReady = false
                    try {
                        createdTts?.stop()
                        createdTts?.shutdown()
                    } catch (e: Exception) {
                        Log.w(TAG, "Error shutting down late-initialized TextToSpeech", e)
                    }
                    return@TextToSpeech
                }
                isTtsReady = (status == TextToSpeech.SUCCESS)
                if (isTtsReady) {
                    setTtsLanguage(AppLanguage.ENGLISH)
                }
            }
            textToSpeech = createdTts
        } catch (e: Exception) {
            Log.w(TAG, "TextToSpeech initialization failed on this device", e)
            isTtsReady = false
        }
    }

    override fun setTtsLanguage(language: AppLanguage) {
        if (isShutdown || !isTtsReady) return
        try {
            val locale = Locale.forLanguageTag(language.bcp47Tag)
            textToSpeech?.language = locale
        } catch (e: Exception) {
            Log.w(TAG, "Failed to set TTS locale for ${language.bcp47Tag}", e)
        }
    }

    override fun speakConfirmation(message: String, language: AppLanguage, enabled: Boolean) {
        if (isShutdown || !enabled || !isTtsReady || message.isBlank()) return
        try {
            setTtsLanguage(language)
            textToSpeech?.speak(
                message,
                TextToSpeech.QUEUE_FLUSH,
                null,
                "simpbook_tts_${System.currentTimeMillis()}"
            )
        } catch (e: Exception) {
            Log.w(TAG, "TTS speak failed", e)
        }
    }

    override fun startListening(language: AppLanguage) {
        if (isShutdown) return
        currentListenLanguage = language
        if (!isSpeechRecognitionAvailable) {
            _listenState.value = SpeechListenState.Error(
                "Native voice recognition service is not installed on this device/emulator. " +
                    "Use the quick voice command chips or type your voice command below."
            )
            return
        }

        try {
            stopListeningInternal()
            val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
            speechRecognizer = recognizer

            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    _listenState.value = SpeechListenState.Listening("", currentListenLanguage)
                }

                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}

                override fun onError(error: Int) {
                    val msg = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH -> "Could not hear a clear command. Try speaking again or tap a sample voice phrase."
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected. Tap the mic and speak clearly."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is required for voice commands."
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                            "Network speech engine unavailable. Offline rule parser is ready—tap a phrase or type below."
                        else -> "Voice recognition unavailable in emulator (Code $error). Use the voice command bar below."
                    }
                    _listenState.value = SpeechListenState.Error(msg)
                }

                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val best = matches?.firstOrNull()?.trim().orEmpty()
                    if (best.isNotEmpty()) {
                        _listenState.value = SpeechListenState.Completed(best, currentListenLanguage)
                    } else {
                        _listenState.value = SpeechListenState.Error("No words recognized. Please try again.")
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (partial.isNotEmpty()) {
                        _listenState.value = SpeechListenState.Listening(partial, currentListenLanguage)
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, language.bcp47Tag)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, language.bcp47Tag)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            }
            _listenState.value = SpeechListenState.Listening("", language)
            recognizer.startListening(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start SpeechRecognizer", e)
            _listenState.value = SpeechListenState.Error(
                "Could not start microphone recognizer: ${e.localizedMessage ?: "Unknown error"}"
            )
        }
    }

    override fun stopListening() {
        stopListeningInternal()
        if (_listenState.value is SpeechListenState.Listening) {
            _listenState.value = SpeechListenState.Idle
        }
    }

    override fun resetState() {
        _listenState.value = SpeechListenState.Idle
    }

    private fun stopListeningInternal() {
        try {
            speechRecognizer?.stopListening()
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (e: Exception) {
            Log.w(TAG, "Error cleaning up SpeechRecognizer", e)
        } finally {
            speechRecognizer = null
        }
    }

    override fun shutdown() {
        isShutdown = true
        isTtsReady = false
        stopListeningInternal()
        try {
            textToSpeech?.stop()
            textToSpeech?.shutdown()
        } catch (e: Exception) {
            Log.w(TAG, "Error shutting down TextToSpeech", e)
        } finally {
            textToSpeech = null
            _listenState.value = SpeechListenState.Idle
        }
    }
}
