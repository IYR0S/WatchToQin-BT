package com.w2q.watch

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import androidx.wear.compose.material.Vignette
import androidx.wear.compose.material.VignettePosition
import com.w2q.bt.BtLog
import com.w2q.bt.Diagnostics
import com.w2q.bt.FileNames
import com.w2q.bt.LinkManager
import com.w2q.bt.MediaSource

private enum class Screen { HOME, DEVICES, PICK_PHOTO, PICK_AUDIO, TRANSFERS, DIAGNOSTICS }

class MainActivity : ComponentActivity() {
    companion object {
        private const val PREFS = "w2q_watch"
        private const val KEY_LAST_MAC = "last_qin_mac"
    }

    private lateinit var link: LinkManager
    private var permTick = mutableIntStateOf(0)

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        permTick.intValue++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        link = LinkManager.get(this)
        link.setLocalName("${Build.MANUFACTURER} ${Build.MODEL}")

        val missing = missingPermissions()
        if (missing.isNotEmpty()) {
            permLauncher.launch(missing.toTypedArray())
        }

        setContent {
            MaterialTheme {
                WatchApp(
                    link = link,
                    permTick = permTick.intValue,
                    missingPermissions = { missingPermissions() },
                    requestPermissions = {
                        val m = missingPermissions()
                        if (m.isNotEmpty()) permLauncher.launch(m.toTypedArray())
                    },
                    onConnectDevice = { dev ->
                        saveLastMac(dev.address)
                        WatchTransferService.start(this)
                        link.connect(dev)
                    },
                    lastSavedMac = { loadLastMac() },
                    onKeepScreenOn = { keep ->
                        if (keep) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                )
            }
        }
    }

    private fun requiredPermissions(): List<String> = buildList {
        if (Build.VERSION.SDK_INT >= 31) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            add(Manifest.permission.READ_MEDIA_IMAGES)
            add(Manifest.permission.READ_MEDIA_AUDIO)
            add(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    private fun missingPermissions(): List<String> = requiredPermissions().filter {
        ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
    }

    private fun saveLastMac(mac: String) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_LAST_MAC, mac).apply()
    }

    private fun loadLastMac(): String? =
        getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_LAST_MAC, null)
}

private val AccentBlue = Color(0xFF3DA9FC)
private val OkGreen = Color(0xFF4CC38A)
private val ErrRed = Color(0xFFFF6B6B)
private val WarnAmber = Color(0xFFFFB74D)
private val SurfaceDark = Color(0xFF1A2026)

@Composable
private fun WatchApp(
    link: LinkManager,
    permTick: Int,
    missingPermissions: () -> List<String>,
    requestPermissions: () -> Unit,
    onConnectDevice: (BluetoothDevice) -> Unit,
    lastSavedMac: () -> String?,
    onKeepScreenOn: (Boolean) -> Unit
) {
    val ctx = LocalContext.current
    var screen by remember { mutableStateOf(Screen.HOME) }
    var snap by remember { mutableStateOf(link.snapshot()) }

    // Track state transitions for concise haptic triggers (connected / done / error).
    var lastState by remember { mutableStateOf(snap.state) }
    var lastDoneCount by remember { mutableIntStateOf(0) }
    var lastFailCount by remember { mutableIntStateOf(0) }

    DisposableEffect(link) {
        val obs = LinkManager.Observer {
            val next = link.snapshot()
            snap = next
            val doneNow = next.items.count { it.status == LinkManager.Status.DONE }
            val failNow = next.items.count { it.status == LinkManager.Status.FAILED }
            if (next.state == LinkManager.State.CONNECTED && lastState != LinkManager.State.CONNECTED) {
                WatchHaptics.onConnected(ctx)
            } else if (next.state == LinkManager.State.ERROR && lastState != LinkManager.State.ERROR) {
                WatchHaptics.onError(ctx)
            } else if (doneNow > lastDoneCount) {
                WatchHaptics.onTransferDone(ctx)
            } else if (failNow > lastFailCount) {
                WatchHaptics.onError(ctx)
            }
            lastState = next.state
            lastDoneCount = doneNow
            lastFailCount = failNow
        }
        link.addObserver(obs)
        onDispose { link.removeObserver(obs) }
    }

    LaunchedEffect(snap.activeCount()) {
        onKeepScreenOn(snap.activeCount() > 0)
    }

    BackHandler(enabled = screen != Screen.HOME) {
        screen = Screen.HOME
    }

    when (screen) {
        Screen.HOME -> HomeScreen(
            snap = snap,
            missingPerms = remember(permTick) { missingPermissions() },
            requestPermissions = requestPermissions,
            lastSavedMac = lastSavedMac(),
            link = link,
            onConnectDevice = onConnectDevice,
            onNavigate = { screen = it }
        )
        Screen.DEVICES -> DevicePickerScreen(
            link = link,
            onPick = { dev ->
                onConnectDevice(dev)
                screen = Screen.HOME
            }
        )
        Screen.PICK_PHOTO -> MediaPickerScreen(
            kind = FileNames.Kind.IMAGE,
            onSend = { entry ->
                link.send(entry)
                screen = Screen.TRANSFERS
            }
        )
        Screen.PICK_AUDIO -> MediaPickerScreen(
            kind = FileNames.Kind.AUDIO,
            onSend = { entry ->
                link.send(entry)
                screen = Screen.TRANSFERS
            }
        )
        Screen.TRANSFERS -> TransfersScreen(link = link, snap = snap)
        Screen.DIAGNOSTICS -> DiagnosticsScreen(
            missingPerms = remember(permTick) { missingPermissions() }
        )
    }
}

