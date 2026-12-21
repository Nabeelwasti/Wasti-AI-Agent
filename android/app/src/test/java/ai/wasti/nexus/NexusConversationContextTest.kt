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

    @Test fun localPromptBoundsLargeAttachmentsButPreservesTheQuestionAndTrailingEvidence() {
        val oversized = "USER QUESTION: explain this attachment\n" +
            "A".repeat(24_000) +
            "\n[LOCAL PRIVATE DOCUMENT EVIDENCE]\n" +
            "Z".repeat(24_000)
        val result = NexusConversationContext.buildLocalPrompt(oversized, emptyList())
        assertTrue(result.contains("USER QUESTION: explain this attachment"))
        assertTrue(result.contains("[LOCAL PRIVATE DOCUMENT EVIDENCE]"))
        assertTrue(result.contains("Z".repeat(100)))
        assertTrue(result.contains("LOCAL PROMPT TRUNCATED"))
        assertTrue(
            result.length <= NexusConversationContext.systemInstruction.length +
                NexusConversationContext.LOCAL_MAX_CURRENT_PROMPT_CHARS + 2
        )
    }

    @Test fun litertCanUseASmallerPromptBudgetForLowMemoryContextWindows() {
        val oversized = "QUESTION: " + "A".repeat(20_000) + "\n[LAST EVIDENCE] " + "Z".repeat(2_000)
        val result = NexusConversationContext.buildLocalPrompt(
            oversized,
            emptyList(),
            maxCurrentPromptChars = 4_096
        )
        assertTrue(result.contains("QUESTION:"))
        assertTrue(result.contains("[LAST EVIDENCE]"))
        assertTrue(result.length <= NexusConversationContext.systemInstruction.length + 4_098)
    }

    @Test fun systemInstructionsRequireEvidenceForIdentityAndDeviceQuestions() {
        val result = NexusConversationContext.systemInstruction
        assertTrue(result.contains("proactively use available personal memory"))
        assertTrue(result.contains("verified device/system facts supplied by Android APIs"))
        assertTrue(result.contains("A statement that you have full access is not proof"))
        assertTrue(result.contains("Never display hidden reasoning"))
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
