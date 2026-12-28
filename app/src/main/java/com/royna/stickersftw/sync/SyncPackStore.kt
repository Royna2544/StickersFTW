package com.royna.stickersftw.sync

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.royna.stickersftw.R
import com.royna.stickersftw.conversion.StickerMediaType
import com.royna.stickersftw.conversion.StickerTypeClassifier
import com.royna.stickersftw.data.StickerPackRepository
import com.royna.stickersftw.data.local.AppDatabase
import com.royna.stickersftw.data.local.PackEntity
import com.royna.stickersftw.data.local.StickerEntity
import com.royna.stickersftw.data.local.SyncFileEntity
import com.royna.stickersftw.data.local.SyncPackEntity
import com.royna.stickersftw.model.PackOrigin
import com.royna.stickersftw.model.PackStatus
import com.royna.stickersftw.whatsapp.StickerContentProvider
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/** The pack moved on while it was being synced. The next run sees the new
 * state, so nothing needs repairing. */
internal class PackChangedException : Exception()

/** A stored file is not what its record says it is. */
internal class DamagedBlobException : IOException("A synced file is damaged")

/** One finished pack as this device has it. */
internal class LocalPack(
    val pack: PackEntity,
    val rows: List<StickerEntity>,
    val telegram: TelegramContent?,
    val created: CreatedContent?,
    /** Where the bytes behind each blob are. */
    val files: Map<Blob, File>,
    /** The picture and the sound each row has, by row id. */
    val images: Map<Long, Blob>,
    val sounds: Map<Long, Blob>,
) {
    val settings = PackSettings(pinned = pack.isPinned, checkForUpdates = pack.updateCheckEnabled)
    val manifest = PackManifest(
        createdAtMillis = pack.createdAtMillis,
        updatedAtMillis = pack.updatedAtMillis,
        settings = settings,
        telegram = telegram,
        created = created,
    )
    val state = LocalState(manifest.contentHash, settings, created = created != null)
}

/** Reads packs into the shape sync compares, and writes synced ones back.
 *
 * Every write re-checks, in the same transaction, that the pack is still the
 * one the decision was made about. */
