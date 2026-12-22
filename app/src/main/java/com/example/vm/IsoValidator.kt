package com.example.vm

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import com.example.data.IsoImageEntity
import com.example.data.IsoKind
import java.io.File
import java.io.InputStream
import java.util.UUID

object IsoValidator {
    private const val ISO9660_OFFSET = 0x8001L // Sector 16 + 1 byte
    private const val UDF_OFFSET = 0x8801L     // Sector 17 + 1 byte

    fun stagedIsoDirectory(context: Context): File =
        File(context.filesDir, "isos").apply { mkdirs() }

    fun inspectSafDocument(
        context: Context,
        uri: Uri,
        hintKind: IsoKind? = null,
        hasPersistablePermission: Boolean = true
    ): IsoImageEntity {
        val resolver = context.contentResolver
        var displayName = uri.lastPathSegment?.substringAfterLast('/') ?: "unknown.iso"
        var sizeBytes = 0L

        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (nameIdx >= 0) cursor.getString(nameIdx)?.let { displayName = it }
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) sizeBytes = cursor.getLong(sizeIdx)
                    }
                }
        }

        // Fallback to statSize when OEM document provider omits OpenableColumns.SIZE
        if (sizeBytes <= 0L) {
            sizeBytes = runCatching {
                resolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    pfd.statSize.takeIf { it > 0L } ?: 0L
                } ?: 0L
            }.getOrDefault(0L)
        }

        val lowerName = displayName.lowercase()
        val isFirmwareExt = lowerName.endsWith(".fd") || lowerName.endsWith(".bin") ||
            lowerName.contains("aavmf") || lowerName.contains("qemu_efi")
        val resolvedKind = hintKind ?: when {
            isFirmwareExt -> IsoKind.UEFI_FIRMWARE
            lowerName.contains("virtio") -> IsoKind.VIRTIO_DRIVERS
            lowerName.contains("win11") || lowerName.contains("windows") || lowerName.contains("arm64") -> IsoKind.WINDOWS_11_ISO
            else -> IsoKind.OTHER_ISO
        }

        if (resolvedKind == IsoKind.UEFI_FIRMWARE) {
            val validSize = sizeBytes in (256L * 1024L)..(64L * 1024L * 1024L)
            return IsoImageEntity(
                id = UUID.randomUUID().toString(),
                displayName = displayName,
                uriString = uri.toString(),
                kind = resolvedKind.name,
                sizeBytes = sizeBytes,
                isHeaderValid = validSize,
                detectedFormat = "UEFI Firmware Image",
                volumeLabel = if (lowerName.contains("aavmf") || lowerName.contains("efi")) "AAVMF/OVMF" else "RAW FD",
                hasPersistablePermission = hasPersistablePermission,
                validationNote = when {
                    validSize && sizeBytes < Qcow2Creator.AAVMF_PFLASH_BYTES ->
                        "Valid firmware (${HostHardwareMonitor.formatBytes(sizeBytes)}). Auto-padded to 64 MiB for QEMU virt pflash."
                    validSize ->
                        "Valid 64 MiB ARM64 UEFI pflash firmware image."
                    sizeBytes > Qcow2Creator.AAVMF_PFLASH_BYTES ->
                        "File exceeds QEMU's 64 MiB pflash limit (${HostHardwareMonitor.formatBytes(sizeBytes)})."
                    else ->
                        "Expected a 256 KB – 64 MB ARM64 UEFI firmware image (e.g. QEMU_EFI.fd)."
                }
            )
        }

        var detectedFormat = "Unknown"
        var volumeLabel = ""
        var headerValid = false
        var validationNote = "Could not verify ISO-9660/UDF signature."

        runCatching {
            resolver.openInputStream(uri)?.use { stream ->
                val headerCheck = readIsoSignatures(stream)
                detectedFormat = headerCheck.format
                volumeLabel = headerCheck.volumeLabel
                headerValid = headerCheck.isValid

                val archHint = detectArchitectureHint(displayName, volumeLabel)
                val isLikelyTooSmallForWin11 = resolvedKind == IsoKind.WINDOWS_11_ISO &&
                    sizeBytes > 0L && sizeBytes < 3_000_000_000L

                validationNote = when {
                    !headerValid -> "Missing CD001 (ISO-9660) or BEA01/NSR (UDF) magic header. Verify file isn't corrupted or renamed."
                    archHint == "X64_WARNING" -> "Valid ISO, but filename/label suggests x64 (AMD64). Official Windows 11 ARM64 ISO is required."
                    isLikelyTooSmallForWin11 -> "Valid ISO header, but size (${HostHardwareMonitor.formatBytes(sizeBytes)}) is smaller than a typical Windows 11 ARM64 ISO (~4.5–6 GB)."
                    resolvedKind == IsoKind.WINDOWS_11_ISO && archHint == "ARM64" -> "Verified ARM64 bootable Windows ISO header (${HostHardwareMonitor.formatBytes(sizeBytes)}). Stage locally for QEMU POSIX access."
                    resolvedKind == IsoKind.WINDOWS_11_ISO -> "Valid bootable ISO header (${HostHardwareMonitor.formatBytes(sizeBytes)}) — verify it is ARM64 (not x64) and stage locally for QEMU."
                    else -> "Valid bootable optical image header ($detectedFormat)."
                }
            } ?: run {
                validationNote = "Unable to open input stream. Grant persistent document access again."
            }
        }.onFailure { err ->
            validationNote = "Read error: ${err.localizedMessage ?: "Permission denied"}"
        }

        return IsoImageEntity(
            id = UUID.randomUUID().toString(),
            displayName = displayName,
            uriString = uri.toString(),
            kind = resolvedKind.name,
            sizeBytes = sizeBytes,
            isHeaderValid = headerValid,
            detectedFormat = detectedFormat,
            volumeLabel = volumeLabel.ifBlank { "NO_LABEL" },
            hasPersistablePermission = hasPersistablePermission,
            validationNote = validationNote
        )
    }

    fun detectArchitectureHint(displayName: String, volumeLabel: String): String {
        val combined = "$displayName $volumeLabel".lowercase()
        return when {
            combined.contains("x64") || combined.contains("amd64") || combined.contains("x86_64") -> "X64_WARNING"
            combined.contains("arm64") || combined.contains("aarch64") || combined.contains("a64fre") -> "ARM64"
            else -> "UNKNOWN"
        }
    }

    /**
     * Stages a SAF ISO document into app-internal storage (filesDir/isos/<id>.iso) so
     * native QEMU (qemu-system-aarch64) can open it via a real POSIX path.
     * Always checks available StatFs storage before copying.
     */
    fun stageImageToInternalStorage(
        context: Context,
        image: IsoImageEntity,
        onProgress: (Float) -> Unit
    ): Result<File> = runCatching {
        val dir = stagedIsoDirectory(context)
        val statFs = StatFs(dir.absolutePath)
        val freeBytes = statFs.availableBytes
        val requiredBytes = image.sizeBytes + (128L * 1024L * 1024L) // 128 MB safety buffer
        if (image.sizeBytes > 0L && freeBytes < requiredBytes) {
            throw IllegalStateException(
                "Insufficient storage to stage ISO: needs ${HostHardwareMonitor.formatBytes(requiredBytes)} free, " +
                    "only ${HostHardwareMonitor.formatBytes(freeBytes)} available."
            )
        }

        val safeName = image.id.replace(Regex("[^a-zA-Z0-9_-]"), "_") + ".iso"
        val destFile = File(dir, safeName)
        val tempFile = File(dir, "$safeName.tmp")
        val uri = Uri.parse(image.uriString)
        val total = image.sizeBytes.coerceAtLeast(1L)
        var copied = 0L
        var lastReported = -1

        context.contentResolver.openInputStream(uri)?.use { input ->
            tempFile.outputStream().use { output ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    output.write(buf, 0, read)
                    copied += read
                    val pct = ((copied * 100L) / total).toInt().coerceIn(0, 100)
                    if (pct != lastReported) {
                        lastReported = pct
                        onProgress(pct / 100f)
                    }
                }
            }
        } ?: throw IllegalStateException("Cannot open SAF URI to stage ISO. Re-import the file.")

        if (destFile.exists()) destFile.delete()
        if (!tempFile.renameTo(destFile)) {
            tempFile.copyTo(destFile, overwrite = true)
            tempFile.delete()
        }
        onProgress(1f)
        destFile
    }

    fun deleteStagedFile(path: String?) {
        if (!path.isNullOrBlank()) {
            runCatching { File(path).delete() }
        }
    }

    internal data class SignatureResult(
        val isValid: Boolean,
        val format: String,
        val volumeLabel: String
    )

    internal fun readIsoSignatures(stream: InputStream): SignatureResult {
        skipFully(stream, ISO9660_OFFSET)
        val pvd = ByteArray(128)
        val readPvd = readFully(stream, pvd)
        if (readPvd < 6) {
            return SignatureResult(false, "Truncated (<32 KB)", "")
        }
        val isoSig = String(pvd, 0, 5, Charsets.US_ASCII)
        val isIso9660 = isoSig == "CD001"
        val volumeLabel = if (isIso9660 && readPvd >= 71) {
            String(pvd, 39, 32, Charsets.US_ASCII)
                .replace(Regex("[^\\x20-\\x7E]"), "")
                .trim()
        } else ""

        // Check UDF signature slightly ahead at 0x8801
        val alreadyRead = ISO9660_OFFSET + readPvd
        val toSkip = (UDF_OFFSET - alreadyRead).coerceAtLeast(0L)
        var isUdf = false
        if (toSkip > 0L) {
            skipFully(stream, toSkip)
            val udfBuf = ByteArray(8)
            val readUdf = readFully(stream, udfBuf)
            if (readUdf >= 5) {
                val udfSig = String(udfBuf, 0, 5, Charsets.US_ASCII)
                isUdf = udfSig == "BEA01" || udfSig == "NSR02" || udfSig == "NSR03" || udfSig == "CD001"
            }
        }

        val format = when {
            isIso9660 && isUdf -> "ISO-9660 + UDF Hybrid"
            isIso9660 -> "ISO-9660"
            isUdf -> "UDF Optical Image"
            else -> "Unrecognized Header"
        }
        return SignatureResult(isIso9660 || isUdf, format, volumeLabel)
    }

    private fun skipFully(stream: InputStream, bytes: Long) {
        var remaining = bytes
        val discard = ByteArray(4096)
        while (remaining > 0L) {
            val skipped = stream.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val r = stream.read(discard, 0, minOf(remaining, discard.size.toLong()).toInt())
                if (r <= 0) break
                remaining -= r
            }
        }
    }

    private fun readFully(stream: InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val n = stream.read(buffer, total, buffer.size - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    fun isUriStillAccessible(context: Context, uriString: String): Boolean {
        return runCatching {
            val uri = Uri.parse(uriString)
            context.contentResolver.openFileDescriptor(uri, "r")?.use { true } ?: false
        }.getOrDefault(false)
    }
}
