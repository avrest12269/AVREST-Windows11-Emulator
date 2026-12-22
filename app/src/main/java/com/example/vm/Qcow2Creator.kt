package com.example.vm

import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class Qcow2Info(
    val exists: Boolean,
    val isValidMagic: Boolean,
    val version: Int,
    val virtualSizeBytes: Long,
    val physicalSizeBytes: Long,
    val clusterSizeBytes: Int
)

enum class DiskStorageCheck {
    OK,
    EXCEEDS_FREE_SPACE_WARNING,
    INSUFFICIENT_FOR_METADATA
}

/**
 * Creates and validates sparse QCOW2 v3 disk images (big-endian header) compatible
 * with QEMU ARM64 (qemu-system-aarch64 / qemu-img), plus exact 64 MiB AAVMF pflash sizing.
 */
object Qcow2Creator {
    private val QCOW2_MAGIC = byteArrayOf('Q'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 0xFB.toByte())
    private const val CLUSTER_BITS = 16 // 64 KiB clusters
    private const val HEADER_LENGTH = 104 // Standard QCOW2 v3 header size
    const val AAVMF_PFLASH_BYTES = 64L * 1024L * 1024L // Exactly 64 MiB required by QEMU virt pflash
    private const val MIN_METADATA_BYTES = 96L * 1024L * 1024L // 64 MB efivars + header + safety buffer

    fun checkStorageForDisk(freeStorageBytes: Long, requestedDiskGb: Int): DiskStorageCheck {
        if (freeStorageBytes < MIN_METADATA_BYTES) return DiskStorageCheck.INSUFFICIENT_FOR_METADATA
        val requestedBytes = requestedDiskGb.toLong() * 1024L * 1024L * 1024L
        return if (requestedBytes > freeStorageBytes) {
            DiskStorageCheck.EXCEEDS_FREE_SPACE_WARNING
        } else {
            DiskStorageCheck.OK
        }
    }

    fun createSparseDisk(targetFile: File, sizeGb: Int): Result<Qcow2Info> = runCatching {
        require(sizeGb in 1..2048) { "Virtual disk size must be between 1 GB and 2048 GB." }
        targetFile.parentFile?.mkdirs()
        val virtualBytes = sizeGb.toLong() * 1024L * 1024L * 1024L
        val clusterSize = 1 shl CLUSTER_BITS // 65536
        val l2Entries = clusterSize / 8 // 8192
        val l1Size = ((virtualBytes + (l2Entries.toLong() * clusterSize) - 1L) /
            (l2Entries.toLong() * clusterSize)).toInt().coerceAtLeast(1)

        // Ensure enough clusters if L1 table exceeds 1 cluster (for huge disks)
        val l1Clusters = ((l1Size.toLong() * 8L + clusterSize - 1L) / clusterSize).toInt().coerceAtLeast(1)
        val refcountTableOffset = clusterSize.toLong()
        val refcountBlockOffset = clusterSize.toLong() * 2L
        val l1TableOffset = clusterSize.toLong() * 3L
        val totalClusters = 3 + l1Clusters
        val totalHeaderFileSize = clusterSize.toLong() * totalClusters.toLong()

        val header = ByteBuffer.allocate(HEADER_LENGTH).order(ByteOrder.BIG_ENDIAN).apply {
            put(QCOW2_MAGIC)              // 0..3 magic
            putInt(3)                     // 4..7 version = 3
            putLong(0L)                   // 8..15 backing_file_offset
            putInt(0)                     // 16..19 backing_file_size
            putInt(CLUSTER_BITS)          // 20..23 cluster_bits
            putLong(virtualBytes)         // 24..31 virtual size in bytes
            putInt(0)                     // 32..35 crypt_method = none
            putInt(l1Size)                // 36..39 l1_size
            putLong(l1TableOffset)        // 40..47 l1_table_offset
            putLong(refcountTableOffset)  // 48..55 refcount_table_offset
            putInt(1)                     // 56..59 refcount_table_clusters
            putInt(0)                     // 60..63 nb_snapshots
            putLong(0L)                   // 64..71 snapshots_offset
            putLong(0L)                   // 72..79 incompatible_features
            putLong(0L)                   // 80..87 compatible_features
            putLong(0L)                   // 88..95 autoclear_features
            putInt(4)                     // 96..99 refcount_order (16-bit entries)
            putInt(HEADER_LENGTH)         // 100..103 header_length
        }

        RandomAccessFile(targetFile, "rw").use { raf ->
            raf.setLength(totalHeaderFileSize)
            raf.seek(0L)
            raf.write(header.array())
            // Reference count table entry[0] -> refcountBlockOffset
            raf.seek(refcountTableOffset)
            raf.writeLong(refcountBlockOffset)
            // Mark header, reftable, refblock, and l1 table clusters as refcount=1
            raf.seek(refcountBlockOffset)
            repeat(totalClusters) { raf.writeShort(1) }
        }

        inspect(targetFile)
    }

