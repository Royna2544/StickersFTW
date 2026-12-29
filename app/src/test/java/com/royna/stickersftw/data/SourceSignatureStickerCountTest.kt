package com.royna.stickersftw.data

import com.royna.stickersftw.network.dto.StickerDto
import com.royna.stickersftw.network.dto.StickerSetDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SourceSignatureStickerCountTest {
    private fun signature(title: String, count: Int) = SourceSignature.compute(
        StickerSetDto(name = "cats", title = title, stickers = List(count) { StickerDto(id = "id$it", width = 512, height = 512, size = 1, emoji = "😀") }),
    )

    @Test
    fun countsTheWholeSet() {
        assertEquals(91, SourceSignature.stickerCount(signature("Cats", 91), "Cats (Part 2/4)"))
        assertEquals(1, SourceSignature.stickerCount(signature("Cats", 1), "Cats"))
    }

    @Test
    fun pipesInTheTitleAreNotStickers() {
        assertEquals(40, SourceSignature.stickerCount(signature("Cats | Dogs|", 40), "Cats | Dogs| (Part 1/2)"))
    }

    @Test
    fun unknownWithoutASignature() {
        assertNull(SourceSignature.stickerCount(null, "Cats"))
        assertNull(SourceSignature.stickerCount("", "Cats"))
        assertNull(SourceSignature.stickerCount("Cats", "Cats"))
    }
}
