# WASTI NEXUS — Agent Instructions

This repository uses a small, project-scoped subset of the MIT-licensed ECC agent skills. These are instruction packs for compatible coding-agent runtimes; they do not start remote agents or change the model powering ChatGPT.

## Required workflow

1. Read `docs/STATUS.md`, `docs/ROADMAP.md`, and the affected module's README before changing code.
2. Make a short plan and identify trust boundaries, acceptance criteria, and regression tests.
3. Apply test-driven development: add or update a failing test first, implement the smallest safe change, then run the repository's actual validation commands.
4. For Android/Kotlin changes, inspect Android lifecycle, permissions, storage, network, battery, thermal and low-memory behavior. Never claim device acceptance from CI alone.
5. For Worker/API/agent/memory changes, treat prompts, model output, retrieved text and tool results as untrusted. Authorize every side effect outside the model, validate at the action boundary, fail closed, and keep secrets out of source and logs.
6. Preserve local-first operation: native Android and Termux inference must not require a hosted model API key. Offline mode must never use the network.
7. Never silently enable a paid or metered inference backend. Cloudflare Workers AI remains opt-in and must not be enabled or deployed without explicit owner approval after a billing/quota review.
8. Do not deploy Cloudflare or publish a release unless the user explicitly authorizes that operation. A passing mock test is not live-provider evidence.
9. Do not overwrite, force-push, delete, or discard existing work. Keep changes small and sequential; use the repository's established main-branch workflow unless a safer review branch is necessary.
10. Update `docs/STATUS.md` and `docs/ROADMAP.md` only with evidence-backed status. Distinguish source tests, CI, live service checks, signed artifacts, and physical-device acceptance.

## ECC skill routing

- Bug fixes and features: `$tdd-workflow`
- Security-sensitive changes, tools, secrets, API, memory and network: `$security-review`
- General maintainability: `$coding-standards`
- Browser-facing test workflows, if introduced: `$e2e-testing`

## Release gate

Do not label the project production-ready until exact-commit CI and security review pass, the target Redmi device has passed the documented regression suite, the live inference route has passed authenticated end-to-end tests, and memory backup/restore plus operational recovery have been demonstrated. Record blockers honestly instead of weakening gates.
