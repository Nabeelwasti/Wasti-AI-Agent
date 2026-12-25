package ai.wasti.nexus

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.PowerManager
import android.app.ActivityManager
import java.io.File

internal enum class NexusTask { GENERAL, REASONING, CODING, VISION, IMAGE_GENERATION, SPEECH_TO_TEXT, TEXT_TO_SPEECH, TRAINING }
internal enum class NexusRoute { LOCAL, TERMUX, REMOTE, BLOCKED }
internal enum class NexusMode { AUTO, OFFLINE, ONLINE }

internal data class NexusRuntimeSnapshot(
    val internetValidated: Boolean,
    val wifiConnected: Boolean,
    val cellularConnected: Boolean,
    val metered: Boolean,
    val availableRamBytes: Long,
    val totalRamBytes: Long,
    val thermalStatus: Int,
    val batteryPercent: Int?,
    val charging: Boolean,
    val localModelPath: String,
    val localModelLoaded: Boolean
)

internal data class NexusRouteDecision(val route: NexusRoute, val task: NexusTask, val reason: String)

internal object NexusRuntimePolicy {
    fun isLoopbackHttp(root: String): Boolean = runCatching {
        val uri = java.net.URI(root.trim())
        val host = uri.host?.trim()?.removePrefix("[")?.removeSuffix("]")?.lowercase()
        uri.scheme.equals("http", ignoreCase = true) &&
            uri.userInfo == null &&
            uri.fragment == null &&
            host in setOf("localhost", "127.0.0.1", "::1")
    }.getOrDefault(false)

    // The native Arm/llama.cpp runtime allocates more than the GGUF file itself.
    // Keep a fixed reserve for context, batch buffers and native overhead, then
    // scale the model-dependent part. This is a conservative admission estimate,
    // not a promise that Android will never reclaim memory or kill the process.
    private const val LOCAL_RUNTIME_RESERVE_BYTES = 512L * 1024L * 1024L
    private const val LOCAL_MODEL_MULTIPLIER = 1.35
    private const val MIN_TERMUX_HEADROOM_BYTES = 768L * 1024L * 1024L
    private const val SEVERE_THERMAL_STATUS = 3
    private const val LOW_BATTERY_PERCENT = 12

    fun classify(
        prompt: String,
        fileSearchRequest: Boolean = false,
        deepFileAnalysis: Boolean = false,
        localTextEvidenceAvailable: Boolean = false
    ): NexusTask {
        if (fileSearchRequest) return if (deepFileAnalysis) NexusTask.REASONING else NexusTask.GENERAL
        val value = prompt.lowercase()
        val visionIntent = listOf(
            "analyze this image", "analyze image", "image of", "attached image",
            "what is in this picture", "what is in this photo", "describe this photo",
            "visual inspection"
        ).any(value::contains) ||
            Regex("\\b(photo|photos|picture|pictures|image|images|screenshot|screenshots)\\b")
                .containsMatchIn(value)
        return when {
            listOf("generate image", "create an image", "create image", "draw ", "draw me", "image generation", "flux").any(value::contains) -> NexusTask.IMAGE_GENERATION
            listOf("transcribe", "speech to text", "voice note", "audio transcription").any(value::contains) ->
                if (localTextEvidenceAvailable) NexusTask.GENERAL else NexusTask.SPEECH_TO_TEXT
            listOf("read aloud", "text to speech", "speak this", "voice output").any(value::contains) -> NexusTask.TEXT_TO_SPEECH
            visionIntent && localTextEvidenceAvailable -> NexusTask.GENERAL
            visionIntent -> NexusTask.VISION
            listOf("fine tune", "fine-tune", "lora", "qlora", "train an adapter", "training dataset").any(value::contains) -> NexusTask.TRAINING
            listOf("debug", "write code", "show code", "program", "programming", "python", "kotlin", "javascript", "stack trace", "compile", "fix this bug").any(value::contains) -> NexusTask.CODING
            listOf(
                "why", "explain", "difference between", "compare", "contrast", "evaluate",
                "strategy", "analyze", "analyse", "reason", "reasoning", "logic", "plan",
                "math proof", "research", "teach me", "step by step", "break down",
                "troubleshoot", "root cause", "investigate", "summarize", "summarise",
                "pros and cons", "which is better", "recommend", "derive", "prove",
                "how does", "how do", "how can"
            ).any(value::contains) -> NexusTask.REASONING
            else -> NexusTask.GENERAL
        }
    }

