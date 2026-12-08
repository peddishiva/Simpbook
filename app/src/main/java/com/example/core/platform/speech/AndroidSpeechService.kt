package com.example.core.platform.speech

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.util.Log
import com.shivapeddi.simpbook.core.domain.model.AppLanguage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "AndroidSpeechService"
private const val DEFAULT_ON_DEVICE_PROBE_TIMEOUT_MS = 3_000L

enum class SpeechErrorKind {
    OFFLINE_OR_SERVICE_UNAVAILABLE,
    PERMISSION_DENIED,
    LANGUAGE_UNAVAILABLE,
    NO_MATCH,
    SPEECH_TIMEOUT,
    SERVICE_UNAVAILABLE,
    AUDIO_OR_BUSY,
    UNKNOWN
}

sealed interface SpeechListenState {
    data object Idle : SpeechListenState
    data class Listening(
        val partialText: String,
        val language: AppLanguage,
        val isOfflineEngine: Boolean = false
    ) : SpeechListenState

    data class Completed(
        val finalText: String,
        val language: AppLanguage,
        val isOfflineEngine: Boolean = false
    ) : SpeechListenState

    data class Error(
        val reason: String,
        val kind: SpeechErrorKind = SpeechErrorKind.UNKNOWN,
        val errorCode: Int? = null
    ) : SpeechListenState
}

interface SpeechController {
    val listenState: StateFlow<SpeechListenState>
    val offlinePackStates: StateFlow<Map<AppLanguage, OfflineVoicePackInfo>>
        get() = MutableStateFlow(emptyMap())

    fun setTtsLanguage(language: AppLanguage)
    fun speakConfirmation(message: String, language: AppLanguage, enabled: Boolean = true)
    fun startListening(language: AppLanguage)
    fun stopListening()
    fun resetState()
    fun shutdown()

    suspend fun downloadOfflineVoicePack(language: AppLanguage): Result<Unit> =
        Result.failure(UnsupportedOperationException("Offline voice packs are not supported."))

    suspend fun deleteOfflineVoicePack(language: AppLanguage): Result<Unit> =
        Result.failure(UnsupportedOperationException("Offline voice packs are not supported."))
}

/**
 * Platform-specific Speech-to-Text and Text-to-Speech engine supporting English (`en-IN`),
 * Hindi (`hi-IN`), and Telugu (`te-IN`).
 *
 * Offline-First Routing Strategy:
 * 1. When offline and a downloaded Vosk language pack exists for the selected language, runs
 *    100% locally via [VoskOfflineSpeechEngine] (works reliably in Airplane Mode).
 * 2. When offline without a Vosk pack, on Android 13+ checks `SpeechRecognizer.checkRecognitionSupport`
 *    for an installed system on-device language pack before invoking `createOnDeviceSpeechRecognizer`.
 * 3. Never silently falls back to cloud/internet-dependent `SpeechRecognizer` when offline; if no
 *    offline pack is available, prompts the shopkeeper in their selected language to download the
 *    one-time offline pack in Settings while keeping the offline command bar ready.
 */
