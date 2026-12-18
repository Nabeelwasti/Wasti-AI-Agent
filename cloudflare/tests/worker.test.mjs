import test from "node:test";
import assert from "node:assert/strict";
import worker, { trimOuterSlashes } from "../src/index.js";

const apiKey = "nexus-test-key-".padEnd(40, "x");
const token = "github-test-token-".padEnd(32, "x");
const snapshotId = "123e4567-e89b-42d3-a456-426614174000";
const env = {
  NEXUS_API_KEY: apiKey,
  NEXUS_GITHUB_TOKEN: token,
  NEXUS_MEMORY_REPOSITORY: "Nabeelwasti/Wasti-AI-Agent",
  NEXUS_MEMORY_BRANCH: "main",
  NEXUS_MEMORY_PREFIX: "memory/personal/encrypted",
  NEXUS_DEPLOYMENT_MODE: "customer",
  NEXUS_RATE_LIMIT: {
    async limit() { return { success: true }; },
  },
};

test("CORS preflight permits the protected memory DELETE method for an allowlisted origin", async () => {
  const response = await worker.fetch(new Request("https://nexus.example/v1/memory/snapshots/" + snapshotId, {
    method: "OPTIONS",
    headers: {
      Origin: "https://console.example",
      "Access-Control-Request-Method": "DELETE",
      "Access-Control-Request-Headers": "authorization,content-type",
    },
  }), { ...env, ALLOWED_ORIGINS: "https://console.example" });
  assert.equal(response.status, 204);
  assert.equal(response.headers.get("access-control-allow-origin"), "https://console.example");
  assert.match(response.headers.get("access-control-allow-methods") || "", /DELETE/);
});
function encryptedInput(id = snapshotId) {
  return {
    snapshot_id: id,
    created_at: "2026-11-26T12:00:00+05:00",
    key_id: "pbkdf2-sha256-600k-v1",
    kdf: "PBKDF2-HMAC-SHA256",
    iterations: 600000,
    salt: "AAAAAAAAAAAAAAAAAAAAAA",
    nonce: "AAAAAAAAAAAAAAAA",
    ciphertext: "AAAAAAAAAAAAAAAAAAAAAA",
    content_type: "project-note",
    tags: ["nexus", "project-memory"],
  };
}

function authedRequest(path, method = "GET", body = undefined) {
  return new Request("https://nexus.example" + path, {
    method,
    headers: {
      Authorization: "Bearer " + apiKey,
      ...(body === undefined ? {} : { "Content-Type": "application/json" }),
    },
    ...(body === undefined ? {} : { body: JSON.stringify(body) }),
  });
}

test("health route is public and does not expose provider secrets", async () => {
  const response = await worker.fetch(new Request("https://nexus.example/healthz"), env);
  assert.equal(response.status, 200);
  const data = await response.json();
  assert.equal(data.service, "wasti-nexus-gateway");
  assert.equal(data.configured_models, 0);
  assert.deepEqual(data.model_ids, []);
  assert.equal(data.cloudflare_ai_enabled, false);
  assert.equal(data.inference_backend, "self-hosted-provider-relay-only");
  assert.equal(data.storage_backend, "google-drive-only-client-managed");
  assert.equal(JSON.stringify(data).includes(token), false);
});

test("Cloudflare AI bindings are ignored and no first-party hosted inference models are exposed", async () => {
  let calls = 0;
  const configured = { ...env, AI: { async run() { calls += 1; return { response: "must not run" }; } } };
  const health = await worker.fetch(new Request("https://nexus.example/healthz"), configured);
  const data = await health.json();
  assert.equal(data.cloudflare_ai_enabled, false);
  assert.equal(data.configured_models, 0);
  const catalogue = await worker.fetch(authedRequest("/v1/models"), configured);
  assert.deepEqual((await catalogue.json()).data, []);
  const response = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
    model: "nexus-gemma-4-26b-a4b",
    messages: [{ role: "user", content: "Hello" }],
    stream: false,
  }), configured);
  assert.equal(response.status, 404);
  assert.equal(calls, 0);
});
test("model catalogue exposes the Hybrid alias only when two eligible brains exist", async () => {
  const oneModelConfig = {
    ...env,
    NEXUS_PROVIDERS_JSON: JSON.stringify({ providers: [{
      id: "one-host",
      base_url: "https://one.example/v1",
      models: [{
        id: "one-model",
        enabled: true,
        commercial_allowed: true,
        license_status: "verified",
        capabilities: ["chat"],
      }],
    }] }),
  };
  const oneResponse = await worker.fetch(authedRequest("/v1/models"), oneModelConfig);
  const oneIds = (await oneResponse.json()).data.map(model => model.id);
  assert.ok(oneIds.includes("nexus-auto"));
  assert.ok(!oneIds.includes("nexus-hybrid"));

  const twoModelConfig = {
    ...env,
    NEXUS_PROVIDERS_JSON: JSON.stringify({ providers: [{
      id: "two-host",
      base_url: "https://two.example/v1",
      models: [
        { id: "brain-a", enabled: true, commercial_allowed: true, license_status: "verified", capabilities: ["chat"] },
        { id: "brain-b", enabled: true, commercial_allowed: true, license_status: "verified", capabilities: ["chat"] },
      ],
    }] }),
  };
  const twoResponse = await worker.fetch(authedRequest("/v1/models"), twoModelConfig);
  const twoIds = (await twoResponse.json()).data.map(model => model.id);
  assert.ok(twoIds.includes("brain-a"));
  assert.ok(twoIds.includes("brain-b"));
  assert.ok(twoIds.includes("nexus-hybrid"));
});

test("opt-in Cloudflare Workers AI exposes licence-verified hosted models without a provider API key", async () => {
  const calls = [];
  const configured = {
    ...env,
    NEXUS_WORKERS_AI_ENABLED: "true",
    AI: {
      async run(model, options) {
        calls.push({ model, options });
        return { choices: [{ message: { role: "assistant", content: "Hosted model is working." } }], usage: { neurons: 1.25 } };
      },
    },
  };
  const health = await worker.fetch(new Request("https://nexus.example/healthz"), configured);
  const healthData = await health.json();
  assert.equal(healthData.cloudflare_ai_enabled, true);
  assert.equal(healthData.configured_models, 3);
  assert.equal(healthData.inference_backend, "cloudflare-workers-ai-plus-self-hosted-provider-relay");

  const catalogue = await worker.fetch(authedRequest("/v1/models"), configured);
  const models = (await catalogue.json()).data;
  assert.ok(models.some(model => model.id === "nexus-glm-4.7-flash" && model.capabilities.includes("tools")));
  assert.ok(models.some(model => model.id === "nexus-granite-4.0-h-micro" && model.license === "Apache-2.0"));
  assert.ok(models.some(model => model.id === "nexus-qwen3.8-27b-vision" &&
    model.capabilities.includes("vision") && model.license === "Apache-2.0"));

  const response = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
    model: "nexus-glm-4.7-flash",
    messages: [{ role: "user", content: "Say hello." }],
    max_tokens: 1500,
    stream: false,
  }), configured);
  assert.equal(response.status, 200);
  const data = await response.json();
  assert.equal(data.choices[0].message.content, "Hosted model is working.");
  assert.equal(data.nexus.provider, "cloudflare-workers-ai");
  assert.equal(calls.length, 1);
  assert.equal(calls[0].model, "@cf/zai-org/glm-4.7-flash");
  assert.equal(calls[0].options.max_completion_tokens, 1024);
  assert.equal(calls[0].options.stream, false);
  assert.equal("Authorization" in calls[0].options, false);
});

test("Workers AI vision requests are routed to the Qwen vision model with image content intact", async () => {
  const calls = [];
  const configured = {
    ...env,
    NEXUS_WORKERS_AI_ENABLED: "true",
    AI: {
      async run(model, input, options) {
        calls.push({ model, input, options });
        return { choices: [{ message: { role: "assistant", content: "A red rectangle sits beside a blue circle." } }] };
      },
    },
  };
  const image = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAGAAAABACAIAAABqVuVZAAABPklEQVR4nO3bQRLCIBBEUWJ5/yvHBWv4hDBM2vTfao36ijIkxuM8z+LafbLfwNMzEGQgyECQgSADQQaCvs1HjmPTW3j2RswrCDIQZCDIQJCBoPZRTK3OUffOcfIfgHBDUp8wx6QNdGmvNsekCjS9jb3KJPklfX+TPz5BD2jVKdDgHDGgtSeII9OUgCJOn3GmElBKMkBxV1/6k2WAstIAir5415mvAZSYANCea7+tVxEAys1AkIEgA0EGggwEGQgyECQAtOe3+9arCADlpgEUvYg68zWAEpMBiltE/ckyQFkpAUUsIpypBFRWG41MEwMq64wG5+gBlRVG4xNUb16on3Diauxb7u6oXWJ64/1BNWR6+x1mtaCdpOSX9M4MBBkIMhBkIMhAkIGg9j7o2f9z25ZXEGQgyECQgSADQQaCfrTjOY0kVUYhAAAAAElFTkSuQmCC";
  const response = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
    model: "nexus-qwen3.8-27b-vision",
    messages: [{ role: "user", content: [
      { type: "text", text: "Describe the image." },
      { type: "image_url", image_url: { url: image } },
    ] }],
    max_tokens: 2048,
    stream: false,
  }), configured);
  assert.equal(response.status, 200);
  const data = await response.json();
  assert.equal(data.choices[0].message.content, "A red rectangle sits beside a blue circle.");
  assert.equal(data.nexus.provider, "cloudflare-workers-ai");
  assert.equal(calls.length, 1);
  assert.equal(calls[0].model, "@cf/qwen/qwen3.8-27b");
  assert.equal(calls[0].input.max_completion_tokens, 256);
  assert.equal(calls[0].input.messages[0].content[1].type, "image_url");
  assert.equal(calls[0].options.rejectIfBusy, true);
  assert.ok(calls[0].options.signal instanceof AbortSignal);
});

