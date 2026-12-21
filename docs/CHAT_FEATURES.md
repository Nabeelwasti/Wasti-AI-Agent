# WASTI NEXUS chat workspace

## Current Android chat behavior

- **Conversation history:** encrypted local chat sessions are loaded and saved on the device after completed turns.
- **Encryption at rest:** AES-256-GCM with a non-exportable Android Keystore key; writes use Android atomic-file handling.
- **History actions:** search, open, rename, delete and export conversations.
- **Markdown display:** safe text rendering for headings, emphasis, code, quotes, lists and separators. HTML is not executed.
- **Message controls:** copy assistant output and copy/edit user prompts.
- **Generation controls:** Stop/cancellation, local token streaming, and remote single-model server-sent events (SSE).
- **Live activity:** a bounded activity timeline reports request preparation, task classification, route selection, local file retrieval, model loading, provider connection, first-token arrival, tool approval/decline and completion/failure. It remains visible as an activity log after the answer completes. It reports operational progress only; private model chain-of-thought is never exposed.
- **Readiness guidance:** the home screen explains when Offline mode has no local model/Termux route, when Online mode has no compatible catalogue, and when Auto has no usable route. A saved online catalogue is refreshed automatically after switching to Online/Auto; Offline mode never performs an automatic gateway probe.
- **Response safety:** streamed and final output is filtered for hidden `<think>` and `<analysis>` blocks.
- **Attachments:** bounded text/document, image OCR/coarse labels, audio transcription and sampled video evidence. Offline media evidence is passed to the local text model only; it is not represented as full visual or temporal understanding.
- **Offline microphone:** uses Android's explicit on-device SpeechRecognizer, requests microphone permission, and requires an installed offline language pack. It does not launch the general recognition activity or fall back to cloud speech.
- **Local failure handling:** model loading and local generation have bounded timeouts; native out-of-memory failures are converted into recoverable messages and trigger best-effort runtime cleanup.

## Storage and privacy boundaries

- Chat history is stored locally and is not silently uploaded to GitHub, Cloudflare or an inference provider.
- File retrieval and device context are added only when the request needs them and Android permissions allow access.
- File content is not sent to a remote provider unless the user explicitly enables online file-context sharing.
- Attachments themselves are not retained in the session database; only the prompt and attachment names are saved.
- Markdown export is readable plaintext at the destination the user selects. Protect exported files like other personal documents.
- Deleting a session removes it from the encrypted local database. It does not delete separately exported files.
- The encrypted personal-memory backup/sync workflow is separate from chat-session sync. Do not promise cross-device chat-history restore after uninstall, device loss or Keystore invalidation.

## Streaming and progress boundaries

- Native local inference streams generated tokens to the chat view.
- Remote SSE token streaming is enabled for an explicitly selected single model.
- Auto, Hybrid, durable-task and tool-enabled remote turns are non-streaming at the answer-token level. The activity feed still shows high-level progress, but it does not imply that hidden model reasoning or intermediate provider output is available.
- Stop cancels the client HTTP request. The gateway propagates request cancellation to supported upstream streams; upstream providers must honor cancellation.
- Remote generation has a bounded client request timeout. Provider-side timeout and quota policy still apply.

## Explicit limitations

- Auto/Hybrid live intermediate model output, resumable streams and durable stream replay are not implemented.
- Native GGUF structured function calling is not verified; do not equate the remote tool loop or LiteRT-LM tool interface with native GGUF function calling.
- No private chain-of-thought display. Only operational activity and user-visible answer tokens are shown.
- No cross-device encrypted chat-session sync/restore.
- Offline speech quality and language coverage depend on Android's installed offline speech services and TTS voices; a dedicated bundled neural STT/TTS suite is not included.
- Video processing is bounded frame sampling with optional soundtrack transcription, not full temporal multimodal understanding.
- Legacy binary Office formats DOC/XLS/PPT remain unsupported.
