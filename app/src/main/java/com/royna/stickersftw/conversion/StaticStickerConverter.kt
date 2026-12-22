package com.royna.stickersftw.conversion

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import com.royna.stickersftw.R
import com.royna.stickersftw.model.MediaCrop
import java.io.ByteArrayOutputStream
import java.io.File

/** Static-image conversion for both destinations: WhatsApp wants an exact
 * 512x512 square; Telegram wants the longer side exactly 512 with aspect
 * preserved. Both step down WEBP quality until the size budget is met. */
object StaticStickerConverter {
    fun convert(context: Context, input: File, output: File, targetPx: Int, maxBytes: Int): ConversionOutcome {
        val source = BitmapFactory.decodeFile(input.absolutePath)
            ?: return ConversionOutcome.Failed(context.getString(R.string.err_decode_image))
        val square = BitmapPrep.fitSquareWithPadding(source, targetPx)
        return compressWithBudget(context, square, output, maxBytes)
    }

    fun convertAspectPreserving(
        context: Context,
        input: File,
        output: File,
        targetLongSidePx: Int,
        maxBytes: Int,
        crop: MediaCrop? = null,
    ): ConversionOutcome {
        val source = BitmapFactory.decodeFile(input.absolutePath)
            ?: return ConversionOutcome.Failed(context.getString(R.string.err_decode_image))
        val scaled = BitmapPrep.aspectScale(BitmapPrep.crop(source, crop), targetLongSidePx)
        return compressWithBudget(context, scaled, output, maxBytes)
    }

    fun compressWithBudget(context: Context, bitmap: Bitmap, output: File, maxBytes: Int): ConversionOutcome {
        output.parentFile?.mkdirs()

        var lastBytes: ByteArray? = null
        for (quality in SizeBudget.QUALITY_STEPS) {
            val bytes = compressToBytes(bitmap, quality)
            lastBytes = bytes
            if (bytes.size <= maxBytes) {
                output.writeBytes(bytes)
                return ConversionOutcome.Success(bytes.size)
            }
        }

        val bytes = lastBytes ?: return ConversionOutcome.Failed(context.getString(R.string.err_encode_image))
        output.writeBytes(bytes)
        return ConversionOutcome.Success(
            bytes.size,
            warning = context.getString(R.string.warn_sticker_too_large, bytes.size / 1024, maxBytes / 1024),
        )
    }

    private fun compressToBytes(bitmap: Bitmap, quality: Int): ByteArray {
        val stream = ByteArrayOutputStream()
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }
        bitmap.compress(format, quality, stream)
        return stream.toByteArray()
    }
}
