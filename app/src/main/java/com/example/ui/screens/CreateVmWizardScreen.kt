package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.AudioBackend
import com.example.data.BootOrder
import com.example.data.DiskBus
import com.example.data.DisplayResolution
import com.example.data.IsoImageEntity
import com.example.data.IsoKind
import com.example.data.NetworkMode
import com.example.data.RecommendedVmProfile
import com.example.data.VmEntity
import com.example.ui.components.DiagnosticNoticeBanner
import com.example.ui.components.FluentGradientButton
import com.example.ui.components.MicaCard
import com.example.ui.components.StatusPill
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.StatusAmber
import com.example.ui.theme.StatusEmerald
import com.example.vm.HostHardwareSnapshot
import com.example.vm.QemuEngine
import kotlin.math.roundToInt

@Composable
fun CreateVmWizardScreen(
    hardware: HostHardwareSnapshot,
    images: List<IsoImageEntity>,
    defaultExtraArgs: String,
    seedProfile: RecommendedVmProfile?,
    onBack: () -> Unit,
    onImportIso: (IsoKind) -> Unit,
    onAskAiProfile: () -> Unit,
    onCreateVm: (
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
    ) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var step by remember { mutableIntStateOf(0) }
    var showOvercommitDialog by remember { mutableStateOf(false) }

    val safeRamInit = seedProfile?.ramMb ?: QemuEngine.DEFAULT_SAFE_RAM_MB
    var name by remember(seedProfile) {
        mutableStateOf(seedProfile?.name ?: "Windows 11 ARM64")
    }
    var cpuCores by remember(seedProfile) {
        mutableIntStateOf((seedProfile?.cpuCores ?: (hardware.cpuCores / 2).coerceIn(2, 4)))
    }
    var ramMb by remember(seedProfile) {
        mutableIntStateOf(safeRamInit.coerceIn(QemuEngine.DEFAULT_SAFE_RAM_MB, hardware.totalRamMb.coerceAtLeast(2048)))
    }
    var diskSizeGb by remember(seedProfile) {
        mutableIntStateOf(seedProfile?.diskSizeGb ?: 64)
    }
    var diskBus by remember(seedProfile) {
        mutableStateOf(seedProfile?.diskBus ?: DiskBus.VIRTIO)
    }
    var bootOrder by remember { mutableStateOf(BootOrder.ISO_FIRST) }
    var networkMode by remember { mutableStateOf(NetworkMode.USER_NAT) }
    var audioBackend by remember { mutableStateOf(AudioBackend.INTEL_HDA) }
    var resolution by remember(seedProfile) {
        mutableStateOf(seedProfile?.resolution ?: DisplayResolution.HD_720P)
    }
    var enableTpm2 by remember { mutableStateOf(true) }
    var enableSecureBoot by remember { mutableStateOf(true) }
    var useKvm by remember { mutableStateOf(true) }
    var extraArgs by remember { mutableStateOf(defaultExtraArgs) }

    val osIsos = images.filter { it.kind == IsoKind.WINDOWS_11_ISO.name || it.kind == IsoKind.OTHER_ISO.name }
    val fwImages = images.filter { it.kind == IsoKind.UEFI_FIRMWARE.name }

    var selectedIsoId by remember(osIsos) { mutableStateOf(osIsos.firstOrNull()?.id) }
    var selectedFwId by remember(fwImages) { mutableStateOf(fwImages.firstOrNull()?.id) }

    BackHandler {
        if (step > 0) step-- else onBack()
    }

    val stepTitles = listOf("Identity & Preset", "CPU & Memory", "Disk & Boot Media", "Review & Create")

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        // Top header bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 760.dp)
                .align(Alignment.CenterHorizontally)
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { if (step > 0) step-- else onBack() }) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
            }
            Column(modifier = Modifier.weight(1f)) {
                Text("New VM Setup Wizard", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Step ${step + 1} of 4 • ${stepTitles[step]}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            OutlinedButton(
                onClick = onAskAiProfile,
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text("AI Auto", style = MaterialTheme.typography.labelMedium)
            }
        }

        // Step Progress Indicator
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 760.dp)
                .align(Alignment.CenterHorizontally)
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            repeat(4) { idx ->
                val active = idx <= step
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(4.dp)
                        .clip(RoundedCornerShape(50))
                        .background(
                            if (active) Brush.horizontalGradient(
                                listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.secondary)
                            ) else Brush.horizontalGradient(
                                listOf(MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.colorScheme.surfaceContainerHighest)
                            )
                        )
                )
            }
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .widthIn(max = 760.dp)
                .align(Alignment.CenterHorizontally),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                AnimatedContent(targetState = step, label = "wizard_step") { current ->
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        when (current) {
                            0 -> {
                                MicaCard(highlighted = true) {
                                    Text("Virtual Machine Identity", style = MaterialTheme.typography.titleMedium)
                                    Spacer(Modifier.height(10.dp))
                                    OutlinedTextField(
                                        value = name,
                                        onValueChange = { name = it },
                                        label = { Text("VM Name") },
                                        singleLine = true,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("wizard_name_input")
                                    )
                                    Spacer(Modifier.height(14.dp))
                                    Text("Quick Presets", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Spacer(Modifier.height(8.dp))
                                    PresetRow("Windows 11 Safe Default (1024 MB)", "2 cores • 1024 MB RAM • 64 GB sparse VirtIO • 720p") {
                                        name = "Windows 11 ARM64"
                                        cpuCores = 2.coerceAtMost(hardware.cpuCores)
                                        ramMb = QemuEngine.DEFAULT_SAFE_RAM_MB
                                        diskSizeGb = 64
                                        resolution = DisplayResolution.HD_720P
                                        diskBus = DiskBus.VIRTIO
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    PresetRow("Windows 11 ARM64 Balanced", "4 cores • 4 GB RAM • 64 GB sparse VirtIO • 720p") {
                                        name = "Win11 ARM64 Balanced"
                                        cpuCores = 4.coerceAtMost(hardware.cpuCores)
                                        ramMb = 4096.coerceAtMost(hardware.safeMaxVmRamMb.coerceAtLeast(QemuEngine.DEFAULT_SAFE_RAM_MB))
                                        diskSizeGb = 64
                                        resolution = DisplayResolution.HD_720P
                                        diskBus = DiskBus.VIRTIO
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    PresetRow("High-Spec Workstation", "6 cores • 6 GB RAM • 128 GB NVMe • 1080p") {
                                        name = "Win11 Pro Workstation"
                                        cpuCores = 6.coerceAtMost(hardware.cpuCores)
                                        ramMb = 6144.coerceAtMost(hardware.safeMaxVmRamMb.coerceAtLeast(3072))
                                        diskSizeGb = 128
                                        resolution = DisplayResolution.FHD_1080P
                                        diskBus = DiskBus.NVME
                                    }
                                }
                                if (seedProfile != null) {
                                    DiagnosticNoticeBanner(
                                        title = "AI Profile Applied",
                                        body = seedProfile.rationale,
                                        isWarning = false
                                    )
                                }
                            }

                            1 -> {
                                MicaCard {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Rounded.Memory, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                        Spacer(Modifier.width(8.dp))
                                        Text("CPU & Memory Allocation", style = MaterialTheme.typography.titleMedium)
                                    }
                                    Spacer(Modifier.height(14.dp))
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("Virtual CPU Cores", style = MaterialTheme.typography.labelLarge)
                                        Text("$cpuCores / ${hardware.cpuCores} host cores", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                    }
                                    Slider(
                                        value = cpuCores.toFloat(),
                                        onValueChange = { cpuCores = it.roundToInt().coerceIn(1, hardware.cpuCores.coerceAtLeast(1)) },
                                        valueRange = 1f..hardware.cpuCores.coerceAtLeast(2).toFloat(),
                                        steps = (hardware.cpuCores - 2).coerceAtLeast(0),
                                        colors = SliderDefaults.colors(thumbColor = MaterialTheme.colorScheme.primary)
                                    )
                                    Spacer(Modifier.height(14.dp))
                                    val maxSliderRam = hardware.totalRamMb.coerceAtLeast(2048)
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("Virtual RAM", style = MaterialTheme.typography.labelLarge)
                                        Text(
                                            "$ramMb MB (${String.format(java.util.Locale.US, "%.1f", ramMb / 1024f)} GB)",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = if (ramMb > hardware.availableRamMb) StatusAmber else MaterialTheme.colorScheme.secondary
                                        )
                                    }
                                    Slider(
                                        value = ramMb.toFloat().coerceIn(1024f, maxSliderRam.toFloat()),
                                        onValueChange = { ramMb = ((it / 256f).roundToInt() * 256).coerceIn(1024, maxSliderRam) },
                                        valueRange = 1024f..maxSliderRam.toFloat()
                                    )
                                    Text(
                                        "Available host RAM right now: ${hardware.availableRamMb} MB • Safe max (72%): ${hardware.maxSafeFreeRamMb} MB • Recommended: ${hardware.recommendedVmRamMb} MB",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (ramMb > hardware.maxSafeFreeRamMb || ramMb > hardware.availableRamMb) {
                                        Spacer(Modifier.height(8.dp))
                                        OutlinedButton(
                                            onClick = { ramMb = hardware.recommendedVmRamMb.coerceAtLeast(1024) },
                                            shape = RoundedCornerShape(10.dp),
                                            modifier = Modifier.testTag("wizard_auto_ram_btn")
                                        ) {
                                            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Auto-Optimize Safe RAM (${hardware.recommendedVmRamMb} MB)")
                                        }
                                    }
                                    Spacer(Modifier.height(14.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("Use KVM if available", style = MaterialTheme.typography.titleSmall)
                                            Text(
                                                "Auto-falls back to multi-threaded TCG when /dev/kvm is restricted.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Switch(checked = useKvm, onCheckedChange = { useKvm = it })
                                    }
                                }
                                if (ramMb > hardware.availableRamMb || ramMb > hardware.maxSafeFreeRamMb) {
                                    DiagnosticNoticeBanner(
                                        title = "RAM Exceeds Safe Headroom (LMK Risk)",
                                        body = "Allocating $ramMb MB uses over 72% of currently free memory (${hardware.availableRamMb} MB). Android Low Memory Killer may crash QEMU. Recommended safe setting: ${hardware.recommendedVmRamMb} MB.",
                                        isWarning = true
                                    )
                                }
                                MicaCard {
                                    Text("Display Resolution", style = MaterialTheme.typography.titleSmall)
                                    Spacer(Modifier.height(8.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        DisplayResolution.entries.forEach { res ->
                                            FilterChip(
                                                selected = resolution == res,
                                                onClick = { resolution = res },
                                                label = { Text(res.label.substringBefore(" ")) }
                                            )
                                        }
                                    }
                                }
                            }

                            2 -> {
                                MicaCard {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Rounded.Storage, contentDescription = null, tint = MaterialTheme.colorScheme.tertiary)
                                        Spacer(Modifier.width(8.dp))
                                        Text("Virtual Disk (Sparse QCOW2 v3)", style = MaterialTheme.typography.titleMedium)
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("Virtual Capacity", style = MaterialTheme.typography.labelLarge)
                                        Text("$diskSizeGb GB (sparse)", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.tertiary)
                                    }
                                    Slider(
                                        value = diskSizeGb.toFloat(),
                                        onValueChange = { diskSizeGb = ((it / 8f).roundToInt() * 8).coerceIn(24, 256) },
                                        valueRange = 24f..256f
                                    )
                                    Text(
                                        "Allocates ~256 KB header initially and grows as Windows writes data. Host free: ${String.format(java.util.Locale.US, "%.1f", hardware.freeStorageGb)} GB.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (hardware.freeStorageGb < QemuEngine.MIN_WIN11_INSTALL_FREE_GB) {
                                        Spacer(Modifier.height(8.dp))
                                        DiagnosticNoticeBanner(
                                            title = "Sparse $diskSizeGb GB Disk — Physical Storage Low",
                                            body = "Only ${String.format(java.util.Locale.US, "%.1f", hardware.freeStorageGb)} GB physical storage free. Sparse QCOW2 starts at ~256 KB, so creating a $diskSizeGb GB cap is safe — but Windows 11 installation needs 12 GB minimum (24 GB+ recommended for ~5 GB ISO + staging + growth). Free space before installing; UEFI Shell remains available.",
                                            isWarning = true
                                        )
                                        if (bootOrder == BootOrder.ISO_FIRST) {
                                            Spacer(Modifier.height(6.dp))
                                            OutlinedButton(
                                                onClick = { bootOrder = BootOrder.UEFI_SHELL },
                                                shape = RoundedCornerShape(10.dp)
                                            ) {
                                                Text("Switch to UEFI Shell Test Mode")
                                            }
                                        }
                                    } else if (diskSizeGb > hardware.freeStorageGb) {
                                        Spacer(Modifier.height(8.dp))
                                        DiagnosticNoticeBanner(
                                            title = "Virtual Disk Exceeds Free Device Storage",
                                            body = "Requested $diskSizeGb GB sparse virtual capacity exceeds ${String.format(java.util.Locale.US, "%.1f", hardware.freeStorageGb)} GB currently free. QCOW2 only consumes space as written, but Windows will fail if physical disk fills up.",
                                            isWarning = true
                                        )
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    Text("Controller Bus", style = MaterialTheme.typography.labelLarge)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        DiskBus.entries.forEach { bus ->
                                            FilterChip(
                                                selected = diskBus == bus,
                                                onClick = { diskBus = bus },
                                                label = { Text(bus.label.substringBefore(" ")) }
                                            )
                                        }
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    Text("Boot Order", style = MaterialTheme.typography.labelLarge)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        BootOrder.entries.forEach { order ->
                                            FilterChip(
                                                selected = bootOrder == order,
                                                onClick = { bootOrder = order },
                                                label = { Text(order.label.substringBefore(" ")) }
                                            )
                                        }
                                    }
                                }

                                MicaCard {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("Windows 11 ARM64 ISO", style = MaterialTheme.typography.titleSmall)
                                        OutlinedButton(onClick = { onImportIso(IsoKind.WINDOWS_11_ISO) }) {
                                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("Import")
                                        }
                                    }
                                    if (osIsos.isEmpty()) {
                                        Text(
                                            "No ISO imported yet. You can create the VM now and attach an official Windows 11 ARM64 ISO later.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    } else {
                                        Spacer(Modifier.height(6.dp))
                                        osIsos.forEach { iso ->
                                            val stageLabel = if (iso.stagedLocalPath != null) "Staged (POSIX Ready)" else "SAF only — stage in Storage"
                                            SelectableImageRow(
                                                title = iso.displayName,
                                                subtitle = "${iso.detectedFormat} • $stageLabel",
                                                selected = selectedIsoId == iso.id,
                                                onClick = { selectedIsoId = if (selectedIsoId == iso.id) null else iso.id }
                                            )
                                        }
                                    }

                                    Spacer(Modifier.height(12.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("UEFI Firmware (.fd)", style = MaterialTheme.typography.titleSmall)
                                        OutlinedButton(onClick = { onImportIso(IsoKind.UEFI_FIRMWARE) }) {
                                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("Import")
                                        }
                                    }
                                    fwImages.forEach { fw ->
                                        SelectableImageRow(
                                            title = fw.displayName,
                                            subtitle = fw.detectedFormat,
                                            selected = selectedFwId == fw.id,
                                            onClick = { selectedFwId = if (selectedFwId == fw.id) null else fw.id }
                                        )
                                    }
                                }

                                MicaCard {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Rounded.Security, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                                        Spacer(Modifier.width(8.dp))
                                        Text("Security & Network", style = MaterialTheme.typography.titleSmall)
                                    }
                                    Spacer(Modifier.height(6.dp))
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            if (hardware.swtpmBinaryPath != null) "TPM 2.0 (bundled libswtpm.so)" else "TPM 2.0 (swtpm not bundled)",
                                            style = MaterialTheme.typography.bodyMedium
                                        )
                                        Switch(checked = enableTpm2, onCheckedChange = { enableTpm2 = it })
                                    }
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Text("Secure Boot (AAVMF)", style = MaterialTheme.typography.bodyMedium)
                                        Switch(checked = enableSecureBoot, onCheckedChange = { enableSecureBoot = it })
                                    }
                                    Spacer(Modifier.height(6.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        NetworkMode.entries.forEach { mode ->
                                            FilterChip(
                                                selected = networkMode == mode,
                                                onClick = { networkMode = mode },
                                                label = { Text(mode.label) }
                                            )
                                        }
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    Text("Virtual Audio Device", style = MaterialTheme.typography.labelLarge)
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        AudioBackend.entries.forEach { ab ->
                                            FilterChip(
                                                selected = audioBackend == ab,
                                                onClick = { audioBackend = ab },
                                                label = { Text(ab.label.substringBefore(" ")) }
                                            )
                                        }
                                    }
                                }
                            }

                            3 -> {
                                val previewVm = VmEntity(
                                    id = "preview",
                                    name = name.ifBlank { "Windows 11 ARM64" },
                                    cpuCores = cpuCores,
                                    ramMb = ramMb,
                                    diskSizeGb = diskSizeGb,
                                    diskPath = "files/vms/<id>/disk.qcow2",
                                    efiVarsPath = "files/vms/<id>/efivars.fd",
                                    diskBus = diskBus.name,
                                    bootOrder = bootOrder.name,
                                    networkMode = networkMode.name,
                                    audioBackend = audioBackend.name,
                                    displayResolution = resolution.name,
                                    enableTpm2 = enableTpm2,
                                    enableSecureBoot = enableSecureBoot,
                                    useKvmIfAvailable = useKvm,
                                    attachedIsoId = selectedIsoId,
                                    attachedFirmwareId = selectedFwId,
                                    extraQemuArgs = extraArgs
                                )
                                val iso = osIsos.firstOrNull { it.id == selectedIsoId }
                                val fw = fwImages.firstOrNull { it.id == selectedFwId }
                                val cmdPretty = remember(previewVm, iso, fw, hardware) {
                                    QemuEngine.formatCommandPretty(
                                        QemuEngine.buildCommandArgs(context, previewVm, iso, fw, null, hardware)
                                    )
                                }

                                MicaCard(highlighted = true) {
                                    Text("Review VM Configuration", style = MaterialTheme.typography.titleMedium)
                                    Spacer(Modifier.height(8.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        StatusPill("$cpuCores vCPU", MaterialTheme.colorScheme.primary)
                                        StatusPill("$ramMb MB", MaterialTheme.colorScheme.secondary)
                                        StatusPill("$diskSizeGb GB QCOW2", StatusEmerald)
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    Text(
                                        "ISO: ${iso?.displayName ?: "Not attached"}\nUEFI: ${fw?.displayName ?: hardware.uefiFirmwarePath?.substringAfterLast('/') ?: "Not bundled"}\nDisplay: ${resolution.label}\nNetwork: ${networkMode.label}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }

                                MicaCard {
                                    Text("Generated QEMU ARM64 Command", style = MaterialTheme.typography.titleSmall)
                                    Spacer(Modifier.height(8.dp))
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                                            .padding(10.dp)
                                    ) {
                                        Text(
                                            text = cmdPretty,
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                            color = MaterialTheme.colorScheme.tertiary
                                        )
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    OutlinedTextField(
                                        value = extraArgs,
                                        onValueChange = { extraArgs = it },
                                        label = { Text("Extra QEMU Flags (optional)") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Bottom Wizard Navigation Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 760.dp)
                .align(Alignment.CenterHorizontally)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (step > 0) {
                OutlinedButton(
                    onClick = { step-- },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.height(50.dp)
                ) {
                    Text("Previous")
                }
            }
            if (step < 3) {
                FluentGradientButton(
                    text = "Next Step",
                    icon = Icons.AutoMirrored.Rounded.ArrowForward,
                    onClick = { step++ },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("wizard_next_btn")
                )
            } else {
                FluentGradientButton(
                    text = "Create Virtual Machine",
                    icon = Icons.Rounded.RocketLaunch,
                    onClick = {
                        if (diskSizeGb > hardware.freeStorageGb || (bootOrder == BootOrder.ISO_FIRST && hardware.freeStorageGb < QemuEngine.MIN_WIN11_INSTALL_FREE_GB)) {
                            showOvercommitDialog = true
                        } else {
                            onCreateVm(
                                name, cpuCores, ramMb, diskSizeGb, diskBus, bootOrder,
                                networkMode, audioBackend, resolution, enableTpm2, enableSecureBoot,
                                useKvm, selectedIsoId, selectedFwId, extraArgs
                            )
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("wizard_finish_btn")
                )
            }
        }
    }

    if (showOvercommitDialog) {
        AlertDialog(
            onDismissRequest = { showOvercommitDialog = false },
            title = { Text("Disk Exceeds Available Storage") },
            text = {
                Text(
                    "You selected a $diskSizeGb GB virtual disk, but this device only has " +
                        "${String.format(java.util.Locale.US, "%.1f", hardware.freeStorageGb)} GB free. " +
                        "Sparse QCOW2 only occupies ~256 KB initially, but Windows setup will fail if physical space runs out. Create anyway?"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showOvercommitDialog = false
                    onCreateVm(
                        name, cpuCores, ramMb, diskSizeGb, diskBus, bootOrder,
                        networkMode, audioBackend, resolution, enableTpm2, enableSecureBoot,
                        useKvm, selectedIsoId, selectedFwId, extraArgs
                    )
                }) {
                    Text("Create Sparse Disk", color = StatusAmber)
                }
            },
            dismissButton = {
                TextButton(onClick = { showOvercommitDialog = false }) {
                    Text("Adjust Size")
                }
            }
        )
    }
}

@Composable
private fun PresetRow(title: String, specs: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.65f))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
            Text(specs, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun SelectableImageRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(
                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.5f)
            )
            .border(
                1.dp,
                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                RoundedCornerShape(10.dp)
            )
            .clickable(onClick = onClick)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (selected) {
            Icon(Icons.Rounded.CheckCircle, contentDescription = "Selected", tint = MaterialTheme.colorScheme.primary)
        }
    }
}