test("nexus-auto falls back to another compatible Workers AI model after a provider failure", async () => {
  const calls = [];
  const configured = {
    ...env,
    NEXUS_WORKERS_AI_ENABLED: "true",
    AI: {
      async run(model) {
        calls.push(model);
        if (model === "@cf/zai-org/glm-4.7-flash") throw new Error("capacity unavailable");
        return { choices: [{ message: { role: "assistant", content: "Fallback model answered." } }] };
      },
    },
  };
  const response = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
    model: "nexus-auto",
    messages: [{ role: "user", content: "Say hello." }],
    max_tokens: 128,
    stream: false,
  }), configured);
  assert.equal(response.status, 200);
  const data = await response.json();
  assert.equal(data.choices[0].message.content, "Fallback model answered.");
  assert.equal(data.nexus.selected_model, "nexus-granite-4.0-h-micro");
  assert.equal(data.nexus.failed_models[0].model, "nexus-glm-4.7-flash");
  assert.deepEqual(calls, ["@cf/zai-org/glm-4.7-flash", "@cf/ibm-granite/granite-4.0-h-micro"]);
});

test("Workers AI request timeout returns a bounded gateway error", async () => {
  const configured = {
    ...env,
    NEXUS_WORKERS_AI_ENABLED: "true",
    NEXUS_WORKERS_AI_TIMEOUT_MS: "100",
    AI: { async run() { return new Promise(() => {}); } },
  };
  const response = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
    model: "nexus-glm-4.7-flash",
    messages: [{ role: "user", content: "Wait forever." }],
    stream: false,
  }), configured);
  assert.equal(response.status, 504);
  const data = await response.json();
  assert.match(data.error.message, /timed out/i);
});

test("Workers AI function calls are schema-validated and tool results continue through the same model", async () => {
  const calls = [];
  const configured = {
    ...env,
    NEXUS_WORKERS_AI_ENABLED: "true",
    AI: {
      async run(model, options) {
        calls.push({ model, options });
        if (options.messages.some(message => message.role === "tool")) {
          return { choices: [{ message: { role: "assistant", content: "I used the approved tool result." } }] };
        }
        return { choices: [{
          message: {
            role: "assistant",
            content: "",
            tool_calls: [{
              id: "cf_tool_call_1",
              type: "function",
              function: { name: "nexus_read_screen", arguments: "{}" },
            }],
          },
        }] };
      },
    },
  };
  const tools = [{
    type: "function",
    function: {
      name: "nexus_read_screen",
      description: "Read visible screen labels after user approval.",
      parameters: { type: "object", properties: {}, additionalProperties: false },
    },
  }];
  const first = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
    model: "nexus-glm-4.7-flash",
    messages: [{ role: "user", content: "Read the screen." }],
    tools,
    stream: false,
  }), configured);
  assert.equal(first.status, 200);
  const firstData = await first.json();
  const call = firstData.choices[0].message.tool_calls[0];
  assert.equal(firstData.choices[0].finish_reason, "tool_calls");
  assert.equal(call.function.name, "nexus_read_screen");
  assert.equal(calls[0].options.tools[0].function.name, "nexus_read_screen");

  const second = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
    model: "nexus-glm-4.7-flash",
    messages: [
      { role: "user", content: "Read the screen." },
      { role: "assistant", content: null, tool_calls: [call] },
      { role: "tool", tool_call_id: call.id, content: "Visible labels: Settings, Wi-Fi." },
    ],
    tools,
    stream: false,
  }), configured);
  assert.equal(second.status, 200);
  assert.equal((await second.json()).choices[0].message.content, "I used the approved tool result.");
  assert.equal(calls.length, 2);
  assert.equal(calls[1].options.messages.at(-1).role, "tool");
});

test("Workers AI can stream a single selected model but never streams NEXUS tool calls", async () => {
  const encoder = new TextEncoder();
  const configured = {
    ...env,
    NEXUS_WORKERS_AI_ENABLED: "true",
    AI: {
      async run(_model, options) {
        assert.equal(options.stream, true);
        return new ReadableStream({
          start(controller) {
            controller.enqueue(encoder.encode('data: {"choices":[{"delta":{"content":"Hosted stream"}}]}\n\n'));
            controller.enqueue(encoder.encode("data: [DONE]\n\n"));
            controller.close();
          },
        });
      },
    },
  };
  const response = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
    model: "nexus-glm-4.7-flash",
    messages: [{ role: "user", content: "Stream a short reply." }],
    stream: true,
  }), configured);
  assert.equal(response.status, 200);
  assert.match(response.headers.get("content-type"), /text\/event-stream/i);
  assert.match(await response.text(), /Hosted stream/);

  const toolResponse = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
    model: "nexus-glm-4.7-flash",
    messages: [{ role: "user", content: "Read the screen." }],
    tools: [{ type: "function", function: { name: "nexus_read_screen", parameters: { type: "object", properties: {} } } }],
    stream: true,
  }), configured);
  assert.equal(toolResponse.status, 400);
});

test("Workers AI streaming rejects an already-aborted request before invoking inference", async () => {
  let calls = 0;
  const abort = new AbortController();
  abort.abort();
  const configured = {
    ...env,
    NEXUS_WORKERS_AI_ENABLED: "true",
    AI: {
      async run() {
        calls += 1;
        return new ReadableStream();
      },
    },
  };
  const request = new Request("https://nexus.example/v1/chat/completions", {
    method: "POST",
    signal: abort.signal,
    headers: {
      Authorization: "Bearer " + apiKey,
      "Content-Type": "application/json",
    },
    body: JSON.stringify({
      model: "nexus-glm-4.7-flash",
      messages: [{ role: "user", content: "This request was cancelled." }],
      stream: true,
    }),
  });
  const response = await worker.fetch(request, configured);
  assert.equal(response.status, 499);
  assert.equal(calls, 0);
});

test("Workers AI streaming cancellation cancels the upstream reader", async () => {
  let cancelled = false;
  const abort = new AbortController();
  const configured = {
    ...env,
    NEXUS_WORKERS_AI_ENABLED: "true",
    AI: {
      async run(_model, options) {
        assert.equal(options.stream, true);
        return new ReadableStream({
          cancel() { cancelled = true; },
        });
      },
    },
  };
  const request = new Request("https://nexus.example/v1/chat/completions", {
    method: "POST",
    signal: abort.signal,
    headers: {
      Authorization: "Bearer " + apiKey,
      "Content-Type": "application/json",
    },
    body: JSON.stringify({
      model: "nexus-glm-4.7-flash",
      messages: [{ role: "user", content: "Stream and then cancel." }],
      stream: true,
    }),
  });
  const response = await worker.fetch(request, configured);
  assert.equal(response.status, 200);
  abort.abort();
  await new Promise(resolve => setTimeout(resolve, 0));
  assert.equal(cancelled, true);
});

test("single-model chat streams OpenAI-compatible SSE and asks the provider to stream", async () => {
  const originalFetch = globalThis.fetch;
  const providerChunks = [
    'data: {"choices":[{"index":0,"delta":{"role":"assistant","content":"Hello "},"finish_reason":null}]}\n\n',
    'data: {"choices":[{"index":0,"delta":{"content":"from NEXUS."},"finish_reason":null}]}\n\n',
    "data: [DONE]\n\n",
  ];
  let sentStreamRequest = false;
  globalThis.fetch = async (_input, init = {}) => {
    sentStreamRequest = JSON.parse(init.body).stream === true;
    const encoder = new TextEncoder();
    return new Response(new ReadableStream({
      start(controller) {
        providerChunks.forEach(chunk => controller.enqueue(encoder.encode(chunk)));
        controller.close();
      },
    }), { headers: { "content-type": "text/event-stream" } });
  };
  try {
    const configured = {
      ...env,
      NEXUS_PROVIDERS_JSON: JSON.stringify({ providers: [{
        id: "stream-host",
        base_url: "https://stream.example/v1",
        api_key_env: "STREAM_KEY",
        models: [{ id: "stream-model", enabled: true, commercial_allowed: true, license_status: "verified", capabilities: ["chat"] }],
      }] }),
      STREAM_KEY: "stream-provider-secret",
    };
    const response = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
      model: "stream-model",
      messages: [{ role: "user", content: "Say hello." }],
      stream: true,
    }), configured);
    assert.equal(response.status, 200);
    assert.match(response.headers.get("content-type"), /text\/event-stream/i);
    assert.equal(sentStreamRequest, true);
    const body = await response.text();
    assert.match(body, /Hello /);
    assert.match(body, /from NEXUS\./);
    assert.match(body, /data: \[DONE\]/);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("Auto and Hybrid requests cannot silently claim single-model streaming", async () => {
  const configured = {
    ...env,
    NEXUS_PROVIDERS_JSON: JSON.stringify({ providers: [{
      id: "stream-host", base_url: "https://stream.example/v1", api_key_env: "STREAM_KEY",
      models: [{ id: "stream-model", enabled: true, commercial_allowed: true, license_status: "verified", capabilities: ["chat"] }],
    }] }),
    STREAM_KEY: "stream-provider-secret",
  };
  for (const model of ["nexus-auto", "nexus-hybrid"]) {
    const response = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
      model, messages: [{ role: "user", content: "Hello" }], stream: true,
    }), configured);
    assert.equal(response.status, 400);
  }
});

