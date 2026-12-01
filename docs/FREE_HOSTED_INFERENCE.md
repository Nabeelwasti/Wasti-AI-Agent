# Optional free hosted inference fallback

WASTI NEXUS does not need an online provider for native Android or Termux inference. This guide is only for the third Auto fallback when both local runtimes cannot safely handle a task.

## Free option: OpenRouter free models

OpenRouter currently lists a free plan with 25+ free models and API access. Free model variants (model IDs ending in `:free`) are rate-limited; the current published limits are 20 requests per minute and 50 requests per day. Model availability and limits can change, and free providers may be busy or unavailable. This is useful as a best-effort personal fallback, not an uptime guarantee.

- Free model catalogue: https://openrouter.ai/collections/free-models/
- Free plan and current limits: https://openrouter.ai/pricing/
- API reference: https://openrouter.ai/docs/api-reference/overview

## Configure in the Android app

1. Create an OpenRouter account and an API key. This key is only for the optional online route; it is not needed for downloading, installing or running local GGUF models.
2. In WASTI NEXUS, open Models & settings and choose Auto or Online.
3. Set the hosted inference endpoint to `https://openrouter.ai/api/v1`.
4. Paste the OpenRouter key into the remote bearer-token field. The app encrypts the value with Android Keystore.
5. Refresh online brains and choose a model whose ID ends in `:free`. For coding/reasoning, choose a free model whose published capabilities and model ID match the task; do not assume every chat model supports vision or tools.
6. Return to Auto. The router still prefers native Android, then Termux. OpenRouter is used only when both local routes are unavailable or unsuitable.

Use only free model IDs. Do not add credits or select paid model IDs if the goal is zero-cost inference. A free endpoint is still an external service: prompts sent to it leave the phone, so do not send private files, personal data or secrets unless you have reviewed the provider's data policy and explicitly chosen to share them.

## Important limits

- The free tier is not unlimited and has no guaranteed GPU allocation or SLA.
- Model IDs, providers, rate limits and availability can change without notice.
- The key is an authentication credential, not a model weight and not a requirement for offline inference.
- If the online route is unavailable, NEXUS must report the failure honestly; it must not silently use a paid model or claim that remote compute is virtual RAM.
- Online inference executes on the provider's servers. It does not add RAM to Android or make a local model run on the phone.
