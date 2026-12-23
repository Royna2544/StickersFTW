package com.royna.stickersftw.data

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.Gson
import com.royna.stickersftw.TestMedia
import com.royna.stickersftw.conversion.OpusSoundProbe
import com.royna.stickersftw.conversion.SoundConvertResult
import com.royna.stickersftw.data.local.AppDatabase
import com.royna.stickersftw.data.local.PackEntity
import com.royna.stickersftw.data.local.StickerEntity
import com.royna.stickersftw.data.model.PackOperationProgress
import com.royna.stickersftw.model.PackOrigin
import com.royna.stickersftw.model.PackStatus
import com.royna.stickersftw.model.PickedMediaItem
import com.royna.stickersftw.model.PickedMediaKind
import com.royna.stickersftw.model.StickerSoundSource
import com.royna.stickersftw.model.TelegramFreshnessState
import com.royna.stickersftw.model.WhatsappFreshnessState
import com.royna.stickersftw.network.TelegramBackendConfig
import com.royna.stickersftw.network.dto.StickerDto
import com.royna.stickersftw.network.dto.StickerSetDto
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StickerSoundRepositoryInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val database = AppDatabase.getInstance(context)
    private var clientsWithSounds = emptySet<String>()
    private val repository = StickerPackRepository(context) { it in clientsWithSounds }
    private val packIds = mutableListOf<String>()
    private val files = mutableListOf<File>()

    @After
    fun cleanUp() = runBlocking {
        for (id in packIds) {
            database.packDao().delete(id)
            packDir(id).deleteRecursively()
        }
        files.forEach { it.delete() }
    }

    private fun packDir(id: String) = File(context.filesDir, "packs/$id")
    private fun media(name: String) = TestMedia.copyToCache(name).also(files::add)

    private fun png(color: Int): ByteArray = ByteArrayOutputStream().also { out ->
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
    }.toByteArray()

    /** A pack WhatsApp, and for a created one Telegram, are both up to date
     * with, so any staleness a test sees is its own doing. */
    private fun seedPack(origin: PackOrigin, clip: File? = null): String = runBlocking {
        val id = "sound-test-${UUID.randomUUID()}".also(packIds::add)
        val imported = origin == PackOrigin.Imported
        database.packDao().upsert(
            PackEntity(
                id = id,
                origin = origin.name,
                telegramSetName = "sounds_by_bot",
                pushShortName = "sounds".takeUnless { imported },
                sourceUrl = "https://t.me/addstickers/sounds_by_bot".takeIf { imported },
                title = "Sounds",
                publisher = "Tester",
                stickerCount = 3,
                isAnimatedPack = false,
                status = PackStatus.Ready.name,
                errorMessage = null,
                warningMessage = null,
                trayIconPath = null,
                isPinned = false,
                whatsappAdded = true,
                createdAtMillis = 1,
                updatedAtMillis = 1,
                imageDataVersion = 5,
                whatsappSyncedDataVersion = 5,
                telegramSyncedDataVersion = 5.takeUnless { imported },
            ),
        )
        for (position in 0 until 3) {
            val useClip = clip != null && position == 0
            val original = File(packDir(id), "original/$position.bin")
            val converted = File(packDir(id), "converted/$position.webp")
            original.parentFile?.mkdirs()
            converted.parentFile?.mkdirs()
            if (useClip) clip!!.copyTo(original) else original.writeBytes(png(Color.rgb(40 * position, 80, 90)))
            converted.writeBytes(byteArrayOf(1, 2, 3, position.toByte()))
            database.stickerDao().upsert(
                StickerEntity(
                    packId = id,
                    remoteId = "file-$position".takeIf { imported },
                    remoteStableId = "stable-$position".takeIf { imported },
                    position = position,
                    emojis = "🙂",
                    sniffedContentType = if (useClip) null else "image/png",
                    sourceLocalUri = Uri.fromFile(original).toString(),
                    isVideo = useClip,
                    originalFilePath = original.absolutePath,
                    convertedWhatsappPath = converted.absolutePath,
                    convertedTelegramPath = "/telegram/$position".takeUnless { imported },
                    conversionStatus = "Done",
                    conversionError = null,
                ),
            )
        }
        id
    }

    private fun rows(id: String) = runBlocking { database.stickerDao().getStickersOnce(id) }
    private fun pack(id: String) = runBlocking { repository.observePacks().first().first { it.id == id } }
    private fun grid(id: String) = runBlocking { repository.observePackStickers(id).first() }

    private fun addFileSound(id: String, row: StickerEntity) = runBlocking {
        assertEquals(
            SoundConvertResult.Success,
            repository.setStickerSoundFromFile(id, row.rowId, media("tone.ogg"), "tone.ogg", 0, 0),
        )
        File(rows(id).first { it.rowId == row.rowId }.soundPath!!).also { assertTrue(it.isFile) }
    }

    @Test
    fun aSoundGoesOntoAnImportedPackWithoutTurningItIntoARemix() = runBlocking {
        val id = seedPack(PackOrigin.Imported)
        val sound = addFileSound(id, rows(id)[1])

        val after = pack(id)
        assertEquals(PackOrigin.Imported, after.origin)
        assertEquals("https://t.me/addstickers/sounds_by_bot", after.sourceUrl)
        assertEquals(6, after.imageDataVersion)
        assertEquals(WhatsappFreshnessState.NeedsRefresh, after.whatsappFreshness)
        assertEquals(listOf(null, "tone.ogg", null), grid(id).map { it.sound?.label })
        assertEquals(StickerSoundSource.File, grid(id)[1].sound?.source)

        assertEquals(SoundConvertResult.Success, repository.clearStickerSound(id, rows(id)[1].rowId))
        assertNull(rows(id)[1].soundPath)
        assertFalse(sound.exists())
        assertEquals(7, pack(id).imageDataVersion)
    }

    @Test
    fun aPublishedTelegramSetStaysCurrentBecauseItNeverHadTheSound() = runBlocking {
        val id = seedPack(PackOrigin.Created)
        addFileSound(id, rows(id)[0])

        assertEquals(TelegramFreshnessState.Current, pack(id).telegramFreshness)
        assertEquals(WhatsappFreshnessState.NeedsRefresh, pack(id).whatsappFreshness)
    }

    @Test
    fun aFailedSoundChangesNothing() = runBlocking {
        val id = seedPack(PackOrigin.Created)
        val before = rows(id)

        val result = repository.setStickerSoundFromFile(
            id, before[0].rowId, media("clip_silent.mp4"), "silent", 0, 0,
        )

        assertTrue(result is SoundConvertResult.Failed)
        assertEquals(before, rows(id))
        assertEquals(5, pack(id).imageDataVersion)
        assertTrue(File(packDir(id), "sounds").list().orEmpty().isEmpty())
    }

    @Test
    fun replacingASoundReclaimsTheOldFile() = runBlocking {
        val id = seedPack(PackOrigin.Created)
        val first = addFileSound(id, rows(id)[0])
        val second = addFileSound(id, rows(id)[0])

        assertNotEquals(first, second)
        assertEquals(listOf(second.name), File(packDir(id), "sounds").list()?.toList())
    }

    @Test
    fun aClipSoundFollowsTheClipAndAFileSoundDoesNot() = runBlocking {
        val id = seedPack(PackOrigin.Created, clip = media("clip_with_audio.mp4"))
        val (video, still) = rows(id)
        assertTrue(repository.clipHasSound(id, video.rowId))
        assertFalse(repository.clipHasSound(id, still.rowId))
        assertEquals(SoundConvertResult.Success, repository.setStickerSoundFromClip(id, video.rowId))
        val whole = File(rows(id)[0].soundPath!!)
        assertTrue(OpusSoundProbe.read(whole)!!.durationMs > 2_500)
        val fromFile = addFileSound(id, still)

        fun edit(row: StickerEntity, item: PickedMediaItem) = runBlocking {
            val last = repository.editSticker(id, row.rowId, item).toList().last()
            assertTrue("$last", last is PackOperationProgress.Complete)
        }
        fun video(file: File, start: Long = 0, duration: Long = 0) = PickedMediaItem(
            Uri.fromFile(file).toString(), PickedMediaKind.Video, trimStartMs = start, trimDurationMs = duration,
        )

        // A narrower range takes a narrower sound with it.
        edit(video, video(media("clip_with_audio.mp4"), start = 500, duration = 1_000))
        val narrowed = File(rows(id)[0].soundPath!!)
        assertNotEquals(whole, narrowed)
        assertFalse(whole.exists())
        assertTrue(OpusSoundProbe.read(narrowed)!!.durationMs in 900L..1_000L)

        // Artwork with nothing to hear leaves the sticker silent.
        edit(video, video(media("clip_silent.mp4")))
        assertNull(rows(id)[0].soundPath)
        assertNull(rows(id)[0].soundSource)
        assertFalse(narrowed.exists())

        // A sound the user chose is theirs, whatever the picture does.
        edit(still, video(media("clip_silent.mp4")))
        assertEquals(fromFile.absolutePath, rows(id)[1].soundPath)
        assertTrue(fromFile.isFile)
    }

    @Test
    fun aRemixGetsItsOwnCopy() = runBlocking {
        val id = seedPack(PackOrigin.Imported)
        val sound = addFileSound(id, rows(id)[2])

        val fork = repository.forkPackForLocalEdits(id, "Remix")!!.also { packIds += it.newPackId }

        val copied = rows(fork.newPackId)[2]
        assertEquals("tone.ogg", copied.soundLabel)
        assertTrue(copied.soundPath!!.startsWith(packDir(fork.newPackId).absolutePath))
        assertEquals(sound.readBytes().toList(), File(copied.soundPath!!).readBytes().toList())
        assertTrue(sound.isFile)
    }

    @Test
    fun undoingADeleteBringsTheSoundBackAndFinishingItDoesNot() = runBlocking {
        val id = seedPack(PackOrigin.Created)
        // A pack may not drop below three stickers.
        database.stickerDao().upsert(rows(id)[2].copy(rowId = 0, position = 3))
        val target = rows(id)[0]
        val sound = addFileSound(id, target)

        assertTrue(repository.deleteSticker(id, target.rowId))
        assertTrue(sound.isFile)
        repository.undoLastPackEdit(id)
        assertEquals(sound.absolutePath, rows(id)[0].soundPath)

        assertTrue(repository.deleteSticker(id, target.rowId))
        repository.finalizeLastPackEdit(id)
        assertFalse(sound.exists())
    }

    /** The point of not remixing: the pack goes on following Telegram, and
     * following it must not cost the user the sounds they added. */
    @Test
    fun updatingFromTelegramKeepsSoundsOnTheStickersTheyWereGivenTo() = runBlocking {
        val id = seedPack(PackOrigin.Imported)
        val sound = addFileSound(id, rows(id)[1])
        // Upstream drops the first sticker, reorders the rest, adds one, and
        // hands out new download ids, as Telegram does.
        val upstream = listOf("stable-2", "stable-1", "stable-new")

        FakeStickerServer("sounds_by_bot", upstream) { png(Color.rgb(200, 40 * it, 10)) }.use { server ->
            val last = repository.applyPackUpdate(id, TelegramBackendConfig.ServerUrl(server.url))
                .toList().last()
            assertTrue("$last", last is PackOperationProgress.Complete)
        }

        val after = rows(id).sortedBy { it.position }
        assertEquals(upstream, after.map { it.remoteStableId })
        assertEquals(listOf(null, sound.absolutePath, null), after.map { it.soundPath })
        assertEquals(listOf(null, "tone.ogg", null), after.map { it.soundLabel })
        assertTrue(sound.isFile)
        assertEquals(PackOrigin.Imported, pack(id).origin)
    }

    @Test
    fun soundsHeldBackFromAnOldWhatsappAreOfferedOnceItCanPlayThem() = runBlocking {
        val id = seedPack(PackOrigin.Created)
        addFileSound(id, rows(id)[0])
        // The user adds the pack to a WhatsApp that cannot play sounds.
        repository.recordWithheldSounds(id, "com.whatsapp")
        database.packDao().acknowledgeWhatsappInstall(id, 6)
        assertEquals(WhatsappFreshnessState.Current, pack(id).whatsappFreshness)

        repository.offerWithheldSounds()
        assertEquals(WhatsappFreshnessState.Current, pack(id).whatsappFreshness)
        // Being able to play them in the other client is beside the point.
        clientsWithSounds = setOf("com.whatsapp.w4b")
        repository.offerWithheldSounds()
        assertEquals(WhatsappFreshnessState.Current, pack(id).whatsappFreshness)

        clientsWithSounds = setOf("com.whatsapp")
        repository.offerWithheldSounds()
        assertEquals(WhatsappFreshnessState.NeedsRefresh, pack(id).whatsappFreshness)
        assertEquals(TelegramFreshnessState.Current, pack(id).telegramFreshness)
        assertEquals(7, pack(id).imageDataVersion)

        repository.offerWithheldSounds()
        assertEquals("offered once, not on every resume", 7, pack(id).imageDataVersion)
    }

    @Test
    fun nothingIsHeldBackFromAClientThatPlaysSounds() = runBlocking {
        val id = seedPack(PackOrigin.Created)
        clientsWithSounds = setOf("com.whatsapp")
        repository.recordWithheldSounds(id, "com.whatsapp.w4b")
        assertNull("no sounds to hold back", database.packDao().getPack(id)!!.soundsWithheldFrom)

        addFileSound(id, rows(id)[0])
        repository.recordWithheldSounds(id, "com.whatsapp.w4b")
        assertEquals("com.whatsapp.w4b", database.packDao().getPack(id)!!.soundsWithheldFrom)
        repository.recordWithheldSounds(id, "com.whatsapp")
        assertNull(database.packDao().getPack(id)!!.soundsWithheldFrom)
    }

    /** Just enough of the companion server for one set: its listing, and an
     * image for each sticker in it. */
    private class FakeStickerServer(
        private val setName: String,
        private val stableIds: List<String>,
        private val image: (Int) -> ByteArray,
    ) : AutoCloseable {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${socket.localPort}"

        init {
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    runCatching { client.use { respond(it.getInputStream().bufferedReader(), it.getOutputStream()) } }
                }
            }
        }

        private fun respond(request: java.io.BufferedReader, out: java.io.OutputStream) {
            val path = request.readLine().split(' ')[1].substringBefore('?')
            while (!request.readLine().isNullOrEmpty()) Unit
            val index = path.substringAfterLast("/fresh-", "").toIntOrNull()
            val (type, body) = if (index != null) {
                "image/png" to image(index)
            } else {
                val stickers = stableIds.mapIndexed { i, stable ->
                    StickerDto("fresh-$i", stable, 64, 64, 100, emoji = "🙂")
                }
                "application/json" to Gson().toJson(StickerSetDto(setName, "Sounds", stickers)).toByteArray()
            }
            out.write(
                "HTTP/1.1 200 OK\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                    .toByteArray(),
            )
            out.write(body)
            out.flush()
        }

        override fun close() = socket.close()
    }
}
