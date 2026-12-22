package com.example.ui.screens

import androidx.compose.foundation.Image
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.automirrored.rounded.FactCheck
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.HostSettings
import com.example.data.IsoImageEntity
import com.example.data.VmEntity
import com.example.data.VmState
import com.example.ui.components.DiagnosticNoticeBanner
import com.example.ui.components.FluentGradientButton
import com.example.ui.components.MicaCard
import com.example.ui.components.StatusPill
import com.example.ui.components.TelemetryMeter
import com.example.ui.components.VmStateBadge
import com.example.ui.theme.StatusAmber
import com.example.ui.theme.StatusEmerald
import com.example.ui.theme.StatusRose
import com.example.ui.viewmodel.AppDestination
import com.example.vm.HostHardwareSnapshot
import com.example.vm.KvmStatus
import java.util.Locale

@Composable
fun DesktopScreen(
    hardware: HostHardwareSnapshot,
    vms: List<VmEntity>,
    images: List<IsoImageEntity>,
    hostSettings: HostSettings,
    onNavigate: (AppDestination) -> Unit,
    onCreateVm: () -> Unit,
    onImportIso: () -> Unit,
    onOpenVm: (String) -> Unit,
    onDismissHostNotice: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.fillMaxSize()) {
        // Wallpaper backdrop
        Image(
            painter = painterResource(id = R.drawable.img_fluent_wallpaper),
            contentDescription = "Fluent dark wallpaper",
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
        // Subtle dark readability scrim
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            Color(0xBB070B14),
                            Color(0x88070B14),
                            Color(0xDD070B14)
                        )
                    )
                )
        )

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .align(Alignment.TopCenter),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Top Brand Row + Honest Host Shell badge
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "AVREST Win11",
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = "ARM64 QEMU Host Shell • ${hardware.primaryAbi}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    StatusPill(
                        label = if (hardware.qemuBinaryPath != null) "QEMU READY" else "HOST SHELL",
                        accent = if (hardware.qemuBinaryPath != null) StatusEmerald else MaterialTheme.colorScheme.tertiary
                    )
                }
            }

            // Hero Hypervisor Card with generated ARM64 artwork
            item {
                val heroShape = RoundedCornerShape(22.dp)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(178.dp)
                        .clip(heroShape)
                        .border(
                            1.dp,
                            Brush.linearGradient(
                                listOf(
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.65f),
                                    MaterialTheme.colorScheme.secondary.copy(alpha = 0.55f)
                                )
                            ),
                            heroShape
                        )
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.img_hero_vm),
                        contentDescription = "ARM64 Hypervisor banner",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.horizontalGradient(
                                    listOf(
                                        Color(0xEE070B14),
                                        Color(0xAA070B14),
                                        Color(0x22070B14)
                                    )
                                )
                            )
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(18.dp),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            StatusPill(
                                label = "REAL QEMU ENGINE • NOT A FAKE OS",
                                accent = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = "Run Windows 11\non ARM64 Android",
                                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                                color = Color.White
                            )
                            Text(
                                text = "${vms.size} VM profile(s) • ${images.size} ISO/firmware image(s)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FluentGradientButton(
                                text = "New VM",
                                icon = Icons.Rounded.Add,
                                onClick = onCreateVm,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("desktop_create_vm_btn")
                            )
                            OutlinedButton(
                                onClick = { onNavigate(AppDestination.DIAGNOSTICS) },
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .height(50.dp)
                                    .testTag("desktop_test_env_btn")
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Rounded.FactCheck,
                                    contentDescription = "Test Environment",
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(5.dp))
                                Text("Test")
                            }
                            OutlinedButton(
                                onClick = onImportIso,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .height(50.dp)
                                    .testTag("desktop_import_iso_btn")
                            ) {
                                Icon(
                                    Icons.Rounded.FolderOpen,
                                    contentDescription = "Import ISO",
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(5.dp))
                                Text("ISO")
                            }
                        }
                    }
                }
            }

            // Honest QEMU binary / KVM disclosure banner
            if (hostSettings.showHostShellNotice) {
                item {
                    val missingQemu = hardware.qemuBinaryPath == null
                    DiagnosticNoticeBanner(
                        title = if (missingQemu) {
                            "QEMU ARM64 Engine Status: Not Bundled in APK"
                        } else {
                            "Engine Ready — Honest Host Shell Notice"
                        },
                        body = if (missingQemu) {
                            "This Fluent desktop is the VM Host Shell (never a fake Windows 11 OS). Real guest boot requires bundling libqemu-system-aarch64.so + QEMU_EFI.fd via the included GitHub Actions workflow and importing an official Windows 11 ARM64 ISO."
                        } else {
                            "QEMU binary detected (${hardware.kvmStatus.label}). Tap Test Environment to verify real QEMU, 64 MiB UEFI firmware, QCOW2 creation, and QMP boot."
                        },
                        isWarning = missingQemu,
                        actionLabel = if (missingQemu) "View GitHub Actions Build Guide →" else "Run Test Environment →",
                        onActionClick = {
                            if (missingQemu) onNavigate(AppDestination.DOCS) else onNavigate(AppDestination.DIAGNOSTICS)
                        }
                    )
                }
            }

            // Windows 11-style Desktop Shortcut Grid
            item {
                MicaCard(alpha = 0.78f) {
                    Text(
                        text = "Desktop Shortcuts",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        DesktopShortcutTile("My VMs", Icons.Rounded.Computer, MaterialTheme.colorScheme.primary) {
                            onNavigate(AppDestination.VMS)
                        }
                        DesktopShortcutTile("Create VM", Icons.Rounded.Add, MaterialTheme.colorScheme.tertiary) {
                            onCreateVm()
                        }
                        DesktopShortcutTile("Import ISO", Icons.Rounded.FolderOpen, StatusAmber) {
                            onImportIso()
                        }
                        DesktopShortcutTile("Storage", Icons.Rounded.Storage, MaterialTheme.colorScheme.secondary) {
                            onNavigate(AppDestination.STORAGE)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        DesktopShortcutTile("AI Copilot", Icons.Rounded.AutoAwesome, MaterialTheme.colorScheme.secondary) {
                            onNavigate(AppDestination.AI_ASSISTANT)
                        }
                        DesktopShortcutTile("QEMU Docs", Icons.Rounded.Description, StatusEmerald) {
                            onNavigate(AppDestination.DOCS)
                        }
                        DesktopShortcutTile("Console", Icons.Rounded.Terminal, MaterialTheme.colorScheme.primary) {
                            val first = vms.firstOrNull()
                            if (first != null) onOpenVm(first.id) else onCreateVm()
                        }
                        DesktopShortcutTile("Settings", Icons.Rounded.Settings, MaterialTheme.colorScheme.onSurfaceVariant) {
                            onNavigate(AppDestination.SETTINGS)
                        }
                    }
                }
            }

            // Live Host Telemetry Card
            item {
                MicaCard(alpha = 0.85f) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Rounded.Speed,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Host Hardware Telemetry", style = MaterialTheme.typography.titleMedium)
                        }
                        StatusPill(
                            label = if (hardware.kvmStatus == KvmStatus.AVAILABLE) "KVM RW" else "TCG ONLY",
                            accent = if (hardware.kvmStatus == KvmStatus.AVAILABLE) StatusEmerald else StatusAmber
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    TelemetryMeter(
                        label = "Device RAM (${hardware.usedRamMb} / ${hardware.totalRamMb} MB)",
                        valueText = "${hardware.availableRamMb} MB free",
                        fraction = hardware.ramUsageFraction,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.height(10.dp))
                    TelemetryMeter(
                        label = "Internal Storage (${String.format(Locale.US, "%.1f", hardware.freeStorageGb)} GB free)",
                        valueText = "${String.format(Locale.US, "%.1f", hardware.totalStorageGb)} GB total",
                        fraction = hardware.storageUsageFraction,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MiniSpecChip(
                            label = "ABI",
                            value = hardware.primaryAbi,
                            accent = if (hardware.isArm64) StatusEmerald else StatusAmber,
                            modifier = Modifier.weight(1f)
                        )
                        MiniSpecChip(
                            label = "CORES",
                            value = "${hardware.cpuCores} vCPU host",
                            accent = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                        MiniSpecChip(
                            label = "UEFI FD",
                            value = if (hardware.uefiFirmwarePath != null) "Ready" else "Missing",
                            accent = if (hardware.uefiFirmwarePath != null) StatusEmerald else StatusRose,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // Quick Launch VMs
            if (vms.isNotEmpty()) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Your Virtual Machines", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "See all",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onNavigate(AppDestination.VMS) }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
                items(vms.take(3), key = { it.id }) { vm ->
                    val state = runCatching { VmState.valueOf(vm.state) }.getOrDefault(VmState.STOPPED)
                    MicaCard(
                        alpha = 0.88f,
                        highlighted = state == VmState.RUNNING,
                        onClick = { onOpenVm(vm.id) }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Rounded.Memory,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    vm.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "${vm.cpuCores} cores • ${vm.ramMb} MB • ${vm.diskSizeGb} GB QCOW2",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            VmStateBadge(state)
                            Spacer(Modifier.width(6.dp))
                            Surface(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { onOpenVm(vm.id) },
                                color = MaterialTheme.colorScheme.primaryContainer
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.Rounded.PlayArrow,
                                        contentDescription = "Open VM Console",
                                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(10.dp)) }
        }
    }
}

@Composable
private fun DesktopShortcutTile(
    label: String,
    icon: ImageVector,
    tint: Color,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .width(74.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(tint.copy(alpha = 0.16f))
                .border(1.dp, tint.copy(alpha = 0.35f), RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun MiniSpecChip(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.7f))
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(2.dp))
        Text(
            value,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
