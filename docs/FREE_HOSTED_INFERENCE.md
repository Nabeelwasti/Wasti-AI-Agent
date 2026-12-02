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

## Other genuinely free compute options — research snapshot

These are useful experiments, not reliable always-on inference servers:

| Service | Free access currently documented | Best use | Why it is not the primary Auto fallback |
|---|---|---|---|
| Hugging Face ZeroGPU | Free accounts get a small daily GPU quota (currently 5 minutes); unauthenticated use is lower | Short demo/inference calls through eligible Gradio Spaces | Very small quota, shared queue, Gradio-only hosting constraints |
| Kaggle Notebooks | Free GPU sessions with account quotas; session time and availability are limited | Manually launch a larger model for a one-off task or evaluation | Notebook sessions are temporary; no dependable always-on API |
| Google Colab | Free compute with dynamic, unpublished limits; sessions can terminate and GPU access is not guaranteed | Manual experimentation and occasional heavy jobs | No stable uptime or fixed free GPU allocation |
| Hugging Face Inference Providers | Free accounts currently receive a small monthly credit allocation (listed as $0.10) | Small tests across supported providers | Credit is too small for dependable daily agent operation |
| Cloudflare Workers AI | 10,000 Neurons/day free allocation on Workers Free; paid usage above that is $0.011 per 1,000 Neurons on Workers Paid, subject to model-specific restrictions | Optional Cloudflare-hosted open-weight inference; this repository includes an opt-in adapter and binding | Not unlimited or guaranteed free; the runtime flag is off by default. Check current account billing, model eligibility and quotas before enabling. |

Official references:
- Hugging Face ZeroGPU quota and hosting: https://huggingface.co/docs/hub/main/spaces-zerogpu
- Kaggle Notebooks: https://www.kaggle.com/docs/notebooks
- Google Colab resource limits: https://research.google.com/colaboratory/faq.html
- Hugging Face Inference Providers pricing: https://huggingface.co/docs/inference-providers/en/pricing
- Cloudflare Workers AI pricing: https://developers.cloudflare.com/workers-ai/platform/pricing/

**Recommendation:** keep local Android and Termux as the dependable offline path. Treat OpenRouter or another explicitly configured HTTPS provider as a best-effort third fallback. Use Kaggle/Colab/ZeroGPU only for user-started experiments and batch jobs; do not build an always-on autonomous agent around notebook sessions or quota-limited demo GPUs. A free GPU service is remote compute, not extra phone RAM.


## Cloudflare Workers AI is optional, not a zero-cost guarantee

The Worker source contains a Workers AI adapter for selected open-weight models. It is not active unless the owner explicitly configures `NEXUS_WORKERS_AI_ENABLED=true` and deploys the Worker with the `[ai]` binding. The current live deployment remains self-hosted-relay-only. Cloudflare documents a 10,000 Neurons/day free allocation; on Workers Paid, usage above the allocation is billed at $0.011 per 1,000 Neurons, and some models require paid billing. Availability and model restrictions can change. Review [Cloudflare Workers AI pricing](https://developers.cloudflare.com/workers-ai/platform/pricing/) before enabling it. Never enable it automatically or claim unlimited free inference.
