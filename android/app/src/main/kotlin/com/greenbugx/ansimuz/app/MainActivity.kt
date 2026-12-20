package com.greenbugx.ansimuz.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.greenbugx.ansimuz.ui.navigation.AnsimuzAppShell
import com.greenbugx.ansimuz.ui.theme.AnsimuzTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            AnsimuzTheme {
                AnsimuzAppShell()
            }
        }
    }
}
