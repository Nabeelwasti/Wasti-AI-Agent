package ai.wasti.nexus

import android.content.Context
import android.os.Environment
import java.io.File

/**
 * Discovers readable shared-storage volume roots without entering the app-private
 * Android/data/.../files directory returned by getExternalFilesDirs().
 */
internal object NexusStorageRoots {
    fun readableRoots(context: Context): List<File> {
        val candidates = linkedSetOf<File>()
        runCatching { Environment.getExternalStorageDirectory().canonicalFile }
            .getOrNull()
            ?.takeIf { it.isDirectory && it.canRead() }
            ?.let(candidates::add)

        runCatching { context.getExternalFilesDirs(null).filterNotNull() }.getOrDefault(emptyList()).forEach { appSpecificDirectory ->
            val root = rootFromAppSpecificDirectory(appSpecificDirectory, context.packageName)
                ?: return@forEach
            runCatching { root.canonicalFile }
                .getOrNull()
                ?.takeIf { it.isDirectory && it.canRead() }
                ?.let(candidates::add)
        }
        return candidates.toList()
    }

    internal fun rootFromAppSpecificDirectory(directory: File, packageName: String): File? {
        if (packageName.isBlank()) return null
        val path = runCatching { directory.canonicalFile.path }.getOrNull() ?: return null
        val suffix = "/Android/data/$packageName/files"
        if (!path.endsWith(suffix, ignoreCase = true)) return null
        val rootPath = path.dropLast(suffix.length).ifBlank { File.separator }
        return File(rootPath)
    }
}
