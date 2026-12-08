package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.core.data.ai.GeminiVoiceInterpreter
import com.example.core.data.security.PinSecurityManager
import com.example.core.platform.speech.AndroidSpeechService
import com.example.core.platform.speech.OfflineSpeechModelManager
import com.example.core.platform.speech.OfflineSpeechRecognizerEngine
import com.example.core.platform.speech.OfflineVoicePackStatus
import com.example.core.platform.speech.SpeechErrorKind
import com.example.core.platform.speech.SpeechListenState
import com.example.core.platform.speech.VoskOfflineSpeechEngine
import com.example.ui.screens.isNextLocalCalendarDayAllowed
import com.example.ui.screens.shiftLocalCalendarDays
import com.shivapeddi.simpbook.composeapp.components.MerchantSettingsOverlay
import com.shivapeddi.simpbook.composeapp.design.SimpbookDesignTheme
import com.shivapeddi.simpbook.composeapp.ledger.LedgerLanguage
import com.shivapeddi.simpbook.composeapp.ledger.LedgerThemeMode
import com.shivapeddi.simpbook.composeapp.ledger.OfflineVoicePackStatusUi
import com.shivapeddi.simpbook.composeapp.ledger.OfflineVoicePackUiState
import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.AppLanguage
import com.shivapeddi.simpbook.core.domain.model.AppThemeMode
import com.shivapeddi.simpbook.core.domain.model.LedgerAccount
import com.shivapeddi.simpbook.core.domain.model.TransactionType
import com.shivapeddi.simpbook.core.domain.model.VoiceInterpretationResult
import com.shivapeddi.simpbook.core.domain.voice.OfflineVoiceCommandParser
import com.shivapeddi.simpbook.core.domain.voice.SpokenNumberParser
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.time.Duration
import java.util.Calendar
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-port")
class OfflineVoiceAndThemeTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val composeRule = createComposeRule()

    private val raviAccount = LedgerAccount(
        id = "acc_ravi",
        pageNumber = 1,
        name = "Ravi Kumar",
        phoneNumber = "9000000001",
        accountType = AccountType.CUSTOMER,
        openingBalancePaise = 0L,
        villageOrNotes = "Main Street",
        createdAtEpochMs = 1_765_000_000_000L,
        updatedAtEpochMs = 1_765_000_000_000L
    )

    @Test
    fun `spoken number parser and offline voice command parser handle English Hindi and Telugu words`() {
        // Spoken number unit checks (integer paise)
        assertEquals(500_00L, SpokenNumberParser.extractAmountPaise("Ravi paid five hundred rupees"))
        assertEquals(2500_00L, SpokenNumberParser.extractAmountPaise("Ravi two thousand five hundred udhaar"))
        assertEquals(500_00L, SpokenNumberParser.extractAmountPaise("रवि के खाते में पांच सौ रुपये उधार लिखो"))
        assertEquals(250_00L, SpokenNumberParser.extractAmountPaise("रवि ने दो सौ पचास रुपये जमा किए"))
        assertEquals(500_00L, SpokenNumberParser.extractAmountPaise("రవి ఖాతాలో ఐదు వందలు అప్పు రాయి"))
        assertEquals(200_00L, SpokenNumberParser.extractAmountPaise("రవి రెండు వందలు ఇచ్చాడు"))

        // End-to-end OfflineVoiceCommandParser checks across all 3 languages
        val enResult = OfflineVoiceCommandParser.parseCommand(
            rawTranscript = "Ravi paid five hundred rupees",
            existingAccounts = listOf(raviAccount),
            currentAccount = raviAccount,
            language = AppLanguage.ENGLISH
        )
        assertTrue(enResult is VoiceInterpretationResult.TransactionProposal)
        val enProp = enResult as VoiceInterpretationResult.TransactionProposal
        assertEquals(500_00L, enProp.amountPaise)
        assertEquals(TransactionType.PAYMENT_RECEIVED, enProp.transactionType)
        assertTrue(enProp.parsedOffline)

        val hiResult = OfflineVoiceCommandParser.parseCommand(
            rawTranscript = "रवि के खाते में पांच सौ रुपये उधार लिखो",
            existingAccounts = listOf(raviAccount),
            currentAccount = raviAccount,
            language = AppLanguage.HINDI
        )
        assertTrue(hiResult is VoiceInterpretationResult.TransactionProposal)
        val hiProp = hiResult as VoiceInterpretationResult.TransactionProposal
        assertEquals(500_00L, hiProp.amountPaise)
        assertEquals(TransactionType.CREDIT_GIVEN, hiProp.transactionType)
        assertTrue(hiProp.parsedOffline)

        val teResult = OfflineVoiceCommandParser.parseCommand(
            rawTranscript = "రవి ఖాతాలో ఐదు వందలు అప్పు రాయి",
            existingAccounts = listOf(raviAccount),
            currentAccount = raviAccount,
            language = AppLanguage.TELUGU
        )
        assertTrue(teResult is VoiceInterpretationResult.TransactionProposal)
        val teProp = teResult as VoiceInterpretationResult.TransactionProposal
        assertEquals(500_00L, teProp.amountPaise)
        assertEquals(TransactionType.CREDIT_GIVEN, teProp.transactionType)
        assertTrue(teProp.parsedOffline)
    }

    @Test
    fun `GeminiVoiceInterpreter routes directly to offline parser when device is offline without network calls`() = runBlocking {
        var remoteCalled = false
        val interpreter = GeminiVoiceInterpreter(
            isFirebaseConfigured = { true },
            isOffline = { true },
            remoteJsonFetcher = {
                remoteCalled = true
                "{}"
            }
        )

        val result = interpreter.interpretVoiceCommand(
            transcript = "Ravi two hundred fifty udhaar",
            existingAccounts = listOf(raviAccount),
            currentAccount = raviAccount,
            language = AppLanguage.ENGLISH,
            nowEpochMs = 1_765_000_000_000L
        )

        assertFalse("Remote Gemini fetcher must NEVER be called while offline", remoteCalled)
        assertTrue(result is VoiceInterpretationResult.TransactionProposal)
        val proposal = result as VoiceInterpretationResult.TransactionProposal
        assertEquals(250_00L, proposal.amountPaise)
        assertEquals(TransactionType.CREDIT_GIVEN, proposal.transactionType)
        assertTrue(proposal.parsedOffline)
    }

    @Test
    fun `OfflineSpeechModelManager blocks Zip-Slip extracts wrapped Vosk archive and supports deletion`() = runBlocking {
        val modelsRoot = tempFolder.newFolder("vosk_models_test")

        // 1. Zip-Slip protection check
        val evilZip = tempFolder.newFile("evil_pack.zip")
        ZipOutputStream(FileOutputStream(evilZip)).use { zos ->
            zos.putNextEntry(ZipEntry("../escaped.txt"))
            zos.write("malicious".toByteArray())
            zos.closeEntry()
        }
        var securityThrown = false
        try {
            OfflineSpeechModelManager.extractZipSafely(evilZip, File(modelsRoot, "staging_evil"))
        } catch (_: SecurityException) {
            securityThrown = true
        }
        assertTrue("Zip-Slip traversal entry must throw SecurityException", securityThrown)

        // 2. Valid Vosk zip archive with single wrapper root directory unwraps cleanly
        val validZip = tempFolder.newFile("valid_en_pack.zip")
        ZipOutputStream(FileOutputStream(validZip)).use { zos ->
            zos.putNextEntry(ZipEntry("vosk-model-small-en-in-0.4/conf/model.conf"))
            zos.write("--mfcc-config=conf/mfcc.conf".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("vosk-model-small-en-in-0.4/am/final.mdl"))
            zos.write("mock-model".toByteArray())
            zos.closeEntry()
        }

        val manager = OfflineSpeechModelManager(
            modelsRootDir = modelsRoot,
            urlDownloader = { _, destFile, onProgress ->
                onProgress(50)
                validZip.copyTo(destFile, overwrite = true)
                onProgress(100)
            }
        )
        assertFalse(manager.isPackInstalled(AppLanguage.ENGLISH))

        val downloadResult = manager.downloadModelPack(AppLanguage.ENGLISH)
        assertTrue(downloadResult.isSuccess)
        assertTrue(manager.isPackInstalled(AppLanguage.ENGLISH))
        assertNotNull(manager.getInstalledModelDir(AppLanguage.ENGLISH))
        assertEquals(
            OfflineVoicePackStatus.INSTALLED,
            manager.packStates.value[AppLanguage.ENGLISH]?.status
        )
        assertTrue(File(manager.modelDirFor(AppLanguage.ENGLISH), "conf/model.conf").isFile)

        // 3. Delete model pack removes directory and resets state
        val deleteResult = manager.deleteModelPack(AppLanguage.ENGLISH)
        assertTrue(deleteResult.isSuccess)
        assertFalse(manager.isPackInstalled(AppLanguage.ENGLISH))
        assertNull(manager.getInstalledModelDir(AppLanguage.ENGLISH))
        assertEquals(
            OfflineVoicePackStatus.NOT_DOWNLOADED,
            manager.packStates.value[AppLanguage.ENGLISH]?.status
        )
    }

    @Test
    fun `AndroidSpeechService routes offline speech to Vosk engine when installed and prompts localized download when missing`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val modelsRoot = tempFolder.newFolder("speech_service_models")
        val enDir = File(modelsRoot, "en").apply {
            File(this, "conf").mkdirs()
            File(this, "conf/model.conf").writeText("ok")
        }
        val modelManager = OfflineSpeechModelManager(modelsRootDir = modelsRoot)

        var invokedOfflineLang: AppLanguage? = null
        var invokedModelDir: File? = null
        val fakeOfflineEngine = object : OfflineSpeechRecognizerEngine {
            override fun startListening(
                language: AppLanguage,
                modelDir: File,
                onReady: () -> Unit,
                onPartial: (String) -> Unit,
                onFinalResult: (String) -> Unit,
                onError: (String, SpeechErrorKind) -> Unit
            ) {
                invokedOfflineLang = language
                invokedModelDir = modelDir
                onReady()
                onPartial("ravi five")
                onFinalResult("ravi five hundred udhaar")
            }

            override fun stopListening() {}
            override fun shutdown() {}
        }

        val service = AndroidSpeechService(
            context = context,
            modelManager = modelManager,
            offlineEngine = fakeOfflineEngine,
            connectivityChecker = { false }, // Offline / Airplane Mode
            systemOnDeviceAvailabilityChecker = { false }
        )

        try {
            // English pack IS installed -> routes directly to Vosk offline engine
            service.startListening(AppLanguage.ENGLISH)
            assertEquals(AppLanguage.ENGLISH, invokedOfflineLang)
            assertEquals(enDir.absolutePath, invokedModelDir?.absolutePath)
            val completed = service.listenState.value as? SpeechListenState.Completed
            assertNotNull("Expected offline Completed transcript", completed)
            assertEquals("ravi five hundred udhaar", completed!!.finalText)
            assertTrue(completed.isOfflineEngine)

            // Telugu pack is NOT installed -> must emit LANGUAGE_UNAVAILABLE with Telugu prompt
            service.startListening(AppLanguage.TELUGU)
            val err = service.listenState.value as? SpeechListenState.Error
            assertNotNull("Expected LANGUAGE_UNAVAILABLE error when pack missing offline", err)
            assertEquals(SpeechErrorKind.LANGUAGE_UNAVAILABLE, err!!.kind)
            assertTrue(err.reason.contains("తెలుగు"))
        } finally {
            service.shutdown()
        }
    }

    @Test
    fun `PinSecurityManager defaults to LIGHT theme and persists DARK theme across instances`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager1 = PinSecurityManager(context)

        // Default is LIGHT
        assertEquals(AppThemeMode.LIGHT, manager1.themeModeFlow.first())

        // Switch to DARK and verify persistence via a fresh manager instance
        manager1.setThemeMode(AppThemeMode.DARK)
        val manager2 = PinSecurityManager(context)
        assertEquals(AppThemeMode.DARK, manager2.themeModeFlow.first())

        // Restore LIGHT so other Robolectric tests sharing the context observe clean default
        manager2.setThemeMode(AppThemeMode.LIGHT)
        assertEquals(AppThemeMode.LIGHT, manager1.themeModeFlow.first())
    }

    @Test
    fun `MerchantSettingsOverlay renders Light Dark theme selector and Offline Voice Packs in Dark Mode`() {
        var selectedTheme: LedgerThemeMode? = null
        var downloadedLang: LedgerLanguage? = null
        var deletedLang: LedgerLanguage? = null

        val packs = listOf(
            OfflineVoicePackUiState(
                language = LedgerLanguage.ENGLISH,
                approxSizeMb = 36,
                status = OfflineVoicePackStatusUi.NOT_DOWNLOADED
            ),
            OfflineVoicePackUiState(
                language = LedgerLanguage.HINDI,
                approxSizeMb = 42,
                status = OfflineVoicePackStatusUi.INSTALLED,
                progressPercent = 100
            ),
            OfflineVoicePackUiState(
                language = LedgerLanguage.TELUGU,
                approxSizeMb = 58,
                status = OfflineVoicePackStatusUi.NOT_DOWNLOADED
            )
        )

        composeRule.setContent {
            SimpbookDesignTheme(darkTheme = true) {
                MerchantSettingsOverlay(
                    shopName = "Sri Lakshmi Kirana",
                    isPinEnabled = false,
                    isVoiceResponseEnabled = true,
                    language = LedgerLanguage.ENGLISH,
                    themeMode = LedgerThemeMode.DARK,
                    offlineVoicePacks = packs,
                    onSaveSettings = { _, _ -> },
                    onDisablePin = {},
                    onLockNow = {},
                    onToggleVoiceResponse = {},
                    onSelectThemeMode = { selectedTheme = it },
                    onDownloadOfflineVoicePack = { downloadedLang = it },
                    onDeleteOfflineVoicePack = { deletedLang = it },
                    onDismiss = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("theme_mode_light").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(LedgerThemeMode.LIGHT, selectedTheme)

        composeRule.onNodeWithTag("theme_mode_dark").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(LedgerThemeMode.DARK, selectedTheme)

        composeRule.onNodeWithTag("offline_voice_packs_section").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("voice_pack_download_en").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(LedgerLanguage.ENGLISH, downloadedLang)

        composeRule.onNodeWithTag("voice_pack_delete_hi").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(LedgerLanguage.HINDI, deletedLang)
    }

    @Test
    fun `VoskOfflineSpeechEngine parseVoskJsonField extracts partial and final text and handles malformed inputs safely`() {
        assertEquals(
            "ravi five hundred",
            VoskOfflineSpeechEngine.parseVoskJsonField("""{"partial" : "  ravi five hundred  "}""", "partial")
        )
        assertEquals(
            "रवि पांच सौ उधार",
            VoskOfflineSpeechEngine.parseVoskJsonField("""{"text" : "रवि पांच सौ उधार"}""", "text")
        )
        assertEquals("", VoskOfflineSpeechEngine.parseVoskJsonField("""{"text" : ""}""", "text"))
        assertEquals("", VoskOfflineSpeechEngine.parseVoskJsonField(null, "text"))
        assertEquals("", VoskOfflineSpeechEngine.parseVoskJsonField("   ", "partial"))
        assertEquals("", VoskOfflineSpeechEngine.parseVoskJsonField("{not-valid-json", "text"))
    }

    @Test
    fun `AndroidSpeechService times out stalled Android 13 plus on-device speech probe and cleans up probe`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val emptyModelsRoot = tempFolder.newFolder("empty_vosk_models_timeout")
        val modelManager = OfflineSpeechModelManager(modelsRootDir = emptyModelsRoot)

        var probeStarted = false
        var probeDestroyed = false
        val service = AndroidSpeechService(
            context = context,
            modelManager = modelManager,
            offlineEngine = object : OfflineSpeechRecognizerEngine {
                override fun startListening(
                    language: AppLanguage,
                    modelDir: File,
                    onReady: () -> Unit,
                    onPartial: (String) -> Unit,
                    onFinalResult: (String) -> Unit,
                    onError: (String, SpeechErrorKind) -> Unit
                ) {}
                override fun stopListening() {}
                override fun shutdown() {}
            },
            connectivityChecker = { false }, // Offline
            systemOnDeviceAvailabilityChecker = { true },
            onDeviceProbeTimeoutMs = 500L,
            onDeviceSupportProbe = { _, _ ->
                // Simulate OEM/Google RecognitionSupportCallback hanging indefinitely in Airplane Mode
                probeStarted = true
                { probeDestroyed = true }
            }
        )

        try {
            service.startListening(AppLanguage.HINDI)
            assertTrue("System on-device support probe should have been invoked", probeStarted)
            assertFalse("Probe should not be destroyed before timeout fires", probeDestroyed)

            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(600L))

            assertTrue("Timed-out probe must be destroyed cleanly", probeDestroyed)
            val err = service.listenState.value as? SpeechListenState.Error
            assertNotNull("Timeout must emit LANGUAGE_UNAVAILABLE error state", err)
            assertEquals(SpeechErrorKind.LANGUAGE_UNAVAILABLE, err!!.kind)
            assertTrue(err.reason.contains("हिंदी"))
        } finally {
            service.shutdown()
        }
    }

    @Test
    fun `PinSecurityManager startup cache initializes DARK immediately reconciles stale cache to DataStore and handles corrupted cache`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cachePrefs = context.getSharedPreferences(
            PinSecurityManager.THEME_STARTUP_CACHE_PREFS,
            Context.MODE_PRIVATE
        )
        val manager1 = PinSecurityManager(context)

        try {
            // 1. Persisting DARK writes DataStore and updates startup cache so fresh instance starts DARK immediately
            manager1.setThemeMode(AppThemeMode.DARK)
            val manager2 = PinSecurityManager(context)
            assertEquals(AppThemeMode.DARK, manager2.getCachedInitialThemeMode())
            assertEquals(AppThemeMode.DARK, manager2.themeModeFlow.first())

            // 2. Simulate stale/diverged SharedPreferences cache while DataStore still holds DARK
            cachePrefs.edit().putString(PinSecurityManager.KEY_CACHED_THEME_MODE, AppThemeMode.LIGHT.code).commit()
            assertEquals(AppThemeMode.LIGHT, manager2.getCachedInitialThemeMode())

            // Collecting authoritative DataStore themeModeFlow must immediately reconcile the cache back to DARK
            assertEquals(AppThemeMode.DARK, manager2.themeModeFlow.first())
            assertEquals(AppThemeMode.DARK, manager2.getCachedInitialThemeMode())

            // 3. Corrupted startup cache value safely falls back to LIGHT without throwing
            cachePrefs.edit().putString(PinSecurityManager.KEY_CACHED_THEME_MODE, "corrupt_value_!@#").commit()
            assertEquals(AppThemeMode.LIGHT, manager2.getCachedInitialThemeMode())
        } finally {
            // Restore clean default LIGHT state for other Robolectric tests sharing the context
            manager1.setThemeMode(AppThemeMode.LIGHT)
            assertEquals(AppThemeMode.LIGHT, manager1.themeModeFlow.first())
            assertEquals(AppThemeMode.LIGHT, manager1.getCachedInitialThemeMode())
        }
    }

    @Test
    fun `local calendar date guard compares local calendar days rather than raw timestamps`() {
        val tz = TimeZone.getTimeZone("Asia/Kolkata")

        // Same local calendar day: 08:00 vs 23:30 on 08 Dec 2026 -> +1 Day MUST be disabled
        val morningToday = Calendar.getInstance(tz).apply {
            set(2026, Calendar.DECEMBER, 8, 8, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val lateNightToday = Calendar.getInstance(tz).apply {
            set(2026, Calendar.DECEMBER, 8, 23, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        assertFalse(
            "Same local calendar day must disable +1 Day",
            isNextLocalCalendarDayAllowed(morningToday, nowEpochMs = lateNightToday, timeZone = tz)
        )

        // Late yesterday (23:30 on 07 Dec) vs early today (00:15 on 08 Dec — only 45 mins later!):
        // Raw +24h timestamp check would fail, but local calendar day check MUST allow +1 Day!
        val lateYesterday = Calendar.getInstance(tz).apply {
            set(2026, Calendar.DECEMBER, 7, 23, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val earlyToday = Calendar.getInstance(tz).apply {
            set(2026, Calendar.DECEMBER, 8, 0, 15, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        assertTrue(
            "Previous local calendar day must allow +1 Day even if <24h ago",
            isNextLocalCalendarDayAllowed(lateYesterday, nowEpochMs = earlyToday, timeZone = tz)
        )

        // Shifting lateYesterday +1 local day clamps safely to earlyToday (never future)
        val shifted = shiftLocalCalendarDays(lateYesterday, deltaDays = 1, nowEpochMs = earlyToday, timeZone = tz)
        assertEquals(earlyToday, shifted)
    }
}
