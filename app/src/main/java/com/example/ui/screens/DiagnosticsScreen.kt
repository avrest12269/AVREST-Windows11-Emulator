package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.FactCheck
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.HourglassEmpty
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ui.components.DiagnosticNoticeBanner
import com.example.ui.components.FluentGradientButton
import com.example.ui.components.MicaCard
import com.example.ui.components.StatusPill
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.StatusAmber
import com.example.ui.theme.StatusEmerald
import com.example.ui.theme.StatusRose
import com.example.vm.DiagnosticCheckResult
import com.example.vm.DiagnosticReport
import com.example.vm.DiagnosticStatus
import com.example.vm.ExecutionEnvironment
import com.example.vm.HostHardwareSnapshot
import com.example.vm.QemuHostCompatibility

@Composable
fun DiagnosticsScreen(
    hardware: HostHardwareSnapshot,
    report: DiagnosticReport?,
    isRunning: Boolean,
    liveChecks: List<DiagnosticCheckResult>,
    liveLogs: List<String>,
    onBack: () -> Unit,
    onRunTests: () -> Unit,
    onAskAi: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    BackHandler { onBack() }

    val displayedChecks = if (isRunning || report == null) liveChecks else report.checks
    val displayedLogs = if (isRunning || report == null) liveLogs else report.qemuLogs
    val passCount = displayedChecks.count { it.status == DiagnosticStatus.PASS }
    val warnCount = displayedChecks.count { it.status == DiagnosticStatus.WARN }
    val failCount = displayedChecks.count { it.status == DiagnosticStatus.FAIL }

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
            // Header
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Environment Diagnostics", style = MaterialTheme.typography.headlineSmall)
                        Text(
                            "Real QEMU, EDK2 UEFI, QCOW2 & QMP smoke tests — zero fake passes",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Live Device Compatibility & Runtime Identity Card
            item {
                DeviceCompatibilityCard(hardware = hardware)
            }

            if (!hardware.executionEnvironment.isPhysicalDevice) {
                item {
                    DiagnosticNoticeBanner(
                        title = "Development / Emulator Test — Not Your Physical Phone",
                        body = "The APK is running on ${hardware.executionEnvironment.label} (${hardware.primaryAbi}). " +
                            "These checks do NOT test your physical phone. Install the APK directly on your ARM64 Android phone (such as TECNO POVA 6 Pro 5G) to verify real arm64-v8a support, RAM, and QEMU execution.",
                        isWarning = true
                    )
                }
            }

            // Primary Action Card
            item {
                MicaCard(highlighted = true) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isRunning) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(24.dp),
                                    strokeWidth = 2.5.dp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            } else {
                                Icon(
                                    Icons.AutoMirrored.Rounded.FactCheck,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = when {
                                    isRunning -> "Running environment & compatibility checks…"
                                    report == null -> "Ready to test AVREST environment"
                                    !report.isPhysicalDeviceRun && report.failCount == 0 -> "DEV/EMULATOR TESTS PASSED (Not Physical Device)"
                                    !report.isPhysicalDeviceRun -> "DEV/EMULATOR RESULT — $failCount HOST CHECK(S) FAILED"
                                    report.isReadyForRealBoot && warnCount == 0 -> "PHYSICAL DEVICE READY — ALL CHECKS PASSED"
                                    report.isReadyForRealBoot -> "PHYSICAL DEVICE READY WITH WARNINGS"
                                    else -> "NOT READY — $failCount FAILED CHECK(S)"
                                },
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = when {
                                    isRunning || report == null -> MaterialTheme.colorScheme.onSurface
                                    !report.isPhysicalDeviceRun -> StatusAmber
                                    report.isReadyForRealBoot && warnCount == 0 -> StatusEmerald
                                    report.isReadyForRealBoot -> StatusAmber
                                    else -> StatusRose
                                }
                            )
                            Text(
                                text = if (report == null && !isRunning) {
                                    "Inspects real Build.SUPPORTED_ABIS, RAM, ELF headers, EDK2 SHA-256, QCOW2 v3, and QEMU/QMP."
                                } else {
                                    "${if (hardware.executionEnvironment.isPhysicalDevice) "PHYSICAL DEVICE" else "DEV/EMULATOR"} • $passCount PASS • $warnCount WARN • $failCount FAIL"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        FluentGradientButton(
                            text = if (isRunning) "Testing…" else "Test Environment",
                            icon = Icons.Rounded.PlayArrow,
                            enabled = !isRunning,
                            onClick = onRunTests,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("diagnostics_run_btn")
                        )
                        if (failCount > 0 || warnCount > 0) {
                            OutlinedButton(
                                onClick = {
                                    val failedSummary = displayedChecks
                                        .filter { it.status == DiagnosticStatus.FAIL || it.status == DiagnosticStatus.WARN }
                                        .joinToString("\n") { "- [${it.status.label}] ${it.title} (${it.errorCode ?: "WARN"}): ${it.summary} | ${it.details}" }
                                    onAskAi("Analyze these AVREST diagnostic results and tell me exactly how to fix each issue:\n$failedSummary")
                                },
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.height(50.dp)
                            ) {
                                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Fix with AI")
                            }
                        }
                    }

                    if (displayedChecks.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            StatusPill("$passCount PASS", StatusEmerald)
                            StatusPill("$warnCount WARN", StatusAmber)
                            StatusPill("$failCount FAIL", StatusRose)
                        }
                    }
                }
            }

            // Individual Check Result Cards
            items(displayedChecks, key = { it.id }) { check ->
                DiagnosticCheckCard(check)
            }

            // Real QEMU Logs Card
            item {
                MicaCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Terminal, contentDescription = null, tint = MaterialTheme.colorScheme.tertiary, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Real QEMU & Diagnostic Logs (${displayedLogs.size})", style = MaterialTheme.typography.titleSmall)
                        }
                        Row {
                            IconButton(
                                onClick = {
                                    val fullText = buildReportText(hardware, displayedChecks, displayedLogs)
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(ClipData.newPlainText("AVREST Diagnostic Report", fullText))
                                },
                                modifier = Modifier.testTag("diagnostics_copy_report_btn")
                            ) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy Full Report", modifier = Modifier.size(18.dp))
                            }
                            IconButton(
                                onClick = {
                                    val fullText = buildReportText(hardware, displayedChecks, displayedLogs)
                                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_SUBJECT, "AVREST Windows 11 Emulator Diagnostic Report")
                                        putExtra(Intent.EXTRA_TEXT, fullText)
                                    }
                                    context.startActivity(Intent.createChooser(shareIntent, "Share Diagnostic Report"))
                                },
                                modifier = Modifier.testTag("diagnostics_share_report_btn")
                            ) {
                                Icon(Icons.Rounded.Share, contentDescription = "Share Full Report", modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF050912))
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                            .padding(10.dp)
                    ) {
                        Text(
                            text = if (displayedLogs.isEmpty()) {
                                "Tap 'Test Environment' to stream real ELF, firmware, QCOW2, QEMU, and QMP output here."
                            } else {
                                displayedLogs.joinToString("\n")
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            item { Spacer(Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun DiagnosticCheckCard(check: DiagnosticCheckResult) {
    val (accent, icon) = when (check.status) {
        DiagnosticStatus.PASS -> StatusEmerald to Icons.Rounded.CheckCircle
        DiagnosticStatus.WARN -> StatusAmber to Icons.Rounded.WarningAmber
        DiagnosticStatus.FAIL -> StatusRose to Icons.Rounded.ErrorOutline
        DiagnosticStatus.RUNNING -> MaterialTheme.colorScheme.primary to Icons.Rounded.HourglassEmpty
        DiagnosticStatus.PENDING -> MaterialTheme.colorScheme.onSurfaceVariant to Icons.Rounded.HourglassEmpty
    }

    MicaCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (check.status == DiagnosticStatus.RUNNING) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = accent
                )
            } else {
                Icon(icon, contentDescription = check.status.label, tint = accent, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(check.title, style = MaterialTheme.typography.titleSmall)
                Text(
                    check.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (check.status == DiagnosticStatus.FAIL) StatusRose else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            StatusPill(
                label = if (check.durationMs > 0L) "${check.status.label} ${check.durationMs}ms" else check.status.label,
                accent = accent
            )
        }

        if (!check.errorCode.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Code: ${check.errorCode}",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                color = StatusRose
            )
        }

        if (check.details.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = check.details,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (!check.remediation.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Fix: ${check.remediation}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.tertiary
            )
        }
    }
}

@Composable
private fun DeviceCompatibilityCard(hardware: HostHardwareSnapshot) {
    val isPhysical = hardware.executionEnvironment == ExecutionEnvironment.PHYSICAL_ANDROID_DEVICE
    val envAccent = if (isPhysical) StatusEmerald else StatusAmber
    val arm64Accent = when {
        hardware.isArm64 -> StatusEmerald
        isPhysical -> StatusRose
        else -> StatusAmber
    }
    val qemuAccent = when (hardware.qemuHostCompatibility) {
        QemuHostCompatibility.COMPATIBLE_ARM64 -> StatusEmerald
        QemuHostCompatibility.INCOMPATIBLE_DEV_HOST -> StatusAmber
        else -> StatusRose
    }

    MicaCard(
        modifier = Modifier.testTag("diagnostics_device_compat_card"),
        highlighted = isPhysical && hardware.isArm64
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                Icon(
                    imageVector = Icons.Rounded.PhoneAndroid,
                    contentDescription = null,
                    tint = envAccent,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "Device Compatibility",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                )
            }
            StatusPill(
                label = when (hardware.executionEnvironment) {
                    ExecutionEnvironment.PHYSICAL_ANDROID_DEVICE -> "REAL DEVICE"
                    ExecutionEnvironment.ANDROID_EMULATOR -> "EMULATOR"
                    ExecutionEnvironment.DEV_TEST_HOST -> "DEV HOST"
                },
                accent = envAccent
            )
        }
        Spacer(Modifier.height(10.dp))

        CompatRow("Device Model", hardware.deviceModel)
        CompatRow("Android Version", hardware.androidVersion)
        CompatRow("Build.SUPPORTED_ABIS", hardware.supportedAbis.joinToString(", "))
        CompatRow(
            "arm64-v8a Support",
            if (hardware.isArm64) "SUPPORTED" else if (isPhysical) "NOT SUPPORTED" else "NOT ON THIS HOST (Emulator/Dev)",
            valueColor = arm64Accent
        )
        CompatRow(
            "Available / Total RAM",
            "${hardware.availableRamMb} MB free / ${hardware.totalRamMb} MB (safe max ${hardware.maxSafeFreeRamMb} MB • default 1024 MB)"
        )
        CompatRow(
            "CPU & Virtualization",
            "${hardware.cpuCores} cores • ${hardware.kvmStatus.label}"
        )
        HorizontalDivider(
            modifier = Modifier.padding(vertical = 8.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Rounded.Memory,
                contentDescription = null,
                tint = qemuAccent,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = "QEMU Binary Compatibility",
                style = MaterialTheme.typography.labelLarge
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = buildString {
                append(hardware.qemuHostCompatibility.label)
                hardware.qemuElfMachine?.let { elf ->
                    append(" • ELF e_machine=$elf")
                    if (elf == 183) append(" (AArch64)")
                }
            },
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
            color = qemuAccent
        )
    }
}

@Composable
private fun CompatRow(
    label: String,
    value: String,
    valueColor: Color = MaterialTheme.colorScheme.onSurface
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.42f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
            color = valueColor,
            modifier = Modifier.weight(0.58f)
        )
    }
}

