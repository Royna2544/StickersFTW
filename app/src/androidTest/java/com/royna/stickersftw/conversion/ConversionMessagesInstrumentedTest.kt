package com.royna.stickersftw.conversion

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.royna.stickersftw.R
import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConversionMessagesInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun tooSmallPacksUseActualCountForPluralSelection() {
        for (count in 0 until SizeBudget.MIN_STICKERS) {
            val rejection = PackConversionPlanner.applyCountRules(List(count) { it }) as PlannerResult.Rejected
            assertEquals(
                context.resources.getQuantityString(
                    R.plurals.err_pack_too_few_stickers,
                    count,
                    count,
                    SizeBudget.MIN_STICKERS,
                ),
                rejection.message(context),
            )
        }
    }

    @Test
    fun encoderFailureKeepsLocalizedDetailsAndHidesRawDeviceErrors() {
        val known = EncodingFailure(R.string.err_webp_settings, 20, 4)
        val unknown = IllegalStateException("vendor codec error")
        assertEquals(
            context.getString(R.string.err_webp_settings, 20, 4),
            known.asEncodingFailure(context, R.string.err_encode_animated_webp).reason,
        )
        assertEquals(
            context.getString(R.string.err_encode_animated_webp),
            unknown.asEncodingFailure(context, R.string.err_encode_animated_webp).reason,
        )
    }

    @Test(expected = CancellationException::class)
    fun encodingCancellationIsNotAUserError() {
        CancellationException().asEncodingFailure(context, R.string.err_encode_video_device)
    }
}
