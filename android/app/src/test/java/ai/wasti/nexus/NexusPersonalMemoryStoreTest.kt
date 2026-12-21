package ai.wasti.nexus

import org.junit.Assert.assertEquals
import org.junit.Test

class NexusPersonalMemoryStoreTest {
    @Test fun identityQuestionRetrievesProfileNotesEvenWithoutTheWordOwner() {
        val notes = listOf(
            NexusPersonalMemoryNote("1", 1L, "I am studying instructional design and technology."),
            NexusPersonalMemoryNote("2", 2L, "My career includes HR, factory operations and graphic design."),
            NexusPersonalMemoryNote("3", 3L, "Remember to buy printer paper.")
        )
        val result = NexusPersonalMemoryStore.selectRelevantNotes(notes, "Tell me about the owner of this phone")
        assertEquals(2, result.size)
        assertEquals("My career includes HR, factory operations and graphic design.", result.first())
        assertEquals("I am studying instructional design and technology.", result.last())
    }

    @Test fun ordinaryQuestionsDoNotReceiveUnrelatedPersonalNotes() {
        val notes = listOf(NexusPersonalMemoryNote("1", 1L, "I study instructional design."))
        assertEquals(emptyList<String>(), NexusPersonalMemoryStore.selectRelevantNotes(notes, "Explain photosynthesis"))
    }
}