    fun configuredRemoteBrainCount(modelIds: List<String>): Int =
        modelIds.filter { it != "nexus-auto" && it != "nexus-hybrid" }.distinct().size

    fun supportsHybrid(modelIds: List<String>): Boolean =
        "nexus-hybrid" in modelIds && configuredRemoteBrainCount(modelIds) >= 2

    fun normalizeApiRoot(root: String): String {
        val normalized = root.trim().trimEnd('/')
        require(normalized.isNotBlank()) { "Server URL is required." }
        return if (normalized.endsWith("/v1", ignoreCase = true)) normalized else "$normalized/v1"
    }

    fun shouldSelectLocalModel(mode: NexusMode): Boolean = mode != NexusMode.ONLINE

    /**
     * The Arm Android binding is text-generation only. Keep ordinary local chat
     * available when agent tools are enabled, and route to Termux only when its
     * compatible tool-capable server has actually been discovered.
     */
    fun resolveAgentToolRoute(
        decision: NexusRouteDecision,
        toolsEnabled: Boolean,
        termuxAvailable: Boolean,
        nativeToolsAvailable: Boolean = false
    ): NexusRouteDecision {
        if (!toolsEnabled || decision.route != NexusRoute.LOCAL) return decision
        if (nativeToolsAvailable) {
            return decision.copy(
                reason = "Agent tools are enabled; using the native LiteRT-LM tool interface with per-call NEXUS approval and audit."
            )
        }
        return if (termuxAvailable) {
            decision.copy(
                route = NexusRoute.TERMUX,
                reason = "Agent tools are enabled; using the compatible local Termux tool runtime."
            )
        } else {
            decision.copy(
                reason = decision.reason + " Agent tools are unavailable in the selected native GGUF runtime; continuing with normal text-only local chat. No phone action will be performed."
            )
        }
    }

    fun shouldRequestSharedStorageAccess(isFileSearchRequest: Boolean, hasAccess: Boolean): Boolean =
        isFileSearchRequest && !hasAccess

    fun selectLocalModelPath(
        mode: NexusMode,
        task: NexusTask,
        installedPaths: List<String>,
        availableRamBytes: Long,
        selectedPath: String,
        localTextEvidenceAvailable: Boolean = false,
        modelRequirements: List<WorkspaceModel> = emptyList()
    ): String = if (shouldSelectLocalModel(mode)) {
        val effectiveTask = if (localTextEvidenceAvailable &&
            task in setOf(NexusTask.VISION, NexusTask.SPEECH_TO_TEXT)
        ) NexusTask.GENERAL else task
        chooseLocalModelPath(effectiveTask, installedPaths, availableRamBytes, selectedPath, modelRequirements)
    } else {
        selectedPath
    }

    fun localPredictionBudget(availableRamBytes: Long): Int = when {
        availableRamBytes < 768L * 1024 * 1024 -> 128
        availableRamBytes < 1536L * 1024 * 1024 -> 256
        availableRamBytes < 2560L * 1024 * 1024 -> 384
        else -> 512
    }

    fun liteRtContextTokenBudget(availableRamBytes: Long): Int = when {
        availableRamBytes < 1536L * 1024 * 1024 -> 2048
        availableRamBytes < 2560L * 1024 * 1024 -> 4096
        else -> 8192
    }

