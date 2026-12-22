package com.example.vm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.StatFs
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.data.AvrestDatabase
import com.example.data.LogLevel
import com.example.data.VmRepository
import com.example.data.VmState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.ConcurrentHashMap

data class PhysicalStorageStatus(
    val qcow2PhysicalBytes: Long,
    val vmDirBytes: Long,
    val freeStorageBytes: Long,
    val freeStorageGb: Float,
    val isWarningLow: Boolean,
    val isCriticallyLow: Boolean
)

object VmRuntimeHub {
    private val processes = ConcurrentHashMap<String, Process>()
    private val swtpmProcesses = ConcurrentHashMap<String, Process>()
    private val sessionStartMs = ConcurrentHashMap<String, Long>()

    private val _activeVmId = MutableStateFlow<String?>(null)
    val activeVmId: StateFlow<String?> = _activeVmId.asStateFlow()

    private val _activeVncClient = MutableStateFlow<VncClient?>(null)
    val activeVncClient: StateFlow<VncClient?> = _activeVncClient.asStateFlow()

    private val _lastExitCodes = MutableStateFlow<Map<String, Int>>(emptyMap())
    val lastExitCodes: StateFlow<Map<String, Int>> = _lastExitCodes.asStateFlow()

    private val _guestOutputVerified = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val guestOutputVerified: StateFlow<Map<String, Boolean>> = _guestOutputVerified.asStateFlow()

    private val _physicalStorage = MutableStateFlow<Map<String, PhysicalStorageStatus>>(emptyMap())
    val physicalStorage: StateFlow<Map<String, PhysicalStorageStatus>> = _physicalStorage.asStateFlow()

    fun registerProcess(vmId: String, process: Process, swtpm: Process? = null) {
        processes[vmId] = process
        if (swtpm != null) swtpmProcesses[vmId] = swtpm
        sessionStartMs[vmId] = System.currentTimeMillis()
        _activeVmId.value = vmId
        _guestOutputVerified.value = _guestOutputVerified.value + (vmId to false)
    }

    fun markGuestOutputVerified(vmId: String) {
        if (_guestOutputVerified.value[vmId] != true) {
            _guestOutputVerified.value = _guestOutputVerified.value + (vmId to true)
        }
    }

    fun recordExitCode(vmId: String, exitCode: Int) {
        _lastExitCodes.value = _lastExitCodes.value + (vmId to exitCode)
    }

    fun updatePhysicalStorage(vmId: String, status: PhysicalStorageStatus) {
        _physicalStorage.value = _physicalStorage.value + (vmId to status)
    }

    fun getProcess(vmId: String): Process? = processes[vmId]

    fun consumeElapsedSeconds(vmId: String): Long {
        val started = sessionStartMs.remove(vmId) ?: return 0L
        return ((System.currentTimeMillis() - started) / 1000L).coerceAtLeast(0L)
    }

    fun removeProcess(vmId: String) {
        processes.remove(vmId)
        swtpmProcesses.remove(vmId)?.let { proc ->
            runCatching { proc.destroy() }
        }
        if (_activeVmId.value == vmId) {
            _activeVmId.value = null
        }
    }

    fun setVncClient(client: VncClient?) {
        _activeVncClient.value = client
    }
}

class VmForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var repository: VmRepository
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        repository = VmRepository(AvrestDatabase.getInstance(this).vmDao())
        createNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: return START_NOT_STICKY
        val vmId = intent.getStringExtra(EXTRA_VM_ID) ?: return START_NOT_STICKY

        when (action) {
            ACTION_START -> startVmProcess(vmId)
            ACTION_PAUSE -> pauseVm(vmId)
            ACTION_RESUME -> resumeVm(vmId)
            ACTION_SHUTDOWN -> shutdownVmGraceful(vmId)
            ACTION_STOP -> stopVm(vmId)
            ACTION_RESET -> resetVm(vmId)
        }
        return START_NOT_STICKY
    }

    private fun startVmProcess(vmId: String) {
        if (VmRuntimeHub.getProcess(vmId)?.isAlive == true) {
            serviceScope.launch {
                repository.addLog(vmId, LogLevel.WARN, "VM is already running — ignoring duplicate start request.")
            }
            return
        }

        startForeground(NOTIFICATION_ID, buildNotification("Starting VM…", vmId, isPaused = false))
        acquireWakeLock()

        serviceScope.launch {
            val vm = repository.getVmById(vmId) ?: run {
                stopSelfSafely()
                return@launch
            }
            val iso = vm.attachedIsoId?.let { repository.getImageById(it) }
            val fw = vm.attachedFirmwareId?.let { repository.getImageById(it) }
            val driverIso = vm.attachedDriverIsoId?.let { repository.getImageById(it) }
            // Ensure bundled official EDK2 AArch64 UEFI firmware & NVRAM template are extracted
            QemuEngine.ensureBundledAssetsExtracted(this@VmForegroundService).onFailure { err ->
                repository.addLog(vmId, LogLevel.WARN, "Bundled firmware extraction warning: ${err.localizedMessage}")
            }
            if (!Qcow2Creator.isPflash64MbValid(File(vm.efiVarsPath))) {
                val repaired = QemuEngine.ensureBundledEfiVars(this@VmForegroundService, File(vm.efiVarsPath))
                repository.addLog(
                    vmId,
                    if (repaired) LogLevel.INFO else LogLevel.ERROR,
                    if (repaired) "Initialized per-VM 64 MiB UEFI variables at efivars.fd."
                    else "Failed to initialize 64 MiB efivars.fd at ${vm.efiVarsPath}."
                )
            }

            val hw = HostHardwareMonitor.sample(this@VmForegroundService)

            repository.updateVmState(vmId, VmState.STARTING, null, null)
            repository.addLog(vmId, LogLevel.INFO, "Starting preflight checks for '${vm.name}' on ${hw.primaryAbi}...")
            hw.qemuBinaryPath?.let { path ->
                val bin = File(path)
                repository.addLog(
                    vmId,
                    LogLevel.INFO,
                    "QEMU binary ready: ${bin.name} (${HostHardwareMonitor.formatBytes(bin.length())}, canExec=${bin.canExecute()}, libDir=${applicationInfo.nativeLibraryDir})"
                )
            }
            val fwVerify = QemuEngine.verifyBundledFirmware(this@VmForegroundService)
            fwVerify.codeFile?.let { fwFile ->
                repository.addLog(
                    vmId,
                    LogLevel.INFO,
                    "UEFI firmware ready: ${fwFile.name} (${HostHardwareMonitor.formatBytes(fwFile.length())}, pflash64MiB=${fwVerify.codeSizeValid}, resetVec=${fwVerify.arm64ResetVectorHex ?: "?"}, edk2Official=${fwVerify.isOfficialBundled}, efivars64MiB=${QemuEngine.verifyVmEfiVars(vm.efiVarsPath)})"
                )
            }

            val issues = QemuEngine.runPreflightChecks(this@VmForegroundService, vm, iso, fw, hw)
            issues.forEach { issue ->
                repository.addLog(
                    vmId,
                    if (issue.isBlocker) LogLevel.ERROR else LogLevel.WARN,
                    "[${issue.code}] ${issue.title}: ${issue.detail}"
                )
            }

            val blockers = issues.filter { it.isBlocker }
            if (blockers.isNotEmpty()) {
                val primary = blockers.first()
                repository.updateVmState(vmId, VmState.ERROR, primary.code, "${primary.title} — ${primary.remediation}")
                repository.addLog(vmId, LogLevel.ERROR, "Boot aborted (${blockers.size} blocking issue(s)). Resolve above items before launching.")
                releaseWakeLock()
                stopSelfSafely()
                return@launch
            }

            val vmDir = File(vm.diskPath).parentFile ?: filesDir
            // Optional real swtpm companion process for TPM 2.0
            var swtpmProc: Process? = null
            var swtpmSocketPath: String? = null
            if (vm.enableTpm2) {
                val swtpmBin = QemuEngine.findSwtpmBinary(this@VmForegroundService)
                if (swtpmBin != null) {
                    val tpmDir = File(vmDir, "tpm").apply { mkdirs() }
                    val sock = File(tpmDir, "swtpm.sock")
                    sock.delete()
                    runCatching {
                        val swtpmArgs = QemuEngine.buildSwtpmArgs(swtpmBin.absolutePath, tpmDir, sock)
                        val swtpmPb = ProcessBuilder(swtpmArgs).redirectErrorStream(true)
                        swtpmPb.environment().putAll(QemuEngine.buildProcessEnvironment(this@VmForegroundService))
                        val startedSwtpm = swtpmPb.start()
                        swtpmProc = startedSwtpm
                        repeat(20) {
                            if (sock.exists() || !startedSwtpm.isAlive) return@repeat
                            delay(100L)
                        }
                        if (sock.exists() && startedSwtpm.isAlive) {
                            swtpmSocketPath = sock.absolutePath
                            repository.addLog(vmId, LogLevel.INFO, "swtpm TPM 2.0 socket active at ${sock.name}.")
                        } else {
                            val errOut = runCatching {
                                if (!startedSwtpm.isAlive) startedSwtpm.inputStream.bufferedReader().readText().trim().take(300)
                                else "Socket timed out"
                            }.getOrDefault("Unavailable")
                            repository.addLog(vmId, LogLevel.WARN, "swtpm did not start cleanly ($errOut) — continuing without virtual TPM socket.")
                            runCatching { startedSwtpm.destroy() }
                            swtpmProc = null
                        }
                    }.onFailure { err ->
                        repository.addLog(vmId, LogLevel.WARN, "Failed to launch swtpm: ${err.localizedMessage}")
                    }
                }
            }

            val args = QemuEngine.buildCommandArgs(
                context = this@VmForegroundService,
                vm = vm,
                attachedIso = iso,
                attachedFirmware = fw,
                attachedDriverIso = driverIso,
                hardware = hw,
                swtpmSocketPath = swtpmSocketPath
            )
            repository.addLog(vmId, LogLevel.QEMU, "Exec: ${args.joinToString(" ")}")

            runCatching {
                val pb = ProcessBuilder(args)
                    .directory(vmDir)
                    .redirectErrorStream(true)
                val env = pb.environment()
                val envMap = QemuEngine.buildProcessEnvironment(this@VmForegroundService)
                env.putAll(envMap)
                repository.addLog(vmId, LogLevel.INFO, "Sandbox env ready (${envMap.keys.joinToString(", ")})")
                val process = pb.start()
                VmRuntimeHub.registerProcess(vmId, process, swtpmProc)
                repository.updateVm(
                    vm.copy(
                        state = VmState.RUNNING.name,
                        lastLaunchedAt = System.currentTimeMillis(),
                        lastErrorCode = null,
                        lastErrorMessage = null
                    )
                )
                updateNotification("Running: ${vm.name}", vmId, isPaused = false)
                repository.addLog(vmId, LogLevel.INFO, "QEMU process started (VNC 127.0.0.1:${vm.vncPort}, QMP ${QemuEngine.qmpPortForVm(vm)}).")

                val vnc = VncClient()
                VmRuntimeHub.setVncClient(vnc)
                serviceScope.launch { vnc.connectAndStream("127.0.0.1", vm.vncPort) }

                val storageMonitorJob = serviceScope.launch {
                    var warnedLow = false
                    var stoppedCritical = false
                    val diskFile = File(vm.diskPath)
                    while (process.isAlive) {
                        val freeBytes = runCatching { StatFs(filesDir.absolutePath).availableBytes }.getOrDefault(0L)
                        val freeGb = freeBytes / (1024f * 1024f * 1024f)
                        val qcow2Bytes = if (diskFile.exists()) diskFile.length() else 0L
                        val vmDirBytes = HostHardwareMonitor.directorySizeBytes(vmDir)
                        val isLow = freeGb < QemuEngine.CRITICAL_STORAGE_WARN_GB
                        val isCritical = freeGb < QemuEngine.CRITICAL_STORAGE_STOP_GB
                        VmRuntimeHub.updatePhysicalStorage(
                            vmId,
                            PhysicalStorageStatus(
                                qcow2PhysicalBytes = qcow2Bytes,
                                vmDirBytes = vmDirBytes,
                                freeStorageBytes = freeBytes,
                                freeStorageGb = freeGb,
                                isWarningLow = isLow,
                                isCriticallyLow = isCritical
                            )
                        )
                        if (isLow && !warnedLow) {
                            warnedLow = true
                            repository.addLog(
                                vmId,
                                LogLevel.WARN,
                                "[WARN_STORAGE_LOW] Free storage dropped to ${String.format(java.util.Locale.US, "%.2f", freeGb)} GB (sparse QCOW2 using ${HostHardwareMonitor.formatBytes(qcow2Bytes)}). Free space before hitting 1.0 GB limit."
                            )
                        }
                        if (isCritical && !stoppedCritical) {
                            stoppedCritical = true
                            repository.addLog(
                                vmId,
                                LogLevel.ERROR,
                                "[ERR_STORAGE_CRITICAL] Free storage dropped below 1.0 GB (${String.format(java.util.Locale.US, "%.2f", freeGb)} GB). Pausing VM to protect Android & QCOW2 integrity."
                            )
                            runCatching { QmpClient(port = QemuEngine.qmpPortForVm(vm)).pauseVm() }
                            repository.updateVmState(
                                vmId,
                                VmState.PAUSED,
                                "ERR_STORAGE_CRITICAL",
                                "Paused automatically: free Android storage below 1.0 GB."
                            )
                        }
                        delay(5000L)
                    }
                }

                val diagnosticLines = mutableListOf<String>()
                val allOutputTail = ArrayDeque<String>()
                var isLinkerFailure = false
                var sawRealGuestSerial = false
                BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        val safeLine = line ?: continue
                        if (safeLine.isNotBlank()) {
                            if (allOutputTail.size >= 8) allOutputTail.removeFirst()
                            allOutputTail.addLast(safeLine.take(300))
                            // Detect genuine guest firmware/OS serial output (never count linker/flag errors)
                            if (safeLine.contains("UEFI", ignoreCase = true) ||
                                safeLine.contains("BdsDxe", ignoreCase = true) ||
                                safeLine.contains("EDK", ignoreCase = true) ||
                                safeLine.contains("Windows", ignoreCase = true) ||
                                safeLine.contains("Booting", ignoreCase = true) ||
                                safeLine.contains("Shell>", ignoreCase = true)
                            ) {
                                sawRealGuestSerial = true
                                VmRuntimeHub.markGuestOutputVerified(vmId)
                            }
                        }
                        if (safeLine.contains("CANNOT LINK EXECUTABLE") ||
                            safeLine.contains("dlopen failed") ||
                            (safeLine.contains("library") && safeLine.contains("not found"))
                        ) {
                            isLinkerFailure = true
                            if (diagnosticLines.size < 4) diagnosticLines.add(safeLine.take(300))
                        } else if (safeLine.contains("not found", ignoreCase = true) ||
                            safeLine.contains("Permission denied", ignoreCase = true) ||
                            safeLine.contains("error", ignoreCase = true) ||
                            safeLine.contains("failed", ignoreCase = true) ||
                            safeLine.contains("invalid", ignoreCase = true) ||
                            safeLine.contains("qemu-system-aarch64:", ignoreCase = true)
                        ) {
                            if (diagnosticLines.size < 4) diagnosticLines.add(safeLine.take(300))
                        }
                        repository.addLog(vmId, LogLevel.QEMU, safeLine.take(500))
                    }
                }

                val exitCode = process.waitFor()
                storageMonitorJob.cancel()
                val vncFramesSeen = vnc.receivedFrameCount.value
                val verifiedGuestOutput = sawRealGuestSerial || vncFramesSeen > 0
                if (verifiedGuestOutput) {
                    VmRuntimeHub.markGuestOutputVerified(vmId)
                }
                VmRuntimeHub.recordExitCode(vmId, exitCode)
                val elapsed = VmRuntimeHub.consumeElapsedSeconds(vmId)
                VmRuntimeHub.removeProcess(vmId)
                vnc.disconnect()
                VmRuntimeHub.setVncClient(null)

                val latestVm = repository.getVmById(vmId)
                if (latestVm != null && elapsed > 0L) {
                    repository.updateVm(latestVm.copy(totalRunSeconds = latestVm.totalRunSeconds + elapsed))
                }

                if (exitCode == 0 && verifiedGuestOutput) {
                    repository.updateVmState(vmId, VmState.STOPPED, null, null)
                    repository.addLog(
                        vmId,
                        LogLevel.INFO,
                        "QEMU exited cleanly (code 0, session ${elapsed}s, guestOutput=VERIFIED, vncFrames=$vncFramesSeen)."
                    )
                } else if (exitCode == 0) {
                    val honestNote = "QEMU exited (code 0, ${elapsed}s), but NO guest UEFI/Windows output or VNC frames were received. Windows did NOT boot."
                    repository.updateVmState(vmId, VmState.STOPPED, "WARN_NO_GUEST_OUTPUT", honestNote)
                    repository.addLog(vmId, LogLevel.WARN, honestNote)
                } else {
                    val detail = when {
                        diagnosticLines.isNotEmpty() -> diagnosticLines.joinToString(" | ")
                        allOutputTail.isNotEmpty() -> allOutputTail.joinToString(" | ")
                        else -> "QEMU exited with code $exitCode with no stdout/stderr output. Run Diagnostics → Test Environment for isolated probe logs."
                    }.take(500)
                    val code = if (isLinkerFailure) "ERR_LINKER_FAILED" else "ERR_QEMU_EXIT_$exitCode"
                    repository.updateVmState(vmId, VmState.ERROR, code, detail)
                    repository.addLog(vmId, LogLevel.ERROR, "QEMU exited with code $exitCode [$code]: $detail (guestOutput=$verifiedGuestOutput, vncFrames=$vncFramesSeen)")
                }
            }.onFailure { err ->
                swtpmProc?.destroy()
                VmRuntimeHub.removeProcess(vmId)
                repository.updateVmState(vmId, VmState.ERROR, "ERR_EXEC_FAILED", err.localizedMessage ?: "ProcessBuilder failed.")
                repository.addLog(vmId, LogLevel.ERROR, "Failed to spawn QEMU: ${err.localizedMessage}")
            }

            releaseWakeLock()
            stopSelfSafely()
        }
    }

    private fun pauseVm(vmId: String) {
        serviceScope.launch {
            val vm = repository.getVmById(vmId) ?: return@launch
            val res = QmpClient(port = QemuEngine.qmpPortForVm(vm)).pauseVm()
            if (res.isSuccess) {
                repository.updateVmState(vmId, VmState.PAUSED)
                repository.addLog(vmId, LogLevel.QMP, "Paused via QMP (stop).")
                updateNotification("Paused: ${vm.name}", vmId, isPaused = true)
            } else {
                repository.addLog(vmId, LogLevel.WARN, "QMP pause failed: ${res.exceptionOrNull()?.message}")
            }
        }
    }

    private fun resumeVm(vmId: String) {
        serviceScope.launch {
            val vm = repository.getVmById(vmId) ?: return@launch
            val res = QmpClient(port = QemuEngine.qmpPortForVm(vm)).resumeVm()
            if (res.isSuccess) {
                repository.updateVmState(vmId, VmState.RUNNING)
                repository.addLog(vmId, LogLevel.QMP, "Resumed via QMP (cont).")
                updateNotification("Running: ${vm.name}", vmId, isPaused = false)
            } else {
                repository.addLog(vmId, LogLevel.WARN, "QMP resume failed: ${res.exceptionOrNull()?.message}")
            }
        }
    }

    private fun resetVm(vmId: String) {
        serviceScope.launch {
            val vm = repository.getVmById(vmId) ?: return@launch
            val res = QmpClient(port = QemuEngine.qmpPortForVm(vm)).resetVm()
            if (res.isSuccess) {
                repository.updateVmState(vmId, VmState.RUNNING)
                repository.addLog(vmId, LogLevel.QMP, "Warm reset sent via QMP (system_reset).")
            } else {
                repository.addLog(vmId, LogLevel.WARN, "QMP reset failed: ${res.exceptionOrNull()?.message}")
            }
        }
    }

    private fun shutdownVmGraceful(vmId: String) {
        serviceScope.launch {
            val vm = repository.getVmById(vmId) ?: return@launch
            repository.updateVmState(vmId, VmState.STOPPING)
            val res = QmpClient(port = QemuEngine.qmpPortForVm(vm)).acpiPowerDown()
            if (res.isSuccess) {
                repository.addLog(vmId, LogLevel.QMP, "ACPI power button sent via QMP (system_powerdown). Waiting for guest OS shutdown…")
            } else {
                repository.addLog(vmId, LogLevel.WARN, "QMP ACPI shutdown failed (${res.exceptionOrNull()?.message}). Use Force Stop if unresponsive.")
                if (VmRuntimeHub.getProcess(vmId)?.isAlive != true) {
                    repository.updateVmState(vmId, VmState.STOPPED)
                }
            }
        }
    }

    private fun stopVm(vmId: String) {
        serviceScope.launch {
            val vm = repository.getVmById(vmId) ?: return@launch
            repository.updateVmState(vmId, VmState.STOPPING)
            val qmp = QmpClient(port = QemuEngine.qmpPortForVm(vm))
            if (qmp.quitVm().isSuccess) {
                repository.addLog(vmId, LogLevel.QMP, "Force quit sent via QMP (quit).")
            }
            val proc = VmRuntimeHub.getProcess(vmId)
            if (proc != null) {
                delay(1200L)
                if (proc.isAlive) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) proc.destroyForcibly()
                    else proc.destroy()
                }
            }
            val elapsed = VmRuntimeHub.consumeElapsedSeconds(vmId)
            if (elapsed > 0L) {
                repository.updateVm(vm.copy(totalRunSeconds = vm.totalRunSeconds + elapsed, state = VmState.STOPPED.name))
            } else {
                repository.updateVmState(vmId, VmState.STOPPED)
            }
            VmRuntimeHub.removeProcess(vmId)
            VmRuntimeHub.activeVncClient.value?.disconnect()
            VmRuntimeHub.setVncClient(null)
            repository.addLog(vmId, LogLevel.INFO, "VM stopped.")
            releaseWakeLock()
            stopSelfSafely()
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AVREST::VmWakeLock").apply {
            acquire(60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    private fun stopSelfSafely() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.vm_service_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.vm_service_channel_desc)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    private fun updateNotification(title: String, vmId: String, isPaused: Boolean) {
        getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, buildNotification(title, vmId, isPaused))
    }

    private fun buildNotification(title: String, vmId: String, isPaused: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, VmForegroundService::class.java).apply {
                action = ACTION_STOP
                putExtra(EXTRA_VM_ID, vmId)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val toggleIntent = PendingIntent.getService(
            this, 2,
            Intent(this, VmForegroundService::class.java).apply {
                action = if (isPaused) ACTION_RESUME else ACTION_PAUSE
                putExtra(EXTRA_VM_ID, vmId)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.app_icon_fg)
            .setContentTitle(title)
            .setContentText("AVREST ARM64 QEMU Virtualization Engine")
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, if (isPaused) "Resume" else "Pause", toggleIntent)
            .addAction(0, "Stop", stopIntent)
            .build()
    }

    override fun onDestroy() {
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "avrest_vm_engine_channel"
        private const val NOTIFICATION_ID = 1101
        const val ACTION_START = "com.example.vm.START"
        const val ACTION_PAUSE = "com.example.vm.PAUSE"
        const val ACTION_RESUME = "com.example.vm.RESUME"
        const val ACTION_SHUTDOWN = "com.example.vm.SHUTDOWN"
        const val ACTION_STOP = "com.example.vm.STOP"
        const val ACTION_RESET = "com.example.vm.RESET"
        const val EXTRA_VM_ID = "extra_vm_id"

        fun dispatch(context: Context, action: String, vmId: String) {
            val intent = Intent(context, VmForegroundService::class.java).apply {
                this.action = action
                putExtra(EXTRA_VM_ID, vmId)
            }
            if (action == ACTION_START && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
