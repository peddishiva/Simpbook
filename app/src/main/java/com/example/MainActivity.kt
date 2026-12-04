package com.example

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.core.data.ai.GeminiVoiceInterpreter
import com.example.core.data.local.SimpbookDatabase
import com.example.core.data.repository.LedgerRepositoryImpl
import com.example.core.data.security.PinSecurityManager
import com.example.core.platform.configureAppCheck
import com.example.core.platform.speech.AndroidSpeechService
import com.example.ui.screens.SimpbookNotebookScreen
import com.example.ui.theme.androidSimpbookFontFamilies
import com.example.ui.viewmodel.SimpbookViewModel
import com.shivapeddi.simpbook.composeapp.design.SimpbookDesignTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Mandatory Firebase App Check initialization with launch intent before UI/ViewModels
        configureAppCheck(this, intent)

        // STEP 2: Enable Edge-to-Edge layout with crisp dark status/navigation icons on light porcelain chrome
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        )

        val appContext = applicationContext
        val database = SimpbookDatabase.getInstance(appContext)
        val repository = LedgerRepositoryImpl(database.simpbookDao())
        val voiceInterpreter = GeminiVoiceInterpreter()
        val securityManager = PinSecurityManager(appContext)

        setContent {
            SimpbookDesignTheme(fonts = androidSimpbookFontFamilies()) {
                val simpbookViewModel: SimpbookViewModel = viewModel(
                    factory = viewModelFactory {
                        initializer {
                            SimpbookViewModel(
                                repository = repository,
                                voiceInterpreter = voiceInterpreter,
                                speechService = AndroidSpeechService(appContext),
                                securityManager = securityManager
                            )
                        }
                    }
                )
                val uiState by simpbookViewModel.uiState.collectAsStateWithLifecycle()
                SimpbookNotebookScreen(
                    uiState = uiState,
                    viewModel = simpbookViewModel
                )
            }
        }
    }
}
