import test from "node:test";
import assert from "node:assert/strict";
import { buildSchema, parse, validate } from "graphql";
import { readFileSync } from "node:fs";
import { onRequest } from "../functions/api/compare-brief.js";

const origin = "https://app.example";
const schema = buildSchema(readFileSync(new URL(
  "../../services/gateway/src/main/resources/schema/schema.graphqls", import.meta.url,
), "utf8"));

function setup(t) {
  const gateway = [];
  const outbound = [];
  const writes = [];
  const state = {
    rows: [], score: 0.1234, missingIds: [], status: 200, errors: [],
    completion: { message: { content: "A has momentum of 0.12, compared with B at 0." }, finish_reason: "stop" },
  };
  const env = {
    ALPHA_PROXY: {
      async fetch(request) {
        const { query, variables: { ids } } = await request.json();
        gateway.push({ request, query, ids });
        const items = ids.map((id, index) => ({
          id, name: id.toUpperCase(), description: "private metadata",
          trendSummary: { momentumScore: index ? 0 : state.score },
        }));
        const data = { compareTechnologies: { items, missingIds: state.missingIds } };
        return Response.json({ data, errors: state.errors }, { status: state.status });
      },
    },
    SUPABASE_URL: "https://db.example",
    SUPABASE_SECRET_KEY: "db-secret",
    OPENAI_API_KEY: "ai-secret",
  };
  t.mock.method(globalThis, "fetch", async (url, options) => {
    outbound.push({ url: new URL(url), ...options });
    if (new URL(url).hostname === "api.openai.com") {
      return Response.json({ choices: [state.completion] });
    }
    if (state.dbFailure) return new Response("private error", { status: 500 });
    if (options.method === "POST") {
      if (state.writeFailure) return new Response("sensitive", { status: 503 });
      state.rows = [JSON.parse(options.body)];
      return new Response(null, { status: 201 });
    }
    return Response.json(state.rows);
  });

  async function run(ids = ["b", "a"], overrides = {}) {
    const request = new Request(origin + "/api/compare-brief", {
      method: "POST",
      headers: { origin, "Content-Type": "application/json", cookie: "session=private", "cf-access-jwt-assertion": "jwt" },
      body: JSON.stringify({ ids, prompt: "untrusted prompt" }),
      ...overrides,
    });
    const result = await onRequest({ request, env, waitUntil: promise => writes.push(promise) });
    await Promise.all(writes);
    return result;
  }
  return { run, env, gateway, outbound, state };
}

test("rejects malformed, oversized, cross-origin and disabled requests before I/O", async t => {
  const { run, env, gateway, outbound } = setup(t);
  for (const ids of [null, ["a"], ["a", "a"], ["a", "b", "c", "d"], [1, "b"], ["a,b", "c"]]) {
    assert.equal((await run(ids)).status, 400);
  }
  for (const body of ["{", "null", JSON.stringify({ ids: ["a", "b"], extra: "x".repeat(1024) })]) {
    assert.equal((await run(undefined, { body })).status, 400);
  }
  assert.equal((await run(undefined, { method: "GET", body: null })).status, 405);
  assert.equal((await run(undefined, { headers: { origin: "https://other.example" } })).status, 403);
  delete env.OPENAI_API_KEY;
  assert.equal((await run()).status, 503);
  assert.equal(gateway.length + outbound.length, 0);
});

test("only gateway evidence goes to AI, credentials stay on their respective origins", async t => {
  const { run, gateway, outbound, state } = setup(t);
  const response = await run(["c", "a", "b"]);
  assert.equal(response.headers.get("cache-control"), "no-store");
  assert.deepEqual(await response.json(), { brief: state.completion.message.content, cached: false });
  const [{ request, query, ids }] = gateway;
  assert.deepEqual(validate(schema, parse(query)), []);
  assert.deepEqual(ids, ["a", "b", "c"]);
  assert.equal(new URL(request.url).pathname, "/graphql");
  assert.equal(request.headers.get("cf-access-jwt-assertion"), "jwt");
  assert.equal(request.headers.get("cookie"), "session=private");
  const [lookup, ai, write] = outbound;
  assert.equal(lookup.url.searchParams.get("selection"), "eq.a,b,c");
  for (const call of outbound) assert.equal(call.redirect, "manual");
  assert.equal(ai.url.origin, "https://api.openai.com");
  assert.equal(ai.headers.Authorization, "Bearer ai-secret");
  const rows = JSON.parse(JSON.parse(ai.body).messages[1].content);
  assert.deepEqual(rows[0], { name: "A", breakout: null, momentum: 0.12, growth: null, pagerank: null });
  assert.equal(rows[1].momentum, 0);
  assert.doesNotMatch(JSON.stringify(ai), /db-secret/);
  for (const call of [lookup, write]) {
    assert.equal(call.url.origin, "https://db.example");
    assert.equal(call.headers.apikey, "db-secret");
    assert.doesNotMatch(JSON.stringify(call), /ai-secret/);
  }
  assert.match(write.headers.Prefer, /merge-duplicates/);
  assert.doesNotMatch(JSON.stringify(outbound), /private|untrusted prompt|jwt/);
});

test("reversed IDs hit cache after access check, changed scores refresh it", async t => {
  const { run, state, gateway, outbound } = setup(t);
  await run();
  assert.equal((await (await run(["a", "b"])).json()).cached, true);
  assert.equal(gateway.length, 2);
  assert.equal(outbound.length, 4);
  state.score = 0.77;
  assert.equal((await (await run()).json()).cached, false);
  assert.equal(outbound.length, 7);
  state.status = 401;
  assert.equal((await run()).status, 401);
  assert.equal(outbound.length, 7);
});

test("partial, missing or unscored comparisons never trigger generation", async t => {
  const { run, state, outbound } = setup(t);
  state.errors = [{ message: "internal error" }];
  assert.equal((await run()).status, 502);
  state.errors = [];
  state.missingIds = ["a"];
  assert.equal((await run()).status, 422);
  state.missingIds = [];
  state.score = null;
  assert.equal((await run()).status, 422);
  assert.equal(outbound.length, 0);
});

test("database errors and truncated completions do not leak or cache bad results", async t => {
  const { run, state, outbound } = setup(t);
  state.dbFailure = true;
  const response = await run();
  assert.equal(response.status, 502);
  assert.doesNotMatch(await response.text(), /private/);
  assert.equal(outbound.length, 1);
  state.dbFailure = false;
  state.completion.finish_reason = "length";
  assert.equal((await run()).status, 502);
  assert.equal(state.rows.length, 0);
});

test("background write failure preserves the brief and logs no content", async t => {
  const { run, state } = setup(t);
  const warn = t.mock.method(console, "warn", () => {});
  state.writeFailure = true;
  const response = await run();
  assert.equal(response.status, 200);
  assert.equal((await response.json()).brief, state.completion.message.content);
  assert.equal(state.rows.length, 0);
  assert.deepEqual(warn.mock.calls[0].arguments, ["Compare brief cache write failed"]);
});