@Composable
private fun HomeScreen(
    snap: LinkManager.Snapshot,
    missingPerms: List<String>,
    requestPermissions: () -> Unit,
    lastSavedMac: String?,
    link: LinkManager,
    onConnectDevice: (BluetoothDevice) -> Unit,
    onNavigate: (Screen) -> Unit
) {
    val ctx = LocalContext.current
    val listState = rememberScalingLazyListState()
    val connected = snap.state == LinkManager.State.CONNECTED

    val statusText = when (snap.state) {
        LinkManager.State.CONNECTED -> stringResource(R.string.state_connected, snap.peer ?: "QIN")
        LinkManager.State.CONNECTING -> stringResource(R.string.state_connecting)
        LinkManager.State.BT_OFF -> stringResource(R.string.state_bt_off)
        LinkManager.State.ERROR -> stringResource(R.string.state_error)
        else -> stringResource(R.string.state_idle)
    }
    val statusColor = when (snap.state) {
        LinkManager.State.CONNECTED -> OkGreen
        LinkManager.State.CONNECTING -> AccentBlue
        LinkManager.State.ERROR, LinkManager.State.BT_OFF -> ErrRed
        else -> Color.LightGray
    }

    Scaffold(
        timeText = { TimeText() },
        vignette = { Vignette(vignettePosition = VignettePosition.TopAndBottom) },
        positionIndicator = { PositionIndicator(scalingLazyListState = listState) }
    ) {
        ScalingLazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
            state = listState,
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            item {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(horizontal = 12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.app_name),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                    Text(
                        text = statusText,
                        fontSize = 12.sp,
                        color = statusColor,
                        textAlign = TextAlign.Center,
                        maxLines = 2
                    )
                    val hint = Diagnostics.hintFor(ctx, snap.detail)
                    if (hint != null && snap.state == LinkManager.State.ERROR) {
                        Text(
                            text = hint,
                            fontSize = 11.sp,
                            color = WarnAmber,
                            textAlign = TextAlign.Center,
                            maxLines = 3
                        )
                    }
                }
            }

            if (missingPerms.isNotEmpty()) {
                item {
                    ActionChip(
                        label = stringResource(R.string.btn_grant_perms),
                        color = ErrRed,
                        onClick = requestPermissions
                    )
                }
            }

            if (!connected && lastSavedMac != null) {
                item {
                    ActionChip(
                        label = stringResource(R.string.btn_reconnect_qin),
                        color = AccentBlue,
                        onClick = {
                            val dev = link.adapter()?.getRemoteDevice(lastSavedMac)
                            if (dev != null) onConnectDevice(dev)
                        }
                    )
                }
            }

            item {
                ActionChip(
                    label = if (connected) stringResource(R.string.btn_disconnect)
                    else stringResource(R.string.btn_find_qin),
                    color = if (connected) SurfaceDark else AccentBlue,
                    onClick = {
                        if (connected) {
                            link.disconnect("user disconnected")
                            WatchTransferService.stop(ctx)
                        } else {
                            onNavigate(Screen.DEVICES)
                        }
                    }
                )
            }

            if (connected) {
                item {
                    ActionChip(
                        label = stringResource(R.string.btn_send_photos),
                        color = OkGreen,
                        onClick = { onNavigate(Screen.PICK_PHOTO) }
                    )
                }
                item {
                    ActionChip(
                        label = stringResource(R.string.btn_send_audio),
                        color = OkGreen,
                        onClick = { onNavigate(Screen.PICK_AUDIO) }
                    )
                }
            }

            item {
                val active = snap.activeCount()
                val label = if (active > 0) stringResource(R.string.btn_transfers_n, active)
                else stringResource(R.string.btn_transfers)
                ActionChip(
                    label = label,
                    color = SurfaceDark,
                    onClick = { onNavigate(Screen.TRANSFERS) }
                )
            }

            item {
                ActionChip(
                    label = stringResource(R.string.btn_diagnostics),
                    color = SurfaceDark,
                    onClick = { onNavigate(Screen.DIAGNOSTICS) }
                )
            }
        }
    }
}