    fun estimatedLocalWorkingSet(modelPath: String): Long {
        val modelBytes = runCatching { File(modelPath).takeIf { it.isFile }?.length() ?: 0L }.getOrDefault(0L)
        if (modelBytes <= 0L) return Long.MAX_VALUE
        val estimatedModelBytes = (modelBytes.toDouble() * LOCAL_MODEL_MULTIPLIER).toLong()
        return estimatedModelBytes + LOCAL_RUNTIME_RESERVE_BYTES
    }

    /**
     * LiteRT-LM can use disk-backed weight loading, so file size is not a safe
     * proxy for resident RAM. This is only a minimum admission floor, NOT a
     * guarantee that a particular model will fit. Runtime load/OS pressure can
     * still fail; device-specific profiling remains mandatory.
     */
    internal fun catalogueMinimumAvailableRamBytes(
        modelPath: String,
        modelRequirements: List<WorkspaceModel>
    ): Long? {
        val fileName = File(modelPath).name
        val model = modelRequirements.firstOrNull {
            fileName.equals(it.fileName, ignoreCase = true) ||
                fileName.endsWith("-${it.fileName}", ignoreCase = true)
        } ?: return null
        val minimumGb = model.minimumAvailableRamGb
        if (!minimumGb.isFinite() || minimumGb <= 0.0) return null
        return (minimumGb * 1024.0 * 1024.0 * 1024.0).toLong()
    }

    fun minimumLocalAdmissionBytes(
        modelPath: String,
        modelRequirements: List<WorkspaceModel> = emptyList()
    ): Long =
        if (NexusModelFormatPolicy.detect(modelPath) == NexusModelFormat.LITERTLM) {
            768L * 1024 * 1024
        } else {
            maxOf(
                estimatedLocalWorkingSet(modelPath),
                catalogueMinimumAvailableRamBytes(modelPath, modelRequirements) ?: 0L
            )
        }

    fun localCanHandle(task: NexusTask, modelPath: String): Boolean {
        if (!NexusModelFormatPolicy.canImport(modelPath)) return false
        val name = modelPath.substringAfterLast('/').lowercase()
        return when (task) {
            NexusTask.GENERAL -> true
            NexusTask.REASONING -> name.contains("deepseek-r1") ||
                name.contains("qwen3") ||
                name.contains("qwen2.5-1.5b") ||
                name.contains("granite") ||
                name.contains("olmo2")
            NexusTask.CODING -> name.contains("coder") ||
                name.contains("qwen3") ||
                name.contains("deepseek-r1") ||
                name.contains("qwen2.5-1.5b") ||
                name.contains("granite") ||
                name.contains("olmo2")
            else -> false
        }
    }

    fun hasCompatibleRemoteModel(modelIds: List<String>, task: NexusTask): Boolean =
        modelIds.any { it != "nexus-auto" && it != "nexus-hybrid" && localServerCanHandle(task, it) }

    fun filterKnownProviderFreeModels(apiRoot: String, modelIds: List<String>): List<String> {
        val host = runCatching { java.net.URI(apiRoot.trim()).host?.lowercase() }.getOrNull()
        return if (host == "openrouter.ai") {
            modelIds.filter { it.equals("openrouter/free", ignoreCase = true) || it.endsWith(":free", ignoreCase = true) }
        } else modelIds
    }

    fun mayFallbackFromTermux(mode: NexusMode, internetValidated: Boolean, remoteConfigured: Boolean): Boolean =
        mode == NexusMode.AUTO && internetValidated && remoteConfigured

    fun mayFallbackFromNativeLocalToTermux(mode: NexusMode, localServerAvailable: Boolean): Boolean =
        mode != NexusMode.ONLINE && localServerAvailable

