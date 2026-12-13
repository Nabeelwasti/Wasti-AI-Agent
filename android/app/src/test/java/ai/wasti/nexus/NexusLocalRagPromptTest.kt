package ai.wasti.nexus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusLocalRagPromptTest {
    private fun hit(name: String, path: String, excerpt: String) = NexusFileHit(
        name = name, path = path, mime = "text/plain", sizeBytes = excerpt.length.toLong(),
        modifiedAt = 1L, excerpt = excerpt
    )

    @Test fun emptyEvidenceLeavesPromptUnchanged() {
        assertEquals("Explain this", NexusLocalRagPrompt.appendEvidence("Explain this", emptyList()))
    }

    @Test fun evidenceIncludesSourceAndUntrustedDataWarning() {
        val result = NexusLocalRagPrompt.appendEvidence(
            "Summarize my policy",
            listOf(hit("policy.txt", "/storage/emulated/0/Documents/policy.txt", "Employees receive annual leave."))
        )
        assertTrue(result.contains("policy.txt"))
        assertTrue(result.contains("/storage/emulated/0/Documents/policy.txt"))
        assertTrue(result.contains("Employees receive annual leave."))
        assertTrue(result.contains("untrusted source data"))
    }

    @Test fun duplicatePathsAreRemovedAndDocumentCountIsBounded() {
        val hits = listOf(
            hit("a.txt", "/a.txt", "first"),
            hit("a-copy.txt", "/a.txt", "duplicate"),
            hit("b.txt", "/b.txt", "second"),
            hit("c.txt", "/c.txt", "third"),
            hit("d.txt", "/d.txt", "fourth"),
            hit("e.txt", "/e.txt", "fifth"),
            hit("f.txt", "/f.txt", "sixth")
        )
        val result = NexusLocalRagPrompt.appendEvidence("Question", hits)
        assertTrue(result.contains("first"))
        assertTrue(!result.contains("duplicate"))
        assertTrue(result.contains("fifth"))
        assertTrue(!result.contains("sixth"))
    }

    @Test fun totalEvidenceIsBounded() {
        val hits = (1..10).map { hit("$it.txt", "/$it.txt", "x".repeat(2_000)) }
        val result = NexusLocalRagPrompt.appendEvidence("Question", hits)
        assertTrue(result.length - "Question".length <= NexusLocalRagPrompt.MAX_TOTAL_EVIDENCE_CHARS + 500)
    }

    @Test fun blankSourceFieldsAreNotIncluded() {
        val result = NexusLocalRagPrompt.appendEvidence(
            "Question",
            listOf(hit("", "/invalid", "secret"), hit("valid.txt", "/valid.txt", "valid"))
        )
        assertTrue(!result.contains("secret"))
        assertTrue(result.contains("valid"))
    }
}
