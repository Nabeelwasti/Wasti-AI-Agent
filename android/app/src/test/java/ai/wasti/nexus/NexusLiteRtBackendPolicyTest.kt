package ai.wasti.nexus

import org.junit.Assert.assertEquals
import org.junit.Test

class NexusLiteRtBackendPolicyTest {
    @Test fun autoPrefersGpuThenNpuThenCpu() {
        assertEquals(
            listOf(NexusLiteRtBackendKind.GPU, NexusLiteRtBackendKind.NPU, NexusLiteRtBackendKind.CPU),
            NexusLiteRtBackendPolicy.candidates(NexusLiteRtBackendPreference.AUTO)
        )
    }

    @Test fun gpuPreferenceFallsBackThroughNpuToCpu() {
        assertEquals(
            listOf(NexusLiteRtBackendKind.GPU, NexusLiteRtBackendKind.NPU, NexusLiteRtBackendKind.CPU),
            NexusLiteRtBackendPolicy.candidates(NexusLiteRtBackendPreference.GPU)
        )
    }

    @Test fun npuPreferenceFallsBackThroughGpuToCpu() {
        assertEquals(
            listOf(NexusLiteRtBackendKind.NPU, NexusLiteRtBackendKind.GPU, NexusLiteRtBackendKind.CPU),
            NexusLiteRtBackendPolicy.candidates(NexusLiteRtBackendPreference.NPU)
        )
    }

    @Test fun cpuPreferenceNeverAttemptsAnAccelerator() {
        assertEquals(
            listOf(NexusLiteRtBackendKind.CPU),
            NexusLiteRtBackendPolicy.candidates(NexusLiteRtBackendPreference.CPU)
        )
    }

    @Test fun unknownStoredPreferenceDefaultsToAuto() {
        assertEquals(NexusLiteRtBackendPreference.AUTO, NexusLiteRtBackendPreference.fromStored("unknown"))
        assertEquals(NexusLiteRtBackendPreference.NPU, NexusLiteRtBackendPreference.fromStored("npu"))
    }
}
