package org.opensource.turnback

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.opensource.turnback.ui.TurnBackNavHost
import org.opensource.turnback.ui.theme.TurnBackTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as TurnBackApp
        // An active session whose service died (app killed, reboot) resumes recording here.
        lifecycleScope.launch { app.controller.restore() }
        setContent {
            TurnBackTheme {
                TurnBackNavHost(app)
            }
        }
    }
}
