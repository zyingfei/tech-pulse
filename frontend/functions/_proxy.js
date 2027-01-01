const HOP_BY_HOP_HEADERS = new Set([
  "connection",
  "keep-alive",
  "proxy-authenticate",
  "proxy-authorization",
  "te",
  "trailer",
  "transfer-encoding",
  "upgrade",
]);

export async function proxyToAlpha({ request, env }) {
  if (!env.ALPHA_PROXY?.fetch) {
    return json(
      {
        error: "ALPHA_PROXY service binding is not configured",
      },
      502,
    );
  }

  const upstreamOrigin = new URL(env.ALPHA_PROXY_ORIGIN || "https://alpha.techpulse.example");
  const incomingUrl = new URL(request.url);
  const targetUrl = new URL(`${incomingUrl.pathname}${incomingUrl.search}`, upstreamOrigin);
  const headers = forwardedHeaders(request.headers, incomingUrl, upstreamOrigin);
  const init = {
    method: request.method,
    headers,
    redirect: "manual",
  };

  if (request.method !== "GET" && request.method !== "HEAD") {
    init.body = request.body;
    init.duplex = "half"; // Required for streamed request bodies in Node Fetch.
  }

  return env.ALPHA_PROXY.fetch(new Request(targetUrl.toString(), init));
}

function forwardedHeaders(sourceHeaders, incomingUrl, upstreamOrigin) {
  const headers = new Headers();
  for (const [name, value] of sourceHeaders.entries()) {
    if (!HOP_BY_HOP_HEADERS.has(name.toLowerCase())) {
      headers.set(name, value);
    }
  }

  headers.set("Host", upstreamOrigin.host);
  headers.set("X-Forwarded-Host", incomingUrl.host);
  headers.set("X-Forwarded-Proto", incomingUrl.protocol.replace(":", ""));
  headers.set("X-TechPulse-Frontend-Origin", incomingUrl.origin);

  return headers;
}

function json(payload, status) {
  return new Response(JSON.stringify(payload), {
    status,
    headers: {
      "content-type": "application/json; charset=utf-8",
      "cache-control": "no-store",
    },
  });
}
