package com.royna.stickersftw.sync

import com.google.gson.Gson
import com.google.gson.JsonParseException
import java.io.File
import java.security.MessageDigest

/** What one pack looked like on the device that saved it.
 *
 * A saved record never changes. Every save is a new file that names the ones
 * it [replaces], which is how a device that was away can tell an old record
 * from an edit it has not seen, and how two edits made at the same time both
 * survive until something decides between them.
 *
 * Exactly one of [telegram] and [created] is set, or neither when [deleted].
 * A Telegram pack is only a link and choices, because every device can fetch
 * the artwork from Telegram itself. A created pack exists nowhere else, so its
 * finished stickers are stored next to the record as blobs. */
data class PackManifest(
    val format: Int = 1,
    val key: String = "",
    val rev: String = "",
    val replaces: List<String> = emptyList(),
    val deleted: Boolean = false,
    /** Only for ordering the pack list. Not part of what counts as a change. */
    val createdAtMillis: Long = 0L,
    val updatedAtMillis: Long = 0L,
    val settings: PackSettings = PackSettings(),
    val telegram: TelegramContent? = null,
    val created: CreatedContent? = null,
) {
    val contentHash: String
        get() = when {
            telegram != null -> hashOf(telegram.identity())
            created != null -> hashOf(created)
            else -> ""
        }

    val settingsHash: String get() = settings.hash

    val blobs: Set<Blob>
        get() = buildSet {
            telegram?.sounds?.forEach { add(it.sound.blob) }
            created?.let { content ->
                content.tray?.let(::add)
                content.stickers.forEach { sticker ->
                    sticker.image?.let(::add)
                    sticker.sound?.let { add(it.blob) }
                }
            }
        }

    /** Drive files here are private to this app, but a damaged one must not
     * turn into a crash or a path outside the pack's folder. */
    private fun isValid(): Boolean =
        isValidKey(key) && isValidRev(rev) && replaces.all(::isValidRev) &&
            (deleted || (telegram != null) != (created != null)) &&
            blobs.all { it.isValid } &&
            telegram?.setName?.let(SET_NAME::matches) != false &&
            created?.isValid() != false

    /** The oldest format that can hold this, so that a device still on an
     * older version is only turned away from what it could not read. */
    val neededFormat: Int get() = if (created?.isOnlyOnTelegram == true) FORMAT else 1

    fun encode(): String = GSON.toJson(this)

    companion object {
        /** 2 added created packs that are only on Telegram. */
        const val FORMAT = 2
        const val MIME_TYPE = "application/json"

        /** @return null when the text is damaged.
         * @throws NewerFormatException when it is from a newer app. */
        fun decode(text: String): PackManifest? {
            val manifest = try {
                GSON.fromJson(text, PackManifest::class.java)
            } catch (_: JsonParseException) {
                null
            } ?: return null
            if (manifest.format > FORMAT) throw NewerFormatException()
            // Gson fills fields by reflection, so an explicit null can sit in
            // a property Kotlin calls non-null.
            return try {
                manifest.takeIf { it.isValid() }
            } catch (_: NullPointerException) {
                null
            }
        }

        private val KEY = Regex("[A-Za-z0-9_-]{1,160}")
        private val REV = Regex("[a-f0-9]{8,64}")
        private val SET_NAME = Regex("[A-Za-z0-9_]{1,128}")

        fun isValidKey(key: String) = KEY.matches(key)
        fun isValidRev(rev: String) = REV.matches(rev)
    }
}

/** The record is from a newer app that may store more than this one
 * understands. It must be neither applied nor replaced. */
class NewerFormatException : Exception()

data class PackSettings(
    val pinned: Boolean = false,
    val checkForUpdates: Boolean = true,
) {
    val hash: String get() = hashOf(this)
}

/** Content-addressed file: the name is its SHA-256, so the same picture is
 * stored once and a download can be checked. */
data class Blob(val sha256: String = "", val size: Long = 0L) {
    val isValid: Boolean get() = SHA256.matches(sha256) && size in 1..MAX_BYTES

    companion object {
        /** Well above any sticker, tray or sound the app makes. */
        const val MAX_BYTES = 4L * 1024 * 1024
        private val SHA256 = Regex("[a-f0-9]{64}")

        fun of(file: File) = Blob(sha256(file), file.length())
    }
}

