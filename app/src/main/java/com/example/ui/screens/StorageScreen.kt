package com.example.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.IsoImageEntity
import com.example.data.IsoKind
import com.example.data.VmEntity
import com.example.ui.components.DiagnosticNoticeBanner
import com.example.ui.components.FluentGradientButton
import com.example.ui.components.FluentSectionHeader
import com.example.ui.components.MicaCard
import com.example.ui.components.StatusPill
import com.example.ui.components.TelemetryMeter
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.StatusAmber
import com.example.ui.theme.StatusEmerald
import com.example.ui.theme.StatusRose
import com.example.vm.HostHardwareMonitor
import com.example.vm.HostHardwareSnapshot
import com.example.vm.IsoValidator
import com.example.vm.Qcow2Creator
import com.example.vm.QemuEngine
import java.io.File
import java.util.Locale

@Composable
fun StorageScreen(
    hardware: HostHardwareSnapshot,
    vms: List<VmEntity>,
    images: List<IsoImageEntity>,
    isImporting: Boolean,
    stagingProgress: Map<String, Float>,
    onImportDocument: (IsoKind) -> Unit,
    onStageImage: (IsoImageEntity) -> Unit,
    onUnstageImage: (IsoImageEntity) -> Unit,
    onReverifyImage: (IsoImageEntity) -> Unit,
    onDeleteImage: (IsoImageEntity) -> Unit,
    onRecreateDisk: (VmEntity) -> Unit,
    onClearAllLogs: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .align(Alignment.TopCenter),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                FluentSectionHeader(
                    title = "Storage & Media",
                    subtitle = "Zero-permission SAF document import & QCOW2 disk health"
                )
            }

            // Real StatFs Storage Breakdown Card
            item {
                MicaCard(highlighted = true) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Storage, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text("Internal Storage Telemetry", style = MaterialTheme.typography.titleMedium)
                    }
                    Spacer(Modifier.height(10.dp))
                    TelemetryMeter(
                        label = "${String.format(Locale.US, "%.1f", hardware.usedStorageGb)} GB used of ${String.format(Locale.US, "%.1f", hardware.totalStorageGb)} GB",
                        valueText = "${String.format(Locale.US, "%.1f", hardware.freeStorageGb)} GB free",
                        fraction = hardware.storageUsageFraction,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatusPill("VMs: ${hardware.vmStorageUsedMb} MB", MaterialTheme.colorScheme.primary)
                        StatusPill("STAGED: ${hardware.stagedIsoStorageMb} MB", MaterialTheme.colorScheme.secondary)
                        StatusPill("DISKS: ${vms.size}", StatusEmerald)
                    }
                }
            }

            if (hardware.freeStorageGb < QemuEngine.MIN_WIN11_INSTALL_FREE_GB) {
                item {
                    DiagnosticNoticeBanner(
                        title = "Low Physical Storage (${String.format(Locale.US, "%.1f", hardware.freeStorageGb)} GB Free)",
                        body = "Windows 11 ARM64 installation requires at least 12 GB free (24 GB+ recommended for ~5 GB ISO staging + sparse QCOW2 growth). Sparse virtual disks (e.g. 64 GB) start near ~256 KB, but guest setup will fail if physical device storage runs out.",
                        isWarning = true
                    )
                }
            }

            // SAF Import Controls
            item {
                MicaCard {
                    Text(
                        if (isImporting) "Inspecting ISO-9660 / UDF header…" else "Import Bootable Media (SAF Picker)",
                        style = MaterialTheme.typography.titleSmall
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Uses Android Storage Access Framework — no broad storage permissions required.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FluentGradientButton(
                            text = "Win11 ISO",
                            icon = Icons.Rounded.FolderOpen,
                            enabled = !isImporting,
                            onClick = { onImportDocument(IsoKind.WINDOWS_11_ISO) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("storage_import_iso_btn")
                        )
                        OutlinedButton(
                            onClick = { onImportDocument(IsoKind.UEFI_FIRMWARE) },
                            enabled = !isImporting,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.height(50.dp)
                        ) {
                            Text("UEFI .fd")
                        }
                        OutlinedButton(
                            onClick = { onImportDocument(IsoKind.VIRTIO_DRIVERS) },
                            enabled = !isImporting,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.height(50.dp)
                        ) {
                            Text("VirtIO")
                        }
                    }
                }
            }

            // Imported ISOs / Firmware Library
            item {
                Text("Imported ISOs & Firmware (${images.size})", style = MaterialTheme.typography.titleMedium)
            }
            if (images.isEmpty()) {
                item {
                    MicaCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Album, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.width(10.dp))
                            Text(
                                "No ISO or firmware files imported yet. Tap 'Win11 ISO' above to select an official ARM64 image.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(images, key = { it.id }) { img ->
                    val progress = stagingProgress[img.id]
                    val isFirmware = img.kind == IsoKind.UEFI_FIRMWARE.name
                    val isStaged = img.stagedLocalPath != null && File(img.stagedLocalPath).exists()
                    MicaCard {
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (img.isHeaderValid) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                tint = if (img.isHeaderValid) StatusEmerald else StatusAmber
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    img.displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "${img.detectedFormat} • ${HostHardwareMonitor.formatBytes(img.sizeBytes)}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                    color = MaterialTheme.colorScheme.tertiary
                                )
                            }
                            IconButton(onClick = { onReverifyImage(img) }) {
                                Icon(Icons.Rounded.Refresh, contentDescription = "Re-verify ISO Header")
                            }
                            IconButton(onClick = { onDeleteImage(img) }) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove Image", tint = StatusRose)
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            img.validationNote,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        if (progress != null) {
                            LinearProgressIndicator(
                                progress = { progress },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(50))
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Staging to internal POSIX storage… ${(progress * 100).toInt()}%",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        } else {
                            val archHint = if (!isFirmware && img.kind == IsoKind.WINDOWS_11_ISO.name) {
                                IsoValidator.detectArchitectureHint(img.displayName, img.volumeLabel)
                            } else null
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    StatusPill(
                                        label = when {
                                            isFirmware && isStaged -> "64 MiB PFLASH READY"
                                            isStaged -> "POSIX STAGED"
                                            else -> "SAF ONLY — NEEDS STAGE"
                                        },
                                        accent = if (isStaged) StatusEmerald else StatusAmber
                                    )
                                    if (archHint != null) {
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
                                }
                                if (!isFirmware) {
                                    if (isStaged) {
                                        OutlinedButton(onClick = { onUnstageImage(img) }) {
                                            Text("Free Copy")
                                        }
                                    } else {
                                        OutlinedButton(onClick = { onStageImage(img) }) {
                                            Text("Stage for QEMU")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Virtual Disks Inventory
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Virtual Disks (QCOW2 v3)", style = MaterialTheme.typography.titleMedium)
                    OutlinedButton(onClick = onClearAllLogs) { Text("Clear Logs") }
                }
            }
            if (vms.isEmpty()) {
                item {
                    Text(
                        "Create a VM in the setup wizard to allocate a persistent sparse QCOW2 v3 disk image.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                items(vms, key = { "disk_${it.id}" }) { vm ->
                    val info = remember(vm.diskPath, vm.state) { Qcow2Creator.inspect(File(vm.diskPath)) }
                    val exceedsFree = vm.diskSizeGb > hardware.freeStorageGb
                    MicaCard {
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Memory, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(vm.name, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "Virtual: ${vm.diskSizeGb} GB (sparse) • Physical: ${HostHardwareMonitor.formatBytes(info.physicalSizeBytes)} • v${info.version}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                    color = if (info.isValidMagic) StatusEmerald else StatusRose
                                )
                            }
                            if (!info.isValidMagic) {
                                OutlinedButton(onClick = { onRecreateDisk(vm) }) {
                                    Text("Repair")
                                }
                            } else if (exceedsFree) {
                                StatusPill("LOW FREE SPACE", StatusAmber)
                            } else {
                                StatusPill("QCOW2 OK", StatusEmerald)
                            }
                        }
                        if (info.isValidMagic && exceedsFree) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "Sparse cap (${vm.diskSizeGb} GB) exceeds ${String.format(Locale.US, "%.1f", hardware.freeStorageGb)} GB free. Currently using ${HostHardwareMonitor.formatBytes(info.physicalSizeBytes)}; free space before physical storage is exhausted.",
                                style = MaterialTheme.typography.labelSmall,
                                color = StatusAmber
                            )
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(10.dp)) }
        }
    }
}
