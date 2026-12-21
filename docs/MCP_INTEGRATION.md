# External MCP client integration

## Scope

The Android client supports one user-configured external Model Context Protocol (MCP) Streamable HTTP server. This is an MCP client integration, not an MCP server hosted by the Android app.

## Configuration

1. Open NEXUS Settings.
2. Enable external MCP tools.
3. Enter the server's Streamable HTTP endpoint. HTTPS is required; plain HTTP is accepted only for literal loopback hosts (`localhost`, `127.0.0.1`, `::1`) for development.
4. Enter the optional bearer token and save. The token is encrypted with the Android Keystore-backed AES-GCM key. The endpoint URL is not a secret.
5. Enable the existing AI-requested phone tools/agent-tool permission. MCP tools are only discovered for tool-enabled requests.

The endpoint must be operated by a trusted party and must implement the supported Streamable HTTP JSON-RPC protocol version. The app does not bundle, host, or provision the remote MCP server.

## Runtime flow

- A tool-enabled remote or Termux agent turn initializes a session and completes the `notifications/initialized` handshake.
- NEXUS discovers the server's tools and exposes a bounded namespaced function catalogue to the selected model.
- Up to 32 external tools are exposed per turn. Input schemas must be object schemas, bounded in size and property count, and must not use external references. Tool arguments are bounded.
- Every external tool call is shown to the user with its arguments and requires explicit approval. Declined calls are not retried.
- The configured MCP server receives the approved arguments. The server may access its own connected systems. Returned content is untrusted and is sent back to the selected model; the approval UI warns about this boundary.
- Approval, completion and failure are recorded in the encrypted local action audit without storing argument/result contents.
- The client cancels the active HTTP call when the chat coroutine is cancelled and closes the session when the turn completes.

## Security and operational limits

- MCP is disabled by default.
- Bearer tokens are never sent to the model and are stored encrypted locally.
- HTTPS is mandatory outside literal loopback development endpoints.
- Tool names are namespaced so they cannot impersonate native NEXUS tools.
- The app requires approval for each external call; there is no silent MCP auto-execution.
- MCP server descriptions and results are untrusted input. A user approval does not prove that a server's claims or side effects are correct.
- The client does not implement OAuth discovery, a server registry, multi-server orchestration, a remote MCP server, or native GGUF function calling.
- A user-configured external server, its authentication, authorization, quotas, availability, and data retention must be independently assessed before production use.

## Verification

The Android unit suite includes MockWebServer protocol/session tests, initialization retry coverage, tool discovery/bridge tests, schema-boundary tests and in-flight cancellation coverage. Mainline CI on `8d0ce02e262ad216c653925e944482f1908373e1` passed all 240 Android JVM tests.

This evidence verifies the app-side implementation against the test server. It does not replace an integration test against the actual MCP server selected by the operator.