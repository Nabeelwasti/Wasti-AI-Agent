package ai.wasti.nexus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusIndexDeltaPlannerTest {
    @Test fun identifiesNewChangedUnchangedAndDeletedDocuments() {
        val previous = listOf(
            NexusIndexMetadata("/docs/keep.pdf", 100, 10, "a"),
            NexusIndexMetadata("/docs/change.txt", 200, 20, "b"),
            NexusIndexMetadata("/docs/delete.md", 300, 30, "c")
        )
        val current = listOf(
            NexusIndexMetadata("/docs/keep.pdf", 100, 10, "a"),
            NexusIndexMetadata("/docs/change.txt", 201, 20, "d"),
            NexusIndexMetadata("/docs/new.txt", 50, 5, "e")
        )
        val delta = NexusIndexDeltaPlanner.plan(previous, current)
        assertEquals(listOf("/docs/change.txt", "/docs/new.txt"), delta.changed.map { it.path })
        assertEquals(listOf("/docs/keep.pdf"), delta.unchanged.map { it.path })
        assertEquals(listOf("/docs/delete.md"), delta.removedPaths)
    }

    @Test fun treatsContentHashChangesAsChangesEvenWhenFileMetadataIsSame() {
        val previous = listOf(NexusIndexMetadata("/docs/a.txt", 10, 100, "old"))
        val current = listOf(NexusIndexMetadata("/docs/a.txt", 10, 100, "new"))
        val delta = NexusIndexDeltaPlanner.plan(previous, current)
        assertEquals(1, delta.changed.size)
        assertTrue(delta.unchanged.isEmpty())
    }

    @Test fun handlesEmptyIndexAndEmptyStorage() {
        assertEquals(1, NexusIndexDeltaPlanner.plan(emptyList(), listOf(
            NexusIndexMetadata("/docs/a.txt", 1, 1, "x")
        )).changed.size)
        assertTrue(NexusIndexDeltaPlanner.plan(emptyList(), emptyList()).changed.isEmpty())
    }
}
