package com.greenbugx.ansimuz.ui.navigation

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.greenbugx.ansimuz.ui.screens.HomeScreen

@Composable
fun AnsimuzAppShell(
    navigator: AnsimuzNavigator = rememberAnsimuzNavigator(),
) {
    Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
        when (navigator.currentDestination) {
            AnsimuzDestination.Home -> {
                HomeScreen(modifier = Modifier.padding(innerPadding))
            }
        }
    }
}
