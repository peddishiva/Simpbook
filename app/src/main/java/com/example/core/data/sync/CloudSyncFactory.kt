package com.example.core.data.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.example.BuildConfig
import com.example.core.data.local.PullPersistenceCoordinator
import com.example.core.data.local.SimpbookDao
import com.example.core.data.local.SimpbookDatabase
import com.example.core.data.local.SimpbookPullPersistenceDao
import com.example.core.data.local.SimpbookSyncPersistenceDao
import com.example.core.data.local.SimpbookTransactionMutationDao
import com.example.core.data.repository.LedgerRepositoryImpl
import com.example.core.data.security.EncryptedCloudSessionStore
import com.shivapeddi.simpbook.core.data.sync.SupabaseConfig
import com.shivapeddi.simpbook.core.data.sync.SupabasePullRpcExecutor
import com.shivapeddi.simpbook.core.data.sync.SupabasePushRpcExecutor
import com.shivapeddi.simpbook.core.data.sync.SupabaseSyncClientBundle
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthProvider
import com.shivapeddi.simpbook.core.domain.sync.CloudSessionStore
import com.shivapeddi.simpbook.core.domain.sync.MerchantBootstrapProvider
import com.shivapeddi.simpbook.core.domain.sync.RemotePullGateway
import com.shivapeddi.simpbook.core.domain.sync.RemoteSyncGateway
import com.shivapeddi.simpbook.core.domain.sync.UnconfiguredRemotePullGateway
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
    val pullGateway: RemotePullGateway = UnconfiguredRemotePullGateway(),
    private val onClose: () -> Unit = {}
) {
    fun close() {
        onClose()
    }
}

