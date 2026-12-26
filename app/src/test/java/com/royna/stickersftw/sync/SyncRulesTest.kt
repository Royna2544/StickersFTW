package com.royna.stickersftw.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncRulesTest {
    private val plain = PackSettings()
    private val pinned = PackSettings(pinned = true)

    private fun base(
        content: String? = "a",
        settings: PackSettings? = plain,
        rev: String = "r1",
        wasHere: Boolean = true,
        remoteContent: String? = "a",
        hidden: Boolean = false,
    ) = SyncBase(wasHere, rev, content, settings, remoteContent, plain, hidden)

    private fun local(content: String = "a", settings: PackSettings = plain) = LocalState(content, settings, true)
    private fun remote(content: String? = "a", rev: String = "r1", settings: PackSettings = plain) =
        RemoteState(rev, content, settings.takeIf { content != null })

    @Test
    fun unchangedPackNeedsNothing() {
        assertEquals(SyncStep.Nothing, SyncRules.decide(base(), local(), remote()))
    }

    @Test
    fun oneSidedChangesGoTheOtherWay() {
        assertEquals(SyncStep.SaveToCloud, SyncRules.decide(null, local(), null))
        assertEquals(SyncStep.SaveToCloud, SyncRules.decide(base(), local("b"), remote()))
        assertEquals(SyncStep.SaveToCloud, SyncRules.decide(base(), local(settings = pinned), remote()))
        assertEquals(SyncStep.TakeFromCloud(plain, false), SyncRules.decide(null, null, remote()))
        assertEquals(SyncStep.TakeFromCloud(plain, false), SyncRules.decide(base(), local(), remote("b", "r2")))
        assertEquals(
            SyncStep.ApplySettings(pinned, save = false),
            SyncRules.decide(base(), local(), remote(rev = "r2", settings = pinned)),
        )
    }

    @Test
    fun changesToDifferentThingsAreBothKept() {
        // Edited there, pinned here.
        assertEquals(
            SyncStep.TakeFromCloud(pinned, saveSettings = true),
            SyncRules.decide(base(), local(settings = pinned), remote("b", "r2")),
        )
        // Edited here, pinned there.
        assertEquals(
            SyncStep.ApplySettings(pinned, save = true),
            SyncRules.decide(base(), local("b"), remote(rev = "r2", settings = pinned)),
        )
    }

    @Test
    fun editsOnBothSidesAreReconciledUnlessTheyMatch() {
        assertEquals(SyncStep.Reconcile(plain), SyncRules.decide(base(), local("b"), remote("c", "r2")))
        assertEquals(SyncStep.Reconcile(plain), SyncRules.decide(null, local("b"), remote("c", "r2")))
        assertEquals(
            SyncStep.ApplySettings(plain, save = false),
            SyncRules.decide(base(), local("b"), remote("b", "r2")),
        )
        assertEquals(
            SyncStep.ApplySettings(plain, save = false),
            SyncRules.decide(null, local(), remote()),
        )
    }

    @Test
    fun deletionsTravelButNeverOverAnEdit() {
        assertEquals(SyncStep.DeleteFromCloud, SyncRules.decide(base(), null, remote()))
        assertEquals(SyncStep.DeleteFromCloud, SyncRules.decide(base(), null, remote(rev = "r2", settings = pinned)))
        assertEquals(SyncStep.TakeFromCloud(plain, false), SyncRules.decide(base(), null, remote("b", "r2")))
        assertEquals(SyncStep.DeleteHere, SyncRules.decide(base(), local(), remote(null, "r2")))
        assertEquals(SyncStep.SaveToCloud, SyncRules.decide(base(), local("b"), remote(null, "r2")))
        // Never synced here, so nobody here agreed to lose it.
        assertEquals(SyncStep.SaveToCloud, SyncRules.decide(null, local(), remote(null, "r2")))
        assertEquals(SyncStep.Remember, SyncRules.decide(base(), null, remote(null, "r2")))
        assertEquals(SyncStep.Remember, SyncRules.decide(null, null, remote(null, "r2")))
    }

    @Test
    fun anEmptiedCloudFolderDeletesNothingAndIsFilledAgain() {
        assertEquals(SyncStep.SaveToCloud, SyncRules.decide(base(), local(), null))
        assertEquals(SyncStep.Forget, SyncRules.decide(base(), null, null))
    }

    @Test
    fun aPackTurnedDownHereStaysAwayWithoutBeingDeletedElsewhere() {
        val hidden = base(content = null, settings = null, wasHere = false, hidden = true)
        assertEquals(SyncStep.Nothing, SyncRules.decide(hidden, null, remote()))
        assertEquals(SyncStep.Remember, SyncRules.decide(hidden, null, remote("b", "r2")))
        // Until it is added here after all.
        assertEquals(SyncStep.SaveToCloud, SyncRules.decide(hidden, local(), remote()))
    }

    @Test
    fun aDeletedPackThatIsAddedAgainComesBack() {
        val gone = SyncBase(false, "r2", null, null, null, null)
        assertEquals(SyncStep.Nothing, SyncRules.decide(gone, null, remote(null, "r2")))
        assertEquals(SyncStep.SaveToCloud, SyncRules.decide(gone, local(), remote(null, "r2")))
        assertEquals(SyncStep.TakeFromCloud(plain, false), SyncRules.decide(gone, null, remote("a", "r3")))
    }

    /** Whatever the two devices do, syncing them in turn has to end with both
     * holding the same thing and nothing left to do. */
    @Test
    fun everyPairOfActionsSettles() {
        val actions = listOf<(LocalState?) -> LocalState?>(
            { it },
            { null },
            { it?.copy(content = "here") ?: local("here") },
            { it?.copy(settings = pinned) },
        )
        for (first in actions) for (second in actions) {
            val cloud = Cloud()
            val a = Device("a").apply { pack = local() }
            val b = Device("b")
            listOf(a, b, a).forEach { it.sync(cloud) }
            assertEquals(a.pack, b.pack)
            a.pack = first(a.pack)
            b.pack = second(b.pack)?.let { if (it.content == "here") it.copy(content = "there") else it }
            val wasEdited = listOf(a.pack, b.pack).any { it != null && it.content != "a" }
            repeat(4) { listOf(a, b).forEach { it.sync(cloud) } }
            assertEquals(a.pack, b.pack)
            assertEquals(0, a.sync(cloud) + b.sync(cloud))
            if (wasEdited) assertTrue("an edit was lost", a.pack != null)
        }
    }

    private class Cloud {
        var rev = 0
        var state: RemoteState? = null
        fun save(content: String?, settings: PackSettings?) {
            state = RemoteState("r${++rev}", content, settings)
        }
    }

    private class Device(val name: String) {
        var pack: LocalState? = null
        var base: SyncBase? = null

        private fun agree(cloud: Cloud) {
            val remote = checkNotNull(cloud.state)
            base = SyncBase(pack != null, remote.rev, pack?.content, pack?.settings, remote.content, remote.settings)
        }

        /** @return 1 when there was something to do. */
        fun sync(cloud: Cloud): Int {
            val step = SyncRules.decide(base, pack, cloud.state)
            when (step) {
                SyncStep.Nothing -> return 0
                SyncStep.Remember -> agree(cloud)
                SyncStep.Forget -> base = null
                SyncStep.SaveToCloud -> { cloud.save(pack!!.content, pack!!.settings); agree(cloud) }
                SyncStep.DeleteFromCloud -> { cloud.save(null, null); agree(cloud) }
                SyncStep.DeleteHere -> { pack = null; agree(cloud) }
                is SyncStep.ApplySettings -> {
                    pack = pack!!.copy(settings = step.settings)
                    if (step.save) cloud.save(pack!!.content, step.settings)
                    agree(cloud)
                }
                is SyncStep.TakeFromCloud -> {
                    pack = LocalState(cloud.state!!.content!!, step.settings, true)
                    if (step.saveSettings) cloud.save(pack!!.content, step.settings)
                    agree(cloud)
                }
                is SyncStep.Reconcile -> {
                    pack = LocalState(cloud.state!!.content!!, step.settings, true)
                    if (step.settings != cloud.state!!.settings) cloud.save(pack!!.content, step.settings)
                    agree(cloud)
                }
            }
            return 1
        }
    }

    @Test
    fun onlyRecordsNobodyReplacedCount() {
        val heads = SyncRules.currentHeads(
            listOf(
                SyncRules.Head("r1", emptyList(), 1, false),
                SyncRules.Head("r2", listOf("r1"), 2, false),
                SyncRules.Head("r3", listOf("r2", "r1"), 3, false),
            ),
            newestFirst = false,
        )
        assertEquals(listOf("r3"), heads.map { it.rev })
    }

    @Test
    fun simultaneousRecordsAreRankedTheSameEverywhere() {
        val records = listOf(
            SyncRules.Head("late", listOf("r1"), 30, false),
            SyncRules.Head("early", listOf("r1"), 20, false),
            SyncRules.Head("gone", listOf("r1"), 10, true),
            SyncRules.Head("early", listOf("r1"), 21, false),
        )
        for (shuffled in listOf(records, records.reversed(), records.shuffled())) {
            assertEquals(
                listOf("early", "late", "gone"),
                SyncRules.currentHeads(shuffled, newestFirst = false).map { it.rev }.let { revs ->
                    // Uploading the same record twice after a lost answer counts once.
                    assertEquals(revs.distinct(), revs)
                    revs
                },
            )
            assertEquals("late", SyncRules.currentHeads(shuffled, newestFirst = true).first().rev)
        }
    }
}
