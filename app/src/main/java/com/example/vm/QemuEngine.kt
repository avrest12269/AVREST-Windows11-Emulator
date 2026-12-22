package com.example.vm

import android.content.Context
import com.example.data.AudioBackend
import com.example.data.BootOrder
import com.example.data.DiskBus
import com.example.data.DisplayResolution
import com.example.data.IsoImageEntity
import com.example.data.NetworkMode
import com.example.data.PreflightIssue
import com.example.data.VmEntity
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.GZIPInputStream

data class FirmwareVerificationResult(
    val codeFile: File?,
    val varsFile: File?,
    val virtioRomExists: Boolean,
    val codeSizeValid: Boolean,
    val varsSizeValid: Boolean,
    val codeSha256: String?,
    val varsSha256: String?,
    val codeShaMatchesBundled: Boolean,
    val varsShaMatchesBundled: Boolean,
    val arm64ResetVectorHex: String?,
    val resetVectorValid: Boolean
) {
    val isReadyForBoot: Boolean get() = codeSizeValid && varsSizeValid && resetVectorValid
    val isOfficialBundled: Boolean get() = isReadyForBoot && codeShaMatchesBundled && varsShaMatchesBundled
}

enum class ReadinessStatus(val label: String) {
    PASS("READY"),
    WARN("WARNING"),
    BLOCKED("BLOCKED")
}

data class ReadinessItem(
    val id: String,
    val label: String,
    val status: ReadinessStatus,
    val detail: String,
    val actionHint: String? = null
)

data class RamSafetyResult(
    val requestedRamMb: Int,
    val isSafe: Boolean,
    val safeMaxMb: Int,
    val recommendedMb: Int,
    val clampedRamMb: Int,
    val reason: String
)

object QemuEngine {

    const val BUNDLED_CODE_ASSET = "firmware/edk2-aarch64-code.fdgz"
    const val BUNDLED_VARS_ASSET = "firmware/edk2-arm-vars.fdgz"
    const val BUNDLED_VIRTIO_ROM_ASSET = "firmware/efi-virtio.rom"

    const val EXPECTED_EDK2_CODE_SHA256 =
        "47765fe344818cbc464b1c14ae658fb4b854f5c2ceffa982411731eb4865594d"
    const val EXPECTED_EDK2_VARS_SHA256 =
        "b3b855c5a80310168051164986855692d1bdb06e67619856177965cd87c6774f"
    const val EXPECTED_ARM64_RESET_VECTOR_HEX = "00040014"

    const val DEFAULT_SAFE_RAM_MB = 1024
    /** Minimum free internal storage required to attempt staging ISO + Windows 11 ARM64 installation. */
    const val MIN_WIN11_INSTALL_FREE_GB = 12.0f
    const val RECOMMENDED_WIN11_FREE_GB = 24.0f
    const val CRITICAL_STORAGE_WARN_GB = 4.0f
    const val CRITICAL_STORAGE_STOP_GB = 1.0f
    /** Never let guest VM RAM exceed this fraction of currently available host RAM (prevents Android LMK kill). */
    const val MAX_SAFE_FREE_RAM_FRACTION = 0.72f

    /**
     * Automatically validates a requested VM RAM allocation against live Android available RAM
     * and computes a safe clamped allocation (defaulting to 1024 MB when host headroom allows).
     */
    fun validateAndClampRam(requestedRamMb: Int, hardware: HostHardwareSnapshot): RamSafetyResult {
        val safeMaxMb = hardware.maxSafeFreeRamMb.coerceAtLeast(0)
        val recommendedMb = hardware.recommendedVmRamMb
        val isSafe = hardware.availableRamMb >= DEFAULT_SAFE_RAM_MB &&
            requestedRamMb <= hardware.availableRamMb &&
            requestedRamMb <= safeMaxMb
        val clamped = when {
            isSafe -> requestedRamMb
            safeMaxMb >= DEFAULT_SAFE_RAM_MB -> DEFAULT_SAFE_RAM_MB
            safeMaxMb >= 512 -> safeMaxMb
            else -> 512
        }
        val reason = when {
            isSafe -> "Safe (${requestedRamMb} MB within ${safeMaxMb} MB max safe limit)."
            hardware.availableRamMb < DEFAULT_SAFE_RAM_MB ->
                "Only ${hardware.availableRamMb} MB free RAM (minimum ${DEFAULT_SAFE_RAM_MB} MB required)."
            requestedRamMb > hardware.availableRamMb ->
                "Requested ${requestedRamMb} MB exceeds ${hardware.availableRamMb} MB available RAM."
            else ->
                "Requested ${requestedRamMb} MB exceeds ${safeMaxMb} MB safe limit (72% of ${hardware.availableRamMb} MB free)."
        }
        return RamSafetyResult(
            requestedRamMb = requestedRamMb,
            isSafe = isSafe,
            safeMaxMb = safeMaxMb,
            recommendedMb = recommendedMb,
            clampedRamMb = clamped,
            reason = reason
        )
    }

    private val CANDIDATE_BINARIES = listOf(
        "libqemu-system-aarch64.so",
        "qemu-system-aarch64"
    )

    private val CANDIDATE_SWTPM = listOf(
        "libswtpm.so",
        "swtpm"
    )

    private val CANDIDATE_FIRMWARES = listOf(
        "QEMU_EFI.fd",
        "AAVMF_CODE.fd",
        "edk2-aarch64-code.fd",
        "OVMF.fd",
        "libqemu_efi.so"
    )

    fun vmDirectory(context: Context, vmId: String): File =
        File(context.filesDir, "vms/$vmId").apply { mkdirs() }

    fun firmwareDirectory(context: Context): File =
        File(context.filesDir, "firmware").apply { mkdirs() }

