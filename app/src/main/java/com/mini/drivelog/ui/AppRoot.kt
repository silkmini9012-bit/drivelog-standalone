package com.mini.drivelog.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mini.drivelog.data.Prefs

@Composable
fun AppRoot() {
    var showWizard by remember { mutableStateOf(!Prefs.setupDone) }
    // 설정이 끝나면 PC 앱과 같은 주행 기록 화면을 보여준다. ⚙로 예전 설정 화면에 들어간다.
    var showSettings by remember { mutableStateOf(false) }
    // Edge-to-edge(targetSdk 35)라 상태표시줄 인셋을 직접 잡는다.
    // 안내 바/마법사/메인 화면 모두 상태표시줄 아래에서 시작하고, 위에 8dp만 더 띄운다.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(top = 8.dp)
    ) {
        if (showWizard) {
            WizardScreen(onDone = { showWizard = false })
        } else if (showSettings) {
            androidx.activity.compose.BackHandler { showSettings = false }
            MainScreens(onRerunWizard = { showSettings = false; showWizard = true })
        } else {
            DashboardScreen(onOpenSettings = { showSettings = true })
        }
    }
}
