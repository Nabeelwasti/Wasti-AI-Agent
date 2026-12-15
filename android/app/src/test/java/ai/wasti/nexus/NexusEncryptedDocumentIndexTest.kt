package ai.wasti.nexus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusEncryptedDocumentIndexTest {
    @Test fun shardIdsAreStableFixedWidthAndPathScoped() {
        val first = NexusEncryptedDocumentIndex.shardId("/storage/emulated/0/Documents/a.txt")
        val second = NexusEncryptedDocumentIndex.shardId("/storage/emulated/0/Documents/a.txt")
        val other = NexusEncryptedDocumentIndex.shardId("/storage/emulated/0/Documents/b.txt")
        assertEquals(3, first.length)
        assertTrue(first.matches(Regex("[a-f0-9]{3}")))
        assertEquals(first, second)
        assertTrue(other.matches(Regex("[a-f0-9]{3}")))
    }

    @Test fun shardDistributionSpreadsLargePathSetsAcrossBuckets() {
        val buckets = (1..10_000)
            .map { NexusEncryptedDocumentIndex.shardId("/documents/file-$it.txt") }
            .toSet()
        assertTrue("Expected sharding to distribute paths across many buckets", buckets.size > 3_000)
    }
}
