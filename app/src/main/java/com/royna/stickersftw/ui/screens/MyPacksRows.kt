package com.royna.stickersftw.ui.screens

import com.royna.stickersftw.data.StickerPackRepository
import com.royna.stickersftw.model.PackOrigin
import com.royna.stickersftw.model.StickerPack

/** Only the My Packs list has groups. Members retain their own IDs and actions. */
internal sealed interface MyPacksRow {
    val key: String

    data class Single(val pack: StickerPack) : MyPacksRow {
        override val key = "pack:${pack.id}"
    }

    data class Group(override val key: String, val parts: List<StickerPack>) : MyPacksRow {
        val title = parts.filter { !it.sourceTitle.isNullOrBlank() }
            .maxByOrNull { it.updatedAtMillis }?.sourceTitle
            ?: parts.first().telegramSetName.orEmpty()
        val stickerCount = parts.sumOf { it.stickerCount }
    }
}

// Older numbered imports have no sourcePartIndex. A type split of a custom
// selection has neither a numbered import nor an original part to group by.
internal val StickerPack.numberedPartIndex: Int?
    get() {
        if (importPartIndex == StickerPackRepository.CUSTOM_PART_INDEX) return null
        return sourcePartIndex?.takeIf { it >= 0 } ?: importPartIndex.takeIf { it >= 0 }
    }

/** Group after filtering so a single matching part always opens directly.
 * groupBy preserves the first visible member's position (pinned, then newest). */
internal fun myPacksRows(visible: List<StickerPack>): List<MyPacksRow> =
    visible.groupBy { pack ->
        val set = pack.telegramSetName
        if (pack.origin == PackOrigin.Imported && !set.isNullOrBlank() && pack.numberedPartIndex != null) {
            "telegram:${set.lowercase()}"
        } else {
            "pack:${pack.id}"
        }
    }.map { (key, packs) ->
        if (packs.size == 1) {
            MyPacksRow.Single(packs.single())
        } else {
            val parts = packs.sortedWith(compareBy({ it.numberedPartIndex }, { it.isAnimated }, { it.id }))
            MyPacksRow.Group(key, parts)
        }
    }