class AndroidSpeechService(
    private val context: Context,
    private val modelManager: OfflineSpeechModelManager = OfflineSpeechModelManager(context.applicationContext),
    private val offlineEngine: OfflineSpeechRecognizerEngine = VoskOfflineSpeechEngine(),
    private val connectivityChecker: () -> Boolean = { checkNetworkConnected(context) },
    private val systemOnDeviceAvailabilityChecker: () -> Boolean = {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && try {
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        } catch (_: Exception) {
            false
        }
    },
    private val onDeviceProbeTimeoutMs: Long = DEFAULT_ON_DEVICE_PROBE_TIMEOUT_MS,
    private val mainHandler: Handler = Handler(Looper.getMainLooper()),
    private val onDeviceSupportProbe: ((Intent, RecognitionSupportCallback) -> (() -> Unit))? = null
) : SpeechController {

    companion object {
        fun checkNetworkConnected(context: Context): Boolean = try {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE)
                as? ConnectivityManager ?: return false
            val activeNetwork = cm.activeNetwork ?: return false
            val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return false
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            false
        }

        fun localizedDownloadPackPrompt(language: AppLanguage): String = when (language) {
            AppLanguage.ENGLISH ->
                "Offline voice pack for English is not downloaded yet. Open Settings -> Offline Voice Packs to download once (36 MB), or type your command below."
            AppLanguage.HINDI ->
                "हिंदी का ऑफलाइन वॉइस पैक डाउनलोड नहीं है। सेटिंग्स -> ऑफलाइन वॉइस पैक से एक बार डाउनलोड करें (42 MB), या नीचे टाइप करें।"
            AppLanguage.TELUGU ->
                "తెలుగు ఆఫ్‌లైన్ వాయిస్ ప్యాక్ ఇంకా డౌన్‌లోడ్ కాలేదు. సెట్టింగ్స్ -> ఆఫ్‌లైన్ వాయిస్ ప్యాక్స్‌లో ఒక్కసారి డౌన్‌లోడ్ చేయండి (58 MB), లేదా క్రింద టైప్ చేయండి."
        }

        /**
         * Classifies Android [SpeechRecognizer] error codes into deterministic domain categories
         * with device-neutral fallback guidance.
         */
        fun classifySpeechError(
            error: Int,
            isOffline: Boolean = false
        ): Pair<SpeechErrorKind, String> = when (error) {
            SpeechRecognizer.ERROR_NO_MATCH -> SpeechErrorKind.NO_MATCH to
                "Could not hear a clear command. Try speaking again, or type your command below."

            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> SpeechErrorKind.SPEECH_TIMEOUT to
                "No speech detected. Tap Speak and try again, or type your command below."

            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> SpeechErrorKind.PERMISSION_DENIED to
                "Microphone permission is required for voice commands."

            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
            SpeechRecognizer.ERROR_SERVER,
            SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> SpeechErrorKind.OFFLINE_OR_SERVICE_UNAVAILABLE to
                "Online speech service is unavailable. Download the Offline Voice Pack in Settings for Airplane Mode voice, or type your command below."

            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> SpeechErrorKind.LANGUAGE_UNAVAILABLE to
                "Offline speech pack for this language is not installed. Download it in Settings -> Offline Voice Packs, or type your command below."

            SpeechRecognizer.ERROR_AUDIO,
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
            SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> SpeechErrorKind.AUDIO_OR_BUSY to
                "Microphone or speech service is currently busy. Try again shortly, or type your command below."

            SpeechRecognizer.ERROR_CLIENT -> {
                if (isOffline) {
                    SpeechErrorKind.OFFLINE_OR_SERVICE_UNAVAILABLE to
                        "Live speech recognition is unavailable while offline. Download an Offline Voice Pack in Settings or type below."
                } else {
                    SpeechErrorKind.SERVICE_UNAVAILABLE to
                        "Speech recognition stopped unexpectedly. Try again or type your command below."
                }
            }

            else -> {
                if (isOffline) {
                    SpeechErrorKind.OFFLINE_OR_SERVICE_UNAVAILABLE to
                        "Live speech recognition is unavailable while offline (Code $error). " +
                        "Download an Offline Voice Pack in Settings or use the command bar below."
                } else {
                    SpeechErrorKind.UNKNOWN to
                        "Voice recognition could not complete (Code $error). Use the command bar below."
                }
            }
        }
    }

    private var speechRecognizer: SpeechRecognizer? = null
    private var textToSpeech: TextToSpeech? = null
    private var activeProbeCancel: (() -> Unit)? = null
    private var activeProbeTimeoutRunnable: Runnable? = null
    @Volatile
    private var isTtsReady = false
    @Volatile
    private var isShutdown = false
    private var currentListenLanguage: AppLanguage = AppLanguage.ENGLISH

    private val _listenState = MutableStateFlow<SpeechListenState>(SpeechListenState.Idle)
    override val listenState: StateFlow<SpeechListenState> = _listenState.asStateFlow()

    override val offlinePackStates: StateFlow<Map<AppLanguage, OfflineVoicePackInfo>>
        get() = modelManager.packStates

    val isSpeechRecognitionAvailable: Boolean
        get() = try {
            SpeechRecognizer.isRecognitionAvailable(context)
        } catch (_: Exception) {
            false
        }

    private val isOnDeviceRecognitionAvailable: Boolean
        get() = systemOnDeviceAvailabilityChecker()

    private fun isDeviceOffline(): Boolean = !connectivityChecker()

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

    override suspend fun downloadOfflineVoicePack(language: AppLanguage): Result<Unit> {
        return modelManager.downloadModelPack(language).map {}
    }

    override suspend fun deleteOfflineVoicePack(language: AppLanguage): Result<Unit> {
        offlineEngine.evictCachedModel(language)
        return modelManager.deleteModelPack(language)
    }

    override fun startListening(language: AppLanguage) {
        if (isShutdown) return
        currentListenLanguage = language
        stopListeningInternal()

        val offlineNow = isDeviceOffline()
        val installedVoskDir = modelManager.getInstalledModelDir(language)

        // 1. Offline mode: NEVER fall back to cloud/internet-dependent SpeechRecognizer.
        if (offlineNow) {
            if (installedVoskDir != null) {
                startVoskOfflineListening(language, installedVoskDir)
                return
            }

            // Optional check on Android 13+: use system on-device recognizer ONLY if the language
            // pack is genuinely installed on the device.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && isOnDeviceRecognitionAvailable) {
                checkSystemOnDevicePackAndStart(language)
                return
            }

            _listenState.value = SpeechListenState.Error(
                reason = localizedDownloadPackPrompt(language),
                kind = SpeechErrorKind.LANGUAGE_UNAVAILABLE,
                errorCode = null
            )
            return
        }

        // 2. Online mode: prefer native SpeechRecognizer if available; fall back to installed
        // Vosk model if native recognizer is unavailable or drops network mid-utterance.
        if (!isSpeechRecognitionAvailable) {
            if (installedVoskDir != null) {
                startVoskOfflineListening(language, installedVoskDir)
                return
            }
            _listenState.value = SpeechListenState.Error(
                reason = localizedDownloadPackPrompt(language),
                kind = SpeechErrorKind.SERVICE_UNAVAILABLE,
                errorCode = null
            )
            return
        }

        startAndroidSpeechRecognizer(
            language = language,
            useOnDeviceOffline = false,
            fallbackVoskDir = installedVoskDir
        )
    }

    private fun startVoskOfflineListening(language: AppLanguage, modelDir: java.io.File) {
        _listenState.value = SpeechListenState.Listening(
            partialText = "",
            language = language,
            isOfflineEngine = true
        )
        offlineEngine.startListening(
            language = language,
            modelDir = modelDir,
            onReady = {
                if (!isShutdown) {
                    _listenState.value = SpeechListenState.Listening(
                        partialText = "",
                        language = language,
                        isOfflineEngine = true
                    )
                }
            },
            onPartial = { partial ->
                if (!isShutdown) {
                    _listenState.value = SpeechListenState.Listening(
                        partialText = partial,
                        language = language,
                        isOfflineEngine = true
                    )
                }
            },
            onFinalResult = { finalText ->
                if (!isShutdown) {
                    _listenState.value = SpeechListenState.Completed(
                        finalText = finalText,
                        language = language,
                        isOfflineEngine = true
                    )
                }
            },
            onError = { reason, kind ->
                if (!isShutdown) {
                    _listenState.value = SpeechListenState.Error(
                        reason = reason,
                        kind = kind,
                        errorCode = null
                    )
                }
            }
        )
    }

    private fun cancelPendingSystemProbe() {
        activeProbeTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        activeProbeTimeoutRunnable = null
        val cancelAction = activeProbeCancel
        activeProbeCancel = null
        if (cancelAction != null) {
            runCatching { cancelAction() }
        }
    }

    private fun checkSystemOnDevicePackAndStart(language: AppLanguage) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            _listenState.value = SpeechListenState.Error(
                reason = localizedDownloadPackPrompt(language),
                kind = SpeechErrorKind.LANGUAGE_UNAVAILABLE
            )
            return
        }
        cancelPendingSystemProbe()
        val completed = AtomicBoolean(false)
        var destroyProbe: (() -> Unit)? = null

        val cleanupProbe: () -> Unit = {
            activeProbeTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
            activeProbeTimeoutRunnable = null
            activeProbeCancel = null
            destroyProbe?.let { runCatching { it() } }
            destroyProbe = null
        }

        val timeoutRunnable = Runnable {
            if (!completed.compareAndSet(false, true)) return@Runnable
            cleanupProbe()
            if (isShutdown) return@Runnable
            Log.w(TAG, "System on-device recognition support probe timed out after ${onDeviceProbeTimeoutMs}ms")
            _listenState.value = SpeechListenState.Error(
                reason = localizedDownloadPackPrompt(language),
                kind = SpeechErrorKind.LANGUAGE_UNAVAILABLE,
                errorCode = null
            )
        }

        activeProbeTimeoutRunnable = timeoutRunnable
        activeProbeCancel = {
            if (completed.compareAndSet(false, true)) {
                destroyProbe?.let { runCatching { it() } }
                destroyProbe = null
            }
        }

        val callback = object : RecognitionSupportCallback {
            override fun onSupportResult(recognitionSupport: RecognitionSupport) {
                if (!completed.compareAndSet(false, true)) return
                cleanupProbe()
                if (isShutdown) return
                val installed = recognitionSupport.installedOnDeviceLanguages
                val targetPrefix = language.code.lowercase()
                val hasPack = installed.any { tag ->
                    tag.equals(language.bcp47Tag, ignoreCase = true) ||
                        tag.lowercase().startsWith("$targetPrefix-") ||
                        tag.equals(targetPrefix, ignoreCase = true)
                }
                if (hasPack) {
                    startAndroidSpeechRecognizer(
                        language = language,
                        useOnDeviceOffline = true,
                        fallbackVoskDir = null
                    )
                } else {
                    _listenState.value = SpeechListenState.Error(
                        reason = localizedDownloadPackPrompt(language),
                        kind = SpeechErrorKind.LANGUAGE_UNAVAILABLE
                    )
                }
            }

            override fun onError(error: Int) {
                if (!completed.compareAndSet(false, true)) return
                cleanupProbe()
                if (isShutdown) return
                _listenState.value = SpeechListenState.Error(
                    reason = localizedDownloadPackPrompt(language),
                    kind = SpeechErrorKind.LANGUAGE_UNAVAILABLE,
                    errorCode = error
                )
            }
        }

        try {
            val intent = buildRecognitionIntent(language, preferOffline = true)
            mainHandler.postDelayed(timeoutRunnable, onDeviceProbeTimeoutMs.coerceAtLeast(1L))
            val customProbe = onDeviceSupportProbe
            if (customProbe != null) {
                destroyProbe = customProbe(intent, callback)
            } else {
                val probeRecognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                destroyProbe = { probeRecognizer.destroy() }
                probeRecognizer.checkRecognitionSupport(
                    intent,
                    context.mainExecutor,
                    callback
                )
            }
        } catch (e: Exception) {
            if (completed.compareAndSet(false, true)) {
                cleanupProbe()
            }
            Log.w(TAG, "System on-device recognition support check failed", e)
            if (!isShutdown) {
                _listenState.value = SpeechListenState.Error(
                    reason = localizedDownloadPackPrompt(language),
                    kind = SpeechErrorKind.LANGUAGE_UNAVAILABLE
                )
            }
        }
    }

    private fun startAndroidSpeechRecognizer(
        language: AppLanguage,
        useOnDeviceOffline: Boolean,
        fallbackVoskDir: java.io.File?
    ) {
        try {
            val recognizer = if (useOnDeviceOffline && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            } else {
                SpeechRecognizer.createSpeechRecognizer(context)
            }
            speechRecognizer = recognizer

            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    _listenState.value = SpeechListenState.Listening(
                        partialText = "",
                        language = currentListenLanguage,
                        isOfflineEngine = useOnDeviceOffline
                    )
                }

                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}

                override fun onError(error: Int) {
                    val offlineNow = useOnDeviceOffline || isDeviceOffline()
                    val isNetworkOrServerError = error == SpeechRecognizer.ERROR_NETWORK ||
                        error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT ||
                        error == SpeechRecognizer.ERROR_SERVER ||
                        error == SpeechRecognizer.ERROR_SERVER_DISCONNECTED
                    if (isNetworkOrServerError && fallbackVoskDir != null && !isShutdown) {
                        stopAndroidRecognizerOnly()
                        startVoskOfflineListening(currentListenLanguage, fallbackVoskDir)
                        return
                    }
                    val (kind, msg) = classifySpeechError(
                        error = error,
                        isOffline = offlineNow
                    )
                    _listenState.value = SpeechListenState.Error(
                        reason = if (offlineNow && kind == SpeechErrorKind.LANGUAGE_UNAVAILABLE) {
                            localizedDownloadPackPrompt(currentListenLanguage)
                        } else {
                            msg
                        },
                        kind = kind,
                        errorCode = error
                    )
                }

                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val best = matches?.firstOrNull()?.trim().orEmpty()
                    if (best.isNotEmpty()) {
                        _listenState.value = SpeechListenState.Completed(
                            finalText = best,
                            language = currentListenLanguage,
                            isOfflineEngine = useOnDeviceOffline
                        )
                    } else {
                        _listenState.value = SpeechListenState.Error(
                            reason = "No words recognized. Please try again or type your command below.",
                            kind = SpeechErrorKind.NO_MATCH
                        )
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (partial.isNotEmpty()) {
                        _listenState.value = SpeechListenState.Listening(
                            partialText = partial,
                            language = currentListenLanguage,
                            isOfflineEngine = useOnDeviceOffline
                        )
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val intent = buildRecognitionIntent(language, preferOffline = useOnDeviceOffline)
            _listenState.value = SpeechListenState.Listening(
                partialText = "",
                language = language,
                isOfflineEngine = useOnDeviceOffline
            )
            recognizer.startListening(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start SpeechRecognizer", e)
            if (fallbackVoskDir != null && !isShutdown) {
                startVoskOfflineListening(language, fallbackVoskDir)
                return
            }
            val offlineNow = useOnDeviceOffline || isDeviceOffline()
            _listenState.value = SpeechListenState.Error(
                reason = if (offlineNow) {
                    localizedDownloadPackPrompt(language)
                } else {
                    "Could not start microphone recognition. Use the command bar below."
                },
                kind = if (offlineNow) SpeechErrorKind.LANGUAGE_UNAVAILABLE else SpeechErrorKind.SERVICE_UNAVAILABLE
            )
        }
    }

    private fun buildRecognitionIntent(language: AppLanguage, preferOffline: Boolean): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, language.bcp47Tag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, language.bcp47Tag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            if (preferOffline) {
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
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

    private fun stopAndroidRecognizerOnly() {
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

    private fun stopListeningInternal() {
        cancelPendingSystemProbe()
        stopAndroidRecognizerOnly()
        offlineEngine.stopListening()
    }

    override fun shutdown() {
        isShutdown = true
        isTtsReady = false
        cancelPendingSystemProbe()
        stopAndroidRecognizerOnly()
        offlineEngine.shutdown()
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
