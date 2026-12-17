package ai.wasti.nexus

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NexusAgentToolRuntimeTest {
    @Test
    fun localToolCatalogueExposesOnlyTheExpectedAllowlistedTools() {
        val definitions = NexusAgentToolRuntime.definitions(localOnly = true)

        assertEquals(15, definitions.length())
        for (index in 0 until definitions.length()) {
            val function = definitions.getJSONObject(index).getJSONObject("function")
            assertTrue(function.getString("name").startsWith("nexus_"))
            assertFalse(function.getJSONObject("parameters").optBoolean("additionalProperties", true))
        }
    }

    @Test
    fun localFileSearchDescriptionKeepsResultsOnDevice() {
        val draft = NexusAgentToolRuntime.parse(
            toolCall("call_1", "nexus_search_shared_files", """{"query":"payroll policy"}"""),
            localOnly = true
        )

        assertEquals("nexus_search_shared_files", draft.name)
        assertTrue(draft.description.contains("local model"))
        assertTrue(draft.description.contains("payroll policy"))
        assertFalse(draft.description.contains("online model"))
    }

    @Test
    fun callHistoryToolExplicitlyLeavesReadingToTheSystemDialer() {
        val draft = NexusAgentToolRuntime.parse(
            toolCall("call_2", "nexus_open_call_history", "{}"),
            localOnly = true
        )

        assertTrue(draft.description.contains("will not read your call history"))
    }

    @Test
    fun parserRejectsToolsOutsideTheAllowlist() {
        assertThrows(IllegalArgumentException::class.java) {
            NexusAgentToolRuntime.parse(toolCall("call_3", "execute_shell", "{}"), localOnly = true)
        }
    }

    @Test
    fun parserRejectsUnexpectedArguments() {
        assertThrows(IllegalArgumentException::class.java) {
            NexusAgentToolRuntime.parse(
                toolCall("call_4", "nexus_open_call_history", """{"command":"anything"}"""),
                localOnly = true
            )
        }
    }

    @Test
    fun parserRejectsMissingRequiredArguments() {
        assertThrows(IllegalArgumentException::class.java) {
            NexusAgentToolRuntime.parse(
                toolCall("call_5", "nexus_search_contacts", "{}"),
                localOnly = true
            )
        }
    }

    @Test
    fun parserRejectsInvalidCallIds() {
        assertThrows(IllegalArgumentException::class.java) {
            NexusAgentToolRuntime.parse(toolCall("invalid id", "nexus_open_call_history", "{}"), localOnly = true)
        }
    }

    @Test
    fun parserRejectsOversizedArguments() {
        val oversized = JSONObject().put("query", "x".repeat(4100)).toString()
        assertThrows(IllegalArgumentException::class.java) {
            NexusAgentToolRuntime.parse(
                toolCall("call_6", "nexus_search_contacts", oversized),
                localOnly = true
            )
        }
    }


    @Test
    fun parserRejectsNonStringArgumentsInsteadOfCrashingDuringApprovalPreview() {
        assertThrows(IllegalArgumentException::class.java) {
            NexusAgentToolRuntime.parse(
                toolCall("call_7", "nexus_search_contacts", """{"query":42}"""),
                localOnly = true
            )
        }
    }

    @Test
    fun parserRejectsBlankAndOverlongStringArguments() {
        assertThrows(IllegalArgumentException::class.java) {
            NexusAgentToolRuntime.parse(
                toolCall("call_8", "nexus_search_contacts", """{"query":"   "}"""),
                localOnly = true
            )
        }
        val overlong = JSONObject().put("query", "x".repeat(201)).toString()
        assertThrows(IllegalArgumentException::class.java) {
            NexusAgentToolRuntime.parse(toolCall("call_9", "nexus_search_contacts", overlong), localOnly = true)
        }
    }

    @Test
    fun parserRejectsUnsupportedNavigationAndScrollEnumsBeforeApproval() {
        assertThrows(IllegalArgumentException::class.java) {
            NexusAgentToolRuntime.parse(
                toolCall("call_10", "nexus_navigate", """{"action":"factory-reset"}"""),
                localOnly = true
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            NexusAgentToolRuntime.parse(
                toolCall("call_11", "nexus_scroll", """{"direction":"up"}"""),
                localOnly = true
            )
        }
    }

    private fun toolCall(id: String, name: String, arguments: String): JSONObject =
        JSONObject()
            .put("id", id)
            .put(
                "function",
                JSONObject()
                    .put("name", name)
                    .put("arguments", arguments)
            )
}
