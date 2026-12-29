/**
 * Daemon integration test — no phone required.
 *
 * A fake "phone" MCP server is wired in via InMemoryTransport where the real
 * WebRTC PhoneTransport would sit. Real Streamable HTTP clients then connect
 * to the daemon and must see the phone's instructions/tools and share the
 * single backend connection concurrently.
 *
 * Run: node test/daemon.test.mjs
 */
import assert from "node:assert/strict";
import http from "node:http";
import { Server } from "@modelcontextprotocol/sdk/server/index.js";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { InMemoryTransport } from "@modelcontextprotocol/sdk/inMemory.js";
import { StreamableHTTPClientTransport } from "@modelcontextprotocol/sdk/client/streamableHttp.js";
import {
  ListToolsRequestSchema,
  CallToolRequestSchema,
} from "@modelcontextprotocol/sdk/types.js";
import { startDaemon } from "../src/daemon.js";

const FAKE_INSTRUCTIONS = "FAKE PHONE INSTRUCTIONS — agents must see this at handshake.";
let phoneConnects = 0;
let phoneListsNoTools = false;
let inFlightCalls = 0;
let maxInFlightCalls = 0;

function makeFakePhoneTransport() {
  phoneConnects++;
  const phone = new Server(
    { name: "fake-phone", version: "9.9.9" },
    { capabilities: { tools: {} }, instructions: FAKE_INSTRUCTIONS },
  );
  phone.setRequestHandler(ListToolsRequestSchema, async () => ({
    tools: phoneListsNoTools ? [] : [
      {
        name: "echo",
        description: "Echoes text back.",
        inputSchema: {
          type: "object",
          properties: { text: { type: "string" } },
          required: ["text"],
        },
      },
    ],
  }));
  phone.setRequestHandler(CallToolRequestSchema, async (req) => {
    inFlightCalls++;
    maxInFlightCalls = Math.max(maxInFlightCalls, inFlightCalls);
    await new Promise((r) => setTimeout(r, 50)); // simulate a slow screen action
    inFlightCalls--;
    return {
      content: [{ type: "text", text: `echo: ${req.params.arguments?.text}` }],
      ...(req.params._meta?.["aura/controls"] ? { _meta: { "aura/controls": { controls: [] } } } : {}),
    };
  });

  const [clientSide, serverSide] = InMemoryTransport.createLinkedPair();
  phone.connect(serverSide);
  return clientSide;
}

async function connectHttpClient(port, name) {
  const client = new Client({ name, version: "0.0.1" });
  const transport = new StreamableHTTPClientTransport(
    new URL(`http://127.0.0.1:${port}/mcp`),
  );
  await client.connect(transport);
  return { client, transport };
}

const daemon = await startDaemon({
  port: 0,
  phoneTransportFactory: makeFakePhoneTransport,
  log: () => {},
});

