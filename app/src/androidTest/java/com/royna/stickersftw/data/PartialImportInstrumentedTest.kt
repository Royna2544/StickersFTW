package com.royna.stickersftw.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.royna.stickersftw.R
import com.royna.stickersftw.data.local.AppDatabase
import com.royna.stickersftw.data.model.PackOperationProgress
import com.royna.stickersftw.model.PackStatus
import com.royna.stickersftw.network.TelegramBackendConfig
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PartialImportInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val repository = StickerPackRepository(context)
    private val packs = AppDatabase.getInstance(context).packDao()
    private val stickers = AppDatabase.getInstance(context).stickerDao()
    private val backend = TelegramBackendConfig.ServerUrl("http://127.0.0.1:18080")
    private val id = UUID.randomUUID().toString()

    @Before
    fun requireMock() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("mockBotServer") == "true")
    }

    @After
    fun cleanUp() = runBlocking { repository.deletePack(id) }

    @Test
    fun threeOfFourDownloadsSucceedWithWarning() = runBlocking {
        val result = repository.importAndConvert(id, backend, "PartialPack").last()
        val pack = checkNotNull(packs.getPack(id))
        assertEquals(PackOperationProgress.Complete(id), result)
        assertEquals(PackStatus.Ready.name, pack.status)
        assertEquals(3, pack.stickerCount)
        assertEquals(
            context.resources.getQuantityString(R.plurals.warn_stickers_not_downloaded, 1, 1),
            pack.warningMessage,
        )
    }

    @Test
    fun twoOfThreeDownloadsFailWithActualCount() = runBlocking {
        val result = repository.importAndConvert(id, backend, "ShortPack").last()
        val pack = checkNotNull(packs.getPack(id))
        val message = context.resources.getQuantityString(R.plurals.err_import_too_few_converted, 3, 2, 3, 3)
        assertEquals(PackOperationProgress.Failed(message), result)
        assertEquals(PackStatus.Failed.name, pack.status)
        assertEquals(2, pack.stickerCount)
        assertEquals(message, pack.errorMessage)
    }

    @Test
    fun noDownloadsKeepSpecificFailureAndReportZero() = runBlocking {
        val result = repository.importAndConvert(id, backend, "BrokenPack").last()
        val pack = checkNotNull(packs.getPack(id))
        val message = context.getString(R.string.err_no_stickers_downloaded)
        assertEquals(PackOperationProgress.Failed(message), result)
        assertEquals(PackStatus.Failed.name, pack.status)
        assertEquals(0, pack.stickerCount)
        assertEquals(message, pack.errorMessage)
    }

    @Test
    fun failedOverwritePreservesReadyPackRowsAndAssets() = runBlocking {
        val initial = repository.importAndConvert(id, backend, "PartialPack").last()
        assertEquals(PackOperationProgress.Complete(id), initial)
        val pack = checkNotNull(packs.getPack(id))
        val rows = stickers.getStickersOnce(id)
        fun assets() = File(context.filesDir, "packs/$id").walkTopDown()
            .filter { it.isFile }.associateWith { it.readBytes().toList() }
        val before = assets()
        assertTrue(before.isNotEmpty())

        // A rejected metadata fetch and a failed fourth download both leave
        // the same ready revision available, with no staged files left over.
        val missing = repository.importAndConvert(id, backend, "MissingPack").last()
        assertTrue(missing is PackOperationProgress.Failed)
        assertEquals(pack, packs.getPack(id))
        val retry = repository.importAndConvert(id, backend, "PartialPack").last()
        assertEquals(PackOperationProgress.Failed(context.getString(R.string.err_download_failed)), retry)
        assertEquals(pack, packs.getPack(id))
        assertEquals(rows, stickers.getStickersOnce(id))
        assertEquals(before, assets())
    }

    @Test
    fun customOverwriteUsesNewSelectionAndCommitsOnlyOnSuccess() = runBlocking {
        val selected = setOf("red", "green", "blue")
        suspend fun overwrite(ids: Set<String>) =
            repository.importAndConvertCustom(id, backend, "PartialPack", ids).last()
        assertEquals(PackOperationProgress.Complete(id), overwrite(selected))
        val pack = checkNotNull(packs.getPack(id))
        val rows = stickers.getStickersOnce(id)

        // Yellow is present in the preview but unavailable for download.
        // Replaying the previous selection would incorrectly succeed here.
        val failed = overwrite(setOf("red", "green", "yellow"))
        assertEquals(PackOperationProgress.Failed(context.getString(R.string.err_download_failed)), failed)
        assertEquals(pack, packs.getPack(id))
        assertEquals(rows, stickers.getStickersOnce(id))

        assertEquals(PackOperationProgress.Complete(id), overwrite(selected))
        val updated = checkNotNull(packs.getPack(id))
        assertEquals(StickerPackRepository.CUSTOM_PART_INDEX, updated.importPartIndex)
        assertEquals(pack.imageDataVersion + 1, updated.imageDataVersion)
        assertEquals(selected, stickers.getStickersOnce(id).map { it.remoteId }.toSet())
    }
}