data class ManifestSound(
    val blob: Blob = Blob(),
    val source: String = "",
    val label: String? = null,
)

data class TelegramContent(
    val setName: String = "",
    /** What the user typed or pasted; may be a link. */
    val source: String = "",
    /** Shown until the set has been downloaded. */
    val title: String = "",
    val stickerCount: Int = 0,
    /** Part number, or one of the negative custom/split markers. */
    val part: Int = 0,
    val sourcePart: Int? = null,
    /** Telegram identities of the stickers, for anything but a plain part. */
    val selection: List<String> = emptyList(),
    val sounds: List<TelegramSound> = emptyList(),
) {
    /** The half of a set that was split by type follows the set, so which
     * stickers it holds may differ between devices without anyone having
     * changed it. A hand-picked selection only changes when picked again. */
    val isOwnSelection: Boolean get() = selection.isNotEmpty() && sourcePart == null

    /** Without the parts Telegram decides. */
    internal fun identity() = copy(
        setName = setName.lowercase(),
        source = "",
        title = "",
        stickerCount = 0,
        selection = if (isOwnSelection) selection.sorted() else emptyList(),
        sounds = sounds.sortedBy { it.sticker },
    )

    fun sameStickersAs(other: TelegramContent): Boolean =
        identity().copy(sounds = emptyList()) == other.identity().copy(sounds = emptyList())

    /** [other]'s sounds fill in where this has none. */
    fun withSoundsFrom(other: TelegramContent): TelegramContent {
        val own = sounds.map { it.sticker }.toSet()
        return copy(sounds = sounds + other.sounds.filter { it.sticker !in own })
    }
}

data class TelegramSound(
    val sticker: String = "",
    val sound: ManifestSound = ManifestSound(),
)

data class CreatedContent(
    val title: String = "",
    val animated: Boolean = false,
    val stickers: List<CreatedSticker> = emptyList(),
    val tray: Blob? = null,
    val trayIndex: Int? = null,
    /** Name chosen for a Telegram set, whether or not it exists yet. */
    val shortName: String? = null,
    val telegramSetName: String? = null,
    /** Whether the Telegram set still shows this content. Null when the app
     * does not know, which it treats as an unfinished upload. */
    val telegramIsCurrent: Boolean? = null,
) {
    /** Published to Telegram without being made for WhatsApp. The app has no
     * finished picture of such stickers to save or show, so what travels is
     * what it lists: the pack, its set, and which stickers made it there. */
    val isOnlyOnTelegram: Boolean get() = stickers.none { it.image != null }

    internal fun isValid(): Boolean = stickers.isNotEmpty() &&
        if (isOnlyOnTelegram) telegramSetName != null else stickers.all { it.image != null }
}

data class CreatedSticker(
    /** Null only in a pack that has nothing but its Telegram set; see
     * [CreatedContent.isOnlyOnTelegram]. */
    val image: Blob? = null,
    val emojis: String = "",
    /** Made from a video or an animation. */
    val moving: Boolean = false,
    val onTelegram: Boolean = false,
    val sound: ManifestSound? = null,
)

/** How cloud files are named. */
internal object CloudNames {
    /** Left behind when the cloud copy is deleted, so that the other devices
     * stop instead of putting everything back. */
    const val TURNED_OFF = "sync-off.json"

    fun manifest(key: String, rev: String) = "pack.$key.$rev.json"
    fun blob(sha256: String) = "blob-$sha256"

    data class ManifestName(val key: String, val rev: String)

    fun parseManifest(name: String): ManifestName? =
        MANIFEST.matchEntire(name)?.destructured?.let { (key, rev) -> ManifestName(key, rev) }
            ?.takeIf { PackManifest.isValidKey(it.key) && PackManifest.isValidRev(it.rev) }

    fun parseBlob(name: String): String? =
        name.removePrefix("blob-").takeIf { it != name && Blob(it, 1).isValid }

    private val MANIFEST = Regex("""pack\.([^.]+)\.([^.]+)\.json""")
}

private val GSON = Gson()

private fun hashOf(value: Any): String = sha256(GSON.toJson(value).toByteArray())

internal fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

internal fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().toHex()
}

private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
