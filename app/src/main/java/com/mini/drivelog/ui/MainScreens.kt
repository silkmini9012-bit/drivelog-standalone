package com.mini.drivelog.ui

import kotlinx.coroutines.launch
import androidx.compose.foundation.verticalScroll
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.EvStation
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.mini.drivelog.data.Charge
import com.mini.drivelog.data.Drive
import com.mini.drivelog.data.DriveDb
import com.mini.drivelog.data.Prefs
import com.mini.drivelog.service.PollService
import kotlinx.coroutines.delay
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun fmtDate(ts: Long): String =
    SimpleDateFormat("yyyy년 M월 d일 (E)", Locale.KOREA).format(Date(ts))

private fun fmtTime(ts: Long): String =
    SimpleDateFormat("HH:mm", Locale.KOREA).format(Date(ts))

private fun fmtDateTime(ts: Long): String =
    SimpleDateFormat("M월 d일 HH:mm", Locale.KOREA).format(Date(ts))

private fun fmtDuration(start: Long, end: Long?): String {
    if (end == null) return "진행 중"
    val minutes = ((end - start) / 60_000L).coerceAtLeast(0)
    return if (minutes >= 60) "${minutes / 60}시간 ${minutes % 60}분" else "${minutes}분"
}

@Composable
fun MainScreens(onRerunWizard: () -> Unit) {
    var tab by remember { mutableIntStateOf(0) }
    var selectedDrive by remember { mutableStateOf<Drive?>(null) }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == 0,
                    onClick = { tab = 0; selectedDrive = null },
                    icon = { Icon(Icons.Default.Dashboard, contentDescription = null) },
                    label = { Text("내 차", fontSize = 15.sp) }
                )
                NavigationBarItem(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    icon = { Icon(Icons.Default.DirectionsCar, contentDescription = null) },
                    label = { Text("운전 기록", fontSize = 15.sp) }
                )
                NavigationBarItem(
                    selected = tab == 2,
                    onClick = { tab = 2; selectedDrive = null },
                    icon = { Icon(Icons.Default.EvStation, contentDescription = null) },
                    label = { Text("충전 기록", fontSize = 15.sp) }
                )
                NavigationBarItem(
                    selected = tab == 3,
                    onClick = { tab = 3; selectedDrive = null },
                    icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                    label = { Text("설정", fontSize = 15.sp) }
                )
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            val drive = selectedDrive
            if (tab == 1 && drive != null) {
                DriveDetailScreen(drive = drive, onBack = { selectedDrive = null })
            } else {
                when (tab) {
                    0 -> DashboardScreen()
                    1 -> DriveListScreen(onSelect = { selectedDrive = it })
                    2 -> ChargeListScreen()
                    else -> SettingsScreen(onRerunWizard = onRerunWizard)
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 대시보드

@Composable
private fun DashboardScreen() {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(5_000L)
            tick++
        }
    }
    // tick을 읽어 5초마다 재구성
    @Suppress("UNUSED_EXPRESSION") tick

    var serviceOn by remember { mutableStateOf(Prefs.serviceEnabled) }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* 거부해도 서비스는 동작하지만 알림이 안 보인다 */ }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp)
    ) {
        Text(
            Prefs.vehicleName.ifEmpty { "내 테슬라" },
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(16.dp))

        InfoCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.BatteryChargingFull, contentDescription = null)
                Spacer(Modifier.padding(horizontal = 4.dp))
                Text(
                    if (Prefs.lastBatteryLevel >= 0) "배터리 ${Prefs.lastBatteryLevel}%" else "배터리 확인 전",
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.height(8.dp))
            val stateText = when (Prefs.lastVehicleState) {
                "driving" -> "운전 중 🚗"
                "charging" -> "충전 중 ⚡"
                "parked" -> "주차 중"
                "asleep" -> "자고 있어요 😴"
                "offline" -> "연결 안 됨"
                else -> "확인 전"
            }
            Text("지금: $stateText", fontSize = 20.sp)
            if (Prefs.lastOdometerKm >= 0) {
                Text("지금까지 달린 거리: ${"%,.0f".format(Prefs.lastOdometerKm)} km", fontSize = 20.sp)
            }
            if (Prefs.lastSyncAt > 0) {
                Text(
                    "마지막으로 확인한 때: ${fmtDateTime(Prefs.lastSyncAt)}",
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                )
            }
            if (Prefs.lastError.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(Prefs.lastError, color = MaterialTheme.colorScheme.error, fontSize = 18.sp, lineHeight = 26.sp)
            }
        }

        InfoCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("자동으로 기록하기", fontWeight = FontWeight.Bold, fontSize = 20.sp)
                    Text(
                        "켜 두면 운전할 때마다 저절로 기록돼요.",
                        fontSize = 16.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                    )
                }
                Switch(
                    checked = serviceOn,
                    onCheckedChange = { on ->
                        serviceOn = on
                        if (on) {
                            if (Build.VERSION.SDK_INT >= 33 &&
                                ContextCompat.checkSelfPermission(
                                    context, Manifest.permission.POST_NOTIFICATIONS
                                ) != PackageManager.PERMISSION_GRANTED
                            ) {
                                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            PollService.start(context)
                        } else {
                            PollService.stop(context)
                        }
                    }
                )
            }
        }

        val powerManager = context.getSystemService(android.content.Context.POWER_SERVICE)
            as android.os.PowerManager
        if (!powerManager.isIgnoringBatteryOptimizations(context.packageName)) {
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = {
                    runCatching {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:${context.packageName}")
                            )
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth().height(64.dp)
            ) {
                Text("기록이 빠지지 않게 하기", fontSize = 19.sp, fontWeight = FontWeight.Bold)
            }
        }
        Text(
            "폰이 꺼져 있으면 그때 운전한 건 기록이 안 돼요.",
            fontSize = 15.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
            modifier = Modifier.padding(top = 8.dp)
        )
    }
}