internal class SyncPackStore(
    private val context: Context,
    private val database: AppDatabase,
) {
    private val packDao = database.packDao()
    private val stickerDao = database.stickerDao()
    private val syncDao = database.syncDao()
    private val packsRoot = File(context.filesDir, "packs")

    fun interface BlobSource {
        suspend fun download(blob: Blob, destination: File)
    }

    /** A pack this device has under [key]. [content] is null while the pack
     * is unfinished, or when one of its files cannot be read. */
    class Entry(val key: String, val packId: String, val content: LocalPack?)

    // ---- Reading ----------------------------------------------------------

    suspend fun rows(): List<SyncPackEntity> = syncDao.getAll()
    suspend fun row(key: String): SyncPackEntity? = syncDao.get(key)
    suspend fun save(row: SyncPackEntity) = syncDao.upsert(row)
    suspend fun forget(key: String) = syncDao.delete(key)
    suspend fun hasPack(id: String): Boolean = packDao.getPack(id) != null

    suspend fun entries(): List<Entry> {
        val rows = rows()
        val keyByPack = rows.mapNotNull { row -> row.packId?.let { it to row.syncKey } }.toMap()
        val packIds = packDao.getAllIds()
        val taken = rows.filter { it.packId in packIds }.mapTo(mutableSetOf()) { it.syncKey }
        return packIds.mapNotNull { id ->
            val local = read(id)
            val knownKey = keyByPack[id]
            when {
                knownKey != null -> Entry(knownKey, id, local)
                local == null -> null
                else -> {
                    // Older versions could import the same selection twice.
                    val natural = keyFor(local)
                    val key = if (taken.add(natural)) natural else "$natural-$id".takeLast(MAX_KEY_LENGTH)
                    Entry(key, id, local)
                }
            }
        }
    }

    suspend fun read(packId: String): LocalPack? {
        val (pack, rows) = snapshot(packId) ?: return null
        return describe(pack, rows)
    }

    suspend fun isUnchanged(local: LocalPack): Boolean =
        snapshot(local.pack.id)?.let { (pack, rows) -> pack.comparable() == local.pack.comparable() && rows == local.rows }
            ?: false

    private suspend fun snapshot(packId: String): Pair<PackEntity, List<StickerEntity>>? = database.withTransaction {
        val pack = packDao.getPack(packId) ?: return@withTransaction null
        pack to stickerDao.getStickersOnce(packId).sortedBy { it.position }
    }

    /** What WhatsApp and the update check note about a pack, which say
     * nothing about the pack itself. */
    private fun PackEntity.comparable() = copy(
        whatsappAdded = false,
        whatsappSyncedDataVersion = null,
        soundsWithheldFrom = null,
        updateAvailable = false,
        sourceSignature = null,
    )

    private suspend fun describe(pack: PackEntity, rows: List<StickerEntity>): LocalPack? {
        if (pack.status != PackStatus.Ready.name) return null
        val files = mutableMapOf<Blob, File>()
        val images = mutableMapOf<Long, Blob>()
        val soundBlobs = mutableMapOf<Long, Blob>()
        suspend fun blobAt(path: String): Blob? {
            val file = File(path)
            return blobOf(file)?.also { files[it] = file }
        }

        suspend fun soundOf(row: StickerEntity): Pair<Boolean, ManifestSound?> {
            val path = row.soundPath ?: return true to null
            val blob = blobAt(path) ?: return false to null
            soundBlobs[row.rowId] = blob
            return true to ManifestSound(blob, row.soundSource.orEmpty(), row.soundLabel)
        }

        if (pack.origin == PackOrigin.Imported.name) {
            val setName = pack.telegramSetName ?: return null
            val sounds = rows.mapNotNull { row ->
                val (readable, sound) = soundOf(row)
                if (!readable) return null
                val identity = row.telegramIdentity()
                if (sound == null || identity == null) null else TelegramSound(identity, sound)
            }
            val telegram = TelegramContent(
                setName = setName,
                source = pack.sourceUrl ?: setName,
                title = pack.title,
                stickerCount = pack.stickerCount,
                part = pack.importPartIndex,
                sourcePart = pack.sourcePartIndex.takeIf { pack.importPartIndex < 0 },
                selection = if (pack.importPartIndex < 0) rows.mapNotNull { it.telegramIdentity() } else emptyList(),
                sounds = sounds,
            )
            return LocalPack(pack, rows, telegram, null, files, images, soundBlobs)
        }

        // Stickers without a WhatsApp file failed to convert and are not
        // shown, unless the whole pack was only ever meant for Telegram.
        val shown = rows.filter { it.convertedWhatsappPath != null }.ifEmpty {
            rows.takeIf { pack.telegramSetName != null }.orEmpty()
        }
        if (shown.isEmpty()) return null
        val stickers = shown.map { row ->
            val path = row.convertedWhatsappPath ?: return@map CreatedSticker(
                emojis = row.emojis,
                moving = row.isMoving(),
                onTelegram = row.convertedTelegramPath != null,
            )
            val image = blobAt(path) ?: return null
            val (readable, sound) = soundOf(row)
            if (!readable) return null
            images[row.rowId] = image
            CreatedSticker(
                image = image,
                emojis = row.emojis,
                moving = row.isMoving(),
                onTelegram = row.convertedTelegramPath != null,
                sound = sound,
            )
        }
        val created = CreatedContent(
            title = pack.title,
            animated = pack.isAnimatedPack,
            stickers = stickers,
            tray = pack.trayIconPath?.let { blobAt(it) ?: return null },
            trayIndex = shown.indexOfFirst { it.rowId == pack.trayStickerRowId }.takeIf { it >= 0 },
            shortName = pack.pushShortName,
            telegramSetName = pack.telegramSetName,
            telegramIsCurrent = pack.telegramSetName?.let {
                pack.telegramSyncedDataVersion?.equals(pack.imageDataVersion)
            },
        )
        return LocalPack(pack, rows, null, created, files, images, soundBlobs)
    }

    /** Hashes a file once per change to it. */
    private suspend fun blobOf(file: File): Blob? {
        val size = file.length()
        if (!file.isFile || size == 0L) return null
        val modified = file.lastModified()
        val known = syncDao.getFile(file.path)
        if (known != null && known.size == size && known.modifiedAtMillis == modified) return Blob(known.sha256, size)
        val hash = sha256(file)
        syncDao.upsertFile(SyncFileEntity(file.path, size, modified, hash))
        return Blob(hash, size)
    }

    suspend fun dropMissingFiles() {
        syncDao.getFilePaths().filterNot { File(it).isFile }.forEach { syncDao.deleteFile(it) }
    }

    // ---- Writing ----------------------------------------------------------

    /** Makes the pack [packId] look like [manifest].
     *
     * Stickers whose picture is already here keep their row, and with it the
     * source file and the crop only the device that made them has. [expected]
     * is the pack being replaced, or null when there must not be one. */
    suspend fun applyCreated(
        packId: String,
        manifest: PackManifest,
        settings: PackSettings,
        expected: LocalPack?,
        source: BlobSource,
        row: SyncPackEntity?,
    ) {
        val content = checkNotNull(manifest.created)
        val directory = File(packsRoot, packId)
        val token = UUID.randomUUID().toString().replace("-", "")
        val added = mutableListOf<File>()
        val fetches = mutableListOf<suspend () -> Unit>()
        val copies = mutableListOf<() -> Unit>()
        var committed = false

        /** Says where the file will be. It is fetched further down, a few at
         * a time. */
        fun obtain(blob: Blob, destination: File, isImage: Boolean): String {
            added += destination
            fetches += { fetch(blob, destination, isImage, source) }
            return destination.path
        }

        try {
            val reusable = expected?.rows.orEmpty()
                .filter { it.rowId in expected!!.images }
                .groupByTo(mutableMapOf()) { expected!!.images.getValue(it.rowId) }
            val reusableWithoutImage = expected?.rows.orEmpty()
                .filterTo(mutableListOf()) { it.convertedWhatsappPath == null }
            val rows = content.stickers.mapIndexed { index, sticker ->
                val kept = if (sticker.image != null) {
                    reusable[sticker.image]?.removeFirstOrNull()
                } else {
                    reusableWithoutImage.removeFirstOrNull()
                }
                val image = kept?.convertedWhatsappPath ?: sticker.image?.let {
                    obtain(it, File(directory, "converted/$index-$token.webp"), isImage = true)
                }
                // A finished still can be cropped again like any picture. One
                // frame of a moving sticker cannot stand in for its video.
                val original = if (kept != null || sticker.moving || image == null) {
                    null
                } else {
                    File(directory, "original/$index-$token.bin").also {
                        added += it
                        copies += { File(image).copyTo(it, overwrite = true) }
                    }
                }
                val base = kept ?: newRow(packId, sticker, image, original)
                val keptSound = kept?.soundPath?.takeIf { expected?.sounds?.get(kept.rowId) == sticker.sound?.blob }
                base.copy(
                    position = index,
                    emojis = sticker.emojis,
                    convertedTelegramPath = when {
                        !sticker.onTelegram -> null
                        // Only ever tested for being there.
                        else -> base.convertedTelegramPath ?: File(directory, "telegram/$index-$token.bin").path
                    },
                    soundPath = when {
                        // Not part of what a sticker without a picture says.
                        sticker.image == null -> base.soundPath
                        sticker.sound == null -> null
                        else -> keptSound
                            ?: obtain(sticker.sound.blob, soundFile(directory, "$index-$token"), isImage = false)
                    },
                    soundSource = if (sticker.image == null) base.soundSource else sticker.sound?.source,
                    soundLabel = if (sticker.image == null) base.soundLabel else sticker.sound?.label,
                )
            }
            val tray = content.tray?.let { blob ->
                expected?.pack?.trayIconPath?.takeIf { expected.created?.tray == blob }
                    ?: obtain(blob, File(directory, "tray-$token.webp"), isImage = true)
            }
            fetches.inParallel { it() }
            copies.forEach { it() }

            withContext(NonCancellable) {
                database.withTransaction {
                    val current = requireUnchanged(packId, expected)
                    val visibleBefore = expected?.created?.visible()
                    val revision = when {
                        current == null -> 1
                        visibleBefore == content.visible() -> current.imageDataVersion
                        else -> current.imageDataVersion + 1
                    }
                    val updated = (current ?: newCreatedPack(packId, manifest)).copy(
                        title = content.title,
                        stickerCount = rows.size,
                        isAnimatedPack = content.animated,
                        trayIconPath = tray,
                        trayStickerRowId = null,
                        pushShortName = content.shortName,
                        telegramSetName = content.telegramSetName,
                        telegramSyncedDataVersion = when {
                            content.telegramSetName == null || content.telegramIsCurrent == null -> null
                            content.telegramIsCurrent == true -> revision
                            else -> revision - 1
                        },
                        imageDataVersion = revision,
                        updatedAtMillis = manifest.updatedAtMillis,
                        isPinned = settings.pinned,
                        updateCheckEnabled = settings.checkForUpdates,
                    )
                    packDao.upsert(updated)
                    val keptIds = rows.map { it.rowId }.toSet()
                    val (dropped, failed) = expected?.rows.orEmpty().filter { it.rowId !in keptIds }
                        .partition { it.rowId in expected!!.images || content.isOnlyOnTelegram }
                    dropped.forEach { stickerDao.deleteByRowId(it.rowId) }
                    // Rows that never converted stay behind the visible ones.
                    failed.forEachIndexed { index, old -> stickerDao.upsert(old.copy(position = rows.size + index)) }
                    val rowIds = rows.map { sticker ->
                        stickerDao.upsert(sticker).takeIf { sticker.rowId == 0L } ?: sticker.rowId
                    }
                    content.trayIndex?.let(rowIds::getOrNull)?.let { trayRowId ->
                        packDao.upsert(updated.copy(trayStickerRowId = trayRowId))
                    }
                    row?.let { syncDao.upsert(it) }
                }
                committed = true
                deleteUnused(directory, expected?.rows.orEmpty(), listOfNotNull(expected?.pack?.trayIconPath), packId)
            }
        } finally {
            if (!committed) {
                added.forEach(File::delete)
                if (expected == null) directory.deleteRecursively()
            }
        }
    }

    /** Files the pack referred to before and no longer does. */
    private suspend fun deleteUnused(
        directory: File,
        before: List<StickerEntity>,
        otherPaths: List<String>,
        packId: String,
    ) {
        val pack = packDao.getPack(packId)
        val used = stickerDao.getStickersOnce(packId).flatMap { it.paths() }.toSet() + listOfNotNull(pack?.trayIconPath)
        val root = directory.canonicalPath + File.separator
        (before.flatMap { it.paths() } + otherPaths).filter { it !in used }.forEach { path ->
            val file = File(path)
            if (file.canonicalPath.startsWith(root)) file.delete()
        }
    }

    private fun StickerEntity.paths() =
        listOfNotNull(originalFilePath, convertedWhatsappPath, convertedTelegramPath, soundPath)

    /** What WhatsApp would show differently if it changed. */
    private fun CreatedContent.visible() =
        copy(stickers = stickers.map { it.copy(onTelegram = false, moving = false) }, trayIndex = null, shortName = null, telegramSetName = null, telegramIsCurrent = null)

    private fun newCreatedPack(packId: String, manifest: PackManifest) = PackEntity(
        id = packId,
        origin = PackOrigin.Created.name,
        telegramSetName = null,
        pushShortName = null,
        sourceUrl = null,
        title = "",
        publisher = context.getString(R.string.pack_publisher_you),
        stickerCount = 0,
        isAnimatedPack = false,
        status = PackStatus.Ready.name,
        errorMessage = null,
        warningMessage = null,
        trayIconPath = null,
        isPinned = false,
        whatsappAdded = false,
        createdAtMillis = manifest.createdAtMillis,
        updatedAtMillis = manifest.updatedAtMillis,
    )

    private fun newRow(packId: String, sticker: CreatedSticker, image: String?, original: File?) = StickerEntity(
        packId = packId,
        remoteId = null,
        position = 0,
        emojis = sticker.emojis,
        sniffedContentType = null,
        sourceLocalUri = original?.let { Uri.fromFile(it).toString() },
        isVideo = sticker.moving,
        originalFilePath = original?.path,
        convertedWhatsappPath = image,
        convertedTelegramPath = null,
        conversionStatus = "Done",
        conversionError = null,
    )

    /** Saves this device's version of a pack as a pack of its own, sources
     * and all, so the cloud's version can take its place. Doing it again for
     * the same [newId] changes nothing. */
    suspend fun copyAsSeparatePack(local: LocalPack, newId: String, title: String, keepTelegramLink: Boolean) {
        if (hasPack(newId)) return
        val directory = File(packsRoot, newId)
        var committed = false
        try {
            directory.deleteRecursively()
            fun copied(path: String?): String? {
                val file = path?.let(::File)?.takeIf { it.isFile } ?: return null
                val relative = file.relativeToOrNull(File(packsRoot, local.pack.id))?.takeUnless { it.startsWith("..") }
                    ?: File("original/${UUID.randomUUID()}.bin")
                return File(directory, relative.path).also { file.copyTo(it, overwrite = true) }.path
            }

            val rows = local.rows.map { row ->
                val original = copied(row.originalFilePath)
                row.copy(
                    rowId = 0,
                    packId = newId,
                    originalFilePath = original,
                    sourceLocalUri = original?.let { Uri.fromFile(File(it)).toString() },
                    convertedWhatsappPath = copied(row.convertedWhatsappPath),
                    convertedTelegramPath = row.convertedTelegramPath.takeIf { keepTelegramLink },
                    soundPath = copied(row.soundPath),
                )
            }
            val tray = copied(local.pack.trayIconPath)
            withContext(NonCancellable) {
                database.withTransaction {
                    requireUnchanged(local.pack.id, local)
                    val pack = local.pack.copy(
                        id = newId,
                        title = title,
                        trayIconPath = tray,
                        trayStickerRowId = null,
                        whatsappAdded = false,
                        whatsappSyncedDataVersion = null,
                        soundsWithheldFrom = null,
                        telegramSetName = local.pack.telegramSetName.takeIf { keepTelegramLink },
                        pushShortName = local.pack.pushShortName.takeIf { keepTelegramLink },
                        telegramSyncedDataVersion = local.pack.telegramSyncedDataVersion.takeIf { keepTelegramLink },
                    )
                    packDao.upsert(pack)
                    var trayRowId: Long? = null
                    rows.forEachIndexed { index, row ->
                        val id = stickerDao.upsert(row)
                        if (local.rows[index].rowId == local.pack.trayStickerRowId) trayRowId = id
                    }
                    packDao.upsert(pack.copy(trayStickerRowId = trayRowId))
                }
                committed = true
            }
        } finally {
            if (!committed) directory.deleteRecursively()
        }
    }

    /** Lists a Telegram pack from another device, to be downloaded in turn.
     * Its sounds come along now, because the download needs only Telegram.
     * A pack that is already here keeps working until it is replaced. */
    suspend fun queueTelegram(
        key: String,
        manifest: PackManifest,
        settings: PackSettings,
        existing: LocalPack?,
        source: BlobSource,
        base: SyncPackEntity,
        isBusy: (String) -> Boolean,
    ) {
        val content = checkNotNull(manifest.telegram)
        val waiting = base.packId?.let { packDao.getPack(it) }
        val unfinished = if (waiting == null) {
            packDao.findUnfinishedImport(content.setName, content.part)
        } else {
            null
        }
        val packId = (waiting ?: unfinished)?.id ?: UUID.randomUUID().toString()
        if (isBusy(packId)) throw PackChangedException()
        val directory = File(packsRoot, packId)
        content.sounds.forEach { sound ->
            fetch(sound.sound.blob, pendingSound(directory, sound.sound.blob), isImage = false, source)
        }
        withContext(NonCancellable) {
            database.withTransaction {
                val current = packDao.getPack(packId)
                if (existing != null) requireUnchanged(packId, existing)
                if (current?.status != PackStatus.Ready.name) {
                    val shortName = content.setName
                    packDao.upsert(
                        (current ?: newCreatedPack(packId, manifest)).copy(
                            origin = PackOrigin.Imported.name,
                            telegramSetName = shortName,
                            sourceUrl = content.source.ifBlank { shortName },
                            title = content.title.ifBlank { shortName },
                            publisher = "@$shortName",
                            stickerCount = content.stickerCount,
                            status = PackStatus.Waiting.name,
                            errorMessage = null,
                            importPartIndex = content.part,
                            sourcePartIndex = content.sourcePart ?: content.part.takeIf { it >= 0 },
                            isPinned = settings.pinned,
                            updateCheckEnabled = settings.checkForUpdates,
                        ),
                    )
                }
                syncDao.upsert(base.copy(syncKey = key, packId = packId, hidden = false, pending = manifest.encode()))
            }
        }
    }

    private fun pendingSound(directory: File, blob: Blob) = soundFile(directory, "$PENDING_SOUND_PREFIX${blob.sha256}")

    /** Puts a downloaded pack in step with the record it came from. */
    suspend fun finishDownload(packId: String): Boolean {
        val row = syncDao.findByPack(packId) ?: return false
        val manifest = row.pending?.let { decodeOrNull(it) } ?: return false
        val content = manifest.telegram ?: return false
        if (packDao.getPack(packId)?.status != PackStatus.Ready.name) return false
        val downloaded = read(packId) ?: return false
        setSounds(downloaded, content.sounds) { pendingSound(File(packsRoot, packId), it) }
        // The set may have changed since the other device saved it, so what
        // counts as "unchanged" from here on is what actually arrived.
        val arrived = read(packId) ?: return false
        syncDao.upsert(
            row.copy(
                pending = null,
                // A record merged with this device's own sounds is not in the
                // cloud yet. Without a baseline the next run saves it.
                localContent = arrived.state.content.takeIf { manifest.contentHash == row.remoteContent },
                localSettings = manifest.settings.encode(),
            ),
        )
        return true
    }

    /** Replaces a Telegram pack's sounds, all of them, with [sounds]. */
    suspend fun applyTelegramSounds(
        local: LocalPack,
        sounds: List<TelegramSound>,
        source: BlobSource,
        row: SyncPackEntity,
    ) {
        val directory = File(packsRoot, local.pack.id)
        sounds.forEach { sound ->
            if (sound.sound.blob !in local.files) {
                fetch(sound.sound.blob, pendingSound(directory, sound.sound.blob), isImage = false, source)
            }
        }
        setSounds(local, sounds) { local.files[it] ?: pendingSound(directory, it) }
        val now = read(local.pack.id) ?: throw PackChangedException()
        syncDao.upsert(row.copy(packId = local.pack.id, localContent = now.state.content))
    }

    private suspend fun setSounds(local: LocalPack, sounds: List<TelegramSound>, fileFor: (Blob) -> File) {
        val packId = local.pack.id
        val directory = File(packsRoot, packId)
        val bySticker = sounds.associate { it.sticker to it.sound }
        val added = mutableListOf<File>()
        var committed = false
        try {
            // Each sticker gets a file of its own, even for a sound it shares,
            // because removing one sticker's sound deletes its file.
            val updated = local.rows.map { row ->
                val sound = row.remoteStableId?.let(bySticker::get) ?: row.remoteId?.let(bySticker::get)
                val path = when {
                    sound == null -> null
                    local.sounds[row.rowId] == sound.blob -> row.soundPath
                    else -> fileFor(sound.blob).takeIf { it.isFile }?.let { from ->
                        val to = soundFile(directory, "${row.rowId}-${UUID.randomUUID().toString().replace("-", "")}")
                        added += to
                        from.copyTo(to).path
                    }
                }
                row.copy(
                    soundPath = path,
                    soundSource = sound?.source.takeIf { path != null },
                    soundLabel = sound?.label.takeIf { path != null },
                )
            }
            withContext(NonCancellable) {
                database.withTransaction {
                    val pack = checkNotNull(requireUnchanged(packId, local))
                    if (updated != local.rows) {
                        stickerDao.upsertAll(updated)
                        packDao.upsert(pack.copy(imageDataVersion = pack.imageDataVersion + 1))
                    }
                }
                committed = true
                deleteUnused(directory, local.rows, emptyList(), packId)
                File(directory, StickerContentProvider.SOUND_DIRECTORY)
                    .listFiles { file -> file.name.startsWith(PENDING_SOUND_PREFIX) }
                    ?.forEach { it.delete() }
            }
        } finally {
            if (!committed) added.forEach(File::delete)
        }
    }

    suspend fun applySettings(local: LocalPack, settings: PackSettings) = database.withTransaction {
        if (settings.pinned != local.pack.isPinned) packDao.setPinned(local.pack.id, settings.pinned)
        if (settings.checkForUpdates != local.pack.updateCheckEnabled) {
            packDao.setUpdateCheckEnabled(local.pack.id, settings.checkForUpdates)
        }
    }

    suspend fun deletePack(local: LocalPack, row: SyncPackEntity) = withContext(NonCancellable) {
        database.withTransaction {
            requireUnchanged(local.pack.id, local)
            packDao.delete(local.pack.id)
            syncDao.upsert(row)
        }
        File(packsRoot, local.pack.id).deleteRecursively()
    }

    /** Takes a pack that was still waiting off the list. */
    suspend fun removeWaiting(packId: String, row: SyncPackEntity?) = withContext(NonCancellable) {
        val removed = database.withTransaction {
            val unfinished = packDao.getPack(packId)?.status != PackStatus.Ready.name
            if (unfinished) packDao.delete(packId)
            row?.let { syncDao.upsert(it) }
            unfinished
        }
        if (removed) File(packsRoot, packId).deleteRecursively()
    }

    // ---- Downloads still to do ---------------------------------------------

    class Download(val packId: String, val title: String, val content: TelegramContent)

    suspend fun nextDownload(skip: Set<String>): Download? =
        syncDao.getPending().firstNotNullOfOrNull { row ->
            val packId = row.packId?.takeIf { it !in skip } ?: return@firstNotNullOfOrNull null
            val status = packDao.getPack(packId)?.status
            if (status == PackStatus.Failed.name) return@firstNotNullOfOrNull null
            val download = download(packId) ?: return@firstNotNullOfOrNull null
            // The same stickers may have been imported here in the meantime.
            val isHere = status == PackStatus.Ready.name &&
                read(packId)?.telegram?.sameStickersAs(download.content) == true
            if (isHere) {
                try {
                    finishDownload(packId)
                } catch (_: PackChangedException) {
                    // Next time, then.
                }
                null
            } else {
                download
            }
        }

    suspend fun download(packId: String): Download? {
        val content = syncDao.findByPack(packId)?.pending?.let(::decodeOrNull)?.telegram ?: return null
        return Download(packId, packDao.getPack(packId)?.title ?: content.title, content)
    }

    /** Puts an interrupted or failed download back in line. */
    suspend fun setWaiting(packId: String) = packDao.setWaiting(packId)

    suspend fun retryFailedDownloads() {
        syncDao.getPending().mapNotNull { it.packId }.forEach { packId ->
            if (packDao.getPack(packId)?.status == PackStatus.Failed.name) packDao.setWaiting(packId)
        }
    }

    /** Forgets everything agreed with the cloud. Packs that had not arrived
     * go too, since nothing would ever download them. */
    suspend fun reset(keepNotes: Boolean) {
        syncDao.getPending().forEach { row ->
            row.packId?.let { removeWaiting(it, null) }
            // Without its notes, a pack still in the cloud arrives again.
            if (row.localContent == null) syncDao.delete(row.syncKey) else syncDao.upsert(row.copy(pending = null))
        }
        if (!keepNotes) syncDao.clear()
    }

    /** Turning sync on again must not delete elsewhere what was deleted here
     * while it was off. Forgetting those packs brings them back instead. */
    suspend fun prepareToResume() {
        rows().filter { row -> row.packId == null || !hasPack(row.packId) }.forEach { syncDao.delete(it.syncKey) }
    }

    suspend fun hasUnsavedChanges(): Boolean {
        val rows = rows().associateBy { it.syncKey }
        if (rows.values.any { it.packId != null && !hasPack(it.packId) }) return true
        return entries().any { entry ->
            val local = entry.content ?: return@any false
            val row = rows[entry.key]
            if (row?.pending != null) return@any false
            row?.packId != entry.packId || row.localContent != local.state.content ||
                row.localSettings != local.settings.encode()
        }
    }

    // ---- Helpers -----------------------------------------------------------

    private suspend fun requireUnchanged(packId: String, expected: LocalPack?): PackEntity? {
        val current = packDao.getPack(packId)
        if (expected == null) {
            if (current != null) throw PackChangedException()
            return null
        }
        val rows = stickerDao.getStickersOnce(packId).sortedBy { it.position }
        if (current?.comparable() != expected.pack.comparable() || rows != expected.rows) throw PackChangedException()
        return current
    }

    /** Copies the bytes from this device when it has them, and downloads them
     * when it does not. */
    private suspend fun fetch(blob: Blob, destination: File, isImage: Boolean, source: BlobSource) {
        if (destination.isFile && blobOf(destination) == blob) return
        destination.parentFile?.mkdirs()
        val here = syncDao.findFiles(blob.sha256).map { File(it.path) }.firstOrNull { it.isFile && blobOf(it) == blob }
        if (here != null) here.copyTo(destination, overwrite = true) else source.download(blob, destination)
        val valid = destination.length() == blob.size && sha256(destination) == blob.sha256 &&
            (!isImage || isWebp(destination))
        if (!valid) {
            destination.delete()
            throw DamagedBlobException()
        }
    }

    private fun isWebp(file: File): Boolean {
        val header = ByteArray(12)
        val read = file.inputStream().use { it.read(header) }
        return read == 12 && String(header, 0, 4) == "RIFF" && String(header, 8, 4) == "WEBP"
    }

    private fun decodeOrNull(text: String): PackManifest? = try {
        PackManifest.decode(text)
    } catch (_: NewerFormatException) {
        null
    }

    private fun soundFile(directory: File, name: String) = File(
        directory,
        "${StickerContentProvider.SOUND_DIRECTORY}/$name${StickerContentProvider.SOUND_EXTENSION}",
    )

    private fun StickerEntity.telegramIdentity(): String? = remoteStableId ?: remoteId

    /** Whether the finished sticker came from something that moves, which a
     * still of it could not replace. */
    private fun StickerEntity.isMoving(): Boolean {
        if (isVideo) return true
        val type = StickerTypeClassifier.classify(sniffedContentType).takeIf { it != StickerMediaType.Unknown }
            ?: originalFilePath?.let(::File)?.takeIf { it.isFile }?.let(StickerTypeClassifier::reclassifyUnknown)
        return type == StickerMediaType.Video || type == StickerMediaType.AnimatedLottie
    }

    companion object {
        private const val MAX_KEY_LENGTH = 160
        private const val PENDING_SOUND_PREFIX = "sync-"
        private const val CREATED_PREFIX = "created-"

        /** The name every device gives this pack by itself. A download has a
         * random id on each device, so its name comes from what was
         * downloaded; two devices that import one set then share one record. */
        fun keyFor(local: LocalPack): String {
            val telegram = local.telegram ?: return createdKey(local.pack.id)
            val stickers = when {
                telegram.part >= 0 -> "p${telegram.part}"
                telegram.sourcePart != null -> "p${telegram.sourcePart}"
                else -> "pick" + sha256(telegram.selection.sorted().joinToString("\n").toByteArray()).take(16)
            }
            val half = when (telegram.part) {
                StickerPackRepository.ANIMATED_SPLIT_PART_INDEX -> "-animated"
                StickerPackRepository.STATIC_SPLIT_PART_INDEX -> "-static"
                else -> ""
            }
            return "telegram-${telegram.setName.lowercase()}-$stickers$half"
        }

        fun createdKey(packId: String) = "$CREATED_PREFIX$packId"

        fun createdPackId(key: String): String? =
            key.removePrefix(CREATED_PREFIX).takeIf { it != key && it.isNotEmpty() }
    }
}

/** Runs a few network requests at once. Each one is mostly waiting, and a
 * pack can take dozens. */
internal suspend fun <T, R> Collection<T>.inParallel(action: suspend (T) -> R): List<R> =
    chunked(PARALLEL_REQUESTS).flatMap { chunk ->
        coroutineScope { chunk.map { async { action(it) } }.awaitAll() }
    }

private const val PARALLEL_REQUESTS = 5

internal fun PackSettings.encode(): String = "${if (pinned) 1 else 0}${if (checkForUpdates) 1 else 0}"

internal fun decodeSettings(text: String?): PackSettings? =
    text?.takeIf { it.length == 2 }?.let { PackSettings(pinned = it[0] == '1', checkForUpdates = it[1] == '1') }
