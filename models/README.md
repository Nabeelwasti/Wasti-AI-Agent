# Model catalogue and acquisition tools

# Current Android offline catalogue (authoritative)

> This section supersedes older statements below about pending Android model downloads. The in-app catalogue is a separate twelve-entry GGUF list in `android/app/src/main/assets/nexus-model-catalog.json`. All twelve entries have pinned source revisions, exact file sizes and SHA-256 values and are exposed through the in-app direct-download flow. Each download is verified and atomically installed in app-private storage. This does **not** mean all twelve are simultaneously loaded, device-validated, or suitable for every phone.

- **All 12 can be downloaded for later offline use**, subject to phone storage and a successful connection during download.
- The app loads one native model at a time. Offline mode does not send prompts to an online provider.
- Termux uses a separate sandbox. To use a downloaded model in Termux, place a GGUF file in `~/models` or shared Downloads; run `nexus models local` and `nexus server start`.
- On a phone with about 3 GB total RAM, begin with the smallest models (SmolLM2 135M, SmolLM2 360M, Qwen2.5 0.5B or Qwen3 0.6B) and test one at a time. The larger 1.5B–2B entries are not a realistic default for that memory class.
- Termux automatically chooses 1024/2048/4096 context from available RAM, defaults to one sequence and small batches, and uses Q8_0 K/V cache where the installed llama-server supports those flags. This is a planning profile, not a device benchmark.
- The current Arm native wrapper still has a fixed 8192-token context. Adaptive native context/KV configuration is not yet implemented. The detailed practical instructions are in [OFFLINE_MODEL_GUIDE.md](../docs/OFFLINE_MODEL_GUIDE.md).

The broader research registry and older family tables below are separate research/compatibility records; they must not be mistaken for the twelve downloadable Android catalogue entries.

---

This directory tracks all 12 target model families, exact candidate GGUF repositories, pinned revisions, licence evidence and acquisition tooling. **It does not contain model weights.**

## Current verified state

- 12 model families are catalogued.
- Llama 3.2 1B and Gemma 4 E2B have immutable upstream revisions pinned.
- The other ten candidates still need immutable revision resolution.
- No checkpoint has been downloaded or checksum-verified.
- Redistribution is not approved for any candidate at this stage.
- The registry's `download_status` values are authoritative; do not infer download success from a revision being pinned.

## Selected local-model download workflow

The Android app can download an individual pinned GGUF directly from its immutable Hugging Face revision to app-private phone storage. It resumes partial transfers where the host supports HTTP Range, checks exact file size and SHA-256, validates GGUF metadata, and only then atomically installs the model. No PC, Termux setup, Google Drive folder or AI provider key is required for this direct download. Google Drive remains an optional archive/backup destination.

1. Review the exact checkpoint, model card and licence.
2. For gated repositories, sign in to Hugging Face and accept the publisher's terms yourself.
3. Install dependencies with `python -m pip install -r models/requirements.txt`.
4. For public Qwen GGUF files, no Hugging Face token is required. Set `HF_TOKEN` only when the selected upstream repository is gated and you have personally accepted its terms; never commit the token.
5. Run `python models/pin_revisions.py` as a dry run, review the output, then run `python models/pin_revisions.py --write`.
6. Review the registry diff and run `python models/download_all.py --family qwen --dry-run`.
7. Download only the selected local GGUF candidate with `python models/download_all.py --family qwen --output /path/to/nexus-local-models`.
8. Verify the generated SHA-256 manifest and test the checkpoint on the target device before marking it downloaded.
9. Repeat with another explicit `--family` only when storage, available RAM, runtime compatibility and licence allow it. The script never downloads all twelve primary full checkpoints.

The scripts refuse moving branches and do not bypass gated access or accept terms on your behalf. The bulk compatibility command requires explicit family IDs and only downloads their registered GGUF files.

## First phone-sized local candidate

A small Qwen candidate is registered under the Qwen family:

- Repository: `Qwen/Qwen2.5-0.5B-Instruct-GGUF`
- File: `qwen2.5-0.5b-instruct-q4_k_m.gguf`
- Quantization: Q4_K_M
- Approximate file size: 491 MB
- Licence: Apache-2.0 (preserve the exact repository/base-model notices)
- Pinned revision: `12145bd1d629190a4d44254073650877954d02c9`
- Verified upstream SHA-256: `74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db`

This is the first candidate to test with approximately 3 GB of free RAM. The upstream revision and SHA-256 are pinned, but the file has not yet been downloaded to your phone or device-validated. The app's memory check is a preflight estimate, not a benchmark guarantee.

To pin only this family's primary and local-candidate repositories, then download only the selected GGUF file:

```bash
python -m pip install -r models/requirements.txt
python models/pin_revisions.py --family qwen
# Review the resolved SHAs, then:
python models/pin_revisions.py --family qwen --write
python models/download_local_candidate.py qwen --output /path/to/nexus-local-models
```

The download script filters to the exact GGUF filename; it does not download the other quantizations or all twelve families. The resulting manifest contains the exact revision, file size and SHA-256. Copy that GGUF file to the phone and import it from the Offline section.


