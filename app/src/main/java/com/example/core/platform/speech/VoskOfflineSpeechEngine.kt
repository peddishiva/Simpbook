package com.example.core.platform.speech

import android.util.Log
import com.shivapeddi.simpbook.core.domain.model.AppLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.io.File
import java.io.IOException

private const val TAG = "VoskOfflineSpeechEngine"
private const val VOSK_SAMPLE_RATE = 16000.0f

/**
 * Abstraction for on-device offline speech recognition so [AndroidSpeechService] can route
 * offline sessions deterministically and remain unit-testable without physical microphone hardware.
 */
interface OfflineSpeechRecognizerEngine {
    fun startListening(
        language: AppLanguage,
        modelDir: File,
        onReady: () -> Unit,
        onPartial: (String) -> Unit,
        onFinalResult: (String) -> Unit,
        onError: (String, SpeechErrorKind) -> Unit
    )

    fun stopListening()
    fun evictCachedModel(language: AppLanguage) {}
    fun shutdown()
}

/**
 * Production Vosk on-device speech recognition engine.
 * Runs 100% locally via `AudioRecord` + native Kaldi/Vosk models stored in app-private storage,
 * requiring zero internet access and working reliably in Airplane Mode.
 */
class VoskOfflineSpeechEngine : OfflineSpeechRecognizerEngine {

    companion object {
        fun parseVoskJsonField(rawJson: String?, fieldName: String): String {
            if (rawJson.isNullOrBlank()) return ""
            return try {
                JSONObject(rawJson).optString(fieldName, "").trim()
            } catch (_: Exception) {
                ""
            }
        }
    }

    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()

    private var activeLoadJob: Job? = null
    private var speechService: SpeechService? = null
    private var recognizer: Recognizer? = null
    private var cachedModelPath: String? = null
    private var cachedLanguage: AppLanguage? = null
    private var cachedModel: Model? = null
    @Volatile
    private var isShutdown = false
    @Volatile
    private var deliveredFinalForSession = false

    override fun startListening(
        language: AppLanguage,
        modelDir: File,
        onReady: () -> Unit,
        onPartial: (String) -> Unit,
        onFinalResult: (String) -> Unit,
        onError: (String, SpeechErrorKind) -> Unit
    ) {
        if (isShutdown) return
        stopListening()
        deliveredFinalForSession = false

        activeLoadJob = engineScope.launch {
            try {
                val model = loadOrReuseModel(language, modelDir)
                if (isShutdown) return@launch

                val newRecognizer = Recognizer(model, VOSK_SAMPLE_RATE)
                val newService = SpeechService(newRecognizer, VOSK_SAMPLE_RATE)

                synchronized(lock) {
                    if (isShutdown) {
                        runCatching { newService.shutdown() }
                        runCatching { newRecognizer.close() }
                        return@launch
                    }
                    recognizer = newRecognizer
                    speechService = newService
                }

                val listener = object : RecognitionListener {
                    override fun onPartialResult(hypothesis: String?) {
                        if (deliveredFinalForSession) return
                        val partial = parseVoskJsonField(hypothesis, "partial")
                        if (partial.isNotEmpty()) {
                            onPartial(partial)
                        }
                    }

                    override fun onResult(hypothesis: String?) {
                        if (deliveredFinalForSession) return
                        val text = parseVoskJsonField(hypothesis, "text")
                        if (text.isNotEmpty()) {
                            deliveredFinalForSession = true
                            stopServiceOnly()
                            onFinalResult(text)
                        }
                    }

                    override fun onFinalResult(hypothesis: String?) {
                        if (deliveredFinalForSession) return
                        val text = parseVoskJsonField(hypothesis, "text")
                        deliveredFinalForSession = true
                        stopServiceOnly()
                        if (text.isNotEmpty()) {
                            onFinalResult(text)
                        } else {
                            onError(
                                "Could not hear a clear command. Try speaking again, or type your command below.",
                                SpeechErrorKind.NO_MATCH
                            )
                        }
                    }

                    override fun onError(exception: Exception?) {
                        if (deliveredFinalForSession) return
                        deliveredFinalForSession = true
                        stopServiceOnly()
                        Log.e(TAG, "Vosk offline recognition error", exception)
                        onError(
                            "Offline voice recognition could not start microphone input. Try again or type your command below.",
                            SpeechErrorKind.AUDIO_OR_BUSY
                        )
                    }

                    override fun onTimeout() {
                        if (deliveredFinalForSession) return
                        deliveredFinalForSession = true
                        stopServiceOnly()
                        onError(
                            "No speech detected. Tap Speak and try again, or type your command below.",
                            SpeechErrorKind.SPEECH_TIMEOUT
                        )
                    }
                }

                onReady()
                val started = newService.startListening(listener, 10_000)
                if (!started) {
                    stopServiceOnly()
                    onError(
                        "Microphone is busy. Please try again or type your command below.",
                        SpeechErrorKind.AUDIO_OR_BUSY
                    )
                }
            } catch (e: IOException) {
                Log.e(TAG, "Failed to load Vosk offline model at ${modelDir.absolutePath}", e)
                onError(
                    "Offline voice pack could not be loaded. Try redownloading it in Settings.",
                    SpeechErrorKind.LANGUAGE_UNAVAILABLE
                )
            } catch (e: Exception) {
                Log.e(TAG, "Unexpected error starting Vosk offline recognition", e)
                onError(
                    "Offline voice recognition could not start. Use the offline command bar below.",
                    SpeechErrorKind.AUDIO_OR_BUSY
                )
            }
        }
    }

    private fun loadOrReuseModel(language: AppLanguage, modelDir: File): Model {
        synchronized(lock) {
            val existing = cachedModel
            if (existing != null && cachedModelPath == modelDir.absolutePath) {
                return existing
            }
            runCatching { existing?.close() }
            cachedModel = null
            cachedModelPath = null
            cachedLanguage = null
        }

        val created = Model(modelDir.absolutePath)
        synchronized(lock) {
            if (isShutdown) {
                runCatching { created.close() }
                throw IllegalStateException("Engine shut down while loading model.")
            }
            cachedModel = created
            cachedModelPath = modelDir.absolutePath
            cachedLanguage = language
        }
        return created
    }

    override fun stopListening() {
        activeLoadJob?.cancel()
        activeLoadJob = null
        stopServiceOnly()
    }

    private fun stopServiceOnly() {
        synchronized(lock) {
            runCatching { speechService?.stop() }
            runCatching { speechService?.shutdown() }
            speechService = null
            runCatching { recognizer?.close() }
            recognizer = null
        }
    }

    override fun evictCachedModel(language: AppLanguage) {
        synchronized(lock) {
            if (cachedLanguage == language) {
                stopServiceOnly()
                runCatching { cachedModel?.close() }
                cachedModel = null
                cachedModelPath = null
                cachedLanguage = null
            }
        }
    }

    override fun shutdown() {
        isShutdown = true
        stopListening()
        synchronized(lock) {
            runCatching { cachedModel?.close() }
            cachedModel = null
            cachedModelPath = null
            cachedLanguage = null
        }
        engineScope.cancel()
    }
}
