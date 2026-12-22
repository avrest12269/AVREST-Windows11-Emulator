package com.example.data

import kotlinx.coroutines.flow.Flow

class VmRepository(private val dao: VmDao) {
    val allVms: Flow<List<VmEntity>> = dao.observeAllVms()
    val allImages: Flow<List<IsoImageEntity>> = dao.observeAllImages()
    val recentLogs: Flow<List<VmLogEntity>> = dao.observeRecentLogs()

    fun observeVm(id: String): Flow<VmEntity?> = dao.observeVm(id)
    fun observeLogsForVm(vmId: String): Flow<List<VmLogEntity>> = dao.observeLogsForVm(vmId)
    fun observeSnapshotsForVm(vmId: String): Flow<List<VmSnapshotEntity>> = dao.observeSnapshotsForVm(vmId)

    suspend fun getVmById(id: String): VmEntity? = dao.getVmById(id)
    suspend fun getImageById(id: String): IsoImageEntity? = dao.getImageById(id)

    suspend fun upsertVm(vm: VmEntity) = dao.upsertVm(vm)
    suspend fun updateVm(vm: VmEntity) = dao.updateVm(vm)

    suspend fun updateVmState(
        id: String,
        state: VmState,
        errorCode: String? = null,
        errorMessage: String? = null
    ) = dao.updateVmState(id, state.name, errorCode, errorMessage)

    suspend fun resetTransientStates() = dao.resetTransientStates()
    suspend fun deleteVmById(id: String) = dao.deleteVmById(id)

    suspend fun upsertImage(image: IsoImageEntity) = dao.upsertImage(image)
    suspend fun deleteImageById(id: String) = dao.deleteImageById(id)

    suspend fun addLog(vmId: String, level: LogLevel, message: String) {
        dao.insertLog(VmLogEntity(vmId = vmId, level = level.name, message = message))
    }

    suspend fun clearLogsForVm(vmId: String) = dao.clearLogsForVm(vmId)
    suspend fun clearAllLogs() = dao.clearAllLogs()

    suspend fun saveSnapshot(snapshot: VmSnapshotEntity) = dao.upsertSnapshot(snapshot)
    suspend fun deleteSnapshotById(id: String) = dao.deleteSnapshotById(id)
}