test("hybrid refuses to present one model as a multi-agent result", async () => {
  const configured = {
    ...env,
    NEXUS_PROVIDERS_JSON: JSON.stringify({
      providers: [{
        id: "one-provider",
        base_url: "https://provider.example/v1",
        api_key_env: "UPSTREAM_KEY",
        models: [{ id: "only-model", enabled: true, commercial_allowed: true, license_status: "verified" }],
      }],
    }),
    UPSTREAM_KEY: "test-provider-key",
  };
  const response = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
    model: "nexus-hybrid",
    messages: [{ role: "user", content: "Compare several perspectives." }],
    stream: false,
  }), configured);
  assert.equal(response.status, 503);
  const data = await response.json();
  assert.match(data.error.message, /at least two distinct configured model IDs/);
  assert.deepEqual(data.error.details.available_models.map(model => model.id), ["only-model"]);
});

test("self-hosted providers expose verified capabilities and are the only inference route", async () => {
  const originalFetch = globalThis.fetch;
  const calls = [];
  globalThis.fetch = async (input, init = {}) => {
    calls.push({ url: String(input), init });
    return Response.json({ choices: [{ message: { content: "Self-hosted inference answer." } }] });
  };
  try {
    const configured = {
      ...env,
      NEXUS_PROVIDERS_JSON: JSON.stringify({ providers: [{
        id: "private-host", base_url: "https://inference.example/v1", api_key_env: "PRIVATE_HOST_KEY",
        models: [{ id: "private-qwen", upstream_model: "qwen3-4b-q4", enabled: true, commercial_allowed: true, license: "Apache-2.0", license_status: "verified", capabilities: ["chat", "coding", "reasoning"] }],
      }] }),
      PRIVATE_HOST_KEY: "private-host-secret",
    };
    const health = await worker.fetch(new Request("https://nexus.example/healthz"), configured);
    const healthData = await health.json();
    assert.equal(healthData.configured_models, 1);
    assert.equal(healthData.cloudflare_ai_enabled, false);
    const catalogue = await worker.fetch(authedRequest("/v1/models"), configured);
    const models = (await catalogue.json()).data;
    assert.equal(models[0].id, "private-qwen");
    assert.deepEqual(models[0].capabilities, ["chat", "coding", "reasoning"]);
    assert.equal(models[0].license, "Apache-2.0");
    const response = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
      model: "private-qwen", messages: [{ role: "user", content: "Hello" }], stream: false,
    }), configured);
    assert.equal(response.status, 200);
    assert.equal((await response.json()).choices[0].message.content, "Self-hosted inference answer.");
    assert.equal(calls.length, 1);
    assert.equal(calls[0].url, "https://inference.example/v1/chat/completions");
    assert.equal(calls[0].init.redirect, "manual");
    assert.equal(calls[0].init.headers.Authorization, "Bearer private-host-secret");
  } finally { globalThis.fetch = originalFetch; }
});

test("single-model NEXUS function calls and tool results round-trip through a self-hosted provider", async () => {
  const originalFetch = globalThis.fetch;
  const forwarded = [];
  globalThis.fetch = async (_input, init = {}) => {
    const body = JSON.parse(init.body);
    forwarded.push(body);
    if (!body.messages.some(message => message.role === "tool")) {
      return Response.json({
        choices: [{
          message: {
            role: "assistant",
            content: null,
            tool_calls: [{
              id: "call_read_1",
              type: "function",
              function: { name: "nexus_read_screen", arguments: "{}" },
            }],
          },
          finish_reason: "tool_calls",
        }],
      });
    }
    return Response.json({
      choices: [{ message: { role: "assistant", content: "I read the visible screen locally." }, finish_reason: "stop" }],
    });
  };
  try {
    const configured = {
      ...env,
      NEXUS_PROVIDERS_JSON: JSON.stringify({ providers: [{
        id: "tool-host",
        base_url: "https://tools.example/v1",
        api_key_env: "TOOL_HOST_KEY",
        models: [{ id: "tool-model", enabled: true, commercial_allowed: true, license_status: "verified", capabilities: ["chat", "tools"] }],
      }] }),
      TOOL_HOST_KEY: "tool-provider-secret",
    };
    const tools = [{
      type: "function",
      function: {
        name: "nexus_read_screen",
        description: "Read visible UI labels locally after explicit approval.",
        parameters: { type: "object", properties: {}, additionalProperties: false },
      },
    }];
    const first = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
      model: "tool-model",
      messages: [{ role: "user", content: "Read the current screen." }],
      tools,
      stream: false,
    }), configured);
    assert.equal(first.status, 200);
    const firstData = await first.json();
    const call = firstData.choices[0].message.tool_calls[0];
    assert.equal(call.function.name, "nexus_read_screen");
    assert.equal(firstData.choices[0].finish_reason, "tool_calls");
    assert.equal(forwarded[0].tools[0].function.name, "nexus_read_screen");

    const second = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
      model: "tool-model",
      messages: [
        { role: "user", content: "Read the current screen." },
        { role: "assistant", content: null, tool_calls: [call] },
        { role: "tool", tool_call_id: call.id, content: "Screen labels: Settings, Wi-Fi." },
      ],
      tools,
      stream: false,
    }), configured);
    assert.equal(second.status, 200);
    assert.equal((await second.json()).choices[0].message.content, "I read the visible screen locally.");
    assert.equal(forwarded[1].messages[1].tool_calls[0].id, call.id);
    assert.equal(forwarded[1].messages[2].role, "tool");
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("NEXUS rejects unsupported function names and malformed tool-result messages", async () => {
  const configured = {
    ...env,
    NEXUS_PROVIDERS_JSON: JSON.stringify({ providers: [{
      id: "tool-host", base_url: "https://tools.example/v1", api_key_env: "TOOL_HOST_KEY",
      models: [{ id: "tool-model", enabled: true, commercial_allowed: true, license_status: "verified", capabilities: ["chat", "tools"] }],
    }] }),
    TOOL_HOST_KEY: "tool-provider-secret",
  };
  const unsupported = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
    model: "tool-model",
    messages: [{ role: "user", content: "Run arbitrary code." }],
    tools: [{ type: "function", function: { name: "run_shell", parameters: { type: "object", properties: {} } } }],
    stream: false,
  }), configured);
  assert.equal(unsupported.status, 400);

  const invalidResult = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
    model: "tool-model",
    messages: [{ role: "tool", content: "Unlinked tool output." }],
    stream: false,
  }), configured);
  assert.equal(invalidResult.status, 400);
});

test("hybrid uses two distinct self-hosted model IDs and reports actual participants", async () => {
  const originalFetch = globalThis.fetch;
  const calls = [];
  globalThis.fetch = async (input, init = {}) => {
    const body = JSON.parse(init.body);
    calls.push({ url: String(input), model: body.model });
    return Response.json({ choices: [{ message: { content: "Answer from " + body.model } }] });
  };
  try {
    const configured = {
      ...env,
      NEXUS_PROVIDERS_JSON: JSON.stringify({ providers: [{
        id: "private-host", base_url: "https://inference.example/v1", api_key_env: "PRIVATE_HOST_KEY",
        models: [
          { id: "model-a", enabled: true, commercial_allowed: true, license_status: "verified", capabilities: ["chat", "reasoning"] },
          { id: "model-b", enabled: true, commercial_allowed: true, license_status: "verified", capabilities: ["chat", "reasoning"] },
        ],
      }] }),
      PRIVATE_HOST_KEY: "private-host-secret",
    };
    const response = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
      model: "nexus-hybrid", messages: [{ role: "user", content: "Compare the two model perspectives." }],
      stream: false, nexus: { mode: "hybrid", review_rounds: 0 },
    }), configured);
    assert.equal(response.status, 200);
    const data = await response.json();
    assert.equal(data.model, "nexus-hybrid");
    assert.equal(data.nexus.mode, "hybrid");
    assert.deepEqual(data.nexus.participants.map(item => item.id).sort(), ["model-a", "model-b"]);
    assert.equal(calls.length, 3);
    assert.equal(calls.every(item => item.url === "https://inference.example/v1/chat/completions"), true);
  } finally { globalThis.fetch = originalFetch; }
});
test("scoped per-application keys can use self-hosted chat but cannot access personal memory", async () => {
  const originalFetch = globalThis.fetch;
  const clientKey = "nexus-client-key-for-mobile-app-0123456789";
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(clientKey));
  const sha256 = [...new Uint8Array(digest)].map(value => value.toString(16).padStart(2, "0")).join("");
  globalThis.fetch = async () => Response.json({ choices: [{ message: { content: "Scoped client inference works." } }] });
  const configured = {
    ...env,
    PRIVATE_HOST_KEY: "private-host-secret",
    NEXUS_TENANT_PROVIDERS_JSON: JSON.stringify({ "mobile-app": { providers: [{
      id: "private-host", base_url: "https://inference.example/v1", api_key_env: "PRIVATE_HOST_KEY",
      models: [{ id: "private-qwen", enabled: true, commercial_allowed: true, license_status: "verified", capabilities: ["chat"] }],
    }] } }),
    NEXUS_CLIENT_KEYS_JSON: JSON.stringify({ keys: [{ id: "mobile-app", sha256, scopes: ["models", "chat"] }] }),
  };
  const clientRequest = (path, method = "GET", body = undefined) => new Request("https://nexus.example" + path, {
    method,
    headers: { Authorization: "Bearer " + clientKey, ...(body === undefined ? {} : { "Content-Type": "application/json" }) },
    ...(body === undefined ? {} : { body: JSON.stringify(body) }),
  });
  try {
    const models = await worker.fetch(clientRequest("/v1/models"), configured);
    assert.equal(models.status, 200);
    assert.equal((await models.json()).data[0].id, "private-qwen");
    const chat = await worker.fetch(clientRequest("/v1/chat/completions", "POST", {
      model: "private-qwen", messages: [{ role: "user", content: "hello" }], stream: false,
    }), configured);
    assert.equal(chat.status, 200);
    assert.equal((await chat.json()).choices[0].message.content, "Scoped client inference works.");
    const batch = await worker.fetch(clientRequest("/v1/tasks/batch", "POST", {
      tasks: [{
        task_id: "scoped-task",
        request: { model: "private-qwen", messages: [{ role: "user", content: "parallel task" }], stream: false },
      }],
    }), configured);
    assert.equal(batch.status, 200);
    assert.equal((await batch.json()).completed, 1);
    const memory = await worker.fetch(clientRequest("/v1/memory/snapshots"), configured);
    assert.equal(memory.status, 403);
    const deleteMemory = await worker.fetch(clientRequest("/v1/memory/snapshots/00000000-0000-4000-8000-000000000000", "DELETE"), configured);
    assert.equal(deleteMemory.status, 403);
  } finally { globalThis.fetch = originalFetch; }
});
test("external providers reject HTTP and credential-bearing base URLs", async () => {
  for (const base_url of [
    "http://provider.example/v1",
    "https://user:password@provider.example/v1",
    "https://localhost/v1",
    "https://127.0.0.1/v1",
    "https://10.0.0.8/v1",
    "https://192.168.1.10/v1",
    "https://169.254.169.254/v1",
    "https://[::1]/v1",
  ]) {
    const configured = {
      ...env,
      UPSTREAM_KEY: "upstream-test-key",
      NEXUS_PROVIDERS_JSON: JSON.stringify({
        providers: [{
          id: "unsafe-provider",
          base_url,
          api_key_env: "UPSTREAM_KEY",
          models: [{ id: "unsafe-model", enabled: true, commercial_allowed: true, license_status: "verified" }],
        }],
      }),
    };
    const response = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
      model: "unsafe-model",
      messages: [{ role: "user", content: "hello" }],
      stream: false,
    }), configured);
    assert.equal(response.status, 503);
  }
});

