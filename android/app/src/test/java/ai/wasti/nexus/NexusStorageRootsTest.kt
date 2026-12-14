package ai.wasti.nexus

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NexusStorageRootsTest {
    @Test fun derivesVolumeRootFromAppSpecificExternalFilesDirectory() {
        val directory = File("/storage/1234-5678/Android/data/ai.wasti.nexus/files")
        assertEquals(
            File("/storage/1234-5678"),
            NexusStorageRoots.rootFromAppSpecificDirectory(directory, "ai.wasti.nexus")
        )
    }

    @Test fun refusesToTreatAnArbitraryAppFolderAsStorageRoot() {
        val directory = File("/data/user/0/ai.wasti.nexus/files")
        assertNull(NexusStorageRoots.rootFromAppSpecificDirectory(directory, "ai.wasti.nexus"))
    }

    @Test fun refusesBlankPackageName() {
        val directory = File("/storage/1234-5678/Android/data/ai.wasti.nexus/files")
        assertNull(NexusStorageRoots.rootFromAppSpecificDirectory(directory, ""))
    }
}
