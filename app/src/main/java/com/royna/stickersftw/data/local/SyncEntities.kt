package com.royna.stickersftw.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** What this device and the user's cloud copy last agreed on for one pack.
 *
 * Deliberately not tied to the packs table by a foreign key: a row whose pack
 * is gone is how a deletion made here is noticed. */
@Entity(tableName = "sync_packs", indices = [Index("packId")])
data class SyncPackEntity(
    /** The same on every device, unlike a downloaded pack's id. */
    @PrimaryKey val syncKey: String,
    /** The pack on this device, or null when it is not here. */
    val packId: String?,
    val remoteRev: String? = null,
    val localContent: String? = null,
    val localSettings: String? = null,
    val remoteContent: String? = null,
    val remoteSettings: String? = null,
    /** Files the current record needs, as space-separated hashes. */
    val remoteBlobs: String = "",
    /** Records known to be replaced, newest first. A listing can lag behind,
     * and one of these must not be mistaken for a new edit. */
    val replacedRevs: String = "",
    /** Removed here before it had downloaded; see SyncBase. */
    val hidden: Boolean = false,
    /** The record of a Telegram pack this device still has to download. */
    val pending: String? = null,
)

/** Remembers a file's hash, so an unchanged library is not read in full on
 * every sync. */
@Entity(tableName = "sync_files", indices = [Index("sha256")])
data class SyncFileEntity(
    @PrimaryKey val path: String,
    val size: Long,
    val modifiedAtMillis: Long,
    val sha256: String,
)