test("external provider redirects are not followed", async () => {
  const originalFetch = globalThis.fetch;
  let redirectMode = null;
  globalThis.fetch = async (_url, init = {}) => {
    redirectMode = init.redirect;
    return new Response("redirect", { status: 302, headers: { Location: "https://attacker.example/collect" } });
  };
  try {
    const configured = {
      ...env,
      UPSTREAM_KEY: "upstream-test-key",
      NEXUS_PROVIDERS_JSON: JSON.stringify({
        providers: [{
          id: "redirect-provider",
          base_url: "https://provider.example/v1",
          api_key_env: "UPSTREAM_KEY",
          models: [{ id: "redirect-model", enabled: true, commercial_allowed: true, license_status: "verified" }],
        }],
      }),
    };
    const response = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
      model: "redirect-model",
      messages: [{ role: "user", content: "hello" }],
      stream: false,
    }), configured);
    assert.equal(redirectMode, "manual");
    assert.equal(response.status, 502);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("customer API fails closed without the rate-limit binding", async () => {
  const response = await worker.fetch(authedRequest("/v1/models"), {
    ...env,
    NEXUS_DEPLOYMENT_MODE: undefined,
    NEXUS_RATE_LIMIT: undefined,
  });
  assert.equal(response.status, 503);
});

