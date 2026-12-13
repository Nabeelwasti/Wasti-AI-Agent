package ai.wasti.nexus

internal enum class NexusModelFormat { GGUF, LITERTLM, UNSUPPORTED }

internal object NexusModelFormatPolicy {
    fun detect(fileName: String): NexusModelFormat = when (fileName.substringAfterLast('.', "").lowercase()) {
        "gguf" -> NexusModelFormat.GGUF
        "litertlm" -> NexusModelFormat.LITERTLM
        else -> NexusModelFormat.UNSUPPORTED
    }

    fun canImport(fileName: String): Boolean = detect(fileName) != NexusModelFormat.UNSUPPORTED

    fun requiresGgufMetadataValidation(fileName: String): Boolean =
        detect(fileName) == NexusModelFormat.GGUF
}
