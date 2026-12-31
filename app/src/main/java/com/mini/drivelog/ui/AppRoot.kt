package com.mini.drivelog.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mini.drivelog.data.Prefs

@Composable
fun AppRoot() {
    // 이미 로그인·차 연결이 끝난 사람은 설정 단계를 다시 보여주지 않는다
    if (!Prefs.setupDone && Prefs.refreshToken.isNotBlank() && Prefs.vin.isNotBlank()) {
        Prefs.setupDone = true
        Prefs.serviceEnabled = true
        com.mini.drivelog.service.PollService.start(androidx.compose.ui.platform.LocalContext.current)
    }
    var showWizard by remember { mutableStateOf(!Prefs.setupDone) }
    // 설정이 끝나면 PC 앱과 같은 주행 기록 화면을 보여준다. ⚙로 예전 설정 화면에 들어간다.
    var showSettings by remember { mutableStateOf(false) }
    // 같이 보기 초대: 링크로 들어왔거나, 첫 화면에서 직접 골랐을 때
    val invite by JoinBus.invite.collectAsState()
    var showJoin by remember { mutableStateOf(false) }
    // 같이 보기가 끝나면 처음 화면으로
    val ended by com.mini.drivelog.data.GuestSync.ended.collectAsState()
    val endedAtStart = remember { ended }
    androidx.compose.runtime.LaunchedEffect(ended) { if (ended != endedAtStart && !Prefs.setupDone) { showSettings = false; showWizard = true } }
    // Edge-to-edge(targetSdk 35)라 상태표시줄 인셋을 직접 잡는다.
    // 안내 바/마법사/메인 화면 모두 상태표시줄 아래에서 시작하고, 위에 8dp만 더 띄운다.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(top = 8.dp)
    ) {
        if (showJoin || invite != null) {
            JoinScreen(onClose = { showJoin = false }, onDone = { showJoin = false; showWizard = false })
        } else if (showWizard) {
            WizardScreen(onDone = { showWizard = false }, onInvited = { showJoin = true })
        } else if (showSettings) {
            androidx.activity.compose.BackHandler { showSettings = false }
            MainScreens(onRerunWizard = { showSettings = false; showWizard = true })
        } else {
            DashboardScreen(onOpenSettings = { showSettings = true })
        }
    }
}
