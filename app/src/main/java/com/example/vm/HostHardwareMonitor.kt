package com.example.vm

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.StatFs
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale

enum class KvmStatus(val label: String) {
    AVAILABLE("Hardware KVM Ready (/dev/kvm rw)"),
    PERMISSION_DENIED("KVM Present — Root/SELinux Blocked"),
    UNAVAILABLE("No /dev/kvm — TCG Software Emulation")
}

enum class ExecutionEnvironment(val label: String, val isPhysicalDevice: Boolean) {
    PHYSICAL_ANDROID_DEVICE("Real Physical Device", true),
    ANDROID_EMULATOR("Android Emulator (Not Physical Phone)", false),
    DEV_TEST_HOST("Development / Test Host (Not Physical Phone)", false)
}

enum class QemuHostCompatibility(val label: String) {
    COMPATIBLE_ARM64("Compatible (AArch64 ELF matches arm64-v8a)"),
    INCOMPATIBLE_DEV_HOST("Dev/Emulator ABI Mismatch (Install on ARM64 Phone)"),
    INCOMPATIBLE_PHYSICAL("Physical Device ABI Does Not Support arm64-v8a"),
    BINARY_MISSING("QEMU Binary Missing"),
    BINARY_INVALID_ELF("Invalid QEMU Binary ELF")
}

data class HostHardwareSnapshot(
    val primaryAbi: String,
    val isArm64: Boolean,
    val cpuCores: Int,
    val totalRamMb: Int,
    val availableRamMb: Int,
    val appHeapUsedMb: Int,
    val appCpuEstimatePercent: Int,
    val totalStorageGb: Float,
    val freeStorageGb: Float,
    val freeStorageBytes: Long,
    val vmStorageUsedMb: Long,
    val stagedIsoStorageMb: Long,
    val kvmStatus: KvmStatus,
    val qemuBinaryPath: String?,
    val swtpmBinaryPath: String?,
    val uefiFirmwarePath: String?,
    val batteryPercent: Int,
    val isCharging: Boolean,
    val isNetworkConnected: Boolean,
    val deviceModel: String,
    val androidVersion: String,
    val supportedAbis: List<String> = listOf(primaryAbi),
    val executionEnvironment: ExecutionEnvironment = ExecutionEnvironment.DEV_TEST_HOST,
    val qemuElfMachine: Int? = null,
    val qemuHostCompatibility: QemuHostCompatibility = when {
        qemuBinaryPath == null -> QemuHostCompatibility.BINARY_MISSING
        isArm64 -> QemuHostCompatibility.COMPATIBLE_ARM64
        executionEnvironment.isPhysicalDevice -> QemuHostCompatibility.INCOMPATIBLE_PHYSICAL
        else -> QemuHostCompatibility.INCOMPATIBLE_DEV_HOST
    }
) {
    val usedRamMb: Int get() = (totalRamMb - availableRamMb).coerceAtLeast(0)
    val ramUsageFraction: Float
        get() = if (totalRamMb > 0) (usedRamMb.toFloat() / totalRamMb.toFloat()).coerceIn(0f, 1f) else 0f
    val usedStorageGb: Float get() = (totalStorageGb - freeStorageGb).coerceAtLeast(0f)
    val storageUsageFraction: Float
        get() = if (totalStorageGb > 0f) (usedStorageGb / totalStorageGb).coerceIn(0f, 1f) else 0f
    val safeMaxVmRamMb: Int
        get() = ((totalRamMb * 0.60f).toInt() / 512) * 512
    val maxSafeFreeRamMb: Int
        get() = ((availableRamMb * 0.72f).toInt() / 256) * 256
    val recommendedVmRamMb: Int
        get() = if (maxSafeFreeRamMb >= 1024) 1024 else maxSafeFreeRamMb.coerceAtLeast(512)
}

object HostHardwareMonitor {

    fun detectExecutionEnvironment(
        fingerprint: String = Build.FINGERPRINT.orEmpty(),
        model: String = Build.MODEL.orEmpty(),
        manufacturer: String = Build.MANUFACTURER.orEmpty(),
        product: String = Build.PRODUCT.orEmpty(),
        hardware: String = Build.HARDWARE.orEmpty()
    ): ExecutionEnvironment {
        val fp = fingerprint.lowercase(Locale.US)
        val mdl = model.lowercase(Locale.US)
        val mfg = manufacturer.lowercase(Locale.US)
        val prod = product.lowercase(Locale.US)
        val hw = hardware.lowercase(Locale.US)

        if (fp.contains("robolectric") || mdl == "unknown") {
            return ExecutionEnvironment.DEV_TEST_HOST
        }
        val isEmulator = fp.startsWith("generic") ||
            fp.startsWith("unknown") ||
            mdl.contains("emulator") ||
            mdl.contains("android sdk built for") ||
            mdl.contains("google_sdk") ||
            mdl.contains("sdk_gphone") ||
            mfg.contains("genymotion") ||
            hw.contains("goldfish") ||
            hw.contains("ranchu") ||
            hw.contains("cutf") ||
            prod.contains("sdk_gphone") ||
            prod.contains("emulator") ||
            prod.contains("vbox86") ||
            prod.startsWith("sdk_")
        return if (isEmulator) ExecutionEnvironment.ANDROID_EMULATOR
        else ExecutionEnvironment.PHYSICAL_ANDROID_DEVICE
    }

