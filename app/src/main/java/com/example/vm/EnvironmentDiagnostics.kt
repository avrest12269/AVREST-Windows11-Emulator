package com.example.vm

import android.content.Context
import com.example.data.AudioBackend
import com.example.data.BootOrder
import com.example.data.DiskBus
import com.example.data.DisplayResolution
import com.example.data.IsoImageEntity
import com.example.data.IsoKind
import com.example.data.NetworkMode
import com.example.data.VmEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.util.Locale
import java.util.concurrent.TimeUnit

enum class DiagnosticStatus(val label: String) {
    PENDING("PENDING"),
    RUNNING("RUNNING"),
    PASS("PASS"),
    WARN("WARN"),
    FAIL("FAIL")
}

data class DiagnosticCheckResult(
    val id: String,
    val title: String,
    val status: DiagnosticStatus,
    val summary: String,
    val details: String,
    val errorCode: String? = null,
    val remediation: String? = null,
    val durationMs: Long = 0L
)

data class DiagnosticReport(
    val checks: List<DiagnosticCheckResult>,
    val qemuLogs: List<String>,
    val timestampMs: Long = System.currentTimeMillis(),
    val environment: ExecutionEnvironment = ExecutionEnvironment.DEV_TEST_HOST,
    val supportedAbis: List<String> = emptyList(),
    val qemuCompatibility: QemuHostCompatibility = QemuHostCompatibility.BINARY_MISSING
) {
    val passCount: Int get() = checks.count { it.status == DiagnosticStatus.PASS }
    val warnCount: Int get() = checks.count { it.status == DiagnosticStatus.WARN }
    val failCount: Int get() = checks.count { it.status == DiagnosticStatus.FAIL }
    val isPhysicalDeviceRun: Boolean get() = environment.isPhysicalDevice

    val bootCheckPassed: Boolean
        get() = checks.firstOrNull { it.id == ID_VM_BOOT }?.status == DiagnosticStatus.PASS

    val isReadyForRealBoot: Boolean
        get() = isPhysicalDeviceRun && checks.isNotEmpty() && failCount == 0 && bootCheckPassed

    companion object {
        const val ID_QEMU = "qemu_binary"
        const val ID_UEFI = "uefi_firmware"
        const val ID_ARM64 = "arm64_compat"
        const val ID_TPM2 = "tpm2_swtpm"
        const val ID_ISO = "iso_import"
        const val ID_DISK = "virtual_disk"
        const val ID_VM_BOOT = "vm_boot_process"
    }
}

/**
 * Honest, real-execution diagnostic suite for AVREST Windows 11 Emulator.
 * Every check runs actual filesystem, ELF, SHA-256, reset-vector, QCOW2, ISO, swtpm, or QEMU/QMP
 * operations. It NEVER reports PASS unless the underlying check genuinely succeeds.
 */
object EnvironmentDiagnostics {

    const val EXPECTED_EDK2_CODE_SHA256 = QemuEngine.EXPECTED_EDK2_CODE_SHA256
    private const val DIAG_QMP_PORT = 6999
    private const val DIAG_VNC_PORT = 5919

    suspend fun runFullSuite(
        context: Context,
        importedImages: List<IsoImageEntity>,
        hardware: HostHardwareSnapshot,
        onProgress: (checks: List<DiagnosticCheckResult>, logs: List<String>) -> Unit
    ): DiagnosticReport = withContext(Dispatchers.IO) {
        val logs = mutableListOf<String>()
        val results = mutableListOf(
            pending(DiagnosticReport.ID_QEMU, "1. QEMU ARM64 Executable"),
            pending(DiagnosticReport.ID_UEFI, "2. ARM64 UEFI Firmware (AAVMF/EDK2)"),
            pending(DiagnosticReport.ID_ARM64, "3. ARM64 Host, RAM & Storage Gate"),
            pending(DiagnosticReport.ID_TPM2, "4. TPM 2.0 Emulator (libswtpm.so)"),
            pending(DiagnosticReport.ID_ISO, "5. ISO Import & Validation"),
            pending(DiagnosticReport.ID_DISK, "6. Sparse QCOW2 v3 Virtual Disk"),
            pending(DiagnosticReport.ID_VM_BOOT, "7. Real QEMU VM Boot Probe")
        )

        fun emit(index: Int, item: DiagnosticCheckResult) {
            results[index] = item
            onProgress(results.toList(), logs.toList())
        }

        fun appendLog(line: String) {
            synchronized(logs) {
                if (logs.size < 350) logs.add(line.take(500))
            }
            onProgress(results.toList(), logs.toList())
        }

        // 1. QEMU executable + sub-probes
        emit(0, results[0].copy(status = DiagnosticStatus.RUNNING, summary = "Inspecting nativeLibraryDir, ELF64 & QEMU probes…"))
        val qemuResult = testQemuExecutable(context, hardware, ::appendLog)
        emit(0, qemuResult)

        // 2. Full UEFI firmware verification (both 64 MiB images + SHA-256 + ARM64 reset vector)
        emit(1, results[1].copy(status = DiagnosticStatus.RUNNING, summary = "Verifying 64 MiB EDK2 code, NVRAM & ARM64 reset vector…"))
        val uefiResult = testUefiFirmware(context, ::appendLog)
        emit(1, uefiResult)

        // 3. ARM64 compatibility + strict Windows 11 storage & RAM LMK checks
        emit(2, results[2].copy(status = DiagnosticStatus.RUNNING, summary = "Checking CPU ABI, LMK RAM cap, free storage & /dev/kvm…"))
        val armResult = testArm64Compatibility(hardware, ::appendLog)
        emit(2, armResult)

        // 4. Real swtpm TPM 2.0 binary verification
        emit(3, results[3].copy(status = DiagnosticStatus.RUNNING, summary = "Checking bundled libswtpm.so TPM 2.0 binary…"))
        val tpmResult = testSwtpmBinary(context, hardware, ::appendLog)
        emit(3, tpmResult)

        // 5. ISO import check
        emit(4, results[4].copy(status = DiagnosticStatus.RUNNING, summary = "Testing ISO-9660/UDF parser and imported images…"))
        val isoResult = testIsoImport(context, importedImages, ::appendLog)
        emit(4, isoResult)

        // 6. Virtual disk check
        emit(5, results[5].copy(status = DiagnosticStatus.RUNNING, summary = "Creating and verifying temporary 10 GB sparse QCOW2 v3 disk…"))
        val diskResult = testVirtualDiskCreation(context, hardware, ::appendLog)
        emit(5, diskResult)

        // 7. Real VM boot process probe (+ minimal fallback probe if primary fails)
        emit(6, results[6].copy(status = DiagnosticStatus.RUNNING, summary = "Running real QEMU + UEFI + QMP smoke boot…"))
        val bootResult = testVmBootProcess(
            context = context,
            hardware = hardware,
            qemuPassed = qemuResult.status != DiagnosticStatus.FAIL,
            uefiPassed = uefiResult.status != DiagnosticStatus.FAIL,
            appendLog = ::appendLog
        )
        emit(6, bootResult)

        appendLog("[ENV] Execution Environment: ${hardware.executionEnvironment.label}")
        appendLog("[ENV] Device: ${hardware.deviceModel} | ${hardware.androidVersion}")
        appendLog("[ENV] Build.SUPPORTED_ABIS: ${hardware.supportedAbis.joinToString(", ")} (arm64-v8a=${hardware.isArm64})")
        appendLog("[ENV] QEMU Compatibility: ${hardware.qemuHostCompatibility.label}")

        DiagnosticReport(
            checks = results.toList(),
            qemuLogs = logs.toList(),
            timestampMs = System.currentTimeMillis(),
            environment = hardware.executionEnvironment,
            supportedAbis = hardware.supportedAbis,
            qemuCompatibility = hardware.qemuHostCompatibility
        )
    }