    fun inspect(file: File): Qcow2Info {
        if (!file.exists() || file.length() < HEADER_LENGTH) {
            return Qcow2Info(false, false, 0, 0L, if (file.exists()) file.length() else 0L, 0)
        }
        return runCatching {
            val bytes = ByteArray(HEADER_LENGTH)
            RandomAccessFile(file, "r").use { raf ->
                raf.readFully(bytes)
            }
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            val magic = ByteArray(4)
            buf.get(magic)
            val validMagic = magic.contentEquals(QCOW2_MAGIC)
            val version = buf.int
            buf.position(20)
            val clusterBits = buf.int
            val virtualSize = buf.long
            Qcow2Info(
                exists = true,
                isValidMagic = validMagic && version in 2..3 && virtualSize > 0L,
                version = version,
                virtualSizeBytes = virtualSize,
                physicalSizeBytes = file.length(),
                clusterSizeBytes = if (clusterBits in 9..21) 1 shl clusterBits else 0
            )
        }.getOrElse {
            Qcow2Info(true, false, 0, 0L, file.length(), 0)
        }
    }

    /**
     * Copies an ARM64 UEFI firmware image (e.g., 2–3 MB QEMU_EFI.fd) into an exact 64 MiB
     * zero-padded file required by QEMU `-machine virt` `if=pflash`.
     */
    fun padFirmwareToPflash64Mb(input: InputStream, destFile: File): Result<File> = runCatching {
        destFile.parentFile?.mkdirs()
        val tempFile = File(destFile.parentFile, "${destFile.name}.tmp")
        val buf = ByteArray(64 * 1024)
        var written = 0L
        tempFile.outputStream().use { out ->
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                val allowed = minOf(read.toLong(), AAVMF_PFLASH_BYTES - written).toInt()
                if (allowed <= 0) {
                    throw IllegalArgumentException("UEFI firmware exceeds 64 MiB pflash limit.")
                }
                out.write(buf, 0, allowed)
                written += allowed
            }
        }
        if (written < 256_000L) {
            tempFile.delete()
            throw IllegalArgumentException("UEFI firmware file is too small ($written bytes).")
        }
        RandomAccessFile(tempFile, "rw").use { raf ->
            raf.setLength(AAVMF_PFLASH_BYTES)
        }
        if (destFile.exists()) destFile.delete()
        if (!tempFile.renameTo(destFile)) {
            tempFile.copyTo(destFile, overwrite = true)
            tempFile.delete()
        }
        destFile
    }

    fun isPflash64MbValid(file: File): Boolean =
        file.exists() && file.length() == AAVMF_PFLASH_BYTES

    fun ensureEfiVarsFile(targetFile: File): Boolean {
        return runCatching {
            if (!targetFile.exists() || targetFile.length() != AAVMF_PFLASH_BYTES) {
                targetFile.parentFile?.mkdirs()
                RandomAccessFile(targetFile, "rw").use { raf ->
                    raf.setLength(AAVMF_PFLASH_BYTES)
                }
            }
            true
        }.getOrDefault(false)
    }
}