    /**
     * Extracts the bundled official Tianocore EDK2 AArch64 UEFI firmware (BSD-2-Clause-Patent)
     * and VirtIO option ROM from APK assets into filesDir/firmware/.
     * Fast O(1) no-op if valid 64 MiB images are already extracted.
     */
    @Synchronized
    fun ensureBundledAssetsExtracted(context: Context): Result<File> = runCatching {
        val fwDir = firmwareDirectory(context)
        val codeDest = File(fwDir, "QEMU_EFI.fd")
        val varsDest = File(fwDir, "edk2-arm-vars.fd")
        val romDest = File(fwDir, "efi-virtio.rom")

        if (!Qcow2Creator.isPflash64MbValid(codeDest)) {
            extractGzipAsset(context, BUNDLED_CODE_ASSET, codeDest, expectPflash64Mb = true)
        }
        if (!Qcow2Creator.isPflash64MbValid(varsDest)) {
            extractGzipAsset(context, BUNDLED_VARS_ASSET, varsDest, expectPflash64Mb = true)
        }
        if (!romDest.exists() || romDest.length() == 0L) {
            runCatching {
                val tmp = File(fwDir, "efi-virtio.rom.tmp")
                context.assets.open(BUNDLED_VIRTIO_ROM_ASSET).use { input ->
                    tmp.outputStream().use { output -> input.copyTo(output) }
                }
                if (romDest.exists()) romDest.delete()
                if (!tmp.renameTo(romDest)) {
                    tmp.copyTo(romDest, overwrite = true)
                    tmp.delete()
                }
            }
        }
        codeDest
    }

    private fun extractGzipAsset(
        context: Context,
        assetPath: String,
        destFile: File,
        expectPflash64Mb: Boolean
    ) {
        val tmp = File(destFile.parentFile, "${destFile.name}.tmp")
        context.assets.open(assetPath).use { raw ->
            GZIPInputStream(raw, 64 * 1024).use { gz ->
                tmp.outputStream().use { out -> gz.copyTo(out, 64 * 1024) }
            }
        }
        if (expectPflash64Mb && tmp.length() != Qcow2Creator.AAVMF_PFLASH_BYTES) {
            val actual = tmp.length()
            tmp.delete()
            error("Extracted $assetPath had unexpected size $actual bytes (expected 67108864).")
        }
        if (destFile.exists()) destFile.delete()
        if (!tmp.renameTo(destFile)) {
            tmp.copyTo(destFile, overwrite = true)
            tmp.delete()
        }
    }

    /**
     * Ensures a VM's writable UEFI NVRAM variables file exists at exact 64 MiB.
     * Seeds from the official bundled EDK2 `edk2-arm-vars.fd` template when available.
     */
    fun ensureBundledEfiVars(context: Context, targetFile: File): Boolean {
        if (Qcow2Creator.isPflash64MbValid(targetFile)) return true
        val template = File(firmwareDirectory(context), "edk2-arm-vars.fd")
        if (!Qcow2Creator.isPflash64MbValid(template)) {
            runCatching { ensureBundledAssetsExtracted(context) }
        }
        if (Qcow2Creator.isPflash64MbValid(template)) {
            return runCatching {
                targetFile.parentFile?.mkdirs()
                template.copyTo(targetFile, overwrite = true)
                Qcow2Creator.isPflash64MbValid(targetFile)
            }.getOrElse { Qcow2Creator.ensureEfiVarsFile(targetFile) }
        }
        return Qcow2Creator.ensureEfiVarsFile(targetFile)
    }

    /**
     * Verifies both bundled 64 MiB Tianocore EDK2 pflash images (`QEMU_EFI.fd` and `edk2-arm-vars.fd`),
     * their SHA-256 checksums, and the ARM64 branch reset vector (`00040014`).
     */
    fun verifyBundledFirmware(context: Context): FirmwareVerificationResult {
        val fwDir = firmwareDirectory(context)
        val codeFile = findUefiFirmware(context)
        val varsFile = File(fwDir, "edk2-arm-vars.fd").takeIf { it.exists() }
        val romExists = File(fwDir, "efi-virtio.rom").let { it.exists() && it.length() > 0L }

        val codeSizeOk = codeFile != null && Qcow2Creator.isPflash64MbValid(codeFile)
        val varsSizeOk = varsFile != null && Qcow2Creator.isPflash64MbValid(varsFile)

        val codeSha = if (codeSizeOk) sha256File(codeFile) else null
        val varsSha = if (varsSizeOk) sha256File(varsFile) else null

        val resetHex = if (codeFile != null && codeFile.length() >= 4L) {
            runCatching {
                codeFile.inputStream().use { input ->
                    val hdr = ByteArray(4)
                    val read = input.read(hdr)
                    if (read == 4) hdr.joinToString("") { "%02x".format(it) } else null
                }
            }.getOrNull()
        } else null

        val resetValid = resetHex == EXPECTED_ARM64_RESET_VECTOR_HEX

        return FirmwareVerificationResult(
            codeFile = codeFile,
            varsFile = varsFile,
            virtioRomExists = romExists,
            codeSizeValid = codeSizeOk,
            varsSizeValid = varsSizeOk,
            codeSha256 = codeSha,
            varsSha256 = varsSha,
            codeShaMatchesBundled = codeSha == EXPECTED_EDK2_CODE_SHA256,
            varsShaMatchesBundled = varsSha == EXPECTED_EDK2_VARS_SHA256,
            arm64ResetVectorHex = resetHex,
            resetVectorValid = resetValid
        )
    }

    /**
     * Verifies a VM's writable per-VM UEFI NVRAM file (`efivars.fd`) is present and exact 64 MiB.
     */
    fun verifyVmEfiVars(efiVarsPath: String): Boolean =
        efiVarsPath.isNotBlank() && Qcow2Creator.isPflash64MbValid(File(efiVarsPath))

