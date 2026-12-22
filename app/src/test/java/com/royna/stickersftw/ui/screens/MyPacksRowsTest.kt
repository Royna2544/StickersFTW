package com.royna.stickersftw.ui.screens

import com.royna.stickersftw.data.StickerPackRepository
import com.royna.stickersftw.model.PackOrigin
import com.royna.stickersftw.model.StickerPack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class MyPacksRowsTest {
    private val first = StickerPack(
        id = "first",
        title = "Cats (Part 1/3)",
        author = "@cats",
        origin = PackOrigin.Imported,
        stickerCount = 30,
        isAnimated = false,
        telegramSetName = "Cats",
        importPartIndex = 0,
        sourceTitle = "Cats",
        updatedAtMillis = 1,
    )
    private val third = first.copy(
        id = "third",
        title = "Gatos (Parte 3/3)",
        telegramSetName = "CATS",
        importPartIndex = 2,
        sourcePartIndex = 2,
        sourceTitle = "Gatos",
        updatedAtMillis = 2,
        stickerCount = 7,
        isPinned = true,
    )

    @Test
    fun `first visible member determines position but sheet uses original numbering`() {
        val unrelated = first.copy(id = "other", telegramSetName = "similar_title")
        val rows = myPacksRows(listOf(third, unrelated, first))
        val group = rows.first() as MyPacksRow.Group

        assertEquals(2, rows.size)
        assertEquals("Gatos", group.title)
        assertEquals(37, group.stickerCount)
        assertEquals(listOf(0, 2), group.parts.map { it.numberedPartIndex })
        assertSame(first, group.parts.first())
        assertSame(third, group.parts.last())
        assertEquals(MyPacksRow.Single(unrelated), rows.last())
        assertEquals(group.key, myPacksRows(listOf(first, third)).single().key)
    }

    @Test
    fun `a single matching part opens directly even when numbered`() {
        assertEquals(listOf(MyPacksRow.Single(third)), myPacksRows(listOf(third)))
        assertEquals(emptyList<MyPacksRow>(), myPacksRows(emptyList()))
    }

    @Test
    fun `custom selections remixes and missing identities remain independent`() {
        val independent = listOf(
            first,
            first.copy(id = "custom", importPartIndex = StickerPackRepository.CUSTOM_PART_INDEX),
            first.copy(id = "local", origin = PackOrigin.Created),
            first.copy(id = "no-set", telegramSetName = null),
            first.copy(id = "no-set-2", telegramSetName = " "),
            first.copy(id = "unknown-split", importPartIndex = StickerPackRepository.STATIC_SPLIT_PART_INDEX),
        )
        assertEquals(independent.map { MyPacksRow.Single(it) }, myPacksRows(independent))
    }

    @Test
    fun `type split retains both WhatsApp packs and their shared source part`() {
        val still = third.copy(id = "still", importPartIndex = StickerPackRepository.STATIC_SPLIT_PART_INDEX)
        val animated = third.copy(
            id = "animated",
            importPartIndex = StickerPackRepository.ANIMATED_SPLIT_PART_INDEX,
            isAnimated = true,
        )
        val group = myPacksRows(listOf(animated, still, first)).single() as MyPacksRow.Group
        assertEquals(listOf(first, still, animated), group.parts)
        assertEquals(listOf(0, 2, 2), group.parts.map { it.numberedPartIndex })

        val pair = myPacksRows(listOf(animated, still)).single() as MyPacksRow.Group
        assertEquals(listOf(still, animated), pair.parts)
    }

    @Test
    fun `missing original titles fall back to the set handle`() {
        val group = myPacksRows(listOf(first.copy(sourceTitle = null), third.copy(sourceTitle = " ")))
            .single() as MyPacksRow.Group
        assertEquals("Cats", group.title)
    }
}
