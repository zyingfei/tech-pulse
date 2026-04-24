// Pass-through proxy from workers.dev to the tunnel. Header forwarding is
// load-bearing: the gateway auth path needs Access JWT/cookie headers intact.
export default {
  async fetch(request, env, ctx) {
    const origin = new URL(env.TUNNEL_ORIGIN);
    const target = new URL(request.url);

    target.protocol = origin.protocol;
    target.hostname = origin.hostname;
    target.port = origin.port;

    const headers = new Headers(request.headers);
    headers.set("Host", new URL(request.url).host);

    const init = {
      method: request.method,
      headers,
      redirect: "manual",
    };

    if (request.method !== "GET" && request.method !== "HEAD") {
      init.body = request.body;
    }

    return fetch(new Request(target.toString(), init));
  },
};
