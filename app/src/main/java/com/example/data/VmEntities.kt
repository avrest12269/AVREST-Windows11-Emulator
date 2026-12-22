package com.example.data

import androidx.room.Entity
import androidx.room.PrimaryKey

enum class VmState(val label: String) {
    STOPPED("Stopped"),
    STARTING("Starting"),
    RUNNING("Running"),
    PAUSED("Paused"),
    STOPPING("Stopping"),
    ERROR("Error")
}

enum class BootOrder(val label: String) {
    ISO_FIRST("Installer ISO First"),
    DISK_FIRST("Virtual Disk First"),
    UEFI_SHELL("UEFI Boot Menu")
}

enum class DiskBus(val label: String, val qemuIf: String) {
    VIRTIO("VirtIO Block (Fast)", "virtio"),
    NVME("NVMe (Windows Native)", "none")
}

enum class NetworkMode(val label: String) {
    USER_NAT("User NAT (SLIRP)"),
    OFFLINE("Disabled (Offline)")
}

enum class AudioBackend(val label: String, val subtitle: String) {
    NONE("Disabled", "No virtual sound card (lowest CPU overhead)"),
    INTEL_HDA("Intel HD Audio", "Broad Windows 11 driver compatibility (null backend unless AAudio compiled)"),
    VIRTIO_SOUND("VirtIO Sound", "Modern low-overhead virtual audio device")
}

enum class DisplayResolution(val label: String, val width: Int, val height: Int) {
    HD_720P("1280 × 720 (Fastest)", 1280, 720),
    HD_PLUS("1600 × 900 (Balanced)", 1600, 900),
    FHD_1080P("1920 × 1080 (Sharp)", 1920, 1080)
}

enum class IsoKind(val label: String) {
    WINDOWS_11_ISO("Windows 11 ARM64 ISO"),
    VIRTIO_DRIVERS("VirtIO Drivers ISO"),
    UEFI_FIRMWARE("UEFI Firmware (.fd)"),
    OTHER_ISO("Bootable Image")
}

enum class LogLevel {
    INFO, WARN, ERROR, QEMU, QMP
}

@Entity(tableName = "virtual_machines")
data class VmEntity(
    @PrimaryKey val id: String,
    val name: String,
    val osLabel: String = "Windows 11 ARM64",
    val cpuCores: Int = 2,
    val ramMb: Int = 1024,
    val diskSizeGb: Int = 64,
    val diskPath: String,
    val efiVarsPath: String,
    val diskBus: String = DiskBus.VIRTIO.name,
    val bootOrder: String = BootOrder.ISO_FIRST.name,
    val networkMode: String = NetworkMode.USER_NAT.name,
    val audioBackend: String = AudioBackend.INTEL_HDA.name,
    val displayResolution: String = DisplayResolution.HD_720P.name,
    val enableTpm2: Boolean = true,
    val enableSecureBoot: Boolean = true,
    val useKvmIfAvailable: Boolean = true,
    val vncPort: Int = 5901,
    val attachedIsoId: String? = null,
    val attachedFirmwareId: String? = null,
    val attachedDriverIsoId: String? = null,
    val extraQemuArgs: String = "",
    val state: String = VmState.STOPPED.name,
    val lastErrorCode: String? = null,
    val lastErrorMessage: String? = null,
    val totalRunSeconds: Long = 0L,
    val createdAt: Long = System.currentTimeMillis(),
    val lastLaunchedAt: Long? = null
)

@Entity(tableName = "iso_images")
data class IsoImageEntity(
    @PrimaryKey val id: String,
    val displayName: String,
    val uriString: String,
    val kind: String = IsoKind.WINDOWS_11_ISO.name,
    val sizeBytes: Long,
    val isHeaderValid: Boolean,
    val detectedFormat: String,
    val volumeLabel: String,
    val validationNote: String,
    val stagedLocalPath: String? = null,
    val hasPersistablePermission: Boolean = true,
    val importedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "vm_logs")
data class VmLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val vmId: String,
    val level: String,
    val message: String,
    val timestamp: Long = System.currentTimeMillis()
)

@Entity(tableName = "vm_snapshots")
data class VmSnapshotEntity(
    @PrimaryKey val id: String,
    val vmId: String,
    val label: String,
    val notes: String,
    val ramMb: Int,
    val cpuCores: Int,
    val diskSizeGb: Int,
    val createdAt: Long = System.currentTimeMillis()
)

data class PreflightIssue(
    val code: String,
    val title: String,
    val detail: String,
    val remediation: String,
    val isBlocker: Boolean
)

data class ChatMessage(
    val id: String,
    val isUser: Boolean,
    val text: String,
    val timestamp: Long = System.currentTimeMillis(),
    val recommendedProfile: RecommendedVmProfile? = null
)

data class RecommendedVmProfile(
    val name: String,
    val cpuCores: Int,
    val ramMb: Int,
    val diskSizeGb: Int,
    val resolution: DisplayResolution,
    val diskBus: DiskBus,
    val rationale: String
)
