package com.royna.stickersftw.sync

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import com.royna.stickersftw.data.StickerPackRepository
import com.royna.stickersftw.data.local.AppDatabase
import com.royna.stickersftw.data.local.PackEntity
import com.royna.stickersftw.data.local.StickerEntity
import com.royna.stickersftw.model.PackOrigin
import com.royna.stickersftw.model.PackStatus
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/** One phone: its own database and files, and the app's real code on top. */
class TestDevice(base: Context, private val name: String, cloud: CloudStore) : AutoCloseable {
    private val home = File(base.cacheDir, "sync-device-$name").apply { deleteRecursively(); mkdirs() }
    val context: Context = object : ContextWrapper(base) {
        override fun getFilesDir(): File = File(home, "files").apply { mkdirs() }
        override fun getApplicationContext(): Context = this
    }
    private val databaseName = "sync-device-$name.db"
    val database: AppDatabase = base.run {
        deleteDatabase(databaseName)
        AppDatabase.open(this, databaseName)
    }
    val repository = StickerPackRepository(context, database)
    internal val store = SyncPackStore(context, database)
    var busyPack: String? = null
    internal val engine = PackSyncEngine(cloud, store, isBusy = { it == busyPack })

    override fun close() {
        database.close()
        context.deleteDatabase(databaseName)
        home.deleteRecursively()
    }

    suspend fun sync(): SyncReport = engine.run()

    suspend fun packIds(): Set<String> = database.packDao().getAllIds().toSet()
    suspend fun packs(): List<PackEntity> = packIds().map { checkNotNull(database.packDao().getPack(it)) }
    suspend fun pack(id: String): PackEntity = checkNotNull(database.packDao().getPack(id)) { "$name has no $id" }
    suspend fun stickers(id: String): List<StickerEntity> =
        database.stickerDao().getStickersOnce(id).sortedBy { it.position }

    /** Everything that should match between devices, for any kind of pack. */
    suspend fun contents(): Map<String, Any?> = store.entries().associate { it.key to it.content?.state }

    fun file(pack: String, path: String) = File(context.filesDir, "packs/$pack/$path")

    /** A finished pack made on this device. Each colour is one sticker; one
     * made from a video has a source that only a video could be. */
    suspend fun createPack(
        title: String,
        colors: List<Int>,
        moving: Set<Int> = emptySet(),
        pinned: Boolean = false,
        id: String = UUID.randomUUID().toString(),
        edit: (Int, StickerEntity) -> StickerEntity = { _, sticker -> sticker },
    ): String {
        val tray = file(id, "tray.webp").written(webp(colors.first(), 96))
        val pack = PackEntity(
            id = id,
            origin = PackOrigin.Created.name,
            telegramSetName = null,
            pushShortName = null,
            sourceUrl = null,
            title = title,
            publisher = "You",
            stickerCount = colors.size,
            isAnimatedPack = moving.isNotEmpty(),
            status = PackStatus.Ready.name,
            errorMessage = null,
            warningMessage = null,
            trayIconPath = tray.path,
            isPinned = pinned,
            whatsappAdded = false,
            createdAtMillis = 1_000,
            updatedAtMillis = 2_000,
        )
        database.packDao().upsert(pack)
        colors.forEachIndexed { index, color ->
            val original = file(id, "original/$index.bin").written("source of $color".toByteArray())
            val rowId = database.stickerDao().upsert(
                edit(
                    index,
                    StickerEntity(
                        packId = id,
                        remoteId = null,
                        position = index,
                        emojis = "🙂",
                        sniffedContentType = null,
                        sourceLocalUri = Uri.fromFile(original).toString(),
                        isVideo = index in moving,
                        originalFilePath = original.path,
                        convertedWhatsappPath = file(id, "converted/$index.webp").written(webp(color, 128)).path,
                        convertedTelegramPath = null,
                        conversionStatus = "Done",
                        conversionError = null,
                    ),
                ),
            )
            if (index == 0) database.packDao().upsert(pack.copy(trayStickerRowId = rowId))
        }
        return id
    }

    fun File.written(bytes: ByteArray): File = apply {
        parentFile?.mkdirs()
        writeBytes(bytes)
    }

    companion object {
        fun webp(color: Int, size: Int): ByteArray = image(color, size, WEBP)
        fun png(color: Int): ByteArray = image(color, 512, Bitmap.CompressFormat.PNG)

        @Suppress("DEPRECATION") // The replacements need API 30.
        private val WEBP = Bitmap.CompressFormat.WEBP

        private fun image(color: Int, size: Int, format: Bitmap.CompressFormat): ByteArray =
            ByteArrayOutputStream().also { out ->
                val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(color)
                bitmap.compress(format, 90, out)
                bitmap.recycle()
            }.toByteArray()
    }
}
