package com.example.core.platform.speech

/**
 * Action to take when the user taps the Speak button, computed from:
 * 1. Current runtime `RECORD_AUDIO` grant state (`isGranted`).
 * 2. Persisted history of whether `RECORD_AUDIO` has previously completed a request (`hasRequestedBefore`).
 * 3. Android's `shouldShowRequestPermissionRationale()` signal (`shouldShowRationale`).
 */
enum class MicrophonePermissionAction {
    START_LISTENING,
    REQUEST_PERMISSION,
    SHOW_PERMANENTLY_DENIED_GUIDANCE
}

/**
 * Classified outcome when the `RECORD_AUDIO` runtime permission request completes with denial.
 */
enum class MicrophonePermissionDenialOutcome {
    FIRST_TIME_DENIAL,
    REPEATED_DENIAL,
    PERMANENTLY_DENIED
}

/**
 * Pure, deterministic state-machine evaluator for Android `RECORD_AUDIO` runtime permission flows.
 *
 * Combines current permission grant state, persisted permission-request history, and
 * `shouldShowRequestPermissionRationale()` so first-time denial, repeated denial, permanent denial
 * ("Don't ask again" / Android 11+ double-denial auto-block), and post-Settings recovery are
 * distinguished accurately.
 */
object MicrophonePermissionEvaluator {

    fun evaluatePreRequest(
        isGranted: Boolean,
        hasRequestedBefore: Boolean,
        shouldShowRationale: Boolean
    ): MicrophonePermissionAction = when {
        isGranted -> MicrophonePermissionAction.START_LISTENING
        !hasRequestedBefore || shouldShowRationale -> MicrophonePermissionAction.REQUEST_PERMISSION
        else -> MicrophonePermissionAction.SHOW_PERMANENTLY_DENIED_GUIDANCE
    }

    /**
     * Evaluates a denied permission callback using [wasRequestedBefore] captured BEFORE
     * launching the Android permission dialog and persisted ONLY after the callback returns.
     */
    fun evaluateDenial(
        wasRequestedBefore: Boolean,
        shouldShowRationaleAfterDenial: Boolean
    ): MicrophonePermissionDenialOutcome = when {
        !shouldShowRationaleAfterDenial -> MicrophonePermissionDenialOutcome.PERMANENTLY_DENIED
        !wasRequestedBefore -> MicrophonePermissionDenialOutcome.FIRST_TIME_DENIAL
        else -> MicrophonePermissionDenialOutcome.REPEATED_DENIAL
    }
}
