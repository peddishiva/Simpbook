package com.example.core.platform.speech

import android.content.Context
import android.util.Log
import com.shivapeddi.simpbook.core.domain.model.AppLanguage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

private const val TAG = "OfflineSpeechModelMgr"

enum class OfflineVoicePackStatus {
    NOT_DOWNLOADED,
    DOWNLOADING,
    INSTALLED,
    ERROR
}

data class OfflineVoicePackInfo(
    val language: AppLanguage,
    val modelId: String,
    val downloadUrl: String,
    val approxSizeMb: Int,
    val status: OfflineVoicePackStatus,
    val progressPercent: Int = 0,
    val errorMessage: String? = null
)

/**
 * Manages optional on-device Vosk speech models (Option A: in-app one-time download) stored in
 * app-private storage (`filesDir/vosk-models/<lang>`). Keeps the APK lean while enabling 100%
 * offline voice recognition for English, Hindi, and Telugu after a one-time download.
 */
class OfflineSpeechModelManager(
    private val modelsRootDir: File,
    private val urlDownloader: (suspend (url: String, destFile: File, onProgress: (Int) -> Unit) -> Unit)? = null
) {
    constructor(context: Context) : this(
        modelsRootDir = File(context.applicationContext.filesDir, MODELS_ROOT_FOLDER)
    )

    data class ModelSpec(
        val language: AppLanguage,
        val modelId: String,
        val downloadUrl: String,
        val approxSizeMb: Int
    )

    companion object {
        const val MODELS_ROOT_FOLDER = "vosk-models"

        val MODEL_SPECS: Map<AppLanguage, ModelSpec> = mapOf(
            AppLanguage.ENGLISH to ModelSpec(
                language = AppLanguage.ENGLISH,
                modelId = "vosk-model-small-en-in-0.4",
                downloadUrl = "https://alphacephei.com/vosk/models/vosk-model-small-en-in-0.4.zip",
                approxSizeMb = 36
            ),
            AppLanguage.HINDI to ModelSpec(
                language = AppLanguage.HINDI,
                modelId = "vosk-model-small-hi-0.22",
                downloadUrl = "https://alphacephei.com/vosk/models/vosk-model-small-hi-0.22.zip",
                approxSizeMb = 42
            ),
            AppLanguage.TELUGU to ModelSpec(
                language = AppLanguage.TELUGU,
                modelId = "vosk-model-small-te-0.42",
                downloadUrl = "https://alphacephei.com/vosk/models/vosk-model-small-te-0.42.zip",
                approxSizeMb = 58
            )
        )

        /**
         * Verifies that [dir] contains unpacked Vosk acoustic/config artifacts and is not empty.
         */
        fun isModelDirectoryValid(dir: File): Boolean {
            if (!dir.exists() || !dir.isDirectory) return false
            val children = dir.listFiles().orEmpty()
            if (children.isEmpty()) return false
            return File(dir, "conf").isDirectory ||
                File(dir, "am").isDirectory ||
                File(dir, "final.mdl").isFile ||
                File(dir, "README").isFile
        }

        /**
         * Extracts [zipFile] into [targetDir] with strict Zip-Slip path traversal protection.
         * If the archive wraps all files inside a single top-level directory (standard for
         * Alpha Cephei Vosk zip releases), that wrapper directory is unwrapped cleanly so
         * `targetDir/conf`, `targetDir/am`, etc. sit directly inside [targetDir].
         */
        fun extractZipSafely(zipFile: File, targetDir: File) {
            if (targetDir.exists()) {
                targetDir.deleteRecursively()
            }
            if (!targetDir.mkdirs()) {
                throw IllegalStateException("Could not create model staging directory: ${targetDir.absolutePath}")
            }
            val canonicalTargetPath = targetDir.canonicalPath + File.separator

            ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
                val buffer = ByteArray(16 * 1024)
                var entry = zis.nextEntry
                while (entry != null) {
                    val outFile = File(targetDir, entry.name)
                    val canonicalOutPath = outFile.canonicalPath
                    if (!canonicalOutPath.startsWith(canonicalTargetPath) &&
                        canonicalOutPath != targetDir.canonicalPath
                    ) {
                        throw SecurityException("Blocked unsafe zip entry path: ${entry.name}")
                    }
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { fos ->
                            while (true) {
                                val read = zis.read(buffer)
                                if (read <= 0) break
                                fos.write(buffer, 0, read)
                            }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }

            // Unwrap single top-level directory (e.g., vosk-model-small-en-in-0.4/* -> targetDir/*)
            val topEntries = targetDir.listFiles()?.filter { !it.name.startsWith(".") }.orEmpty()
            if (topEntries.size == 1 && topEntries[0].isDirectory) {
                val nestedRoot = topEntries[0]
                val nestedChildren = nestedRoot.listFiles().orEmpty()
                for (child in nestedChildren) {
                    val dest = File(targetDir, child.name)
                    if (!child.renameTo(dest)) {
                        child.copyRecursively(dest, overwrite = true)
                        child.deleteRecursively()
                    }
                }
                nestedRoot.deleteRecursively()
            }
        }
    }

    private val _packStates = MutableStateFlow(buildInitialPackStates())
    val packStates: StateFlow<Map<AppLanguage, OfflineVoicePackInfo>> = _packStates.asStateFlow()

    fun modelDirFor(language: AppLanguage): File = File(modelsRootDir, language.code)

    fun getInstalledModelDir(language: AppLanguage): File? {
        val dir = modelDirFor(language)
        return if (isModelDirectoryValid(dir)) dir else null
    }

    fun isPackInstalled(language: AppLanguage): Boolean = getInstalledModelDir(language) != null

    fun refreshStates() {
        _packStates.update { current ->
            AppLanguage.entries.associateWith { lang ->
                val existing = current[lang]
                if (existing?.status == OfflineVoicePackStatus.DOWNLOADING) {
                    existing
                } else {
                    val spec = MODEL_SPECS.getValue(lang)
                    val installed = isPackInstalled(lang)
                    OfflineVoicePackInfo(
                        language = lang,
                        modelId = spec.modelId,
                        downloadUrl = spec.downloadUrl,
                        approxSizeMb = spec.approxSizeMb,
                        status = if (installed) OfflineVoicePackStatus.INSTALLED else OfflineVoicePackStatus.NOT_DOWNLOADED,
                        progressPercent = if (installed) 100 else 0,
                        errorMessage = null
                    )
                }
            }
        }
    }

    suspend fun downloadModelPack(language: AppLanguage): Result<File> = withContext(Dispatchers.IO) {
        val spec = MODEL_SPECS.getValue(language)
        updatePackState(
            language = language,
            status = OfflineVoicePackStatus.DOWNLOADING,
            progressPercent = 2,
            errorMessage = null
        )

        modelsRootDir.mkdirs()
        val tempZip = File(modelsRootDir, "${language.code}.zip.part")
        val stagingDir = File(modelsRootDir, "${language.code}.staging")
        val finalDir = modelDirFor(language)

        try {
            if (tempZip.exists()) tempZip.delete()
            if (stagingDir.exists()) stagingDir.deleteRecursively()

            val downloader = urlDownloader ?: ::downloadFileViaHttp
            downloader(spec.downloadUrl, tempZip) { downloadPct ->
                // Reserve 0..85% for download and 85..100% for extraction
                val mapped = (downloadPct * 85) / 100
                updatePackState(
                    language = language,
                    status = OfflineVoicePackStatus.DOWNLOADING,
                    progressPercent = mapped.coerceIn(2, 85),
                    errorMessage = null
                )
            }

            updatePackState(
                language = language,
                status = OfflineVoicePackStatus.DOWNLOADING,
                progressPercent = 90,
                errorMessage = null
            )

            extractZipSafely(tempZip, stagingDir)
            if (!isModelDirectoryValid(stagingDir)) {
                throw IllegalStateException("Downloaded voice pack is incomplete or invalid.")
            }

            if (finalDir.exists()) {
                finalDir.deleteRecursively()
            }
            if (!stagingDir.renameTo(finalDir)) {
                stagingDir.copyRecursively(finalDir, overwrite = true)
                stagingDir.deleteRecursively()
            }

            updatePackState(
                language = language,
                status = OfflineVoicePackStatus.INSTALLED,
                progressPercent = 100,
                errorMessage = null
            )
            Result.success(finalDir)
        } catch (ce: CancellationException) {
            updatePackState(
                language = language,
                status = if (isPackInstalled(language)) OfflineVoicePackStatus.INSTALLED else OfflineVoicePackStatus.NOT_DOWNLOADED,
                progressPercent = if (isPackInstalled(language)) 100 else 0,
                errorMessage = null
            )
            throw ce
        } catch (e: Exception) {
            Log.e(TAG, "Failed downloading offline voice pack for ${language.code}", e)
            val fallbackInstalled = isPackInstalled(language)
            updatePackState(
                language = language,
                status = if (fallbackInstalled) OfflineVoicePackStatus.INSTALLED else OfflineVoicePackStatus.ERROR,
                progressPercent = if (fallbackInstalled) 100 else 0,
                errorMessage = e.message ?: "Download failed. Check internet connection and try again."
            )
            Result.failure(e)
        } finally {
            runCatching { if (tempZip.exists()) tempZip.delete() }
            runCatching { if (stagingDir.exists()) stagingDir.deleteRecursively() }
        }
    }

    suspend fun deleteModelPack(language: AppLanguage): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val dir = modelDirFor(language)
            if (dir.exists()) {
                dir.deleteRecursively()
            }
            updatePackState(
                language = language,
                status = OfflineVoicePackStatus.NOT_DOWNLOADED,
                progressPercent = 0,
                errorMessage = null
            )
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Failed deleting offline voice pack for ${language.code}", e)
            Result.failure(e)
        }
    }

    private fun buildInitialPackStates(): Map<AppLanguage, OfflineVoicePackInfo> =
        AppLanguage.entries.associateWith { lang ->
            val spec = MODEL_SPECS.getValue(lang)
            val installed = isPackInstalled(lang)
            OfflineVoicePackInfo(
                language = lang,
                modelId = spec.modelId,
                downloadUrl = spec.downloadUrl,
                approxSizeMb = spec.approxSizeMb,
                status = if (installed) OfflineVoicePackStatus.INSTALLED else OfflineVoicePackStatus.NOT_DOWNLOADED,
                progressPercent = if (installed) 100 else 0,
                errorMessage = null
            )
        }

    private fun updatePackState(
        language: AppLanguage,
        status: OfflineVoicePackStatus,
        progressPercent: Int,
        errorMessage: String?
    ) {
        val spec = MODEL_SPECS.getValue(language)
        _packStates.update { current ->
            current + (
                language to OfflineVoicePackInfo(
                    language = language,
                    modelId = spec.modelId,
                    downloadUrl = spec.downloadUrl,
                    approxSizeMb = spec.approxSizeMb,
                    status = status,
                    progressPercent = progressPercent,
                    errorMessage = errorMessage
                )
            )
        }
    }

    private suspend fun downloadFileViaHttp(
        urlString: String,
        destFile: File,
        onProgress: (Int) -> Unit
    ) {
        var currentUrl = urlString
        var redirects = 0
        var connection: HttpURLConnection? = null
        try {
            while (redirects < 5) {
                val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 60_000
                    instanceFollowRedirects = true
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", "Simpbook-Android/1.0")
                }
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (location.isNullOrBlank()) {
                        throw IllegalStateException("Redirect missing Location header (HTTP $code)")
                    }
                    currentUrl = location
                    redirects++
                    continue
                }
                if (code !in 200..299) {
                    conn.disconnect()
                    throw IllegalStateException("Voice pack download failed (HTTP $code)")
                }
                connection = conn
                break
            }

            val activeConn = connection
                ?: throw IllegalStateException("Too many redirects while downloading voice pack.")
            val totalBytes = activeConn.contentLengthLong
            var downloadedBytes = 0L
            var lastReportedPct = -1

            BufferedInputStream(activeConn.inputStream).use { input ->
                FileOutputStream(destFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val bytesRead = input.read(buffer)
                        if (bytesRead <= 0) break
                        output.write(buffer, 0, bytesRead)
                        downloadedBytes += bytesRead
                        if (totalBytes > 0L) {
                            val pct = ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
                            if (pct != lastReportedPct) {
                                lastReportedPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                    output.flush()
                }
            }
            onProgress(100)
        } finally {
            connection?.disconnect()
        }
    }
}
