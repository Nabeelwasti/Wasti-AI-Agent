# Optional no-cost hosted inference fallback

WASTI NEXUS is an Android-first product. Native GGUF inference and the optional Termux llama.cpp server work without an online AI provider, payment account or model-provider API key. The hosted route is only the third Auto fallback, after native Android and Termux are unavailable or unsuitable.

## Recommended open-weight online option: OpenRouter free models

OpenRouter currently lists 25+ free models. Use only model IDs ending in `:free`: these free variants do not require buying credits. The published free-variant limits are 20 requests per minute and 50 requests per day. Limits, model availability and provider capacity can change.

- [Free model catalogue](https://openrouter.ai/collections/free-models/)
- [Free plan and limits](https://openrouter.ai/pricing/)
- [API reference](https://openrouter.ai/docs/api-reference/overview)

A free account and API key are required for the online route. This is an authentication key, not a paid subscription and not a requirement for offline inference.

### Configure it in the Android app

1. Create an OpenRouter account and generate an API key. Do not buy credits.
2. Open WASTI NEXUS → Models & settings.
3. Set the hosted inference endpoint to `https://openrouter.ai/api/v1`.
4. Enter the API key in the remote bearer-token field. The app stores this credential using Android Keystore encryption.
5. Refresh the model list and select a model ID ending in `:free`.
6. Keep the app in **Auto** mode. It should prefer native Android, then Termux, and use this online endpoint only when local inference is unsuitable.

**Important:** do not select paid model IDs. The current client relies on the selected provider/model configuration; it does not have a universal price oracle for every third-party endpoint. For OpenRouter, choose only `:free` model IDs and do not add credits. If the app later adds a strict free-only switch, it must enforce provider-specific model allowlists rather than trusting model names or labels.

Online prompts are sent to the provider's servers. Review its data policy before sending private files, personal information or secrets. File-search content remains local unless online file-context sharing is explicitly enabled in app settings.

## Other free services — useful, but not dependable Auto fallbacks

| Service | What is free | Appropriate use | Why it is not the primary fallback |
|---|---|---|---|
| Google AI Studio / Gemini API | A limited free tier for selected Gemini models; not open-weight models | Optional non-open-weight text/vision experiments if the user accepts Google's terms and data policy | Model access, rate limits and data terms vary; it is not a source of downloadable open model weights |
| Hugging Face Spaces / ZeroGPU | Small, shared demo quotas for eligible Spaces | Manually testing a model or a short experiment | Queue-based demo hosting is not a stable OpenAI-compatible production endpoint |
| Kaggle Notebooks | Limited free notebook and accelerator sessions, subject to account quotas | Manually running a benchmark or one-off batch task | Sessions are temporary and are not an always-on inference API |
| Google Colab | Free compute with dynamic resource limits and no guaranteed GPU | Manual experimentation and occasional model evaluation | Runtime can disconnect or terminate; no reliable always-on endpoint |
| Hugging Face Inference Providers | Free accounts currently have no included monthly inference credits; paid credits or a provider key may be required | Model discovery and occasional user-funded testing | Do not count it as a guaranteed free online route |
| Cloudflare Workers AI | A limited free daily allocation on eligible plans; usage and model restrictions apply | Optional experiment only after reviewing current quotas and billing | It is not unlimited or guaranteed free, and WASTI NEXUS does not need it for mobile releases or local inference |

Official references:
- [Gemini API pricing](https://ai.google.dev/gemini-api/docs/pricing)
- [Hugging Face ZeroGPU](https://huggingface.co/docs/hub/main/spaces-zerogpu)
- [Kaggle Notebooks](https://www.kaggle.com/docs/notebooks)
- [Google Colab resource limits](https://research.google.com/colaboratory/faq.html)
- [Hugging Face Inference Providers pricing](https://huggingface.co/docs/inference-providers/en/pricing)
- [Cloudflare Workers AI pricing](https://developers.cloudflare.com/workers-ai/platform/pricing/)

## How the free-first stack fits together

| Component | Job | Required for the Android app? | AI inference? |
|---|---|---:|---:|
| GitHub Releases | Distribute signed APKs and source | Yes, for the chosen download channel | No |
| Android native GGUF runtime | Private offline chat | Core | Yes, on the phone |
| Termux + llama.cpp | Optional second local runtime and local tool-capable server | No | Yes, on the same phone |
| Google Drive via Android Storage Access Framework | User-controlled archive for verified model files and exports | No | No |
| OpenRouter free models | Optional online fallback | No | Yes, on provider infrastructure |
| Python NEXUS orchestrator | Optional multi-provider routing, capability matching and sequential fallback | No | Routes requests; providers run models |
| Cloudflare Worker | Optional authenticated relay for future apps | No | Not by itself; it forwards to configured providers |
| Cloudflare Workers AI | Optional hosted inference experiment | No | Yes, but not a zero-cost guarantee |

GitHub is not an inference server. Google Drive is storage, not compute. Termux is local compute, not extra hardware or RAM. A Cloudflare Worker relay is not an AI model. These roles must not be confused.

## Rules for safe automatic fallback

- **Offline mode:** native Android → Termux → stop with a clear error. Never use the internet.
- **Auto mode:** native Android → Termux → configured online endpoint. A failed Termux start or request may continue to the online route only when a valid endpoint is configured.
- **Online mode:** use the explicitly selected online endpoint.
- Never silently switch to a paid model or start a paid service.
- Match capabilities before routing: a text-only model must not be used for vision, speech, image generation or training.
- Do not upload local files unless the user has explicitly enabled online file-context sharing.
- If all eligible routes fail, preserve the conversation and explain the failure instead of pretending the task completed.

## Cloudflare is optional

The Worker can protect a reusable API endpoint for future products, but it is not required to build, install, update or run the Android app. Its live deployment currently has no configured model-provider catalogue, and the Workers AI adapter remains disabled. Do not deploy or enable Workers AI just to make the Android app work.

If the owner later wants one shared endpoint for multiple apps, the Worker can relay to an approved OpenAI-compatible provider. Provider credentials belong in server-side secrets, never in the public Android APK or Git repository. This is a separate optional integration and must be tested for quotas, privacy, authentication and billing before use.
