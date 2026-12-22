package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.AudioBackend
import com.example.data.BootOrder
import com.example.data.DiskBus
import com.example.data.DisplayResolution
import com.example.data.IsoImageEntity
import com.example.data.IsoKind
import com.example.data.NetworkMode
import com.example.data.VmEntity
import com.example.vm.DiskStorageCheck
import com.example.vm.HostHardwareSnapshot
import com.example.vm.IsoValidator
import com.example.vm.KvmStatus
import com.example.vm.Qcow2Creator
import com.example.vm.QemuEngine
import com.example.vm.QmpClient
import com.example.vm.X11Keysyms
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.File
import java.io.StringReader

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AvrestVmEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    private fun baseHardware(
        isArm64: Boolean = true,
        freeStorageGb: Float = 64f,
        availableRamMb: Int = 6144,
        totalRamMb: Int = 8192,
        qemuPath: String? = null,
        swtpmPath: String? = null,
        kvmStatus: KvmStatus = KvmStatus.UNAVAILABLE
    ) = HostHardwareSnapshot(
        primaryAbi = if (isArm64) "arm64-v8a" else "x86_64",
        isArm64 = isArm64,
        cpuCores = 8,
        totalRamMb = totalRamMb,
        availableRamMb = availableRamMb,
        appHeapUsedMb = 64,
        appCpuEstimatePercent = 5,
        totalStorageGb = 128f,
        freeStorageGb = freeStorageGb,
        freeStorageBytes = (freeStorageGb * 1024f * 1024f * 1024f).toLong(),
        vmStorageUsedMb = 10L,
        stagedIsoStorageMb = 0L,
        kvmStatus = kvmStatus,
        qemuBinaryPath = qemuPath,
        swtpmBinaryPath = swtpmPath,
        uefiFirmwarePath = null,
        batteryPercent = 85,
        isCharging = false,
        isNetworkConnected = true,
        deviceModel = "Test ARM64 Phone",
        androidVersion = "Android 15"
    )

    private fun baseVm(
        diskPath: String,
        efiVarsPath: String,
        bootOrder: BootOrder = BootOrder.ISO_FIRST,
        diskBus: DiskBus = DiskBus.VIRTIO,
        audioBackend: AudioBackend = AudioBackend.INTEL_HDA,
        enableTpm2: Boolean = true,
        ramMb: Int = 4096,
        diskSizeGb: Int = 40,
        extraQemuArgs: String = ""
    ) = VmEntity(
        id = "vm-test-1",
        name = "Win11 Test",
        cpuCores = 4,
        ramMb = ramMb,
        diskSizeGb = diskSizeGb,
        diskPath = diskPath,
        efiVarsPath = efiVarsPath,
        diskBus = diskBus.name,
        bootOrder = bootOrder.name,
        networkMode = NetworkMode.USER_NAT.name,
        audioBackend = audioBackend.name,
        displayResolution = DisplayResolution.HD_720P.name,
        enableTpm2 = enableTpm2,
        enableSecureBoot = true,
        useKvmIfAvailable = true,
        vncPort = 5901,
        attachedIsoId = "iso-1",
        attachedFirmwareId = "fw-1",
        extraQemuArgs = extraQemuArgs
    )

    @Test
    fun qcow2CreateAndInspectValidHeader() {
        val disk = File(tempFolder.newFolder("qcow"), "disk.qcow2")
        val result = Qcow2Creator.createSparseDisk(disk, sizeGb = 64)
        assertTrue(result.isSuccess)
        val info = result.getOrThrow()
        assertTrue(info.exists)
        assertTrue(info.isValidMagic)
        assertEquals(3, info.version)
        assertEquals(65_536, info.clusterSizeBytes)
        assertEquals(64L * 1024L * 1024L * 1024L, info.virtualSizeBytes)
        assertTrue("Sparse disk physical size should stay tiny", info.physicalSizeBytes < 1024L * 1024L)
    }

    @Test
    fun qcow2InspectRejectsCorruptFile() {
        val badDisk = tempFolder.newFile("corrupt.qcow2")
        badDisk.writeBytes(ByteArray(256) { 0x42 })
        val info = Qcow2Creator.inspect(badDisk)
        assertTrue(info.exists)
        assertFalse(info.isValidMagic)
    }

    @Test
    fun qcow2StorageCheckClassifiesAllThresholds() {
        val tenGb = 10L * 1024L * 1024L * 1024L
        assertEquals(DiskStorageCheck.OK, Qcow2Creator.checkStorageForDisk(tenGb, 8))
        assertEquals(DiskStorageCheck.EXCEEDS_FREE_SPACE_WARNING, Qcow2Creator.checkStorageForDisk(tenGb, 64))
        assertEquals(DiskStorageCheck.INSUFFICIENT_FOR_METADATA, Qcow2Creator.checkStorageForDisk(32L * 1024L * 1024L, 10))
    }

    @Test
    fun pflashPaddingCreatesExact64MiBAndEfiVars() {
        val dir = tempFolder.newFolder("fw")
        val rawFirmware = ByteArray(512_000) { (it % 127).toByte() }
        val destFw = File(dir, "QEMU_EFI.fd")
        val res = Qcow2Creator.padFirmwareToPflash64Mb(ByteArrayInputStream(rawFirmware), destFw)
        assertTrue(res.isSuccess)
        assertTrue(Qcow2Creator.isPflash64MbValid(destFw))
        assertEquals(Qcow2Creator.AAVMF_PFLASH_BYTES, destFw.length())

        val vars = File(dir, "efivars.fd")
        assertTrue(Qcow2Creator.ensureEfiVarsFile(vars))
        assertTrue(Qcow2Creator.isPflash64MbValid(vars))
    }

    @Test
    fun isoValidatorDetectsIso9660UdfHybridAndTruncated() {
        // Pure ISO-9660 with non-ASCII bytes in volume label
        val isoBuf = ByteArray(0x9000)
        "CD001".toByteArray(Charsets.US_ASCII).copyInto(isoBuf, 0x8001)
        "WIN11_ARM64".toByteArray(Charsets.US_ASCII).copyInto(isoBuf, 0x8001 + 39)
        isoBuf[0x8001 + 52] = 0x01 // non-ASCII control byte to be stripped
        val isoRes = IsoValidator.readIsoSignatures(ByteArrayInputStream(isoBuf))
        assertTrue(isoRes.isValid)
        assertEquals("ISO-9660", isoRes.format)
        assertEquals("WIN11_ARM64", isoRes.volumeLabel)

        // Hybrid ISO-9660 + UDF
        "BEA01".toByteArray(Charsets.US_ASCII).copyInto(isoBuf, 0x8801)
        val hybridRes = IsoValidator.readIsoSignatures(ByteArrayInputStream(isoBuf))
        assertTrue(hybridRes.isValid)
        assertEquals("ISO-9660 + UDF Hybrid", hybridRes.format)

        // Pure UDF
        val udfBuf = ByteArray(0x9000)
        "BEA01".toByteArray(Charsets.US_ASCII).copyInto(udfBuf, 0x8801)
        val udfRes = IsoValidator.readIsoSignatures(ByteArrayInputStream(udfBuf))
        assertTrue(udfRes.isValid)
        assertEquals("UDF Optical Image", udfRes.format)

        // Truncated stream
        val truncRes = IsoValidator.readIsoSignatures(ByteArrayInputStream(ByteArray(1024)))
        assertFalse(truncRes.isValid)
    }

    @Test
    fun qemuCommandArgsEnforcesPosixPathsBootIndexVgaNoneAudioAndTpm() {
        val dir = tempFolder.newFolder("vmrun")
        val disk = File(dir, "disk.qcow2")
        val vars = File(dir, "efivars.fd")
        val stagedIso = File(dir, "win11_arm64.iso").apply { writeBytes(ByteArray(1024)) }
        val fw = File(QemuEngine.firmwareDirectory(context()), "QEMU_EFI.fd")
        Qcow2Creator.padFirmwareToPflash64Mb(ByteArrayInputStream(ByteArray(512_000)), fw)

        val unstagedIso = IsoImageEntity(
            id = "iso-1",
            displayName = "Win11_ARM64.iso",
            uriString = "content://com.android.externalstorage/Win11_ARM64.iso",
            kind = IsoKind.WINDOWS_11_ISO.name,
            sizeBytes = 5_000_000_000L,
            isHeaderValid = true,
            detectedFormat = "ISO-9660 + UDF Hybrid",
            volumeLabel = "CCCOMA_A64FRE",
            validationNote = "ok",
            stagedLocalPath = null
        )

        // 1. Unstaged ISO must NEVER leak content:// or saf:// or bare display name
        val unstagedCmd = QemuEngine.buildCommandArgs(
            context(),
            baseVm(disk.absolutePath, vars.absolutePath, extraQemuArgs = "-accel tcg -d guest_errors"),
            unstagedIso,
            null,
            null,
            baseHardware(),
            swtpmSocketPath = null
        ).joinToString(" ")
        assertFalse(unstagedCmd.contains("content://"))
        assertFalse(unstagedCmd.contains("saf://"))
        assertFalse(unstagedCmd.contains("Win11_ARM64.iso"))
        assertTrue(unstagedCmd.contains("-vga none"))
        assertFalse("TPM2 must not attach when swtpmSocketPath is null", unstagedCmd.contains("tpm-tis-device"))
        assertEquals(1, Regex("-accel").findAll(unstagedCmd).count())
        assertTrue(unstagedCmd.contains("-d guest_errors"))

        // 2. Staged ISO with ISO_FIRST gives ISO bootindex=1 and disk bootindex=2
        val stagedEntity = unstagedIso.copy(stagedLocalPath = stagedIso.absolutePath)
        val isoFirstArgs = QemuEngine.buildCommandArgs(
            context(),
            baseVm(disk.absolutePath, vars.absolutePath, BootOrder.ISO_FIRST, DiskBus.VIRTIO, AudioBackend.VIRTIO_SOUND),
            stagedEntity,
            null,
            null,
            baseHardware(),
            swtpmSocketPath = "/tmp/swtpm.sock"
        ).joinToString(" ")
        assertTrue(isoFirstArgs.contains("virtio-blk-pci,drive=osdisk,bootindex=2"))
        assertTrue(isoFirstArgs.contains("usb-storage,drive=winiso,bus=xhci.0,bootindex=1"))
        assertTrue(isoFirstArgs.contains("virtio-sound-pci,audiodev=snd0"))
        assertTrue(isoFirstArgs.contains("tpm-tis-device,tpmdev=tpm0"))

        // 3. DISK_FIRST with NVMe and AudioBackend.NONE
        val diskFirstArgs = QemuEngine.buildCommandArgs(
            context(),
            baseVm(disk.absolutePath, vars.absolutePath, BootOrder.DISK_FIRST, DiskBus.NVME, AudioBackend.NONE),
            stagedEntity,
            null,
            null,
            baseHardware(),
            swtpmSocketPath = null
        ).joinToString(" ")
        assertTrue(diskFirstArgs.contains("nvme,serial=AVREST001,drive=osdisk,bootindex=1"))
        assertTrue(diskFirstArgs.contains("usb-storage,drive=winiso,bus=xhci.0,bootindex=2"))
        assertFalse(diskFirstArgs.contains("-audiodev"))

        // 4. UEFI_SHELL omits bootindex flags
        val shellArgs = QemuEngine.buildCommandArgs(
            context(),
            baseVm(disk.absolutePath, vars.absolutePath, BootOrder.UEFI_SHELL),
            stagedEntity,
            null,
            null,
            baseHardware()
        ).joinToString(" ")
        assertFalse(shellArgs.contains("bootindex="))

        // 5. Verify clean -machine virt,gic-version=3 (no redundant ,usb=on)
        assertTrue(isoFirstArgs.contains("-machine virt,gic-version=3"))
        assertFalse(isoFirstArgs.contains("usb=on"))

        // 6. Verify Android-safe swtpm args & minimal probe args
        val swtpmArgs = QemuEngine.buildSwtpmArgs("/lib/libswtpm.so", dir, File(dir, "swtpm.sock")).joinToString(" ")
        assertTrue(swtpmArgs.contains("--tpm2"))
        assertTrue(swtpmArgs.contains("--seccomp action=none"))
        assertTrue(swtpmArgs.contains("not-need-init,startup-clear"))

        val minArgs = QemuEngine.buildMinimalProbeArgs("/lib/libqemu.so", dir.absolutePath, fw.absolutePath, vars.absolutePath, 7000, useKvm = false).joinToString(" ")
        assertTrue(minArgs.contains("-machine virt"))
        assertTrue(minArgs.contains("-accel tcg"))
        assertFalse(minArgs.contains("virtio-gpu-pci"))
        assertFalse(minArgs.contains("audiodev"))
    }

    @Test
    fun preflightChecksCatchMissingBinaryFirmwareSizeRamDiskIsoStageAndSwtpm() {
        val ctx = context()
        val fw = File(QemuEngine.firmwareDirectory(ctx), "QEMU_EFI.fd")
        fw.delete()

        val badDisk = tempFolder.newFile("bad.qcow2").apply { writeBytes(ByteArray(32)) }
        val vars = File(tempFolder.newFolder("vars"), "efivars.fd")
        val unstagedIso = IsoImageEntity(
            id = "iso-1",
            displayName = "Win11.iso",
            uriString = "content://doc/1",
            kind = IsoKind.WINDOWS_11_ISO.name,
            sizeBytes = 4_800_000_000L,
            isHeaderValid = true,
            detectedFormat = "ISO-9660",
            volumeLabel = "WIN11",
            validationNote = "ok",
            stagedLocalPath = null
        )

        val vm = baseVm(
            diskPath = badDisk.absolutePath,
            efiVarsPath = vars.absolutePath,
            ramMb = 8192,
            diskSizeGb = 64,
            enableTpm2 = true
        )
        val hw = baseHardware(
            freeStorageGb = 12f,
            availableRamMb = 2048,
            qemuPath = null,
            swtpmPath = null
        )

        val codes = QemuEngine.runPreflightChecks(ctx, vm, unstagedIso, null, hw).map { it.code }.toSet()
        assertTrue(codes.contains("ERR_QEMU_BINARY_MISSING"))
        assertTrue(codes.contains("ERR_UEFI_MISSING"))
        assertTrue(codes.contains("ERR_LOW_RAM"))
        assertTrue(codes.contains("ERR_DISK_CORRUPT"))
        assertTrue(codes.contains("WARN_SWTPM_MISSING"))
        assertTrue(codes.contains("ERR_ISO_NOT_STAGED") || codes.contains("ERR_URI_PERMISSION_REVOKED"))

        // Invalid firmware size triggers ERR_UEFI_SIZE_INVALID
        fw.writeBytes(ByteArray(400_000))
        val validDisk = File(tempFolder.newFolder("gooddisk"), "disk.qcow2")
        Qcow2Creator.createSparseDisk(validDisk, 64)
        val codes2 = QemuEngine.runPreflightChecks(
            ctx,
            vm.copy(diskPath = validDisk.absolutePath, ramMb = 2048),
            unstagedIso,
            null,
            hw
        ).map { it.code }.toSet()
        assertTrue(codes2.contains("ERR_UEFI_SIZE_INVALID"))
        assertTrue(codes2.contains("WARN_DISK_EXCEEDS_FREE"))

        // Real user scenario: 7.4 GB free blocks Windows 11 ISO_FIRST installation, allows UEFI_SHELL
        val hw74Gb = baseHardware(freeStorageGb = 7.4f, availableRamMb = 4096, qemuPath = "/fake/qemu.so", swtpmPath = "/fake/libswtpm.so")
        val codes74Iso = QemuEngine.runPreflightChecks(
            ctx,
            vm.copy(diskPath = validDisk.absolutePath, ramMb = 2048, bootOrder = BootOrder.ISO_FIRST.name),
            null,
            null,
            hw74Gb
        ).map { it.code }.toSet()
        assertTrue("7.4 GB free must block Win11 ISO_FIRST install", codes74Iso.contains("ERR_INSUFFICIENT_WIN11_STORAGE"))
        assertFalse("WARN_SWTPM_MISSING must clear when swtpm is bundled", codes74Iso.contains("WARN_SWTPM_MISSING"))

        val codes74Shell = QemuEngine.runPreflightChecks(
            ctx,
            vm.copy(diskPath = validDisk.absolutePath, ramMb = 2048, bootOrder = BootOrder.UEFI_SHELL.name),
            null,
            null,
            hw74Gb
        ).map { it.code }.toSet()
        assertFalse("UEFI_SHELL test boot must remain allowed at 7.4 GB", codes74Shell.contains("ERR_INSUFFICIENT_WIN11_STORAGE"))

        // LMK protection: allocating > 72% of currently available RAM must trigger ERR_LOW_RAM
        val codesHighRam = QemuEngine.runPreflightChecks(
            ctx,
            vm.copy(diskPath = validDisk.absolutePath, ramMb = 3584, bootOrder = BootOrder.UEFI_SHELL.name),
            null,
            null,
            hw74Gb
        ).map { it.code }.toSet()
        assertTrue("Allocating 3584 MB on 4096 MB free must block with ERR_LOW_RAM", codesHighRam.contains("ERR_LOW_RAM"))
    }

    @Test
    fun qmpClientSkipsAsyncEventsAndKeysymMapsSpecialChars() {
        val stream = """
            {"event":"RESUME","timestamp":{"seconds":1,"microseconds":10}}
            {"event":"RTC_CHANGE","data":{"offset":0}}
            {"return":{"status":"running"}}
        """.trimIndent()
        val reply = QmpClient.readNextJsonReply(BufferedReader(StringReader(stream)))
        assertEquals("""{"return":{"status":"running"}}""", reply)

        assertEquals(X11Keysyms.RETURN, X11Keysyms.fromChar('\n'))
        assertEquals(X11Keysyms.TAB, X11Keysyms.fromChar('\t'))
        assertEquals(X11Keysyms.BACKSPACE, X11Keysyms.fromChar('\b'))
        assertEquals('A'.code, X11Keysyms.fromChar('A'))
    }

    @Test
    fun bundledQemuAndUefiAssetsVerified() {
        val ctx = context()
        val extractedCode = QemuEngine.ensureBundledAssetsExtracted(ctx)
        assertTrue("Bundled EDK2 firmware extraction failed: ${extractedCode.exceptionOrNull()}", extractedCode.isSuccess)

        val codeFile = extractedCode.getOrThrow()
        assertTrue("QEMU_EFI.fd must exist", codeFile.exists())
        assertTrue("QEMU_EFI.fd must be exact 64 MiB pflash", Qcow2Creator.isPflash64MbValid(codeFile))

        val varsTemplate = File(QemuEngine.firmwareDirectory(ctx), "edk2-arm-vars.fd")
        assertTrue("edk2-arm-vars.fd must be exact 64 MiB", Qcow2Creator.isPflash64MbValid(varsTemplate))

        val vmVars = File(tempFolder.newFolder("vmvars"), "efivars.fd")
        assertTrue(QemuEngine.ensureBundledEfiVars(ctx, vmVars))
        assertTrue(Qcow2Creator.isPflash64MbValid(vmVars))

        // Verify SHA-256 checksum matches official qemu-common EDK2 AArch64 firmware
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        codeFile.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val r = input.read(buf)
                if (r <= 0) break
                digest.update(buf, 0, r)
            }
        }
        val shaHex = digest.digest().joinToString("") { "%02x".format(it) }
        assertEquals("47765fe344818cbc464b1c14ae658fb4b854f5c2ceffa982411731eb4865594d", shaHex)

        // Verify QEMU command includes -no-user-config and -L <firmwareDir>
        val args = QemuEngine.buildCommandArgs(
            ctx,
            baseVm(
                diskPath = File(tempFolder.newFolder("d"), "disk.qcow2").absolutePath,
                efiVarsPath = vmVars.absolutePath
            ),
            null, null, null, baseHardware()
        )
        assertTrue(args.contains("-no-user-config"))
        val lIdx = args.indexOf("-L")
        assertTrue(lIdx >= 0 && args[lIdx + 1] == QemuEngine.firmwareDirectory(ctx).absolutePath)

        // Verify complete FirmwareVerificationResult (both SHA-256 + ARM64 reset vector 00040014)
        val fwVerify = QemuEngine.verifyBundledFirmware(ctx)
        assertTrue("Bundled firmware must pass full verification", fwVerify.isOfficialBundled)
        assertEquals(QemuEngine.EXPECTED_ARM64_RESET_VECTOR_HEX, fwVerify.arm64ResetVectorHex)
        assertTrue(fwVerify.codeShaMatchesBundled)
        assertTrue(fwVerify.varsShaMatchesBundled)

        // Verify hardened sandboxed ProcessBuilder environment variables
        val env = QemuEngine.buildProcessEnvironment(ctx)
        assertTrue(env.containsKey("LD_LIBRARY_PATH"))
        assertEquals(ctx.filesDir.absolutePath, env["HOME"])
        assertEquals(ctx.cacheDir.absolutePath, env["TMPDIR"])
        assertEquals("none", env["QEMU_AUDIO_DRV"])
        assertEquals("/dev/null", env["ALSA_CONFIG_PATH"])
        assertEquals("local", env["GIO_USE_VFS"])
        assertEquals("memory", env["GSETTINGS_BACKEND"])
        assertTrue(env.containsKey("XDG_DATA_DIRS"))
        assertTrue(env.containsKey("TEMP"))

        // Verify preflight clears ERR_UEFI_MISSING once bundled firmware is extracted
        val preflight = QemuEngine.runPreflightChecks(
            ctx,
            baseVm(
                diskPath = File(tempFolder.newFolder("d2"), "disk.qcow2").also { Qcow2Creator.createSparseDisk(it, 40) }.absolutePath,
                efiVarsPath = vmVars.absolutePath
            ),
            null,
            null,
            baseHardware(qemuPath = "/fake/libqemu-system-aarch64.so")
        )
        val codes = preflight.map { it.code }.toSet()
        assertFalse("ERR_UEFI_MISSING must be resolved by bundled firmware", codes.contains("ERR_UEFI_MISSING"))
        assertFalse("ERR_UEFI_SIZE_INVALID must not trigger", codes.contains("ERR_UEFI_SIZE_INVALID"))
        assertFalse("ERR_QEMU_BINARY_MISSING must be resolved when binary is present", codes.contains("ERR_QEMU_BINARY_MISSING"))
    }

    @Test
    fun environmentDiagnosticsHonestPassFailReporting() = kotlinx.coroutines.runBlocking {
        val ctx = context()
        val logs = mutableListOf<String>()

        // 1. UEFI firmware check genuinely PASSES against bundled assets with exact SHA-256
        val uefiRes = com.example.vm.EnvironmentDiagnostics.testUefiFirmware(ctx) { logs += it }
        assertEquals(com.example.vm.DiagnosticStatus.PASS, uefiRes.status)

        // 2. Virtual disk check genuinely PASSES creating & verifying a real 10 GB sparse QCOW2 v3 disk
        val diskRes = com.example.vm.EnvironmentDiagnostics.testVirtualDiskCreation(ctx, baseHardware(freeStorageGb = 32f)) { logs += it }
        assertEquals(com.example.vm.DiagnosticStatus.PASS, diskRes.status)

        // 3. ISO check returns WARN when parser passes and no ISO is imported yet
        val isoEmpty = com.example.vm.EnvironmentDiagnostics.testIsoImport(ctx, emptyList()) { logs += it }
        assertEquals(com.example.vm.DiagnosticStatus.WARN, isoEmpty.status)

        // 4. ISO check returns PASS when a valid staged POSIX ISO exists
        val stagedFile = tempFolder.newFile("win11_arm64_staged.iso").apply { writeBytes(ByteArray(2048)) }
        val stagedIso = IsoImageEntity(
            id = "iso-diag",
            displayName = "Win11_ARM64.iso",
            uriString = "content://doc/diag",
            kind = IsoKind.WINDOWS_11_ISO.name,
            sizeBytes = 4_800_000_000L,
            isHeaderValid = true,
            detectedFormat = "ISO-9660 + UDF Hybrid",
            volumeLabel = "WIN11_ARM64",
            validationNote = "ok",
            stagedLocalPath = stagedFile.absolutePath
        )
        val isoReady = com.example.vm.EnvironmentDiagnostics.testIsoImport(ctx, listOf(stagedIso)) { logs += it }
        assertEquals(com.example.vm.DiagnosticStatus.PASS, isoReady.status)

        // 5. ARM64 compat check returns FAIL on non-ARM64 host, FAIL on 7.4 GB storage, WARN on ARM64 without KVM
        val nonArm = com.example.vm.EnvironmentDiagnostics.testArm64Compatibility(baseHardware(isArm64 = false)) { logs += it }
        assertEquals(com.example.vm.DiagnosticStatus.FAIL, nonArm.status)
        assertEquals("ERR_NON_ARM64_HOST", nonArm.errorCode)

        val lowStorage = com.example.vm.EnvironmentDiagnostics.testArm64Compatibility(baseHardware(isArm64 = true, freeStorageGb = 7.4f)) { logs += it }
        assertEquals(com.example.vm.DiagnosticStatus.FAIL, lowStorage.status)
        assertEquals("ERR_INSUFFICIENT_WIN11_STORAGE", lowStorage.errorCode)

        val armNoKvm = com.example.vm.EnvironmentDiagnostics.testArm64Compatibility(baseHardware(isArm64 = true, kvmStatus = KvmStatus.PERMISSION_DENIED)) { logs += it }
        assertEquals(com.example.vm.DiagnosticStatus.WARN, armNoKvm.status)

        // 6. Full suite has 7 checks (incl. TPM 2.0 swtpm) and NEVER fakes boot success
        val report = com.example.vm.EnvironmentDiagnostics.runFullSuite(
            context = ctx,
            importedImages = listOf(stagedIso),
            hardware = baseHardware(isArm64 = true, kvmStatus = KvmStatus.PERMISSION_DENIED),
            onProgress = { _, _ -> }
        )
        assertEquals(7, report.checks.size)
        assertTrue(report.checks.any { it.id == com.example.vm.DiagnosticReport.ID_TPM2 })
        assertFalse("Must never fake boot success when QEMU binary cannot execute", report.isReadyForRealBoot)
        assertEquals(
            com.example.vm.DiagnosticStatus.FAIL,
            report.checks.first { it.id == com.example.vm.DiagnosticReport.ID_QEMU }.status
        )
        assertEquals(
            com.example.vm.DiagnosticStatus.FAIL,
            report.checks.first { it.id == com.example.vm.DiagnosticReport.ID_VM_BOOT }.status
        )
    }

    @Test
    fun readinessAndSafetyChecksCoverUserScenario() {
        val ctx = context()
        assertTrue(QemuEngine.ensureBundledAssetsExtracted(ctx).isSuccess)

        // 1. Safe default RAM recommendation is 1024 MB when sufficient free RAM is available
        val hwTypical = baseHardware(freeStorageGb = 7.4f, availableRamMb = 4096, qemuPath = "/fake/qemu.so")
        assertEquals(1024, hwTypical.recommendedVmRamMb)
        assertEquals(1024, QemuEngine.DEFAULT_SAFE_RAM_MB)

        // 2. ISO architecture detection distinguishes ARM64, x64, and unknown
        assertEquals("ARM64", IsoValidator.detectArchitectureHint("Win11_24H2_English_Arm64.iso", "NO_LABEL"))
        assertEquals("ARM64", IsoValidator.detectArchitectureHint("windows.iso", "CCCOMA_A64FRE_EN-US_DV9"))
        assertEquals("X64_WARNING", IsoValidator.detectArchitectureHint("Win11_24H2_English_x64.iso", "NO_LABEL"))
        assertEquals("X64_WARNING", IsoValidator.detectArchitectureHint("install.iso", "AMD64_DVD"))
        assertEquals("UNKNOWN", IsoValidator.detectArchitectureHint("custom_boot.iso", "MY_DISC"))

        // 3. Per-VM efivars.fd verification catches missing/wrong-size and passes exact 64 MiB
        val varsDir = tempFolder.newFolder("readiness_vars")
        val missingVars = File(varsDir, "missing_efivars.fd")
        assertFalse(QemuEngine.verifyVmEfiVars(missingVars.absolutePath))
        val badVars = File(varsDir, "bad_efivars.fd").apply { writeBytes(ByteArray(4096)) }
        assertFalse(QemuEngine.verifyVmEfiVars(badVars.absolutePath))
        val goodVars = File(varsDir, "efivars.fd")
        assertTrue(QemuEngine.ensureBundledEfiVars(ctx, goodVars))
        assertTrue(QemuEngine.verifyVmEfiVars(goodVars.absolutePath))

        // 4. Exact user scenario: 2 cores, 2048 MB RAM, 64 GB sparse, QEMU_EFI.fd, no ISO, 7.4 GB free, no guest output
        val disk = File(tempFolder.newFolder("readiness_disk"), "disk.qcow2")
        assertTrue(Qcow2Creator.createSparseDisk(disk, 64).isSuccess)
        val userVm = baseVm(
            diskPath = disk.absolutePath,
            efiVarsPath = goodVars.absolutePath,
            ramMb = 2048,
            diskSizeGb = 64
        ).copy(cpuCores = 2, attachedIsoId = null)

        val checklist = QemuEngine.evaluateWin11Readiness(
            context = ctx,
            vm = userVm,
            attachedIso = null,
            hardware = hwTypical,
            lastExitCode = 1,
            hasGuestOutput = false,
            isProcessAlive = false
        ).associateBy { it.id }

        assertEquals(9, checklist.size)
        assertEquals(com.example.vm.ReadinessStatus.PASS, checklist["qemu"]?.status)
        assertEquals(com.example.vm.ReadinessStatus.PASS, checklist["uefi"]?.status)
        assertEquals(com.example.vm.ReadinessStatus.PASS, checklist["efivars"]?.status)
        assertEquals(com.example.vm.ReadinessStatus.WARN, checklist["ram"]?.status)
        assertEquals(com.example.vm.ReadinessStatus.WARN, checklist["disk"]?.status)
        assertEquals(com.example.vm.ReadinessStatus.BLOCKED, checklist["storage"]?.status)
        assertEquals(com.example.vm.ReadinessStatus.BLOCKED, checklist["iso"]?.status)
        assertEquals(com.example.vm.ReadinessStatus.BLOCKED, checklist["process"]?.status)
        assertEquals(com.example.vm.ReadinessStatus.BLOCKED, checklist["guest_output"]?.status)

        // 5. Lowering RAM to 1024 MB turns RAM check to PASS; exit code 0 without guest output still blocks guest_output
        val safeRamChecklist = QemuEngine.evaluateWin11Readiness(
            context = ctx,
            vm = userVm.copy(ramMb = 1024),
            attachedIso = null,
            hardware = hwTypical,
            lastExitCode = 0,
            hasGuestOutput = false,
            isProcessAlive = false
        ).associateBy { it.id }
        assertEquals(com.example.vm.ReadinessStatus.PASS, safeRamChecklist["ram"]?.status)
        assertEquals(com.example.vm.ReadinessStatus.WARN, safeRamChecklist["process"]?.status)
        assertEquals(com.example.vm.ReadinessStatus.BLOCKED, safeRamChecklist["guest_output"]?.status)

        // 6. Only real guest output flips guest_output to PASS
        val verifiedChecklist = QemuEngine.evaluateWin11Readiness(
            context = ctx,
            vm = userVm.copy(ramMb = 1024),
            attachedIso = null,
            hardware = hwTypical,
            lastExitCode = null,
            hasGuestOutput = true,
            isProcessAlive = true
        ).associateBy { it.id }
        assertEquals(com.example.vm.ReadinessStatus.PASS, verifiedChecklist["process"]?.status)
        assertEquals(com.example.vm.ReadinessStatus.PASS, verifiedChecklist["guest_output"]?.status)
    }

    @Test
    fun screenRecordingBlockersRamClampStorageWordingAndIsoArch() = kotlinx.coroutines.runBlocking {
        val ctx = context()
        assertTrue(QemuEngine.ensureBundledAssetsExtracted(ctx).isSuccess)

        // 1. VmEntity default allocation is safe 1024 MB / 2 cores / 64 GB sparse
        val defaultVm = VmEntity(id = "def", name = "Default", diskPath = "/tmp/d.qcow2", efiVarsPath = "/tmp/e.fd")
        assertEquals(1024, defaultVm.ramMb)
        assertEquals(2, defaultVm.cpuCores)
        assertEquals(64, defaultVm.diskSizeGb)

        // 2. Exact screen recording RAM math: 2048 MB requested, 2537 MB available -> safe max 1792 MB -> clamp to 1024 MB
        val hwRec = baseHardware(
            isArm64 = true,
            freeStorageGb = 7.4f,
            availableRamMb = 2537,
            totalRamMb = 6144,
            qemuPath = "/fake/libqemu-system-aarch64.so",
            swtpmPath = "/fake/libswtpm.so"
        )
        assertEquals(1792, hwRec.maxSafeFreeRamMb)
        val ramCheck = QemuEngine.validateAndClampRam(2048, hwRec)
        assertFalse(ramCheck.isSafe)
        assertEquals(1792, ramCheck.safeMaxMb)
        assertEquals(1024, ramCheck.clampedRamMb)
        assertTrue(QemuEngine.validateAndClampRam(1024, hwRec).isSafe)

        // 3. Preflight catches ERR_LOW_RAM, ERR_UEFI_VARS_MISSING, ERR_INSUFFICIENT_WIN11_STORAGE with unambiguous wording
        val disk = File(tempFolder.newFolder("rec_disk"), "disk.qcow2")
        assertTrue(Qcow2Creator.createSparseDisk(disk, 64).isSuccess)
        val missingVars = File(tempFolder.newFolder("rec_vars"), "missing_efivars.fd")
        val badVm = baseVm(
            diskPath = disk.absolutePath,
            efiVarsPath = missingVars.absolutePath,
            ramMb = 2048,
            diskSizeGb = 64,
            bootOrder = BootOrder.ISO_FIRST
        ).copy(cpuCores = 2, attachedIsoId = null)

        val issues = QemuEngine.runPreflightChecks(ctx, badVm, null, null, hwRec)
        val codes = issues.map { it.code }.toSet()
        assertTrue(codes.contains("ERR_LOW_RAM"))
        assertTrue(codes.contains("ERR_UEFI_VARS_MISSING"))
        assertTrue(codes.contains("ERR_INSUFFICIENT_WIN11_STORAGE"))

        val storageIssue = issues.first { it.code == "ERR_INSUFFICIENT_WIN11_STORAGE" }
        assertTrue("Must clarify gap to 12.0 GB minimum", storageIssue.remediation.contains("4.6 GB more"))
        assertTrue("Must clarify gap to 24.0 GB recommended", storageIssue.remediation.contains("16.6 GB more"))

        // 4. x64 ISO is blocked in both preflight and diagnostics
        val stagedX64 = tempFolder.newFile("Win11_24H2_x64.iso").apply { writeBytes(ByteArray(1024)) }
        val x64Iso = IsoImageEntity(
            id = "iso-x64",
            displayName = "Win11_24H2_x64.iso",
            uriString = "content://doc/x64",
            kind = IsoKind.WINDOWS_11_ISO.name,
            sizeBytes = 5_000_000_000L,
            isHeaderValid = true,
            detectedFormat = "ISO-9660 + UDF Hybrid",
            volumeLabel = "WIN11_X64",
            validationNote = "x64 warning",
            stagedLocalPath = stagedX64.absolutePath
        )
        val goodVars = File(missingVars.parentFile, "efivars.fd")
        assertTrue(QemuEngine.ensureBundledEfiVars(ctx, goodVars))
        val x64Issues = QemuEngine.runPreflightChecks(
            ctx,
            badVm.copy(ramMb = 1024, efiVarsPath = goodVars.absolutePath, attachedIsoId = x64Iso.id),
            x64Iso,
            null,
            hwRec.copy(freeStorageGb = 32f)
        )
        assertTrue(x64Issues.any { it.code == "ERR_ISO_WRONG_ARCH" && it.isBlocker })

        val diagX64 = com.example.vm.EnvironmentDiagnostics.testIsoImport(ctx, listOf(x64Iso)) {}
        assertEquals(com.example.vm.DiagnosticStatus.FAIL, diagX64.status)
        assertEquals("ERR_ISO_WRONG_ARCH", diagX64.errorCode)
        assertTrue(diagX64.title.startsWith("5."))

        // 5. Diagnostics storage check clarifies 12.0 GB min vs 24.0 GB rec
        val diagStorage = com.example.vm.EnvironmentDiagnostics.testArm64Compatibility(hwRec) {}
        assertEquals(com.example.vm.DiagnosticStatus.FAIL, diagStorage.status)
        assertEquals("ERR_INSUFFICIENT_WIN11_STORAGE", diagStorage.errorCode)
        assertTrue(diagStorage.details.contains("4.6 GB more"))
        assertTrue(diagStorage.details.contains("16.6 GB more"))
    }

    @Test
    fun deviceEnvironmentAndAbiCompatibilitySeparation() {
        // 1. Real physical device detection (e.g. TECNO POVA 6 Pro 5G)
        val tecnoEnv = com.example.vm.HostHardwareMonitor.detectExecutionEnvironment(
            fingerprint = "TECNO/LI9-GL/TECNO-LI9:14/UP1A.231005.007/240520V1000:user/release-keys",
            model = "TECNO LI9",
            manufacturer = "TECNO",
            product = "LI9-GL",
            hardware = "mt6833"
        )
        assertEquals(com.example.vm.ExecutionEnvironment.PHYSICAL_ANDROID_DEVICE, tecnoEnv)
        assertTrue(tecnoEnv.isPhysicalDevice)

        // 2. Android emulator detection
        val emuEnv = com.example.vm.HostHardwareMonitor.detectExecutionEnvironment(
            fingerprint = "google/sdk_gphone64_x86_64/emu64x:15/AE3A:userdebug/dev-keys",
            model = "sdk_gphone64_x86_64",
            manufacturer = "Google",
            product = "sdk_gphone64_x86_64",
            hardware = "ranchu"
        )
        assertEquals(com.example.vm.ExecutionEnvironment.ANDROID_EMULATOR, emuEnv)
        assertFalse(emuEnv.isPhysicalDevice)

        // 3. Development/Robolectric host detection
        val devEnv = com.example.vm.HostHardwareMonitor.detectExecutionEnvironment(
            fingerprint = "robolectric",
            model = "unknown",
            manufacturer = "unknown",
            product = "unknown",
            hardware = "unknown"
        )
        assertEquals(com.example.vm.ExecutionEnvironment.DEV_TEST_HOST, devEnv)
        assertFalse(devEnv.isPhysicalDevice)

        // 4. QEMU ELF compatibility distinguishes real arm64 phone vs x86_64 dev host
        val fakeBin = tempFolder.newFile("libqemu-system-aarch64.so")
        assertEquals(
            com.example.vm.QemuHostCompatibility.COMPATIBLE_ARM64,
            com.example.vm.HostHardwareMonitor.evaluateQemuCompatibility(fakeBin, 183, isArm64Host = true, environment = tecnoEnv)
        )
        assertEquals(
            com.example.vm.QemuHostCompatibility.INCOMPATIBLE_DEV_HOST,
            com.example.vm.HostHardwareMonitor.evaluateQemuCompatibility(fakeBin, 183, isArm64Host = false, environment = emuEnv)
        )
        assertEquals(
            com.example.vm.QemuHostCompatibility.INCOMPATIBLE_PHYSICAL,
            com.example.vm.HostHardwareMonitor.evaluateQemuCompatibility(fakeBin, 183, isArm64Host = false, environment = tecnoEnv)
        )

        // 5. Dev/emulator DiagnosticReport NEVER claims isReadyForRealBoot = true
        val devReport = com.example.vm.DiagnosticReport(
            checks = listOf(
                com.example.vm.DiagnosticCheckResult(
                    id = com.example.vm.DiagnosticReport.ID_VM_BOOT,
                    title = "7. Boot",
                    status = com.example.vm.DiagnosticStatus.PASS,
                    summary = "ok",
                    details = ""
                )
            ),
            qemuLogs = emptyList(),
            environment = com.example.vm.ExecutionEnvironment.DEV_TEST_HOST,
            supportedAbis = listOf("x86_64"),
            qemuCompatibility = com.example.vm.QemuHostCompatibility.INCOMPATIBLE_DEV_HOST
        )
        assertFalse("Dev host report must never claim ready for physical device", devReport.isReadyForRealBoot)

        // 6. Non-ARM64 check on emulator/dev host explicitly notes it is NOT the user's physical phone
        val nonArmDev = com.example.vm.EnvironmentDiagnostics.testArm64Compatibility(
            baseHardware(isArm64 = false).copy(
                executionEnvironment = com.example.vm.ExecutionEnvironment.ANDROID_EMULATOR,
                supportedAbis = listOf("x86_64")
            )
        ) {}
        assertTrue(nonArmDev.summary.contains("NOT your physical phone"))
        assertTrue(nonArmDev.details.contains("Build.SUPPORTED_ABIS: x86_64"))
        assertTrue(nonArmDev.details.contains("TECNO POVA 6 Pro 5G"))
    }
}