## Local GGUF catalogue for all 12 families

All twelve families now have a candidate GGUF repository and an exact Q4_K_M filename recorded in `registry.json`. These are candidate definitions, not verified downloads. Each repository revision must be pinned and checked before downloading. Approximate file sizes are from the upstream model cards/file listings; available-RAM figures are conservative planning estimates, not guarantees.

| Family | Q4_K_M file size | Estimated free RAM | Customer-use status |
|---|---:|---:|---|
| Qwen 2.5 0.5B | ~491 MB | ~2.5 GB | Candidate; Apache-2.0 |
| Llama 3.2 1B | ~808 MB | ~3.2 GB | Meta licence/gated base; review required |
| Gemma 3 1B | ~806 MB | ~3.2 GB | Gemma terms; review required |
| DeepSeek R1 Distill 1.5B | ~1.12 GB | ~4 GB | Apache-2.0 GGUF repo; preserve DeepSeek/Qwen notices and review |
| Mistral 7B v0.3 | ~4.37 GB | ~8 GB | Apache-2.0 candidate |
| Phi 3.5 Mini | ~2.39 GB | ~5 GB | MIT candidate |
| Granite 3.1 2B | ~1.55 GB | ~4.5 GB | Apache-2.0 candidate |
| GLM-4 9B | ~6.25 GB | ~10 GB | Custom GLM terms; review required |
| Command R7B | ~5.06 GB | ~8 GB | CC-BY-NC-4.0; blocked for commercial/customer use |
| Falcon3 1B | ~1.06 GB | ~3.5 GB | Custom TII terms; review required |
| SmolLM2 1.7B | ~1.06 GB | ~4 GB | Apache-2.0 candidate |
| StableLM 2 1.6B | ~961 MB | ~4 GB | Non-commercial research terms; blocked for customer use |

With approximately **3 GB currently available RAM**, the Android catalogue's lowest-memory candidates are Qwen2.5 0.5B, Qwen3 0.6B, SmolLM2 135M and SmolLM2 360M (each carries a 2.5 GB planning minimum). Start with one model only. These small models have limited reasoning quality; 1.5B–2B candidates require materially more headroom and should not be forced onto this device. Freeing storage does not create RAM; the app will refuse model loads when its RAM preflight fails.

Candidate GGUF files are not yet approved for one-click installation. A file may be imported manually only after its source, exact revision, licence, SHA-256, GGUF metadata and device fit are checked. The Android app has a separate twelve-entry quantized GGUF catalogue with per-model direct downloads to phone storage. Each selected entry is fetched from its immutable Hugging Face revision, then checked against the pinned byte length and SHA-256 and validated as GGUF before install. Google Drive is optional archive/backup. These Android catalogue entries are separate from the broader research registry in this directory; a downloadable file is not automatically device-validated or suitable for every phone.

## Android storage policy

The Android app never downloads all 12 models automatically. It exposes per-model download actions, verifies each artifact before installation, and uses each model's RAM tier plus live memory checks before loading. Downloading a model does not mean the current phone can safely run it. Device fit is based on measured/estimated peak memory, model size, context/KV-cache budget, ABI and runtime compatibility—not storage space alone.

With approximately 3 GB free RAM, start with one small quantized model in the 0.5B–1B class and a conservative 1K–2K context. This is a cautious starting point, not a guarantee: Android system pressure, chipset, thermal state and model architecture change the real limit. The app must benchmark before recommending larger models and must unload the active model before switching.

All twelve families are intended to be part of the owner's local model library, subject to exact checkpoint verification, licence approval, runtime support and device-fit checks. The current twelve-family registry is not twelve ready-to-install models. The two Workers AI models are optional remote fallbacks and are not substitutes for the local archive.

## Where files belong

- GitHub repository: source, model registry, manifest metadata, checksums, licence notices and reproducible scripts; never model weights or credentials.
- Owner's Google Drive: the private `WASTI-NEXUS-MODEL-WORKSPACE` archive for approved GGUF checkpoints, notices and checksum manifests. Private access uses the Android Storage Access Framework folder picker, not public share links or API keys.
- Android private app storage: only the user-selected, compatible, checksum-verified quantized models and encrypted personal memory.
- Cloudflare Workers AI: optional online inference fallback only. It is not model storage and must not be used to host custom GGUF weights. No Cloudflare storage product is part of the NEXUS model archive.

GitHub is version control, not a high-throughput database or training runtime. This deployment intentionally stores only client-encrypted memory snapshots in the public repository. GitHub exposes ciphertext and metadata publicly; never place plaintext customer/personal data or secrets here. Batch writes and respect API/rate limits.

## Licence and commercial use

Open weights are not automatically unrestricted open source. Command R and StableLM remain disabled for customer/commercial inference unless separate commercial rights are obtained. Llama, Gemma, Falcon and GLM remain conditional pending exact checkpoint terms and notices. See [LICENSE_REVIEW.md](LICENSE_REVIEW.md).
