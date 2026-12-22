package com.example.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface VmDao {
    @Query("SELECT * FROM virtual_machines ORDER BY COALESCE(lastLaunchedAt, createdAt) DESC")
    fun observeAllVms(): Flow<List<VmEntity>>

    @Query("SELECT * FROM virtual_machines WHERE id = :id LIMIT 1")
    fun observeVm(id: String): Flow<VmEntity?>

    @Query("SELECT * FROM virtual_machines WHERE id = :id LIMIT 1")
    suspend fun getVmById(id: String): VmEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertVm(vm: VmEntity)

    @Update
    suspend fun updateVm(vm: VmEntity)

    @Query("UPDATE virtual_machines SET state = :state, lastErrorCode = :errorCode, lastErrorMessage = :errorMessage WHERE id = :id")
    suspend fun updateVmState(id: String, state: String, errorCode: String?, errorMessage: String?)

    @Query("UPDATE virtual_machines SET state = 'STOPPED' WHERE state IN ('RUNNING', 'STARTING', 'PAUSED', 'STOPPING')")
    suspend fun resetTransientStates()

    @Query("DELETE FROM virtual_machines WHERE id = :id")
    suspend fun deleteVmById(id: String)

    // ISOs & Firmware
    @Query("SELECT * FROM iso_images ORDER BY importedAt DESC")
    fun observeAllImages(): Flow<List<IsoImageEntity>>

    @Query("SELECT * FROM iso_images WHERE id = :id LIMIT 1")
    suspend fun getImageById(id: String): IsoImageEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertImage(image: IsoImageEntity)

    @Query("DELETE FROM iso_images WHERE id = :id")
    suspend fun deleteImageById(id: String)

    // Logs
    @Query("SELECT * FROM vm_logs WHERE vmId = :vmId ORDER BY timestamp DESC LIMIT 250")
    fun observeLogsForVm(vmId: String): Flow<List<VmLogEntity>>

    @Query("SELECT * FROM vm_logs ORDER BY timestamp DESC LIMIT 120")
    fun observeRecentLogs(): Flow<List<VmLogEntity>>

    @Insert
    suspend fun insertLog(log: VmLogEntity)

    @Query("DELETE FROM vm_logs WHERE vmId = :vmId")
    suspend fun clearLogsForVm(vmId: String)

    @Query("DELETE FROM vm_logs")
    suspend fun clearAllLogs()

    // Snapshots
    @Query("SELECT * FROM vm_snapshots WHERE vmId = :vmId ORDER BY createdAt DESC")
    fun observeSnapshotsForVm(vmId: String): Flow<List<VmSnapshotEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSnapshot(snapshot: VmSnapshotEntity)

    @Query("DELETE FROM vm_snapshots WHERE id = :id")
    suspend fun deleteSnapshotById(id: String)
}
