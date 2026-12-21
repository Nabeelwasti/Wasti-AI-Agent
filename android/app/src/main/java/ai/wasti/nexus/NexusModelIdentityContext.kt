package ai.wasti.nexus

import android.content.Context
import java.util.Locale

internal data class NexusModelIdentity(
    val id: String,
    val name: String,
    val creator: String,
    val sourceUrl: String
)

/**
 * Resolves model authorship only from the shipped, versioned model registry.
 * Endpoint hostnames and model IDs alone are never treated as proof of authorship.
 */
internal object NexusModelIdentityContext {
    fun isCreatorQuestion(prompt: String): Boolean {
        val value = prompt.lowercase(Locale.ROOT)
        return listOf(
            "who created you", "who made you", "who developed you",
            "creator of this ai", "creator of this model", "who is your creator",
            "who is your developer", "your creator", "your creators", "who built this ai", "which company made you",
            "آپ کو کس نے بنایا", "آپ کا خالق کون"
        ).any(value::contains)
    }

    internal fun matchesActiveModel(activeModelId: String, registryId: String): Boolean {
        val normalizedModel = activeModelId
            .substringAfterLast('/')
            .substringBeforeLast('.')
            .lowercase(Locale.ROOT)
        val normalizedId = registryId.trim().lowercase(Locale.ROOT)
        if (normalizedModel.isBlank() || normalizedId.isBlank()) return false
        if (normalizedModel == normalizedId) return true
        val idTokens = normalizedId.split(Regex("[^a-z0-9.]+")).filter { it.length >= 2 }
        return idTokens.isNotEmpty() && idTokens.all(normalizedModel::contains)
    }

    fun capture(context: Context, activeModelId: String): String {
        val registry = runCatching { NexusModelRegistry.load(context.applicationContext) }
            .getOrDefault(emptyList())
        val match = registry.firstOrNull {
            matchesActiveModel(activeModelId, it.id) || matchesActiveModel(activeModelId, it.name)
        }
        return format(activeModelId, match?.let {
            NexusModelIdentity(it.id, it.name, it.creator, it.sourceUrl)
        })
    }

    internal fun format(activeModelId: String, identity: NexusModelIdentity?): String = buildString {
        appendLine("[VERIFIED ACTIVE AI MODEL IDENTITY]")
        appendLine("Selected model identifier before runtime routing: ${activeModelId.ifBlank { "Not exposed by the app configuration" }}")
        if (identity != null) {
            appendLine("Registry model name: ${identity.name}")
            appendLine("Model creator: ${identity.creator.ifBlank { "Not stated in the trusted model registry" }}")
            appendLine("Registry source: ${identity.sourceUrl.ifBlank { "Not stated" }}")
        } else {
            appendLine("Model creator/provider: Not verified. No exact active-model ID match was found in the bundled trusted registry.")
            appendLine("Do not infer the model creator from the app name, endpoint hostname, or model ID.")
        }
        appendLine("This identifies the selected underlying model only when the registry has an exact match; automatic routing may select a fallback. It does not identify the WASTI NEXUS app developer or phone manufacturer.")
        appendLine("[END VERIFIED ACTIVE AI MODEL IDENTITY]")
    }
}