test("customer batch rate limits are charged once per independent task", async () => {
  let charges = 0;
  let providerCalls = 0;
  const configured = {
    ...env,
    NEXUS_DEPLOYMENT_MODE: "customer",
    NEXUS_RATE_LIMIT: {
      async limit({ key }) {
        assert.equal(key, "master");
        charges += 1;
        return { success: charges < 3 };
      },
    },
    NEXUS_PROVIDERS_JSON: JSON.stringify({ providers: [{
      id: "rate-host",
      base_url: "https://rate.example/v1",
      api_key_env: "RATE_HOST_KEY",
      models: [{
        id: "rate-model",
        enabled: true,
        commercial_allowed: true,
        license_status: "verified",
        capabilities: ["chat"],
      }],
    }] }),
    RATE_HOST_KEY: "rate-provider-secret",
  };
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async () => {
    providerCalls += 1;
    return Response.json({ choices: [{ message: { content: "should not dispatch" } }] });
  };
  try {
    const tasks = Array.from({ length: 3 }, (_, index) => ({
      task_id: "rate-" + index,
      request: { model: "rate-model", messages: [{ role: "user", content: "task" }] },
    }));
    const response = await worker.fetch(authedRequest("/v1/tasks/batch", "POST", { tasks }), configured);
    assert.equal(response.status, 429);
    assert.equal(charges, 3);
    assert.equal(providerCalls, 0);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("customer API returns 429 when the per-key rate limit is exceeded", async () => {
  const response = await worker.fetch(authedRequest("/v1/models"), {
    ...env,
    NEXUS_RATE_LIMIT: { async limit() { return { success: false }; } },
  });
  assert.equal(response.status, 429);
  assert.equal(response.headers.get("retry-after"), "60");
});

test("protected API rejects missing or invalid bearer tokens", async () => {
  const response = await worker.fetch(new Request("https://nexus.example/v1/models"), env);
  assert.equal(response.status, 401);
});

test("legacy master API keys containing URL-safe and punctuation characters remain accepted", async () => {
  const legacyKey = "legacy/master+token=with-punctuation-0123456789";
  const configured = { ...env, NEXUS_API_KEY: legacyKey };
  const request = new Request("https://nexus.example/v1/models", {
    headers: { Authorization: "Bearer " + legacyKey },
  });
  const response = await worker.fetch(request, configured);
  assert.equal(response.status, 200);
});

test("memory write, list and read round-trip only encrypted payloads", async () => {
  const originalFetch = globalThis.fetch;
  let storedContent = null;
  let storedFilename = null;
  let writes = 0;
  let deleted = false;
  globalThis.fetch = async (input, init = {}) => {
    const url = new URL(input);
    if (url.pathname === "/repos/Nabeelwasti/Wasti-AI-Agent") {
      return Response.json({ private: false });
    }
    if (url.pathname.endsWith("/memory/personal/encrypted") && (init.method || "GET") === "GET") {
      return Response.json(storedContent ? [{
        name: storedFilename,
        type: "file",
        sha: "a".repeat(40),
      }] : []);
    }
    if (url.pathname.endsWith(".json") && init.method === "PUT") {
      writes += 1;
      storedFilename = url.pathname.split("/").pop();
      const payload = JSON.parse(init.body);
      storedContent = payload.content;
      return Response.json({ commit: { sha: "b".repeat(40) } }, { status: 201 });
    }
    if (storedFilename && url.pathname.endsWith(storedFilename) && (init.method || "GET") === "GET") {
      return Response.json({ encoding: "base64", content: storedContent });
    }
    if (storedFilename && url.pathname.endsWith(storedFilename) && init.method === "DELETE") {
      assert.equal(JSON.parse(init.body).sha, "a".repeat(40));
      deleted = true;
      storedFilename = null;
      storedContent = null;
      return Response.json({ commit: { sha: "c".repeat(40) } });
    }
    throw new Error("Unexpected mocked GitHub request: " + url.pathname);
  };

  try {
    const write = await worker.fetch(authedRequest("/v1/memory/snapshots", "POST", encryptedInput()), env);
    assert.equal(write.status, 201);
    const written = await write.json();
    assert.equal(written.snapshot_id, snapshotId);
    assert.equal(written.commit_sha, "b".repeat(40));
    assert.equal(writes, 1);

    const listed = await worker.fetch(authedRequest("/v1/memory/snapshots"), env);
    assert.equal(listed.status, 200);
    assert.equal((await listed.json()).data[0].snapshot_id, snapshotId);

    const read = await worker.fetch(authedRequest("/v1/memory/snapshots/" + snapshotId), env);
    assert.equal(read.status, 200);
    const record = (await read.json()).data;
    assert.equal(record.cipher.algorithm, "AES-256-GCM");
    assert.equal(record.cipher.kdf, "PBKDF2-HMAC-SHA256");
    assert.equal(record.cipher.iterations, 600000);
    assert.equal(record.cipher.salt, encryptedInput().salt);
    assert.equal(record.cipher.ciphertext, encryptedInput().ciphertext);
    assert.equal(JSON.stringify(record).includes("plaintext"), false);

    const remove = await worker.fetch(authedRequest("/v1/memory/snapshots/" + snapshotId, "DELETE"), env);
    assert.equal(remove.status, 200);
    assert.equal((await remove.json()).snapshot_id, snapshotId);
    assert.equal(deleted, true);
    const afterDelete = await worker.fetch(authedRequest("/v1/memory/snapshots"), env);
    assert.deepEqual((await afterDelete.json()).data, []);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("memory endpoint rejects malformed AES-GCM nonce before GitHub write", async () => {
  const originalFetch = globalThis.fetch;
  let writes = 0;
  globalThis.fetch = async (input, init = {}) => {
    const url = new URL(input);
    if (url.pathname === "/repos/Nabeelwasti/Wasti-AI-Agent") return Response.json({ private: false });
    if (init.method === "PUT") writes += 1;
    throw new Error("Unexpected request");
  };
  try {
    const body = encryptedInput();
    body.nonce = "short";
    const response = await worker.fetch(authedRequest("/v1/memory/snapshots", "POST", body), env);
    assert.equal(response.status, 400);
    assert.equal(writes, 0);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("memory endpoint refuses a repository that is not public", async () => {
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async () => Response.json({ private: true });
  try {
    const response = await worker.fetch(authedRequest("/v1/memory/snapshots"), env);
    assert.equal(response.status, 503);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("memory endpoint fails closed when GitHub token is missing", async () => {
  const response = await worker.fetch(
    authedRequest("/v1/memory/snapshots"),
    { ...env, NEXUS_GITHUB_TOKEN: "" },
  );
  assert.equal(response.status, 503);
});

test("online console is served by the Worker without Cloudflare storage", async () => {
  const response = await worker.fetch(new Request("https://nexus.example/"), env);
  assert.equal(response.status, 200);
  assert.match(response.headers.get("content-type"), /text\/html/);
  const html = await response.text();
  assert.match(html, /WASTI NEXUS/);
  assert.match(html, /nexus-hybrid/);
  assert.match(response.headers.get("content-security-policy"), /frame-ancestors 'none'/);
});

test("customer catalogue hides models without explicit commercial clearance", async () => {
  const configured = {
    ...env,
    NEXUS_PROVIDERS_JSON: JSON.stringify({
      providers: [{
        id: "test-provider",
        models: [
          {id: "restricted-model", enabled: true, commercial_allowed: false, license_status: "review_required"},
          {id: "approved-model", enabled: true, commercial_allowed: true, license_status: "verified"},
        ],
      }],
    }),
  };
  const response = await worker.fetch(authedRequest("/v1/models"), configured);
  assert.equal(response.status, 200);
  const ids = (await response.json()).data.map(model => model.id);
  assert.deepEqual(ids, ["approved-model", "nexus-auto"]);
});

test("streaming refuses an unconfigured model without contacting a provider", async () => {
  const response = await worker.fetch(
    authedRequest("/v1/chat/completions", "POST", {
      model: "qwen",
      messages: [{role: "user", content: "hello"}],
      stream: true,
    }),
    env,
  );
  assert.equal(response.status, 404);
});


test("auto model is advertised and routes to a compatible self-hosted model", async () => {
  const originalFetch = globalThis.fetch;
  const calls = [];
  globalThis.fetch = async (input, init = {}) => {
    const payload = JSON.parse(init.body);
    calls.push({ url: String(input), model: payload.model });
    return Response.json({ choices: [{ message: { content: "Auto-routed answer." } }] });
  };
  try {
    const configured = {
      ...env,
      NEXUS_PROVIDERS_JSON: JSON.stringify({ providers: [{
        id: "private-host",
        base_url: "https://inference.example/v1",
        api_key_env: "PRIVATE_HOST_KEY",
        models: [
          { id: "general-chat", upstream_model: "qwen-general", enabled: true, commercial_allowed: true, license_status: "verified", capabilities: ["chat"] },
          { id: "qwen-coder", upstream_model: "qwen-coder-1.5b", enabled: true, commercial_allowed: true, license_status: "verified", capabilities: ["chat", "coding"] },
        ],
      }] }),
      PRIVATE_HOST_KEY: "private-host-secret",
    };
    const catalogue = await worker.fetch(authedRequest("/v1/models"), configured);
    const ids = (await catalogue.json()).data.map(model => model.id);
    assert.deepEqual(ids, ["general-chat", "qwen-coder", "nexus-auto", "nexus-hybrid"]);

    const response = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
      model: "nexus-auto",
      nexus: { mode: "auto" },
      messages: [{ role: "user", content: "Write Python code to sort a list." }],
      stream: false,
    }), configured);
    assert.equal(response.status, 200);
    const data = await response.json();
    assert.equal(data.model, "nexus-auto");
    assert.equal(data.nexus.mode, "auto");
    assert.equal(data.nexus.task, "coding");
    assert.equal(data.nexus.selected_model, "qwen-coder");
    assert.equal(calls.length, 1);
    assert.equal(calls[0].model, "qwen-coder-1.5b");
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("auto mode refuses unsupported modalities instead of pretending a text model can handle them", async () => {
  const response = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
    model: "nexus-auto",
    nexus: { mode: "auto" },
    messages: [{ role: "user", content: "Generate image of a red car." }],
    stream: false,
  }), {
    ...env,
    NEXUS_PROVIDERS_JSON: JSON.stringify({ providers: [{
      id: "private-host",
      base_url: "https://inference.example/v1",
      api_key_env: "PRIVATE_HOST_KEY",
      models: [{ id: "text-only", enabled: true, commercial_allowed: true, license_status: "verified", capabilities: ["chat"] }],
    }] }),
    PRIVATE_HOST_KEY: "private-host-secret",
  });
  assert.equal(response.status, 400);
  const data = await response.json();
  assert.match(data.error.message, /does not have a verified runtime/);
});


test("vision auto-routing selects only a configured vision-capable self-hosted model", async () => {
  const originalFetch = globalThis.fetch;
  const calls = [];
  globalThis.fetch = async (input, init = {}) => {
    const payload = JSON.parse(init.body);
    calls.push(payload);
    return Response.json({ choices: [{ message: { content: "The image contains a test pattern." } }] });
  };
  try {
    const configured = {
      ...env,
      NEXUS_PROVIDERS_JSON: JSON.stringify({ providers: [{
        id: "private-host",
        base_url: "https://inference.example/v1",
        api_key_env: "PRIVATE_HOST_KEY",
        models: [
          { id: "text-only", enabled: true, commercial_allowed: true, license_status: "verified", capabilities: ["chat"] },
          { id: "vision-brain", enabled: true, commercial_allowed: true, license_status: "verified", capabilities: ["chat", "vision"] },
        ],
      }] }),
      PRIVATE_HOST_KEY: "private-host-secret",
    };
    const response = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
      model: "nexus-auto",
      nexus: { mode: "auto" },
      messages: [{ role: "user", content: [
        { type: "text", text: "Describe this image." },
        { type: "image_url", image_url: { url: "data:image/png;base64,iVBORw0KGgo=" } },
      ] }],
      stream: false,
    }), configured);
    assert.equal(response.status, 200);
    const data = await response.json();
    assert.equal(data.nexus.task, "vision");
    assert.equal(data.nexus.selected_model, "vision-brain");
    assert.equal(calls.length, 1);
    assert.equal(calls[0].messages[0].content[1].image_url.url, "data:image/png;base64,iVBORw0KGgo=");
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("single-brain image requests reject models without verified vision capability", async () => {
  const response = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
    model: "text-only",
    messages: [{ role: "user", content: [
      { type: "text", text: "Describe this." },
      { type: "image_url", image_url: { url: "data:image/jpeg;base64,/9j/2Q==" } },
    ] }],
    stream: false,
  }), {
    ...env,
    NEXUS_PROVIDERS_JSON: JSON.stringify({ providers: [{
      id: "private-host",
      base_url: "https://inference.example/v1",
      api_key_env: "PRIVATE_HOST_KEY",
      models: [{ id: "text-only", enabled: true, commercial_allowed: true, license_status: "verified", capabilities: ["chat"] }],
    }] }),
    PRIVATE_HOST_KEY: "private-host-secret",
  });
  assert.equal(response.status, 400);
  assert.match((await response.json()).error.message, /not verified as vision-capable/);
});

test("gateway rejects external image URLs and unsupported image MIME types", async () => {
  for (const url of ["https://example.com/image.png", "data:image/gif;base64,R0lGODlh"]) {
    const response = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
      model: "text-only",
      messages: [{ role: "user", content: [{ type: "image_url", image_url: { url } }] }],
      stream: false,
    }), env);
    assert.equal(response.status, 400);
  }
});


test("gateway enforces request-wide image count and aggregate text limits", async () => {
  const image = { type: "image_url", image_url: { url: "data:image/png;base64,iVBORw0KGgo=" } };
  const tooManyImages = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
    model: "text-only",
    messages: [
      { role: "user", content: [image, image] },
      { role: "user", content: [image] },
    ],
    stream: false,
  }), env);
  assert.equal(tooManyImages.status, 400);

  const tooMuchText = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
    model: "text-only",
    messages: [
      { role: "user", content: "a".repeat(24000) },
      { role: "user", content: "b".repeat(7000) },
    ],
    stream: false,
  }), env);
  assert.equal(tooMuchText.status, 413);
});


test("gateway rejects malformed base64 image payloads", async () => {
  const response = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
    model: "vision-brain",
    messages: [{ role: "user", content: [
      { type: "text", text: "Describe this image." },
      { type: "image_url", image_url: { url: "data:image/png;base64,AAAAA" } },
    ] }],
    stream: false,
  }), {
    ...env,
    NEXUS_PROVIDERS_JSON: JSON.stringify({ providers: [{
      id: "private-host",
      base_url: "https://inference.example/v1",
      api_key_env: "PRIVATE_HOST_KEY",
      models: [{ id: "vision-brain", enabled: true, commercial_allowed: true, license_status: "verified", capabilities: ["chat", "vision"] }],
    }] }),
    PRIVATE_HOST_KEY: "private-host-secret",
  });
  assert.equal(response.status, 400);
  assert.match((await response.json()).error.message, /valid base64/);
});