    /**
     * Produces a clear, honest 9-point Windows 11 ARM64 installation readiness checklist
     * from live filesystem, firmware, RAM, sparse disk, ISO, QEMU exit status, and actual guest output.
     */
    fun evaluateWin11Readiness(
        context: Context,
        vm: VmEntity,
        attachedIso: IsoImageEntity?,
        hardware: HostHardwareSnapshot,
        lastExitCode: Int?,
        hasGuestOutput: Boolean,
        isProcessAlive: Boolean
    ): List<ReadinessItem> {
        val items = mutableListOf<ReadinessItem>()

        // 1. QEMU ARM64 Binary
        items += if (hardware.qemuBinaryPath != null) {
            ReadinessItem("qemu", "QEMU ARM64 Binary", ReadinessStatus.PASS, "libqemu-system-aarch64.so ready")
        } else {
            ReadinessItem("qemu", "QEMU ARM64 Binary", ReadinessStatus.BLOCKED, "Missing in nativeLibraryDir", "Rebuild APK with arm64-v8a jniLibs")
        }

        // 2. UEFI Firmware (QEMU_EFI.fd)
        val fw = verifyBundledFirmware(context)
        items += when {
            fw.isOfficialBundled -> ReadinessItem("uefi", "UEFI Firmware (QEMU_EFI.fd)", ReadinessStatus.PASS, "64 MiB EDK2 verified (0x${fw.arm64ResetVectorHex})")
            fw.codeSizeValid && fw.resetVectorValid -> ReadinessItem("uefi", "UEFI Firmware (QEMU_EFI.fd)", ReadinessStatus.WARN, "Custom 64 MiB ARM64 firmware (0x${fw.arm64ResetVectorHex})")
            else -> ReadinessItem("uefi", "UEFI Firmware (QEMU_EFI.fd)", ReadinessStatus.BLOCKED, "Missing or invalid 64 MiB pflash", "Tap Verify & Repair UEFI")
        }

        // 3. Per-VM EFI Variables (efivars.fd)
        val vmVarsOk = verifyVmEfiVars(vm.efiVarsPath)
        items += if (vmVarsOk) {
            ReadinessItem("efivars", "EFI Variables (efivars.fd)", ReadinessStatus.PASS, "64 MiB writable NVRAM verified")
        } else {
            ReadinessItem("efivars", "EFI Variables (efivars.fd)", ReadinessStatus.BLOCKED, "Missing or wrong size (expected 64 MiB)", "Tap Verify & Repair UEFI")
        }

        // 4. Safe RAM Allocation (1024 MB default)
        items += when {
            vm.ramMb > hardware.availableRamMb || vm.ramMb > hardware.maxSafeFreeRamMb ->
                ReadinessItem("ram", "RAM Allocation (${vm.ramMb} MB)", ReadinessStatus.BLOCKED, "Unsafe for ${hardware.availableRamMb} MB free RAM (LMK risk)", "Set safe 1024 MB")
            vm.ramMb > DEFAULT_SAFE_RAM_MB ->
                ReadinessItem("ram", "RAM Allocation (${vm.ramMb} MB)", ReadinessStatus.WARN, "Above 1024 MB safe default (free: ${hardware.availableRamMb} MB)", "Lower to 1024 MB if crashes occur")
            else ->
                ReadinessItem("ram", "RAM Allocation (${vm.ramMb} MB)", ReadinessStatus.PASS, "Safe default (${DEFAULT_SAFE_RAM_MB} MB) — low LMK risk")
        }

        // 5. Sparse 64 GB QCOW2 Disk
        val diskInfo = Qcow2Creator.inspect(File(vm.diskPath))
        items += when {
            !diskInfo.exists || !diskInfo.isValidMagic ->
                ReadinessItem("disk", "Virtual Disk (${vm.diskSizeGb} GB sparse)", ReadinessStatus.BLOCKED, "QCOW2 v3 header missing or invalid", "Repair in Storage")
            vm.diskSizeGb > hardware.freeStorageGb ->
                ReadinessItem(
                    "disk",
                    "Virtual Disk (${vm.diskSizeGb} GB sparse)",
                    ReadinessStatus.WARN,
                    "Sparse physical: ${HostHardwareMonitor.formatBytes(diskInfo.physicalSizeBytes)} (free ${String.format(Locale.US, "%.1f", hardware.freeStorageGb)} GB < ${vm.diskSizeGb} GB cap)"
                )
            else ->
                ReadinessItem("disk", "Virtual Disk (${vm.diskSizeGb} GB sparse)", ReadinessStatus.PASS, "QCOW2 v3 OK (${HostHardwareMonitor.formatBytes(diskInfo.physicalSizeBytes)} used)")
        }

        // 6. Physical Storage Headroom
        items += when {
            hardware.freeStorageGb < MIN_WIN11_INSTALL_FREE_GB ->
                ReadinessItem(
                    "storage",
                    "Physical Storage (${String.format(Locale.US, "%.1f", hardware.freeStorageGb)} GB free)",
                    ReadinessStatus.BLOCKED,
                    "Windows 11 install needs ≥12 GB free (24 GB+ rec)",
                    "Free storage before installing"
                )
            hardware.freeStorageGb < RECOMMENDED_WIN11_FREE_GB ->
                ReadinessItem("storage", "Physical Storage (${String.format(Locale.US, "%.1f", hardware.freeStorageGb)} GB free)", ReadinessStatus.WARN, "Tight headroom (24 GB+ recommended)")
            else ->
                ReadinessItem("storage", "Physical Storage (${String.format(Locale.US, "%.1f", hardware.freeStorageGb)} GB free)", ReadinessStatus.PASS, "Sufficient space for ISO + Windows 11")
        }

        // 7. Windows 11 ARM64 ISO
        val archHint = attachedIso?.let { IsoValidator.detectArchitectureHint(it.displayName, it.volumeLabel) }
        val isStaged = resolveRealIsoPath(attachedIso) != null
        items += when {
            attachedIso == null ->
                ReadinessItem("iso", "Windows 11 ARM64 ISO", ReadinessStatus.BLOCKED, "No installer ISO attached", "Attach ISO")
            !attachedIso.isHeaderValid ->
                ReadinessItem("iso", "Windows 11 ARM64 ISO", ReadinessStatus.BLOCKED, "Invalid ISO-9660/UDF signature", "Re-import valid ARM64 ISO")
            archHint == "X64_WARNING" ->
                ReadinessItem("iso", "Windows 11 ARM64 ISO", ReadinessStatus.BLOCKED, "ISO appears to be x64 (not ARM64)", "Attach ARM64 ISO")
            !isStaged ->
                ReadinessItem("iso", "Windows 11 ARM64 ISO", ReadinessStatus.BLOCKED, "Attached via SAF only — must stage to POSIX path", "Stage ISO in Config/Storage")
            else ->
                ReadinessItem("iso", "Windows 11 ARM64 ISO", ReadinessStatus.PASS, "${attachedIso.displayName} (staged)")
        }

        // 8. Real QEMU Process & Exit Status
        items += when {
            isProcessAlive ->
                ReadinessItem("process", "QEMU Process Status", ReadinessStatus.PASS, "Process alive (waiting for guest verification)")
            lastExitCode == null ->
                ReadinessItem("process", "QEMU Process Status", ReadinessStatus.WARN, "Not launched in this session yet")
            lastExitCode == 0 ->
                ReadinessItem("process", "QEMU Process Status", ReadinessStatus.WARN, "Exited with code 0 (process stopped)")
            else ->
                ReadinessItem("process", "QEMU Process Status", ReadinessStatus.BLOCKED, "Exited with error code $lastExitCode", "Inspect Logs tab")
        }

        // 9. Actual Guest Output (Honest Gate — never PASS without real serial/video!)
        items += if (hasGuestOutput) {
            ReadinessItem("guest_output", "Actual Guest Output", ReadinessStatus.PASS, "Verified live guest serial text or VNC framebuffer")
        } else {
            ReadinessItem("guest_output", "Actual Guest Output", ReadinessStatus.BLOCKED, "No guest UEFI/Windows output or VNC frames verified yet")
        }

        return items
    }

