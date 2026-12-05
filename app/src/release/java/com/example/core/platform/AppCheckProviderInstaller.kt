package com.example.core.platform

import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.R
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.recaptcha.RecaptchaAppCheckProviderFactory

private const val TAG = "AppCheckInit"

/**
 * Release-only Firebase App Check provider installer.
 * Uses a direct R.string.recaptcha_site_key reference (R8 resource-shrinking safe)
 * and does not reference `firebase-appcheck-debug`.
 */
internal fun installAppCheckProvider(context: Context, @Suppress("UNUSED_PARAMETER") intent: Intent?) {
    val siteKey = context.getString(R.string.recaptcha_site_key).trim()
    if (siteKey.isNotEmpty()) {
        FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
            RecaptchaAppCheckProviderFactory.getInstance(siteKey)
        )
        Log.d(TAG, "RecaptchaAppCheckProviderFactory installed.")
    } else {
        Log.e(TAG, "recaptcha_site_key resource string is blank.")
    }
}