    fun conversationHistoryForRoute(
        route: NexusRoute,
        localTurns: List<Pair<String, String>>,
        remoteTurns: List<Pair<String, String>>,
        storageAnalysisRequest: Boolean = false
    ): List<Pair<String, String>> {
        if (storageAnalysisRequest) return emptyList()
        return when (route) {
            NexusRoute.LOCAL, NexusRoute.TERMUX -> localTurns
            NexusRoute.REMOTE -> remoteTurns
            NexusRoute.BLOCKED -> emptyList()
        }
    }

    fun selectRemoteModelId(
        task: NexusTask,
        modelIds: List<String>,
        preferredId: String,
        preferGatewayAuto: Boolean
    ): String? {
        val compatible = modelIds.filter {
            it != "nexus-auto" && it != "nexus-hybrid" &&
                when (task) {
                    NexusTask.VISION -> listOf("vision", "-vl", "vl-", "llava", "moondream", "minicpm-v").any { marker -> it.lowercase().contains(marker) }
                    else -> localServerCanHandle(task, it)
                }
        }
        if (preferGatewayAuto && "nexus-auto" in modelIds && compatible.isNotEmpty()) return "nexus-auto"
        if (preferredId in compatible) return preferredId
        return compatible.firstOrNull()
    }

    fun localServerCanHandle(task: NexusTask, modelId: String): Boolean {
        val name = modelId.lowercase()
        return when (task) {
            NexusTask.GENERAL -> true
            NexusTask.REASONING -> name.contains("deepseek-r1") ||
                name.contains("qwen3") ||
                name.contains("qwen2.5-1.5b") ||
                name.contains("granite") ||
                name.contains("olmo2")
            NexusTask.CODING -> name.contains("coder") ||
                name.contains("qwen3") ||
                name.contains("deepseek-r1") ||
                name.contains("qwen2.5-1.5b") ||
                name.contains("granite") ||
                name.contains("olmo2")
            else -> false
        }
    }

    fun chooseLocalModelPath(
        task: NexusTask,
        installedPaths: List<String>,
        availableRamBytes: Long,
        selectedPath: String,
        modelRequirements: List<WorkspaceModel> = emptyList()
    ): String {
        if (task !in setOf(NexusTask.GENERAL, NexusTask.REASONING, NexusTask.CODING)) return ""
        val existing = installedPaths.filter { path ->
            runCatching { NexusModelStorage.isUsableModelFile(File(path)) }.getOrDefault(false)
        }
        val ranked = when (task) {
            NexusTask.CODING -> listOf(
                "coder", "qwen3-1.7b", "qwen3-0.6b", "deepseek-r1", "qwen2.5-1.5b",
                "granite", "olmo2"
            )
            NexusTask.REASONING -> listOf(
                "deepseek-r1", "qwen3-1.7b", "granite", "olmo2-1b",
                "qwen2.5-1.5b", "qwen3-0.6b"
            )
            else -> listOf(
                "qwen3-1.7b", "qwen2.5-1.5b", "qwen2.5-coder-1.5b", "smollm2-1.7b", "granite",
                "olmo2-1b", "deepseek-r1", "tinyllama", "qwen3-0.6b",
                "qwen2.5-0.5b", "smollm2-360m", "smollm2-135m"
            )
        }
        val fitting = existing.filter {
            localCanHandle(task, it) && minimumLocalAdmissionBytes(it, modelRequirements) <= availableRamBytes
        }
        val selectedFits = selectedPath in fitting
        val preferredSpecialistMarker = when (task) {
            NexusTask.CODING -> "coder"
            NexusTask.REASONING -> "deepseek-r1"
            else -> null
        }
        if (selectedFits) {
            val specialist = preferredSpecialistMarker?.let { marker ->
                fitting.firstOrNull { it.substringAfterLast('/').contains(marker, ignoreCase = true) }
            }
            // Keep the user's selected model unless this task has a genuinely
            // more suitable installed specialist (e.g. a coder model for code).
            if (specialist == null || selectedPath.substringAfterLast('/').contains(
                    preferredSpecialistMarker.orEmpty(), ignoreCase = true
                )
            ) return selectedPath
            return specialist
        }

        val chosen = fitting.minByOrNull { path ->
            val name = path.substringAfterLast('/').lowercase()
            val index = ranked.indexOfFirst { name.contains(it) }
            if (index < 0) ranked.size else index
        }
        return chosen.orEmpty()
    }