/**
 * Application-level factory assembling the Phase 3B-2 authenticated push sync stack and wiring
 * it into [LedgerRepositoryImpl].
 *
 * Invoked once per `ViewModelStore` lifetime from `MainActivity`'s `ViewModelProvider.Factory` so
 * there is a single [CloudAuthManager], a single [RemoteSyncGateway], and a single
 * [LedgerRepositoryImpl] instance across configuration changes, with deterministic cleanup in
 * `SimpbookViewModel.onCleared()`.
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
        if (config == null) {
            val syncMetadataStore = RoomSyncMetadataStore(
                dao = database.simpbookDao(),
                syncPersistenceDao = database.syncPersistenceDao(),
                pullPersistenceDao = database.pullPersistenceDao()
            )
            return CloudSyncRuntime(
                isConfigured = false,
                cloudAuthManager = null,
                syncMetadataStore = syncMetadataStore,
                pushGateway = UnconfiguredRemoteSyncGateway(),
                pullGateway = UnconfiguredRemotePullGateway()
            )
        }

        val clients = SupabaseSyncClientBundle.create(config = config)
        return createFromComponents(
            dao = database.simpbookDao(),
            syncPersistenceDao = database.syncPersistenceDao(),
            pullPersistenceDao = database.pullPersistenceDao(),
            isConfigured = true,
            sessionStore = EncryptedCloudSessionStore(context = appContext),
            authProvider = clients.authClient,
            bootstrapProvider = clients.bootstrapClient,
            pushRpcExecutor = clients.pushRpcClient,
            pullRpcExecutor = clients.pullRpcClient,
            connectivityChecker = connectivityChecker,
            clockEpochMs = clockEpochMs,
            onClose = clients::close
        )
    }

    /**
     * Assembles [CloudSyncRuntime] from explicit DAO and provider components.
     * Shared by [create] and host-JVM integration tests so runtime wiring and fallback behavior
     * execute the exact same code path.
     */
    fun createFromComponents(
        dao: SimpbookDao,
        syncPersistenceDao: SimpbookSyncPersistenceDao,
        isConfigured: Boolean,
        pullPersistenceDao: SimpbookPullPersistenceDao? = null,
        sessionStore: CloudSessionStore? = null,
        authProvider: CloudAuthProvider? = null,
        bootstrapProvider: MerchantBootstrapProvider? = null,
        pushRpcExecutor: SupabasePushRpcExecutor? = null,
        pullRpcExecutor: SupabasePullRpcExecutor? = null,
        connectivityChecker: () -> Boolean = { true },
        clockEpochMs: () -> Long = { System.currentTimeMillis() },
        onClose: () -> Unit = {}
    ): CloudSyncRuntime {
        val syncMetadataStore = RoomSyncMetadataStore(
            dao = dao,
            syncPersistenceDao = syncPersistenceDao,
            pullPersistenceDao = pullPersistenceDao
        )
        if (!isConfigured ||
            sessionStore == null ||
            authProvider == null ||
            bootstrapProvider == null ||
            pushRpcExecutor == null
        ) {
            return CloudSyncRuntime(
                isConfigured = false,
                cloudAuthManager = null,
                syncMetadataStore = syncMetadataStore,
                pushGateway = UnconfiguredRemoteSyncGateway(),
                pullGateway = UnconfiguredRemotePullGateway(),
                onClose = onClose
            )
        }

        val authManager = CloudAuthManager(
            sessionStore = sessionStore,
            authProvider = authProvider,
            bootstrapProvider = bootstrapProvider,
            syncMetadataStore = syncMetadataStore,
            clockEpochMs = clockEpochMs
        )
        val pushGateway = AuthenticatedSupabasePushGateway(
            cloudAuthManager = authManager,
            syncMetadataStore = syncMetadataStore,
            pushRpcExecutor = pushRpcExecutor,
            connectivityChecker = connectivityChecker
        )
        val pullGateway: RemotePullGateway = if (pullRpcExecutor != null) {
            AuthenticatedSupabasePullGateway(
                cloudAuthManager = authManager,
                syncMetadataStore = syncMetadataStore,
                pullRpcExecutor = pullRpcExecutor,
                connectivityChecker = connectivityChecker,
                clockEpochMs = clockEpochMs
            )
        } else {
            UnconfiguredRemotePullGateway()
        }

        return CloudSyncRuntime(
            isConfigured = true,
            cloudAuthManager = authManager,
            syncMetadataStore = syncMetadataStore,
            pushGateway = pushGateway,
            pullGateway = pullGateway,
            onClose = onClose
        )
    }

    /**
     * Constructs [LedgerRepositoryImpl] wired with the [CloudSyncRuntime]'s [RemoteSyncGateway]
     * and [RemotePullGateway] together with the atomic Room DAOs.
     */
    fun createLedgerRepository(
        database: SimpbookDatabase,
        cloudSyncRuntime: CloudSyncRuntime,
        clock: () -> Long = { System.currentTimeMillis() }
    ): LedgerRepositoryImpl = createLedgerRepository(
        dao = database.simpbookDao(),
        syncPersistenceDao = database.syncPersistenceDao(),
        cloudSyncRuntime = cloudSyncRuntime,
        pullPersistenceCoordinator = database.pullPersistenceDao(),
        transactionMutationDao = database.transactionMutationDao(),
        clock = clock
    )

    fun createLedgerRepository(
        dao: SimpbookDao,
        syncPersistenceDao: SimpbookSyncPersistenceDao,
        cloudSyncRuntime: CloudSyncRuntime,
        pullPersistenceCoordinator: PullPersistenceCoordinator? = null,
        transactionMutationDao: SimpbookTransactionMutationDao? = null,
        clock: () -> Long = { System.currentTimeMillis() }
    ): LedgerRepositoryImpl = LedgerRepositoryImpl(
        dao = dao,
        remoteSyncGateway = cloudSyncRuntime.pushGateway,
        clock = clock,
        syncPersistenceDao = syncPersistenceDao,
        remotePullGateway = cloudSyncRuntime.pullGateway,
        pullPersistenceCoordinator = pullPersistenceCoordinator,
        transactionMutationDao = transactionMutationDao
    )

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
