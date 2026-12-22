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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.IsoImageEntity
import com.example.data.VmEntity
import com.example.data.VmState
import com.example.ui.components.FluentGradientButton
import com.example.ui.components.FluentSectionHeader
import com.example.ui.components.MicaCard
import com.example.ui.components.StatusPill
import com.example.ui.components.VmStateBadge
import com.example.ui.theme.StatusAmber
import com.example.ui.theme.StatusEmerald
import com.example.ui.theme.StatusRose
import com.example.vm.Qcow2Creator
import java.io.File

@Composable
fun VmsScreen(
    vms: List<VmEntity>,
    images: List<IsoImageEntity>,
    onCreateVm: () -> Unit,
    onOpenConsole: (String) -> Unit,
    onStartVm: (VmEntity) -> Unit,
    onPauseVm: (VmEntity) -> Unit,
    onResumeVm: (VmEntity) -> Unit,
    onShutdownVm: (VmEntity) -> Unit,
    onStopVm: (VmEntity) -> Unit,
    onResetVm: (VmEntity) -> Unit,
    onDeleteVm: (VmEntity) -> Unit,
    onAskAi: (String, VmEntity?) -> Unit,
    modifier: Modifier = Modifier
) {
    var pendingDeleteVm by remember { mutableStateOf<VmEntity?>(null) }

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
                    title = "Virtual Machines",
                    subtitle = "Real QEMU ARM64 configurations persisted on device",
                    trailing = {
                        FluentGradientButton(
                            text = "Create",
                            icon = Icons.Rounded.Add,
                            onClick = onCreateVm,
                            modifier = Modifier.testTag("vms_create_btn")
                        )
                    }
                )
            }

            if (vms.isEmpty()) {
                item {
                    MicaCard(highlighted = true) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(64.dp)
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Rounded.Computer,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(34.dp)
                                )
                            }
                            Spacer(Modifier.height(14.dp))
                            Text(
                                "No Virtual Machines Created",
                                style = MaterialTheme.typography.titleLarge
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "Use the guided setup wizard to allocate CPU cores, RAM, a sparse QCOW2 v3 virtual disk, and attach an official Windows 11 ARM64 ISO.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(16.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                FluentGradientButton(
                                    text = "Setup Wizard",
                                    icon = Icons.Rounded.Add,
                                    onClick = onCreateVm,
                                    modifier = Modifier.testTag("vms_empty_wizard_btn")
                                )
                                OutlinedButton(
                                    onClick = { onAskAi("Recommend the best Windows 11 ARM64 VM settings for my phone.", null) },
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.height(50.dp)
                                ) {
                                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Ask AI")
                                }
                            }
                        }
                    }
                }
            } else {
                items(vms, key = { it.id }) { vm ->
                    val state = runCatching { VmState.valueOf(vm.state) }.getOrDefault(VmState.STOPPED)
                    val iso = images.firstOrNull { it.id == vm.attachedIsoId }
                    val diskInfo = remember(vm.diskPath, vm.state) { Qcow2Creator.inspect(File(vm.diskPath)) }

                    MicaCard(
                        highlighted = state == VmState.RUNNING,
                        onClick = { onOpenConsole(vm.id) }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(46.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Rounded.Computer,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer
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
                                    iso?.displayName ?: "No installer ISO attached",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (iso != null) MaterialTheme.colorScheme.tertiary else StatusAmber,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            VmStateBadge(state)
                        }

                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            StatusPill("${vm.cpuCores} CORES", MaterialTheme.colorScheme.primary)
                            StatusPill("${vm.ramMb} MB RAM", MaterialTheme.colorScheme.secondary)
                            StatusPill(
                                "${vm.diskSizeGb} GB QCOW2",
                                if (diskInfo.isValidMagic) StatusEmerald else StatusRose
                            )
                        }

                        if (!vm.lastErrorMessage.isNullOrBlank()) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = "[${vm.lastErrorCode ?: "ERR"}] ${vm.lastErrorMessage}",
                                style = MaterialTheme.typography.bodySmall,
                                color = StatusRose,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                when (state) {
                                    VmState.STOPPED, VmState.ERROR -> {
                                        IconButton(onClick = { onStartVm(vm) }) {
                                            Icon(Icons.Rounded.PlayArrow, contentDescription = "Start VM", tint = StatusEmerald)
                                        }
                                    }
                                    VmState.RUNNING -> {
                                        IconButton(onClick = { onPauseVm(vm) }) {
                                            Icon(Icons.Rounded.Pause, contentDescription = "Pause VM", tint = StatusAmber)
                                        }
                                        IconButton(onClick = { onResetVm(vm) }) {
                                            Icon(Icons.Rounded.Refresh, contentDescription = "Reset VM", tint = MaterialTheme.colorScheme.tertiary)
                                        }
                                        IconButton(onClick = { onShutdownVm(vm) }) {
                                            Icon(Icons.Rounded.PowerSettingsNew, contentDescription = "Graceful ACPI Shutdown", tint = StatusAmber)
                                        }
                                        IconButton(onClick = { onStopVm(vm) }) {
                                            Icon(Icons.Rounded.Stop, contentDescription = "Force Stop VM", tint = StatusRose)
                                        }
                                    }
                                    VmState.PAUSED -> {
                                        IconButton(onClick = { onResumeVm(vm) }) {
                                            Icon(Icons.Rounded.PlayArrow, contentDescription = "Resume VM", tint = StatusEmerald)
                                        }
                                        IconButton(onClick = { onStopVm(vm) }) {
                                            Icon(Icons.Rounded.Stop, contentDescription = "Stop VM", tint = StatusRose)
                                        }
                                    }
                                    else -> {}
                                }
                                IconButton(onClick = { onOpenConsole(vm.id) }) {
                                    Icon(Icons.Rounded.Terminal, contentDescription = "Open Console", tint = MaterialTheme.colorScheme.primary)
                                }
                                IconButton(onClick = {
                                    onAskAi("Diagnose this VM (${vm.name}) and help me boot Windows 11 ARM64.", vm)
                                }) {
                                    Icon(Icons.Rounded.AutoAwesome, contentDescription = "Troubleshoot with AI", tint = MaterialTheme.colorScheme.secondary)
                                }
                            }
                            IconButton(onClick = { pendingDeleteVm = vm }) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete VM", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(12.dp)) }
        }
    }

    pendingDeleteVm?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeleteVm = null },
            title = { Text("Delete '${target.name}'?") },
            text = {
                Text("This permanently removes the VM configuration, sparse QCOW2 virtual disk file, UEFI NVRAM vars, and console logs.")
            },
            confirmButton = {
                TextButton(onClick = {
                    onDeleteVm(target)
                    pendingDeleteVm = null
                }) {
                    Text("Delete", color = StatusRose)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteVm = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}
