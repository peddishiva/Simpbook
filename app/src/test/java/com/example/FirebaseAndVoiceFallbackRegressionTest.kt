package com.example

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.example.core.data.ai.GeminiVoiceInterpreter
import com.example.core.platform.configureAppCheck
import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.AppLanguage
import com.shivapeddi.simpbook.core.domain.model.LedgerAccount
import com.shivapeddi.simpbook.core.domain.model.TransactionType
import com.shivapeddi.simpbook.core.domain.model.VoiceInterpretationResult
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FirebaseAndVoiceFallbackRegressionTest {

    @Test
    fun configureAppCheckSkipsProviderInstallWhenFirebaseAppIsAbsent() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var initAttempts = 0
        var installerCalled = false

        configureAppCheck(
            context = context,
            intent = Intent(),
            hasFirebaseApps = { false },
            initializeFirebase = { initAttempts++ },
            installer = { _, _ -> installerCalled = true }
        )

        assertEquals(1, initAttempts)
        assertFalse("Provider installer must not run when FirebaseApp is absent", installerCalled)
    }

    @Test
    fun configureAppCheckInstallsProviderWhenFirebaseAppInitializes() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var hasApp = false
        var installerCalled = false

        configureAppCheck(
            context = context,
            intent = Intent(),
            hasFirebaseApps = { hasApp },
            initializeFirebase = { hasApp = true },
            installer = { _, _ -> installerCalled = true }
        )

        assertTrue(installerCalled)
    }

    @Test
    fun geminiVoiceInterpreterDispatchesToIoAndFallsBackOfflineWithoutFirebaseException() = runBlocking {
        val callerThread = Thread.currentThread().name
        val workerExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "simpbook-test-io")
        }
        val ioDispatcher = workerExecutor.asCoroutineDispatcher()
        try {
            var checkedOnThread: String? = null
            val interpreter = GeminiVoiceInterpreter(
                ioDispatcher = ioDispatcher,
                isFirebaseConfigured = {
                    checkedOnThread = Thread.currentThread().name
                    false
                }
            )
            val ravi = LedgerAccount(
                id = "acc_ravi",
                pageNumber = 1,
                name = "Ravi",
                phoneNumber = "",
                accountType = AccountType.CUSTOMER,
                openingBalancePaise = 0L,
                villageOrNotes = "",
                createdAtEpochMs = 1_000L,
                updatedAtEpochMs = 1_000L
            )

            val result = interpreter.interpretVoiceCommand(
                transcript = "Ravi paid 200 rupees",
                existingAccounts = listOf(ravi),
                currentAccount = ravi,
                language = AppLanguage.ENGLISH,
                nowEpochMs = 2_000L
            )

            assertTrue(
                "Expected execution on simpbook-test-io thread, was $checkedOnThread",
                checkedOnThread?.startsWith("simpbook-test-io") == true
            )
            assertNotEquals(callerThread, checkedOnThread)
            assertTrue(result is VoiceInterpretationResult.TransactionProposal)
            val proposal = result as VoiceInterpretationResult.TransactionProposal
            assertEquals(TransactionType.PAYMENT_RECEIVED, proposal.transactionType)
            assertEquals(20_000L, proposal.amountPaise)
            assertTrue(proposal.parsedOffline)
        } finally {
            ioDispatcher.close()
            workerExecutor.shutdown()
        }
    }

    @Test
    fun geminiVoiceInterpreterParsesRemoteJsonOnIoDispatcherWhenConfigured() = runBlocking {
        val workerExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "simpbook-test-remote-io")
        }
        val ioDispatcher = workerExecutor.asCoroutineDispatcher()
        try {
            var fetchThread: String? = null
            val interpreter = GeminiVoiceInterpreter(
                ioDispatcher = ioDispatcher,
                isFirebaseConfigured = { true },
                remoteJsonFetcher = { _ ->
                    fetchThread = Thread.currentThread().name
                    """
                    {
                      "intentType": "RECORD_TRANSACTION",
                      "accountName": "Ravi",
                      "accountType": "CUSTOMER",
                      "transactionType": "CREDIT_GIVEN",
                      "amountRupeesString": "150",
                      "itemDescription": "Atta 5kg",
                      "isYesterdayOrBackdated": false,
                      "clarificationQuestion": "",
                      "spokenSummary": "Confirm ₹150 Udhaar for Ravi"
                    }
                    """.trimIndent()
                }
            )
            val ravi = LedgerAccount(
                id = "acc_ravi",
                pageNumber = 1,
                name = "Ravi",
                phoneNumber = "",
                accountType = AccountType.CUSTOMER,
                openingBalancePaise = 0L,
                villageOrNotes = "",
                createdAtEpochMs = 1_000L,
                updatedAtEpochMs = 1_000L
            )

            val result = interpreter.interpretVoiceCommand(
                transcript = "Ravi 150 udhaar atta",
                existingAccounts = listOf(ravi),
                currentAccount = ravi,
                language = AppLanguage.ENGLISH,
                nowEpochMs = 2_000L
            )

            assertTrue(
                "Expected remote fetch on simpbook-test-remote-io thread, was $fetchThread",
                fetchThread?.startsWith("simpbook-test-remote-io") == true
            )
            assertTrue(result is VoiceInterpretationResult.TransactionProposal)
            val proposal = result as VoiceInterpretationResult.TransactionProposal
            assertEquals(15_000L, proposal.amountPaise)
            assertFalse(proposal.parsedOffline)
        } finally {
            ioDispatcher.close()
            workerExecutor.shutdown()
        }
    }
}
