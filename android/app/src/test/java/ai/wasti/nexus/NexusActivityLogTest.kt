package ai.wasti.nexus

import org.junit.Assert.assertEquals
import org.junit.Test

class NexusActivityLogTest {
    @Test fun appendsOnlyMeaningfulNewActivity() {
        assertEquals(
            listOf("Connecting", "Waiting for model"),
            NexusActivityLog.append(listOf("Connecting"), "Waiting for model")
        )
    }

    @Test fun avoidsRepeatingTheCurrentActivity() {
        assertEquals(listOf("Waiting for model"), NexusActivityLog.append(listOf("Waiting for model"), "Waiting for model"))
    }

    @Test fun keepsOnlyTheMostRecentBoundedEvents() {
        val result = (1..20).fold(emptyList<String>()) { events, index ->
            NexusActivityLog.append(events, "Stage $index")
        }
        assertEquals(NexusActivityLog.MAX_EVENTS, result.size)
        assertEquals("Stage 13", result.first())
        assertEquals("Stage 20", result.last())
    }

    @Test fun ignoresBlankActivity() {
        assertEquals(listOf("Ready"), NexusActivityLog.append(listOf("Ready"), "  "))
    }
}
