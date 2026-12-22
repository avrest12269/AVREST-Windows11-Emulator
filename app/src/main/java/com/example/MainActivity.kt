package com.example

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ai.configureAppCheck
import com.example.data.IsoKind
import com.example.ui.components.FluentStartMenuOverlay
import com.example.ui.components.FluentTaskbar
import com.example.ui.screens.AiAssistantScreen
import com.example.ui.screens.CreateVmWizardScreen
import com.example.ui.screens.DesktopScreen
import com.example.ui.screens.DiagnosticsScreen
import com.example.ui.screens.DocsAndBuildGuideScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.StorageScreen
import com.example.ui.screens.VmConsoleScreen
import com.example.ui.screens.VmsScreen
import com.example.ui.theme.AvrestTheme
import com.example.ui.viewmodel.AppDestination
import com.example.ui.viewmodel.MainViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Configure App Check with launch intent before any UI or Firebase operations
        configureAppCheck(this, intent)

        // STEP 2: Enable edge-to-edge full-bleed dark Fluent experience
        enableEdgeToEdge()

        setContent {
            val vm: MainViewModel = viewModel()
            val settings by vm.hostSettings.collectAsState()

            AvrestTheme(accentPreset = settings.accentPreset) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    AvrestAppShell(viewModel = vm)
                }
            }
        }
    }
}

