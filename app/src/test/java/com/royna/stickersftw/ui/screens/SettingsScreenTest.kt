package com.royna.stickersftw.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsScreenTest {
    @Test
    fun serverUrlRequiresAUsableHttpBase() {
        assertTrue(validServerUrl("http://10.0.2.2:8080"))
        assertTrue(validServerUrl(" https://example.org/bot/ "))
        assertFalse(validServerUrl("http://"))
        assertFalse(validServerUrl("https://example.org:99999"))
        assertFalse(validServerUrl("https://example.org/?query"))
        assertFalse(validServerUrl("https://example.org/#fragment"))
    }

    @Test
    fun telegramStartUrlAddsOnboardingPayload() {
        assertEquals(
            "https://t.me/StickersFTWBot?start=ftw_connect_v1",
            telegramStartUrl("StickersFTWBot"),
        )
    }

    @Test
    fun telegramStartUrlAcceptsDisplayUsername() {
        assertEquals(
            "https://t.me/StickersFTWBot?start=ftw_connect_v1",
            telegramStartUrl("@StickersFTWBot"),
        )
    }
}