    private fun sha256File(file: File): String = runCatching {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }.getOrDefault("")

    /**
     * Sandbox-safe environment variables for launching native Android Bionic QEMU & swtpm
     * so linker64 resolves all sibling `.so` libraries from nativeLibraryDir and
     * GLib/ALSA/Pulse/QEMU never attempt writes or reads to nonexistent `/tmp` or `/data/data/com.termux`.
     */
    fun buildProcessEnvironment(context: Context): Map<String, String> {
        val nativeDir = context.applicationInfo.nativeLibraryDir.orEmpty()
        val cachePath = context.cacheDir.absolutePath
        val filesPath = context.filesDir.absolutePath
        val fwPath = firmwareDirectory(context).absolutePath
        return mapOf(
            "LD_LIBRARY_PATH" to nativeDir,
            "HOME" to filesPath,
            "TMPDIR" to cachePath,
            "TEMP" to cachePath,
            "TMP" to cachePath,
            "XDG_CACHE_HOME" to cachePath,
            "XDG_CONFIG_HOME" to cachePath,
            "XDG_RUNTIME_DIR" to cachePath,
            "XDG_DATA_DIRS" to fwPath,
            "GIO_USE_VFS" to "local",
            "GSETTINGS_BACKEND" to "memory",
            "QEMU_AUDIO_DRV" to "none",
            "ALSA_CONFIG_PATH" to "/dev/null",
            "PULSE_SERVER" to "",
            "SDL_AUDIODRIVER" to "dummy"
        )
    }

    /**
     * Android-safe arguments for launching the bundled `libswtpm.so` TPM 2.0 emulator.
     * Uses `--seccomp action=none` so libseccomp does not clash with Android's app sandbox filter,
     * and `--flags not-need-init,startup-clear` to self-initialize without external Termux scripts.
     */
    fun buildSwtpmArgs(swtpmBinaryPath: String, tpmStateDir: File, socketPath: File): List<String> = listOf(
        swtpmBinaryPath,
        "socket",
        "--tpm2",
        "--tpmstate", "dir=${tpmStateDir.absolutePath}",
        "--ctrl", "type=unixio,path=${socketPath.absolutePath}",
        "--seccomp", "action=none",
        "--flags", "not-need-init,startup-clear"
    )

    fun findQemuBinary(context: Context): File? {
        val nativeDir = context.applicationInfo.nativeLibraryDir?.takeIf { it.isNotBlank() }?.let(::File)
        if (nativeDir != null) {
            for (name in CANDIDATE_BINARIES) {
                val f = File(nativeDir, name)
                if (f.exists() && f.length() > 100_000L) return f
            }
        }
        val internalBin = File(context.filesDir, "bin")
        for (name in CANDIDATE_BINARIES) {
            val f = File(internalBin, name)
            if (f.exists() && f.canExecute() && f.length() > 100_000L) return f
        }
        return null
    }

    fun findSwtpmBinary(context: Context): File? {
        val nativeDir = context.applicationInfo.nativeLibraryDir?.takeIf { it.isNotBlank() }?.let(::File)
            ?: return null
        for (name in CANDIDATE_SWTPM) {
            val f = File(nativeDir, name)
            if (f.exists() && f.length() > 20_000L) return f
        }
        return null
    }

