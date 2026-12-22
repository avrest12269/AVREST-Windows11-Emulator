package com.example.ui.screens

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Mouse
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.example.data.AudioBackend
import com.example.data.BootOrder
import com.example.data.HostSettings
import com.example.data.IsoImageEntity
import com.example.data.IsoKind
import com.example.data.PreflightIssue
import com.example.data.VmEntity
import com.example.data.VmLogEntity
import com.example.data.VmSnapshotEntity
import com.example.data.VmState
import com.example.ui.components.DiagnosticNoticeBanner
import com.example.ui.components.FluentGradientButton
import com.example.ui.components.MicaCard
import com.example.ui.components.StatusPill
import com.example.ui.components.VmStateBadge
import com.example.ui.components.WindowsReadinessChecklistCard
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.StatusAmber
import com.example.ui.theme.StatusEmerald
import com.example.ui.theme.StatusRose
import com.example.vm.HostHardwareMonitor
import com.example.vm.HostHardwareSnapshot
import com.example.vm.IsoValidator
import com.example.vm.Qcow2Creator
import com.example.vm.QemuEngine
import com.example.vm.ReadinessItem
import com.example.vm.VmRuntimeHub
import com.example.vm.VncConnectionState
import com.example.vm.X11Keysyms
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun VmConsoleScreen(
    vm: VmEntity,
    hardware: HostHardwareSnapshot,
    images: List<IsoImageEntity>,
    logs: List<VmLogEntity>,
    snapshots: List<VmSnapshotEntity>,
    preflightIssues: List<PreflightIssue>,
    qemuCommand: String,
    hostSettings: HostSettings,
    onBack: () -> Unit,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onShutdown: () -> Unit,
    onStop: () -> Unit,
    onReset: () -> Unit,
    onUpdateVm: (VmEntity) -> Unit,
    onImportAndAttach: (IsoKind) -> Unit,
    onStageImage: (IsoImageEntity) -> Unit,
    onVerifyRepairFirmware: () -> Unit,
    onSaveCheckpoint: (String, String) -> Unit,
    onClearLogs: () -> Unit,
    onAskAi: (String) -> Unit,
    onOpenDocs: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val scope = rememberCoroutineScope()

    val state = runCatching { VmState.valueOf(vm.state) }.getOrDefault(VmState.STOPPED)
    val vncClient by VmRuntimeHub.activeVncClient.collectAsState()
    val vncFrame by (vncClient?.frame ?: remember { MutableStateFlow(null) }).collectAsState()
    val vncState by (vncClient?.state ?: remember { MutableStateFlow<VncConnectionState>(VncConnectionState.Disconnected) }).collectAsState()
    val receivedFrameCount by (vncClient?.receivedFrameCount ?: remember { MutableStateFlow(0) }).collectAsState()
    val lastExitCodes by VmRuntimeHub.lastExitCodes.collectAsState()
    val guestOutputVerifiedMap by VmRuntimeHub.guestOutputVerified.collectAsState()
    val physicalStorageMap by VmRuntimeHub.physicalStorage.collectAsState()

    val lastExitCode = lastExitCodes[vm.id]
    val liveStorage = physicalStorageMap[vm.id]
    val isProcessAlive = state == VmState.RUNNING && VmRuntimeHub.getProcess(vm.id)?.isAlive == true
    val hasGuestOutput = (guestOutputVerifiedMap[vm.id] == true) || receivedFrameCount > 0
    val attachedIso = images.firstOrNull { it.id == vm.attachedIsoId }

    val readinessItems = remember(context, vm, attachedIso, hardware, lastExitCode, hasGuestOutput, isProcessAlive) {
        QemuEngine.evaluateWin11Readiness(
            context = context,
            vm = vm,
            attachedIso = attachedIso,
            hardware = hardware,
            lastExitCode = lastExitCode,
            hasGuestOutput = hasGuestOutput,
            isProcessAlive = isProcessAlive
        )
    }

    val handleReadinessAction: (String) -> Unit = { itemId ->
        when (itemId) {
            "ram" -> {
                val ramCheck = QemuEngine.validateAndClampRam(vm.ramMb, hardware)
                onUpdateVm(vm.copy(ramMb = ramCheck.clampedRamMb, lastErrorCode = if (vm.lastErrorCode == "ERR_LOW_RAM") null else vm.lastErrorCode))
            }
            "iso" -> {
                if (attachedIso != null && attachedIso.isHeaderValid && QemuEngine.resolveRealIsoPath(attachedIso) == null) {
                    onStageImage(attachedIso)
                } else {
                    onImportAndAttach(IsoKind.WINDOWS_11_ISO)
                }
            }
            "uefi", "efivars" -> onVerifyRepairFirmware()
        }
    }

    var isLandscape by remember { mutableStateOf(hostSettings.autoLandscapeConsole) }
    var directTouchMode by remember { mutableStateOf(hostSettings.directTouchMode) }
    var showKeyboardBar by remember { mutableStateOf(false) }
    var typedInput by remember { mutableStateOf("") }
    var selectedTab by remember { mutableIntStateOf(0) } // 0 = Display, 1 = Preflight & Logs, 2 = Config
    var dragLock by remember { mutableStateOf(false) }
    var pointerX by remember { mutableFloatStateOf(0.5f) }
    var pointerY by remember { mutableFloatStateOf(0.5f) }

    DisposableEffect(isLandscape) {
        activity?.let { act ->
            act.requestedOrientation = if (isLandscape) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
            val controller = WindowCompat.getInsetsController(act.window, act.window.decorView)
            if (isLandscape) {
                controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            activity?.let { act ->
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                val controller = WindowCompat.getInsetsController(act.window, act.window.decorView)
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    BackHandler {
        if (isLandscape) isLandscape = false else onBack()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        // Top Console Toolbar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { if (isLandscape) isLandscape = false else onBack() }) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back to VMs")
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    vm.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "${vm.cpuCores}c • ${vm.ramMb}MB • VNC:${vm.vncPort}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            VmStateBadge(state)
            IconButton(
                onClick = { isLandscape = !isLandscape },
                modifier = Modifier.testTag("console_landscape_toggle")
            ) {
                Icon(
                    Icons.Rounded.ScreenRotation,
                    contentDescription = "Toggle Landscape Mode",
                    tint = if (isLandscape) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(
                onClick = { showKeyboardBar = !showKeyboardBar },
                modifier = Modifier.testTag("console_keyboard_toggle")
            ) {
                Icon(
                    Icons.Rounded.Keyboard,
                    contentDescription = "Toggle Virtual Keyboard",
                    tint = if (showKeyboardBar) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Lifecycle Action Strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            LazyRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                when (state) {
                    VmState.STOPPED, VmState.ERROR -> {
                        item {
                            FluentGradientButton(
                                text = "Boot VM",
                                icon = Icons.Rounded.PlayArrow,
                                onClick = onStart,
                                modifier = Modifier
                                    .height(40.dp)
                                    .testTag("console_boot_btn")
                            )
                        }
                    }
                    VmState.RUNNING -> {
                        item {
                            OutlinedButton(
                                onClick = onPause,
                                modifier = Modifier.minimumInteractiveComponentSize().height(40.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp)
                            ) {
                                Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Pause")
                            }
                        }
                        item {
                            OutlinedButton(
                                onClick = onReset,
                                modifier = Modifier.minimumInteractiveComponentSize().height(40.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp)
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Reset")
                            }
                        }
                        item {
                            OutlinedButton(
                                onClick = onShutdown,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .height(40.dp)
                                    .testTag("console_shutdown_btn"),
                                contentPadding = PaddingValues(horizontal = 10.dp)
                            ) {
                                Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null, tint = StatusAmber, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Shutdown", color = StatusAmber)
                            }
                        }
                        item {
                            OutlinedButton(
                                onClick = onStop,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .height(40.dp)
                                    .testTag("console_force_stop_btn"),
                                contentPadding = PaddingValues(horizontal = 10.dp)
                            ) {
                                Icon(Icons.Rounded.Stop, contentDescription = null, tint = StatusRose, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Force Stop", color = StatusRose)
                            }
                        }
                    }
                    VmState.PAUSED -> {
                        item {
                            FluentGradientButton(
                                text = "Resume",
                                icon = Icons.Rounded.PlayArrow,
                                onClick = onResume,
                                modifier = Modifier.height(40.dp)
                            )
                        }
                        item {
                            OutlinedButton(
                                onClick = onStop,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .height(40.dp)
                                    .testTag("console_force_stop_btn"),
                                contentPadding = PaddingValues(horizontal = 10.dp)
                            ) {
                                Icon(Icons.Rounded.Stop, contentDescription = null, tint = StatusRose, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Force Stop", color = StatusRose)
                            }
                        }
                    }
                    else -> {
                        item {
                            StatusPill(state.label, MaterialTheme.colorScheme.tertiary)
                        }
                    }
                }
            }
            IconButton(
                onClick = { directTouchMode = !directTouchMode },
                modifier = Modifier.testTag("console_touch_mode_toggle")
            ) {
                Icon(
                    if (directTouchMode) Icons.Rounded.TouchApp else Icons.Rounded.Mouse,
                    contentDescription = if (directTouchMode) "Direct Touch Mode" else "Trackpad Mouse Mode",
                    tint = MaterialTheme.colorScheme.primary
                )
            }
            IconButton(onClick = {
                onAskAi("Help troubleshoot booting '${vm.name}'. Current error: ${vm.lastErrorCode ?: "none"} ${vm.lastErrorMessage ?: ""}.")
            }) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = "Ask AI", tint = MaterialTheme.colorScheme.secondary)
            }
        }

        if (!isLandscape) {
            PrimaryTabRow(selectedTabIndex = selectedTab) {
                Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("Display") })
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("Logs (${preflightIssues.count { it.isBlocker }})") }
                )
                Tab(selected = selectedTab == 2, onClick = { selectedTab = 2 }, text = { Text("Config") })
            }
        }

        // Main Console Content Area
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (isLandscape || selectedTab == 0) {
                Column(modifier = Modifier.fillMaxSize()) {
                    // Display viewport (real VNC framebuffer OR honest preflight diagnostics)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .background(Color(0xFF03060D))
                            .pointerInput(directTouchMode, vncClient, dragLock) {
                                detectTapGestures { offset ->
                                    val nx = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                    val ny = (offset.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                    pointerX = nx
                                    pointerY = ny
                                    scope.launch {
                                        vncClient?.sendPointer(nx, ny, 1)
                                        vncClient?.sendPointer(nx, ny, if (dragLock) 1 else 0)
                                    }
                                }
                            }
                            .pointerInput(directTouchMode, vncClient, dragLock) {
                                detectDragGestures { change, dragAmount ->
                                    change.consume()
                                    if (directTouchMode) {
                                        pointerX = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                        pointerY = (change.position.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                    } else {
                                        pointerX = (pointerX + dragAmount.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                        pointerY = (pointerY + dragAmount.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                    }
                                    scope.launch {
                                        vncClient?.sendPointer(pointerX, pointerY, if (dragLock) 1 else 0)
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        val activeBitmap = vncFrame
                        if (activeBitmap != null && state == VmState.RUNNING && receivedFrameCount > 0) {
                            Image(
                                bitmap = activeBitmap,
                                contentDescription = "Live QEMU Guest VNC Display",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            // HONEST DIAGNOSTIC DISPLAY — NEVER A FAKE WINDOWS DESKTOP
                            val blockers = preflightIssues.filter { it.isBlocker }
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                item {
                                    Spacer(Modifier.height(6.dp))
                                    Icon(
                                        imageVector = if (blockers.isNotEmpty() || (lastExitCode != null && lastExitCode != 0)) {
                                            Icons.Rounded.WarningAmber
                                        } else {
                                            Icons.Rounded.Terminal
                                        },
                                        contentDescription = null,
                                        tint = if (blockers.isNotEmpty() || (lastExitCode != null && lastExitCode != 0)) {
                                            StatusAmber
                                        } else {
                                            MaterialTheme.colorScheme.tertiary
                                        },
                                        modifier = Modifier.size(38.dp)
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        text = when {
                                            state == VmState.RUNNING && vncState is VncConnectionState.Connecting -> {
                                                val attempt = (vncState as VncConnectionState.Connecting).attempt
                                                "Connecting to QEMU VNC (attempt $attempt, 127.0.0.1:${vm.vncPort})…"
                                            }
                                            vncState is VncConnectionState.Failed ->
                                                "VNC Connection Failed: ${(vncState as VncConnectionState.Failed).reason}"
                                            state == VmState.RUNNING ->
                                                "QEMU Running — Waiting for Real Guest Output ($receivedFrameCount frames)"
                                            lastExitCode != null && lastExitCode != 0 ->
                                                "QEMU Exited With Error Code $lastExitCode"
                                            lastExitCode == 0 && !hasGuestOutput ->
                                                "QEMU Exited (Code 0) — No Guest Output Verified"
                                            blockers.isNotEmpty() ->
                                                "Real Guest Boot Blocked (${blockers.size} Blocker${if (blockers.size > 1) "s" else ""})"
                                            else ->
                                                "Windows 11 Not Booted Yet — Ready to Launch QEMU"
                                        },
                                        style = MaterialTheme.typography.titleMedium,
                                        color = if (vncState is VncConnectionState.Failed || (lastExitCode != null && lastExitCode != 0)) {
                                            StatusRose
                                        } else {
                                            Color.White
                                        }
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        item {
                                            StatusPill(
                                                label = when {
                                                    isProcessAlive -> "PROC: ALIVE"
                                                    lastExitCode != null -> "EXIT: $lastExitCode"
                                                    else -> "PROC: STOPPED"
                                                },
                                                accent = when {
                                                    isProcessAlive -> StatusEmerald
                                                    lastExitCode != null && lastExitCode != 0 -> StatusRose
                                                    else -> StatusAmber
                                                }
                                            )
                                        }
                                        item {
                                            StatusPill(
                                                label = "FRAMES: $receivedFrameCount",
                                                accent = if (receivedFrameCount > 0) StatusEmerald else StatusAmber
                                            )
                                        }
                                        item {
                                            StatusPill(
                                                label = if (hasGuestOutput) "GUEST: VERIFIED" else "NO GUEST OUTPUT",
                                                accent = if (hasGuestOutput) StatusEmerald else StatusRose
                                            )
                                        }
                                        item {
                                            val diskBytes = liveStorage?.qcow2PhysicalBytes
                                                ?: File(vm.diskPath).takeIf { it.exists() }?.length()
                                                ?: 0L
                                            val freeGb = liveStorage?.freeStorageGb ?: hardware.freeStorageGb
                                            StatusPill(
                                                label = "DISK: ${HostHardwareMonitor.formatBytes(diskBytes)} • ${String.format(Locale.US, "%.1f", freeGb)}GB FREE",
                                                accent = when {
                                                    freeGb < QemuEngine.CRITICAL_STORAGE_STOP_GB -> StatusRose
                                                    freeGb < QemuEngine.MIN_WIN11_INSTALL_FREE_GB -> StatusAmber
                                                    else -> StatusEmerald
                                                }
                                            )
                                        }
                                    }
                                    val liveFreeGb = liveStorage?.freeStorageGb ?: hardware.freeStorageGb
                                    if (liveFreeGb < QemuEngine.CRITICAL_STORAGE_WARN_GB) {
                                        Spacer(Modifier.height(6.dp))
                                        DiagnosticNoticeBanner(
                                            title = if (liveFreeGb < QemuEngine.CRITICAL_STORAGE_STOP_GB) {
                                                "CRITICAL STORAGE — VM Will Pause (<1.0 GB Free)"
                                            } else {
                                                "Critically Low Physical Storage (${String.format(Locale.US, "%.1f", liveFreeGb)} GB Free)"
                                            },
                                            body = "Sparse QCOW2 stops safely if free Android storage falls below 1.0 GB. Free device space before installing Windows updates.",
                                            isWarning = true
                                        )
                                    }
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        text = if (vncState is VncConnectionState.Failed) {
                                            "Check the Logs tab for QEMU stderr output or confirm port ${vm.vncPort} is listening on loopback."
                                        } else {
                                            "No simulated Windows desktop is ever rendered here. Actual guest frames appear only once QEMU sends real RFB/VNC pixels."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                item {
                                    WindowsReadinessChecklistCard(
                                        items = readinessItems,
                                        onQuickAction = handleReadinessAction
                                    )
                                }
                                items(blockers) { issue ->
                                    MicaCard(alpha = 0.9f) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = StatusRose, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(8.dp))
                                            Text("[${issue.code}] ${issue.title}", style = MaterialTheme.typography.titleSmall, color = StatusRose)
                                        }
                                        Spacer(Modifier.height(4.dp))
                                        Text(issue.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Spacer(Modifier.height(4.dp))
                                        Text("Fix: ${issue.remediation}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
                                    }
                                }
                                item {
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        OutlinedButton(onClick = onOpenDocs) {
                                            Text("Build Guide")
                                        }
                                        OutlinedButton(onClick = { onImportAndAttach(IsoKind.WINDOWS_11_ISO) }) {
                                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("Attach ISO")
                                        }
                                        OutlinedButton(onClick = {
                                            onAskAi("Explain how to fix these preflight issues for '${vm.name}': ${blockers.joinToString { it.code }}")
                                        }) {
                                            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("Fix with AI")
                                        }
                                    }
                                }
                            }
                        }

                        // Subtle coordinate + mode overlay in bottom corner when running
                        if (state == VmState.RUNNING) {
                            Surface(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(8.dp),
                                shape = RoundedCornerShape(8.dp),
                                color = Color(0xAA070B14)
                            ) {
                                Text(
                                    "${if (directTouchMode) "TOUCH" else "MOUSE"} ${(pointerX * 100).toInt()}%,${(pointerY * 100).toInt()}%",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                    color = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }

                    // Virtual Mouse Button Bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        KeyCapChip("LMB") {
                            scope.launch {
                                vncClient?.sendPointer(pointerX, pointerY, 1)
                                vncClient?.sendPointer(pointerX, pointerY, 0)
                            }
                        }
                        KeyCapChip("RMB") {
                            scope.launch {
                                vncClient?.sendPointer(pointerX, pointerY, 4)
                                vncClient?.sendPointer(pointerX, pointerY, 0)
                            }
                        }
                        KeyCapChip(if (dragLock) "DRAG ON" else "DRAG", active = dragLock) {
                            dragLock = !dragLock
                        }
                        KeyCapChip("CTRL+ALT+DEL") {
                            scope.launch { vncClient?.sendKeyCombo(listOf(0xFFE3, 0xFFE9, 0xFFFF)) }
                        }
                        KeyCapChip("SHIFT+F10") {
                            scope.launch { vncClient?.sendKeyCombo(listOf(0xFFE1, 0xFFC7)) }
                        }
                    }
                }
            } else if (selectedTab == 1) {
                // Preflight & Serial Console Logs
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item {
                        MicaCard {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text("QEMU Command Line", style = MaterialTheme.typography.titleSmall)
                                IconButton(onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(ClipData.newPlainText("QEMU Command", qemuCommand))
                                }) {
                                    Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy Command", modifier = Modifier.size(18.dp))
                                }
                            }
                            Text(
                                qemuCommand,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                    }
                    item {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Serial & Engine Log (${logs.size})", style = MaterialTheme.typography.titleSmall)
                            OutlinedButton(onClick = onClearLogs) { Text("Clear") }
                        }
                    }
                    if (logs.isEmpty()) {
                        item {
                            Text("No logs recorded yet. Tap 'Boot VM' to run preflight checks and stream engine output.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else {
                        items(logs, key = { it.id }) { log ->
                            val color = when (log.level) {
                                "ERROR" -> StatusRose
                                "WARN" -> StatusAmber
                                "QEMU" -> MaterialTheme.colorScheme.tertiary
                                "QMP" -> MaterialTheme.colorScheme.secondary
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            Text(
                                text = "${formatTime(log.timestamp)} [${log.level}] ${log.message}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                color = color
                            )
                        }
                    }
                }
            } else {
                // Config & Checkpoints Tab
                VmConfigEditorTab(
                    vm = vm,
                    images = images,
                    snapshots = snapshots,
                    readinessItems = readinessItems,
                    onQuickAction = handleReadinessAction,
                    onUpdateVm = onUpdateVm,
                    onImportAndAttach = onImportAndAttach,
                    onStageImage = onStageImage,
                    onVerifyRepairFirmware = onVerifyRepairFirmware,
                    onSaveCheckpoint = onSaveCheckpoint
                )
            }
        }

        // Virtual Keyboard Overlay Bar
        if (showKeyboardBar) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val keys = listOf(
                        "ESC" to 0xFF1B, "WIN" to 0xFFEB, "TAB" to 0xFF09,
                        "ENTER" to 0xFF0D, "BKSP" to 0xFF08, "F2" to 0xFFBF,
                        "F8" to 0xFFC5, "F10" to 0xFFC7, "F12" to 0xFFC9,
                        "↑" to 0xFF52, "↓" to 0xFF54, "←" to 0xFF51, "→" to 0xFF53
                    )
                    items(keys) { (label, sym) ->
                        KeyCapChip(label) { scope.launch { vncClient?.tapKey(sym) } }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedTextField(
                        value = typedInput,
                        onValueChange = { typedInput = it },
                        placeholder = { Text("Send text to guest keyboard…") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = {
                        val textToSend = typedInput
                        typedInput = ""
                        scope.launch {
                            textToSend.forEach { ch ->
                                vncClient?.tapKey(X11Keysyms.fromChar(ch))
                            }
                        }
                    }) {
                        Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Send Keys", tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}

@Composable
private fun VmConfigEditorTab(
    vm: VmEntity,
    images: List<IsoImageEntity>,
    snapshots: List<VmSnapshotEntity>,
    readinessItems: List<ReadinessItem>,
    onQuickAction: (String) -> Unit,
    onUpdateVm: (VmEntity) -> Unit,
    onImportAndAttach: (IsoKind) -> Unit,
    onStageImage: (IsoImageEntity) -> Unit,
    onVerifyRepairFirmware: () -> Unit,
    onSaveCheckpoint: (String, String) -> Unit
) {
    val context = LocalContext.current
    var checkpointLabel by remember { mutableStateOf("") }
    val bootOrder = runCatching { BootOrder.valueOf(vm.bootOrder) }.getOrDefault(BootOrder.ISO_FIRST)
    val audioBackend = runCatching { AudioBackend.valueOf(vm.audioBackend) }.getOrDefault(AudioBackend.NONE)
    val osIsos = images.filter { it.kind == IsoKind.WINDOWS_11_ISO.name || it.kind == IsoKind.OTHER_ISO.name }
    val fwVerify = remember(vm.efiVarsPath, images) { QemuEngine.verifyBundledFirmware(context) }
    val vmVarsValid = remember(vm.efiVarsPath, images) { QemuEngine.verifyVmEfiVars(vm.efiVarsPath) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            WindowsReadinessChecklistCard(
                items = readinessItems,
                onQuickAction = onQuickAction
            )
        }
        item {
            MicaCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Memory, Boot Order & Firmware", style = MaterialTheme.typography.titleSmall)
                    StatusPill("RUNTIME ${formatDuration(vm.totalRunSeconds)}", MaterialTheme.colorScheme.tertiary)
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Allocated RAM: ${vm.ramMb} MB (${if (vm.ramMb <= QemuEngine.DEFAULT_SAFE_RAM_MB) "Safe default" else "Above 1024 MB safe default"})",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (vm.ramMb <= QemuEngine.DEFAULT_SAFE_RAM_MB) StatusEmerald else StatusAmber,
                        modifier = Modifier.weight(1f)
                    )
                    if (vm.ramMb > QemuEngine.DEFAULT_SAFE_RAM_MB) {
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = { onUpdateVm(vm.copy(ramMb = QemuEngine.DEFAULT_SAFE_RAM_MB)) },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("console_set_safe_ram_btn")
                        ) {
                            Text("Set 1024 MB")
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text("Boot Order", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(4.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(BootOrder.entries) { order ->
                        FilterChip(
                            selected = bootOrder == order,
                            onClick = { onUpdateVm(vm.copy(bootOrder = order.name)) },
                            label = { Text(order.label.substringBefore(" ")) }
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text("Virtual Audio Backend", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(4.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(AudioBackend.entries) { audio ->
                        FilterChip(
                            selected = audioBackend == audio,
                            onClick = { onUpdateVm(vm.copy(audioBackend = audio.name)) },
                            label = { Text(audio.label.substringBefore(" (")) }
                        )
                    }
                }
                Text(
                    audioBackend.subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "UEFI: ${if (fwVerify.isOfficialBundled) "QEMU_EFI.fd OK (64 MiB)" else if (fwVerify.isReadyForBoot) "Custom 64 MiB OK" else "MISSING / INVALID"}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                            color = if (fwVerify.isReadyForBoot) StatusEmerald else StatusRose
                        )
                        Text(
                            "NVRAM: ${if (vmVarsValid) "efivars.fd OK (64 MiB)" else "MISSING / INVALID"}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                            color = if (vmVarsValid) StatusEmerald else StatusRose
                        )
                    }
                    OutlinedButton(
                        onClick = onVerifyRepairFirmware,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("console_verify_uefi_btn")
                    ) {
                        Text("Verify & Repair")
                    }
                }
            }
        }
        item {
            MicaCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("ISO Attachment & Validation", style = MaterialTheme.typography.titleSmall)
                    OutlinedButton(
                        onClick = { onImportAndAttach(IsoKind.WINDOWS_11_ISO) },
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Text("Import New")
                    }
                }
                Spacer(Modifier.height(6.dp))
                if (osIsos.isEmpty()) {
                    Text(
                        "No Windows 11 ARM64 ISO imported yet. Import an official ARM64 ISO (not x64) to enable installation.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    osIsos.forEach { iso ->
                        val isAttached = vm.attachedIsoId == iso.id
                        val isStaged = QemuEngine.resolveRealIsoPath(iso) != null
                        val archHint = IsoValidator.detectArchitectureHint(iso.displayName, iso.volumeLabel)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (isAttached) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                                    else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.45f)
                                )
                                .border(
                                    1.dp,
                                    if (isAttached) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                    RoundedCornerShape(10.dp)
                                )
                                .padding(10.dp)
                        ) {
                            Text(
                                iso.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(4.dp))
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                item {
                                    StatusPill(
                                        label = when (archHint) {
                                            "ARM64" -> "ARM64"
                                            "X64_WARNING" -> "x64 WARN"
                                            else -> "ARCH?"
                                        },
                                        accent = when (archHint) {
                                            "ARM64" -> StatusEmerald
                                            "X64_WARNING" -> StatusRose
                                            else -> StatusAmber
                                        }
                                    )
                                }
                                item {
                                    StatusPill(
                                        label = if (iso.isHeaderValid) "HEADER OK" else "INVALID",
                                        accent = if (iso.isHeaderValid) StatusEmerald else StatusRose
                                    )
                                }
                                item {
                                    StatusPill(
                                        label = if (isStaged) "STAGED" else "SAF ONLY",
                                        accent = if (isStaged) StatusEmerald else StatusAmber
                                    )
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        onUpdateVm(vm.copy(attachedIsoId = if (isAttached) null else iso.id))
                                    },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Text(if (isAttached) "Detach" else "Attach")
                                }
                                if (!isStaged && iso.isHeaderValid) {
                                    OutlinedButton(
                                        onClick = { onStageImage(iso) },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Text("Stage for QEMU")
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                OutlinedButton(
                    onClick = { onImportAndAttach(IsoKind.VIRTIO_DRIVERS) },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Text("Import VirtIO Drivers ISO")
                }
            }
        }
        item {
            MicaCard {
                Text("Save Configuration Checkpoint", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = checkpointLabel,
                        onValueChange = { checkpointLabel = it },
                        placeholder = { Text("e.g. Pre-Win11 Setup") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = {
                        onSaveCheckpoint(checkpointLabel.ifBlank { "Checkpoint ${snapshots.size + 1}" }, "Saved config snapshot")
                        checkpointLabel = ""
                    }) {
                        Icon(Icons.Rounded.BookmarkAdd, contentDescription = "Save Checkpoint", tint = MaterialTheme.colorScheme.primary)
                    }
                }
                if (snapshots.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    snapshots.forEach { snap ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(snap.label, style = MaterialTheme.typography.bodyMedium)
                            Text("${snap.cpuCores}c • ${snap.ramMb}MB", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun KeyCapChip(
    label: String,
    active: Boolean = false,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .height(40.dp)
            .clip(RoundedCornerShape(8.dp))
            .border(
                1.dp,
                if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                RoundedCornerShape(8.dp)
            )
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(8.dp),
        color = if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.25f) else MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 12.dp)) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily, fontWeight = FontWeight.SemiBold),
                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

private fun formatTime(epochMs: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(epochMs))

private fun formatDuration(totalSeconds: Long): String {
    val hrs = totalSeconds / 3600
    val mins = (totalSeconds % 3600) / 60
    val secs = totalSeconds % 60
    return if (hrs > 0) "${hrs}h ${mins}m" else if (mins > 0) "${mins}m ${secs}s" else "${secs}s"
}
