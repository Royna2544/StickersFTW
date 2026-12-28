package com.royna.stickersftw.sync

import com.royna.stickersftw.data.local.SyncPackEntity
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Another device deleted the cloud copy. This one must stop, or it would put
 * everything back. */
internal class TurnedOffElsewhereException : Exception()

/** What one run did. */
data class SyncReport(
    val saved: Int = 0,
    val received: Int = 0,
    /** Left for the next run: being edited, or half uploaded elsewhere. */
    val skipped: Int = 0,
    /** Saved by a newer version of the app. */
    val needsNewerApp: Int = 0,
    val storageFull: Boolean = false,
    val cloudBytes: Long = 0L,
)

/** Brings this device's packs and the cloud copy together, once.
 *
 * There is no server deciding who is right. Each device compares three things
 * for every pack: what it has, what the cloud has, and what the two last
 * agreed on. See [SyncRules] for the decisions and [PackManifest] for why two
 * devices saving at the same moment cannot overwrite each other. */
internal class PackSyncEngine(
    private val cloud: CloudStore,
    private val store: SyncPackStore,
    /** Whether an import or edit is running on a pack right now. */
    private val isBusy: (packId: String) -> Boolean,
    private val conflictTitle: (String) -> String = { "$it (conflict copy)" },
) {
    private class Record(val file: CloudFile, val rev: String)

    /** The cloud folder, kept in step with what this run does to it. */
    private class Folder(listing: CloudListing) {
        val serverTimeMillis = listing.serverTimeMillis

        /** One per revision, by pack. */
        val records: MutableMap<String, List<Record>> = mutableMapOf()

        /** Further copies of the same record, which an upload leaves when its
         * answer is lost and it is sent again. */
        val repeatedRecords = mutableListOf<CloudFile>()
        val blobs: MutableMap<String, CloudFile> = mutableMapOf()
        val duplicates = mutableListOf<CloudFile>()
        val turnedOff = listing.files.filter { it.name == CloudNames.TURNED_OFF }
        val bytes = listing.files.sumOf { it.size }

        init {
            // Every device must keep the same copy of a repeated file, or two
            // of them tidying at once could delete them all.
            val files = listing.files.sortedWith(compareBy({ it.createdAtMillis }, { it.id }))
            files.forEach { file ->
                val name = CloudNames.parseManifest(file.name) ?: return@forEach
                val known = records[name.key].orEmpty()
                if (known.any { it.rev == name.rev }) {
                    repeatedRecords += file
                } else {
                    records[name.key] = known + Record(file, name.rev)
                }
            }
            files.forEach { file ->
                val hash = CloudNames.parseBlob(file.name) ?: return@forEach
                if (blobs.putIfAbsent(hash, file) != null) duplicates += file
            }
        }
    }

    /** The one record that counts for a pack. The manifest is only read when
     * this device has not seen it before. */
    private class Current(val state: RemoteState, val manifest: PackManifest?)

    private class Run(
        val folder: Folder,
        val entries: MutableMap<String, SyncPackStore.Entry>,
        val queue: ArrayDeque<String>,
    ) {
        var saved = 0
        var received = 0
        var skipped = 0
        var needsNewerApp = 0
        var storageFull = false
    }

    suspend fun run(): SyncReport {
        val folder = Folder(cloud.list())
        if (folder.turnedOff.isNotEmpty()) throw TurnedOffElsewhereException()
        folder.repeatedRecords.inParallel { tidy { cloud.delete(it) } }
        store.dropMissingFiles()
        store.retryFailedDownloads()
        val entries = store.entries().associateByTo(mutableMapOf()) { it.key }
        val keys = LinkedHashSet<String>().apply {
            addAll(folder.records.keys)
            addAll(entries.keys)
            addAll(store.rows().map { it.syncKey })
        }
        val run = Run(folder, entries, ArrayDeque(keys))
        while (run.queue.isNotEmpty()) {
            val key = run.queue.removeFirst()
            try {
                run.syncPack(key)
            } catch (_: PackChangedException) {
                run.skipped++
            } catch (_: DamagedBlobException) {
                run.skipped++
            } catch (_: CloudException.Missing) {
                // Another device is saving this pack at this very moment.
                run.skipped++
            } catch (_: NewerFormatException) {
                run.needsNewerApp++
            } catch (_: CloudException.StorageFull) {
                // Packs can still arrive.
                run.storageFull = true
            }
        }
        if (run.skipped == 0 && run.needsNewerApp == 0 && !run.storageFull) run.cleanUp()
        return SyncReport(run.saved, run.received, run.skipped, run.needsNewerApp, run.storageFull, folder.bytes)
    }

    /** Empties the cloud folder and tells the other devices to stop. */
    suspend fun deleteCloudCopy() {
        cloud.upload(CloudNames.TURNED_OFF, "{}".toByteArray(), PackManifest.MIME_TYPE)
        cloud.list().files.filter { it.name != CloudNames.TURNED_OFF }.inParallel { cloud.delete(it) }
    }

    /** Turning sync on again overrules an earlier [deleteCloudCopy]. */
    suspend fun clearTurnedOff() {
        cloud.list().files.filter { it.name == CloudNames.TURNED_OFF }.forEach { cloud.delete(it) }
    }

    // ---- One pack -----------------------------------------------------------

    private suspend fun Run.syncPack(key: String) {
        val entry = entries[key]
        if (entry != null && isBusy(entry.packId)) throw PackChangedException()
        val row = store.row(key)
        if (row?.pending != null) {
            if (continueWaiting(key, row)) return
        } else if (entry != null && entry.content == null) {
            // Unfinished here, so there is nothing to compare yet.
            return
        }
        val base = store.row(key)
        val local = entry?.content
        val current = current(key, base, local)
        val agreed = base?.let {
            SyncBase(
                wasHere = it.packId != null && (entry == null || it.packId == entry.packId),
                remoteRev = it.remoteRev,
                localContent = it.localContent,
                localSettings = decodeSettings(it.localSettings),
                remoteContent = it.remoteContent,
                remoteSettings = decodeSettings(it.remoteSettings),
                hidden = it.hidden,
            )
        }
        when (val step = SyncRules.decide(agreed, local?.state, current?.state)) {
            SyncStep.Nothing -> repair(base, local)
            SyncStep.Forget -> store.forget(key)
            SyncStep.Remember -> store.save(
                noted(key, base, checkNotNull(current)).copy(
                    packId = null,
                    localContent = null,
                    localSettings = null,
                    hidden = base?.hidden == true && !current.state.deleted,
                ),
            )
            SyncStep.SaveToCloud -> save(key, checkNotNull(local))
            SyncStep.DeleteFromCloud -> saveDeletion(key)
            SyncStep.DeleteHere -> {
                store.deletePack(
                    checkNotNull(local),
                    noted(key, base, checkNotNull(current)).copy(packId = null, localContent = null, localSettings = null),
                )
                received++
            }
            is SyncStep.ApplySettings -> {
                checkNotNull(local)
                store.applySettings(local, step.settings)
                if (step.save) {
                    save(key, reread(local.pack.id))
                } else {
                    val noted = noted(key, base, checkNotNull(current)).copy(
                        packId = local.pack.id,
                        localContent = local.state.content,
                        localSettings = step.settings.encode(),
                    )
                    store.save(noted)
                    repair(noted, local)
                }
            }
            is SyncStep.TakeFromCloud -> {
                take(key, base, local, checkNotNull(current), step.settings)
                received++
                if (step.saveSettings) saveIfHere(key)
            }
            is SyncStep.Reconcile -> {
                reconcile(key, base, checkNotNull(local), checkNotNull(current), step.settings)
                received++
            }
        }
    }

    /** Handles a Telegram pack that is still to be downloaded.
     * @return false when it no longer is, and the ordinary rules apply. */
    private suspend fun Run.continueWaiting(key: String, row: SyncPackEntity): Boolean {
        val packId = row.packId
        val neverArrived = row.localContent == null
        if (packId == null || !store.hasPack(packId)) {
            store.save(
                if (neverArrived) {
                    row.copy(packId = null, pending = null, hidden = true)
                } else {
                    row.copy(pending = null)
                },
            )
            return neverArrived
        }
        if (isBusy(packId)) throw PackChangedException()
        val current = current(key, row, entries[key]?.content) ?: return true
        if (current.state.rev == row.remoteRev) return true
        val manifest = current.manifest
        if (current.state.deleted || manifest?.telegram == null) {
            if (!neverArrived) {
                store.save(row.copy(pending = null))
                return false
            }
            store.removeWaiting(
                packId,
                noted(key, row, current).copy(packId = null, localSettings = null, pending = null),
            )
            return true
        }
        val settings = current.state.settings ?: PackSettings()
        store.queueTelegram(key, manifest, settings, null, source(), noted(key, row, current), isBusy)
        return true
    }

    private suspend fun Run.take(
        key: String,
        base: SyncPackEntity?,
        local: LocalPack?,
        current: Current,
        settings: PackSettings,
    ) {
        val manifest = checkNotNull(current.manifest)
        val noted = noted(key, base, current).copy(
            localSettings = (current.state.settings ?: PackSettings()).encode(),
            hidden = false,
        )
        if (manifest.created != null) {
            val packId = local?.pack?.id ?: SyncPackStore.createdPackId(key) ?: throw DamagedBlobException()
            store.applyCreated(
                packId, manifest, settings, local, source(),
                noted.copy(packId = packId, localContent = manifest.contentHash),
            )
            return
        }
        takeTelegram(key, manifest, local, settings, noted)
    }

    /** [noted] describes the cloud's record; [manifest] is what this device
     * should end up with, which is more when sounds were merged in. */
    private suspend fun Run.takeTelegram(
        key: String,
        manifest: PackManifest,
        local: LocalPack?,
        settings: PackSettings,
        noted: SyncPackEntity,
    ) {
        val content = checkNotNull(manifest.telegram)
        if (local?.telegram != null && local.telegram.sameStickersAs(content)) {
            store.applyTelegramSounds(local, content.sounds, source(), noted)
            store.applySettings(reread(local.pack.id), settings)
            return
        }
        val waiting = noted.copy(
            packId = local?.pack?.id,
            localContent = if (local == null) null else noted.localContent ?: local.state.content,
        )
        store.queueTelegram(key, manifest, settings, local, source(), waiting, isBusy)
        if (local != null) store.applySettings(local, settings)
    }

    /** Both devices changed the pack. A created pack is somebody's own work,
     * so both versions are kept. A Telegram pack can only differ in which
     * stickers were picked and in its sounds: the cloud's pick stays, with
     * this device's sounds on top. */
    private suspend fun Run.reconcile(
        key: String,
        base: SyncPackEntity?,
        local: LocalPack,
        current: Current,
        settings: PackSettings,
    ) {
        val manifest = checkNotNull(current.manifest)
        if (manifest.created != null && local.created?.isOnlyOnTelegram == true) {
            // Without pictures there is nothing to make a second pack of. The
            // device that published it knows best what reached Telegram.
            val publishedHere = local.rows.any { it.originalFilePath != null }
            if (manifest.created.isOnlyOnTelegram && publishedHere) {
                store.applySettings(local, settings)
                save(key, reread(local.pack.id))
            } else {
                take(key, base, local, current, settings)
            }
            return
        }
        if (manifest.created != null && local.created != null) {
            // Named after what is being copied, so that being interrupted
            // here and starting over does not make a second copy.
            val copyId = derivedId(key, current.state.rev, local.state.content)
            store.copyAsSeparatePack(
                local, copyId, conflictTitle(local.pack.title),
                keepTelegramLink = local.pack.telegramSetName != null && manifest.created.telegramSetName == null,
            )
            enqueueNew(copyId)
            take(key, base, local, current, settings)
            return
        }
        val theirs = manifest.telegram
        val ours = local.telegram
        if (theirs == null || ours == null) throw DamagedBlobException()
        val merged = manifest.copy(telegram = theirs.copy(sounds = ours.sounds).withSoundsFrom(theirs))
        takeTelegram(key, merged, local, settings, noted(key, base, current))
        if (store.row(key)?.pending == null) saveIfHere(key)
    }

    private suspend fun Run.saveIfHere(key: String) {
        val row = store.row(key) ?: return
        if (row.pending != null) return
        save(key, reread(row.packId ?: return))
    }

    private suspend fun reread(packId: String): LocalPack = store.read(packId) ?: throw PackChangedException()

    /** Puts a pack this run just made at the end of the line. */
    private suspend fun Run.enqueueNew(packId: String) {
        val key = SyncPackStore.createdKey(packId)
        entries[key] = SyncPackStore.Entry(key, packId, store.read(packId))
        queue.addLast(key)
    }

    // ---- Reading the cloud ---------------------------------------------------

    private suspend fun Run.current(key: String, base: SyncPackEntity?, local: LocalPack?): Current? {
        val listed = folder.records[key].orEmpty()
        if (listed.isEmpty()) return null
        val replaced = base?.replacedRevs?.split(' ').orEmpty().toSet()
        val (stale, live) = listed.partition { it.rev in replaced }
        stale.forEach { discard(key, it) }
        val known = base?.remoteRev?.let { Current(base.remoteState(it), null) }
        val revs = live.map { it.rev }.distinct()
        // A listing can lag and still show only records that were replaced.
        if (revs.isEmpty() || revs.singleOrNull() == base?.remoteRev) return known

        val manifests = live.distinctBy { it.rev }.map { record ->
            val manifest = PackManifest.decode(cloud.readText(record.file))
                ?.takeIf { it.key == key && it.rev == record.rev }
                ?: throw DamagedBlobException()
            record to manifest
        }
        val byRev = manifests.associate { (record, manifest) -> record.rev to manifest }
        val heads = SyncRules.currentHeads(
            manifests.map { (record, manifest) ->
                SyncRules.Head(record.rev, manifest.replaces, record.file.createdAtMillis, manifest.deleted)
            },
            newestFirst = manifests.any { (_, manifest) -> manifest.telegram != null },
        )
        val winner = byRev.getValue((heads.firstOrNull() ?: throw DamagedBlobException()).rev)
        if (heads.size == 1) {
            live.filter { it.rev != winner.rev }.forEach { discard(key, it) }
            return if (winner.rev == base?.remoteRev) known else Current(winner.remoteState(), winner)
        }
        return settle(key, winner, heads.drop(1).map { byRev.getValue(it.rev) }, local)
    }

    /** Several devices saved this pack without seeing each other. Whoever
     * notices writes one record that replaces them all. */
    private suspend fun Run.settle(
        key: String,
        winner: PackManifest,
        others: List<PackManifest>,
        local: LocalPack?,
    ): Current {
        var merged = winner
        val differing = others.filter { !it.deleted && it.contentHash != winner.contentHash }
        if (winner.telegram != null) {
            differing.mapNotNull { it.telegram }.forEach { other ->
                merged = merged.copy(telegram = merged.telegram?.withSoundsFrom(other))
            }
        } else if (winner.created != null) {
            differing.filter { it.created != null }.forEach { keepSeparately(key, it, local, winner) }
        }
        val settled = write(key, merged)
        return Current(settled.remoteState(), settled)
    }

    /** Every device derives the same id for the same losing record, so they
     * agree on one copy however many of them do this. */
    private suspend fun Run.keepSeparately(key: String, loser: PackManifest, local: LocalPack?, winner: PackManifest) {
        val copyId = derivedId(key, loser.rev)
        val copyKey = SyncPackStore.createdKey(copyId)
        if (copyKey in folder.records || store.row(copyKey) != null || store.hasPack(copyId)) return
        val content = checkNotNull(loser.created)
        if (content.isOnlyOnTelegram) return
        val linkFree = winner.created?.telegramSetName != null || content.telegramSetName == null
        val title = conflictTitle(content.title)
        if (local != null && local.state.content == loser.contentHash) {
            store.copyAsSeparatePack(local, copyId, title, keepTelegramLink = !linkFree)
        } else {
            val copy = if (linkFree) {
                content.copy(
                    title = title,
                    shortName = null,
                    telegramSetName = null,
                    telegramIsCurrent = null,
                    stickers = content.stickers.map { it.copy(onTelegram = false) },
                )
            } else {
                content.copy(title = title)
            }
            store.applyCreated(copyId, loser.copy(created = copy), loser.settings, null, source(), row = null)
        }
        enqueueNew(copyId)
    }

    private fun derivedId(vararg parts: String): String =
        UUID.nameUUIDFromBytes(parts.joinToString("|").toByteArray()).toString()

    private fun Run.source() = SyncPackStore.BlobSource { blob, destination ->
        cloud.download(folder.blobs[blob.sha256] ?: throw CloudException.Missing(blob.sha256), destination)
    }

    // ---- Writing to the cloud --------------------------------------------------

    private suspend fun Run.save(key: String, local: LocalPack) {
        uploadMissing(local, local.manifest.blobs)
        // The files were read one by one. Do not vouch for a pack that was
        // being edited in the meantime.
        if (!store.isUnchanged(local)) throw PackChangedException()
        val written = write(key, local.manifest) { row ->
            row.copy(
                packId = local.pack.id,
                localContent = local.state.content,
                localSettings = local.settings.encode(),
                hidden = false,
                pending = null,
            )
        }
        check(written.contentHash == local.state.content)
        saved++
    }

    private suspend fun Run.saveDeletion(key: String) {
        write(key, PackManifest(deleted = true)) { row ->
            row.copy(packId = null, localContent = null, localSettings = null, hidden = false, pending = null)
        }
        saved++
    }

    private suspend fun Run.uploadMissing(local: LocalPack, blobs: Collection<Blob>) {
        blobs.filter { it.sha256 !in folder.blobs }.inParallel { blob ->
            val bytes = local.files[blob]?.takeIf { it.isFile }?.readBytes() ?: throw PackChangedException()
            if (sha256(bytes) != blob.sha256) throw PackChangedException()
            blob.sha256 to cloud.upload(CloudNames.blob(blob.sha256), bytes, "application/octet-stream")
        }.let { folder.blobs += it }
    }

    /** Adds a record that replaces every one listed for [key]. */
    private suspend fun Run.write(
        key: String,
        manifest: PackManifest,
        note: (SyncPackEntity) -> SyncPackEntity? = { null },
    ): PackManifest {
        val before = folder.records[key].orEmpty()
        val known = store.row(key)
        val replaces = (before.map { it.rev } + listOfNotNull(known?.remoteRev)).distinct()
        val written = manifest.copy(
            format = manifest.neededFormat,
            key = key,
            rev = UUID.randomUUID().toString().replace("-", ""),
            replaces = replaces,
        )
        val file = cloud.upload(
            CloudNames.manifest(key, written.rev), written.encode().toByteArray(), PackManifest.MIME_TYPE,
        )
        withContext(NonCancellable) {
            folder.records[key] = listOf(Record(file, written.rev))
            note(noted(key, known, Current(written.remoteState(), written)))?.let { store.save(it) }
        }
        before.forEach { tidy { cloud.delete(it.file) } }
        return written
    }

    /** The notes for a record this device has now taken in. */
    private fun noted(key: String, base: SyncPackEntity?, current: Current): SyncPackEntity {
        val row = base ?: SyncPackEntity(syncKey = key, packId = null)
        val manifest = current.manifest ?: return row
        val replaced = (listOfNotNull(row.remoteRev) + manifest.replaces + row.replacedRevs.split(' '))
            .filter { it.isNotEmpty() && it != manifest.rev }
            .distinct()
            .take(MAX_REPLACED)
        return row.copy(
            remoteRev = manifest.rev,
            remoteContent = manifest.contentHash.takeUnless { manifest.deleted },
            remoteSettings = manifest.settings.encode().takeUnless { manifest.deleted },
            remoteBlobs = manifest.blobs.joinToString(" ") { it.sha256 },
            replacedRevs = replaced.joinToString(" "),
        )
    }

    private fun PackManifest.remoteState() =
        RemoteState(rev, contentHash.takeUnless { deleted }, settings.takeUnless { deleted })

    private fun SyncPackEntity.remoteState(rev: String) =
        RemoteState(rev, remoteContent, decodeSettings(remoteSettings))

    /** Puts back a file the record needs and the cloud has lost. */
    private suspend fun Run.repair(row: SyncPackEntity?, local: LocalPack?) {
        if (row == null || local == null) return
        val missing = row.remoteBlobs.split(' ').filter { it.isNotEmpty() && it !in folder.blobs }.toSet()
        if (missing.isNotEmpty()) uploadMissing(local, local.files.keys.filter { it.sha256 in missing })
    }

    private suspend fun Run.discard(key: String, record: Record) {
        folder.records[key] = folder.records[key].orEmpty() - record
        tidy { cloud.delete(record.file) }
    }

    /** Deletes files no pack uses. Uploads come before the record that names
     * them, so a recent file may simply not be named yet. */
    private suspend fun Run.cleanUp() {
        val rows = store.rows().associateBy { it.syncKey }
        val allKnown = folder.records.all { (key, records) ->
            records.isEmpty() || records.singleOrNull()?.rev == rows[key]?.remoteRev
        }
        if (!allKnown) return
        val used = rows.values.flatMap { it.remoteBlobs.split(' ') }.toSet()
        val unused = folder.blobs.filterKeys { it !in used }.values + folder.duplicates
        unused.filter { folder.serverTimeMillis - it.createdAtMillis > UNUSED_FILE_AGE_MILLIS }
            .inParallel { tidy { cloud.delete(it) } }
    }

    /** Tidying that can just as well happen next time. */
    private suspend fun tidy(action: suspend () -> Unit) {
        try {
            action()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: CloudException) {
        }
    }

    companion object {
        private const val MAX_REPLACED = 40
        private const val UNUSED_FILE_AGE_MILLIS = 48L * 60 * 60 * 1000
    }
}
