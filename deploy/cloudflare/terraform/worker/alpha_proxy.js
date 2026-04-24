// Pass-through proxy from workers.dev to the alpha gateway. Header forwarding is
// load-bearing: the gateway auth path needs Access JWT/cookie headers intact.
export default {
  async fetch(request, env) {
    if (env.GATEWAY?.fetch) {
      return fetchViaVpcService(request, env.GATEWAY);
    }

    return fetchViaTunnelOrigin(request, env.TUNNEL_ORIGIN);
  },
};

function requestInit(request, publicUrl) {
  const headers = new Headers(request.headers);
  headers.set("Host", publicUrl.host);

  const init = {
    method: request.method,
    headers,
    redirect: "manual",
  };

  if (request.method !== "GET" && request.method !== "HEAD") {
    init.body = request.body;
  }

  return init;
}

function fetchViaVpcService(request, gateway) {
  const publicUrl = new URL(request.url);
  const target = new URL(request.url);

  target.protocol = "http:";
  target.hostname = "gateway.techpulse.svc.cluster.local";
  target.port = "8080";

  return gateway.fetch(
    new Request(target.toString(), requestInit(request, publicUrl)),
  );
}

function fetchViaTunnelOrigin(request, tunnelOrigin) {
  if (!tunnelOrigin) {
    return new Response("Gateway binding is not configured", { status: 502 });
  }

  const origin = new URL(tunnelOrigin);
  const publicUrl = new URL(request.url);
  const target = new URL(request.url);

  target.protocol = origin.protocol;
  target.hostname = origin.hostname;
  target.port = origin.port;

  return fetch(new Request(target.toString(), requestInit(request, publicUrl)));
}