// ---------------------------------------------------------------- 주행 목록

@Composable
private fun DriveListScreen(onSelect: (Drive) -> Unit) {
    val context = LocalContext.current
    val drives = remember { DriveDb.get(context).listDrives() }
    if (drives.isEmpty()) {
        Column(Modifier.fillMaxSize().padding(20.dp)) {
            Text("아직 운전 기록이 없어요.", fontSize = 21.sp, fontWeight = FontWeight.Bold)
            Text(
                "차를 운전하면 저절로 쌓여요.",
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
            )
        }
        return
    }
    val grouped = drives.groupBy { fmtDate(it.startAt) }
    LazyColumn(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        grouped.forEach { (date, dayDrives) ->
            item {
                Text(
                    date,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    modifier = Modifier.padding(top = 18.dp, bottom = 6.dp)
                )
            }
            items(dayDrives) { drive ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .clickable { onSelect(drive) },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                "${fmtTime(drive.startAt)} – ${drive.endAt?.let { fmtTime(it) } ?: ""}",
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                drive.distanceKm?.let { "%.1f km".format(it) } ?: "- km",
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "${fmtDuration(drive.startAt, drive.endAt)} · 최고 ${drive.maxSpeedKmh.toInt()} km/h" +
                                (drive.energyKwhEst?.let { " · 약 %.1f kWh".format(it) } ?: "") +
                                if (drive.startBattery >= 0 && drive.endBattery != null)
                                    " · 배터리 ${drive.startBattery}%→${drive.endBattery}%" else "",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                        )
                    }
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

// ---------------------------------------------------------------- 주행 상세 + 지도

@Composable
private fun DriveDetailScreen(drive: Drive, onBack: () -> Unit) {
    val context = LocalContext.current
    val positions = remember(drive.id) { DriveDb.get(context).positionsForDrive(drive.id) }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로")
            }
            Text(
                "${fmtDateTime(drive.startAt)} 주행",
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp
            )
        }
        Column(Modifier.padding(horizontal = 20.dp)) {
            Text(
                "${fmtTime(drive.startAt)} – ${drive.endAt?.let { fmtTime(it) } ?: ""} · " +
                    "${fmtDuration(drive.startAt, drive.endAt)} · " +
                    (drive.distanceKm?.let { "%.1f km".format(it) } ?: "- km")
            )
            Text(
                "최고 속도 ${drive.maxSpeedKmh.toInt()} km/h" +
                    (drive.energyKwhEst?.let { " · 에너지 약 %.1f kWh".format(it) } ?: ""),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                fontSize = 14.sp
            )
        }
        Spacer(Modifier.height(12.dp))
        if (positions.isEmpty()) {
            Text(
                "이 운전은 지도 기록이 없어요.",
                modifier = Modifier.padding(horizontal = 20.dp),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
            )
        } else {
            val mapView = remember {
                MapView(context).apply {
                    setTileSource(TileSourceFactory.MAPNIK)
                    setMultiTouchControls(true)
                    val points = positions.map { GeoPoint(it.lat, it.lng) }
                    val line = Polyline().apply {
                        setPoints(points)
                        outlinePaint.color = android.graphics.Color.rgb(62, 123, 250)
                        outlinePaint.strokeWidth = 10f
                    }
                    overlays.add(line)
                    val startMarker = Marker(this).apply {
                        position = points.first()
                        title = "출발"
                        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                    }
                    val endMarker = Marker(this).apply {
                        position = points.last()
                        title = "도착"
                        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                    }
                    overlays.add(startMarker)
                    overlays.add(endMarker)
                    post {
                        if (points.size == 1) {
                            controller.setZoom(15.0)
                            controller.setCenter(points.first())
                        } else {
                            val box = BoundingBox.fromGeoPoints(points)
                            zoomToBoundingBox(box, false, 80)
                        }
                    }
                }
            }
            DisposableEffect(Unit) {
                mapView.onResume()
                onDispose {
                    mapView.onPause()
                    mapView.onDetach()
                }
            }
            AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
        }
    }
}

