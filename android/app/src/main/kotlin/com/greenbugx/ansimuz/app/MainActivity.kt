package com.greenbugx.ansimuz.app

import android.os.Bundle
import android.view.Choreographer
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.lifecycle.ViewModelProvider
import com.greenbugx.ansimuz.ui.navigation.AnsimuzAppShell
import com.greenbugx.ansimuz.ui.state.AnsimuzAppViewModel
import com.greenbugx.ansimuz.ui.state.ThemePreference
import com.greenbugx.ansimuz.ui.theme.AnsimuzTheme

class MainActivity : ComponentActivity() {

    private lateinit var viewModel: AnsimuzAppViewModel
    private var warmupScheduled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        viewModel = ViewModelProvider(this)[AnsimuzAppViewModel::class.java]

        setContent {
            val darkTheme = when (viewModel.settingsState.themePreference) {
                ThemePreference.SYSTEM -> isSystemInDarkTheme()
                ThemePreference.LIGHT -> false
                ThemePreference.DARK -> true
            }
            val view = LocalView.current
            SideEffect {
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !darkTheme
                controller.isAppearanceLightNavigationBars = false
            }
            AnsimuzTheme(darkTheme = darkTheme) {
                AnsimuzAppShell(viewModel = viewModel)
            }
        }

        if (!warmupScheduled) {
            warmupScheduled = true
            Choreographer.getInstance().postFrameCallback {
                runCatching { reportFullyDrawn() }
                (application as? AnsimuzApplication)?.musicBackend?.warmupAsync()
            }
        }
    }
}
