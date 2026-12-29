package com.royna.stickersftw.data

import com.royna.stickersftw.network.dto.StickerDto
import com.royna.stickersftw.network.dto.StickerSetDto

/** Computes a cheap, stable fingerprint of a Telegram sticker set's *full*
 * content (title + every sticker's stable identity and emoji, in order) so a
 * later re-fetch can detect drift. Telegram may rotate the downloadable
 * `file_id` for unchanged content; `file_unique_id` remains stable and is
 * preferred when the backend exposes it. */
object SourceSignature {
    fun compute(dto: StickerSetDto): String =
        (listOf(dto.title) + dto.stickers.map { "${identityOf(it)}:${it.emoji.orEmpty()}" }).joinToString("|")

    /** The saved name starts with the Telegram title. Use that prefix to
     * disambiguate a literal pipe in a title without parsing localized suffixes
     * or allocating all the sticker entries on every list refresh. */
    internal fun displayTitle(signature: String?, savedTitle: String): String? {
        if (signature.isNullOrBlank()) return null
        val prefix = signature.commonPrefixWith(savedTitle)
        return if (signature.getOrNull(prefix.length) == '|') prefix.takeIf { it.isNotBlank() }
        else signature.substringBefore('|', "").takeIf { it.isNotBlank() }
    }

    /** How many stickers the whole Telegram set had when [signature] was
     * saved, or null when that is not known. Each one is an entry behind the
     * title, whose own pipes do not count. Like [displayTitle], this runs for
     * every pack on every list refresh, so it does not take the text apart. */
    internal fun stickerCount(signature: String?, savedTitle: String): Int? {
        if (signature.isNullOrBlank()) return null
        val title = displayTitle(signature, savedTitle) ?: signature.substringBefore('|')
        return (title.length until signature.length).count { signature[it] == '|' }.takeIf { it > 0 }
    }

    /** Takes [suffix], the marker saved with a hand-picked import, back out
     * of [savedTitle], or returns null when it is not there. Only text after
     * the Telegram title counts, so a set that is itself called
     * "Cats (Custom)" is left alone. The marker is not always last: splitting
     * by type adds another suffix behind it. */
    internal fun withoutCustomSuffix(
        savedTitle: String,
        sourceTitle: String?,
        isCustomSelection: Boolean,
        suffix: String,
    ): String? {
        if (sourceTitle != null && savedTitle.startsWith(sourceTitle)) {
            val added = savedTitle.removePrefix(sourceTitle)
            return if (added.startsWith(suffix)) sourceTitle + added.removePrefix(suffix) else null
        }
        // Without a matching Telegram title to measure from, trust the ending
        // only on a row that is known to be a custom selection.
        return savedTitle.removeSuffix(suffix).takeIf { isCustomSelection && it != savedTitle && it.isNotBlank() }
    }

    /** Compatibility check for signatures written before direct Telegram
     * exposed `file_unique_id`. If the old download locators still match, the
     * caller can safely replace that legacy baseline with [compute]'s stable
     * representation without showing a false update prompt. */
    fun matches(dto: StickerSetDto, stored: String?): Boolean {
        if (stored == null) return false
        return compute(dto) == stored || computeWithDownloadLocators(dto) == stored
    }

    /** Returns the identity used by both signatures and field-level update
     * comparisons. [StickerDto.id] remains the download locator. */
    fun identityOf(sticker: StickerDto): String = sticker.stableId ?: sticker.id

    /** Matches a freshly fetched sticker against identities retained on a
     * local row. Checking both the normalized identity and current locator
     * covers direct/server backend switches as well as historical rows that
     * predate `file_unique_id` persistence. */
    fun matchesAnyStoredIdentity(sticker: StickerDto, storedIdentities: Set<String>): Boolean =
        identityOf(sticker) in storedIdentities || sticker.id in storedIdentities

    private fun computeWithDownloadLocators(dto: StickerSetDto): String =
        (listOf(dto.title) + dto.stickers.map { "${it.id}:${it.emoji.orEmpty()}" }).joinToString("|")

    /** Reads a signature back apart, so a stored one can be compared against
     * a fresh fetch field by field rather than just "same or not". Only
     * possible because the format kept each chosen identity and emoji instead
     * of hashing them -- a hash would be smaller and useless for this. */
    fun parse(signature: String?): Parsed? {
        if (signature.isNullOrBlank()) return null
        val parts = signature.split("|")
        val stickers = parts.drop(1).mapNotNull { entry ->
            val separator = entry.indexOf(':')
            if (separator < 0) null else Entry(entry.take(separator), entry.substring(separator + 1))
        }
        return Parsed(parts.first(), stickers)
    }

    data class Entry(val id: String, val emoji: String)

    data class Parsed(val title: String, val stickers: List<Entry>)
}
