package com.shivapeddi.simpbook.core.domain.voice

import com.shivapeddi.simpbook.core.domain.model.AppLanguage
import com.shivapeddi.simpbook.core.domain.model.LedgerAccount
import com.shivapeddi.simpbook.core.domain.model.VoiceInterpretationResult
import kotlin.time.Clock

/**
 * Shared KMP contract for interpreting merchant voice or natural-language bookkeeping commands.
 *
 * Production builds across Android and iOS share this contract; development adapters
 * (such as the isolated Android Firebase AI adapter) implement this interface without
 * coupling domain logic to any single AI SDK.
 */
interface VoiceIntentInterpreter {
    suspend fun interpretVoiceCommand(
        transcript: String,
        existingAccounts: List<LedgerAccount>,
        currentAccount: LedgerAccount?,
        language: AppLanguage,
        nowEpochMs: Long = Clock.System.now().toEpochMilliseconds()
    ): VoiceInterpretationResult
}