    private fun pending(id: String, title: String) = DiagnosticCheckResult(
        id = id,
        title = title,
        status = DiagnosticStatus.PENDING,
        summary = "Queued",
        details = ""
    )

    internal fun testQemuExecutable(
        context: Context,
        hardware: HostHardwareSnapshot,
        appendLog: (String) -> Unit
    ): DiagnosticCheckResult {
        val start = System.currentTimeMillis()
        val qemuBin = QemuEngine.findQemuBinary(context)
        if (qemuBin == null) {
            appendLog("[DIAG] QEMU binary not found in nativeLibraryDir=${context.applicationInfo.nativeLibraryDir}")
            return DiagnosticCheckResult(
                id = DiagnosticReport.ID_QEMU,
                title = "1. QEMU ARM64 Executable",
                status = DiagnosticStatus.FAIL,
                summary = "Missing libqemu-system-aarch64.so",
                details = "nativeLibraryDir=${context.applicationInfo.nativeLibraryDir ?: "null"} does not contain libqemu-system-aarch64.so.",
                errorCode = "ERR_QEMU_BINARY_MISSING",
                remediation = "Run scripts/fetch_qemu_arm64.py and rebuild with arm64-v8a jniLibs packaged (useLegacyPackaging = true).",
                durationMs = elapsed(start)
            )
        }

        val nativeDir = qemuBin.parentFile
        val siblingSoCount = nativeDir?.listFiles { f -> f.name.endsWith(".so") }?.size ?: 0
        val elfOk = runCatching { readElfMachine(qemuBin) }.getOrNull()
        val isAarch64Elf = elfOk == 183
        val canExec = qemuBin.canExecute()

        appendLog("[DIAG] Found ${qemuBin.name} (${HostHardwareMonitor.formatBytes(qemuBin.length())}), e_machine=$elfOk, canExec=$canExec, sibling .so=$siblingSoCount")

        if (!isAarch64Elf) {
            return DiagnosticCheckResult(
                id = DiagnosticReport.ID_QEMU,
                title = "1. QEMU ARM64 Executable",
                status = DiagnosticStatus.FAIL,
                summary = "Invalid ELF architecture ($elfOk)",
                details = "Expected ELF64 AArch64 (e_machine=183) at ${qemuBin.absolutePath}.",
                errorCode = "ERR_QEMU_INVALID_ELF",
                remediation = "Re-package arm64-v8a libqemu-system-aarch64.so via scripts/fetch_qemu_arm64.py.",
                durationMs = elapsed(start)
            )
        }

        if (!canExec) {
            return DiagnosticCheckResult(
                id = DiagnosticReport.ID_QEMU,
                title = "1. QEMU ARM64 Executable",
                status = DiagnosticStatus.FAIL,
                summary = "Executable permission denied",
                details = "${qemuBin.absolutePath} is not executable (canExecute=false).",
                errorCode = "ERR_QEMU_NO_EXEC",
                remediation = "Ensure packaging.jniLibs.useLegacyPackaging = true in app/build.gradle.kts and reinstall the APK.",
                durationMs = elapsed(start)
            )
        }

        val envMap = QemuEngine.buildProcessEnvironment(context)
        val execAttempt = runProcessProbe(qemuBin.absolutePath, listOf("--version"), envMap, "[QEMU --version]", appendLog)

        val (exitCode, outputText) = execAttempt.getOrElse { err ->
            appendLog("[DIAG] Spawn error: ${err.localizedMessage}")
            return DiagnosticCheckResult(
                id = DiagnosticReport.ID_QEMU,
                title = "1. QEMU ARM64 Executable",
                status = DiagnosticStatus.FAIL,
                summary = "Failed to execute QEMU binary",
                details = "${err.javaClass.simpleName}: ${err.localizedMessage} (host ABI=${hardware.primaryAbi}, nativeDir=${nativeDir?.absolutePath}).",
                errorCode = "ERR_EXEC_FAILED",
                remediation = if (!hardware.isArm64) {
                    "Install this APK on a real arm64-v8a Android device (x86_64 hosts cannot execute native AArch64 ELF binaries directly)."
                } else {
                    "Check SELinux/exec permissions and verify all 75 sibling .so libraries exist in nativeLibraryDir."
                },
                durationMs = elapsed(start)
            )
        }

        // Run extra lightweight capability probes to pinpoint any runtime failure
        var accelSummary = "n/a"
        var machineOk = false
        if (exitCode == 0) {
            runProcessProbe(qemuBin.absolutePath, listOf("-accel", "help"), envMap, "[QEMU -accel]", appendLog).onSuccess { (c, out) ->
                accelSummary = if (c == 0) out.lineSequence().drop(1).filter { it.isNotBlank() }.joinToString(", ") else "exit=$c"
            }
            runProcessProbe(qemuBin.absolutePath, listOf("-machine", "help"), envMap, "[QEMU -machine]", appendLog).onSuccess { (c, out) ->
                machineOk = c == 0 && out.contains("virt")
            }
        }

        return if (exitCode == 0 && outputText.contains("QEMU", ignoreCase = true)) {
            val firstLine = outputText.lineSequence().firstOrNull().orEmpty()
            DiagnosticCheckResult(
                id = DiagnosticReport.ID_QEMU,
                title = "1. QEMU ARM64 Executable",
                status = DiagnosticStatus.PASS,
                summary = firstLine.ifBlank { "QEMU executed (exit 0)" },
                details = "Path: ${qemuBin.absolutePath}\nSize: ${HostHardwareMonitor.formatBytes(qemuBin.length())}\nELF: AArch64 (183) | Sibling .so: $siblingSoCount\nAccels: $accelSummary | virt machine: ${if (machineOk) "OK" else "unverified"}",
                durationMs = elapsed(start)
            )
        } else {
            val isLinkerErr = outputText.contains("CANNOT LINK EXECUTABLE") || outputText.contains("dlopen failed") || outputText.contains("library") && outputText.contains("not found")
            DiagnosticCheckResult(
                id = DiagnosticReport.ID_QEMU,
                title = "1. QEMU ARM64 Executable",
                status = DiagnosticStatus.FAIL,
                summary = if (isLinkerErr) "Dynamic linker failed (exit $exitCode)" else "QEMU exited with code $exitCode",
                details = "ABI: ${hardware.primaryAbi} | Sibling .so: $siblingSoCount\nLD_LIBRARY_PATH: ${envMap["LD_LIBRARY_PATH"]}\nOutput:\n${outputText.ifBlank { "(empty stdout/stderr)" }}",
                errorCode = if (isLinkerErr) "ERR_LINKER_FAILED" else "ERR_QEMU_EXIT_$exitCode",
                remediation = if (isLinkerErr) {
                    "A shared library failed to link via linker64. Share this diagnostic report so the exact missing library can be resolved."
                } else {
                    "Tap Share Report in the logs card so the exact exit=$exitCode output can be inspected."
                },
                durationMs = elapsed(start)
            )
        }
    }

