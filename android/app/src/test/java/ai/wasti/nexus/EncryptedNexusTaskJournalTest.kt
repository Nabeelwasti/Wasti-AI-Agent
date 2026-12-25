package ai.wasti.nexus

import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EncryptedNexusTaskJournalTest {
    private fun context(): Context = org.robolectric.RuntimeEnvironment.getApplication()
    private fun newJournal() = EncryptedNexusTaskJournal(context()) {
        SecretKeySpec(ByteArray(32) { 7 }, "AES")
    }

    @Test
    fun persistsTasksEncryptedAndRestoresThem() {
        val journal = newJournal()
        val task = NexusDurableTask(
            id = UUID.randomUUID().toString(),
            endpoint = "https://orchestrator.example/v1",
            requestJson = """{"model":"nexus-auto","messages":[{"role":"user","content":"hello"}]}""",
            status = NexusDurableTaskStatus.QUEUED,
            createdAt = 100L,
            updatedAt = 100L
        )

        journal.upsert(task)

        val restored = newJournal().get(task.id)
        assertEquals(task, restored)
        val raw = context().filesDir.resolve("tasks/tasks.v1.enc").readText()
        assertFalse(raw.contains("hello"))
        assertFalse(raw.contains(task.endpoint))
    }

    @Test
    fun allowsOnlyValidTaskStateTransitions() {
        val queued = task()
        val submitted = queued.transition(NexusDurableTaskStatus.SUBMITTED, 200L)
        assertEquals(NexusDurableTaskStatus.SUBMITTED, submitted.status)
        assertEquals(NexusDurableTaskStatus.RUNNING, queued.transition(NexusDurableTaskStatus.RUNNING, 250L).status)
        assertEquals(NexusDurableTaskStatus.COMPLETED, queued.transition(NexusDurableTaskStatus.COMPLETED, 260L).status)
        val running = submitted.transition(NexusDurableTaskStatus.RUNNING, 300L)
        val retried = running.transition(NexusDurableTaskStatus.SUBMITTED, 350L)
        assertEquals(NexusDurableTaskStatus.SUBMITTED, retried.status)
        val completed = running.transition(NexusDurableTaskStatus.COMPLETED, 400L)
        assertEquals(NexusDurableTaskStatus.COMPLETED, completed.status)
        assertThrows(IllegalStateException::class.java) {
            completed.transition(NexusDurableTaskStatus.RUNNING, 500L)
        }
    }

    @Test
    fun journalAcceptsServerTaskStartingBeforeSubmitResponseIsPersisted() {
        val journal = newJournal()
        val queued = task()
        journal.upsert(queued)
        val running = queued.transition(NexusDurableTaskStatus.RUNNING, 200L)
        journal.upsert(running)
        assertEquals(NexusDurableTaskStatus.RUNNING, journal.get(queued.id)?.status)
    }

    @Test
    fun mapsOrchestratorTaskStatusesWithoutTreatingSuccessAsUnknown() {
        assertEquals(NexusDurableTaskStatus.QUEUED, NexusDurableTaskStatus.fromServer("queued"))
        assertEquals(NexusDurableTaskStatus.RUNNING, NexusDurableTaskStatus.fromServer("running"))
        assertEquals(NexusDurableTaskStatus.COMPLETED, NexusDurableTaskStatus.fromServer("succeeded"))
        assertEquals(NexusDurableTaskStatus.FAILED, NexusDurableTaskStatus.fromServer("failed"))
        assertEquals(NexusDurableTaskStatus.CANCELLED, NexusDurableTaskStatus.fromServer("cancelled"))
        assertThrows(IllegalArgumentException::class.java) {
            NexusDurableTaskStatus.fromServer("unknown")
        }
    }

    @Test
    fun rejectsOversizedPayloadsAndInvalidIdentifiers() {
        assertThrows(IllegalArgumentException::class.java) {
            task(requestJson = "x".repeat(NexusDurableTask.MAX_REQUEST_CHARS + 1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            task(id = "../escape")
        }
    }

    @Test
    fun boundsJournalByEvictingOldestTerminalTasksOnly() {
        val journal = newJournal()
        val active = task(updatedAt = 1L)
        journal.upsert(active)
        var oldestTerminalId = ""
        repeat(NexusDurableTask.MAX_JOURNAL_ENTRIES - 1) { index ->
            val item = task(
                updatedAt = index.toLong() + 2L,
                status = NexusDurableTaskStatus.COMPLETED
            )
            if (index == 0) oldestTerminalId = item.id
            journal.upsert(item)
        }

        val newest = task(updatedAt = 10_000L)
        journal.upsert(newest)

        assertEquals(NexusDurableTask.MAX_JOURNAL_ENTRIES, journal.list().size)
        assertNotNull("An active task must never be evicted.", journal.get(active.id))
        assertNotNull(journal.get(newest.id))
        assertNull("The oldest completed history item should be evicted first.", journal.get(oldestTerminalId))
    }

    @Test
    fun refusesToEvictActiveTasksWhenJournalIsFull() {
        val journal = newJournal()
        repeat(NexusDurableTask.MAX_JOURNAL_ENTRIES) { index ->
            journal.upsert(task(updatedAt = index.toLong() + 1L))
        }

        assertThrows(IllegalArgumentException::class.java) {
            journal.upsert(task(updatedAt = 10_000L))
        }
        assertEquals(NexusDurableTask.MAX_JOURNAL_ENTRIES, journal.list().size)
    }

    private fun task(
        id: String = UUID.randomUUID().toString(),
        requestJson: String = """{"model":"nexus-auto","messages":[{"role":"user","content":"test"}]}""",
        updatedAt: Long = 100L,
        status: NexusDurableTaskStatus = NexusDurableTaskStatus.QUEUED
    ) = NexusDurableTask(
        id = id,
        endpoint = "https://orchestrator.example/v1",
        requestJson = requestJson,
        status = status,
        createdAt = 1L,
        updatedAt = updatedAt
    )
}
