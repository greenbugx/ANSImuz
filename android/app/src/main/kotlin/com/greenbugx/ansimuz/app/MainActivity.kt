package com.greenbugx.ansimuz.app

import android.os.Bundle
import android.view.Choreographer
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.lifecycle.ViewModelProvider
import com.greenbugx.ansimuz.core.platform.AppPermissions
import com.greenbugx.ansimuz.ui.components.PermissionsOnboardingDialog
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
            val darkTheme =
                when (viewModel.settingsState.themePreference) {
                    ThemePreference.SYSTEM -> isSystemInDarkTheme()
                    ThemePreference.LIGHT -> false
                    ThemePreference.DARK -> true
                }
            val view = LocalView.current
            val lastDarkApplied = remember { arrayOfNulls<Boolean>(1) }
            SideEffect {
                if (lastDarkApplied[0] != darkTheme) {
                    lastDarkApplied[0] = darkTheme
                    val controller = WindowCompat.getInsetsController(window, view)
                    controller.isAppearanceLightStatusBars = !darkTheme
                    controller.isAppearanceLightNavigationBars = false
                }
            }
            AnsimuzTheme(darkTheme = darkTheme) {
                var showPermissionsPrompt by remember {
                    mutableStateOf(AppPermissions.shouldShowOnboardingPrompt(this@MainActivity))
                }
                AnsimuzAppShell(viewModel = viewModel)
                if (showPermissionsPrompt) {
                    PermissionsOnboardingDialog(
                        onFinished = { showPermissionsPrompt = false },
                    )
                }
            }
        }

        if (!warmupScheduled) {
            warmupScheduled = true
            Choreographer.getInstance().postFrameCallback {
                try {
                    reportFullyDrawn()
                } catch (_: Throwable) {
                }
                (application as? AnsimuzApplication)?.musicBackend?.warmupAsync()
            }
        }
    }
}
