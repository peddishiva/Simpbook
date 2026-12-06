package com.example.core.data.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.example.BuildConfig
import com.example.core.data.local.SimpbookDatabase
import com.example.core.data.security.EncryptedCloudSessionStore
import com.shivapeddi.simpbook.core.data.sync.SupabaseConfig
import com.shivapeddi.simpbook.core.data.sync.SupabaseSyncClientBundle
import com.shivapeddi.simpbook.core.domain.sync.RemoteSyncGateway
import com.shivapeddi.simpbook.core.domain.sync.UnconfiguredRemoteSyncGateway

/**
 * Container holding the assembled Phase 3B-2 cloud authentication and push sync components.
 *
 * When Supabase configuration is absent or invalid (e.g., placeholders), [isConfigured] is `false`,
 * [cloudAuthManager] is `null`, and [pushGateway] safely defaults to [UnconfiguredRemoteSyncGateway].
 */
class CloudSyncRuntime(
    val isConfigured: Boolean,
    val cloudAuthManager: CloudAuthManager?,
    val syncMetadataStore: RoomSyncMetadataStore,
    val pushGateway: RemoteSyncGateway,
    private val onClose: () -> Unit = {}
) {
    fun close() {
        onClose()
    }
}

/**
 * Opt-in factory assembling the Phase 3B-2 authenticated push sync stack.
 *
 * Keeps `MainActivity` and `SimpbookViewModel` untouched in Phase 3B-2: nothing in app startup
 * invokes this factory automatically, and offline-only local ledger execution continues unchanged.
 */
object CloudSyncFactory {

    /**
     * Creates a [CloudSyncRuntime] from `BuildConfig.SUPABASE_URL` and
     * `BuildConfig.SUPABASE_PUBLISHABLE_KEY` (injected via `.env` / Secrets panel).
     * Never logs or exposes keys; safely falls back to [UnconfiguredRemoteSyncGateway] if unset.
     */
    fun createFromBuildConfig(
        context: Context,
        database: SimpbookDatabase,
        connectivityChecker: () -> Boolean = { isNetworkConnected(context) },
        clockEpochMs: () -> Long = { System.currentTimeMillis() }
    ): CloudSyncRuntime {
        val config = SupabaseConfig.fromBuildValues(
            rawUrl = BuildConfig.SUPABASE_URL,
            rawKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY
        )
        return create(
            context = context,
            database = database,
            config = config,
            connectivityChecker = connectivityChecker,
            clockEpochMs = clockEpochMs
        )
    }

    /**
     * Creates a [CloudSyncRuntime] for an explicitly validated [SupabaseConfig] (or `null` for
     * local-only offline mode).
     */
    fun create(
        context: Context,
        database: SimpbookDatabase,
        config: SupabaseConfig?,
        connectivityChecker: () -> Boolean = { isNetworkConnected(context) },
        clockEpochMs: () -> Long = { System.currentTimeMillis() }
    ): CloudSyncRuntime {
        val appContext = context.applicationContext
        val syncMetadataStore = RoomSyncMetadataStore(
            dao = database.simpbookDao(),
            syncPersistenceDao = database.syncPersistenceDao()
        )
        if (config == null) {
            return CloudSyncRuntime(
                isConfigured = false,
                cloudAuthManager = null,
                syncMetadataStore = syncMetadataStore,
                pushGateway = UnconfiguredRemoteSyncGateway()
            )
        }

        val clients = SupabaseSyncClientBundle.create(config = config)
        val sessionStore = EncryptedCloudSessionStore(context = appContext)
        val authManager = CloudAuthManager(
            sessionStore = sessionStore,
            authProvider = clients.authClient,
            bootstrapProvider = clients.bootstrapClient,
            syncMetadataStore = syncMetadataStore,
            clockEpochMs = clockEpochMs
        )
        val pushGateway = AuthenticatedSupabasePushGateway(
            cloudAuthManager = authManager,
            syncMetadataStore = syncMetadataStore,
            pushRpcExecutor = clients.pushRpcClient,
            connectivityChecker = connectivityChecker
        )

        return CloudSyncRuntime(
            isConfigured = true,
            cloudAuthManager = authManager,
            syncMetadataStore = syncMetadataStore,
            pushGateway = pushGateway,
            onClose = { clients.close() }
        )
    }

    private fun isNetworkConnected(context: Context): Boolean {
        return runCatching {
            val manager = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE)
                as? ConnectivityManager ?: return true
            val network = manager.activeNetwork ?: return false
            val capabilities = manager.getNetworkCapabilities(network) ?: return false
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }.getOrDefault(true)
    }
}
