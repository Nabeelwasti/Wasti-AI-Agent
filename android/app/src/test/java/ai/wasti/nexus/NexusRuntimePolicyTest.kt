package ai.wasti.nexus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NexusRuntimePolicyTest {
    @Test fun loopbackHttpRecognizesOnlyLiteralLoopbackHosts() {
        assertTrue(NexusRuntimePolicy.isLoopbackHttp("http://localhost:8088"))
        assertTrue(NexusRuntimePolicy.isLoopbackHttp("http://LOCALHOST:8088"))
        assertTrue(NexusRuntimePolicy.isLoopbackHttp("http://127.0.0.1:8088"))
        assertTrue(NexusRuntimePolicy.isLoopbackHttp("http://[::1]:8088"))
        assertFalse(NexusRuntimePolicy.isLoopbackHttp("https://localhost:8088"))
        assertFalse(NexusRuntimePolicy.isLoopbackHttp("http://127.0.0.2:8088"))
        assertFalse(NexusRuntimePolicy.isLoopbackHttp("http://0.0.0.0:8088"))
        assertFalse(NexusRuntimePolicy.isLoopbackHttp("http://localhost.example:8088"))
        assertFalse(NexusRuntimePolicy.isLoopbackHttp("http://example.com:8088"))
        assertFalse(NexusRuntimePolicy.isLoopbackHttp("not a URL"))
    }
    private fun snapshot(
        path: String = "",
        loaded: Boolean = false,
        ram: Long = 8L * 1024 * 1024 * 1024,
        thermal: Int = 0,
        battery: Int? = 80,
        charging: Boolean = false,
        internet: Boolean = false,
        wifi: Boolean = false,
        cellular: Boolean = false,
        metered: Boolean = false
    ) = NexusRuntimeSnapshot(
        internetValidated = internet, wifiConnected = wifi, cellularConnected = cellular,
        metered = metered, availableRamBytes = ram, totalRamBytes = 12L * 1024 * 1024 * 1024,
        thermalStatus = thermal, batteryPercent = battery, charging = charging,
        localModelPath = path, localModelLoaded = loaded
    )

    @Test fun modelFilesAbove750MbAreNotRejectedByTheOldInflatedMemoryMultiplier() {
        val model = File.createTempFile("nexus-large-model", ".gguf")
        try {
            java.io.RandomAccessFile(model, "rw").use { it.setLength(900L * 1024 * 1024) }
            val estimate = NexusRuntimePolicy.estimatedLocalWorkingSet(model.absolutePath)
            assertTrue(estimate < 2L * 1024 * 1024 * 1024)
            val selected = NexusRuntimePolicy.chooseLocalModelPath(
                NexusTask.GENERAL, listOf(model.absolutePath), 4L * 1024 * 1024 * 1024, ""
            )
            assertEquals(model.absolutePath, selected)
        } finally {
            model.delete()
        }
    }

    @Test fun offlineNeverRoutesToInternet() {
        val decision = NexusRuntimePolicy.decide(NexusMode.OFFLINE, snapshot(internet = true), true, prompt = "Hello")
        assertEquals(NexusRoute.BLOCKED, decision.route)
    }

    @Test fun autoUsesLocalWhenModelAndHeadroomAreAvailable() {
        val model = File.createTempFile("nexus-policy", ".gguf")
        try {
            model.writeBytes(ByteArray(1024 * 1024 + 1))
            val decision = NexusRuntimePolicy.decide(NexusMode.AUTO, snapshot(path = model.absolutePath), false, prompt = "Hello")
            assertEquals(NexusRoute.LOCAL, decision.route)
        } finally { model.delete() }
    }

    @Test fun autoChoosesRemoteWhenLocalMemoryIsInsufficientAndInternetIsValidated() {
        val model = File.createTempFile("nexus-policy", ".gguf")
        try {
            model.writeBytes(ByteArray(1024 * 1024 + 1))
            val decision = NexusRuntimePolicy.decide(
                NexusMode.AUTO, snapshot(path = model.absolutePath, ram = 512L * 1024 * 1024, internet = true, cellular = true, metered = true),
                remoteConfigured = true, prompt = "Explain this"
            )
            assertEquals(NexusRoute.REMOTE, decision.route)
            assertTrue(decision.reason.contains("mobile data"))
            assertTrue(decision.reason.contains("Metered"))
        } finally { model.delete() }
    }

    @Test fun autoBlocksWhenOfflineAndNoLocalModelExists() {
        val decision = NexusRuntimePolicy.decide(NexusMode.AUTO, snapshot(), true, prompt = "Hello")
        assertEquals(NexusRoute.BLOCKED, decision.route)
    }

    @Test fun offlineCanUseLoopbackTermuxServerWithoutInternet() {
        val decision = NexusRuntimePolicy.decide(NexusMode.OFFLINE, snapshot(), false, localServerAvailable = true, prompt = "Hello")
        assertEquals(NexusRoute.TERMUX, decision.route)
    }

    @Test fun openRouterFreeOnlyGuardRejectsPaidModelsButLeavesOtherProvidersConfigurable() {
        val openRouter = NexusRuntimePolicy.filterKnownProviderFreeModels(
            "https://openrouter.ai/api/v1",
            listOf("qwen/qwen3:free", "openai/gpt-4o", "deepseek/deepseek-r1:free")
        )
        assertEquals(listOf("qwen/qwen3:free", "deepseek/deepseek-r1:free"), openRouter)
        assertEquals(
            listOf("qwen/qwen3:free", "openai/gpt-4o"),
            NexusRuntimePolicy.filterKnownProviderFreeModels(
                "https://api.example/v1", listOf("qwen/qwen3:free", "openai/gpt-4o")
            )
        )
    }

    @Test fun onlyAutoModeCanFallBackFromTermuxToAConfiguredOnlineProvider() {
        assertTrue(NexusRuntimePolicy.mayFallbackFromTermux(NexusMode.AUTO, true, true))
        assertFalse(NexusRuntimePolicy.mayFallbackFromTermux(NexusMode.OFFLINE, true, true))
        assertFalse(NexusRuntimePolicy.mayFallbackFromTermux(NexusMode.ONLINE, true, true))
        assertFalse(NexusRuntimePolicy.mayFallbackFromTermux(NexusMode.AUTO, false, true))
        assertFalse(NexusRuntimePolicy.mayFallbackFromTermux(NexusMode.AUTO, true, false))
    }

    @Test fun offlineAndAutoCanFallbackFromNativeInferenceToPairedLocalTermux() {
        assertTrue(NexusRuntimePolicy.mayFallbackFromNativeLocalToTermux(NexusMode.OFFLINE, true))
        assertTrue(NexusRuntimePolicy.mayFallbackFromNativeLocalToTermux(NexusMode.AUTO, true))
        assertFalse(NexusRuntimePolicy.mayFallbackFromNativeLocalToTermux(NexusMode.ONLINE, true))
        assertFalse(NexusRuntimePolicy.mayFallbackFromNativeLocalToTermux(NexusMode.OFFLINE, false))
    }

    @Test fun localTermuxUsesLocalHistoryAndNeverInheritsRemoteHistory() {
        val local = listOf("private local question" to "private local answer")
        val remote = listOf("remote question" to "remote answer")
        assertEquals(
            local,
            NexusRuntimePolicy.conversationHistoryForRoute(NexusRoute.TERMUX, local, remote)
        )
        assertEquals(
            local,
            NexusRuntimePolicy.conversationHistoryForRoute(NexusRoute.LOCAL, local, remote)
        )
        assertEquals(
            remote,
            NexusRuntimePolicy.conversationHistoryForRoute(NexusRoute.REMOTE, local, remote)
        )
        assertTrue(
            NexusRuntimePolicy.conversationHistoryForRoute(
                NexusRoute.TERMUX, local, remote, storageAnalysisRequest = true
            ).isEmpty()
        )
    }

    @Test fun modalityTasksAreNotPretendedToBeSupportedByTextOnlyLocalModel() {
        val decision = NexusRuntimePolicy.decide(NexusMode.AUTO, snapshot(internet = false), false, prompt = "Generate image of a red car")
        assertEquals(NexusTask.IMAGE_GENERATION, decision.task)
        assertEquals(NexusRoute.BLOCKED, decision.route)
    }

    @Test fun offlineImageAttachmentWithExtractedOcrCanUseLocalTextReasoning() {
        val model = File.createTempFile("smollm2-135m", ".gguf")
        try {
            model.writeBytes(ByteArray(1024 * 1024 + 1))
            val decision = NexusRuntimePolicy.decide(
                NexusMode.OFFLINE,
                snapshot(path = model.absolutePath, loaded = true),
                remoteConfigured = false,
                prompt = "Analyze this image and explain what the text means",
                localTextEvidenceAvailable = true
            )
            assertEquals(NexusTask.GENERAL, decision.task)
            assertEquals(NexusRoute.LOCAL, decision.route)
            assertTrue(decision.reason.contains("Offline"))
        } finally {
            model.delete()
        }
    }

    @Test fun offlineAudioAttachmentWithExtractedTranscriptCanUseLocalChat() {
        val model = File.createTempFile("smollm2-360m", ".gguf")
        try {
            model.writeBytes(ByteArray(1024 * 1024 + 1))
            val decision = NexusRuntimePolicy.decide(
                NexusMode.OFFLINE,
                snapshot(path = model.absolutePath, loaded = true),
                remoteConfigured = false,
                prompt = "Transcribe this audio and summarize it",
                localTextEvidenceAvailable = true
            )
            assertEquals(NexusTask.GENERAL, decision.task)
            assertEquals(NexusRoute.LOCAL, decision.route)
        } finally {
            model.delete()
        }
    }

    @Test fun offlineImageGenerationStillRequiresADedicatedImageModel() {
        val model = File.createTempFile("qwen3-0.6b", ".gguf")
        try {
            model.writeBytes(ByteArray(1024 * 1024 + 1))
            val decision = NexusRuntimePolicy.decide(
                NexusMode.OFFLINE,
                snapshot(path = model.absolutePath, loaded = true),
                remoteConfigured = false,
                prompt = "Generate image of a red car",
                localTextEvidenceAvailable = true
            )
            assertEquals(NexusTask.IMAGE_GENERATION, decision.task)
            assertEquals(NexusRoute.BLOCKED, decision.route)
        } finally {
            model.delete()
        }
    }

    @Test fun thermalAndBatteryGuardsApplyEvenWhenModelIsLoaded() {
        val model = File.createTempFile("nexus-policy", ".gguf")
        try {
            model.writeBytes(ByteArray(1024 * 1024 + 1))
            val hot = NexusRuntimePolicy.decide(NexusMode.AUTO, snapshot(path = model.absolutePath, loaded = true, thermal = 3), false, prompt = "Hello")
            val lowBatteryLoaded = NexusRuntimePolicy.decide(NexusMode.AUTO, snapshot(path = model.absolutePath, loaded = true, battery = 5), false, prompt = "Hello")
            val lowBatteryColdStart = NexusRuntimePolicy.decide(NexusMode.OFFLINE, snapshot(path = model.absolutePath, loaded = false, battery = 5), false, prompt = "Hello")
            assertEquals(NexusRoute.BLOCKED, hot.route)
            assertEquals(NexusRoute.LOCAL, lowBatteryLoaded.route)
            assertTrue(lowBatteryLoaded.reason.contains("continuing", ignoreCase = true))
            assertEquals(NexusRoute.LOCAL, lowBatteryColdStart.route)
            assertTrue(lowBatteryColdStart.reason.contains("low", ignoreCase = true))
        } finally { model.delete() }
    }


    @Test fun offlineRejectsUnsupportedFilesEvenWhenTheyExistAndHaveEnoughMemory() {
        val model = File.createTempFile("not-a-model", ".txt")
        try {
            model.writeBytes(ByteArray(2 * 1024 * 1024))
            val decision = NexusRuntimePolicy.decide(
                NexusMode.OFFLINE, snapshot(path = model.absolutePath, loaded = true),
                remoteConfigured = false, prompt = "Hello"
            )
            assertEquals(NexusRoute.BLOCKED, decision.route)
            assertTrue(decision.reason.contains("No valid local model"))
        } finally {
            model.delete()
        }
    }

    @Test fun offlineRejectsIncompleteModelFilesBeforeSelectingLocalRoute() {
        val model = File.createTempFile("partial-qwen3", ".gguf")
        try {
            model.writeBytes(ByteArray(1024))
            val decision = NexusRuntimePolicy.decide(
                NexusMode.OFFLINE, snapshot(path = model.absolutePath, loaded = true),
                remoteConfigured = false, prompt = "Hello"
            )
            assertEquals(NexusRoute.BLOCKED, decision.route)
            assertTrue(decision.reason.contains("No valid local model"))
        } finally {
            model.delete()
        }
    }

    @Test fun modelSelectionSkipsPartialFilesAndKeepsOtherInstalledModelsAvailable() {
        val partial = File.createTempFile("qwen3-1.7b", ".gguf")
        val valid = File.createTempFile("SmolLM2-135M-Instruct", ".gguf")
        try {
            partial.writeBytes(ByteArray(1024))
            valid.writeBytes(ByteArray(2 * 1024 * 1024))
            assertEquals(
                valid.absolutePath,
                NexusRuntimePolicy.chooseLocalModelPath(
                    NexusTask.GENERAL,
                    listOf(partial.absolutePath, valid.absolutePath),
                    1024L * 1024 * 1024,
                    partial.absolutePath
                )
            )
        } finally {
            partial.delete()
            valid.delete()
        }
    }

    @Test fun catalogueRamFloorMatchesDownloadedAndImportedModelFileNames() {
        val model = WorkspaceModel(
            id = "qwen3-1.7b", family = "Qwen3", displayName = "Qwen3 1.7B",
            fileName = "Qwen3-1.7B-Q3_K_M.gguf", quantization = "Q3_K_M",
            sizeBytes = 1_073_242_208L, sha256 = "a".repeat(64), status = "ready",
            license = "Apache-2.0", source = "https://huggingface.co/example/qwen3",
            sourceRevision = "b".repeat(40), minimumAvailableRamGb = 4.8, note = "Test manifest"
        )
        val expected = (4.8 * 1024.0 * 1024.0 * 1024.0).toLong()
        assertEquals(expected, NexusRuntimePolicy.catalogueMinimumAvailableRamBytes(
            "/Documents/WASTI-NEXUS-Models/qwen3-1.7b-Qwen3-1.7B-Q3_K_M.gguf", listOf(model)
        ))
        assertEquals(expected, NexusRuntimePolicy.catalogueMinimumAvailableRamBytes(
            "/Documents/WASTI-NEXUS-Models/1234-Qwen3-1.7B-Q3_K_M.gguf", listOf(model)
        ))
    }

    @Test fun modelSelectionUsesPinnedCatalogueRamFloorsToChooseSmallerInstalledModels() {
        val directory = java.nio.file.Files.createTempDirectory("nexus-model-ram-floor").toFile()
        val large = File(directory, "qwen3-1.7b-Qwen3-1.7B-Q3_K_M.gguf")
        val small = File(directory, "SmolLM2-135M-Instruct-Q3_K_M.gguf")
        try {
            large.writeBytes(ByteArray(2 * 1024 * 1024))
            small.writeBytes(ByteArray(2 * 1024 * 1024))
            val requirements = listOf(
                WorkspaceModel(
                    id = "qwen3-1.7b", family = "Qwen3", displayName = "Qwen3 1.7B",
                    fileName = "qwen3-1.7b-Qwen3-1.7B-Q3_K_M.gguf", quantization = "Q3_K_M",
                    sizeBytes = 1_073_242_208L, sha256 = "a".repeat(64), status = "ready",
                    license = "Apache-2.0", source = "https://huggingface.co/example/qwen3",
                    sourceRevision = "b".repeat(40), minimumAvailableRamGb = 4.8, note = "Test"
                ),
                WorkspaceModel(
                    id = "smollm2-135m", family = "SmolLM2", displayName = "SmolLM2 135M",
                    fileName = "SmolLM2-135M-Instruct-Q3_K_M.gguf", quantization = "Q3_K_M",
                    sizeBytes = 93_511_232L, sha256 = "c".repeat(64), status = "ready",
                    license = "Apache-2.0", source = "https://huggingface.co/example/smollm",
                    sourceRevision = "d".repeat(40), minimumAvailableRamGb = 2.5, note = "Test"
                )
            )
            assertEquals(
                small.absolutePath,
                NexusRuntimePolicy.chooseLocalModelPath(
                    NexusTask.GENERAL, listOf(large.absolutePath, small.absolutePath),
                    3L * 1024 * 1024 * 1024, large.absolutePath, requirements
                )
            )
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun onlyTextTasksAreCurrentlyEligibleForLocalChatRuntime() {
        assertTrue(NexusRuntimePolicy.localCanHandle(NexusTask.GENERAL, "qwen3-1.7b.gguf"))
        assertTrue(NexusRuntimePolicy.localCanHandle(NexusTask.CODING, "qwen2.5-coder-1.5b.gguf"))
        assertFalse(NexusRuntimePolicy.localCanHandle(NexusTask.VISION, "qwen3-1.7b.gguf"))
        assertFalse(NexusRuntimePolicy.localCanHandle(NexusTask.TRAINING, "qwen3-1.7b.gguf"))
    }

    @Test fun autoSelectsTaskSpecialistFromInstalledModelsWithinRamBudget() {
        val coder = File.createTempFile("qwen2.5-coder-1.5b", ".gguf")
        val general = File.createTempFile("qwen3-1.7b", ".gguf")
        try {
            coder.writeBytes(ByteArray(20 * 1024 * 1024))
            general.writeBytes(ByteArray(20 * 1024 * 1024))
            val paths = listOf(general.absolutePath, coder.absolutePath)
            val coding = NexusRuntimePolicy.chooseLocalModelPath(NexusTask.CODING, paths, 6L * 1024 * 1024 * 1024, general.absolutePath)
            val chat = NexusRuntimePolicy.chooseLocalModelPath(NexusTask.GENERAL, paths, 6L * 1024 * 1024 * 1024, general.absolutePath)
            assertEquals(coder.absolutePath, coding)
            assertEquals(general.absolutePath, chat)
        } finally {
            coder.delete()
            general.delete()
        }
    }

    @Test fun autoDoesNotChooseLocalModelWhenNoCandidateFitsAvailableRam() {
        val model = File.createTempFile("qwen3", ".gguf")
        try {
            model.writeBytes(ByteArray(1024 * 1024 + 1))
            val chosen = NexusRuntimePolicy.chooseLocalModelPath(
                NexusTask.GENERAL, listOf(model.absolutePath), 128L * 1024 * 1024, model.absolutePath
            )
            assertEquals("", chosen)
        } finally {
            model.delete()
        }
    }

    @Test fun routerAliasesCannotMasqueradeAsACompatibleLocalServerModel() {
        assertFalse(NexusRuntimePolicy.hasCompatibleRemoteModel(listOf("nexus-auto", "nexus-hybrid"), NexusTask.CODING))
        assertTrue(NexusRuntimePolicy.hasCompatibleRemoteModel(
            listOf("nexus-auto", "qwen2.5-coder-1.5b-instruct-q4_k_m.gguf"),
            NexusTask.CODING
        ))
    }

    @Test fun apiRootNormalizationHandlesTrailingAndVersionSlashes() {
        assertEquals("http://localhost:8088/v1", NexusRuntimePolicy.normalizeApiRoot("http://localhost:8088/"))
        assertEquals("https://gateway.example/v1", NexusRuntimePolicy.normalizeApiRoot("https://gateway.example/v1/"))
        assertEquals("https://gateway.example/v1", NexusRuntimePolicy.normalizeApiRoot("https://gateway.example/"))
    }

    @Test fun routerAliasesDoNotCountAsIndependentRemoteBrains() {
        assertEquals(0, NexusRuntimePolicy.configuredRemoteBrainCount(emptyList()))
        assertEquals(1, NexusRuntimePolicy.configuredRemoteBrainCount(listOf("qwen", "nexus-auto")))
        assertEquals(2, NexusRuntimePolicy.configuredRemoteBrainCount(listOf("qwen", "llama", "nexus-auto", "nexus-hybrid")))
    }

    @Test fun localReasoningAndCodingRoutesRequireAppropriateModelFamilies() {
        assertTrue(NexusRuntimePolicy.localCanHandle(NexusTask.REASONING, "DeepSeek-R1-Distill-Qwen-1.5B-Q3_K_M.gguf"))
        assertTrue(NexusRuntimePolicy.localCanHandle(NexusTask.REASONING, "Qwen3-1.7B-Q3_K_M.gguf"))
        assertFalse(NexusRuntimePolicy.localCanHandle(NexusTask.REASONING, "SmolLM2-135M-Instruct-Q3_K_M.gguf"))
        assertTrue(NexusRuntimePolicy.localCanHandle(NexusTask.CODING, "qwen2.5-coder-1.5b-instruct-q4_k_m.gguf"))
        assertTrue(NexusRuntimePolicy.localCanHandle(NexusTask.CODING, "qwen2.5-1.5b-instruct-q4_k_m.gguf"))
        assertFalse(NexusRuntimePolicy.localCanHandle(NexusTask.CODING, "SmolLM2-135M-Instruct-Q3_K_M.gguf"))
    }

    @Test fun liteRtContextBudgetScalesWithAvailableRam() {
        assertEquals(
            2048,
            NexusRuntimePolicy.liteRtContextTokenBudget(1024L * 1024 * 1024)
        )
        assertEquals(
            4096,
            NexusRuntimePolicy.liteRtContextTokenBudget(2L * 1024 * 1024 * 1024)
        )
        assertEquals(
            8192,
            NexusRuntimePolicy.liteRtContextTokenBudget(3L * 1024 * 1024 * 1024)
        )
    }

    @Test fun lowRamAutoSelectionChoosesBestRankedModelThatFitsTheMeasuredBudget() {
        val qwen = File.createTempFile("qwen2.5-0.5b", ".gguf")
        val smallest = File.createTempFile("SmolLM2-135M-Instruct", ".gguf")
        val large = File.createTempFile("qwen3-1.7b", ".gguf")
        val smollm = File.createTempFile("smollm2-1.7b", ".gguf")
        try {
            java.io.RandomAccessFile(qwen, "rw").use { it.setLength(500L * 1024 * 1024) }
            java.io.RandomAccessFile(smallest, "rw").use { it.setLength(90L * 1024 * 1024) }
            java.io.RandomAccessFile(large, "rw").use { it.setLength(1024L * 1024 * 1024) }
            java.io.RandomAccessFile(smollm, "rw").use { it.setLength(1024L * 1024 * 1024) }
            val selected = NexusRuntimePolicy.chooseLocalModelPath(
                NexusTask.GENERAL,
                listOf(large.absolutePath, smollm.absolutePath, smallest.absolutePath, qwen.absolutePath),
                1536L * 1024 * 1024,
                ""
            )
            assertEquals(qwen.absolutePath, selected)
            assertTrue(NexusRuntimePolicy.estimatedLocalWorkingSet(large.absolutePath) > 1536L * 1024 * 1024)
            assertTrue(NexusRuntimePolicy.estimatedLocalWorkingSet(smollm.absolutePath) > 1536L * 1024 * 1024)
            assertTrue(NexusRuntimePolicy.estimatedLocalWorkingSet(smallest.absolutePath) < 1024L * 1024 * 1024)
        } finally {
            qwen.delete()
            smallest.delete()
            large.delete()
            smollm.delete()
        }
    }

    @Test fun classifierRoutesNaturalLanguageExplanationsToReasoningModels() {
        assertEquals(NexusTask.REASONING, NexusRuntimePolicy.classify("Why does my phone battery drain quickly?"))
        assertEquals(NexusTask.REASONING, NexusRuntimePolicy.classify("Explain photosynthesis in simple words"))
        assertEquals(NexusTask.REASONING, NexusRuntimePolicy.classify("Compare these two options step by step"))
        assertEquals(NexusTask.REASONING, NexusRuntimePolicy.classify("Help me troubleshoot the root cause"))
        assertEquals(NexusTask.GENERAL, NexusRuntimePolicy.classify("Hello, how are you?"))
    }

    @Test fun fileSearchUsesTextReasoningInsteadOfVisionOnlyRouting() {
        assertEquals(
            NexusTask.GENERAL,
            NexusRuntimePolicy.classify("Find my passport photo", fileSearchRequest = true)
        )
        assertEquals(
            NexusTask.REASONING,
            NexusRuntimePolicy.classify(
                "Compare my last two payslips",
                fileSearchRequest = true,
                deepFileAnalysis = true
            )
        )
        assertEquals(NexusTask.REASONING, NexusRuntimePolicy.classify("Explain photosynthesis in simple words"))
    }

    @Test fun offlineFileSearchDoesNotGetBlockedAsAnImageGenerationTask() {
        val model = File.createTempFile("nexus-general", ".gguf")
        try {
            model.writeBytes(ByteArray(1024 * 1024 + 1))
            val decision = NexusRuntimePolicy.decide(
                NexusMode.OFFLINE,
                snapshot(path = model.absolutePath, loaded = true),
                remoteConfigured = false,
                prompt = "Find my passport photo",
                fileSearchRequest = true
            )
            assertEquals(NexusTask.GENERAL, decision.task)
            assertEquals(NexusRoute.LOCAL, decision.route)
        } finally {
            model.delete()
        }
    }

    @Test fun offlineDeepFileAnalysisUsesTheReasoningModelCapabilityRoute() {
        val model = File.createTempFile("qwen3-1.7b", ".gguf")
        try {
            model.writeBytes(ByteArray(1024 * 1024 + 1))
            val decision = NexusRuntimePolicy.decide(
                NexusMode.OFFLINE,
                snapshot(path = model.absolutePath, loaded = true),
                remoteConfigured = false,
                prompt = "Compare my last two payslips",
                fileSearchRequest = true,
                deepFileAnalysis = true
            )
            assertEquals(NexusTask.REASONING, decision.task)
            assertEquals(NexusRoute.LOCAL, decision.route)
        } finally {
            model.delete()
        }
    }

    @Test fun classifierRecognizesOrdinaryImageAndCodeRequests() {
        assertEquals(NexusTask.VISION, NexusRuntimePolicy.classify("What is in this photo?"))
        assertEquals(NexusTask.VISION, NexusRuntimePolicy.classify("Describe the image of a dog"))
        assertEquals(NexusTask.CODING, NexusRuntimePolicy.classify("Show code to sort a list"))
    }

    @Test fun termuxFallbackIsBlockedByThermalRiskButLowBatteryIsOnlyAnAdvisory() {
        val hot = NexusRuntimePolicy.decide(
            NexusMode.OFFLINE, snapshot(thermal = 3), false, localServerAvailable = true, prompt = "Hello"
        )
        val lowBattery = NexusRuntimePolicy.decide(
            NexusMode.OFFLINE, snapshot(battery = 5), false, localServerAvailable = true, prompt = "Hello"
        )
        assertEquals(NexusRoute.BLOCKED, hot.route)
        assertEquals(NexusRoute.TERMUX, lowBattery.route)
        assertTrue(lowBattery.reason.contains("low", ignoreCase = true))
        assertTrue(lowBattery.reason.contains("continuing", ignoreCase = true))
    }

    @Test fun autoPrefersGatewayAutoRouteWhenGatewayAdvertisesIt() {
        assertEquals(
            "nexus-auto",
            NexusRuntimePolicy.selectRemoteModelId(
                NexusTask.REASONING, listOf("qwen3-8b", "nexus-auto", "nexus-hybrid"),
                preferredId = "qwen3-8b", preferGatewayAuto = true
            )
        )
    }

    @Test fun autoUsesDirectCompatibleModelWhenNoGatewayAutoRouteExists() {
        assertEquals(
            "Qwen3-8B-Instruct",
            NexusRuntimePolicy.selectRemoteModelId(
                NexusTask.REASONING, listOf("Qwen3-8B-Instruct", "Llama-3.2-1B"),
                preferredId = "", preferGatewayAuto = true
            )
        )
    }

    @Test fun preferredCompatibleModelIsPreservedForDirectEndpoint() {
        assertEquals(
            "Qwen2.5-Coder-7B",
            NexusRuntimePolicy.selectRemoteModelId(
                NexusTask.CODING, listOf("Qwen2.5-Coder-7B", "Qwen3-8B"),
                preferredId = "Qwen2.5-Coder-7B", preferGatewayAuto = false
            )
        )
    }

    @Test fun incompatiblePreferredModelFallsBackToCompatibleModel() {
        assertEquals(
            "Qwen2.5-Coder-7B",
            NexusRuntimePolicy.selectRemoteModelId(
                NexusTask.CODING, listOf("Llama-3.2-1B", "Qwen2.5-Coder-7B"),
                preferredId = "Llama-3.2-1B", preferGatewayAuto = false
            )
        )
    }

    @Test fun directVisionRoutingRequiresVisionLikeModelIdentifier() {
        assertEquals(
            "Qwen2-VL-7B",
            NexusRuntimePolicy.selectRemoteModelId(
                NexusTask.VISION, listOf("Qwen2-VL-7B", "Qwen3-8B"),
                preferredId = "Qwen3-8B", preferGatewayAuto = false
            )
        )
    }

    @Test fun noCompatibleRemoteModelReturnsNull() {
        assertTrue(
            NexusRuntimePolicy.selectRemoteModelId(
                NexusTask.CODING, listOf("Llama-3.2-1B", "Gemma-2B"),
                preferredId = "Gemma-2B", preferGatewayAuto = false
            ) == null
        )
    }


    @Test fun gatewayAliasAloneDoesNotCountAsAConfiguredInferenceModel() {
        assertTrue(
            NexusRuntimePolicy.selectRemoteModelId(
                NexusTask.GENERAL, listOf("nexus-auto", "nexus-hybrid"),
                preferredId = "", preferGatewayAuto = true
            ) == null
        )
    }

    @Test fun termuxSelectionNeverReturnsGatewayAliases() {
        assertEquals(
            "Qwen3-8B",
            NexusRuntimePolicy.selectRemoteModelId(
                NexusTask.GENERAL, listOf("nexus-auto", "nexus-hybrid", "Qwen3-8B"),
                preferredId = "nexus-auto", preferGatewayAuto = false
            )
        )
    }


    @Test fun TermuxTextServerIsNotAdvertisedAsVisionCapable() {
        assertFalse(NexusRuntimePolicy.hasCompatibleRemoteModel(listOf("Qwen2-VL-7B"), NexusTask.VISION))
        assertEquals(
            "Qwen2-VL-7B",
            NexusRuntimePolicy.selectRemoteModelId(
                NexusTask.VISION, listOf("Qwen2-VL-7B", "Qwen3-8B"),
                preferredId = "", preferGatewayAuto = false
            )
        )
    }


    @Test fun autoPrefersNativeAndroidForReasoningAndCodingBeforeRemoteHost() {
        val localModel = File.createTempFile("qwen3-1.7b", ".gguf")
        try {
            localModel.writeBytes(ByteArray(1024 * 1024 + 1))
            val reasoning = NexusRuntimePolicy.decide(
                NexusMode.AUTO, snapshot(path = localModel.absolutePath, internet = true),
                remoteConfigured = true, prompt = "Research and compare several technical architectures"
            )
            val coding = NexusRuntimePolicy.decide(
                NexusMode.AUTO, snapshot(path = localModel.absolutePath, internet = true),
                remoteConfigured = true, prompt = "Debug this Kotlin program and write code"
            )
            assertEquals(NexusRoute.LOCAL, reasoning.route)
            assertEquals(NexusRoute.LOCAL, coding.route)
        } finally { localModel.delete() }
    }

    @Test fun autoUsesTermuxBeforeOnlineInferenceWhenNativeModelCannotFit() {
        val localModel = File.createTempFile("qwen3-1.7b", ".gguf")
        try {
            localModel.writeBytes(ByteArray(1024 * 1024 + 1))
            val decision = NexusRuntimePolicy.decide(
                NexusMode.AUTO,
                snapshot(ram = 800L * 1024 * 1024, internet = true),
                remoteConfigured = true,
                localServerAvailable = true,
                prompt = "Explain this"
            )
            assertEquals(NexusRoute.TERMUX, decision.route)
        } finally { localModel.delete() }
    }

    @Test fun autoUsesOnlineInferenceOnlyAfterBothLocalRuntimesAreUnavailable() {
        val decision = NexusRuntimePolicy.decide(
            NexusMode.AUTO,
            snapshot(internet = true),
            remoteConfigured = true,
            localServerAvailable = false,
            prompt = "Explain this"
        )
        assertEquals(NexusRoute.REMOTE, decision.route)
    }


    @Test fun hybridRequiresGatewayOrchestratorAliasAndTwoDistinctModels() {
        assertFalse(NexusRuntimePolicy.supportsHybrid(listOf("qwen3-8b", "llama-8b")))
        assertFalse(NexusRuntimePolicy.supportsHybrid(listOf("nexus-hybrid", "qwen3-8b")))
        assertTrue(NexusRuntimePolicy.supportsHybrid(listOf("nexus-hybrid", "qwen3-8b", "llama-8b")))
    }



    @Test fun smallInstalledModelCanFitOnAThreeGigabyteClassPhoneWhenHeadroomIsAdequate() {
        val model = File.createTempFile("SmolLM2-135M-Instruct", ".gguf")
        try {
            java.io.RandomAccessFile(model, "rw").use { it.setLength(90L * 1024 * 1024) }
            val estimate = NexusRuntimePolicy.estimatedLocalWorkingSet(model.absolutePath)
            assertTrue("A small quantized model should not inherit a 2.5 GiB catalogue floor", estimate < 1024L * 1024 * 1024)
            assertEquals(
                model.absolutePath,
                NexusRuntimePolicy.chooseLocalModelPath(
                    NexusTask.GENERAL, listOf(model.absolutePath), 1024L * 1024 * 1024, ""
                )
            )
        } finally {
            model.delete()
        }
    }

    @Test fun explicitlySelectedCompatibleModelIsKeptWhenItFits() {
        val selected = File.createTempFile("SmolLM2-135M-Instruct", ".gguf")
        val other = File.createTempFile("qwen2.5-0.5b", ".gguf")
        try {
            selected.writeBytes(ByteArray(1024 * 1024 + 1))
            other.writeBytes(ByteArray(1024 * 1024 + 1))
            assertEquals(
                selected.absolutePath,
                NexusRuntimePolicy.chooseLocalModelPath(
                    NexusTask.GENERAL, listOf(other.absolutePath, selected.absolutePath),
                    1024L * 1024 * 1024, selected.absolutePath
                )
            )
        } finally {
            selected.delete()
            other.delete()
        }
    }

    @Test fun offlineFailureExplainsWhenNoLocalModelIsInstalled() {
        val decision = NexusRuntimePolicy.decide(
            NexusMode.OFFLINE, snapshot(), remoteConfigured = false, prompt = "Hello"
        )
        assertEquals(NexusRoute.BLOCKED, decision.route)
        assertTrue(decision.reason.contains("No valid local model"))
        assertTrue(decision.reason.contains("never uses the internet"))
    }

    @Test fun offlineLowMemoryFailureReportsAvailableAndEstimatedMemory() {
        val model = File.createTempFile("SmolLM2-135M-Instruct", ".gguf")
        try {
            java.io.RandomAccessFile(model, "rw").use { it.setLength(90L * 1024 * 1024) }
            val decision = NexusRuntimePolicy.decide(
                NexusMode.OFFLINE,
                snapshot(path = model.absolutePath, ram = 256L * 1024 * 1024),
                remoteConfigured = false,
                prompt = "Hello"
            )
            assertEquals(NexusRoute.BLOCKED, decision.route)
            assertTrue(decision.reason.contains("available"))
            assertTrue(decision.reason.contains("working-set estimate"))
        } finally {
            model.delete()
        }
    }

    @Test fun offlineModeSelectsAnInstalledModelWhenNoModelIsCurrentlySelected() {
        val model = File.createTempFile("SmolLM2-135M-Instruct", ".gguf")
        try {
            model.writeBytes(ByteArray(1024 * 1024 + 1))
            assertEquals(
                model.absolutePath,
                NexusRuntimePolicy.selectLocalModelPath(
                    NexusMode.OFFLINE, NexusTask.GENERAL, listOf(model.absolutePath),
                    1024L * 1024 * 1024, ""
                )
            )
            assertEquals(
                "kept-for-online-mode",
                NexusRuntimePolicy.selectLocalModelPath(
                    NexusMode.ONLINE, NexusTask.GENERAL, listOf(model.absolutePath),
                    1024L * 1024 * 1024, "kept-for-online-mode"
                )
            )
        } finally {
            model.delete()
        }
    }

    @Test fun localGenerationBudgetShrinksWhenAvailableRamFalls() {
        assertEquals(128, NexusRuntimePolicy.localPredictionBudget(512L * 1024 * 1024))
        assertEquals(256, NexusRuntimePolicy.localPredictionBudget(1024L * 1024 * 1024))
        assertEquals(384, NexusRuntimePolicy.localPredictionBudget(2L * 1024 * 1024 * 1024))
        assertEquals(512, NexusRuntimePolicy.localPredictionBudget(3L * 1024 * 1024 * 1024))
    }

    @Test fun nativeTextRuntimeKeepsChatAvailableWhenAgentToolsAreEnabledButTermuxIsUnavailable() {
        val original = NexusRouteDecision(NexusRoute.LOCAL, NexusTask.GENERAL, "native route")
        val resolved = NexusRuntimePolicy.resolveAgentToolRoute(original, toolsEnabled = true, termuxAvailable = false)
        assertEquals(NexusRoute.LOCAL, resolved.route)
        assertTrue(resolved.reason.contains("text-only", ignoreCase = true))
    }

    @Test fun toolEnabledLocalChatUsesTermuxOnlyWhenItsCompatibleRuntimeIsAvailable() {
        val original = NexusRouteDecision(NexusRoute.LOCAL, NexusTask.GENERAL, "native route")
        val resolved = NexusRuntimePolicy.resolveAgentToolRoute(original, toolsEnabled = true, termuxAvailable = true)
        assertEquals(NexusRoute.TERMUX, resolved.route)
    }

    @Test fun nativeLiteRtLmToolRuntimeTakesPriorityOverTermux() {
        val original = NexusRouteDecision(NexusRoute.LOCAL, NexusTask.GENERAL, "native route")
        val resolved = NexusRuntimePolicy.resolveAgentToolRoute(
            original,
            toolsEnabled = true,
            termuxAvailable = true,
            nativeToolsAvailable = true
        )
        assertEquals(NexusRoute.LOCAL, resolved.route)
        assertTrue(resolved.reason.contains("LiteRT-LM"))
        assertTrue(resolved.reason.contains("approval"))
    }

    @Test fun disabledAgentToolsDoNotChangeTheSelectedLocalRoute() {
        val original = NexusRouteDecision(NexusRoute.LOCAL, NexusTask.GENERAL, "native route")
        val resolved = NexusRuntimePolicy.resolveAgentToolRoute(original, toolsEnabled = false, termuxAvailable = true)
        assertEquals(original, resolved)
    }

    @Test fun litertlmAdmissionUsesAMinimumFloorInsteadOfModelFileSizeAsRam() {
        val model = File.createTempFile("gemma4-large", ".litertlm")
        try {
            java.io.RandomAccessFile(model, "rw").use { it.setLength(4900L * 1024 * 1024) }
            assertEquals(
                768L * 1024 * 1024,
                NexusRuntimePolicy.minimumLocalAdmissionBytes(model.absolutePath)
            )
            assertTrue(NexusRuntimePolicy.estimatedLocalWorkingSet(model.absolutePath) > 6L * 1024 * 1024 * 1024)
            val decision = NexusRuntimePolicy.decide(
                NexusMode.OFFLINE,
                snapshot(path = model.absolutePath, ram = 1024L * 1024 * 1024),
                remoteConfigured = false,
                prompt = "Hello"
            )
            assertEquals(NexusRoute.LOCAL, decision.route)
            assertTrue(decision.reason.contains("LiteRT-LM", ignoreCase = true).not())
        } finally {
            model.delete()
        }
    }

    @Test fun selectedLiteRtLmModelIsPreservedByAutomaticLocalSelection() {
        val model = File.createTempFile("qwen3-1.7b", ".litertlm")
        try {
            model.writeBytes(ByteArray(2 * 1024 * 1024))
            assertEquals(
                model.absolutePath,
                NexusRuntimePolicy.chooseLocalModelPath(
                    NexusTask.GENERAL,
                    listOf(model.absolutePath),
                    1024L * 1024 * 1024,
                    model.absolutePath
                )
            )
            assertEquals(
                "",
                NexusRuntimePolicy.chooseLocalModelPath(
                    NexusTask.GENERAL,
                    listOf(model.absolutePath),
                    512L * 1024 * 1024,
                    model.absolutePath
                )
            )
        } finally {
            model.delete()
        }
    }

}
