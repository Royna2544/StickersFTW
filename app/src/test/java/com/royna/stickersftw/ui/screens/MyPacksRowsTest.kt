package com.royna.stickersftw.ui.screens

import com.royna.stickersftw.data.StickerPackRepository
import com.royna.stickersftw.model.PackOrigin
import com.royna.stickersftw.model.PackStatus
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
        status = PackStatus.Ready,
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

    private fun parts(vararg packs: StickerPack, library: List<StickerPack>? = packs.toList()): MyPacksRow =
        myPacksRows(packs.toList(), library).single()

    @Test
    fun `one imported part lists the rest of its set`() {
        val group = parts(third.copy(sourceStickerCount = 91)) as MyPacksRow.Group
        // 91 stickers are cut into 23, 23, 23 and 22.
        assertEquals(listOf(MissingPart(0, 23), MissingPart(1, 23), MissingPart(3, 22)), group.missing)
        assertEquals(listOf(0, 1, 2, 3), group.byNumber.map { it.index })
        assertEquals(listOf(false, false, true, false), group.byNumber.map { it.isImported })
        assertEquals(7, group.stickerCount)
    }

    @Test
    fun `a part that is not finished is neither missing nor imported`() {
        val importing = first.copy(status = PackStatus.Downloading, sourceTitle = null, updatedAtMillis = 9)
        val group = parts(importing, third.copy(sourceStickerCount = 75, status = PackStatus.Ready)) as MyPacksRow.Group
        assertEquals(listOf(1), group.missing.map { it.index })
        assertEquals(listOf(false, false, true), group.byNumber.map { it.isImported })
        assertEquals(third.id, group.latest.id)
    }

    @Test
    fun `complete and single part sets have nothing missing`() {
        val whole = first.copy(sourceStickerCount = 30)
        assertEquals(MyPacksRow.Single(whole), parts(whole))
        val both = parts(first.copy(sourceStickerCount = 60), third.copy(sourceStickerCount = 60, sourcePartIndex = 1))
        assertEquals(emptyList<MissingPart>(), (both as MyPacksRow.Group).missing)
    }

    @Test
    fun `type split halves are one part`() {
        val halves = arrayOf(
            third.copy(id = "still", importPartIndex = StickerPackRepository.STATIC_SPLIT_PART_INDEX, sourceStickerCount = 75),
            third.copy(id = "animated", importPartIndex = StickerPackRepository.ANIMATED_SPLIT_PART_INDEX, sourceStickerCount = 75),
        )
        val group = parts(*halves) as MyPacksRow.Group
        assertEquals(listOf(0, 1), group.missing.map { it.index })
        assertEquals(listOf(0, 0, 2), group.byNumber.map { it.packs.size })
    }

    @Test
    fun `the part imported last knows how big the set is now`() {
        val old = first.copy(sourceStickerCount = 60, updatedAtMillis = 1)
        val new = third.copy(sourceStickerCount = 120, updatedAtMillis = 2)
        assertEquals(listOf(1, 3), (parts(old, new) as MyPacksRow.Group).missing.map { it.index })
        // The set shrank, and the third part is all that is left of what it was.
        val shrunk = parts(old.copy(updatedAtMillis = 3), new) as MyPacksRow.Group
        assertEquals(listOf(0, 1, 2), shrunk.byNumber.map { it.index })
    }

    @Test
    fun `parts hidden by a filter or search are not called missing`() {
        val one = first.copy(sourceStickerCount = 91)
        val other = third.copy(sourceStickerCount = 91)
        assertEquals(MyPacksRow.Single(one), parts(one, library = null))
        assertEquals(MyPacksRow.Single(one), parts(one, library = listOf(one, other)))
    }

    @Test
    fun `a hand picked selection does not call for its set`() {
        val picked = first.copy(importPartIndex = StickerPackRepository.CUSTOM_PART_INDEX, sourceStickerCount = 91)
        assertEquals(MyPacksRow.Single(picked), parts(picked))
    }

    @Test
    fun `missing original titles fall back to the set handle`() {
        val group = myPacksRows(listOf(first.copy(sourceTitle = null), third.copy(sourceTitle = " ")))
            .single() as MyPacksRow.Group
        assertEquals("Cats", group.title)
    }
}
