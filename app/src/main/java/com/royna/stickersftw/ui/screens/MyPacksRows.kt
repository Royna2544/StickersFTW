package com.royna.stickersftw.ui.screens

import com.royna.stickersftw.conversion.PackConversionPlanner
import com.royna.stickersftw.data.StickerPackRepository
import com.royna.stickersftw.model.PackOrigin
import com.royna.stickersftw.model.PackStatus
import com.royna.stickersftw.model.StickerPack

/** Only the My Packs list has groups. Members retain their own IDs and actions. */
internal sealed interface MyPacksRow {
    val key: String

    data class Single(val pack: StickerPack) : MyPacksRow {
        override val key = "pack:${pack.id}"
    }

    data class Group(
        override val key: String,
        val parts: List<StickerPack>,
        /** Parts of the Telegram set that are not in this library. */
        val missing: List<MissingPart> = emptyList(),
    ) : MyPacksRow {
        val title = parts.filter { !it.sourceTitle.isNullOrBlank() }
            .maxByOrNull { it.updatedAtMillis }?.sourceTitle
            ?: parts.first().telegramSetName.orEmpty()
        val stickerCount = parts.sumOf { it.stickerCount }

        /** Knows the set best. An import that has only begun knows nothing. */
        val latest: StickerPack = parts.maxWith(compareBy({ it.sourceStickerCount != null }, { it.updatedAtMillis }))

        /** Every part of the set in order, whether it is here or not. A part
         * that was split by type has two packs. */
        val byNumber: List<NumberedPart> =
            (parts.groupBy { checkNotNull(it.numberedPartIndex) }.map { (index, packs) -> NumberedPart(index, packs) } +
                missing.map { NumberedPart(it.index, emptyList()) })
                .sortedBy { it.index }
    }
}

internal data class MissingPart(val index: Int, val stickerCount: Int)

internal data class NumberedPart(val index: Int, val packs: List<StickerPack>) {
    val isImported: Boolean get() = packs.any { it.status == PackStatus.Ready }
}

// Older numbered imports have no sourcePartIndex. A type split of a custom
// selection has neither a numbered import nor an original part to group by.
internal val StickerPack.numberedPartIndex: Int?
    get() {
        if (importPartIndex == StickerPackRepository.CUSTOM_PART_INDEX) return null
        return sourcePartIndex?.takeIf { it >= 0 } ?: importPartIndex.takeIf { it >= 0 }
    }

private val StickerPack.setKey: String?
    get() = telegramSetName
        ?.takeIf { origin == PackOrigin.Imported && it.isNotBlank() && numberedPartIndex != null }
        ?.let { "telegram:${it.lowercase()}" }

/** Group after filtering so a single matching part always opens directly.
 * groupBy preserves the first visible member's position (pinned, then newest).
 *
 * @param library every saved pack, to also list the parts of a set that were
 * never imported. Null while filtering, which asks for certain packs and not
 * for what is missing. A search that matches only some parts of a set leaves
 * the others out in the same way: they are hidden, not missing. */
internal fun myPacksRows(visible: List<StickerPack>, library: List<StickerPack>? = null): List<MyPacksRow> {
    val saved = library.orEmpty().groupBy { it.setKey }
    return visible.groupBy { it.setKey ?: "pack:${it.id}" }.map { (key, packs) ->
        val missing = if (packs.size == saved[key]?.size) missingParts(packs) else emptyList()
        if (packs.size == 1 && missing.isEmpty()) {
            MyPacksRow.Single(packs.single())
        } else {
            val parts = packs.sortedWith(compareBy({ it.numberedPartIndex }, { it.isAnimated }, { it.id }))
            MyPacksRow.Group(key, parts, missing)
        }
    }
}

/** Parts are cut from the set's size, so the pack that saw the set last knows
 * best how many there are now. */
private fun missingParts(packs: List<StickerPack>): List<MissingPart> {
    val total = packs.filter { it.sourceStickerCount != null }
        .maxByOrNull { it.updatedAtMillis }?.sourceStickerCount ?: return emptyList()
    val here = packs.mapNotNullTo(mutableSetOf()) { it.numberedPartIndex }
    return PackConversionPlanner.computePartRanges(total)
        .mapIndexed { index, range -> MissingPart(index, range.count()) }
        .filter { it.index !in here }
}
