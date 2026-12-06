package com.example.core.platform

import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.firebase.FirebaseApp

private const val TAG = "AppCheckInit"

/**
 * Configures Firebase App Check before any UI, ViewModel, or Firebase AI Logic operations.
 * Delegates provider selection to build-type-specific source sets (`debug` vs `release`)
 * so `firebase-appcheck-debug` is excluded from release builds.
 */
fun configureAppCheck(context: Context, intent: Intent?) {
    configureAppCheck(
        context = context,
        intent = intent,
        hasFirebaseApps = { ctx -> FirebaseApp.getApps(ctx).isNotEmpty() },
        initializeFirebase = { ctx -> FirebaseApp.initializeApp(ctx) },
        installer = ::installAppCheckProvider
    )
}

internal fun configureAppCheck(
    context: Context,
    intent: Intent?,
    hasFirebaseApps: (Context) -> Boolean,
    initializeFirebase: (Context) -> Unit,
    installer: (Context, Intent?) -> Unit
) {
    try {
        if (!hasFirebaseApps(context)) {
            initializeFirebase(context)
        }
        if (!hasFirebaseApps(context)) {
            Log.i(TAG, "FirebaseApp is not configured; skipping App Check initialization.")
            return
        }
        installer(context, intent)
    } catch (e: Exception) {
        Log.e(TAG, "Failed to initialize Firebase App Check", e)
    }
}