// ---------------------------------------------------------------- 충전 목록

@Composable
private fun ChargeListScreen() {
    val context = LocalContext.current
    val charges = remember { DriveDb.get(context).listCharges() }
    if (charges.isEmpty()) {
        Column(Modifier.fillMaxSize().padding(20.dp)) {
            Text("아직 충전 기록이 없어요.", fontSize = 21.sp, fontWeight = FontWeight.Bold)
        }
        return
    }
    val grouped = charges.groupBy { fmtDate(it.startAt) }
    LazyColumn(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        grouped.forEach { (date, dayCharges) ->
            item {
                Text(
                    date,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    modifier = Modifier.padding(top = 18.dp, bottom = 6.dp)
                )
            }
            items(dayCharges) { charge: Charge ->
                Card(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                "${fmtTime(charge.startAt)} – ${charge.endAt?.let { fmtTime(it) } ?: ""}",
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                "+%.1f kWh".format(charge.energyAddedKwh),
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "${fmtDuration(charge.startAt, charge.endAt)}" +
                                if (charge.startBattery >= 0 && charge.endBattery != null)
                                    " · 배터리 ${charge.startBattery}%→${charge.endBattery}%" else "",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                        )
                    }
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

// ---------------------------------------------------------------- 설정

@Composable
private fun SettingsScreen(onRerunWizard: () -> Unit) {
    val context = LocalContext.current
    var capacity by remember { mutableStateOf(Prefs.batteryCapacityKwh.toInt().toString()) }
    var message by remember { mutableStateOf("") }

    var sharing by remember { mutableStateOf(false) }
    if (sharing) { ShareScreen(onBack = { sharing = false }); return }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(androidx.compose.foundation.rememberScrollState())
            .padding(20.dp)
    ) {
        Text("설정", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(16.dp))
        if (Prefs.guest) { // 같이 보는 폰: 차·서버 설정은 없다
            GuestSettings()
            RouteAppSetting()
            return@Column
        }

        InfoCard {
            Text("연결된 차: ${Prefs.vehicleName}", fontWeight = FontWeight.Bold, fontSize = 19.sp)
        }

        ShareEntry { sharing = true }
        RouteAppSetting()
        if (Prefs.ntfyTopic.isNotBlank()) InfoCard {
            var topic by remember { mutableStateOf(Prefs.ntfyTopic) }
            var saved by remember { mutableStateOf(Prefs.ntfyTopic.isNotBlank()) }
            Text(
                if (saved) "🔔 PC 출발·주차 알림: 이 앱으로 받는 중 ✅" else "🔔 PC 출발·주차 알림을 이 앱으로 받기",
                fontWeight = FontWeight.Bold, fontSize = 18.sp
            )
            Text("PC 테슬라 알림의 ntfy 주제 이름을 넣으세요.", fontSize = 15.sp, modifier = Modifier.padding(top = 4.dp))
            OutlinedTextField(
                value = topic,
                onValueChange = { topic = it.trim(); saved = false },
                singleLine = true,
                placeholder = { Text("예: tesla-xxxxxxxx") },
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
            )
            Button(
                onClick = {
                    Prefs.ntfyTopic = topic
                    Prefs.ntfyLastId = ""
                    saved = topic.isNotBlank()
                    com.mini.drivelog.service.PollService.start(context)
                },
                modifier = Modifier.fillMaxWidth().height(56.dp).padding(top = 6.dp)
            ) { Text(if (topic.isBlank()) "끄기" else "저장하고 켜기", fontSize = 17.sp) }
        }
        Spacer(Modifier.height(8.dp))
        InfoCard {
            if (Prefs.serverHost.isNotBlank()) {
                RealtimeSignalCard(autoTry = false)
            } else {
                Text(
                    "🚗 출발하자마자 알림을 받으려면\n'처음 설정 다시 하기'를 눌러주세요.\n(내 구글 계정에 내 서버를 만들어요)",
                    fontSize = 17.sp,
                    lineHeight = 25.sp
                )
            }
        }

        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = onRerunWizard,
            modifier = Modifier.fillMaxWidth().height(64.dp)
        ) { Text("처음 설정 다시 하기", fontSize = 18.sp, fontWeight = FontWeight.Bold) }

        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = {
                val csv = buildDrivesCsv(DriveDb.get(context).listDrives(limit = 5000))
                val dir = File(context.cacheDir, "exports").apply { mkdirs() }
                val file = File(dir, "drivelog-drives.csv")
                file.writeText(csv, Charsets.UTF_8)
                val uri = FileProvider.getUriForFile(
                    context, "${context.packageName}.fileprovider", file
                )
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/csv"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(intent, "운전 기록 파일 보내기"))
            },
            modifier = Modifier.fillMaxWidth().height(64.dp)
        ) { Text("운전 기록 파일로 보내기", fontSize = 18.sp, fontWeight = FontWeight.Bold) }

        // 기존 PC 앱 기록 합치기: 받은 파일(drivelog-기존기록.json)을 고르면 이 앱 기록에 더한다
        Spacer(Modifier.height(16.dp))
        val importCtx = LocalContext.current
        var importMsg by remember { mutableStateOf("") }
        val importLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
        ) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            importMsg = "가져오는 중…"
            Thread {
                val msg = runCatching {
                    val text = importCtx.contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }
                    val (added, skipped) = com.mini.drivelog.data.DriveDb.get(importCtx).importOldTrips(org.json.JSONArray(text))
                    "✅ 기존 기록 ${added}개를 합쳤어요" + if (skipped > 0) " (이미 있는 ${skipped}개는 건너뜀)" else ""
                }.getOrElse { "❌ 이 파일은 읽을 수 없어요. 제가 보내드린 파일을 골라주세요." }
                android.os.Handler(android.os.Looper.getMainLooper()).post { importMsg = msg }
            }.start()
        }
        OutlinedButton(
            onClick = { importLauncher.launch(arrayOf("application/json", "application/octet-stream", "text/plain", "*/*")) },
            modifier = Modifier.fillMaxWidth().height(64.dp)
        ) { Text("기존 앱 기록 가져오기", fontSize = 18.sp, fontWeight = FontWeight.Bold) }
        if (importMsg.isNotBlank()) Text(importMsg, fontSize = 16.sp, modifier = Modifier.padding(top = 8.dp))

        Spacer(Modifier.height(16.dp))
        var showAdvanced by remember { mutableStateOf(false) }
        OutlinedButton(
            onClick = { showAdvanced = !showAdvanced },
            modifier = Modifier.fillMaxWidth().height(64.dp)
        ) { Text(if (showAdvanced) "자세한 설정 접기" else "자세한 설정", fontSize = 18.sp, fontWeight = FontWeight.Bold) }
        if (showAdvanced) {
        if (Prefs.serverHost.isNotBlank()) {
            Spacer(Modifier.height(16.dp))
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            OutlinedButton(
                onClick = {
                    scope.launch {
                        com.mini.drivelog.data.SignalServer.unregister()
                        message = "서버 연결을 해제했어요. 서버에 있던 정보는 모두 지워졌어요.\n서버 자체를 없애려면 구글 클라우드에서 drivelog 프로젝트를 지우세요."
                    }
                },
                modifier = Modifier.fillMaxWidth().height(64.dp)
            ) { Text("서버 연결 해제 (서버 정보 삭제)", fontSize = 17.sp) }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            "이번 달 테슬라 사용: ${com.mini.drivelog.data.ApiBudget.used()}번 / 무료 약 5,000번" +
                (if (Prefs.telemetryLive) "\n(지금은 차가 직접 보내줘서 거의 안 써요. 1,000번에서 멈춰요)" else "\n(3,500번부터 아껴 쓰고, 4,300번에서 다음 달까지 멈춰요)"),
            fontSize = 14.sp
        )
        Text("마지막으로 받은 차 정보: ${Prefs.lastDataSections.ifBlank { "아직 없음" }}", fontSize = 14.sp)
        val pmgr = context.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
        Text(
            "배터리 최적화 예외: " + if (pmgr.isIgnoringBatteryOptimizations(context.packageName)) "켜짐 ✅" else "꺼짐 ⚠ (폰이 잠들면 확인이 늦어져요)",
            fontSize = 14.sp
        )
        Text("최근 확인 기록:\n" + Prefs.diagLog.lines().take(15).joinToString("\n").ifBlank { "아직 없음" }, fontSize = 13.sp, lineHeight = 18.sp)
        Spacer(Modifier.height(8.dp))
        Text("배터리 크기 (모르면 그대로 두세요)", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = capacity,
                onValueChange = { capacity = it.filter { ch -> ch.isDigit() } },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.padding(horizontal = 4.dp))
            Button(onClick = {
                capacity.toDoubleOrNull()?.let {
                    Prefs.batteryCapacityKwh = it
                    message = "저장했어요."
                }
            }) { Text("저장") }
        }
        }

        Spacer(Modifier.height(16.dp))
        Text(
            "폰이 꺼져 있으면 그때 운전한 건 기록이 안 돼요.",
            fontSize = 15.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
        )

        Spacer(Modifier.height(24.dp))
        OutlinedButton(
            onClick = {
                PollService.stop(context)
                Prefs.clearTokens()
                message = "로그아웃했어요."
                onRerunWizard()
            },
            modifier = Modifier.fillMaxWidth().height(64.dp)
        ) { Text("테슬라 로그아웃", fontSize = 18.sp, fontWeight = FontWeight.Bold) }

        if (message.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Text(message, color = MaterialTheme.colorScheme.primary)
        }
    }
}

