package com.example.ui.viewmodel

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.VmAiAssistant
import com.example.data.AccentPreset
import com.example.data.AudioBackend
import com.example.data.AvrestDatabase
import com.example.data.BootOrder
import com.example.data.ChatMessage
import com.example.data.DiskBus
import com.example.data.DisplayResolution
import com.example.data.HostPreferences
import com.example.data.HostSettings
import com.example.data.IsoImageEntity
import com.example.data.IsoKind
import com.example.data.LogLevel
import com.example.data.NetworkMode
import com.example.data.PreflightIssue
import com.example.data.RecommendedVmProfile
import com.example.data.VmEntity
import com.example.data.VmLogEntity
import com.example.data.VmRepository
import com.example.data.VmSnapshotEntity
import com.example.vm.DiagnosticCheckResult
import com.example.vm.DiagnosticReport
import com.example.vm.DiskStorageCheck
import com.example.vm.EnvironmentDiagnostics
import com.example.vm.HostHardwareMonitor
import com.example.vm.HostHardwareSnapshot
import com.example.vm.IsoValidator
import com.example.vm.Qcow2Creator
import com.example.vm.QemuEngine
import com.example.vm.VmForegroundService
import com.example.vm.VmRuntimeHub
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.content
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

sealed interface AiUiState {
    data object Idle : AiUiState
    data object Thinking : AiUiState
    data class Streaming(val partialText: String) : AiUiState
    data class Error(val message: String) : AiUiState
}

enum class AppDestination {
    DESKTOP,
    VMS,
    STORAGE,
    AI_ASSISTANT,
    SETTINGS,
    CONSOLE,
    WIZARD,
    DOCS,
    DIAGNOSTICS
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val repository = VmRepository(AvrestDatabase.getInstance(appContext).vmDao())
    private val preferences = HostPreferences(appContext)
    private val aiAssistant = VmAiAssistant()