test("client cancellation aborts the upstream self-hosted provider request", async () => {
  const originalFetch = globalThis.fetch;
  const clientController = new AbortController();
  let upstreamSignal = null;
  globalThis.fetch = async (_input, init = {}) => new Promise((_resolve, reject) => {
    upstreamSignal = init.signal;
    upstreamSignal.addEventListener("abort", () => {
      const error = new Error("aborted");
      error.name = "AbortError";
      reject(error);
    }, { once: true });
  });
  try {
    const configured = {
      ...env,
      NEXUS_PROVIDERS_JSON: JSON.stringify({ providers: [{
        id: "private-host",
        base_url: "https://inference.example/v1",
        api_key_env: "PRIVATE_HOST_KEY",
        models: [{ id: "general-chat", enabled: true, commercial_allowed: true, license_status: "verified", capabilities: ["chat"] }],
      }] }),
      PRIVATE_HOST_KEY: "private-host-secret",
    };
    const request = new Request("https://nexus.example/v1/chat/completions", {
      method: "POST",
      headers: { Authorization: "Bearer " + apiKey, "Content-Type": "application/json" },
      body: JSON.stringify({ model: "general-chat", messages: [{ role: "user", content: "hello" }], stream: false }),
      signal: clientController.signal,
    });
    const pending = worker.fetch(request, configured);
    await new Promise(resolve => setTimeout(resolve, 0));
    clientController.abort();
    const response = await pending;
    assert.equal(upstreamSignal?.aborted, true);
    assert.equal(response.status, 504);
  } finally {
    globalThis.fetch = originalFetch;
  }
});


test("gateway accepts the exact 1 MB base64 image size after padding adjustment", async () => {
  const originalFetch = globalThis.fetch;
  let providerCalled = false;
  globalThis.fetch = async () => {
    providerCalled = true;
    return Response.json({ choices: [{ message: { content: "Image accepted." } }] });
  };
  try {
    const configured = {
      ...env,
      NEXUS_PROVIDERS_JSON: JSON.stringify({ providers: [{
        id: "private-host",
        base_url: "https://inference.example/v1",
        api_key_env: "PRIVATE_HOST_KEY",
        models: [{ id: "vision-brain", enabled: true, commercial_allowed: true, license_status: "verified", capabilities: ["chat", "vision"] }],
      }] }),
      PRIVATE_HOST_KEY: "private-host-secret",
    };
    const base64 = "A".repeat(1_333_334) + "==";
    const response = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
      model: "vision-brain",
      messages: [{ role: "user", content: [
        { type: "text", text: "Describe this image." },
        { type: "image_url", image_url: { url: "data:image/png;base64," + base64 } },
      ] }],
      stream: false,
    }), configured);
    assert.equal(response.status, 200);
    assert.equal(providerCalled, true);
  } finally {
    globalThis.fetch = originalFetch;
  }
});


test("function calling is denied unless the selected model explicitly declares tools capability", async () => {
  const originalFetch = globalThis.fetch;
  let upstreamCalls = 0;
  globalThis.fetch = async () => {
    upstreamCalls += 1;
    return Response.json({ choices: [{ message: { content: "unexpected" } }] });
  };
  try {
    const configured = {
      ...env,
      NEXUS_PROVIDERS_JSON: JSON.stringify({ providers: [{
        id: "limited-host",
        base_url: "https://limited.example/v1",
        api_key_env: "LIMITED_HOST_KEY",
        models: [{
          id: "chat-only-model",
          enabled: true,
          commercial_allowed: true,
          license_status: "verified",
          capabilities: ["chat", "reasoning"],
        }],
      }] }),
      LIMITED_HOST_KEY: "limited-provider-secret",
    };
    const response = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
      model: "chat-only-model",
      messages: [{ role: "user", content: "Read the screen." }],
      tools: [{
        type: "function",
        function: {
          name: "nexus_read_screen",
          parameters: { type: "object", properties: {}, additionalProperties: false },
        },
      }],
      stream: false,
    }), configured);
    assert.equal(response.status, 400);
    assert.match((await response.json()).error.message, /not verified as supporting NEXUS function calling/);
    assert.equal(upstreamCalls, 0);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("Auto mode supports approved NEXUS tool-call rounds using only tool-capable candidates", async () => {
  const originalFetch = globalThis.fetch;
  const forwarded = [];
  globalThis.fetch = async (_input, init = {}) => {
    const body = JSON.parse(init.body);
    forwarded.push(body);
    if (!body.messages.some(message => message.role === "tool")) {
      return Response.json({
        choices: [{
          message: {
            role: "assistant",
            content: null,
            tool_calls: [{
              id: "auto_call_read_1",
              type: "function",
              function: { name: "nexus_read_screen", arguments: "{}" },
            }],
          },
          finish_reason: "tool_calls",
        }],
      });
    }
    return Response.json({
      choices: [{ message: { role: "assistant", content: "Auto agent completed after reviewing the local screen result." }, finish_reason: "stop" }],
    });
  };
  try {
    const configured = {
      ...env,
      NEXUS_PROVIDERS_JSON: JSON.stringify({ providers: [{
        id: "auto-tools-host",
        base_url: "https://auto-tools.example/v1",
        api_key_env: "AUTO_TOOLS_KEY",
        models: [
          { id: "general-only", enabled: true, commercial_allowed: true, license_status: "verified", capabilities: ["chat"] },
          { id: "auto-tools-model", enabled: true, commercial_allowed: true, license_status: "verified", capabilities: ["chat", "tools"] },
        ],
      }] }),
      AUTO_TOOLS_KEY: "auto-tools-provider-secret",
    };
    const tools = [{
      type: "function",
      function: {
        name: "nexus_read_screen",
        description: "Read visible UI labels locally after explicit approval.",
        parameters: { type: "object", properties: {}, additionalProperties: false },
      },
    }];
    const first = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
      model: "nexus-auto",
      messages: [{ role: "user", content: "Read the current screen." }],
      tools,
      stream: false,
    }), configured);
    assert.equal(first.status, 200);
    const firstData = await first.json();
    const call = firstData.choices[0].message.tool_calls[0];
    assert.equal(firstData.choices[0].finish_reason, "tool_calls");
    assert.equal(firstData.nexus.selected_model, "auto-tools-model");
    assert.equal(forwarded.length, 1);
    assert.equal(forwarded[0].model, "auto-tools-model");
    assert.equal(forwarded[0].tools[0].function.name, "nexus_read_screen");

    const second = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
      model: "nexus-auto",
      messages: [
        { role: "user", content: "Read the current screen." },
        { role: "assistant", content: null, tool_calls: [call] },
        { role: "tool", tool_call_id: call.id, content: "Screen labels: Settings, Wi-Fi." },
      ],
      tools,
      stream: false,
    }), configured);
    const secondBody = await second.text();
    assert.equal(second.status, 200, secondBody);
    const secondData = JSON.parse(secondBody);
    assert.equal(secondData.choices[0].message.content, "Auto agent completed after reviewing the local screen result.");
    assert.equal(forwarded[1].model, "auto-tools-model");
    assert.equal(forwarded[1].messages[2].role, "tool");
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("Hybrid tool calls run only on the synthesis brain and continue after an approved tool result", async () => {
  const originalFetch = globalThis.fetch;
  const forwarded = [];
  globalThis.fetch = async (_input, init = {}) => {
    const body = JSON.parse(init.body);
    forwarded.push(body);
    if (body.messages.some(message => message.role === "tool")) {
      return Response.json({
        choices: [{ message: { role: "assistant", content: "Hybrid synthesis completed using the approved tool result." }, finish_reason: "stop" }],
      });
    }
    if (Array.isArray(body.tools)) {
      return Response.json({
        choices: [{
          message: {
            role: "assistant",
            content: null,
            tool_calls: [{
              id: "hybrid_call_read_1",
              type: "function",
              function: { name: "nexus_read_screen", arguments: "{}" },
            }],
          },
          finish_reason: "tool_calls",
        }],
      });
    }
    return Response.json({
      choices: [{ message: { role: "assistant", content: "Independent answer from " + body.model }, finish_reason: "stop" }],
    });
  };
  try {
    const configured = {
      ...env,
      NEXUS_PROVIDERS_JSON: JSON.stringify({ providers: [{
        id: "hybrid-tools-host",
        base_url: "https://hybrid-tools.example/v1",
        api_key_env: "HYBRID_TOOLS_KEY",
        models: [
          { id: "independent-model", enabled: true, commercial_allowed: true, license_status: "verified", capabilities: ["chat"] },
          { id: "synthesis-tools-model", enabled: true, commercial_allowed: true, license_status: "verified", capabilities: ["chat", "tools"] },
        ],
      }] }),
      HYBRID_TOOLS_KEY: "hybrid-tools-provider-secret",
    };
    const tools = [{
      type: "function",
      function: {
        name: "nexus_read_screen",
        description: "Read visible UI labels locally after explicit approval.",
        parameters: { type: "object", properties: {}, additionalProperties: false },
      },
    }];
    const first = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
      model: "nexus-hybrid",
      messages: [{ role: "user", content: "Read the current screen and summarize it." }],
      tools,
      stream: false,
      nexus: { mode: "hybrid", review_rounds: 0 },
    }), configured);
    assert.equal(first.status, 200);
    const firstData = await first.json();
    const call = firstData.choices[0].message.tool_calls[0];
    assert.equal(firstData.choices[0].finish_reason, "tool_calls");
    assert.equal(firstData.nexus.synthesis_agent, "synthesis-tools-model");
    assert.ok(forwarded.filter(body => Array.isArray(body.tools)).every(body => body.model === "synthesis-tools-model"));
    assert.ok(forwarded.some(body => body.model === "independent-model" && !body.tools));

    const second = await worker.fetch(authedRequest("/v1/chat/completions", "POST", {
      model: "nexus-hybrid",
      messages: [
        { role: "user", content: "Read the current screen and summarize it." },
        { role: "assistant", content: "Hybrid findings are ready.", tool_calls: [call] },
        { role: "tool", tool_call_id: call.id, content: "Screen labels: Settings, Wi-Fi." },
      ],
      tools,
      stream: false,
      nexus: { mode: "hybrid", synthesis_agent: firstData.nexus.synthesis_agent },
    }), configured);
    assert.equal(second.status, 200);
    const secondData = await second.json();
    assert.equal(secondData.choices[0].message.content, "Hybrid synthesis completed using the approved tool result.");
    assert.equal(forwarded.at(-1).model, "synthesis-tools-model");
    assert.equal(forwarded.at(-1).messages.at(-1).role, "tool");
  } finally {
    globalThis.fetch = originalFetch;
  }
});