@SuppressLint("MissingPermission")
@Composable
private fun DevicePickerScreen(
    link: LinkManager,
    onPick: (BluetoothDevice) -> Unit
) {
    val ctx = LocalContext.current
    val adapter = link.adapter()
    val found = remember { mutableStateListOf<BluetoothDevice>() }
    var scanning by remember { mutableStateOf(false) }
    val listState = rememberScalingLazyListState()

    fun addUnique(d: BluetoothDevice) {
        if (found.none { it.address == d.address }) found.add(d)
    }

    LaunchedEffect(adapter) {
        try {
            adapter?.bondedDevices?.forEach { addUnique(it) }
        } catch (_: SecurityException) {
            // handled by diagnostics
        }
    }

    DisposableEffect(adapter) {
        val rx = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    BluetoothDevice.ACTION_FOUND -> {
                        val d = if (Build.VERSION.SDK_INT >= 33) {
                            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                        } else {
                            @Suppress("DEPRECATION")
                            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                        }
                        if (d != null) addUnique(d)
                    }
                    BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> scanning = false
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
        }
        ContextCompat.registerReceiver(ctx, rx, filter, ContextCompat.RECEIVER_EXPORTED)
        try {
            if (adapter != null && adapter.isEnabled) {
                if (adapter.isDiscovering) adapter.cancelDiscovery()
                scanning = adapter.startDiscovery()
            }
        } catch (e: SecurityException) {
            BtLog.w("discovery denied", e)
        }
        onDispose {
            try {
                if (adapter?.isDiscovering == true) adapter.cancelDiscovery()
            } catch (_: SecurityException) {}
            try {
                ctx.unregisterReceiver(rx)
            } catch (_: IllegalArgumentException) {}
        }
    }

    Scaffold(
        timeText = { TimeText() },
        positionIndicator = { PositionIndicator(scalingLazyListState = listState) }
    ) {
        ScalingLazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
            state = listState,
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            item {
                Text(
                    text = if (scanning) stringResource(R.string.scanning_qin)
                    else stringResource(R.string.pick_device_title),
                    fontSize = 13.sp,
                    color = AccentBlue,
                    textAlign = TextAlign.Center
                )
            }
            if (found.isEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.no_devices_tip),
                        fontSize = 11.sp,
                        color = Color.Gray,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 12.dp)
                    )
                }
            }
            items(found, key = { it.address }) { dev ->
                val name = try { dev.name ?: dev.address } catch (_: SecurityException) { dev.address }
                Chip(
                    modifier = Modifier.fillMaxWidth(0.92f),
                    onClick = { onPick(dev) },
                    colors = ChipDefaults.secondaryChipColors(backgroundColor = SurfaceDark),
                    label = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    secondaryLabel = { Text(dev.address, fontSize = 10.sp, color = Color.Gray) }
                )
            }
        }
    }
}

@Composable
private fun MediaPickerScreen(
    kind: FileNames.Kind,
    onSend: (MediaSource.Entry) -> Unit
) {
    val ctx = LocalContext.current
    val itemsList = remember(kind) { MediaSource.list(ctx, kind, 150) }
    val listState = rememberScalingLazyListState()

    Scaffold(
        timeText = { TimeText() },
        positionIndicator = { PositionIndicator(scalingLazyListState = listState) }
    ) {
        ScalingLazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
            state = listState,
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            item {
                Text(
                    text = stringResource(
                        if (kind == FileNames.Kind.AUDIO) R.string.pick_audio_title
                        else R.string.pick_photos_title
                    ),
                    fontSize = 13.sp,
                    color = OkGreen
                )
            }
            if (itemsList.isEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.pick_empty),
                        fontSize = 12.sp,
                        color = Color.Gray,
                        textAlign = TextAlign.Center
                    )
                }
            }
            items(itemsList, key = { it.uri.toString() }) { entry ->
                val warn = FileNames.unsupportedOnKitKat(entry.name(), entry.mime())
                val sub = FileNames.humanSize(entry.size()) + if (warn) " · ⚠ 4.4" else ""
                Chip(
                    modifier = Modifier.fillMaxWidth(0.92f),
                    onClick = { onSend(entry) },
                    colors = ChipDefaults.secondaryChipColors(backgroundColor = SurfaceDark),
                    label = { Text(entry.name(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    secondaryLabel = {
                        Text(sub, fontSize = 10.sp, color = if (warn) WarnAmber else Color.Gray)
                    }
                )
            }
        }
    }
}