    fun findUefiFirmware(context: Context): File? {
        val fwDir = firmwareDirectory(context)
        val nativeDir = context.applicationInfo.nativeLibraryDir?.takeIf { it.isNotBlank() }?.let(::File)
        val dirs = listOfNotNull(fwDir, nativeDir)
        for (dir in dirs) {
            for (name in CANDIDATE_FIRMWARES) {
                val f = File(dir, name)
                if (f.exists() && f.length() > 256_000L) return f
            }
        }
        return null
    }

    fun qmpPortForVm(vm: VmEntity): Int = vm.vncPort + 1000

    /**
     * Resolves a real POSIX filesystem path for QEMU `-drive file=...`.
     * Never emits invalid `saf://` or bare display names.
     */
    fun resolveRealIsoPath(iso: IsoImageEntity?): String? {
        if (iso == null) return null
        val staged = iso.stagedLocalPath?.let { File(it) }
        return if (staged != null && staged.exists() && staged.length() > 0L) {
            staged.absolutePath
        } else null
    }

    fun buildCommandArgs(
        context: Context,
        vm: VmEntity,
        attachedIso: IsoImageEntity?,
        attachedFirmware: IsoImageEntity?,
        attachedDriverIso: IsoImageEntity?,
        hardware: HostHardwareSnapshot,
        swtpmSocketPath: String? = null
    ): List<String> {
        val binary = findQemuBinary(context)?.absolutePath ?: "qemu-system-aarch64"
        val res = runCatching { DisplayResolution.valueOf(vm.displayResolution) }
            .getOrDefault(DisplayResolution.HD_720P)
        val bus = runCatching { DiskBus.valueOf(vm.diskBus) }.getOrDefault(DiskBus.VIRTIO)
        val boot = runCatching { BootOrder.valueOf(vm.bootOrder) }.getOrDefault(BootOrder.ISO_FIRST)
        val net = runCatching { NetworkMode.valueOf(vm.networkMode) }.getOrDefault(NetworkMode.USER_NAT)
        val audio = runCatching { AudioBackend.valueOf(vm.audioBackend) }.getOrDefault(AudioBackend.INTEL_HDA)

        val useKvm = vm.useKvmIfAvailable && hardware.kvmStatus == KvmStatus.AVAILABLE
        val fwPath = findUefiFirmware(context)?.absolutePath
            ?: attachedFirmware?.stagedLocalPath
            ?: "<QEMU_EFI.fd>"
        val vncDisplay = (vm.vncPort - 5900).coerceAtLeast(1)
        val qmpPort = qmpPortForVm(vm)

        // UEFI ARM64 (AAVMF) obeys device `bootindex=N`, NOT legacy BIOS `-boot order=c/d`.
        val (isoBootIndex, diskBootIndex) = when (boot) {
            BootOrder.ISO_FIRST -> 1 to 2
            BootOrder.DISK_FIRST -> 2 to 1
            BootOrder.UEFI_SHELL -> null to null
        }

        val fwDir = firmwareDirectory(context).absolutePath
        val args = mutableListOf(
            binary,
            "-no-user-config",
            "-L", fwDir,
            "-name", vm.name,
            "-machine", "virt,gic-version=3",
            "-accel", if (useKvm) "kvm" else "tcg,thread=multi",
            "-cpu", if (useKvm) "host" else "cortex-a72",
            "-smp", "${vm.cpuCores}",
            "-m", "${vm.ramMb}",
            "-drive", "if=pflash,format=raw,readonly=on,file=$fwPath",
            "-drive", "if=pflash,format=raw,file=${vm.efiVarsPath}",
            "-boot", "menu=on",
            "-device", "qemu-xhci,id=xhci"
        )

        // OS Virtual Disk (sparse QCOW2 v3)
        val diskBootSuffix = diskBootIndex?.let { ",bootindex=$it" } ?: ""
        if (bus == DiskBus.NVME) {
            args += listOf(
                "-drive", "file=${vm.diskPath},format=qcow2,if=none,id=osdisk,cache=writeback",
                "-device", "nvme,serial=AVREST001,drive=osdisk$diskBootSuffix"
            )
        } else {
            args += listOf(
                "-drive", "file=${vm.diskPath},format=qcow2,if=none,id=osdisk,cache=writeback",
                "-device", "virtio-blk-pci,drive=osdisk$diskBootSuffix"
            )
        }

        // Windows 11 ARM64 Installer ISO (only real POSIX path; never saf://)
        val isoPath = resolveRealIsoPath(attachedIso)
        if (isoPath != null) {
            val isoBootSuffix = isoBootIndex?.let { ",bootindex=$it" } ?: ""
            args += listOf(
                "-drive", "file=$isoPath,media=cdrom,readonly=on,if=none,id=winiso",
                "-device", "usb-storage,drive=winiso,bus=xhci.0$isoBootSuffix"
            )
        }

        // VirtIO Drivers ISO
        val driverPath = resolveRealIsoPath(attachedDriverIso)
        if (driverPath != null) {
            args += listOf(
                "-drive", "file=$driverPath,media=cdrom,readonly=on,if=none,id=virtioiso",
                "-device", "usb-storage,drive=virtioiso,bus=xhci.0"
            )
        }

        // Optional real TPM 2.0 via swtpm socket (only attached when swtpm is actually running!)
        if (vm.enableTpm2 && !swtpmSocketPath.isNullOrBlank()) {
            args += listOf(
                "-chardev", "socket,id=chrtpm,path=$swtpmSocketPath",
                "-tpmdev", "emulator,id=tpm0,chardev=chrtpm",
                "-device", "tpm-tis-device,tpmdev=tpm0"
            )
        }

        // Input & Display (disable default VGA so ramfb + virtio-gpu-pci don't conflict)
        args += listOf(
            "-vga", "none",
            "-device", "usb-kbd,bus=xhci.0",
            "-device", "usb-tablet,bus=xhci.0",
            "-device", "ramfb",
            "-device", "virtio-gpu-pci,xres=${res.width},yres=${res.height}",
            "-vnc", "127.0.0.1:$vncDisplay",
            "-qmp", "tcp:127.0.0.1:$qmpPort,server,nowait",
            "-serial", "stdio"
        )

        // Virtual Audio (uses null audiodev unless native AAudio/SLES backend is compiled in QEMU)
        when (audio) {
            AudioBackend.NONE -> Unit
            AudioBackend.INTEL_HDA -> args += listOf(
                "-audiodev", "none,id=snd0",
                "-device", "ich9-intel-hda",
                "-device", "hda-duplex,audiodev=snd0"
            )
            AudioBackend.VIRTIO_SOUND -> args += listOf(
                "-audiodev", "none,id=snd0",
                "-device", "virtio-sound-pci,audiodev=snd0"
            )
        }

        // Networking
        if (net == NetworkMode.USER_NAT) {
            args += listOf(
                "-netdev", "user,id=net0",
                "-device", "virtio-net-pci,netdev=net0"
            )
        } else {
            args += listOf("-nic", "none")
        }

        // Append extra user flags safely (skip duplicate -accel <val> pairs)
        args += sanitizeExtraArgs(vm.extraQemuArgs)

        return args
    }

