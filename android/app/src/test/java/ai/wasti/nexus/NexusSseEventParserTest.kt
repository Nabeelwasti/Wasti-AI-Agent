package ai.wasti.nexus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class NexusSseEventParserTest {
    @Test fun extractsOpenAiTextDelta() {
        assertEquals(
            "Hello",
            NexusSseEventParser.contentDelta("""{"choices":[{"delta":{"content":"Hello"}}]}""")
        )
    }

    @Test fun joinsTextPartsFromMultimodalContentDelta() {
        assertEquals(
            "Hello world",
            NexusSseEventParser.contentDelta("""{"choices":[{"delta":{"content":[{"type":"text","text":"Hello"},{"type":"text","text":" world"}]}}]}""")
        )
    }

    @Test fun ignoresDoneAndNonTextEvents() {
        assertNull(NexusSseEventParser.contentDelta("[DONE]"))
        assertNull(NexusSseEventParser.contentDelta("""{"choices":[{"delta":{"role":"assistant"}}]}"""))
    }

    @Test fun surfacesProviderErrorInsteadOfSilentlyDiscardingIt() {
        val error = assertThrows(IllegalStateException::class.java) {
            NexusSseEventParser.contentDelta("""{"error":{"message":"model overloaded"}}""")
        }
        assertEquals("Streaming provider error: model overloaded", error.message)
    }

    @Test fun reportsMalformedDataEvents() {
        val error = assertThrows(IllegalStateException::class.java) {
            NexusSseEventParser.contentDelta("{not-json}")
        }
        assertEquals("Streaming provider returned an invalid event payload.", error.message)
    }
}
