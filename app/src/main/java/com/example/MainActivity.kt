package com.example

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.core.data.ai.GeminiVoiceInterpreter
import com.example.core.data.local.SimpbookDatabase
import com.example.core.data.security.PinSecurityManager
import com.example.core.data.sync.CloudSyncFactory
import com.example.core.platform.configureAppCheck
import com.example.core.platform.speech.AndroidSpeechService
import com.example.ui.screens.SimpbookNotebookScreen
import com.example.ui.theme.androidSimpbookFontFamilies
import com.example.ui.viewmodel.SimpbookViewModel
import com.shivapeddi.simpbook.composeapp.design.SimpbookDesignTheme
import com.shivapeddi.simpbook.core.domain.model.AppThemeMode

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Mandatory Firebase App Check initialization with launch intent before UI/ViewModels
        configureAppCheck(this, intent)

        // STEP 2: Enable Edge-to-Edge layout (updated dynamically below when Light/Dark theme changes)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        )

        val appContext = applicationContext

        setContent {
            val simpbookViewModel: SimpbookViewModel = viewModel(
                factory = viewModelFactory {
                    initializer {
                        // Constructed once per ViewModelStore lifetime to avoid duplicate
                        // CloudAuthManager, HttpClient, or LedgerRepositoryImpl instances.
                        val database = SimpbookDatabase.getInstance(appContext)
                        val cloudSyncRuntime = CloudSyncFactory.createFromBuildConfig(
                            context = appContext,
                            database = database
                        )
                        val repository = CloudSyncFactory.createLedgerRepository(
                            database = database,
                            cloudSyncRuntime = cloudSyncRuntime
                        )
                        SimpbookViewModel(
                            repository = repository,
                            voiceInterpreter = GeminiVoiceInterpreter(
                                isOffline = { !AndroidSpeechService.checkNetworkConnected(appContext) }
                            ),
                            speechService = AndroidSpeechService(appContext),
                            securityManager = PinSecurityManager(appContext),
                            cloudAuthManager = cloudSyncRuntime.cloudAuthManager,
                            onCloseCloudRuntime = cloudSyncRuntime::close
                        )
                    }
                }
            )
            val uiState by simpbookViewModel.uiState.collectAsStateWithLifecycle()
            val isDarkTheme = uiState.themeMode == AppThemeMode.DARK

            SideEffect {
                val barStyle = if (isDarkTheme) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle
                )
            }

            SimpbookDesignTheme(
                darkTheme = isDarkTheme,
                fonts = androidSimpbookFontFamilies()
            ) {
                SimpbookNotebookScreen(
                    uiState = uiState,
                    viewModel = simpbookViewModel
                )
            }
        }
    }
}
