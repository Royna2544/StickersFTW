package com.royna.stickersftw.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface SyncDao {
    @Query("SELECT * FROM sync_packs")
    suspend fun getAll(): List<SyncPackEntity>

    @Query("SELECT * FROM sync_packs WHERE syncKey = :key")
    suspend fun get(key: String): SyncPackEntity?

    @Query("SELECT * FROM sync_packs WHERE packId = :packId LIMIT 1")
    suspend fun findByPack(packId: String): SyncPackEntity?

    @Upsert
    suspend fun upsert(row: SyncPackEntity)

    @Query("DELETE FROM sync_packs WHERE syncKey = :key")
    suspend fun delete(key: String)

    @Query("DELETE FROM sync_packs")
    suspend fun clear()

    /** Packs to download, in the order My Packs shows them. */
    @Query(
        "SELECT sync_packs.* FROM sync_packs JOIN packs ON packs.id = sync_packs.packId " +
            "WHERE pending IS NOT NULL ORDER BY packs.isPinned DESC, packs.updatedAtMillis DESC",
    )
    suspend fun getPending(): List<SyncPackEntity>

    @Query(
        "SELECT COUNT(*) FROM sync_packs JOIN packs ON packs.id = sync_packs.packId WHERE pending IS NOT NULL",
    )
    fun observePendingCount(): Flow<Int>

    @Query("SELECT * FROM sync_files WHERE path = :path")
    suspend fun getFile(path: String): SyncFileEntity?

    @Query("SELECT * FROM sync_files WHERE sha256 = :sha256")
    suspend fun findFiles(sha256: String): List<SyncFileEntity>

    @Query("SELECT path FROM sync_files")
    suspend fun getFilePaths(): List<String>

    @Upsert
    suspend fun upsertFile(file: SyncFileEntity)

    @Query("DELETE FROM sync_files WHERE path = :path")
    suspend fun deleteFile(path: String)
}