@Composable
private fun AvrestAppShell(viewModel: MainViewModel) {
    val context = LocalContext.current
    val vms by viewModel.vms.collectAsState()
    val images by viewModel.images.collectAsState()
    val hardware by viewModel.hardware.collectAsState()
    val destination by viewModel.destination.collectAsState()
    val selectedVmId by viewModel.selectedVmId.collectAsState()
    val selectedVmLogs by viewModel.selectedVmLogs.collectAsState()
    val selectedVmSnapshots by viewModel.selectedVmSnapshots.collectAsState()
    val startMenuOpen by viewModel.startMenuOpen.collectAsState()
    val hostSettings by viewModel.hostSettings.collectAsState()
    val bannerMessage by viewModel.bannerMessage.collectAsState()
    val isImportingIso by viewModel.isImportingIso.collectAsState()
    val stagingProgress by viewModel.stagingProgress.collectAsState()
    val wizardSeed by viewModel.wizardSeedProfile.collectAsState()
    val chatMessages by viewModel.chatMessages.collectAsState()
    val aiState by viewModel.aiState.collectAsState()
    val diagnosticReport by viewModel.diagnosticReport.collectAsState()
    val isRunningDiagnostics by viewModel.isRunningDiagnostics.collectAsState()
    val liveDiagnosticChecks by viewModel.liveDiagnosticChecks.collectAsState()
    val liveDiagnosticLogs by viewModel.liveDiagnosticLogs.collectAsState()

    val snackbarHostState = remember { SnackbarHostState() }

    var pendingImportKind by remember { mutableStateOf<IsoKind?>(null) }
    var pendingAttachVmId by remember { mutableStateOf<String?>(null) }

    val safDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importDocument(uri, pendingImportKind, pendingAttachVmId)
        }
        pendingImportKind = null
        pendingAttachVmId = null
    }

    val notificationPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { /* Graceful handling — service notification simply suppressed if denied */ }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    LaunchedEffect(bannerMessage) {
        bannerMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearBanner()
        }
    }

    fun launchSafPicker(kind: IsoKind, attachToVmId: String? = null) {
        pendingImportKind = kind
        pendingAttachVmId = attachToVmId
        safDocumentLauncher.launch(arrayOf("*/*"))
    }

    val showTaskbar = destination != AppDestination.CONSOLE

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                AnimatedContent(
                    targetState = destination,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    label = "screen_host"
                ) { dest ->
                    when (dest) {
                        AppDestination.DESKTOP -> DesktopScreen(
                            hardware = hardware,
                            vms = vms,
                            images = images,
                            hostSettings = hostSettings,
                            onNavigate = viewModel::navigate,
                            onCreateVm = { viewModel.openWizard() },
                            onImportIso = { launchSafPicker(IsoKind.WINDOWS_11_ISO) },
                            onOpenVm = viewModel::openVmConsole,
                            onDismissHostNotice = { viewModel.setShowHostNotice(false) }
                        )

                        AppDestination.VMS -> VmsScreen(
                            vms = vms,
                            images = images,
                            onCreateVm = { viewModel.openWizard() },
                            onOpenConsole = viewModel::openVmConsole,
                            onStartVm = viewModel::startVm,
                            onPauseVm = viewModel::pauseVm,
                            onResumeVm = viewModel::resumeVm,
                            onShutdownVm = viewModel::shutdownVm,
                            onStopVm = viewModel::stopVm,
                            onResetVm = viewModel::resetVm,
                            onDeleteVm = viewModel::deleteVm,
                            onAskAi = { prompt, vm -> viewModel.askAiAboutVm(prompt, vm) }
                        )

                        AppDestination.STORAGE -> StorageScreen(
                            hardware = hardware,
                            vms = vms,
                            images = images,
                            isImporting = isImportingIso,
                            stagingProgress = stagingProgress,
                            onImportDocument = { kind -> launchSafPicker(kind) },
                            onStageImage = viewModel::stageIsoImage,
                            onUnstageImage = viewModel::unstageIsoImage,
                            onReverifyImage = viewModel::reverifyImage,
                            onDeleteImage = viewModel::deleteImage,
                            onRecreateDisk = viewModel::recreateDisk,
                            onClearAllLogs = { viewModel.clearLogs(null) }
                        )

                        AppDestination.AI_ASSISTANT -> AiAssistantScreen(
                            hardware = hardware,
                            messages = chatMessages,
                            aiState = aiState,
                            onSendMessage = { viewModel.sendAiMessage(it) },
                            onGenerateProfile = { viewModel.requestAiRecommendedProfile() },
                            onDetectMissingFiles = viewModel::detectMissingFilesAndDiagnose,
                            onApplyProfile = { profile -> viewModel.openWizard(profile) },
                            onClearError = viewModel::clearAiError
                        )

                        AppDestination.SETTINGS -> SettingsScreen(
                            hostSettings = hostSettings,
                            hardware = hardware,
                            onSelectAccent = viewModel::setAccentPreset,
                            onToggleAutoLandscape = viewModel::setAutoLandscape,
                            onToggleDirectTouch = viewModel::setDirectTouch,
                            onToggleHostNotice = viewModel::setShowHostNotice,
                            onSaveDefaultArgs = viewModel::setDefaultExtraArgs,
                            onOpenDocs = { viewModel.navigate(AppDestination.DOCS) },
                            onOpenDiagnostics = { viewModel.navigate(AppDestination.DIAGNOSTICS) }
                        )

                        AppDestination.DIAGNOSTICS -> DiagnosticsScreen(
                            hardware = hardware,
                            report = diagnosticReport,
                            isRunning = isRunningDiagnostics,
                            liveChecks = liveDiagnosticChecks,
                            liveLogs = liveDiagnosticLogs,
                            onBack = { viewModel.navigate(AppDestination.DESKTOP) },
                            onRunTests = viewModel::runEnvironmentDiagnostics,
                            onAskAi = { prompt -> viewModel.askAiAboutVm(prompt) }
                        )

                        AppDestination.DOCS -> DocsAndBuildGuideScreen(
                            onBack = { viewModel.navigate(AppDestination.DESKTOP) }
                        )

                        AppDestination.WIZARD -> CreateVmWizardScreen(
                            hardware = hardware,
                            images = images,
                            defaultExtraArgs = hostSettings.defaultExtraQemuArgs,
                            seedProfile = wizardSeed,
                            onBack = { viewModel.navigate(AppDestination.DESKTOP) },
                            onImportIso = { kind -> launchSafPicker(kind) },
                            onAskAiProfile = {
                                viewModel.navigate(AppDestination.AI_ASSISTANT)
                                viewModel.requestAiRecommendedProfile()
                            },
                            onCreateVm = viewModel::createVm
                        )

                        AppDestination.CONSOLE -> {
                            val activeVm = vms.firstOrNull { it.id == selectedVmId } ?: vms.firstOrNull()
                            if (activeVm != null) {
                                val preflight = remember(activeVm, images, hardware) {
                                    viewModel.runPreflight(activeVm)
                                }
                                val qemuCmd = remember(activeVm, images, hardware) {
                                    viewModel.buildPrettyCommand(activeVm)
                                }
                                VmConsoleScreen(
                                    vm = activeVm,
                                    hardware = hardware,
                                    images = images,
                                    logs = selectedVmLogs,
                                    snapshots = selectedVmSnapshots,
                                    preflightIssues = preflight,
                                    qemuCommand = qemuCmd,
                                    hostSettings = hostSettings,
                                    onBack = { viewModel.navigate(AppDestination.VMS) },
                                    onStart = { viewModel.startVm(activeVm) },
                                    onPause = { viewModel.pauseVm(activeVm) },
                                    onResume = { viewModel.resumeVm(activeVm) },
                                    onShutdown = { viewModel.shutdownVm(activeVm) },
                                    onStop = { viewModel.stopVm(activeVm) },
                                    onReset = { viewModel.resetVm(activeVm) },
                                    onUpdateVm = viewModel::updateVm,
                                    onImportAndAttach = { kind -> launchSafPicker(kind, activeVm.id) },
                                    onStageImage = viewModel::stageIsoImage,
                                    onVerifyRepairFirmware = { viewModel.verifyAndRepairVmFirmware(activeVm) },
                                    onSaveCheckpoint = { label, notes -> viewModel.createSnapshot(activeVm, label, notes) },
                                    onClearLogs = { viewModel.clearLogs(activeVm.id) },
                                    onAskAi = { prompt -> viewModel.askAiAboutVm(prompt, activeVm) },
                                    onOpenDocs = { viewModel.navigate(AppDestination.DOCS) }
                                )
                            } else {
                                viewModel.navigate(AppDestination.VMS)
                            }
                        }
                    }
                }

                // Dismissable scrim behind Start Menu
                if (startMenuOpen && showTaskbar) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0x66000000))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) { viewModel.toggleStartMenu(false) }
                    )
                }

                // Start Menu floating overlay anchored directly above Taskbar
                if (showTaskbar) {
                    FluentStartMenuOverlay(
                        visible = startMenuOpen,
                        vms = vms,
                        hardware = hardware,
                        onDismiss = { viewModel.toggleStartMenu(false) },
                        onNavigate = viewModel::navigate,
                        onCreateVm = { viewModel.openWizard() },
                        onImportIso = { launchSafPicker(IsoKind.WINDOWS_11_ISO) },
                        onOpenVm = viewModel::openVmConsole,
                        onAskAi = { prompt -> viewModel.askAiAboutVm(prompt) },
                        modifier = Modifier.align(Alignment.BottomCenter)
                    )
                }

                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 12.dp)
                )
            }

            if (showTaskbar) {
                FluentTaskbar(
                    currentDestination = destination,
                    startMenuOpen = startMenuOpen,
                    hardware = hardware,
                    onToggleStartMenu = { viewModel.toggleStartMenu() },
                    onNavigate = viewModel::navigate
                )
            }
        }
    }
}
