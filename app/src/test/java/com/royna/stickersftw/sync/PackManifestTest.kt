package com.royna.stickersftw.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PackManifestTest {
    private fun blob(seed: String) = Blob(sha256(seed.toByteArray()), seed.length.toLong())
    private val created = PackManifest(
        key = "created-1", rev = "0123456789abcdef",
        created = CreatedContent(
            title = "Cats", tray = blob("tray"), trayIndex = 0,
            stickers = listOf(
                CreatedSticker(blob("one"), "😀"),
                CreatedSticker(blob("two"), "😀,🐈", sound = ManifestSound(blob("meow"), "File", "meow.mp3")),
            ),
        ),
    )
    private val telegram = PackManifest(
        key = "telegram-cats-p0", rev = "0123456789abcdef",
        telegram = TelegramContent(setName = "Cats", source = "https://t.me/addstickers/Cats", title = "Cats"),
    )

    @Test
    fun survivesBeingSaved() {
        assertEquals(created, PackManifest.decode(created.encode()))
        assertEquals(telegram, PackManifest.decode(telegram.encode()))
        assertEquals(created.contentHash, PackManifest.decode(created.encode())?.contentHash)
        assertEquals(setOf("tray", "one", "two", "meow").map(::blob).toSet(), created.blobs)
    }

    @Test
    fun damagedOrForeignTextIsRefused() {
        listOf(
            "", "null", "[]", "{", "{}", "\"text\"",
            created.copy(key = "../../databases").encode(),
            created.copy(rev = "x").encode(),
            created.copy(telegram = telegram.telegram).encode(),
            created.copy(created = null).encode(),
            created.copy(created = created.created?.copy(stickers = emptyList())).encode(),
            created.copy(created = created.created?.copy(tray = Blob("abc", 3))).encode(),
            created.copy(created = created.created?.copy(tray = Blob(sha256(ByteArray(1)), 1L shl 40))).encode(),
            telegram.copy(telegram = telegram.telegram?.copy(setName = "a/b")).encode(),
            created.encode().replace("\"stickers\":[", "\"stickers\":null,\"x\":["),
            created.encode().replace("\"replaces\":[]", "\"replaces\":null"),
        ).forEach { assertNull(it, PackManifest.decode(it)) }
    }

    @Test
    fun newerFormatIsToldApartFromDamage() {
        assertThrows(NewerFormatException::class.java) {
            PackManifest.decode(created.copy(format = PackManifest.FORMAT + 1).encode())
        }
    }

    @Test
    fun aPackOnlyOnTelegramHasNoPicturesButNeedsItsSet() {
        val content = CreatedContent(
            title = "Cats", shortName = "cats", telegramSetName = "cats_by_bot", telegramIsCurrent = true,
            stickers = listOf(CreatedSticker(emojis = "😀", onTelegram = true), CreatedSticker(emojis = "🐈")),
        )
        val manifest = created.copy(created = content).let { it.copy(format = it.neededFormat) }
        assertEquals(manifest, PackManifest.decode(manifest.encode()))
        assertTrue(manifest.blobs.isEmpty())
        assertEquals("older versions are told to update", 2, manifest.format)
        assertEquals("and still read everything else", 1, created.neededFormat)

        fun decoded(content: CreatedContent) = PackManifest.decode(manifest.copy(created = content).encode())
        assertNull(decoded(content.copy(telegramSetName = null)))
        assertNull(decoded(content.copy(stickers = content.stickers + CreatedSticker(blob("one")))))
    }

    /** Devices compare these, so a new version must not see every pack that
     * is already synced as changed. */
    @Test
    fun hashesOfSavedPacksStayTheSame() {
        val content = CreatedContent(title = "A", stickers = listOf(CreatedSticker(Blob("ab", 1), "x")))
        assertEquals(
            sha256(
                """{"title":"A","animated":false,"stickers":[{"image":{"sha256":"ab","size":1},"emojis":"x","moving":false,"onTelegram":false}]}"""
                    .toByteArray(),
            ),
            PackManifest(created = content).contentHash,
        )
    }

    @Test
    fun whatTelegramDecidesIsNotAChange() {
        val content = checkNotNull(telegram.telegram)
        fun hash(content: TelegramContent) = telegram.copy(telegram = content).contentHash
        assertEquals(hash(content), hash(content.copy(title = "Cats 2", source = "cats", setName = "cats", stickerCount = 9)))
        assertNotEquals(hash(content), hash(content.copy(part = 1)))

        // The half of a split set follows the set; a hand-picked choice is the user's.
        val half = content.copy(part = -2, sourcePart = 0, selection = listOf("a", "b"))
        assertEquals(hash(half), hash(half.copy(selection = listOf("a", "b", "c"))))
        val picked = content.copy(part = -1, selection = listOf("a", "b"))
        assertEquals(hash(picked), hash(picked.copy(selection = listOf("b", "a"))))
        assertNotEquals(hash(picked), hash(picked.copy(selection = listOf("a", "c"))))

        val sound = TelegramSound("a", ManifestSound(blob("meow"), "File"))
        assertNotEquals(hash(content), hash(content.copy(sounds = listOf(sound))))
        assertTrue(content.sameStickersAs(content.copy(sounds = listOf(sound))))
    }

    @Test
    fun ownSoundsWinWhenMerging() {
        fun sound(sticker: String, seed: String) = TelegramSound(sticker, ManifestSound(blob(seed), "File"))
        val ours = TelegramContent(setName = "Cats", sounds = listOf(sound("a", "ours")))
        val theirs = TelegramContent(setName = "Cats", sounds = listOf(sound("a", "theirs"), sound("b", "theirs")))
        assertEquals(listOf(sound("a", "ours"), sound("b", "theirs")), ours.withSoundsFrom(theirs).sounds)
    }

    @Test
    fun fileNamesRoundTrip() {
        val name = CloudNames.manifest(created.key, created.rev)
        assertEquals(CloudNames.ManifestName(created.key, created.rev), CloudNames.parseManifest(name))
        assertEquals(blob("a").sha256, CloudNames.parseBlob(CloudNames.blob(blob("a").sha256)))
        listOf("pack.a.json", "pack.a/b.0123456789.json", "blob-xyz", CloudNames.TURNED_OFF, "").forEach {
            assertNull(CloudNames.parseManifest(it))
            assertNull(CloudNames.parseBlob(it))
        }
    }

    @Test
    fun settingsAreStoredCompactly() {
        for (pinned in listOf(true, false)) for (check in listOf(true, false)) {
            val settings = PackSettings(pinned, check)
            assertEquals(settings, decodeSettings(settings.encode()))
        }
        assertNull(decodeSettings(null))
    }
}