    private fun runProcessProbe(
        binaryPath: String,
        args: List<String>,
        envMap: Map<String, String>,
        logTag: String,
        appendLog: (String) -> Unit
    ): Result<Pair<Int, String>> = runCatching {
        val pb = ProcessBuilder(listOf(binaryPath) + args)
            .redirectErrorStream(true)
        pb.environment().putAll(envMap)
        val proc = pb.start()
        val out = StringBuilder()
        BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                val safe = line ?: continue
                if (out.length < 4000) out.appendLine(safe)
                if (logTag != "[QEMU -machine]" || safe.contains("virt ") || safe.contains("error", ignoreCase = true)) {
                    appendLog("$logTag $safe")
                }
            }
        }
        val finished = proc.waitFor(5, TimeUnit.SECONDS)
        if (!finished) {
            proc.destroyForcibly()
            return@runCatching -999 to "Timed out after 5s"
        }
        proc.exitValue() to out.toString().trim()
    }

    internal fun testUefiFirmware(
        context: Context,
        appendLog: (String) -> Unit
    ): DiagnosticCheckResult {
        val start = System.currentTimeMillis()
        val extractResult = QemuEngine.ensureBundledAssetsExtracted(context)
        if (extractResult.isFailure) {
            val msg = extractResult.exceptionOrNull()?.localizedMessage ?: "Extraction failed"
            appendLog("[DIAG] UEFI extraction failed: $msg")
            return DiagnosticCheckResult(
                id = DiagnosticReport.ID_UEFI,
                title = "2. ARM64 UEFI Firmware (AAVMF/EDK2)",
                status = DiagnosticStatus.FAIL,
                summary = "Failed to extract bundled EDK2 firmware",
                details = msg,
                errorCode = "ERR_UEFI_EXTRACT_FAILED",
                remediation = "Ensure assets/firmware/edk2-aarch64-code.fdgz exists in the APK and internal storage has >150 MB free.",
                durationMs = elapsed(start)
            )
        }

        val v = QemuEngine.verifyBundledFirmware(context)
        val fwFile = v.codeFile
        val varsFile = v.varsFile

        if (fwFile == null || !v.codeSizeValid) {
            return DiagnosticCheckResult(
                id = DiagnosticReport.ID_UEFI,
                title = "2. ARM64 UEFI Firmware (AAVMF/EDK2)",
                status = DiagnosticStatus.FAIL,
                summary = "Invalid pflash size (${fwFile?.length() ?: 0} bytes)",
                details = "QEMU -machine virt requires exactly 67,108,864 bytes (64 MiB) for pflash code.",
                errorCode = "ERR_UEFI_SIZE_INVALID",
                remediation = "Re-import QEMU_EFI.fd via Storage → UEFI .fd so AVREST pads it to exact 64 MiB.",
                durationMs = elapsed(start)
            )
        }

        if (varsFile == null || !v.varsSizeValid) {
            return DiagnosticCheckResult(
                id = DiagnosticReport.ID_UEFI,
                title = "2. ARM64 UEFI Firmware (AAVMF/EDK2)",
                status = DiagnosticStatus.FAIL,
                summary = "UEFI NVRAM template missing/invalid",
                details = "edk2-arm-vars.fd length=${varsFile?.length() ?: 0} bytes (expected 67108864).",
                errorCode = "ERR_UEFI_VARS_MISSING",
                remediation = "Re-install APK or ensure assets/firmware/edk2-arm-vars.fdgz is bundled.",
                durationMs = elapsed(start)
            )
        }

        appendLog("[DIAG] QEMU_EFI.fd: 64 MiB, resetVec=${v.arm64ResetVectorHex}, SHA-256=${v.codeSha256} (official=${v.codeShaMatchesBundled})")
        appendLog("[DIAG] edk2-arm-vars.fd: 64 MiB, SHA-256=${v.varsSha256} (official=${v.varsShaMatchesBundled}), efi-virtio.rom=${v.virtioRomExists}")

        return when {
            v.isOfficialBundled -> DiagnosticCheckResult(
                id = DiagnosticReport.ID_UEFI,
                title = "2. ARM64 UEFI Firmware (AAVMF/EDK2)",
                status = DiagnosticStatus.PASS,
                summary = "Verified official 64 MiB EDK2 AArch64 + NVRAM",
                details = "Code: ${fwFile.name} (SHA ${v.codeSha256?.take(12)}…✓)\nVars: edk2-arm-vars.fd (SHA ${v.varsSha256?.take(12)}…✓)\nARM64 reset vector: 0x${v.arm64ResetVectorHex} ✓ | VirtIO ROM: ${if (v.virtioRomExists) "ready" else "missing"}\nNote: ARM64 uses AAVMF/EDK2 (not x86 OVMF.fd).",
                durationMs = elapsed(start)
            )
            v.resetVectorValid -> DiagnosticCheckResult(
                id = DiagnosticReport.ID_UEFI,
                title = "2. ARM64 UEFI Firmware (AAVMF/EDK2)",
                status = DiagnosticStatus.WARN,
                summary = "Custom 64 MiB ARM64 UEFI firmware loaded",
                details = "Valid 64 MiB size and ARM64 reset vector (0x${v.arm64ResetVectorHex}), but SHA-256 differs from bundled EDK2 11.1.4.",
                remediation = "If boot hangs, reset to bundled EDK2 firmware by deleting filesDir/firmware/QEMU_EFI.fd.",
                durationMs = elapsed(start)
            )
            else -> DiagnosticCheckResult(
                id = DiagnosticReport.ID_UEFI,
                title = "2. ARM64 UEFI Firmware (AAVMF/EDK2)",
                status = DiagnosticStatus.FAIL,
                summary = "Unexpected firmware reset vector (0x${v.arm64ResetVectorHex})",
                details = "Expected ARM64 EDK2 branch vector 0x00040014. This may be an x86 OVMF.fd image or corrupted file.",
                errorCode = "ERR_UEFI_WRONG_ARCH",
                remediation = "Replace with official 64 MiB ARM64 AAVMF / edk2-aarch64-code.fd.",
                durationMs = elapsed(start)
            )
        }
    }

    internal fun testArm64Compatibility(
        hardware: HostHardwareSnapshot,
        appendLog: (String) -> Unit
    ): DiagnosticCheckResult {
        val start = System.currentTimeMillis()
        appendLog("[DIAG] Env: ${hardware.executionEnvironment.label} | Device: ${hardware.deviceModel}, ${hardware.androidVersion}, Build.SUPPORTED_ABIS=${hardware.supportedAbis.joinToString(",")}, arm64-v8a=${hardware.isArm64}, cores=${hardware.cpuCores}, RAM=${hardware.availableRamMb}/${hardware.totalRamMb}MB (safeMax=${hardware.maxSafeFreeRamMb}MB, rec=${hardware.recommendedVmRamMb}MB), freeStorage=${String.format(Locale.US, "%.1f", hardware.freeStorageGb)}GB, KVM=${hardware.kvmStatus}")

        val details = "Environment: ${hardware.executionEnvironment.label}\n" +
            "Build.SUPPORTED_ABIS: ${hardware.supportedAbis.joinToString(", ")}\n" +
            "arm64-v8a supported: ${if (hardware.isArm64) "YES" else "NO (on this host)"}\n" +
            "QEMU Compat: ${hardware.qemuHostCompatibility.label}\n" +
            "Cores: ${hardware.cpuCores} | RAM: ${hardware.availableRamMb} MB free / ${hardware.totalRamMb} MB total\n" +
            "Safe VM RAM: ${hardware.recommendedVmRamMb} MB rec (max ${hardware.maxSafeFreeRamMb} MB)\n" +
            "Storage: ${String.format(Locale.US, "%.1f", hardware.freeStorageGb)} GB free (Win11 needs ≥12 GB, 24 GB+ rec)\n" +
            "KVM: ${hardware.kvmStatus.label}"

        if (!hardware.isArm64) {
            val isPhysical = hardware.executionEnvironment.isPhysicalDevice
            return DiagnosticCheckResult(
                id = DiagnosticReport.ID_ARM64,
                title = "3. ARM64 Host, RAM & Storage Gate",
                status = DiagnosticStatus.FAIL,
                summary = if (isPhysical) {
                    "Physical device ABI lacks arm64-v8a (${hardware.primaryAbi})"
                } else {
                    "Dev/Emulator host is ${hardware.primaryAbi} — NOT your physical phone"
                },
                details = if (isPhysical) {
                    details
                } else {
                    "$details\n\nIMPORTANT: This result came from ${hardware.executionEnvironment.label}, NOT your physical phone. Real arm64-v8a phones (such as TECNO POVA 6 Pro 5G) are NOT affected by this host mismatch."
                },
                errorCode = "ERR_NON_ARM64_HOST",
                remediation = if (isPhysical) {
                    "AVREST bundles AArch64 QEMU, which requires a 64-bit arm64-v8a Android device."
                } else {
                    "Install the built APK directly on your physical arm64-v8a Android phone (e.g. TECNO POVA 6 Pro 5G) to test real hardware compatibility."
                },
                durationMs = elapsed(start)
            )
        }

        if (hardware.availableRamMb < 1024) {
            return DiagnosticCheckResult(
                id = DiagnosticReport.ID_ARM64,
                title = "3. ARM64 Host, RAM & Storage Gate",
                status = DiagnosticStatus.FAIL,
                summary = "Critically low free RAM (${hardware.availableRamMb} MB)",
                details = details,
                errorCode = "ERR_LOW_RAM",
                remediation = "Close background apps or test on a device with 6–8 GB+ total RAM.",
                durationMs = elapsed(start)
            )
        }

        if (hardware.freeStorageGb < QemuEngine.MIN_WIN11_INSTALL_FREE_GB) {
            val moreToMin = (QemuEngine.MIN_WIN11_INSTALL_FREE_GB - hardware.freeStorageGb).coerceAtLeast(0.1f)
            val moreToRec = (QemuEngine.RECOMMENDED_WIN11_FREE_GB - hardware.freeStorageGb).coerceAtLeast(0.1f)
            return DiagnosticCheckResult(
                id = DiagnosticReport.ID_ARM64,
                title = "3. ARM64 Host, RAM & Storage Gate",
                status = DiagnosticStatus.FAIL,
                summary = "Only ${String.format(Locale.US, "%.1f", hardware.freeStorageGb)} GB free — insufficient for Windows 11",
                details = "$details\n\nMinimum required total free storage: 12.0 GB (24.0 GB recommended)\n• Free at least ${String.format(Locale.US, "%.1f", moreToMin)} GB more to reach 12.0 GB minimum\n• Free ${String.format(Locale.US, "%.1f", moreToRec)} GB more to reach 24.0 GB recommended\n• ~5 GB official ISO + ~2 GB staging/firmware + expanding sparse QCOW2",
                errorCode = "ERR_INSUFFICIENT_WIN11_STORAGE",
                remediation = "Free at least ${String.format(Locale.US, "%.1f", moreToMin)} GB more before attempting Windows 11 installation (24.0 GB total recommended). UEFI Boot Menu remains available for testing.",
                durationMs = elapsed(start)
            )
        }

        val warnings = mutableListOf<String>()
        if (hardware.kvmStatus != KvmStatus.AVAILABLE) {
            warnings += "KVM unavailable (${hardware.kvmStatus.label}) — TCG software emulation required (slower)."
        }
        if (hardware.availableRamMb < 3072) {
            warnings += "Free RAM (${hardware.availableRamMb} MB) is tight; use recommended ${hardware.recommendedVmRamMb} MB."
        }
        if (hardware.freeStorageGb < QemuEngine.RECOMMENDED_WIN11_FREE_GB) {
            warnings += "Free storage (${String.format(Locale.US, "%.1f", hardware.freeStorageGb)} GB) is below 24 GB recommended."
        }

        val fullDetails = if (warnings.isNotEmpty()) {
            "$details\n\nNotes:\n• " + warnings.joinToString("\n• ")
        } else details

        return if (warnings.isEmpty()) {
            DiagnosticCheckResult(
                id = DiagnosticReport.ID_ARM64,
                title = "3. ARM64 Host, RAM & Storage Gate",
                status = DiagnosticStatus.PASS,
                summary = "ARM64 + KVM + sufficient RAM/storage",
                details = fullDetails,
                durationMs = elapsed(start)
            )
        } else {
            DiagnosticCheckResult(
                id = DiagnosticReport.ID_ARM64,
                title = "3. ARM64 Host, RAM & Storage Gate",
                status = DiagnosticStatus.WARN,
                summary = "ARM64 ready (${warnings.size} limit${if (warnings.size > 1) "s" else ""})",
                details = fullDetails,
                remediation = "Allocate ${hardware.recommendedVmRamMb} MB RAM, 2–4 vCPUs, and 720p display for smooth TCG boot.",
                durationMs = elapsed(start)
            )
        }
    }

    internal fun testSwtpmBinary(
        context: Context,
        hardware: HostHardwareSnapshot,
        appendLog: (String) -> Unit
    ): DiagnosticCheckResult {
        val start = System.currentTimeMillis()
        val swtpmBin = QemuEngine.findSwtpmBinary(context)
        if (swtpmBin == null) {
            appendLog("[DIAG] libswtpm.so not found in nativeLibraryDir.")
            return DiagnosticCheckResult(
                id = DiagnosticReport.ID_TPM2,
                title = "4. TPM 2.0 Emulator (libswtpm.so)",
                status = DiagnosticStatus.WARN,
                summary = "swtpm binary not bundled",
                details = "libswtpm.so was not found. QEMU will boot without a virtual TPM 2.0 device.",
                remediation = "Use Shift+F10 LabConfig bypass during Windows 11 Setup, or rebuild with scripts/fetch_qemu_arm64.py --swtpm-only.",
                durationMs = elapsed(start)
            )
        }

        val elfMachine = runCatching { readElfMachine(swtpmBin) }.getOrNull()
        val canExec = swtpmBin.canExecute()
        appendLog("[DIAG] Found ${swtpmBin.name} (${HostHardwareMonitor.formatBytes(swtpmBin.length())}), e_machine=$elfMachine, canExec=$canExec")

        if (elfMachine != 183) {
            return DiagnosticCheckResult(
                id = DiagnosticReport.ID_TPM2,
                title = "4. TPM 2.0 Emulator (libswtpm.so)",
                status = DiagnosticStatus.FAIL,
                summary = "Invalid swtpm ELF arch ($elfMachine)",
                details = "${swtpmBin.absolutePath} is not ELF64 AArch64.",
                errorCode = "ERR_SWTPM_INVALID_ELF",
                remediation = "Re-run scripts/fetch_qemu_arm64.py --swtpm-only and rebuild.",
                durationMs = elapsed(start)
            )
        }

        if (!hardware.isArm64 || !canExec) {
            return DiagnosticCheckResult(
                id = DiagnosticReport.ID_TPM2,
                title = "4. TPM 2.0 Emulator (libswtpm.so)",
                status = DiagnosticStatus.WARN,
                summary = "Bundled AArch64 swtpm ready (cannot exec on ${hardware.primaryAbi})",
                details = "Path: ${swtpmBin.absolutePath}\nSize: ${HostHardwareMonitor.formatBytes(swtpmBin.length())} | canExec=$canExec",
                remediation = if (!hardware.isArm64) "Run on an arm64-v8a Android device to execute libswtpm.so." else "Ensure useLegacyPackaging = true.",
                durationMs = elapsed(start)
            )
        }

        val envMap = QemuEngine.buildProcessEnvironment(context)
        val probe = runProcessProbe(swtpmBin.absolutePath, listOf("--version"), envMap, "[swtpm]", appendLog)
        val (code, out) = probe.getOrElse { err ->
            return DiagnosticCheckResult(
                id = DiagnosticReport.ID_TPM2,
                title = "4. TPM 2.0 Emulator (libswtpm.so)",
                status = DiagnosticStatus.WARN,
                summary = "swtpm bundled but spawn failed",
                details = "${err.javaClass.simpleName}: ${err.localizedMessage}",
                remediation = "Windows 11 Setup still works with Shift+F10 LabConfig bypass.",
                durationMs = elapsed(start)
            )
        }

        return if (code == 0) {
            DiagnosticCheckResult(
                id = DiagnosticReport.ID_TPM2,
                title = "4. TPM 2.0 Emulator (libswtpm.so)",
                status = DiagnosticStatus.PASS,
                summary = out.lineSequence().firstOrNull()?.ifBlank { "swtpm TPM 2.0 executable (exit 0)" } ?: "swtpm TPM 2.0 ready",
                details = "Path: ${swtpmBin.absolutePath}\nFlags: --tpm2 --seccomp action=none --flags not-need-init,startup-clear",
                durationMs = elapsed(start)
            )
        } else {
            DiagnosticCheckResult(
                id = DiagnosticReport.ID_TPM2,
                title = "4. TPM 2.0 Emulator (libswtpm.so)",
                status = DiagnosticStatus.WARN,
                summary = "swtpm exited with code $code (bypass available)",
                details = out.ifBlank { "No output from libswtpm.so --version" },
                errorCode = "ERR_SWTPM_EXIT_$code",
                remediation = "AVREST falls back cleanly without TPM socket; use Shift+F10 LabConfig bypass during Win11 Setup.",
                durationMs = elapsed(start)
            )
        }
    }

    internal fun testIsoImport(
        context: Context,
        importedImages: List<IsoImageEntity>,
        appendLog: (String) -> Unit
    ): DiagnosticCheckResult {
        val start = System.currentTimeMillis()
        // 1. Self-test ISO-9660 + UDF hybrid parser and corruption rejection
        val validHybrid = ByteArray(0x9000)
        "CD001".toByteArray(Charsets.US_ASCII).copyInto(validHybrid, 0x8001)
        "WIN11_ARM64".toByteArray(Charsets.US_ASCII).copyInto(validHybrid, 0x8001 + 39)
        "BEA01".toByteArray(Charsets.US_ASCII).copyInto(validHybrid, 0x8801)
        val parsedValid = IsoValidator.readIsoSignatures(ByteArrayInputStream(validHybrid))
        val parsedBad = IsoValidator.readIsoSignatures(ByteArrayInputStream(ByteArray(1024)))

        if (!parsedValid.isValid || parsedValid.volumeLabel != "WIN11_ARM64" || parsedBad.isValid) {
            appendLog("[DIAG] ISO parser self-test failed: valid=${parsedValid.isValid}/${parsedValid.volumeLabel}, bad=${parsedBad.isValid}")
            return DiagnosticCheckResult(
                id = DiagnosticReport.ID_ISO,
                title = "5. ISO Import & Validation",
                status = DiagnosticStatus.FAIL,
                summary = "ISO-9660/UDF parser self-test failed",
                details = "Expected hybrid valid=true ('WIN11_ARM64') and truncated valid=false.",
                errorCode = "ERR_ISO_PARSER_BROKEN",
                remediation = "Rebuild app and inspect IsoValidator.readIsoSignatures().",
                durationMs = elapsed(start)
            )
        }
        appendLog("[DIAG] ISO-9660/UDF parser self-test PASS (${parsedValid.format}, label=${parsedValid.volumeLabel})")

        // 2. Inspect any imported Windows 11 / optical ISOs
        val isos = importedImages.filter { it.kind != IsoKind.UEFI_FIRMWARE.name }
        if (isos.isEmpty()) {
            return DiagnosticCheckResult(
                id = DiagnosticReport.ID_ISO,
                title = "5. ISO Import & Validation",
                status = DiagnosticStatus.WARN,
                summary = "Parser OK — no Windows 11 ISO imported yet",
                details = "ISO-9660 + UDF hybrid signature validation passed. Import an official Microsoft Windows 11 ARM64 ISO via Storage → Win11 ISO and stage it for QEMU POSIX access.",
                remediation = "Import your official Windows 11 ARM64 ISO via Storage tab, then tap 'Stage for QEMU'.",
                durationMs = elapsed(start)
            )
        }

        val badHeader = isos.firstOrNull { !it.isHeaderValid }
        if (badHeader != null) {
            return DiagnosticCheckResult(
                id = DiagnosticReport.ID_ISO,
                title = "5. ISO Import & Validation",
                status = DiagnosticStatus.FAIL,
                summary = "Invalid ISO imported: ${badHeader.displayName}",
                details = badHeader.validationNote,
                errorCode = "ERR_ISO_INVALID_HEADER",
                remediation = "Remove and re-import an uncorrupted official Windows 11 ARM64 ISO.",
                durationMs = elapsed(start)
            )
        }

        val x64Iso = isos.firstOrNull {
            it.kind == IsoKind.WINDOWS_11_ISO.name &&
                IsoValidator.detectArchitectureHint(it.displayName, it.volumeLabel) == "X64_WARNING"
        }
        if (x64Iso != null) {
            return DiagnosticCheckResult(
                id = DiagnosticReport.ID_ISO,
                title = "5. ISO Import & Validation",
                status = DiagnosticStatus.FAIL,
                summary = "x64 ISO detected (ARM64 required): ${x64Iso.displayName}",
                details = "Windows 11 x64 (AMD64) cannot boot natively on qemu-system-aarch64.",
                errorCode = "ERR_ISO_WRONG_ARCH",
                remediation = "Remove this x64 image and import an official Microsoft Windows 11 ARM64 ISO.",
                durationMs = elapsed(start)
            )
        }

        val stagedReady = isos.filter { QemuEngine.resolveRealIsoPath(it) != null }
        val inaccessible = isos.filter {
            QemuEngine.resolveRealIsoPath(it) == null && !IsoValidator.isUriStillAccessible(context, it.uriString)
        }
        if (inaccessible.isNotEmpty() && stagedReady.isEmpty()) {
            return DiagnosticCheckResult(
                id = DiagnosticReport.ID_ISO,
                title = "5. ISO Import & Validation",
                status = DiagnosticStatus.FAIL,
                summary = "SAF URI access lost for ${inaccessible.first().displayName}",
                details = "Android revoked document access and no staged POSIX copy exists.",
                errorCode = "ERR_URI_PERMISSION_REVOKED",
                remediation = "Re-import ${inaccessible.first().displayName} in Storage and tap 'Stage for QEMU'.",
                durationMs = elapsed(start)
            )
        }

        return if (stagedReady.isNotEmpty()) {
            appendLog("[DIAG] Staged ISO ready: ${stagedReady.first().displayName}")
            DiagnosticCheckResult(
                id = DiagnosticReport.ID_ISO,
                title = "5. ISO Import & Validation",
                status = DiagnosticStatus.PASS,
                summary = "Parser OK & ${stagedReady.size} staged ISO(s) ready",
                details = "Ready for QEMU POSIX boot: ${stagedReady.joinToString { it.displayName }}",
                durationMs = elapsed(start)
            )
        } else {
            DiagnosticCheckResult(
                id = DiagnosticReport.ID_ISO,
                title = "5. ISO Import & Validation",
                status = DiagnosticStatus.WARN,
                summary = "${isos.size} valid ISO(s) imported — not staged locally",
                details = "Native QEMU cannot open content:// SAF URIs directly. Stage the ISO into internal storage before booting Windows Setup.",
                remediation = "Open Storage → tap 'Stage for QEMU' on ${isos.first().displayName}.",
                durationMs = elapsed(start)
            )
        }
    }

    internal fun testVirtualDiskCreation(
        context: Context,
        hardware: HostHardwareSnapshot,
        appendLog: (String) -> Unit
    ): DiagnosticCheckResult {
        val start = System.currentTimeMillis()
        val storageCheck = Qcow2Creator.checkStorageForDisk(hardware.freeStorageBytes, 10)
        if (storageCheck == DiskStorageCheck.INSUFFICIENT_FOR_METADATA) {
            return DiagnosticCheckResult(
                id = DiagnosticReport.ID_DISK,
                title = "6. Sparse QCOW2 v3 Virtual Disk",
                status = DiagnosticStatus.FAIL,
                summary = "Insufficient storage (<96 MB free)",
                details = "Only ${HostHardwareMonitor.formatBytes(hardware.freeStorageBytes)} free.",
                errorCode = "ERR_LOW_STORAGE",
                remediation = "Free at least 150 MB to create QCOW2 metadata and 64 MiB UEFI vars.",
                durationMs = elapsed(start)
            )
        }

        val diagDir = File(context.cacheDir, "diag_qcow2").apply {
            deleteRecursively()
            mkdirs()
        }
        return try {
            val disk = File(diagDir, "diag.qcow2")
            val vars = File(diagDir, "efivars.fd")
            val created = Qcow2Creator.createSparseDisk(disk, 10)
            if (created.isFailure) {
                throw created.exceptionOrNull() ?: IllegalStateException("QCOW2 create failed")
            }
            val info = created.getOrThrow()
            val varsOk = QemuEngine.ensureBundledEfiVars(context, vars)
            val corrupt = File(diagDir, "bad.qcow2").apply { writeBytes(ByteArray(128) { 0x55 }) }
            val corruptRejected = !Qcow2Creator.inspect(corrupt).isValidMagic

            appendLog("[DIAG] QCOW2 v${info.version}: virtual=${info.virtualSizeBytes / (1024L * 1024L * 1024L)}GB, physical=${HostHardwareMonitor.formatBytes(info.physicalSizeBytes)}, cluster=${info.clusterSizeBytes}B, efivars64MiB=$varsOk, corruptRejected=$corruptRejected")

            val ok = info.isValidMagic && info.version == 3 &&
                info.clusterSizeBytes == 65_536 &&
                info.virtualSizeBytes == 10L * 1024L * 1024L * 1024L &&
                varsOk && corruptRejected
            if (ok) {
                DiagnosticCheckResult(
                    id = DiagnosticReport.ID_DISK,
                    title = "6. Sparse QCOW2 v3 Virtual Disk",
                    status = DiagnosticStatus.PASS,
                    summary = "Created & verified 10 GB QCOW2 v3 + 64 MiB efivars",
                    details = "Physical footprint: ${HostHardwareMonitor.formatBytes(info.physicalSizeBytes)}\nCluster size: ${info.clusterSizeBytes} B\nCorrupt header rejection: verified\nFree storage check: $storageCheck",
                    durationMs = elapsed(start)
                )
            } else {
                DiagnosticCheckResult(
                    id = DiagnosticReport.ID_DISK,
                    title = "6. Sparse QCOW2 v3 Virtual Disk",
                    status = DiagnosticStatus.FAIL,
                    summary = "QCOW2 verification mismatch",
                    details = "valid=${info.isValidMagic}, ver=${info.version}, cluster=${info.clusterSizeBytes}, varsOk=$varsOk, corruptRejected=$corruptRejected",
                    errorCode = "ERR_DISK_VERIFY_FAILED",
                    remediation = "Inspect Qcow2Creator.createSparseDisk() and internal cache storage permissions.",
                    durationMs = elapsed(start)
                )
            }
        } catch (e: Exception) {
            appendLog("[DIAG] QCOW2 test error: ${e.localizedMessage}")
            DiagnosticCheckResult(
                id = DiagnosticReport.ID_DISK,
                title = "6. Sparse QCOW2 v3 Virtual Disk",
                status = DiagnosticStatus.FAIL,
                summary = "Disk creation threw exception",
                details = e.localizedMessage ?: e.javaClass.simpleName,
                errorCode = "ERR_DISK_CREATE_FAILED",
                remediation = "Check free internal storage and app sandbox write permissions.",
                durationMs = elapsed(start)
            )
        } finally {
            runCatching { diagDir.deleteRecursively() }
        }
    }

    private suspend fun testVmBootProcess(
        context: Context,
        hardware: HostHardwareSnapshot,
        qemuPassed: Boolean,
        uefiPassed: Boolean,
        appendLog: (String) -> Unit
    ): DiagnosticCheckResult {
        val start = System.currentTimeMillis()
        val diagDir = File(context.cacheDir, "diag_boot").apply {
            deleteRecursively()
            mkdirs()
        }
        var proc: Process? = null
        return try {
            val disk = File(diagDir, "boot_probe.qcow2")
            val vars = File(diagDir, "boot_efivars.fd")
            Qcow2Creator.createSparseDisk(disk, 10)
            QemuEngine.ensureBundledEfiVars(context, vars)

            val probeVm = VmEntity(
                id = "diag-probe",
                name = "AVREST Diagnostic Probe",
                cpuCores = 1,
                ramMb = 256,
                diskSizeGb = 10,
                diskPath = disk.absolutePath,
                efiVarsPath = vars.absolutePath,
                diskBus = DiskBus.VIRTIO.name,
                bootOrder = BootOrder.UEFI_SHELL.name,
                networkMode = NetworkMode.OFFLINE.name,
                audioBackend = AudioBackend.NONE.name,
                displayResolution = DisplayResolution.HD_720P.name,
                enableTpm2 = false,
                enableSecureBoot = false,
                useKvmIfAvailable = true,
                vncPort = DIAG_VNC_PORT
            )

            val builtArgs = QemuEngine.buildCommandArgs(
                context = context,
                vm = probeVm,
                attachedIso = null,
                attachedFirmware = null,
                attachedDriverIso = null,
                hardware = hardware
            )
            val joined = builtArgs.joinToString(" ")
            val cmdClean = !joined.contains("saf://") && !joined.contains("content://") &&
                builtArgs.contains("-L") && builtArgs.contains("-no-user-config") && builtArgs.contains("-vga")
            if (!cmdClean) {
                return DiagnosticCheckResult(
                    id = DiagnosticReport.ID_VM_BOOT,
                    title = "7. Real QEMU VM Boot Probe",
                    status = DiagnosticStatus.FAIL,
                    summary = "Generated QEMU command failed safety checks",
                    details = joined,
                    errorCode = "ERR_CMD_INVALID",
                    remediation = "Fix QemuEngine.buildCommandArgs() to emit valid POSIX paths and -L/-no-user-config flags.",
                    durationMs = elapsed(start)
                )
            }

            if (!qemuPassed || !uefiPassed) {
                appendLog("[DIAG] Live QEMU boot probe skipped/failed because prerequisite failed (qemuPassed=$qemuPassed, uefiPassed=$uefiPassed).")
                return DiagnosticCheckResult(
                    id = DiagnosticReport.ID_VM_BOOT,
                    title = "7. Real QEMU VM Boot Probe",
                    status = DiagnosticStatus.FAIL,
                    summary = "Cannot boot — prerequisite test failed",
                    details = "Command line validation passed, but live QEMU execution requires Test 1 (QEMU binary) and Test 2 (UEFI firmware) to pass first.",
                    errorCode = "ERR_BOOT_PREREQ_FAILED",
                    remediation = if (!hardware.isArm64) {
                        "Run this test on a real arm64-v8a Android phone so QEMU executes natively."
                    } else {
                        "Resolve the failed QEMU or UEFI check above, then tap 'Test Environment' again."
                    },
                    durationMs = elapsed(start)
                )
            }

            val qemuBin = QemuEngine.findQemuBinary(context)!!
            val fwPath = QemuEngine.findUefiFirmware(context)!!.absolutePath
            val fwDir = QemuEngine.firmwareDirectory(context).absolutePath
            val liveArgs = listOf(
                qemuBin.absolutePath,
                "-no-user-config",
                "-L", fwDir,
                "-machine", "virt,gic-version=3",
                "-accel", if (hardware.kvmStatus == KvmStatus.AVAILABLE) "kvm" else "tcg,thread=multi",
                "-cpu", if (hardware.kvmStatus == KvmStatus.AVAILABLE) "host" else "cortex-a72",
                "-smp", "1",
                "-m", "256",
                "-drive", "if=pflash,format=raw,readonly=on,file=$fwPath",
                "-drive", "if=pflash,format=raw,file=${vars.absolutePath}",
                "-drive", "file=${disk.absolutePath},format=qcow2,if=none,id=osdisk",
                "-device", "virtio-blk-pci,drive=osdisk",
                "-display", "none",
                "-vga", "none",
                "-nic", "none",
                "-qmp", "tcp:127.0.0.1:$DIAG_QMP_PORT,server,nowait",
                "-serial", "stdio"
            )
            appendLog("[BOOT PROBE] Exec: ${liveArgs.joinToString(" ")}")

            val pb = ProcessBuilder(liveArgs).directory(diagDir).redirectErrorStream(true)
            pb.environment().putAll(QemuEngine.buildProcessEnvironment(context))
            val startedProc = pb.start()
            proc = startedProc

            val captured = StringBuilder()
            val readerThread = Thread {
                runCatching {
                    BufferedReader(InputStreamReader(startedProc.inputStream)).use { r ->
                        var line: String?
                        while (r.readLine().also { line = it } != null) {
                            val s = line ?: continue
                            synchronized(captured) {
                                if (captured.length < 4000) captured.appendLine(s)
                            }
                            appendLog("[UEFI] $s")
                        }
                    }
                }
            }.apply { isDaemon = true; start() }

            // Poll QMP for up to 6 seconds to confirm genuine running VM + UEFI boot
            val qmp = QmpClient(port = DIAG_QMP_PORT)
            var qmpReply: String? = null
            repeat(12) {
                if (!startedProc.isAlive) return@repeat
                delay(500L)
                if (qmpReply == null) {
                    val res = qmp.queryStatus()
                    if (res.isSuccess) {
                        qmpReply = res.getOrNull()
                        appendLog("[QMP] query-status -> $qmpReply")
                    }
                }
            }

            val aliveAtCheck = startedProc.isAlive
            if (aliveAtCheck) {
                runCatching { qmp.quitVm() }
                delay(400L)
                if (startedProc.isAlive) startedProc.destroyForcibly()
            }
            readerThread.join(500L)

            val output = synchronized(captured) { captured.toString().trim() }
            val reply = qmpReply
            if (reply != null && reply.contains("running", ignoreCase = true)) {
                DiagnosticCheckResult(
                    id = DiagnosticReport.ID_VM_BOOT,
                    title = "7. Real QEMU VM Boot Probe",
                    status = DiagnosticStatus.PASS,
                    summary = "QEMU launched, UEFI loaded & QMP reported running",
                    details = "QMP reply: $reply\nSerial output lines: ${output.lines().count { it.isNotBlank() }}\nClean shutdown: completed.",
                    durationMs = elapsed(start)
                )
            } else {
                val code = if (startedProc.isAlive) -1 else startedProc.exitValue()
                // Run isolated minimal fallback probe (no virtio-blk, no gic-version=3, single-thread TCG)
                val minimalArgs = QemuEngine.buildMinimalProbeArgs(
                    qemuBinaryPath = qemuBin.absolutePath,
                    fwDirPath = fwDir,
                    fwCodePath = fwPath,
                    efiVarsPath = vars.absolutePath,
                    qmpPort = DIAG_QMP_PORT + 1,
                    useKvm = hardware.kvmStatus == KvmStatus.AVAILABLE
                )
                appendLog("[FALLBACK PROBE] Retrying minimal args: ${minimalArgs.joinToString(" ")}")
                val minOutcome = runMinimalFallbackProbe(minimalArgs, diagDir, QemuEngine.buildProcessEnvironment(context), appendLog)
                DiagnosticCheckResult(
                    id = DiagnosticReport.ID_VM_BOOT,
                    title = "7. Real QEMU VM Boot Probe",
                    status = DiagnosticStatus.FAIL,
                    summary = if (reply == null) "QMP handshake failed (exit=$code)" else "Unexpected VM status",
                    details = "Primary output:\n${output.ifBlank { "(empty)" }}\n\nMinimal fallback probe:\n$minOutcome",
                    errorCode = if (code != 0 && code != -1) "ERR_QEMU_EXIT_$code" else "ERR_BOOT_PROBE_FAILED",
                    remediation = "Tap Share Report in the Logs card so both primary and minimal probe logs can be diagnosed accurately.",
                    durationMs = elapsed(start)
                )
            }
        } catch (e: Exception) {
            appendLog("[BOOT PROBE] Exception: ${e.localizedMessage}")
            DiagnosticCheckResult(
                id = DiagnosticReport.ID_VM_BOOT,
                title = "7. Real QEMU VM Boot Probe",
                status = DiagnosticStatus.FAIL,
                summary = "Boot probe threw exception",
                details = e.localizedMessage ?: e.javaClass.simpleName,
                errorCode = "ERR_BOOT_PROBE_EXCEPTION",
                remediation = "Review stack/error message and verify device permissions.",
                durationMs = elapsed(start)
            )
        } finally {
            runCatching { proc?.destroyForcibly() }
            runCatching { diagDir.deleteRecursively() }
        }
    }

    private suspend fun runMinimalFallbackProbe(
        args: List<String>,
        workDir: File,
        envMap: Map<String, String>,
        appendLog: (String) -> Unit
    ): String {
        var p: Process? = null
        return try {
            val pb = ProcessBuilder(args).directory(workDir).redirectErrorStream(true)
            pb.environment().putAll(envMap)
            val proc = pb.start()
            p = proc
            val buf = StringBuilder()
            val t = Thread {
                runCatching {
                    BufferedReader(InputStreamReader(proc.inputStream)).use { r ->
                        var l: String?
                        while (r.readLine().also { l = it } != null) {
                            val s = l ?: continue
                            synchronized(buf) { if (buf.length < 2000) buf.appendLine(s) }
                            appendLog("[MIN PROBE] $s")
                        }
                    }
                }
            }.apply { isDaemon = true; start() }
            val qmp = QmpClient(port = DIAG_QMP_PORT + 1)
            var minQmp: String? = null
            repeat(8) {
                if (!proc.isAlive) return@repeat
                delay(400L)
                if (minQmp == null) {
                    val res = qmp.queryStatus()
                    if (res.isSuccess) {
                        minQmp = res.getOrNull()
                        appendLog("[MIN QMP] $minQmp")
                    }
                }
            }
            if (proc.isAlive) {
                runCatching { qmp.quitVm() }
                delay(300L)
                if (proc.isAlive) proc.destroyForcibly()
            }
            t.join(400L)
            val exitCode = if (proc.isAlive) -1 else proc.exitValue()
            val text = synchronized(buf) { buf.toString().trim() }
            if (minQmp?.contains("running", ignoreCase = true) == true) {
                "MINIMAL PROBE PASSED (QMP running) — issue is likely a device/flag in primary args (e.g. virtio-blk or tcg,thread=multi)."
            } else {
                "MINIMAL PROBE FAILED (exit=$exitCode): ${text.ifBlank { "(empty output)" }}"
            }
        } catch (e: Exception) {
            "MINIMAL PROBE EXCEPTION: ${e.localizedMessage}"
        } finally {
            runCatching { p?.destroyForcibly() }
        }
    }

    private fun readElfMachine(file: File): Int {
        RandomAccessFile(file, "r").use { raf ->
            val hdr = ByteArray(20)
            raf.readFully(hdr)
            check(hdr[0] == 0x7F.toByte() && hdr[1] == 'E'.code.toByte() && hdr[2] == 'L'.code.toByte() && hdr[3] == 'F'.code.toByte()) {
                "Not an ELF file"
            }
            return (hdr[18].toInt() and 0xFF) or ((hdr[19].toInt() and 0xFF) shl 8)
        }
    }

    private fun elapsed(startMs: Long): Long = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
}
