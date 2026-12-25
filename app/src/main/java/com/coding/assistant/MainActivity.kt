package com.coding.assistant

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.coding.assistant.ui.navigation.AppNavigation
import com.coding.assistant.ui.theme.CodingAssistantTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.dark(Color.TRANSPARENT)
        enableEdgeToEdge(bars, bars)
        val app = application as MainApplication
        if (savedInstanceState == null) receive(intent)
        setContent {
            CodingAssistantTheme { AppNavigation(app) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    private fun receive(intent: Intent) {
        Shared.of(intent, packageName)?.let { (application as MainApplication).shared.value = it }
    }

    override fun onDestroy() {
        super.onDestroy()
        val exit = (application as MainApplication).exit
        if (isFinishing && exit.closed) exit.run()
    }

    override fun onResume() {
        super.onResume()
        (application as MainApplication).permissionManager.refresh()
    }
}
