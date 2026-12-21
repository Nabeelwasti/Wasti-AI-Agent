package ai.wasti.nexus

import org.junit.Assert.assertEquals
import org.junit.Test

class NexusResponseSanitizerTest {
    @Test fun removesCompleteHiddenReasoningBlocks() {
        assertEquals(
            "The answer is 42.",
            NexusResponseSanitizer.sanitize("<think>private reasoning</think>The answer is 42.")
        )
    }

    @Test fun removesUnclosedReasoningFromTheVisibleResponse() {
        assertEquals(
            "Visible answer.",
            NexusResponseSanitizer.sanitize("Visible answer. <think>unfinished private reasoning")
        )
    }

    @Test fun removesMultipleReasoningBlocksAndNormalizesWhitespace() {
        assertEquals(
            "First. Second.",
            NexusResponseSanitizer.sanitize("First. <think>one</think> Second. <think>two</think>")
        )
    }

    @Test fun leavesOrdinaryTextUnchanged() {
        assertEquals("A normal answer.", NexusResponseSanitizer.sanitize("A normal answer."))
    }

    @Test fun rejectsResponsesThatContainNoVisibleAnswerAfterSanitizing() {
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            NexusResponseSanitizer.requireVisibleResponse("", "Local GGUF model")
        }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            NexusResponseSanitizer.requireVisibleResponse("<think>private reasoning only</think>", "Local LiteRT-LM model")
        }
    }

    @Test fun returnsSanitizedVisibleTextFromAValidModelResponse() {
        assertEquals(
            "The answer is ready.",
            NexusResponseSanitizer.requireVisibleResponse(
                "<think>hidden</think>The answer is ready.",
                "Local model"
            )
        )
    }
}
