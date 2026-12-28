package com.royna.stickersftw.sync

/** What this device and the cloud agreed on the last time they matched. */
data class SyncBase(
    /** False once the pack has been deleted, or before it ever arrived. */
    val wasHere: Boolean,
    val remoteRev: String?,
    val localContent: String?,
    val localSettings: PackSettings?,
    /** Kept apart from [localContent] because a Telegram pack downloaded here
     * can describe itself a little differently from the record it came from. */
    val remoteContent: String?,
    val remoteSettings: PackSettings?,
    /** Removed here before it had downloaded. Says "not on this device"
     * rather than "delete it", since nobody here ever had it. */
    val hidden: Boolean = false,
)

data class LocalState(val content: String, val settings: PackSettings, val created: Boolean)

/** The single current record. [content] and [settings] are null for a deleted
 * pack. */
data class RemoteState(val rev: String, val content: String?, val settings: PackSettings?) {
    val deleted: Boolean get() = content == null
}

sealed interface SyncStep {
    /** Already agree. */
    data object Nothing : SyncStep

    /** Agree, but the notes about it are out of date. */
    data object Remember : SyncStep

    /** Neither side has the pack any more. */
    data object Forget : SyncStep

    data object SaveToCloud : SyncStep
    data object DeleteFromCloud : SyncStep
    data object DeleteHere : SyncStep

    /** Take the cloud's version, then [saveSettings] when this device's own
     * settings are newer. */
    data class TakeFromCloud(val settings: PackSettings, val saveSettings: Boolean) : SyncStep

    /** Same stickers, only the pin or update check moved. */
    data class ApplySettings(val settings: PackSettings, val save: Boolean) : SyncStep

    /** Both sides changed the pack itself since they last agreed. */
    data class Reconcile(val settings: PackSettings) : SyncStep
}

object SyncRules {
    /** Decides what to do about one pack.
     *
     * Two principles settle everything here. Only an explicit deletion record
     * deletes anything, so a cloud folder that was emptied, or that Drive
     * failed to list, is filled again rather than obeyed. And whenever one
     * side deleted what the other edited, the edit wins. */
    fun decide(base: SyncBase?, local: LocalState?, remote: RemoteState?): SyncStep =
        if (local == null) decideMissingHere(base, remote) else decidePresentHere(base, local, remote)

    private fun decideMissingHere(base: SyncBase?, remote: RemoteState?): SyncStep {
        if (remote == null) return if (base == null) SyncStep.Nothing else SyncStep.Forget
        val remoteChanged = remote.rev != base?.remoteRev
        if (base != null && base.wasHere) {
            return when {
                remote.deleted -> SyncStep.Remember
                remoteChanged && remote.content != base.remoteContent -> takeAsNew(remote)
                else -> SyncStep.DeleteFromCloud
            }
        }
        return when {
            !remoteChanged -> SyncStep.Nothing
            remote.deleted || base?.hidden == true -> SyncStep.Remember
            else -> takeAsNew(remote)
        }
    }

    private fun decidePresentHere(base: SyncBase?, local: LocalState, remote: RemoteState?): SyncStep {
        if (remote == null) return SyncStep.SaveToCloud
        val agreedBefore = base != null && base.wasHere && base.localContent != null
        val contentChangedHere = !agreedBefore || local.content != base.localContent
        val settingsChangedHere = agreedBefore && local.settings != base.localSettings
        if (remote.rev == base?.remoteRev) {
            return if (contentChangedHere || settingsChangedHere) SyncStep.SaveToCloud else SyncStep.Nothing
        }
        if (remote.deleted) {
            return if (contentChangedHere) SyncStep.SaveToCloud else SyncStep.DeleteHere
        }

        val remoteSettings = remote.settings ?: PackSettings()
        val settings = if (settingsChangedHere) local.settings else remoteSettings
        val contentChangedThere = !agreedBefore || remote.content != base.remoteContent
        return when {
            remote.content == local.content || !contentChangedHere && !contentChangedThere ->
                SyncStep.ApplySettings(settings, save = settings != remoteSettings)
            !contentChangedHere -> SyncStep.TakeFromCloud(settings, saveSettings = settings != remoteSettings)
            // The merged settings are written here first, so one save carries both.
            !contentChangedThere -> SyncStep.ApplySettings(settings, save = true)
            else -> SyncStep.Reconcile(settings)
        }
    }

    private fun takeAsNew(remote: RemoteState) =
        SyncStep.TakeFromCloud(remote.settings ?: PackSettings(), saveSettings = false)

    /** One saved record as listed, with what it says it replaces. */
    data class Head(val rev: String, val replaces: List<String>, val savedAtMillis: Long, val deleted: Boolean)

    /** The records nothing else has replaced, best first.
     *
     * More than one means devices saved at the same time. Every device has to
     * pick the same winner without asking the others, so the order uses only
     * what they all see: a surviving pack before a deletion, then the server's
     * time, then the name. Created packs keep the first save, because the
     * later one becomes a separate copy and that must happen once. Telegram
     * packs keep the last, because they are merged in place. */
    fun currentHeads(records: List<Head>, newestFirst: Boolean): List<Head> {
        val replaced = records.flatMap { it.replaces }.toSet()
        val byTime = if (newestFirst) {
            compareByDescending<Head> { it.savedAtMillis }
        } else {
            compareBy { it.savedAtMillis }
        }
        return records.filter { it.rev !in replaced }
            .distinctBy { it.rev }
            .sortedWith(compareBy<Head> { it.deleted }.then(byTime).thenBy { it.rev })
    }
}
