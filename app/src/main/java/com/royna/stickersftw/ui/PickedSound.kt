package com.royna.stickersftw.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.royna.stickersftw.conversion.StickerSoundConverter
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** An audio file copied out of the picker, ready to play and to encode. */
data class PickedSound(
    val file: File,
    val label: String?,
    val durationMs: Long,
) {
    fun discard() {
        file.delete()
    }

    companion object {
        private const val DIRECTORY = "picked-sounds"

        /** Copied for the same reason picked media is: the grant belongs to
         * the picker's result, while the player and the encoder want to open
         * the file more than once and later. Null when it cannot be read or
         * has no audio in it. */
        suspend fun ingest(uri: Uri, context: Context): PickedSound? = withContext(Dispatchers.IO) {
            val directory = File(context.cacheDir, DIRECTORY)
            // One sound is chosen at a time, so anything still here was left
            // behind by a process that went away in the middle of choosing.
            directory.deleteRecursively()
            directory.mkdirs()
            val copy = File(directory, UUID.randomUUID().toString())
            var accepted = false
            try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    copy.outputStream().use { output -> input.copyTo(output) }
                } ?: return@withContext null
                val durationMs = StickerSoundConverter.durationMsOf(copy) ?: return@withContext null
                accepted = true
                PickedSound(copy, displayNameOf(uri, context), durationMs)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } finally {
                if (!accepted) copy.delete()
            }
        }

        private fun displayNameOf(uri: Uri, context: Context): String? =
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                ?.takeIf(String::isNotBlank)
    }
}

/** An audio file waiting for the user to choose which part of it to use. */
data class SoundRequest(
    val packId: String,
    val rowId: Long,
    val sound: PickedSound,
)
