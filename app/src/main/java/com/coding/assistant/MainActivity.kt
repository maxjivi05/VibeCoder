package com.coding.assistant

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.coding.assistant.ui.navigation.AppNavigation
import com.coding.assistant.ui.theme.CodingAssistantTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as MainApplication
        setContent {
            CodingAssistantTheme { AppNavigation(app) }
        }
    }

    override fun onResume() {
        super.onResume()
        (application as MainApplication).permissionManager.refresh()
    }
}