    /**
     * Minimal diagnostic boot probe command (no audio, no USB, no virtio-gpu, single-thread TCG fallback)
     * used to isolate whether `ERR_QEMU_EXIT_1` stems from a device flag or core QEMU/pflash initialization.
     */
    fun buildMinimalProbeArgs(
        qemuBinaryPath: String,
        fwDirPath: String,
        fwCodePath: String,
        efiVarsPath: String,
        qmpPort: Int,
        useKvm: Boolean
    ): List<String> = listOf(
        qemuBinaryPath,
        "-no-user-config",
        "-L", fwDirPath,
        "-machine", "virt",
        "-accel", if (useKvm) "kvm" else "tcg",
        "-cpu", if (useKvm) "host" else "cortex-a72",
        "-smp", "1",
        "-m", "256",
        "-drive", "if=pflash,format=raw,readonly=on,file=$fwCodePath",
        "-drive", "if=pflash,format=raw,file=$efiVarsPath",
        "-display", "none",
        "-vga", "none",
        "-nic", "none",
        "-qmp", "tcp:127.0.0.1:$qmpPort,server,nowait",
        "-serial", "stdio"
    )

    internal fun sanitizeExtraArgs(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        val tokens = raw.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        val result = mutableListOf<String>()
        var i = 0
        while (i < tokens.size) {
            if (tokens[i] == "-accel") {
                i += 2 // skip duplicate -accel and its value cleanly
                continue
            }
            result += tokens[i]
            i++
        }
        return result
    }

    fun formatCommandPretty(args: List<String>): String {
        val sb = StringBuilder()
        var i = 0
        while (i < args.size) {
            val tok = args[i]
            if (i == 0) {
                sb.append(tok)
            } else if (tok.startsWith("-")) {
                sb.append(" \\\n  ").append(tok)
            } else {
                val safeTok = if (tok.contains(' ')) "\"$tok\"" else tok
                sb.append(' ').append(safeTok)
            }
            i++
        }
        return sb.toString()
    }