    val vms: StateFlow<List<VmEntity>> = repository.allVms
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val images: StateFlow<List<IsoImageEntity>> = repository.allImages
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val hostSettings: StateFlow<HostSettings> = preferences.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), HostSettings())

    private val _hardware = MutableStateFlow(HostHardwareMonitor.sample(appContext))
    val hardware: StateFlow<HostHardwareSnapshot> = _hardware.asStateFlow()

    private val _destination = MutableStateFlow(AppDestination.DESKTOP)
    val destination: StateFlow<AppDestination> = _destination.asStateFlow()

    private val _selectedVmId = MutableStateFlow<String?>(null)
    val selectedVmId: StateFlow<String?> = _selectedVmId.asStateFlow()

    private val _selectedVmLogs = MutableStateFlow<List<VmLogEntity>>(emptyList())
    val selectedVmLogs: StateFlow<List<VmLogEntity>> = _selectedVmLogs.asStateFlow()

    private val _selectedVmSnapshots = MutableStateFlow<List<VmSnapshotEntity>>(emptyList())
    val selectedVmSnapshots: StateFlow<List<VmSnapshotEntity>> = _selectedVmSnapshots.asStateFlow()

    private var logsObserveJob: Job? = null
    private var snapshotsObserveJob: Job? = null

    private val _startMenuOpen = MutableStateFlow(false)
    val startMenuOpen: StateFlow<Boolean> = _startMenuOpen.asStateFlow()

    private val _bannerMessage = MutableStateFlow<String?>(null)
    val bannerMessage: StateFlow<String?> = _bannerMessage.asStateFlow()

    private val _isImportingIso = MutableStateFlow(false)
    val isImportingIso: StateFlow<Boolean> = _isImportingIso.asStateFlow()

    private val _stagingProgress = MutableStateFlow<Map<String, Float>>(emptyMap())
    val stagingProgress: StateFlow<Map<String, Float>> = _stagingProgress.asStateFlow()

    private val _wizardSeedProfile = MutableStateFlow<RecommendedVmProfile?>(null)
    val wizardSeedProfile: StateFlow<RecommendedVmProfile?> = _wizardSeedProfile.asStateFlow()

    private val _aiState = MutableStateFlow<AiUiState>(AiUiState.Idle)
    val aiState: StateFlow<AiUiState> = _aiState.asStateFlow()

    private val _diagnosticReport = MutableStateFlow<DiagnosticReport?>(null)
    val diagnosticReport: StateFlow<DiagnosticReport?> = _diagnosticReport.asStateFlow()

    private val _isRunningDiagnostics = MutableStateFlow(false)
    val isRunningDiagnostics: StateFlow<Boolean> = _isRunningDiagnostics.asStateFlow()

    private val _liveDiagnosticChecks = MutableStateFlow<List<DiagnosticCheckResult>>(emptyList())
    val liveDiagnosticChecks: StateFlow<List<DiagnosticCheckResult>> = _liveDiagnosticChecks.asStateFlow()

    private val _liveDiagnosticLogs = MutableStateFlow<List<String>>(emptyList())
    val liveDiagnosticLogs: StateFlow<List<String>> = _liveDiagnosticLogs.asStateFlow()

    private val _chatMessages = MutableStateFlow(
        listOf(
            ChatMessage(
                id = "welcome",
                isUser = false,
                text = "I'm **AVREST AI**, connected to your live Android hardware telemetry, QEMU preflight checks, and serial logs. Ask me to **detect missing files**, optimize RAM/CPU for Windows 11 ARM64, explain boot errors, or generate a compatible VM profile."
            )
        )
    )
    val chatMessages: StateFlow<List<ChatMessage>> = _chatMessages.asStateFlow()
    private val aiHistory = mutableListOf<Content>()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            QemuEngine.ensureBundledAssetsExtracted(appContext)
            if (VmRuntimeHub.activeVmId.value == null) {
                repository.resetTransientStates()
            }
            val sampledHw = HostHardwareMonitor.sample(appContext)
            _hardware.value = sampledHw

            // Automatic RAM safety validation for existing saved VMs (prevents stuck ERR_LOW_RAM on 2048 MB+ VMs)
            val savedVms = runCatching { repository.allVms.first() }.getOrDefault(emptyList())
            val adjustedNames = mutableListOf<String>()
            savedVms.forEach { vm ->
                if (VmRuntimeHub.getProcess(vm.id)?.isAlive != true) {
                    val ramCheck = QemuEngine.validateAndClampRam(vm.ramMb, sampledHw)
                    if (!ramCheck.isSafe && ramCheck.clampedRamMb < vm.ramMb) {
                        val updated = vm.copy(
                            ramMb = ramCheck.clampedRamMb,
                            lastErrorCode = if (vm.lastErrorCode == "ERR_LOW_RAM") null else vm.lastErrorCode,
                            lastErrorMessage = if (vm.lastErrorCode == "ERR_LOW_RAM") null else vm.lastErrorMessage
                        )
                        repository.updateVm(updated)
                        repository.addLog(
                            vm.id,
                            LogLevel.WARN,
                            "Auto-adjusted VM RAM from ${vm.ramMb} MB → ${ramCheck.clampedRamMb} MB (available: ${sampledHw.availableRamMb} MB, max safe: ${ramCheck.safeMaxMb} MB) to prevent ERR_LOW_RAM crashes."
                        )
                        adjustedNames += "${vm.name} (${vm.ramMb}→${ramCheck.clampedRamMb} MB)"
                    }
                }
            }
            if (adjustedNames.isNotEmpty()) {
                _bannerMessage.value = "Auto-adjusted unsafe VM RAM: ${adjustedNames.joinToString(", ")}"
            }
        }
        viewModelScope.launch {
            while (isActive) {
                _hardware.value = withContext(Dispatchers.IO) {
                    HostHardwareMonitor.sample(appContext)
                }
                delay(4000L)
            }
        }
    }

    fun navigate(dest: AppDestination) {
        _startMenuOpen.value = false
        _destination.value = dest
    }

    fun toggleStartMenu(open: Boolean? = null) {
        _startMenuOpen.value = open ?: !_startMenuOpen.value
    }

    fun clearBanner() {
        _bannerMessage.value = null
    }

    fun openVmConsole(vmId: String) {
        _selectedVmId.value = vmId
        _startMenuOpen.value = false
        _destination.value = AppDestination.CONSOLE

        // Cancel previous observers so switching VMs never leaks coroutines or mixes logs
        logsObserveJob?.cancel()
        snapshotsObserveJob?.cancel()
        logsObserveJob = viewModelScope.launch {
            repository.observeLogsForVm(vmId).collect { _selectedVmLogs.value = it }
        }
        snapshotsObserveJob = viewModelScope.launch {
            repository.observeSnapshotsForVm(vmId).collect { _selectedVmSnapshots.value = it }
        }
    }

    fun openWizard(seedProfile: RecommendedVmProfile? = null) {
        _wizardSeedProfile.value = seedProfile
        _startMenuOpen.value = false
        _destination.value = AppDestination.WIZARD
    }

    fun refreshHardware() {
        viewModelScope.launch(Dispatchers.IO) {
            _hardware.value = HostHardwareMonitor.sample(appContext)
        }
    }

    fun importDocument(uri: Uri, hintKind: IsoKind? = null, attachToVmId: String? = null) {
        viewModelScope.launch {
            _isImportingIso.value = true
            val hasPersistable = runCatching {
                appContext.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
                true
            }.getOrDefault(false)

            var entity = withContext(Dispatchers.IO) {
                IsoValidator.inspectSafDocument(appContext, uri, hintKind, hasPersistable)
            }

            // If UEFI firmware is imported & valid, pad it to exact 64 MiB for QEMU virt pflash
            if (entity.kind == IsoKind.UEFI_FIRMWARE.name && entity.isHeaderValid) {
                val padResult = withContext(Dispatchers.IO) {
                    val dest = File(QemuEngine.firmwareDirectory(appContext), "QEMU_EFI.fd")
                    appContext.contentResolver.openInputStream(uri)?.use { input ->
                        Qcow2Creator.padFirmwareToPflash64Mb(input, dest)
                    } ?: Result.failure(IllegalStateException("Cannot open firmware input stream."))
                }
                if (padResult.isSuccess) {
                    entity = entity.copy(
                        stagedLocalPath = padResult.getOrNull()?.absolutePath,
                        validationNote = "Verified & padded to exact 64 MiB at firmware/QEMU_EFI.fd for QEMU virt pflash."
                    )
                } else {
                    entity = entity.copy(
                        isHeaderValid = false,
                        validationNote = "Firmware padding failed: ${padResult.exceptionOrNull()?.localizedMessage}"
                    )
                }
                refreshHardware()
            }

            repository.upsertImage(entity)

            if (attachToVmId != null) {
                val vm = repository.getVmById(attachToVmId)
                if (vm != null) {
                    val updated = when (entity.kind) {
                        IsoKind.UEFI_FIRMWARE.name -> vm.copy(attachedFirmwareId = entity.id)
                        IsoKind.VIRTIO_DRIVERS.name -> vm.copy(attachedDriverIsoId = entity.id)
                        else -> vm.copy(attachedIsoId = entity.id)
                    }
                    repository.updateVm(updated)
                }
            }

            _isImportingIso.value = false
            val permNote = if (!hasPersistable && entity.kind != IsoKind.UEFI_FIRMWARE.name) {
                " (temporary URI permission — stage locally to persist)"
            } else ""
            _bannerMessage.value = if (entity.isHeaderValid) {
                "Imported ${entity.displayName}$permNote"
            } else {
                "Imported with warning: ${entity.validationNote}"
            }
        }
    }

    fun stageIsoImage(image: IsoImageEntity) {
        if (_stagingProgress.value.containsKey(image.id)) return
        viewModelScope.launch {
            _stagingProgress.value = _stagingProgress.value + (image.id to 0.01f)
            val result = withContext(Dispatchers.IO) {
                IsoValidator.stageImageToInternalStorage(appContext, image) { progress ->
                    _stagingProgress.value = _stagingProgress.value + (image.id to progress)
                }
            }
            _stagingProgress.value = _stagingProgress.value - image.id

            result.onSuccess { stagedFile ->
                repository.upsertImage(image.copy(stagedLocalPath = stagedFile.absolutePath))
                refreshHardware()
                _bannerMessage.value = "Staged ${image.displayName} (${HostHardwareMonitor.formatBytes(stagedFile.length())}) for QEMU."
            }.onFailure { err ->
                _bannerMessage.value = "Staging failed: ${err.localizedMessage}"
            }
        }
    }

    fun unstageIsoImage(image: IsoImageEntity) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                IsoValidator.deleteStagedFile(image.stagedLocalPath)
            }
            repository.upsertImage(image.copy(stagedLocalPath = null))
            refreshHardware()
            _bannerMessage.value = "Freed staged copy of ${image.displayName}."
        }
    }

    fun reverifyImage(image: IsoImageEntity) {
        viewModelScope.launch {
            val rechecked = withContext(Dispatchers.IO) {
                IsoValidator.inspectSafDocument(
                    context = appContext,
                    uri = Uri.parse(image.uriString),
                    hintKind = runCatching { IsoKind.valueOf(image.kind) }.getOrNull(),
                    hasPersistablePermission = image.hasPersistablePermission
                ).copy(
                    id = image.id,
                    importedAt = image.importedAt,
                    stagedLocalPath = image.stagedLocalPath
                )
            }
            repository.upsertImage(rechecked)
            _bannerMessage.value = rechecked.validationNote
        }
    }

    fun deleteImage(image: IsoImageEntity) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                IsoValidator.deleteStagedFile(image.stagedLocalPath)
            }
            repository.deleteImageById(image.id)
            refreshHardware()
            _bannerMessage.value = "Removed ${image.displayName} and reclaimed staged space."
        }
    }

    fun createVm(
        name: String,
        cpuCores: Int,
        ramMb: Int,
        diskSizeGb: Int,
        diskBus: DiskBus,
        bootOrder: BootOrder,
        networkMode: NetworkMode,
        audioBackend: AudioBackend,
        resolution: DisplayResolution,
        enableTpm2: Boolean,
        enableSecureBoot: Boolean,
        useKvmIfAvailable: Boolean,
        attachedIsoId: String?,
        attachedFirmwareId: String?,
        extraArgs: String
    ) {
        viewModelScope.launch {
            val hw = withContext(Dispatchers.IO) { HostHardwareMonitor.sample(appContext) }
            val ramCheck = QemuEngine.validateAndClampRam(ramMb, hw)
            val safeRamToUse = if (ramCheck.isSafe) ramMb else ramCheck.clampedRamMb
            val storageCheck = Qcow2Creator.checkStorageForDisk(hw.freeStorageBytes, diskSizeGb)
            if (storageCheck == DiskStorageCheck.INSUFFICIENT_FOR_METADATA) {
                _bannerMessage.value = "Not enough free storage (<96 MB) to create QCOW2 header and 64 MiB UEFI vars."
                return@launch
            }

            val id = UUID.randomUUID().toString()
            val dir = QemuEngine.vmDirectory(appContext, id)
            val diskFile = File(dir, "disk.qcow2")
            val efiVarsFile = File(dir, "efivars.fd")

            val diskResult = withContext(Dispatchers.IO) {
                QemuEngine.ensureBundledEfiVars(appContext, efiVarsFile)
                Qcow2Creator.createSparseDisk(diskFile, diskSizeGb)
            }

            if (diskResult.isFailure) {
                _bannerMessage.value = "Failed to create QCOW2 disk: ${diskResult.exceptionOrNull()?.localizedMessage}"
                return@launch
            }

            val nextPort = 5901 + ((vms.value.maxOfOrNull { it.vncPort - 5900 } ?: 0) % 20)
            val vm = VmEntity(
                id = id,
                name = name.trim().ifBlank { "Windows 11 ARM64" },
                cpuCores = cpuCores,
                ramMb = safeRamToUse,
                diskSizeGb = diskSizeGb,
                diskPath = diskFile.absolutePath,
                efiVarsPath = efiVarsFile.absolutePath,
                diskBus = diskBus.name,
                bootOrder = bootOrder.name,
                networkMode = networkMode.name,
                audioBackend = audioBackend.name,
                displayResolution = resolution.name,
                enableTpm2 = enableTpm2,
                enableSecureBoot = enableSecureBoot,
                useKvmIfAvailable = useKvmIfAvailable,
                vncPort = nextPort,
                attachedIsoId = attachedIsoId,
                attachedFirmwareId = attachedFirmwareId,
                extraQemuArgs = extraArgs.trim()
            )
            repository.upsertVm(vm)
            val ramNote = if (!ramCheck.isSafe) {
                " [Auto-clamped RAM from ${ramMb} MB → ${safeRamToUse} MB for safety]"
            } else ""
            val warnNote = if (storageCheck == DiskStorageCheck.EXCEEDS_FREE_SPACE_WARNING) {
                " [WARN: Virtual size ${diskSizeGb} GB exceeds free host storage ${String.format(Locale.US, "%.1f", hw.freeStorageGb)} GB]"
            } else ""
            repository.addLog(
                id,
                if (warnNote.isNotEmpty() || ramNote.isNotEmpty()) LogLevel.WARN else LogLevel.INFO,
                "Created sparse QCOW2 v3 disk (${diskSizeGb} GB virtual, ${HostHardwareMonitor.formatBytes(diskResult.getOrNull()?.physicalSizeBytes ?: 0L)} physical).$ramNote$warnNote"
            )
            if (ramNote.isNotEmpty()) {
                _bannerMessage.value = "RAM auto-adjusted to safe ${safeRamToUse} MB (max safe: ${ramCheck.safeMaxMb} MB)."
            }
            refreshHardware()
            _wizardSeedProfile.value = null
            openVmConsole(id)
        }
    }

    fun updateVm(vm: VmEntity) {
        viewModelScope.launch {
            val ramCheck = QemuEngine.validateAndClampRam(vm.ramMb, _hardware.value)
            repository.updateVm(vm)
            repository.addLog(vm.id, if (ramCheck.isSafe) LogLevel.INFO else LogLevel.WARN, "Updated VM configuration (${vm.cpuCores} cores, ${vm.ramMb} MB RAM, ${vm.bootOrder}, audio=${vm.audioBackend}).${if (!ramCheck.isSafe) " [WARN: ${ramCheck.reason}]" else ""}")
            _bannerMessage.value = if (ramCheck.isSafe) {
                "Saved changes to ${vm.name}."
            } else {
                "Saved with RAM warning: ${ramCheck.reason} Safe default: ${ramCheck.clampedRamMb} MB."
            }
        }
    }

    fun autoFixSafeRam(vm: VmEntity) {
        val ramCheck = QemuEngine.validateAndClampRam(vm.ramMb, _hardware.value)
        val target = ramCheck.clampedRamMb
        viewModelScope.launch {
            repository.updateVm(vm.copy(ramMb = target, lastErrorCode = if (vm.lastErrorCode == "ERR_LOW_RAM") null else vm.lastErrorCode))
            repository.addLog(vm.id, LogLevel.INFO, "Set safe RAM allocation to $target MB (available: ${_hardware.value.availableRamMb} MB, max safe: ${ramCheck.safeMaxMb} MB).")
            _bannerMessage.value = "Adjusted ${vm.name} RAM to safe $target MB."
        }
    }

    fun recreateDisk(vm: VmEntity) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                QemuEngine.ensureBundledEfiVars(appContext, File(vm.efiVarsPath))
                Qcow2Creator.createSparseDisk(File(vm.diskPath), vm.diskSizeGb)
            }
            if (res.isSuccess) {
                repository.addLog(vm.id, LogLevel.INFO, "Recreated sparse QCOW2 v3 disk (${vm.diskSizeGb} GB) & 64 MiB UEFI vars.")
                _bannerMessage.value = "Recreated QCOW2 disk for ${vm.name}."
            } else {
                _bannerMessage.value = "Disk creation failed: ${res.exceptionOrNull()?.localizedMessage}"
            }
            refreshHardware()
        }
    }

    fun verifyAndRepairVmFirmware(vm: VmEntity) {
        viewModelScope.launch {
            val (fwVerify, varsBeforeOk, varsAfterOk) = withContext(Dispatchers.IO) {
                QemuEngine.ensureBundledAssetsExtracted(appContext)
                val beforeOk = QemuEngine.verifyVmEfiVars(vm.efiVarsPath)
                val afterOk = if (beforeOk) true else QemuEngine.ensureBundledEfiVars(appContext, File(vm.efiVarsPath))
                val verify = QemuEngine.verifyBundledFirmware(appContext)
                Triple(verify, beforeOk, afterOk)
            }
            val summary = buildString {
                append(
                    if (fwVerify.isOfficialBundled) "UEFI QEMU_EFI.fd verified (64 MiB EDK2, 0x${fwVerify.arm64ResetVectorHex}). "
                    else if (fwVerify.isReadyForBoot) "Custom 64 MiB UEFI firmware ready (0x${fwVerify.arm64ResetVectorHex}). "
                    else "UEFI firmware INVALID — re-import or rebuild APK. "
                )
                append(
                    when {
                        varsBeforeOk -> "efivars.fd verified (64 MiB)."
                        varsAfterOk -> "efivars.fd was missing/corrupt and was repaired (64 MiB)."
                        else -> "efivars.fd repair FAILED."
                    }
                )
            }
            val level = if (fwVerify.isReadyForBoot && varsAfterOk) LogLevel.INFO else LogLevel.ERROR
            repository.addLog(vm.id, level, summary)
            refreshHardware()
            _bannerMessage.value = summary
        }
    }

    fun createSnapshot(vm: VmEntity, label: String, notes: String) {
        viewModelScope.launch {
            repository.saveSnapshot(
                VmSnapshotEntity(
                    id = UUID.randomUUID().toString(),
                    vmId = vm.id,
                    label = label.ifBlank { "Config Checkpoint" },
                    notes = notes.ifBlank { "Saved VM hardware configuration and boot metadata." },
                    ramMb = vm.ramMb,
                    cpuCores = vm.cpuCores,
                    diskSizeGb = vm.diskSizeGb
                )
            )
            repository.addLog(vm.id, LogLevel.INFO, "Saved config checkpoint: $label")
            _bannerMessage.value = "Saved checkpoint '$label'."
        }
    }

    fun deleteVm(vm: VmEntity) {
        viewModelScope.launch {
            VmForegroundService.dispatch(appContext, VmForegroundService.ACTION_STOP, vm.id)
            withContext(Dispatchers.IO) {
                File(vm.diskPath).parentFile?.deleteRecursively()
            }
            repository.clearLogsForVm(vm.id)
            repository.deleteVmById(vm.id)
            if (_selectedVmId.value == vm.id) {
                _selectedVmId.value = null
                _destination.value = AppDestination.VMS
            }
            refreshHardware()
            _bannerMessage.value = "Deleted ${vm.name} and reclaimed disk files."
        }
    }

    fun clearLogs(vmId: String?) {
        viewModelScope.launch {
            if (vmId != null) repository.clearLogsForVm(vmId) else repository.clearAllLogs()
            _bannerMessage.value = "Cleared console logs."
        }
    }

    fun startVm(vm: VmEntity) {
        VmForegroundService.dispatch(appContext, VmForegroundService.ACTION_START, vm.id)
        openVmConsole(vm.id)
    }

    fun pauseVm(vm: VmEntity) = VmForegroundService.dispatch(appContext, VmForegroundService.ACTION_PAUSE, vm.id)
    fun resumeVm(vm: VmEntity) = VmForegroundService.dispatch(appContext, VmForegroundService.ACTION_RESUME, vm.id)
    fun shutdownVm(vm: VmEntity) = VmForegroundService.dispatch(appContext, VmForegroundService.ACTION_SHUTDOWN, vm.id)
    fun stopVm(vm: VmEntity) = VmForegroundService.dispatch(appContext, VmForegroundService.ACTION_STOP, vm.id)
    fun resetVm(vm: VmEntity) = VmForegroundService.dispatch(appContext, VmForegroundService.ACTION_RESET, vm.id)

    fun runPreflight(vm: VmEntity): List<PreflightIssue> {
        val iso = images.value.firstOrNull { it.id == vm.attachedIsoId }
        val fw = images.value.firstOrNull { it.id == vm.attachedFirmwareId }
        return QemuEngine.runPreflightChecks(appContext, vm, iso, fw, _hardware.value)
    }

    fun buildPrettyCommand(vm: VmEntity): String {
        val iso = images.value.firstOrNull { it.id == vm.attachedIsoId }
        val fw = images.value.firstOrNull { it.id == vm.attachedFirmwareId }
        val driver = images.value.firstOrNull { it.id == vm.attachedDriverIsoId }
        return QemuEngine.formatCommandPretty(
            QemuEngine.buildCommandArgs(appContext, vm, iso, fw, driver, _hardware.value)
        )
    }

    fun setAccentPreset(preset: AccentPreset) { viewModelScope.launch { preferences.updateAccent(preset) } }
    fun setAutoLandscape(enabled: Boolean) { viewModelScope.launch { preferences.setAutoLandscape(enabled) } }
    fun setDirectTouch(enabled: Boolean) { viewModelScope.launch { preferences.setDirectTouch(enabled) } }
    fun setShowHostNotice(show: Boolean) { viewModelScope.launch { preferences.setShowHostNotice(show) } }
    fun setDefaultExtraArgs(args: String) { viewModelScope.launch { preferences.setDefaultExtraArgs(args) } }

    fun askAiAboutVm(prompt: String, vm: VmEntity? = null) {
        _destination.value = AppDestination.AI_ASSISTANT
        _startMenuOpen.value = false
        sendAiMessage(prompt, vm)
    }

    fun detectMissingFilesAndDiagnose() {
        val audit = buildLiveContextString()
        sendAiMessage("Audit my device and VM files right now. List every missing file, explain why it's needed, and give exact steps to fix each one.\n\nAudit snapshot:\n$audit")
    }

    private fun buildLiveContextString(focusVm: VmEntity? = null): String {
        val hw = _hardware.value
        val vm = focusVm ?: vms.value.firstOrNull { it.id == _selectedVmId.value } ?: vms.value.firstOrNull()
        val fwFile = QemuEngine.findUefiFirmware(appContext)
        return buildString {
            appendLine("Device: ${hw.deviceModel}, ${hw.androidVersion}")
            appendLine("ABI: ${hw.primaryAbi} (isArm64=${hw.isArm64}), CPU Cores: ${hw.cpuCores}")
            appendLine("RAM: ${hw.availableRamMb} MB free / ${hw.totalRamMb} MB total (Safe VM max: ${hw.safeMaxVmRamMb} MB)")
            appendLine("Storage: ${String.format(Locale.US, "%.1f", hw.freeStorageGb)} GB free / ${String.format(Locale.US, "%.1f", hw.totalStorageGb)} GB total | VMs=${hw.vmStorageUsedMb}MB | StagedISOs=${hw.stagedIsoStorageMb}MB")
            appendLine("KVM Status: ${hw.kvmStatus.label}")
            appendLine("QEMU Binary (libqemu-system-aarch64.so): ${hw.qemuBinaryPath ?: "MISSING"}")
            appendLine("swtpm TPM2 Binary (libswtpm.so): ${hw.swtpmBinaryPath ?: "MISSING"}")
            appendLine("UEFI Firmware (QEMU_EFI.fd): ${fwFile?.let { "${it.absolutePath} (${HostHardwareMonitor.formatBytes(it.length())}, pflash64MiB=${Qcow2Creator.isPflash64MbValid(it)})" } ?: "MISSING"}")
            appendLine("Imported Images: ${images.value.size}")
            images.value.take(4).forEach { img ->
                appendLine("  - ${img.displayName} [${img.kind}] valid=${img.isHeaderValid} staged=${img.stagedLocalPath != null}")
            }
            if (vm != null) {
                val diskInfo = Qcow2Creator.inspect(File(vm.diskPath))
                appendLine("Active VM: ${vm.name} | State=${vm.state} | CPU=${vm.cpuCores} | RAM=${vm.ramMb}MB | Disk=${vm.diskSizeGb}GB (valid=${diskInfo.isValidMagic}, ${vm.diskBus}) | Boot=${vm.bootOrder} | Audio=${vm.audioBackend} | TPM2=${vm.enableTpm2}")
                if (!vm.lastErrorCode.isNullOrBlank()) {
                    appendLine("Last Error: [${vm.lastErrorCode}] ${vm.lastErrorMessage}")
                }
                val lastLogs = _selectedVmLogs.value.take(5)
                if (lastLogs.isNotEmpty()) {
                    appendLine("Recent Logs:")
                    lastLogs.forEach { appendLine("  [${it.level}] ${it.message}") }
                }
            }
        }
    }

    fun sendAiMessage(userText: String, focusVm: VmEntity? = null) {
        val trimmed = userText.trim()
        if (trimmed.isEmpty() || _aiState.value is AiUiState.Thinking || _aiState.value is AiUiState.Streaming) return

        _chatMessages.value = _chatMessages.value + ChatMessage(id = UUID.randomUUID().toString(), isUser = true, text = trimmed)
        _aiState.value = AiUiState.Thinking

        viewModelScope.launch {
            try {
                val reply = aiAssistant.streamTroubleshootingReply(
                    history = aiHistory.toList(),
                    userMessage = trimmed,
                    hardwareContext = buildLiveContextString(focusVm),
                    onPartialText = { partial -> _aiState.value = AiUiState.Streaming(partial) }
                )
                if (reply.isNotBlank()) {
                    aiHistory.add(content("user") { text(trimmed) })
                    aiHistory.add(content("model") { text(reply) })
                    _chatMessages.value = _chatMessages.value + ChatMessage(
                        id = UUID.randomUUID().toString(),
                        isUser = false,
                        text = reply
                    )
                    _aiState.value = AiUiState.Idle
                } else {
                    _aiState.value = AiUiState.Error("Model returned an empty response.")
                }
            } catch (e: TimeoutCancellationException) {
                Log.e("MainViewModel", "AI request timed out", e)
                _aiState.value = AiUiState.Error("AI response timed out. Please try again.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("MainViewModel", "AI request failed", e)
                _aiState.value = AiUiState.Error(e.localizedMessage ?: "AI Assistant request failed.")
            }
        }
    }

    fun requestAiRecommendedProfile(goal: String = "Balanced Windows 11 ARM64 setup for my phone") {
        if (_aiState.value is AiUiState.Thinking || _aiState.value is AiUiState.Streaming) return
        _chatMessages.value = _chatMessages.value + ChatMessage(
            id = UUID.randomUUID().toString(),
            isUser = true,
            text = "Generate an optimal VM profile: $goal"
        )
        _aiState.value = AiUiState.Thinking

        viewModelScope.launch {
            try {
                val profile = aiAssistant.generateRecommendedProfile(buildLiveContextString(), goal)
                _chatMessages.value = _chatMessages.value + ChatMessage(
                    id = UUID.randomUUID().toString(),
                    isUser = false,
                    text = "**Recommended Profile: ${profile.name}**\n• CPU: ${profile.cpuCores} cores\n• RAM: ${profile.ramMb} MB\n• Disk: ${profile.diskSizeGb} GB (${profile.diskBus.label})\n• Display: ${profile.resolution.label}\n\n${profile.rationale}",
                    recommendedProfile = profile
                )
                _aiState.value = AiUiState.Idle
            } catch (e: TimeoutCancellationException) {
                Log.e("MainViewModel", "AI profile generation timed out", e)
                _aiState.value = AiUiState.Error("Profile generation timed out. Please retry.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("MainViewModel", "AI profile generation failed", e)
                _aiState.value = AiUiState.Error(e.localizedMessage ?: "Could not generate recommended VM profile.")
            }
        }
    }

    fun clearAiError() {
        if (_aiState.value is AiUiState.Error) _aiState.value = AiUiState.Idle
    }

    fun openDiagnosticsAndRun() {
        _startMenuOpen.value = false
        _destination.value = AppDestination.DIAGNOSTICS
        if (!_isRunningDiagnostics.value) {
            runEnvironmentDiagnostics()
        }
    }

    fun runEnvironmentDiagnostics() {
        if (_isRunningDiagnostics.value) return
        viewModelScope.launch {
            _isRunningDiagnostics.value = true
            _liveDiagnosticLogs.value = emptyList()
            val hw = withContext(Dispatchers.IO) { HostHardwareMonitor.sample(appContext) }
            _hardware.value = hw
            val report = EnvironmentDiagnostics.runFullSuite(
                context = appContext,
                importedImages = images.value,
                hardware = hw,
                onProgress = { checks, logs ->
                    _liveDiagnosticChecks.value = checks
                    _liveDiagnosticLogs.value = logs
                }
            )
            _diagnosticReport.value = report
            _liveDiagnosticChecks.value = report.checks
            _liveDiagnosticLogs.value = report.qemuLogs
            _isRunningDiagnostics.value = false
            _hardware.value = withContext(Dispatchers.IO) { HostHardwareMonitor.sample(appContext) }
            _bannerMessage.value = if (report.isReadyForRealBoot) {
                "Diagnostics complete: ${report.passCount} PASS, ${report.warnCount} WARN, 0 FAIL."
            } else {
                "Diagnostics found ${report.failCount} FAIL check(s) — review exact errors & fixes."
            }
        }
    }
}
