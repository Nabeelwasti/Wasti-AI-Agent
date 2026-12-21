package ai.wasti.nexus

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusModelIdentityContextTest {
    @Test fun detectsDirectModelCreatorQuestions() {
        assertTrue(NexusModelIdentityContext.isCreatorQuestion("Who created you?"))
        assertTrue(NexusModelIdentityContext.isCreatorQuestion("Tell me about your creator"))
        assertTrue(NexusModelIdentityContext.isCreatorQuestion("Who is your developer?"))
        assertFalse(NexusModelIdentityContext.isCreatorQuestion("Who owns this phone?"))
    }

    @Test fun reportsCreatorOnlyWhenRegistryHasAnExactModelMatch() {
        val verified = NexusModelIdentityContext.format(
            "sample-model",
            NexusModelIdentity("sample-model", "Sample Model", "Example Research Lab", "https://example.org/model")
        )
        assertTrue(verified.contains("Example Research Lab"))
        val unknown = NexusModelIdentityContext.format("custom-provider-model", null)
        assertTrue(unknown.contains("Not verified"))
        assertTrue(unknown.contains("Do not infer"))
    }
}
