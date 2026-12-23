package com.royna.stickersftw.whatsapp

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatsAppSoundSupportTest {
    private fun consumer(version: String?) =
        WhatsAppSoundSupport.supports(WhatsAppContract.CONSUMER_PACKAGE, version)

    private fun business(version: String?) =
        WhatsAppSoundSupport.supports(WhatsAppContract.BUSINESS_PACKAGE, version)

    @Test
    fun consumerFloorIsTheDocumentedVersion() {
        assertFalse(consumer("2.26.48.9"))
        assertTrue(consumer("2.26.48.10"))
        assertTrue(consumer("2.26.48.74"))
        assertTrue(consumer("2.27.1.2"))
        assertTrue(consumer("3.0"))
        assertFalse(consumer("2.25.99.99"))
    }

    /** 2.26.48.77 is past the documented floor and still rejects the whole
     * pack, which is the case the separate floor exists for. */
    @Test
    fun businessBuildsThatRejectSoundPacksAreNotOfferedThem() {
        assertFalse(business("2.26.48.77"))
        assertFalse(business("2.26.49.70"))
        assertTrue(business("2.26.49.71"))
        assertTrue(business("2.26.50.1"))
    }

    @Test
    fun componentsCompareAsNumbersNotText() {
        assertFalse(consumer("2.26.5.100"))
        assertTrue(consumer("2.26.100.1"))
        assertFalse(consumer("2.26.48"))
        assertTrue(consumer("2.26.49"))
    }

    @Test
    fun aSuffixDoesNotHideTheVersion() {
        assertTrue(consumer("2.26.48.10-beta"))
        assertTrue(consumer("2.26.49.3 (release)"))
    }

    @Test
    fun anythingUnrecognisedIsTreatedAsUnable() {
        assertFalse(consumer(null))
        assertFalse(consumer(""))
        assertFalse(consumer("unknown"))
        assertFalse(consumer("2..48"))
        assertFalse(WhatsAppSoundSupport.supports("com.example.whatsapp", "9.9.9.9"))
    }
}
