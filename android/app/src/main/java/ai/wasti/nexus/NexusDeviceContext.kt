package ai.wasti.nexus

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.StatFs
import java.util.Locale

internal data class NexusDeviceSnapshot(
    val manufacturer: String,
    val brand: String,
    val model: String,
    val device: String,
    val product: String,
    val androidRelease: String,
    val sdkInt: Int,
    val supportedAbis: List<String>,
    val totalStorageBytes: Long,
    val availableStorageBytes: Long,
    val totalRamBytes: Long,
    val availableRamBytes: Long,
    val appVersion: String
)

/**
 * Reads non-sensitive device facts from Android APIs only when the user asks for
 * device/system information. It does not inspect private files or infer access rights.
 */
internal object NexusDeviceContext {
    fun isDeviceInfoRequest(prompt: String): Boolean {
        val value = prompt.lowercase(Locale.ROOT)
        return listOf(
            "this phone", "the phone", "my phone", "this device", "device info",
            "device information", "system info", "system information", "manufacturer",
            "phone model", "device model", "android version", "storage capacity",
            "available storage", "internal storage", "how much storage", "how much ram",
            "ram on", "memory on", "cpu architecture", "supported abis", "chipset",
            "اس فون", "موبائل کی معلومات", "فون کا ماڈل"
        ).any(value::contains)
    }

    fun capture(context: Context): String = format(snapshot(context.applicationContext))

    internal fun snapshot(context: Context): NexusDeviceSnapshot {
        val storage = StatFs(Environment.getDataDirectory().absolutePath)
        val memory = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(memory)
        val packageInfo = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0)
        }.getOrNull()
        return NexusDeviceSnapshot(
            manufacturer = Build.MANUFACTURER.orEmpty(),
            brand = Build.BRAND.orEmpty(),
            model = Build.MODEL.orEmpty(),
            device = Build.DEVICE.orEmpty(),
            product = Build.PRODUCT.orEmpty(),
            androidRelease = Build.VERSION.RELEASE.orEmpty(),
            sdkInt = Build.VERSION.SDK_INT,
            supportedAbis = Build.SUPPORTED_ABIS.toList(),
            totalStorageBytes = storage.totalBytes,
            availableStorageBytes = storage.availableBytes,
            totalRamBytes = memory.totalMem,
            availableRamBytes = memory.availMem,
            appVersion = packageInfo?.versionName.orEmpty()
        )
    }

    internal fun format(snapshot: NexusDeviceSnapshot): String = buildString {
        appendLine("[VERIFIED ANDROID DEVICE / SYSTEM INFORMATION]")
        appendLine("Source: Android Build, StatFs, ActivityManager and installed-package APIs on this device.")
        appendLine("Manufacturer: ${snapshot.manufacturer.ifBlank { "Not reported by Android" }}")
        appendLine("Brand: ${snapshot.brand.ifBlank { "Not reported by Android" }}")
        appendLine("Model: ${snapshot.model.ifBlank { "Not reported by Android" }}")
        appendLine("Device codename: ${snapshot.device.ifBlank { "Not reported by Android" }}")
        appendLine("Product: ${snapshot.product.ifBlank { "Not reported by Android" }}")
        appendLine("Android version: ${snapshot.androidRelease.ifBlank { "Not reported" }} (API ${snapshot.sdkInt})")
        appendLine("Supported ABIs: ${snapshot.supportedAbis.joinToString().ifBlank { "Not reported" }}")
        appendLine("Internal data storage: ${formatBytes(snapshot.availableStorageBytes)} available of ${formatBytes(snapshot.totalStorageBytes)}")
        appendLine("RAM: ${formatBytes(snapshot.availableRamBytes)} currently available of ${formatBytes(snapshot.totalRamBytes)}")
        appendLine("Installed NEXUS app version: ${snapshot.appVersion.ifBlank { "Not reported" }}")
        appendLine("These facts do not imply access to every file, another app's private data, sensors, or remote accounts.")
        appendLine("[END VERIFIED ANDROID DEVICE / SYSTEM INFORMATION]")
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "Unavailable"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unit = 0
        while (value >= 1024.0 && unit < units.lastIndex) {
            value /= 1024.0
            unit++
        }
        return String.format(Locale.ROOT, "%.1f %s", value, units[unit])
    }
}