    private fun offlineBlockedReason(
        task: NexusTask,
        snapshot: NexusRuntimeSnapshot,
        modelExists: Boolean,
        memoryEnough: Boolean,
        thermalSafe: Boolean,
        modelRequirements: List<WorkspaceModel>
    ): String {
        val memoryUnit = 1024L * 1024L
        return when {
            task !in setOf(NexusTask.GENERAL, NexusTask.REASONING, NexusTask.CODING) ->
                "Offline chat currently supports text tasks only. This request needs a dedicated ${task.name.lowercase().replace('_', ' ')} runtime; no internet request was made."
            !modelExists ->
                "No valid local model (.gguf or .litertlm) is selected or installed. Install a compatible text model, then try again. Offline mode never uses the internet."
            !localCanHandle(task, snapshot.localModelPath) ->
                "The selected local model is not compatible with this ${task.name.lowercase()} task. Choose a compatible text/coding/reasoning model or change the task."
            !memoryEnough -> {
                val requiredMb = minimumLocalAdmissionBytes(snapshot.localModelPath, modelRequirements) / memoryUnit
                val availableMb = snapshot.availableRamBytes / memoryUnit
                val detail = if (NexusModelFormatPolicy.detect(snapshot.localModelPath) == NexusModelFormat.LITERTLM) {
                    "LiteRT-LM's minimum launch floor is $requiredMb MB; it is not a guarantee that this model will fit. "
                } else {
                    "The catalogue minimum or conservative native working-set estimate is $requiredMb MB. "
                }
                "Not enough free RAM for this model right now: Android reports about $availableMb MB available. " +
                    detail + "Close memory-heavy apps or select a smaller compatible model. Offline mode did not use the internet."
            }
            !thermalSafe -> "The phone is too warm for safe local inference. Let it cool down before trying again."
            else -> "No compatible local runtime is currently ready. Check the model and runtime status, then try again."
        }
    }