    fun readElfMachine(file: File): Int? = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            val hdr = ByteArray(20)
            raf.readFully(hdr)
            if (hdr[0] != 0x7F.toByte() || hdr[1] != 'E'.code.toByte() || hdr[2] != 'L'.code.toByte() || hdr[3] != 'F'.code.toByte()) {
                return@runCatching null
            }
            (hdr[18].toInt() and 0xFF) or ((hdr[19].toInt() and 0xFF) shl 8)
        }
    }.getOrNull()

    fun evaluateQemuCompatibility(
        qemuBinary: File?,
        qemuElfMachine: Int?,
        isArm64Host: Boolean,
        environment: ExecutionEnvironment
    ): QemuHostCompatibility = when {
        qemuBinary == null -> QemuHostCompatibility.BINARY_MISSING
        qemuElfMachine != 183 -> QemuHostCompatibility.BINARY_INVALID_ELF
        isArm64Host -> QemuHostCompatibility.COMPATIBLE_ARM64
        environment.isPhysicalDevice -> QemuHostCompatibility.INCOMPATIBLE_PHYSICAL
        else -> QemuHostCompatibility.INCOMPATIBLE_DEV_HOST
    }

    fun sample(context: Context): HostHardwareSnapshot {
        val supportedAbis = (Build.SUPPORTED_ABIS ?: emptyArray()).toList().ifEmpty { listOf("unknown") }
        val primaryAbi = supportedAbis.firstOrNull() ?: "unknown"
        val isArm64 = supportedAbis.any { it.equals("arm64-v8a", ignoreCase = true) }
        val executionEnv = detectExecutionEnvironment()
        val cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)

        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        val totalRamMb = (memInfo.totalMem / (1024L * 1024L)).toInt().coerceAtLeast(512)
        val availRamMb = (memInfo.availMem / (1024L * 1024L)).toInt().coerceAtLeast(0)

        val runtime = Runtime.getRuntime()
        val appHeapUsedMb = ((runtime.totalMemory() - runtime.freeMemory()) / (1024L * 1024L)).toInt()

        val statFs = runCatching { StatFs(context.filesDir.absolutePath) }.getOrNull()
        val totalStorageBytes = statFs?.totalBytes ?: 0L
        val freeStorageBytes = statFs?.availableBytes ?: 0L
        val totalStorageGb = totalStorageBytes / (1024f * 1024f * 1024f)
        val freeStorageGb = freeStorageBytes / (1024f * 1024f * 1024f)

        val vmDir = File(context.filesDir, "vms")
        val vmStorageUsedBytes = directorySizeBytes(vmDir)
        val stagedIsoBytes = directorySizeBytes(File(context.filesDir, "isos"))

        val kvmStatus = probeKvm()
        val qemuBinary = QemuEngine.findQemuBinary(context)
        val qemuElf = qemuBinary?.let { readElfMachine(it) }
        val qemuCompat = evaluateQemuCompatibility(qemuBinary, qemuElf, isArm64, executionEnv)
        val swtpmBinary = QemuEngine.findSwtpmBinary(context)
        val uefiFirmware = QemuEngine.findUefiFirmware(context)

        val batteryIntent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val batteryPercent = if (level >= 0 && scale > 0) (level * 100) / scale else 100
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val activeNetwork = cm?.activeNetwork
        val caps = activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val isConnected = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

        val appCpuEstimate = estimateHostLoadPercent(availRamMb, totalRamMb)

        return HostHardwareSnapshot(
            primaryAbi = primaryAbi,
            isArm64 = isArm64,
            cpuCores = cpuCores,
            totalRamMb = totalRamMb,
            availableRamMb = availRamMb,
            appHeapUsedMb = appHeapUsedMb,
            appCpuEstimatePercent = appCpuEstimate,
            totalStorageGb = totalStorageGb,
            freeStorageGb = freeStorageGb,
            freeStorageBytes = freeStorageBytes,
            vmStorageUsedMb = vmStorageUsedBytes / (1024L * 1024L),
            stagedIsoStorageMb = stagedIsoBytes / (1024L * 1024L),
            kvmStatus = kvmStatus,
            qemuBinaryPath = qemuBinary?.absolutePath,
            swtpmBinaryPath = swtpmBinary?.absolutePath,
            uefiFirmwarePath = uefiFirmware?.absolutePath,
            batteryPercent = batteryPercent,
            isCharging = isCharging,
            isNetworkConnected = isConnected,
            deviceModel = "${Build.MANUFACTURER.replaceFirstChar { it.titlecase(Locale.getDefault()) }} ${Build.MODEL}",
            androidVersion = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            supportedAbis = supportedAbis,
            executionEnvironment = executionEnv,
            qemuElfMachine = qemuElf,
            qemuHostCompatibility = qemuCompat
        )
    }

    private fun estimateHostLoadPercent(availRamMb: Int, totalRamMb: Int): Int {
        val loadFromProc = runCatching {
            val line = File("/proc/loadavg").bufferedReader().use { it.readLine() }
            val load1 = line?.split(" ")?.firstOrNull()?.toFloatOrNull()
            val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
            load1?.let { ((it / cores) * 100f).toInt().coerceIn(1, 100) }
        }.getOrNull()
        if (loadFromProc != null) return loadFromProc
        return ((1f - (availRamMb.toFloat() / totalRamMb.coerceAtLeast(1).toFloat())) * 100f)
            .toInt()
            .coerceIn(1, 100)
    }

    fun probeKvm(): KvmStatus {
        val kvm = File("/dev/kvm")
        if (!kvm.exists()) return KvmStatus.UNAVAILABLE
        return if (kvm.canRead() && kvm.canWrite()) KvmStatus.AVAILABLE
        else KvmStatus.PERMISSION_DENIED
    }

    fun directorySizeBytes(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        return file.listFiles()?.sumOf { directorySizeBytes(it) } ?: 0L
    }

    fun formatBytes(bytes: Long): String {
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
            bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
            bytes >= kb -> String.format(Locale.US, "%.1f KB", bytes / kb)
            else -> "$bytes B"
        }
    }
}
