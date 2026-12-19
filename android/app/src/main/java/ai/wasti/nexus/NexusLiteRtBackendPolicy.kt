package ai.wasti.nexus

internal enum class NexusLiteRtBackendPreference(
    val key: String,
    val label: String
) {
    AUTO("auto", "Auto · GPU → NPU → CPU"),
    GPU("gpu", "GPU first · NPU/CPU fallback"),
    NPU("npu", "NPU first · GPU/CPU fallback"),
    CPU("cpu", "CPU only");

    companion object {
        fun fromStored(value: String?): NexusLiteRtBackendPreference =
            values().firstOrNull { it.key == value?.trim()?.lowercase() } ?: AUTO
    }
}

internal enum class NexusLiteRtBackendKind(val key: String, val label: String) {
    NPU("npu", "NPU"),
    GPU("gpu", "GPU"),
    CPU("cpu", "CPU")
}

internal object NexusLiteRtBackendPolicy {
    fun candidates(preference: NexusLiteRtBackendPreference): List<NexusLiteRtBackendKind> =
        when (preference) {
            NexusLiteRtBackendPreference.AUTO ->
                listOf(NexusLiteRtBackendKind.GPU, NexusLiteRtBackendKind.NPU, NexusLiteRtBackendKind.CPU)
            NexusLiteRtBackendPreference.GPU ->
                listOf(NexusLiteRtBackendKind.GPU, NexusLiteRtBackendKind.NPU, NexusLiteRtBackendKind.CPU)
            NexusLiteRtBackendPreference.NPU ->
                listOf(NexusLiteRtBackendKind.NPU, NexusLiteRtBackendKind.GPU, NexusLiteRtBackendKind.CPU)
            NexusLiteRtBackendPreference.CPU ->
                listOf(NexusLiteRtBackendKind.CPU)
        }
}
