package com.example.ui.screens

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.automirrored.rounded.FactCheck
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.example.data.AccentPreset
import com.example.data.HostSettings
import com.example.ui.components.FluentSectionHeader
import com.example.ui.components.MicaCard
import com.example.ui.components.StatusPill
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.StatusAmber
import com.example.ui.theme.StatusEmerald
import com.example.vm.HostHardwareSnapshot

@Composable
fun SettingsScreen(
    hostSettings: HostSettings,
    hardware: HostHardwareSnapshot,
    onSelectAccent: (AccentPreset) -> Unit,
    onToggleAutoLandscape: (Boolean) -> Unit,
    onToggleDirectTouch: (Boolean) -> Unit,
    onToggleHostNotice: (Boolean) -> Unit,
    onSaveDefaultArgs: (String) -> Unit,
    onOpenDocs: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    modifier: Modifier = Modifier
) {
    var argsText by remember(hostSettings.defaultExtraQemuArgs) {
        mutableStateOf(hostSettings.defaultExtraQemuArgs)
    }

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
                    title = "Settings",
                    subtitle = "Fluent host preferences & QEMU virtualization defaults"
                )
            }

            item {
                MicaCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Palette, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text("Accent Theme", style = MaterialTheme.typography.titleMedium)
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AccentPreset.entries.forEach { preset ->
                            FilterChip(
                                selected = hostSettings.accentPreset == preset,
                                onClick = { onSelectAccent(preset) },
                                label = { Text(preset.label.substringBefore(" ")) }
                            )
                        }
                    }
                }
            }

            item {
                MicaCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Settings, contentDescription = null, tint = MaterialTheme.colorScheme.tertiary)
                        Spacer(Modifier.width(8.dp))
                        Text("Console & Input Defaults", style = MaterialTheme.typography.titleMedium)
                    }
                    Spacer(Modifier.height(6.dp))
                    SettingToggleRow(
                        title = "Auto-Landscape VM Console",
                        subtitle = "Automatically switch to fullscreen landscape when opening a VM.",
                        checked = hostSettings.autoLandscapeConsole,
                        onCheckedChange = onToggleAutoLandscape
                    )
                    SettingToggleRow(
                        title = "Direct Touchscreen Pointer",
                        subtitle = "Off = relative trackpad mouse mode (easier for tiny Win11 UI targets).",
                        checked = hostSettings.directTouchMode,
                        onCheckedChange = onToggleDirectTouch
                    )
                    SettingToggleRow(
                        title = "Show Honest Host Shell Banner",
                        subtitle = "Clarifies that the desktop shell is a VM manager, not a fake Windows OS.",
                        checked = hostSettings.showHostShellNotice,
                        onCheckedChange = onToggleHostNotice
                    )
                }
            }

            item {
                MicaCard {
                    Text("Default Extra QEMU Arguments", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = argsText,
                        onValueChange = { argsText = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = { onSaveDefaultArgs(argsText) }) {
                        Text("Save Defaults")
                    }
                }
            }

            item {
                MicaCard(highlighted = true, onClick = onOpenDiagnostics) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.AutoMirrored.Rounded.FactCheck, contentDescription = null, tint = MaterialTheme.colorScheme.tertiary)
                        Spacer(Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Test Environment & Diagnostics", style = MaterialTheme.typography.titleMedium)
                            Text("Run real QEMU, UEFI, TPM 2.0, storage, RAM & QMP boot probes", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            item {
                MicaCard(highlighted = true, onClick = onOpenDocs) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Build, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                        Spacer(Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("GitHub Actions APK Build & Limitations", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "How to bundle QEMU ARM64, UEFI firmware, and real Android hardware limits.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        StatusPill(
                            if (hardware.qemuBinaryPath != null) "OK" else "GUIDE",
                            if (hardware.qemuBinaryPath != null) StatusEmerald else StatusAmber
                        )
                    }
                }
            }

            item {
                MicaCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Info, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(8.dp))
                        Text("Device Diagnostics", style = MaterialTheme.typography.titleSmall)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Model: ${hardware.deviceModel}\n" +
                            "OS: ${hardware.androidVersion}\n" +
                            "Primary ABI: ${hardware.primaryAbi}\n" +
                            "KVM: ${hardware.kvmStatus.label}\n" +
                            "QEMU Binary: ${hardware.qemuBinaryPath ?: "Not bundled in APK"}\n" +
                            "swtpm TPM 2.0: ${hardware.swtpmBinaryPath ?: "Not bundled in APK"}\n" +
                            "UEFI Firmware: ${hardware.uefiFirmwarePath ?: "Not imported / bundled"}\n" +
                            "Staged ISOs: ${hardware.stagedIsoStorageMb} MB • VM Disks: ${hardware.vmStorageUsedMb} MB\n" +
                            "App Heap Used: ${hardware.appHeapUsedMb} MB",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            item { Spacer(Modifier.height(10.dp)) }
        }
    }
}

@Composable
fun DocsAndBuildGuideScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onBack)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 760.dp)
                .align(Alignment.CenterHorizontally)
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
            }
            Text("QEMU Build Guide & Platform Limits", style = MaterialTheme.typography.titleLarge)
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
                MicaCard(highlighted = true) {
                    Text("Honest Android Virtualization Limits", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "1. Hardware KVM (/dev/kvm): Most retail Android phones block /dev/kvm via kernel config and SELinux. Without root/custom KVM kernels, QEMU falls back to TCG software emulation — Windows 11 ARM64 boots slowly (minutes, not seconds).\n\n" +
                            "2. No Runtime Binary Downloads: To stay compliant with Google Play security policies (no Dynamic Code Loading), AVREST never downloads executable binaries from the internet. Instead, package libqemu-system-aarch64.so into app/src/main/jniLibs/arm64-v8a/.\n\n" +
                            "3. RAM & Low Memory Killer: Android kills background processes allocating too much RAM. Allocate at most 50–60% of total device RAM (e.g., 4 GB on an 8 GB phone).\n\n" +
                            "4. TPM 2.0 & Secure Boot: Official Windows 11 Setup checks for TPM 2.0. Without a companion swtpm daemon, use Shift+F10 during Setup to apply Microsoft's lab-bypass registry keys.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            item {
                MicaCard {
                    Text("GitHub Actions APK Workflow Included", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "This repository includes .github/workflows/android.yml to verify QEMU/UEFI assets, run unit tests, and upload a signed debug APK automatically on every push to main.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                            .padding(10.dp)
                    ) {
                        Text(
                            "# Bundled ARM64 QEMU & EDK2 UEFI firmware:\n" +
                                "app/src/main/jniLibs/arm64-v8a/libqemu-system-aarch64.so\n" +
                                "app/src/main/assets/firmware/edk2-aarch64-code.fdgz\n\n" +
                                "# Trigger GitHub Actions:\n" +
                                "git push origin main\n" +
                                "# Download artifact: AVREST-Windows11-Emulator-APK",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(10.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