private fun buildDrivesCsv(drives: List<Drive>): String {
    val sb = StringBuilder()
    sb.append("﻿날짜,출발,도착,거리(km),최고속도(km/h),시작배터리(%),종료배터리(%),에너지추정(kWh),시작위도,시작경도,종료위도,종료경도\n")
    val dateFmt = SimpleDateFormat("yyyy-MM-dd", Locale.KOREA)
    val timeFmt = SimpleDateFormat("HH:mm", Locale.KOREA)
    for (d in drives) {
        sb.append(dateFmt.format(Date(d.startAt))).append(',')
            .append(timeFmt.format(Date(d.startAt))).append(',')
            .append(d.endAt?.let { timeFmt.format(Date(it)) } ?: "").append(',')
            .append(d.distanceKm?.let { "%.2f".format(it) } ?: "").append(',')
            .append("%.0f".format(d.maxSpeedKmh)).append(',')
            .append(if (d.startBattery >= 0) d.startBattery.toString() else "").append(',')
            .append(d.endBattery?.toString() ?: "").append(',')
            .append(d.energyKwhEst?.let { "%.2f".format(it) } ?: "").append(',')
            .append(d.startLat?.toString() ?: "").append(',')
            .append(d.startLng?.toString() ?: "").append(',')
            .append(d.endLat?.toString() ?: "").append(',')
            .append(d.endLng?.toString() ?: "").append('\n')
    }
    return sb.toString()
}
