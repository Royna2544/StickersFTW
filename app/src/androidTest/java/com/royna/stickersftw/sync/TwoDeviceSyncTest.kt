package com.royna.stickersftw.sync

import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.royna.stickersftw.data.StickerPackRepository
import com.royna.stickersftw.data.model.PackOperationProgress
import com.royna.stickersftw.model.PackStatus
import com.royna.stickersftw.model.PickedMediaKind
import com.royna.stickersftw.model.StickerSoundSource
import java.io.File
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Two devices with the app's real database, files and Drive client, sharing
 * a stand-in for Drive. */
@RunWith(AndroidJUnit4::class)
class TwoDeviceSyncTest {
    private val base = InstrumentationRegistry.getInstrumentation().targetContext
    private val drive = FakeDrive()
    private val telegram = FakeTelegram()
    private val a = TestDevice(base, "a", drive.store())
    private val b = TestDevice(base, "b", drive.store())
    private val colors = listOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW)

    @After
    fun cleanUp() {
        listOf(a, b, drive, telegram).forEach { it.close() }
    }

    private suspend fun TestDevice.withSound(packId: String, index: Int, bytes: String = "meow"): Unit = file(
        packId, "sounds/$index-$bytes.opus",
    ).let { file ->
        file.parentFile?.mkdirs()
        file.writeText(bytes)
        val sticker = stickers(packId)[index]
        database.stickerDao().upsert(
            sticker.copy(soundPath = file.path, soundSource = StickerSoundSource.File.name, soundLabel = "$bytes.mp3"),
        )
    }

    private suspend fun assertInStep(vararg devices: TestDevice) {
        devices.forEach { it.sync() }
        val expected = devices.first().contents()
        devices.forEach { assertEquals(expected, it.contents()) }
        // Nothing left to do: one listing each, and not a byte written.
        val before = drive.files.map { it.id }
        devices.forEach { device ->
            val report = device.sync()
            assertEquals(SyncReport(cloudBytes = report.cloudBytes), report)
            assertFalse(device.store.hasUnsavedChanges())
        }
        assertEquals(before, drive.files.map { it.id })
    }

    // ---- Packs made in the app ----------------------------------------------

    @Test
    fun createdPackArrivesFinished() = runBlocking {
        val id = a.createPack("Cats", colors, moving = setOf(1), pinned = true)
        a.withSound(id, 2)
        assertTrue(a.store.hasUnsavedChanges())
        a.sync()
        b.sync()

        val pack = b.pack(id)
        assertEquals(PackStatus.Ready.name, pack.status)
        assertEquals("Cats", pack.title)
        assertTrue(pack.isPinned && pack.isAnimatedPack)
        assertFalse(pack.whatsappAdded)
        assertArrayEquals(File(a.pack(id).trayIconPath!!).readBytes(), File(pack.trayIconPath!!).readBytes())
        val (sent, received) = a.stickers(id) to b.stickers(id)
        assertEquals(received.first().rowId, pack.trayStickerRowId)
        sent.zip(received).forEach { (from, to) ->
            assertArrayEquals(File(from.convertedWhatsappPath!!).readBytes(), File(to.convertedWhatsappPath!!).readBytes())
            assertTrue(to.convertedWhatsappPath.startsWith(b.context.filesDir.path))
        }
        assertEquals("meow", File(received[2].soundPath!!).readText())
        assertEquals("meow.mp3", received[2].soundLabel)

        // A still can be cropped again here. The video stayed where it was.
        assertEquals(PickedMediaKind.Image, b.repository.editableStickerItem(id, received[0].rowId)?.kind)
        assertNull(b.repository.editableStickerItem(id, received[1].rowId))
        assertTrue(drive.files.none { it.content.utf8().startsWith("source of") })
        assertInStep(a, b)
    }

    @Test
    fun editingElsewhereKeepsTheSourcesHere() = runBlocking {
        val id = a.createPack("Cats", colors)
        assertInStep(a, b)
        val revision = a.pack(id).imageDataVersion
        val before = a.stickers(id)

        val there = b.stickers(id)
        assertTrue(b.repository.deleteSticker(id, there[3].rowId))
        assertTrue(b.repository.reorderStickers(id, listOf(there[2], there[0], there[1]).map { it.rowId }))
        assertTrue(b.repository.updateStickerEmojis(id, there[0].rowId, "🐈"))
        b.repository.finalizeLastPackEdit(id)
        b.sync()
        a.sync()

        val after = a.stickers(id)
        assertEquals(listOf(before[2], before[0], before[1]).map { it.rowId }, after.map { it.rowId })
        assertEquals(listOf(before[2], before[0], before[1]).map { it.originalFilePath }, after.map { it.originalFilePath })
        assertTrue(after.all { File(it.originalFilePath!!).isFile && File(it.convertedWhatsappPath!!).isFile })
        assertEquals("🐈", after[1].emojis)
        assertFalse("the removed sticker's files stay behind", File(before[3].originalFilePath!!).exists())
        assertEquals("WhatsApp has to be told", revision + 1, a.pack(id).imageDataVersion)
        assertInStep(a, b)
    }

    @Test
    fun pinningDoesNotDisturbWhatsApp() = runBlocking {
        val id = a.createPack("Cats", colors)
        assertInStep(a, b)
        val revision = b.pack(id).imageDataVersion
        a.repository.setPinned(id, true)
        a.sync()
        b.sync()
        assertTrue(b.pack(id).isPinned)
        assertEquals(revision, b.pack(id).imageDataVersion)
        assertInStep(a, b)
    }

    @Test
    fun bothEditsSurviveAsTwoPacks() = runBlocking {
        val id = a.createPack("Cats", colors)
        assertInStep(a, b)
        a.repository.updateStickerEmojis(id, a.stickers(id)[0].rowId, "🅰")
        b.repository.updateStickerEmojis(id, b.stickers(id)[0].rowId, "🐈")
        a.sync()
        b.sync()
        assertInStep(a, b)

        for (device in listOf(a, b)) {
            val packs = device.packs().sortedBy { it.title }
            assertEquals(listOf("Cats", "Cats (conflict copy)"), packs.map { it.title })
            assertEquals(id, packs[0].id)
            assertEquals(listOf("🅰", "🐈"), packs.map { device.stickers(it.id)[0].emojis })
        }
        // The copy was made where the edit was, so it has its sources.
        val copy = b.packs().single { it.id != id }
        assertTrue(b.stickers(copy.id).all { File(it.originalFilePath!!).isFile })
    }

    @Test
    fun savingAtTheSameMomentLosesNeither() = runBlocking {
        val id = a.createPack("Cats", colors)
        assertInStep(a, b)
        a.repository.updateStickerEmojis(id, a.stickers(id)[0].rowId, "🅰")
        b.repository.updateStickerEmojis(id, b.stickers(id)[0].rowId, "🐈")
        saveWithoutSeeing(b, first = a)
        assertEquals(2, drive.records("created-$id").size)
        assertInStep(b, a)
        for (device in listOf(a, b)) {
            assertEquals(
                setOf("Cats" to "🅰", "Cats (conflict copy)" to "🐈"),
                device.packs().map { it.title to device.stickers(it.id)[0].emojis }.toSet(),
            )
        }
        assertEquals(1, drive.records("created-$id").size)
    }

    @Test
    fun deletingTravelsAndAnEditOutlivesIt() = runBlocking {
        val gone = a.createPack("Gone", colors)
        val saved = a.createPack("Saved", colors.reversed())
        assertInStep(a, b)
        a.repository.deletePack(gone)
        a.repository.deletePack(saved)
        b.repository.updateStickerEmojis(saved, b.stickers(saved)[0].rowId, "🐈")
        a.sync()
        b.sync()
        assertInStep(a, b)
        assertEquals(setOf(saved), a.packIds())
        assertEquals(setOf(saved), b.packIds())
        assertFalse(b.file(gone, "").exists())
        assertEquals("🐈", a.stickers(saved)[0].emojis)
    }

    @Test
    fun anEmptiedFolderIsFilledAgain() = runBlocking {
        val id = a.createPack("Cats", colors)
        assertInStep(a, b)
        drive.clear()
        assertInStep(a, b)
        assertEquals(setOf(id), a.packIds())
        assertEquals(setOf(id), b.packIds())
        // One file going missing is put back by whoever has it.
        drive.remove(drive.blobs.first())
        b.sync()
        assertEquals(5, drive.blobs.size)
    }

    @Test
    fun deletingTheCloudCopyStopsTheOthers() = runBlocking {
        a.createPack("Cats", colors)
        assertInStep(a, b)
        a.engine.deleteCloudCopy()
        assertEquals(listOf(CloudNames.TURNED_OFF), drive.files.map { it.name })
        assertThrows(TurnedOffElsewhereException::class.java) { runBlocking { b.sync() } }
        assertEquals(1, b.packs().size)
        b.engine.clearTurnedOff()
        assertInStep(b, a)
    }

    @Test
    fun aPackBeingWorkedOnIsLeftAlone() = runBlocking {
        val id = a.createPack("Cats", colors)
        assertInStep(a, b)
        a.repository.updateStickerEmojis(id, a.stickers(id)[0].rowId, "🅰")
        a.sync()
        b.busyPack = id
        assertEquals(1, b.sync().skipped)
        assertEquals("🙂", b.stickers(id)[0].emojis)
        b.busyPack = null
        assertInStep(b, a)
    }

    @Test
    fun aFullDriveStillDelivers() = runBlocking {
        val arrives = a.createPack("Arrives", colors)
        a.sync()
        val waits = b.createPack("Waits", colors.reversed())
        drive.isFull = true
        assertTrue(b.sync().storageFull)
        assertEquals(setOf(arrives, waits), b.packIds())
        drive.isFull = false
        assertInStep(b, a)
    }

    @Test
    fun unusedFilesGoOnceTheyAreOldEnough() = runBlocking {
        val id = a.createPack("Cats", colors)
        a.withSound(id, 1)
        assertInStep(a, b)
        val all = drive.blobs.size
        assertTrue(a.repository.deleteSticker(id, a.stickers(id)[1].rowId))
        a.repository.finalizeLastPackEdit(id)
        assertInStep(a, b)
        assertEquals(all, drive.blobs.size)
        drive.now += 49L * 60 * 60 * 1000
        a.sync()
        assertEquals("a sticker and its sound", all - 2, drive.blobs.size)
        assertInStep(a, b)
    }

    /** A record sent twice because the first answer was lost used to stop
     * tidying for every pack until that one was edited again. */
    @Test
    fun aRepeatedRecordDoesNotStopTidying() = runBlocking {
        val edited = a.createPack("Edited", colors)
        val untouched = a.createPack("Untouched", listOf(Color.CYAN, Color.MAGENTA, Color.GRAY))
        assertInStep(a, b)
        val record = drive.files.single { it.name.startsWith("pack.created-$untouched.") }
        drive.store().upload(record.name, record.content.toByteArray(), PackManifest.MIME_TYPE)
        val blobs = drive.blobs.size
        assertTrue(a.repository.deleteSticker(edited, a.stickers(edited)[3].rowId))
        a.repository.finalizeLastPackEdit(edited)
        a.sync()
        assertEquals("every device has to keep the older one", listOf(record.id), drive.files.filter { it.name == record.name }.map { it.id })
        assertInStep(a, b)
        drive.now += 49L * 60 * 60 * 1000

        // Even while the copy cannot be deleted.
        drive.store().upload(record.name, record.content.toByteArray(), PackManifest.MIME_TYPE)
        drive.refuseToDelete = record.name
        a.sync()
        assertEquals(2, drive.files.count { it.name == record.name })
        assertEquals(blobs - 1, drive.blobs.size)
        drive.refuseToDelete = null
        assertInStep(a, b)
        assertEquals(1, drive.files.count { it.name == record.name })
    }

    private suspend fun TestDevice.createTelegramOnlyPack(pushed: Int, total: Int = 3): String {
        val id = createPack("Only on Telegram", colors.take(total)) { index, sticker ->
            File(sticker.convertedWhatsappPath!!).delete()
            sticker.copy(
                convertedWhatsappPath = null,
                convertedTelegramPath = file("t", "telegram/$index.bin").path.takeIf { index < pushed },
            )
        }
        database.packDao().upsert(
            pack(id).copy(
                trayIconPath = null, trayStickerRowId = null, pushShortName = "cats",
                telegramSetName = "cats_by_bot", telegramSyncedDataVersion = 1,
            ),
        )
        return id
    }

    @Test
    fun aPackMadeOnlyForTelegramIsListedElsewhereToo() = runBlocking {
        val id = a.createTelegramOnlyPack(pushed = 2)
        val before = a.stickers(id)
        assertTrue(a.store.hasUnsavedChanges())
        assertInStep(a, b)
        assertTrue("there is no picture to save", drive.blobs.isEmpty())
        val pack = b.pack(id)
        assertEquals(PackStatus.Ready.name, pack.status)
        assertEquals("cats_by_bot", pack.telegramSetName)
        assertEquals(a.pack(id).telegramSyncedDataVersion, pack.telegramSyncedDataVersion)
        assertEquals(listOf(true, true, false), b.stickers(id).map { it.convertedTelegramPath != null })

        // Finishing the upload needs the sources, so B must refuse to try.
        val refusal = b.repository.publishPack(id, pushToTelegram = true, addToWhatsapp = false, telegram.backend, "1").last()
        assertTrue(refusal is PackOperationProgress.Failed)
        assertEquals(PackStatus.Ready.name, b.pack(id).status)

        // The rest reaches Telegram from A, which keeps its sources.
        a.database.stickerDao().upsert(before[2].copy(convertedTelegramPath = a.file(id, "telegram/2.bin").path))
        assertInStep(a, b)
        assertTrue(b.stickers(id).all { it.convertedTelegramPath != null })
        assertEquals(before.map { it.originalFilePath }, a.stickers(id).map { it.originalFilePath })

        b.repository.deletePack(id)
        assertInStep(b, a)
        assertTrue(a.packs().isEmpty())
    }

    @Test
    fun whatWasPublishedIsNotForgottenAfterSyncWasOff() = runBlocking {
        val id = a.createTelegramOnlyPack(pushed = 1)
        assertInStep(a, b)
        a.store.reset(keepNotes = false)
        a.stickers(id).drop(1).forEach {
            a.database.stickerDao().upsert(it.copy(convertedTelegramPath = a.file(id, "telegram/x.bin").path))
        }
        assertInStep(a, b)
        assertTrue(a.stickers(id).all { it.convertedTelegramPath != null && it.originalFilePath != null })
        assertTrue(b.stickers(id).all { it.convertedTelegramPath != null })
        assertEquals(1, a.packs().size)
    }

    @Test
    fun aRecordFromANewerAppIsNotTouched() = runBlocking {
        val id = a.createPack("Cats", colors)
        a.sync()
        val record = drive.files.single { it.name.startsWith("pack.") }
        drive.remove(record)
        drive.store().upload(
            record.name, record.content.utf8().replace("\"format\":1", "\"format\":99").toByteArray(), "application/json",
        )
        assertEquals(1, b.sync().needsNewerApp)
        assertTrue(b.packs().isEmpty())
        assertTrue(drive.files.any { it.name == record.name && "\"format\":99" in it.content.utf8() })
        assertEquals(setOf(id), a.packIds())
    }

    /** Cuts the connection at every possible request, for good and with just
     * the answer lost, and expects the same end every time. */
    private fun interruptEverywhere(savedAtTheSameMoment: Boolean) = runBlocking {
        suspend fun scenario(step: Int, interrupt: (Int) -> Unit): Int {
            drive.clear()
            val round = "$step-${System.nanoTime()}"
            TestDevice(base, "x$round", drive.store()).use { x ->
                TestDevice(base, "y$round", drive.store()).use { y ->
                    val id = x.createPack("Cats", colors.take(3))
                    x.withSound(id, 0)
                    x.sync()
                    y.sync()
                    x.repository.updateStickerEmojis(id, x.stickers(id)[0].rowId, "🅰")
                    x.withSound(id, 1, "from x")
                    y.repository.updateStickerEmojis(id, y.stickers(id)[0].rowId, "🐈")
                    y.withSound(id, 2, "from y")
                    if (savedAtTheSameMoment) {
                        saveWithoutSeeing(y, first = x)
                        assertEquals(2, drive.records("created-$id").size)
                    } else {
                        x.sync()
                    }

                    drive.countRequests()
                    interrupt(step)
                    try {
                        y.sync()
                    } catch (_: CloudException) {
                    }
                    val used = drive.requests
                    drive.failFrom = Int.MAX_VALUE
                    drive.loseAnswerTo = -1
                    y.sync()
                    x.sync()
                    assertInStep(x, y)
                    val found = x.packs().sortedBy { it.title }.map { pack ->
                        val stickers = x.stickers(pack.id)
                        pack.title to stickers.map { it.emojis + it.soundPath?.let { path -> File(path).readText() }.orEmpty() }
                    }
                    assertEquals(
                        "after request $step",
                        listOf(
                            "Cats" to listOf("🅰meow", "🙂from x", "🙂"),
                            "Cats (conflict copy)" to listOf("🐈meow", "🙂", "🙂from y"),
                        ),
                        found,
                    )
                    return used
                }
            }
        }

        val requests = scenario(0) { }
        assertTrue("expected a busy sync, not $requests requests", requests >= 7)
        for (step in 0 until requests) scenario(step) { drive.failFrom = it }
        for (step in 0 until requests) scenario(step) { drive.loseAnswerTo = it }
    }

    /** [device] looks, then [first] looks and saves, then [device] saves. */
    private suspend fun saveWithoutSeeing(device: TestDevice, first: TestDevice) {
        drive.before = { kind ->
            if (kind == "POST /upload/drive") {
                drive.before = { }
                runBlocking { first.sync() }
            }
        }
        device.sync()
        drive.before = null
    }

    @Test
    fun anInterruptionWhileKeepingBothIsRecoveredFrom() = interruptEverywhere(savedAtTheSameMoment = false)

    @Test
    fun anInterruptionWhileSettlingIsRecoveredFrom() = interruptEverywhere(savedAtTheSameMoment = true)

    // ---- Packs from Telegram ----------------------------------------------------

    private suspend fun TestDevice.import(part: Int = 0): String {
        val id = "import-${java.util.UUID.randomUUID()}"
        val result = repository.importAndConvert(id, telegram.backend, telegram.setName, part).last()
        assertEquals(PackOperationProgress.Complete(id), result)
        return id
    }

    /** What the service does with the packs sync leaves waiting. */
    private suspend fun TestDevice.downloadWaiting(): List<PackOperationProgress> {
        val results = mutableListOf<PackOperationProgress>()
        val attempted = mutableSetOf<String>()
        while (true) {
            val next = store.nextDownload(attempted) ?: return results
            attempted += next.packId
            val result = repository.importFromOtherDevice(next.packId, telegram.backend, next.content).last()
            if (result is PackOperationProgress.Complete) store.finishDownload(next.packId)
            results += result
        }
    }

    @Test
    fun telegramPackTravelsAsALinkWithItsSounds() = runBlocking {
        val here = a.import()
        a.withSound(here, 1)
        a.withSound(here, 2)
        a.repository.setPinned(here, true)
        a.sync()
        assertEquals("only the sound, which both stickers share", 1, drive.blobs.size)

        b.sync()
        val waiting = b.packs().single()
        assertEquals(PackStatus.Waiting.name, waiting.status)
        assertEquals("Fake Cats", waiting.title)
        assertTrue(waiting.isPinned)
        // Another sync before it is downloaded changes nothing, here or there.
        assertInStep(a)
        b.sync()
        assertEquals(listOf(waiting), b.packs())

        val downloads = telegram.downloads
        assertEquals(listOf(PackOperationProgress.Complete(waiting.id)), b.downloadWaiting())
        assertEquals(4, telegram.downloads - downloads)
        val pack = b.pack(waiting.id)
        assertEquals(PackStatus.Ready.name, pack.status)
        assertTrue(pack.isPinned)
        val sounds = b.stickers(pack.id).map { sticker -> sticker.soundPath?.let { File(it).readText() } }
        assertEquals(listOf(null, "meow", "meow", null), sounds)
        assertNotEquals(b.stickers(pack.id)[1].soundPath, b.stickers(pack.id)[2].soundPath)
        assertInStep(a, b)
    }

    @Test
    fun theSameSetOnBothDevicesIsOnePack() = runBlocking {
        val here = a.import()
        val there = b.import()
        a.withSound(here, 0, "from a")
        b.withSound(there, 0, "from b")
        b.withSound(there, 1, "also b")
        a.sync()
        assertInStep(b, a)
        assertInStep(a, b)
        assertEquals(setOf(here), a.packIds())
        assertEquals(setOf(there), b.packIds())
        for ((device, id) in listOf(a to here, b to there)) {
            val sounds = device.stickers(id).map { sticker -> sticker.soundPath?.let { File(it).readText() } }
            assertEquals(listOf("from b", "also b", null, null), sounds)
        }
        assertEquals(1, drive.files.count { it.name.startsWith("pack.") })
    }

    @Test
    fun aPickedSelectionArrivesAsPicked() = runBlocking {
        val id = "picked"
        a.repository.importAndConvertCustom(id, telegram.backend, telegram.setName, setOf("file-0", "file-2", "file-3")).last()
        a.sync()
        // The set grew in the meantime.
        telegram.count = 6
        b.sync()
        b.downloadWaiting()
        val pack = b.packs().single()
        assertEquals(StickerPackRepository.CUSTOM_PART_INDEX, pack.importPartIndex)
        assertEquals(a.pack(id).title, pack.title)
        assertEquals(listOf("stable-0", "stable-2", "stable-3"), b.stickers(pack.id).map { it.remoteStableId })
        assertInStep(a, b)

        // Picking again replaces it on the other device too, which keeps
        // showing what it has until the new one is ready.
        a.repository.importAndConvertCustom(id, telegram.backend, telegram.setName, setOf("file-0", "file-1", "file-5")).last()
        a.sync()
        b.sync()
        assertEquals(PackStatus.Ready.name, b.pack(pack.id).status)
        assertEquals("stable-3", b.stickers(pack.id).last().remoteStableId)
        b.downloadWaiting()
        assertEquals(listOf("stable-0", "stable-1", "stable-5"), b.stickers(pack.id).map { it.remoteStableId })
        assertInStep(a, b)
    }

    @Test
    fun differentPicksFromOneSetStayDifferentPacks() = runBlocking {
        val picks = listOf(setOf("file-0", "file-1", "file-2"), setOf("file-1", "file-2", "file-3"))
        picks.forEachIndexed { index, pick ->
            a.repository.importAndConvertCustom("pick-$index", telegram.backend, telegram.setName, pick).last()
        }
        a.sync()
        b.sync()
        assertEquals(2, b.packs().size)
        assertEquals(2, b.downloadWaiting().size)
        assertEquals(
            picks.map { pick -> pick.map { it.replace("file", "stable") }.toSet() }.toSet(),
            b.packs().map { pack -> b.stickers(pack.id).map { it.remoteStableId }.toSet() }.toSet(),
        )
        assertInStep(a, b)
    }

    @Test
    fun aGrownSetIsNotMistakenForAnEdit() = runBlocking {
        val here = a.import()
        a.sync()
        telegram.count = 5
        b.sync()
        b.downloadWaiting()
        assertEquals(5, b.packs().single().stickerCount)
        assertInStep(b, a)
        assertEquals(4, a.pack(here).stickerCount)
    }

    @Test
    fun turningAWaitingPackDownDeletesItOnlyHere() = runBlocking {
        val here = a.import()
        a.sync()
        b.sync()
        b.repository.deletePack(b.packs().single().id)
        b.sync()
        a.sync()
        b.sync()
        assertEquals(setOf(here), a.packIds())
        assertTrue(b.packs().isEmpty())
        // Importing it here after all makes it an ordinary synced pack.
        val again = b.import()
        assertInStep(b, a)
        b.repository.deletePack(again)
        b.sync()
        a.sync()
        assertTrue(a.packs().isEmpty())
    }

    @Test
    fun aFailedDownloadIsRetriedByTheNextSync() = runBlocking {
        a.import()
        a.sync()
        b.sync()
        telegram.isDown = true
        assertTrue(b.downloadWaiting().single() is PackOperationProgress.Failed)
        val id = b.packs().single().id
        assertEquals(PackStatus.Failed.name, b.pack(id).status)
        assertNotNull(b.pack(id).errorMessage)
        assertTrue("not retried in a loop", b.downloadWaiting().isEmpty())
        telegram.isDown = false
        b.sync()
        assertEquals(PackStatus.Waiting.name, b.pack(id).status)
        assertEquals(listOf(PackOperationProgress.Complete(id)), b.downloadWaiting())
        assertInStep(a, b)
    }

    @Test
    fun deletedBeforeItWasDownloadedTakesTheWaitingPackAway() = runBlocking {
        val here = a.import()
        a.sync()
        b.sync()
        a.repository.deletePack(here)
        a.sync()
        b.sync()
        assertTrue(b.packs().isEmpty())
        assertInStep(a, b)
    }

    @Test
    fun turningOffAndOnAgainDeletesNothingElsewhere() = runBlocking {
        val kept = a.createPack("Kept", colors)
        val removedWhileOff = a.createPack("Removed while off", colors.reversed())
        a.import()
        a.sync()
        b.sync()
        assertEquals(3, b.packs().size)
        // Off: what had not arrived goes, what had stays.
        b.store.reset(keepNotes = true)
        assertEquals(setOf(kept, removedWhileOff), b.packIds())
        b.repository.deletePack(removedWhileOff)
        // On again.
        b.store.prepareToResume()
        b.sync()
        a.sync()
        assertEquals(3, a.packs().size)
        assertEquals(3, b.packs().size)
        assertTrue(removedWhileOff in b.packIds())
    }
}
