package com.mqaidentify.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mqaidentify.app.ui.AuthenticityScreen
import com.mqaidentify.app.ui.MainScreen
import com.mqaidentify.app.ui.state.AuthenticityViewModel
import com.mqaidentify.app.ui.state.MainViewModel
import com.mqaidentify.app.ui.theme.MqaIdentifyTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val viewModel: MainViewModel = viewModel()
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            val darkTheme = uiState.darkModeOverride ?: isSystemInDarkTheme()

            val authViewModel: AuthenticityViewModel = viewModel()
            var showAuthenticity by remember { mutableStateOf(false) }

            MqaIdentifyTheme(darkTheme = darkTheme) {
                if (showAuthenticity) {
                    AuthenticityScreen(
                        viewModel = authViewModel,
                        folderUri = uiState.selectedFolderUri,
                        folderLabel = uiState.selectedFolderLabel,
                        onBack = { showAuthenticity = false }
                    )
                } else {
                    MainScreen(viewModel = viewModel, onOpenAuthenticity = { showAuthenticity = true })
                }
            }
        }
    }
}