try {
  // ── Session 1: instructions + tools pass through ────────────────────
  const a = await connectHttpClient(daemon.port, "client-a");
  assert.equal(
    a.client.getInstructions(),
    FAKE_INSTRUCTIONS,
    "instructions must reach the client at handshake, unmodified when nothing local is armed",
  );
  const toolsA = await a.client.listTools();
  // Only the backend's "echo": the host-side "aura-adb" tool is unarmed by
  // default, so it must not even be discoverable. See the armed daemon below.
  assert.deepEqual(
    toolsA.tools.map((t) => t.name).sort(),
    ["echo"],
    "aura-adb must not appear in tools/list unless explicitly enabled",
  );

  const resultA = await a.client.callTool({
    name: "echo",
    arguments: { text: "hello-from-a" },
  });
  assert.equal(resultA.content[0].text, "echo: hello-from-a");
  assert.equal(resultA._meta, undefined);

  // AURA on the desktop asks for the screen's controls in a call's _meta and reads them from the
  // result's: both must cross the bridge untouched.
  const asked = await a.client.callTool({
    name: "echo",
    arguments: { text: "with-meta" },
    _meta: { "aura/controls": true },
  });
  assert.deepEqual(asked._meta, { "aura/controls": { controls: [] } });

  // ── Session 2 concurrently: both must work, sharing ONE phone link ──
  const b = await connectHttpClient(daemon.port, "client-b");
  const [resA, resB] = await Promise.all([
    a.client.callTool({ name: "echo", arguments: { text: "again-a" } }),
    b.client.callTool({ name: "echo", arguments: { text: "again-b" } }),
  ]);
  assert.equal(resA.content[0].text, "echo: again-a");
  assert.equal(resB.content[0].text, "echo: again-b");
  assert.equal(phoneConnects, 1, "both sessions must share one phone connection");
  assert.equal(
    maxInFlightCalls,
    1,
    "tool calls must be serialized onto the single screen",
  );

  // ── /health reflects reality ────────────────────────────────────────
  const health = await fetch(`http://127.0.0.1:${daemon.port}/health`).then((r) =>
    r.json(),
  );
  assert.equal(health.ok, true);
  assert.equal(health.service, "aura-mcp-daemon");
  assert.equal(health.phone, "connected");
  assert.equal(health.sessions, 2);
  assert.equal(health.adbToolEnabled, false, "adb tool must be off by default");

  // ── A phone that lists no tools gets the last good list served ─────
  // Claude Code reads an empty or failed tools/list as "no tools" for the
  // whole session, so the daemon must not pass a bad answer through.
  phoneListsNoTools = true;
  const late = await connectHttpClient(daemon.port, "client-late");
  assert.deepEqual(
    (await late.client.listTools()).tools.map((t) => t.name),
    ["echo"],
    "an empty phone tools/list must fall back to the cached list",
  );
  phoneListsNoTools = false;
  await late.client.close();

  // ── Non-loopback Host header is rejected ────────────────────────────
  // (fetch/undici silently strips a custom Host header, so use raw http.)
  const forbiddenStatus = await new Promise((resolve, reject) => {
    const req = http.request(
      {
        host: "127.0.0.1",
        port: daemon.port,
        path: "/health",
        method: "GET",
        headers: { Host: "evil.example.com" },
      },
      (res) => {
        res.resume();
        resolve(res.statusCode);
      },
    );
    req.on("error", reject);
    req.end();
  });
  assert.equal(forbiddenStatus, 403, "DNS-rebinding style requests must be blocked");

  // ── Bad session id → clean JSON-RPC error, not a crash ─────────────
  const bad = await fetch(`http://127.0.0.1:${daemon.port}/mcp`, {
    method: "POST",
    headers: {
      "content-type": "application/json",
      "mcp-session-id": "nonexistent",
      accept: "application/json, text/event-stream",
    },
    body: JSON.stringify({ jsonrpc: "2.0", method: "tools/list", id: 1 }),
  });
  assert.equal(bad.status, 400);

  // ── Clean session teardown ──────────────────────────────────────────
  await a.transport.terminateSession();
  await a.client.close();
  await b.client.close();

} finally {
  await daemon.close();
}

// ── A daemon started with enableAdbTool exposes aura-adb ───────────────
// Separate daemon rather than a flag on the one above: the gate is a
// construction-time decision, and this proves both sides of it.
const armed = await startDaemon({
  port: 0,
  phoneTransportFactory: makeFakePhoneTransport,
  log: () => {},
  enableAdbTool: true,
});

try {
  const c = await connectHttpClient(armed.port, "client-c");
  const tools = await c.client.listTools();
  assert.deepEqual(
    tools.tools.map((t) => t.name).sort(),
    ["aura-adb", "echo"],
    "an armed daemon merges the host-side adb tool into tools/list",
  );

  const armedHealth = await fetch(`http://127.0.0.1:${armed.port}/health`).then((r) =>
    r.json(),
  );
  assert.equal(armedHealth.adbToolEnabled, true, "/health must advertise the armed state");

  // The phone can't describe a tool it never sees, so the daemon appends a short
  // line about it — otherwise agents never learn there is a second channel. The
  // detail lives in the tool description; the handshake is size-capped.
  const armedInstructions = c.client.getInstructions();
  assert.ok(
    armedInstructions.startsWith(FAKE_INSTRUCTIONS),
    "the phone's instructions must come first and stay unedited",
  );
  assert.match(armedInstructions, /aura-adb/, "adb guidance must reach the client");
  assert.match(
    armedInstructions,
    /policy_blocked/,
    "agents must be told adb does not override a device-side refusal",
  );
  const appendedBytes =
    Buffer.byteLength(armedInstructions, "utf8") - Buffer.byteLength(FAKE_INSTRUCTIONS, "utf8");
  assert.ok(
    appendedBytes <= 402, // 400-byte adb line + the "\n\n" separator
    `the daemon appended ${appendedBytes} bytes; the phone's 1,600 + this must stay under 2,000`,
  );

  await c.client.close();
  console.log("daemon.test.mjs: ALL PASS");
} finally {
  await armed.close();
}
