import { proxyToAlpha } from "../_proxy.js";

export function onRequest(context) {
  return proxyToAlpha(context);
}