    fun decide(
        mode: NexusMode,
        snapshot: NexusRuntimeSnapshot,
        remoteConfigured: Boolean,
        localServerAvailable: Boolean = false,
        prompt: String,
        fileSearchRequest: Boolean = false,
        deepFileAnalysis: Boolean = false,
        localTextEvidenceAvailable: Boolean = false,
        modelRequirements: List<WorkspaceModel> = emptyList()
    ): NexusRouteDecision {
        val task = classify(prompt, fileSearchRequest, deepFileAnalysis, localTextEvidenceAvailable)
        val modelExists = snapshot.localModelPath.isNotBlank() &&
            runCatching { NexusModelStorage.isUsableModelFile(File(snapshot.localModelPath)) }.getOrDefault(false)
        val memoryEnough = modelExists &&
            snapshot.availableRamBytes >= minimumLocalAdmissionBytes(snapshot.localModelPath, modelRequirements)
        val thermalSafe = snapshot.thermalStatus < SEVERE_THERMAL_STATUS
        // Battery level is advisory, not a hard inference gate. The user may need
        // an answer urgently; Android still owns power management and may stop work
        // if the device shuts down.
        val batteryAdvisory = snapshot.batteryPercent != null &&
            snapshot.batteryPercent < LOW_BATTERY_PERCENT && !snapshot.charging
        val localSafe = localCanHandle(task, snapshot.localModelPath) && modelExists &&
            (snapshot.localModelLoaded || memoryEnough) && thermalSafe
        val termuxSafe = localServerAvailable &&
            snapshot.availableRamBytes >= MIN_TERMUX_HEADROOM_BYTES && thermalSafe
        val powerNote = if (batteryAdvisory) {
            " Battery is low; continuing with the available local runtime. Connect a charger when convenient."
        } else ""
        val online = snapshot.internetValidated
        if (mode == NexusMode.OFFLINE) {
            return when {
                localSafe -> NexusRouteDecision(NexusRoute.LOCAL, task, "Offline mode: use the installed local text model; internet is never used.$powerNote")
                termuxSafe -> NexusRouteDecision(NexusRoute.TERMUX, task, "Offline mode: use the paired loopback Termux inference server.$powerNote")
                else -> NexusRouteDecision(
                    NexusRoute.BLOCKED, task,
                    offlineBlockedReason(task, snapshot, modelExists, memoryEnough, thermalSafe, modelRequirements)
                )
            }
        }
        if (mode == NexusMode.ONLINE) {
            return when {
                online && remoteConfigured -> NexusRouteDecision(NexusRoute.REMOTE, task, "Online mode: use the configured self-hosted remote endpoint.")
                termuxSafe -> NexusRouteDecision(NexusRoute.TERMUX, task, "Use the local Termux inference server; no internet route is required.")
                else -> NexusRouteDecision(NexusRoute.BLOCKED, task, if (!online) "No validated internet connection or reachable local inference server is available." else "No self-hosted remote model is configured.")
            }
        }
        // Mobile-first policy: native Android first, Termux second, network inference third.
        // Do not privilege a PC/remote endpoint merely because a prompt looks complex.
        if (localSafe) return NexusRouteDecision(NexusRoute.LOCAL, task, "Auto mode: local inference is compatible and device RAM and thermal headroom are sufficient.$powerNote")
        if (termuxSafe) return NexusRouteDecision(NexusRoute.TERMUX, task, "Auto mode: native app inference is unsuitable; use the paired local Termux server.$powerNote")
        if (online && remoteConfigured) {
            val network = if (snapshot.wifiConnected) "Wi-Fi" else if (snapshot.cellularConnected) "mobile data" else "validated internet"
            val dataNote = if (snapshot.metered) " Metered connection detected; no model-weight download is started automatically." else ""
            return NexusRouteDecision(
                NexusRoute.REMOTE,
                task,
                "Auto mode: no safe local route is available; use the configured self-hosted endpoint over $network.$dataNote"
            )
        }
        val reason = when {
            !localCanHandle(task, snapshot.localModelPath) -> "This task needs a compatible local model or dedicated vision, image, speech or training runtime."
            !modelExists -> "No compatible local model is installed and no validated internet route is available."
            !memoryEnough -> "Phone RAM headroom is below the conservative model working-set estimate and no remote route is available."
            !thermalSafe -> "Phone temperature is too high for safe local inference and no remote route is available."
             else -> "No safe execution route is available."
        }
        return NexusRouteDecision(NexusRoute.BLOCKED, task, reason)
    }
}

internal object NexusRuntimeProbe {
    fun read(context: Context, localModelPath: String, localModelLoaded: Boolean): NexusRuntimeSnapshot {
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val active = connectivity.activeNetwork
        val capabilities = active?.let(connectivity::getNetworkCapabilities)
        val validated = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val wifi = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val cellular = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        val memory = ActivityManager.MemoryInfo()
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(memory)
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val percent = if (level >= 0 && scale > 0) (level * 100 / scale) else null
        val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        return NexusRuntimeSnapshot(
            internetValidated = validated, wifiConnected = wifi, cellularConnected = cellular,
            metered = connectivity.isActiveNetworkMetered, availableRamBytes = memory.availMem,
            totalRamBytes = memory.totalMem, thermalStatus = power.currentThermalStatus,
            batteryPercent = percent, charging = charging, localModelPath = localModelPath,
            localModelLoaded = localModelLoaded
        )
    }
}
