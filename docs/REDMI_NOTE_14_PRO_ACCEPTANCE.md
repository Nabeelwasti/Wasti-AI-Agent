# Redmi Note 14 Pro / HyperOS Acceptance Checklist

**Target release:** WASTI NEXUS 0.5.66 (versionCode 71), signed and hosted-emulator-upgrade-verified in [release run 51794197625](https://github.com/Nabeelwasti/Wasti-AI-Agent/actions/runs/51794197625), built from commit `76f2f777e28980b888aeeea0c3cb5b1938e049f9`. APK SHA-256: `bc5d9d3f181f5d2eb4aab031bd3068a1f443c846edd00e58911627559b1a9130`. This checklist remains pending physical execution on the Redmi Note 14 Pro / HyperOS.  
**Purpose:** Validate real-device behavior that GitHub-hosted Android emulators cannot certify.

> Do not uninstall an existing working build until you have backed up important chats, personal notes and model files. Keep the previous signed APK available for rollback.

## 1. Install and first launch

- [ ] Confirm the APK is signed and its SHA-256 matches the release artifact metadata.
- [ ] Install over the existing WASTI NEXUS package (do not clear app data).
- [ ] Confirm Android reports version 0.5.66 / versionCode 71.
- [ ] Launch the app, close it, and launch it again.
- [ ] Reboot the phone and launch again.
- [ ] Confirm no crash loop, blank screen, frozen splash screen or repeated permission prompt.
- [ ] Test system Back, in-app Back and edge-swipe Back from nested screens.
- [ ] Open Settings, Models, Memory, Files and Chat, then return to Chat.

## 2. Chat and inference routing

- [ ] Send a short normal chat prompt and verify the send button responds once.
- [ ] Send a longer prompt and verify streaming, stop/cancel and retry behavior.
- [ ] Enable AI-requested phone tools, load a verified tool-capable `.litertlm` model, and request the harmless `nexus_open_call_history` handoff.
- [ ] Confirm the approval dialog names the exact action; decline it and verify the dialer does not open and the encrypted audit records denial.
- [ ] Repeat and approve; verify only the system dialer opens, no call is placed, NEXUS does not read call history, and the audit records the bounded action result.
- [ ] Disable AI-requested tools and repeat; verify no phone action executes. Confirm GGUF uses the configured Termux tool route or remains text-only when no compatible tool runtime is available.
- [ ] Load a compatible local model and complete a chat with Wi-Fi and mobile data disabled.
- [ ] Force-stop and reopen the app; verify the local model can be loaded again.
- [ ] Enable Auto mode with the configured Termux loopback server and confirm the app probes it before use.
- [ ] Stop the Termux server and confirm Auto falls back only to a configured and permitted route.
- [ ] Confirm Offline mode never silently sends prompt or file contents to a remote provider.
- [ ] With battery below 12%, confirm the app shows an advisory but does not block safe inference.
- [ ] Confirm thermal or genuinely insufficient RAM conditions still block unsafe inference with a clear explanation.

## 3. Model downloads and recovery

- [ ] Import a known-good .litertlm model from device storage and confirm it appears in the installed model list.
- [ ] Load a small supported .litertlm model with the phone cool and adequate free RAM; confirm initialization occurs without UI freeze.
- [ ] Send multiple turns and confirm the same LiteRT-LM Conversation retains its session context and streams output.
- [ ] Switch from LiteRT-LM to GGUF and back; confirm the previous heavyweight engine is released before the next is initialized.
- [ ] Try an unsupported or corrupt .litertlm file; confirm a clear load error, no crash loop, and no deletion of the installed file.
- [ ] Repeat a LiteRT-LM load/unload cycle and monitor memory reclamation, thermal state and battery use.
- [ ] Record exact model SHA-256, runtime version, backend, free RAM, load time, peak RSS/PSS, first-token latency and decode tokens/sec. Do not treat a successful load as proof every multi-GB model fits.

- [ ] Start a model download on stable Wi-Fi and verify progress increases.
- [ ] Interrupt the network midway, return to the app and retry.
- [ ] Force-stop the app during a download, reopen it and retry.
- [ ] Confirm a resumed download does not append bytes from a different model revision.
- [ ] Confirm checksum mismatch rejects the file and does not mark it as installed.
- [ ] Confirm invalid GGUF metadata rejects the file.
- [ ] Confirm a verified model is moved into the active model directory only after full validation.
- [ ] Confirm uninstall/reinstall behavior for model files matches the documented storage location and does not silently delete shared model files.

## 4. Google Drive model restore

- [ ] Connect the intended Drive account and select a known model.
- [ ] Start a restore and interrupt it around the middle of the transfer.
- [ ] Force-stop the app and reopen it.
- [ ] Retry the same model restore.
- [ ] Confirm the saved partial file is compared against the source prefix before resuming.
- [ ] Confirm progress continues from the verified byte offset rather than restarting at zero.
- [ ] Confirm the final byte count, SHA-256 and GGUF metadata all pass.
- [ ] Confirm the installed model is selectable and loads successfully.
- [ ] Repeat once with low free storage and confirm a clear, recoverable error rather than a crash.

## 5. Document indexing and collection analysis

Use a small test folder containing several supported text documents and a larger folder with more than eight analysis chunks.

- [ ] Grant shared-storage access only after the app explains why it is needed.
- [ ] Scan a folder and note visited, extracted, reused, added/updated, removed, unsupported and failed counts.
- [ ] Confirm the app reports extraction limits and does not claim to have read unsupported or inaccessible files.
- [ ] Add a new supported document and scan again; confirm it is indexed.
- [ ] Edit an indexed document and scan again; confirm it is refreshed.
- [ ] Delete an indexed document and scan again; confirm the stale entry is pruned.
- [ ] Request analysis of the full test collection.
- [ ] Confirm each bounded stage reports progress and the final synthesis includes source filename/path/chunk references.
- [ ] Confirm the report states partial coverage when the scan is truncated or has extraction errors.
- [ ] Confirm file contents are not sent online unless the explicit file-context sharing setting is enabled.
- [ ] Confirm Android/data, Android/obb, app-private folders and other restricted locations are not falsely reported as fully scanned.

## 6. Encrypted memory snapshot

- [ ] Create a personal-memory note that is safe to use as test data.
- [ ] Create an encrypted memory snapshot with a recovery passphrase.
- [ ] Confirm the snapshot does not contain readable plaintext notes or chat content.
- [ ] Attempt restore with an incorrect passphrase; confirm it fails without changing existing notes.
- [ ] Restore with the correct passphrase; confirm the saved note returns.
- [ ] If testing reinstall recovery, first preserve the encrypted snapshot outside the app's private storage.
- [ ] Reinstall and restore the snapshot; confirm personal notes are re-encrypted into the new installation's Android Keystore.
- [ ] Confirm the document knowledge index is rebuilt by a fresh permissioned scan; it is intentionally not part of the portable memory snapshot.

## 7. Stability, resource use and privacy

- [ ] Repeat a normal chat, model load and document scan after a reboot.
- [ ] Watch for excessive battery drain, sustained overheating, UI freezes or memory-pressure kills.
- [ ] Confirm large scans and downloads can be cancelled and retried.
- [ ] Confirm no private recovery passphrase, API key, document body or raw personal note appears in logs or error messages.
- [ ] Confirm permissions can be denied and the app degrades gracefully without claiming access.
- [ ] Confirm the app remains usable after returning from Android Settings.
- [ ] Tap the response Speak control with an installed offline voice and verify speech plays with Wi-Fi and mobile data disabled.
- [ ] Confirm a network-only TTS voice is never selected; when no offline voice exists, verify the app gives clear setup instructions and does not synthesize online.
- [ ] Stop speech mid-response and confirm playback stops and the chat remains responsive.
- [ ] Test a long response spanning multiple speech chunks and confirm no text is dropped or repeated.

## 8. Record the result

Record the HyperOS build, Android version, app version, model name/size, free storage, battery level, test date and each failed step. Attach logs only after checking that they contain no secrets or private document text.

| Area | Result | Notes |
|---|---|---|
| Install / upgrade / cold start | Pending | |
| Chat / offline inference | Pending | |
| Model download / resume | Pending | |
| Google Drive restore / resume | Pending | |
| Document scan / incremental refresh | Pending | |
| Multi-stage analysis | Pending | |
| Encrypted memory restore | Pending | |
| Battery / thermal / RAM behavior | Pending | |
| HyperOS navigation / permissions | Pending | |

## Features not included in this acceptance run

LiteRT-LM structured tool requests are connected to the NEXUS allowlisted executor, but automatic runtime execution is disabled: each proposed action must return to NEXUS for explicit user approval, bounded execution and encrypted local audit. This is not native GGUF tool calling or MCP interoperability. GPU/NPU backend selection and a dedicated background inference service are not enabled by default. The app deliberately does not set android:largeHeap as a substitute for native/GPU memory management.

Current features that still need physical acceptance include Android on-device SpeechRecognizer audio-file transcription (requires compatible audio-source streaming and an offline language pack), bounded video keyframe OCR/coarse labels and optional soundtrack transcription, LiteRT-LM approval-gated structured tools, model download/resume, and encrypted recovery. The following capabilities remain unimplemented or unconfigured: a dedicated pinned offline STT model and bundled neural TTS model (the new playback adapter uses an installed Android voice explicitly marked offline, not a NEXUS-bundled neural model); full semantic video understanding/audio-video alignment; native GGUF function calling; MCP transport/discovery/trust isolation; configurable native GGUF context/KV-cache controls; certified GPU/NPU backend selection; and a live hosted inference provider. Do not mark these as passed based on ordinary chat or emulator launch tests.
