package com.mini.drivelog.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.mini.drivelog.data.Prefs

@Composable
fun AppRoot() {
    var showWizard by remember { mutableStateOf(!Prefs.setupDone) }
    if (showWizard) {
        WizardScreen(onDone = { showWizard = false })
    } else {
        MainScreens(onRerunWizard = { showWizard = true })
    }
}
