package ai.wasti.nexus

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusDeviceContextTest {
    @Test fun detectsRequestsForActualPhoneAndSystemInformation() {
        assertTrue(NexusDeviceContext.isDeviceInfoRequest("Tell me the model and manufacturer of this phone"))
        assertTrue(NexusDeviceContext.isDeviceInfoRequest("Show Android system info and available storage"))
        assertTrue(NexusDeviceContext.isDeviceInfoRequest("How much RAM does this device have?"))
        assertFalse(NexusDeviceContext.isDeviceInfoRequest("Explain photosynthesis"))
    }

    @Test fun formatsOnlyTheSuppliedVerifiedDeviceSnapshot() {
        val result = NexusDeviceContext.format(
            NexusDeviceSnapshot(
                manufacturer = "Example Manufacturer",
                brand = "Example",
                model = "Example Phone",
                device = "example_device",
                product = "example_product",
                androidRelease = "16",
                sdkInt = 36,
                supportedAbis = listOf("arm64-v8a"),
                totalStorageBytes = 128L * 1024 * 1024 * 1024,
                availableStorageBytes = 64L * 1024 * 1024 * 1024,
                totalRamBytes = 8L * 1024 * 1024 * 1024,
                availableRamBytes = 3L * 1024 * 1024 * 1024,
                appVersion = "0.5.62"
            )
        )
        assertTrue(result.contains("Example Manufacturer"))
        assertTrue(result.contains("Example Phone"))
        assertTrue(result.contains("Android version: 16"))
        assertTrue(result.contains("arm64-v8a"))
        assertTrue(result.contains("0.5.62"))
        assertFalse(result.contains("owner identity"))
    }
}
