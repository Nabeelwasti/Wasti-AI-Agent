package ai.wasti.nexus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusConversationContextTest {
    @Test fun preservesChronologicalOrderAndKeepsOnlyRecentTurns() {
        val turns = (1..12).map { "user-$it" to "assistant-$it" }
        val bounded = NexusConversationContext.boundedHistory(turns, maxTurns = 3, maxChars = 10_000)
        assertEquals(listOf("user-10", "user-11", "user-12"), bounded.map { it.first })
        assertEquals(listOf("assistant-10", "assistant-11", "assistant-12"), bounded.map { it.second })
    }

    @Test fun enforcesTotalCharacterBudgetWithoutDroppingNewestTurn() {
        val turns = listOf(
            "old-question".repeat(100) to "old-answer".repeat(100),
            "recent-question" to "recent-answer"
        )
        val bounded = NexusConversationContext.boundedHistory(turns, maxTurns = 8, maxChars = 80)
        assertTrue(bounded.sumOf { it.first.length + it.second.length } <= 80)
        assertTrue(bounded.last().first.contains("recent-question"))
    }

    @Test fun localPromptPlacesHistoryBeforeCurrentRequestAndLabelsItAsReference() {
        val result = NexusConversationContext.appendHistory(
            "CURRENT REQUEST: explain the second option",
            listOf("What were the options?" to "Option A and option B.")
        )
        assertTrue(result.indexOf("What were the options?") < result.indexOf("CURRENT REQUEST"))
        assertTrue(result.contains("current request takes priority"))
        assertTrue(result.contains("Option A and option B."))
    }

    @Test fun localPromptAlwaysIncludesDirectHelpfulAssistantInstructions() {
        val result = NexusConversationContext.buildLocalPrompt("CURRENT REQUEST: explain this", emptyList())
        assertTrue(result.contains("Do not refuse ordinary, harmless questions without a specific reason."))
        assertTrue(result.contains("CURRENT REQUEST: explain this"))
    }

    @Test fun emptyHistoryDoesNotChangePrompt() {
        val prompt = "Answer this new question."
        assertEquals(prompt, NexusConversationContext.appendHistory(prompt, emptyList()))
    }

    @Test fun currentRequestIsNotDuplicatedInsideHistory() {
        val result = NexusConversationContext.appendHistory(
            "CURRENT REQUEST: new question",
            listOf("previous question" to "previous answer")
        )
        assertFalse(result.substringBefore("CURRENT REQUEST").contains("new question"))
    }
}