test("memory prefix trimming preserves valid paths and avoids pathological regex work", () => {
  assert.equal(trimOuterSlashes("///memory/personal/encrypted///"), "memory/personal/encrypted");
  assert.equal(trimOuterSlashes("////"), "");
  const pathological = "prefix" + "/".repeat(20000) + "tail";
  const started = performance.now();
  assert.equal(trimOuterSlashes(pathological), pathological);
  assert.ok(performance.now() - started < 500, "path normalization must stay linear and bounded");
});


test("batch endpoint executes independent model tasks concurrently within its configured limit", async () => {
  const originalFetch = globalThis.fetch;
  let active = 0;
  let maximumActive = 0;
  let calls = 0;
  globalThis.fetch = async (_input, init = {}) => {
    const body = JSON.parse(init.body);
    calls += 1;
    active += 1;
    maximumActive = Math.max(maximumActive, active);
    await new Promise(resolve => setTimeout(resolve, 25));
    active -= 1;
    return Response.json({
      choices: [{ message: { role: "assistant", content: "Completed " + body.messages[0].content } }],
    });
  };
  try {
    const configured = {
      ...env,
      NEXUS_MAX_PARALLEL_TASKS: "2",
      NEXUS_PROVIDERS_JSON: JSON.stringify({ providers: [{
        id: "batch-host",
        base_url: "https://batch.example/v1",
        api_key_env: "BATCH_KEY",
        models: [{
          id: "batch-model",
          enabled: true,
          commercial_allowed: true,
          license_status: "verified",
          capabilities: ["chat"],
        }],
      }] }),
      BATCH_KEY: "batch-provider-secret",
    };
    const tasks = ["research", "coding", "summary"].map(task_id => ({
      task_id,
      request: {
        model: "batch-model",
        messages: [{ role: "user", content: task_id }],
        stream: false,
      },
    }));
    const response = await worker.fetch(authedRequest("/v1/tasks/batch", "POST", { tasks }), configured);
    assert.equal(response.status, 200);
    const data = await response.json();
    assert.equal(data.total, 3);
    assert.equal(data.completed, 3);
    assert.equal(data.failed, 0);
    assert.equal(data.max_parallel_tasks, 2);
    assert.equal(maximumActive, 2);
    assert.equal(calls, 3);
    assert.deepEqual(data.results.map(item => item.task_id).sort(), ["coding", "research", "summary"]);
    assert.ok(data.results.every(item => item.status === "completed"));
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("batch endpoint isolates a failed task and preserves successful sibling results", async () => {
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async (_input, init = {}) => Response.json({
    choices: [{ message: { role: "assistant", content: "Success: " + JSON.parse(init.body).model } }],
  });
  try {
    const configured = {
      ...env,
      NEXUS_PROVIDERS_JSON: JSON.stringify({ providers: [{
        id: "batch-host",
        base_url: "https://batch.example/v1",
        api_key_env: "BATCH_KEY",
        models: [{
          id: "batch-model",
          enabled: true,
          commercial_allowed: true,
          license_status: "verified",
          capabilities: ["chat"],
        }],
      }] }),
      BATCH_KEY: "batch-provider-secret",
    };
    const response = await worker.fetch(authedRequest("/v1/tasks/batch", "POST", {
      tasks: [
        { task_id: "ok", request: { model: "batch-model", messages: [{ role: "user", content: "hello" }] } },
        { task_id: "bad", request: { model: "not-configured", messages: [{ role: "user", content: "hello" }] } },
      ],
    }), configured);
    assert.equal(response.status, 200);
    const data = await response.json();
    assert.equal(data.completed, 1);
    assert.equal(data.failed, 1);
    const byId = Object.fromEntries(data.results.map(item => [item.task_id, item]));
    assert.equal(byId.ok.status, "completed");
    assert.equal(byId.bad.status, "failed");
    assert.equal(byId.bad.error.status_code, 404);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("batch endpoint rejects duplicate task IDs and oversized batches", async () => {
  const duplicate = await worker.fetch(authedRequest("/v1/tasks/batch", "POST", {
    tasks: [
      { task_id: "same", request: { model: "model", messages: [{ role: "user", content: "one" }] } },
      { task_id: "same", request: { model: "model", messages: [{ role: "user", content: "two" }] } },
    ],
  }), env);
  assert.equal(duplicate.status, 400);
  assert.match((await duplicate.json()).error.message, /unique/);

  const tooMany = await worker.fetch(authedRequest("/v1/tasks/batch", "POST", {
    tasks: Array.from({ length: 9 }, (_, index) => ({
      task_id: "task-" + index,
      request: { model: "model", messages: [{ role: "user", content: "task" }] },
    })),
  }), env);
  assert.equal(tooMany.status, 400);
});


test("batch rejects streaming and unapproved device-tool flows before provider dispatch", async () => {
  const originalFetch = globalThis.fetch;
  let calls = 0;
  globalThis.fetch = async () => {
    calls += 1;
    return Response.json({ choices: [{ message: { content: "should not run" } }] });
  };
  try {
    const configured = {
      ...env,
      NEXUS_PROVIDERS_JSON: JSON.stringify({ providers: [{
        id: "batch-host",
        base_url: "https://batch.example/v1",
        api_key_env: "BATCH_KEY",
        models: [{
          id: "batch-model",
          enabled: true,
          commercial_allowed: true,
          license_status: "verified",
          capabilities: ["chat", "tools"],
        }],
      }] }),
      BATCH_KEY: "batch-provider-secret",
    };
    const response = await worker.fetch(authedRequest("/v1/tasks/batch", "POST", {
      tasks: [
        { task_id: "stream", request: { model: "batch-model", messages: [{ role: "user", content: "hello" }], stream: true } },
        { task_id: "tools", request: {
          model: "batch-model",
          messages: [{ role: "user", content: "read screen" }],
          tools: [{ type: "function", function: { name: "nexus_read_screen", parameters: { type: "object", properties: {} } } }],
        } },
      ],
    }), configured);
    assert.equal(response.status, 200);
    const data = await response.json();
    assert.equal(data.failed, 2);
    assert.equal(data.results[0].error.status_code, 400);
    assert.match(data.results[0].error.detail, /stream=false/);
    assert.equal(data.results[1].error.status_code, 400);
    assert.match(data.results[1].error.detail, /user approval/);
    assert.equal(calls, 0);
  } finally {
    globalThis.fetch = originalFetch;
  }
});



test("scoped tenant memory uses an isolated GitHub prefix and tenant envelope", async () => {
  const originalFetch = globalThis.fetch;
  const clientKey = "nexus-memory-tenant-key-0123456789abcdef";
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(clientKey));
  const sha256 = [...new Uint8Array(digest)].map(value => value.toString(16).padStart(2, "0")).join("");
  const otherKey = "nexus-other-memory-tenant-key-0123456789";
  const otherDigest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(otherKey));
  const otherSha256 = [...new Uint8Array(otherDigest)].map(value => value.toString(16).padStart(2, "0")).join("");
  const stored = new Map();
  const paths = [];
  globalThis.fetch = async (input, init = {}) => {
    const url = new URL(input);
    paths.push(url.pathname);
    if (url.pathname === "/repos/Nabeelwasti/Wasti-AI-Agent") return Response.json({ private: false });
    if (url.pathname.endsWith("/memory/tenants/mobile-app/encrypted") && (init.method || "GET") === "GET") {
      return Response.json([...stored.entries()].map(([name, value]) => ({ name, type: "file", sha: value.sha })));
    }
    if (url.pathname.endsWith("/memory/tenants/other-app/encrypted") && (init.method || "GET") === "GET") {
      return Response.json([]);
    }
    if (url.pathname.endsWith(".json") && init.method === "PUT") {
      const filename = url.pathname.split("/").pop();
      const record = JSON.parse(atob(JSON.parse(init.body).content));
      stored.set(filename, { record, sha: "a".repeat(40) });
      return Response.json({ commit: { sha: "b".repeat(40) } }, { status: 201 });
    }
    const filename = url.pathname.split("/").pop();
    if (stored.has(filename) && (init.method || "GET") === "GET") {
      const record = stored.get(filename).record;
      return Response.json({ encoding: "base64", content: btoa(JSON.stringify(record)) });
    }
    throw new Error("Unexpected mocked GitHub request: " + url.pathname);
  };
  const configured = {
    ...env,
    NEXUS_CLIENT_KEYS_JSON: JSON.stringify({ keys: [
      { id: "mobile-app", sha256, scopes: ["memory"] },
      { id: "other-app", sha256: otherSha256, scopes: ["memory"] },
    ] }),
  };
  const request = (path, method = "GET", body = undefined, key = clientKey) => new Request("https://nexus.example" + path, {
    method,
    headers: { Authorization: "Bearer " + key, ...(body === undefined ? {} : { "Content-Type": "application/json" }) },
    ...(body === undefined ? {} : { body: JSON.stringify(body) }),
  });
  try {
    const write = await worker.fetch(request("/v1/memory/snapshots", "POST", encryptedInput()), configured);
    assert.equal(write.status, 201);
    const result = await write.json();
    assert.match(result.path, /^memory\/tenants\/mobile-app\/encrypted\//);
    const filename = result.path.split("/").pop();
    assert.equal(stored.get(filename).record.tenant_scope, "mobile-app");
    const listed = await worker.fetch(request("/v1/memory/snapshots"), configured);
    assert.equal((await listed.json()).data.length, 1);
    assert.equal(paths.some(path => path.includes("/memory/personal/encrypted")), false);
    assert.equal(paths.some(path => path.includes("/memory/tenants/mobile-app/encrypted")), true);
    const otherList = await worker.fetch(request("/v1/memory/snapshots", "GET", undefined, otherKey), configured);
    assert.equal(otherList.status, 200);
    assert.deepEqual((await otherList.json()).data, []);
    const crossTenantRead = await worker.fetch(request("/v1/memory/snapshots/" + snapshotId, "GET", undefined, otherKey), configured);
    assert.equal(crossTenantRead.status, 404);
  } finally {
    globalThis.fetch = originalFetch;
  }
});


test("client keys with unsafe tenant identifiers fail closed", async () => {
  const clientKey = "nexus-unsafe-tenant-key-0123456789";
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(clientKey));
  const sha256 = [...new Uint8Array(digest)].map(value => value.toString(16).padStart(2, "0")).join("");
  const configured = {
    ...env,
    NEXUS_CLIENT_KEYS_JSON: JSON.stringify({ keys: [{ id: "../personal", sha256, scopes: ["memory"] }] }),
  };
  const response = await worker.fetch(new Request("https://nexus.example/v1/memory/snapshots", {
    headers: { Authorization: "Bearer " + clientKey },
  }), configured);
  assert.equal(response.status, 503);
});


test("tenant model catalogues and provider secrets are isolated by client identity", async () => {
  const originalFetch = globalThis.fetch;
  const clientA = "nexus-provider-tenant-a-key-0123456789";
  const clientB = "nexus-provider-tenant-b-key-0123456789";
  async function digest(key) {
    const bytes = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(key));
    return [...new Uint8Array(bytes)].map(value => value.toString(16).padStart(2, "0")).join("");
  }
  const shaA = await digest(clientA);
  const shaB = await digest(clientB);
  const calls = [];
  globalThis.fetch = async (input, init = {}) => {
    calls.push({ url: String(input), authorization: new Headers(init.headers).get("Authorization") });
    return Response.json({ choices: [{ message: { content: "tenant isolated response" } }] });
  };
  const configured = {
    ...env,
    TENANT_A_PROVIDER_KEY: "tenant-a-upstream-secret",
    TENANT_B_PROVIDER_KEY: "tenant-b-upstream-secret",
    NEXUS_CLIENT_KEYS_JSON: JSON.stringify({ keys: [
      { id: "tenant-a", sha256: shaA, scopes: ["models", "chat"] },
      { id: "tenant-b", sha256: shaB, scopes: ["models", "chat"] },
    ] }),
    NEXUS_TENANT_PROVIDERS_JSON: JSON.stringify({
      "tenant-a": { providers: [{
        id: "tenant-a-provider", base_url: "https://tenant-a.example/v1", api_key_env: "TENANT_A_PROVIDER_KEY",
        models: [{ id: "tenant-a-model", enabled: true, commercial_allowed: true, license_status: "verified", capabilities: ["chat"] }],
      }] },
      "tenant-b": { providers: [{
        id: "tenant-b-provider", base_url: "https://tenant-b.example/v1", api_key_env: "TENANT_B_PROVIDER_KEY",
        models: [{ id: "tenant-b-model", enabled: true, commercial_allowed: true, license_status: "verified", capabilities: ["chat"] }],
      }] },
    }),
  };
  const request = (key, path, method = "GET", body = undefined) => new Request("https://nexus.example" + path, {
    method,
    headers: { Authorization: "Bearer " + key, ...(body === undefined ? {} : { "Content-Type": "application/json" }) },
    ...(body === undefined ? {} : { body: JSON.stringify(body) }),
  });
  try {
    const modelsA = await worker.fetch(request(clientA, "/v1/models"), configured);
    const modelsB = await worker.fetch(request(clientB, "/v1/models"), configured);
    assert.deepEqual((await modelsA.json()).data.map(item => item.id), ["tenant-a-model", "nexus-auto"]);
    assert.deepEqual((await modelsB.json()).data.map(item => item.id), ["tenant-b-model", "nexus-auto"]);
    const wrongModel = await worker.fetch(request(clientB, "/v1/chat/completions", "POST", {
      model: "tenant-a-model", messages: [{ role: "user", content: "hello" }], stream: false,
    }), configured);
    assert.equal(wrongModel.status, 404);
    const chat = await worker.fetch(request(clientA, "/v1/chat/completions", "POST", {
      model: "tenant-a-model", messages: [{ role: "user", content: "hello" }], stream: false,
    }), configured);
    assert.equal(chat.status, 200);
    assert.equal(calls.length, 1);
    assert.equal(calls[0].url.startsWith("https://tenant-a.example/v1/chat/completions"), true);
    assert.equal(calls[0].authorization, "Bearer tenant-a-upstream-secret");
  } finally {
    globalThis.fetch = originalFetch;
  }
});


test("tenant provider catalogue never falls back to the personal provider list", async () => {
  const clientKey = "nexus-no-fallback-tenant-key-0123456789";
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(clientKey));
  const sha256 = [...new Uint8Array(digest)].map(value => value.toString(16).padStart(2, "0")).join("");
  const configured = {
    ...env,
    PERSONAL_PROVIDER_KEY: "personal-upstream-secret",
    NEXUS_PROVIDERS_JSON: JSON.stringify({ providers: [{
      id: "personal-provider", base_url: "https://personal.example/v1", api_key_env: "PERSONAL_PROVIDER_KEY",
      models: [{ id: "personal-model", enabled: true, commercial_allowed: true, license_status: "verified", capabilities: ["chat"] }],
    }] }),
    NEXUS_CLIENT_KEYS_JSON: JSON.stringify({ keys: [{ id: "new-tenant", sha256, scopes: ["models", "chat"] }] }),
  };
  const request = (path, method = "GET", body = undefined) => new Request("https://nexus.example" + path, {
    method,
    headers: { Authorization: "Bearer " + clientKey, ...(body === undefined ? {} : { "Content-Type": "application/json" }) },
    ...(body === undefined ? {} : { body: JSON.stringify(body) }),
  });
  const catalogue = await worker.fetch(request("/v1/models"), configured);
  assert.equal(catalogue.status, 503);
  const chat = await worker.fetch(request("/v1/chat/completions", "POST", {
    model: "personal-model", messages: [{ role: "user", content: "must not reach personal provider" }], stream: false,
  }), configured);
  assert.equal(chat.status, 503);
});


test("client identifier personal is reserved for the master key", async () => {
  const clientKey = "nexus-reserved-personal-client-key-012345";
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(clientKey));
  const sha256 = [...new Uint8Array(digest)].map(value => value.toString(16).padStart(2, "0")).join("");
  const configured = {
    ...env,
    NEXUS_CLIENT_KEYS_JSON: JSON.stringify({ keys: [{ id: "personal", sha256, scopes: ["models", "chat", "memory"] }] }),
  };
  const response = await worker.fetch(new Request("https://nexus.example/v1/memory/snapshots", {
    headers: { Authorization: "Bearer " + clientKey },
  }), configured);
  assert.equal(response.status, 503);
});


test("tenant memory prefix cannot overlap the personal vault path", async () => {
  const clientKey = "nexus-memory-overlap-key-0123456789";
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(clientKey));
  const sha256 = [...new Uint8Array(digest)].map(value => value.toString(16).padStart(2, "0")).join("");
  const configured = {
    ...env,
    NEXUS_MEMORY_TENANT_PREFIX: "memory/personal/encrypted",
    NEXUS_CLIENT_KEYS_JSON: JSON.stringify({ keys: [{ id: "tenant-a", sha256, scopes: ["memory"] }] }),
  };
  const response = await worker.fetch(new Request("https://nexus.example/v1/memory/snapshots", {
    headers: { Authorization: "Bearer " + clientKey },
  }), configured);
  assert.equal(response.status, 503);
});


test("memory prefix trimming is linear for long slash-only boundaries", () => {
  assert.equal(trimOuterSlashes("///memory/personal/encrypted///"), "memory/personal/encrypted");
  assert.equal(trimOuterSlashes("////"), "");
  const pathological = "prefix" + "/".repeat(20000) + "tail";
  const started = performance.now();
  assert.equal(trimOuterSlashes(pathological), pathological);
  assert.ok(performance.now() - started < 500, "path normalization must stay linear and bounded");
});