    fun runPreflightChecks(
        context: Context,
        vm: VmEntity,
        attachedIso: IsoImageEntity?,
        attachedFirmware: IsoImageEntity?,
        hardware: HostHardwareSnapshot
    ): List<PreflightIssue> {
        val issues = mutableListOf<PreflightIssue>()

        if (!hardware.isArm64) {
            issues += PreflightIssue(
                code = "WARN_NON_ARM64_HOST",
                title = "Host CPU is ${hardware.primaryAbi}",
                detail = "Windows 11 ARM64 emulation requires arm64-v8a Android hardware for native QEMU ARM64 execution.",
                remediation = "Run this APK on an ARM64 Android phone (Snapdragon / Dimensity / Tensor / Exynos).",
                isBlocker = false
            )
        }

        if (hardware.qemuBinaryPath == null) {
            issues += PreflightIssue(
                code = "ERR_QEMU_BINARY_MISSING",
                title = "QEMU ARM64 Engine Not Bundled",
                detail = "libqemu-system-aarch64.so was not found in nativeLibraryDir. Google Play policy forbids downloading executable binaries at runtime, so QEMU must be bundled inside the APK.",
                remediation = "Package libqemu-system-aarch64.so into app/src/main/jniLibs/arm64-v8a/ and rebuild using the included GitHub Actions workflow.",
                isBlocker = true
            )
        }

        val fwFile = findUefiFirmware(context)
        val hasFirmware = fwFile != null || attachedFirmware?.stagedLocalPath != null
        if (!hasFirmware) {
            issues += PreflightIssue(
                code = "ERR_UEFI_MISSING",
                title = "ARM64 UEFI Firmware (AAVMF / QEMU_EFI.fd) Missing",
                detail = "Windows 11 ARM64 requires 64 MiB ARM64 AAVMF/EDK2 firmware (edk2-aarch64-code.fd / QEMU_EFI.fd) — not x86 OVMF.fd — to initialize UEFI GOP graphics and Windows Boot Manager.",
                remediation = "Restart the app to auto-extract bundled EDK2 AArch64 firmware, or import QEMU_EFI.fd / AAVMF_CODE.fd via Storage → UEFI .fd.",
                isBlocker = true
            )
        } else if (fwFile != null && !Qcow2Creator.isPflash64MbValid(fwFile)) {
            issues += PreflightIssue(
                code = "ERR_UEFI_SIZE_INVALID",
                title = "UEFI Firmware Not 64 MiB Padded",
                detail = "${fwFile.name} is ${HostHardwareMonitor.formatBytes(fwFile.length())}. QEMU virt pflash requires exactly 64 MiB.",
                remediation = "Re-import QEMU_EFI.fd via Storage → UEFI .fd so AVREST pads it automatically.",
                isBlocker = true
            )
        } else if (fwFile != null) {
            val fwCheck = verifyBundledFirmware(context)
            if (!fwCheck.resetVectorValid && fwCheck.arm64ResetVectorHex != null) {
                issues += PreflightIssue(
                    code = "WARN_UEFI_VECTOR_UNEXPECTED",
                    title = "Custom UEFI Reset Vector (${fwCheck.arm64ResetVectorHex})",
                    detail = "${fwFile.name} does not start with standard EDK2 ARM64 branch vector 00040014. Ensure this is an AArch64 AAVMF image, not x86 OVMF.fd.",
                    remediation = "If boot hangs, clear filesDir/firmware/QEMU_EFI.fd to restore the verified bundled EDK2 image.",
                    isBlocker = false
                )
            }
        }

        if (hardware.kvmStatus != KvmStatus.AVAILABLE) {
            issues += PreflightIssue(
                code = "WARN_KVM_UNAVAILABLE",
                title = "Hardware KVM Unavailable",
                detail = when (hardware.kvmStatus) {
                    KvmStatus.PERMISSION_DENIED -> "/dev/kvm exists, but Android SELinux blocks non-root apps from opening it."
                    else -> "This Android kernel does not expose /dev/kvm to user-space apps."
                } + " QEMU falls back to multi-threaded TCG software emulation (functional, but slower than native KVM).",
                remediation = "Use 2–4 vCPUs and 1280×720 resolution for smoother TCG boot speed.",
                isBlocker = false
            )
        }

        if (!verifyVmEfiVars(vm.efiVarsPath)) {
            issues += PreflightIssue(
                code = "ERR_UEFI_VARS_MISSING",
                title = "Per-VM EFI Variables Missing or Invalid",
                detail = "Writable NVRAM file (${vm.efiVarsPath}) must be exactly 64 MiB for UEFI boot.",
                remediation = "Tap 'Verify & Repair' in the Console Config tab to recreate efivars.fd.",
                isBlocker = true
            )
        }

        val ramCheck = validateAndClampRam(vm.ramMb, hardware)
        if (hardware.availableRamMb < DEFAULT_SAFE_RAM_MB || vm.ramMb > hardware.availableRamMb) {
            issues += PreflightIssue(
                code = "ERR_LOW_RAM",
                title = "RAM Allocation Exceeds Free Memory",
                detail = "VM requests ${vm.ramMb} MB, but only ${hardware.availableRamMb} MB is currently free (total ${hardware.totalRamMb} MB, safe max ${ramCheck.safeMaxMb} MB). Android Low Memory Killer will terminate QEMU.",
                remediation = "Lower VM RAM to ${ramCheck.clampedRamMb} MB (safe default: $DEFAULT_SAFE_RAM_MB MB) or close background apps.",
                isBlocker = true
            )
        } else if (!ramCheck.isSafe) {
            issues += PreflightIssue(
                code = "ERR_LOW_RAM",
                title = "RAM Allocation Unsafe for Android Stability",
                detail = "Current VM RAM (${vm.ramMb} MB) exceeds the safe allocation limit (${ramCheck.safeMaxMb} MB, 72% of ${hardware.availableRamMb} MB available RAM), risking sudden Android LMK crashes.",
                remediation = "Lower VM RAM to ${ramCheck.clampedRamMb} MB (safe default: $DEFAULT_SAFE_RAM_MB MB).",
                isBlocker = true
            )
        } else if (vm.ramMb > hardware.safeMaxVmRamMb) {
            issues += PreflightIssue(
                code = "WARN_HIGH_RAM_PRESSURE",
                title = "High Host Memory Pressure",
                detail = "Allocating ${vm.ramMb} MB leaves tight headroom for Android System UI.",
                remediation = "Recommended safe limit on this device is ${hardware.recommendedVmRamMb} MB.",
                isBlocker = false
            )
        }

        val diskInfo = Qcow2Creator.inspect(File(vm.diskPath))
        if (!diskInfo.exists || !diskInfo.isValidMagic) {
            issues += PreflightIssue(
                code = "ERR_DISK_CORRUPT",
                title = "Virtual Disk Missing or Invalid",
                detail = "QCOW2 disk at ${vm.diskPath} failed magic/version header verification.",
                remediation = "Open Storage → Virtual Disks and tap Repair to regenerate the sparse QCOW2 v3 header.",
                isBlocker = true
            )
        } else if (vm.diskSizeGb > hardware.freeStorageGb) {
            issues += PreflightIssue(
                code = "WARN_DISK_EXCEEDS_FREE",
                title = "Virtual Disk Exceeds Free Host Space",
                detail = "Virtual capacity is ${vm.diskSizeGb} GB (sparse QCOW2), but only ${String.format(Locale.US, "%.1f", hardware.freeStorageGb)} GB is free on device.",
                remediation = "Free up space or shrink the virtual disk before installing large Windows updates.",
                isBlocker = false
            )
        }

        val bootOrder = runCatching { BootOrder.valueOf(vm.bootOrder) }.getOrDefault(BootOrder.ISO_FIRST)
        if (bootOrder == BootOrder.ISO_FIRST) {
            if (hardware.freeStorageGb < MIN_WIN11_INSTALL_FREE_GB) {
                val moreToMin = (MIN_WIN11_INSTALL_FREE_GB - hardware.freeStorageGb).coerceAtLeast(0.1f)
                val moreToRec = (RECOMMENDED_WIN11_FREE_GB - hardware.freeStorageGb).coerceAtLeast(0.1f)
                issues += PreflightIssue(
                    code = "ERR_INSUFFICIENT_WIN11_STORAGE",
                    title = "Insufficient Storage for Windows 11 Install",
                    detail = "Available Android storage is ${String.format(Locale.US, "%.1f", hardware.freeStorageGb)} GB. Minimum required total free storage is ${String.format(Locale.US, "%.0f", MIN_WIN11_INSTALL_FREE_GB)} GB (${String.format(Locale.US, "%.0f", RECOMMENDED_WIN11_FREE_GB)} GB recommended for ~5 GB ISO + staging + expanding sparse QCOW2).",
                    remediation = "Free at least ${String.format(Locale.US, "%.1f", moreToMin)} GB more to reach 12.0 GB minimum (or ${String.format(Locale.US, "%.1f", moreToRec)} GB more for 24.0 GB recommended). UEFI Boot Menu remains available for testing.",
                    isBlocker = true
                )
            } else if (hardware.freeStorageGb < RECOMMENDED_WIN11_FREE_GB) {
                issues += PreflightIssue(
                    code = "WARN_TIGHT_WIN11_STORAGE",
                    title = "Tight Storage for Windows 11 Setup",
                    detail = "${String.format(Locale.US, "%.1f", hardware.freeStorageGb)} GB free. Windows 11 installation may fill storage during updates (24 GB+ recommended).",
                    remediation = "Remove unused apps or media files to keep at least 24 GB free.",
                    isBlocker = false
                )
            }
            if (attachedIso == null) {
                issues += PreflightIssue(
                    code = "WARN_NO_ISO_ATTACHED",
                    title = "No Windows 11 ARM64 ISO Attached",
                    detail = "Boot order is set to Installer ISO First, but no ISO is attached.",
                    remediation = "Import an official Windows 11 ARM64 ISO via Storage → Win11 ISO.",
                    isBlocker = false
                )
            } else if (!attachedIso.isHeaderValid) {
                issues += PreflightIssue(
                    code = "ERR_ISO_INVALID_HEADER",
                    title = "Invalid ISO-9660/UDF Signature",
                    detail = attachedIso.validationNote,
                    remediation = "Re-import an official, uncorrupted Windows 11 ARM64 ISO from Microsoft.",
                    isBlocker = true
                )
            } else if (IsoValidator.detectArchitectureHint(attachedIso.displayName, attachedIso.volumeLabel) == "X64_WARNING") {
                issues += PreflightIssue(
                    code = "ERR_ISO_WRONG_ARCH",
                    title = "Wrong ISO Architecture (x64 Detected)",
                    detail = "${attachedIso.displayName} appears to be an x64 (AMD64) Windows ISO, which cannot boot natively on qemu-system-aarch64.",
                    remediation = "Import and attach an official Microsoft Windows 11 ARM64 ISO instead.",
                    isBlocker = true
                )
            } else if (resolveRealIsoPath(attachedIso) == null) {
                val uriOk = IsoValidator.isUriStillAccessible(context, attachedIso.uriString)
                issues += PreflightIssue(
                    code = if (uriOk) "ERR_ISO_NOT_STAGED" else "ERR_URI_PERMISSION_REVOKED",
                    title = if (uriOk) "ISO Must Be Staged for QEMU" else "ISO Access Permission Revoked",
                    detail = if (uriOk) {
                        "Android QEMU cannot read raw content:// SAF URIs directly. Stage ${attachedIso.displayName} into internal POSIX storage so QEMU can boot it."
                    } else {
                        "Android revoked or moved the SAF document reference for ${attachedIso.displayName}."
                    },
                    remediation = if (uriOk) {
                        "Open Storage → tap 'Stage' on ${attachedIso.displayName} (requires free space equal to ISO size)."
                    } else {
                        "Re-import the ISO via the Storage Access Framework picker."
                    },
                    isBlocker = true
                )
            }
        }

        if (vm.enableTpm2 && hardware.swtpmBinaryPath == null) {
            issues += PreflightIssue(
                code = "WARN_SWTPM_MISSING",
                title = "TPM 2.0 Companion (swtpm) Not Bundled",
                detail = "libswtpm.so is not bundled in this APK, so QEMU cannot attach a virtual TPM 2.0 emulator device automatically.",
                remediation = "During Windows 11 Setup, press Shift+F10 and apply Microsoft's LabConfig bypass checks (BypassTPMCheck / BypassSecureBootCheck), or bundle libswtpm.so via GitHub Actions.",
                isBlocker = false
            )
        }

        if (hardware.freeStorageGb < 2.0f) {
            issues += PreflightIssue(
                code = "ERR_LOW_STORAGE",
                title = "Critically Low Internal Storage",
                detail = "Only ${String.format(Locale.US, "%.2f", hardware.freeStorageGb)} GB free on internal storage.",
                remediation = "Free up space before installing Windows 11 onto the QCOW2 virtual disk.",
                isBlocker = true
            )
        } else if (hardware.freeStorageGb < CRITICAL_STORAGE_WARN_GB) {
            issues += PreflightIssue(
                code = "WARN_STORAGE_LOW",
                title = "Physical Storage Approaching Critical Limit",
                detail = "Only ${String.format(Locale.US, "%.1f", hardware.freeStorageGb)} GB free. Sparse QCOW2 growth will stop if free storage hits 1.0 GB.",
                remediation = "Free up device storage before continuing.",
                isBlocker = false
            )
        }

        return issues
    }
}
