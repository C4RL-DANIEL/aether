package dev.aether.control

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.aether.control.ui.AetherControlTheme
import dev.aether.control.ui.ControlScreen
import dev.aether.control.ui.accentFor

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The UI is always dark, so the system icons must stay light even when the
        // phone itself is in light mode.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            val vm: ControlViewModel = viewModel()
            val state by vm.state.collectAsStateWithLifecycle()
            AetherControlTheme(accent = accentFor(state.accent)) {
                ControlScreen(vm)
            }
        }
    }
}