private fun buildReportText(
    hardware: HostHardwareSnapshot,
    checks: List<DiagnosticCheckResult>,
    logs: List<String>
): String = buildString {
    appendLine("=== AVREST Windows 11 Emulator Diagnostic Report ===")
    appendLine("Execution Environment: ${hardware.executionEnvironment.label}")
    appendLine("Physical Device Tested: ${if (hardware.executionEnvironment.isPhysicalDevice) "YES" else "NO (Simulated/Emulator/Dev Host — install APK on phone for real test)"}")
    appendLine("Device: ${hardware.deviceModel}")
    appendLine("Android: ${hardware.androidVersion}")
    appendLine("Build.SUPPORTED_ABIS: ${hardware.supportedAbis.joinToString(", ")}")
    appendLine("arm64-v8a Supported: ${if (hardware.isArm64) "YES" else "NO (on this host)"}")
    appendLine("RAM: ${hardware.availableRamMb} MB free / ${hardware.totalRamMb} MB total (safe max ${hardware.maxSafeFreeRamMb} MB)")
    appendLine("QEMU Host Compatibility: ${hardware.qemuHostCompatibility.label}")
    appendLine("Summary: ${checks.count { it.status == DiagnosticStatus.PASS }} PASS | ${checks.count { it.status == DiagnosticStatus.WARN }} WARN | ${checks.count { it.status == DiagnosticStatus.FAIL }} FAIL")
    appendLine()
    checks.forEach { c ->
        appendLine("[${c.status.label}] ${c.title} (${c.durationMs}ms)")
        appendLine("  Status: ${c.summary}")
        if (!c.errorCode.isNullOrBlank()) appendLine("  Error: ${c.errorCode}")
        if (c.details.isNotBlank()) {
            c.details.lines().forEach { appendLine("  $it") }
        }
        if (!c.remediation.isNullOrBlank()) appendLine("  Fix: ${c.remediation}")
        appendLine()
    }
    appendLine("=== Raw Console & Probe Logs (${logs.size}) ===")
    logs.forEach { appendLine(it) }
}