@Composable
private fun TransfersScreen(link: LinkManager, snap: LinkManager.Snapshot) {
    val listState = rememberScalingLazyListState()
    Scaffold(
        timeText = { TimeText() },
        positionIndicator = { PositionIndicator(scalingLazyListState = listState) }
    ) {
        ScalingLazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
            state = listState,
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            item {
                Text(stringResource(R.string.btn_transfers), fontSize = 13.sp, color = AccentBlue)
            }
            if (snap.failedOutgoing() > 0 && link.isConnected()) {
                item {
                    ActionChip(
                        label = stringResource(R.string.btn_retry_failed, snap.failedOutgoing()),
                        color = WarnAmber,
                        onClick = { link.retryFailed() }
                    )
                }
            }
            if (snap.items.isEmpty()) {
                item {
                    Text(stringResource(R.string.no_transfers), fontSize = 12.sp, color = Color.Gray)
                }
            }
            items(snap.items) { it ->
                val arrow = if (it.dir == LinkManager.Dir.OUT) "⬆ " else "⬇ "
                val st = when (it.status) {
                    LinkManager.Status.QUEUED -> "…"
                    LinkManager.Status.RUNNING -> "${it.percent()}%"
                    LinkManager.Status.DONE -> "✔"
                    LinkManager.Status.FAILED -> "✖"
                }
                val color = when (it.status) {
                    LinkManager.Status.DONE -> OkGreen
                    LinkManager.Status.FAILED -> ErrRed
                    else -> Color.White
                }
                Chip(
                    modifier = Modifier.fillMaxWidth(0.92f),
                    onClick = {
                        if (it.status == LinkManager.Status.RUNNING || it.status == LinkManager.Status.QUEUED) {
                            link.cancel(it)
                        }
                    },
                    colors = ChipDefaults.secondaryChipColors(backgroundColor = SurfaceDark),
                    label = {
                        Text("$arrow${it.name}", maxLines = 1, overflow = TextOverflow.Ellipsis, color = color)
                    },
                    secondaryLabel = {
                        val detail = if (it.status == LinkManager.Status.FAILED && it.message.isNotEmpty()) {
                            "$st · ${it.message}"
                        } else {
                            "${FileNames.humanSize(it.size)} · $st"
                        }
                        Text(detail, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                )
            }
        }
    }
}

@Composable
private fun DiagnosticsScreen(missingPerms: List<String>) {
    val ctx = LocalContext.current
    val checks = remember(missingPerms) { Diagnostics.run(ctx, missingPerms, false) }
    val logs = remember { BtLog.snapshot().take(20) }
    val listState = rememberScalingLazyListState()

    Scaffold(
        timeText = { TimeText() },
        positionIndicator = { PositionIndicator(scalingLazyListState = listState) }
    ) {
        ScalingLazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
            state = listState,
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            item {
                Text(stringResource(R.string.btn_diagnostics), fontSize = 13.sp, color = AccentBlue)
            }
            items(checks) { c ->
                val icon = when (c.level) {
                    Diagnostics.Level.OK -> "✔ "
                    Diagnostics.Level.WARN -> "⚠ "
                    Diagnostics.Level.FAIL -> "✖ "
                }
                val col = when (c.level) {
                    Diagnostics.Level.OK -> OkGreen
                    Diagnostics.Level.WARN -> WarnAmber
                    Diagnostics.Level.FAIL -> ErrRed
                }
                Text(
                    text = icon + c.text,
                    fontSize = 11.sp,
                    color = col,
                    modifier = Modifier.fillMaxWidth(0.9f)
                )
            }
            item { Spacer(Modifier.height(6.dp)) }
            items(logs) { line ->
                Text(
                    text = line,
                    fontSize = 9.sp,
                    color = Color.Gray,
                    modifier = Modifier.fillMaxWidth(0.9f)
                )
            }
        }
    }
}

@Composable
private fun ActionChip(label: String, color: Color, onClick: () -> Unit) {
    Chip(
        modifier = Modifier.fillMaxWidth(0.92f),
        onClick = onClick,
        colors = ChipDefaults.primaryChipColors(
            backgroundColor = color,
            contentColor = if (color == SurfaceDark) Color.White else Color.Black
        ),
        label = {
            Text(
                text = label,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    )
}
