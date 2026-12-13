package ai.wasti.nexus

import android.content.Context
import android.os.Environment
import android.os.StatFs
import java.io.File

/**
 * User-owned shared model storage. This location is outside the app sandbox,
 * so model files remain available to File Manager and Termux after app removal.
 */
internal object NexusModelStorage {
    const val DIRECTORY_NAME = "WASTI-NEXUS-Models"

    fun hasSharedStorageAccess(): Boolean =
        Environment.isExternalStorageManager()

    fun directory(context: Context): File {
        check(hasSharedStorageAccess()) {
            "Enable Android's 'All files access' for WASTI NEXUS to use persistent shared model storage. " +
                "Models will then be stored in Documents/$DIRECTORY_NAME and remain available to Termux."
        }
        val documents = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
        val modelDirectory = File(documents, DIRECTORY_NAME)
        check(modelDirectory.isDirectory || modelDirectory.mkdirs()) {
            "Could not create Documents/$DIRECTORY_NAME. Check shared-storage access and free space."
        }
        return modelDirectory.canonicalFile
    }

    fun availableBytes(context: Context): Long =
        StatFs(directory(context).absolutePath).availableBytes

    fun partialFile(context: Context, modelId: String, fileName: String): File =
        File(directory(context), "$modelId-$fileName.part")

    fun listModels(context: Context): List<String> {
        val directories = buildList {
            if (hasSharedStorageAccess()) {
                add(runCatching { directory(context) }.getOrNull())
                add(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS))
                add(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS))
            }
            // Read-only compatibility fallback for installations upgraded before shared storage.
            add(File(context.filesDir, "models"))
        }
        return directories.filterNotNull()
            .flatMap { directory -> directory.listFiles()?.toList().orEmpty() }
            .filter(::isUsableModelFile)
            .distinctBy { it.name.lowercase() }
            .sortedBy { it.name.lowercase() }
            .map { it.canonicalPath }
    }

    fun isManagedModel(context: Context, path: String): Boolean {
        val target = runCatching { File(path).canonicalFile }.getOrNull() ?: return false
        val managed = runCatching { directory(context) }.getOrNull() ?: return false
        return target.parentFile == managed && isUsableModelFile(target)
    }

    internal fun isUsableModelFile(file: File): Boolean =
        file.isFile &&
            NexusModelFormatPolicy.canImport(file.name) &&
            file.length() > 1024L * 1024L

    /** Backward-compatible GGUF predicate for callers that explicitly need GGUF. */
    internal fun isUsableGguf(file: File): Boolean =
        file.isFile && file.extension.equals("gguf", ignoreCase = true) &&
            file.length() > 1024L * 1024L
}
