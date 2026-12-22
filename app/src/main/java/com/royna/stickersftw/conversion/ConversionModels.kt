package com.royna.stickersftw.conversion

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import androidx.annotation.StringRes
import com.royna.stickersftw.R
import kotlin.coroutines.cancellation.CancellationException

internal fun PlannerResult.Rejected<*>.message(context: Context): String =
    context.resources.getQuantityString(R.plurals.err_pack_too_few_stickers, count, count, minimum)

/** Keep technical codec exceptions in the log. Only failures we can
 * describe with a localized message should override the fallback. */
internal class EncodingFailure(@StringRes val reason: Int, vararg val args: Any) : Exception()

internal fun Exception.asEncodingFailure(context: Context, @StringRes fallback: Int): ConversionOutcome.Failed {
    if (this is CancellationException) throw this
    if (this is EncodingFailure) return ConversionOutcome.Failed(context.getString(reason, *args))
    Log.w("StickerConversion", this)
    return ConversionOutcome.Failed(context.getString(fallback))
}

data class TimedFrame(val timestampMs: Long, val bitmap: Bitmap)

/** Decoded animation frames plus the intended complete playback duration.
 *
 * Duration is sequence-level state rather than something inferred from the
 * retained gaps: a decoder may omit frames and the size ladder deliberately
 * decimates them, but neither event is allowed to stretch or shorten the
 * loop. Null is reserved for still images or callers with no duration hint. */
data class TimedFrameSequence(
    val frames: List<TimedFrame>,
    val durationMs: Long? = null,
)
