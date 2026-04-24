#!/usr/bin/env node
import { readFile } from "node:fs/promises";
import { basename, dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const API_BASE = "https://api.cloudflare.com/client/v4";

const accountId = requiredEnv("CLOUDFLARE_ACCOUNT_ID");
const apiToken = requiredEnv("CLOUDFLARE_API_TOKEN");
const tunnelName = process.env.TUNNEL_NAME || "techpulse-alpha";
const serviceName = process.env.GATEWAY_VPC_SERVICE_NAME || "techpulse-alpha-gateway";
const serviceHostname =
  process.env.GATEWAY_VPC_HOSTNAME || "gateway.techpulse.svc.cluster.local";
const serviceHttpPort = Number(process.env.GATEWAY_VPC_HTTP_PORT || "8080");
const workerScripts = (
  process.env.WORKER_SCRIPT_NAMES ||
  "techpulse-alpha-proxy,techpulse-admin-alpha-proxy"
)
  .split(",")
  .map((name) => name.trim())
  .filter(Boolean);
const compatibilityDate = process.env.WORKER_COMPATIBILITY_DATE || "2026-04-01";
const scriptDir = dirname(fileURLToPath(import.meta.url));
const workerPath = process.env.WORKER_SOURCE
  ? resolve(process.env.WORKER_SOURCE)
  : resolve(scriptDir, "terraform/worker/alpha_proxy.js");
const workerModuleName = basename(workerPath);

const tunnelId = process.env.TUNNEL_ID || (await findTunnelId(tunnelName));
const service = await ensureGatewayService(tunnelId);

for (const scriptName of workerScripts) {
  await uploadWorker(scriptName, service.service_id, tunnelId);
  console.log(`bound ${scriptName} to ${service.name} (${service.service_id})`);
}

async function ensureGatewayService(tunnelId) {
  const existing = await request(
    `/accounts/${accountId}/connectivity/directory/services?type=http&per_page=1000`,
  );
  const match = existing.result.find((service) => service.name === serviceName);
  if (match) {
    return match;
  }

  const body = {
    name: serviceName,
    type: "http",
    host: {
      hostname: serviceHostname,
      resolver_network: { tunnel_id: tunnelId },
    },
    http_port: serviceHttpPort,
  };

  return (
    await request(`/accounts/${accountId}/connectivity/directory/services`, {
      method: "POST",
      body: JSON.stringify(body),
    })
  ).result;
}

async function findTunnelId(name) {
  const tunnels = await request(
    `/accounts/${accountId}/cfd_tunnel?name=${encodeURIComponent(name)}&is_deleted=false&per_page=50`,
  );
  const tunnel = tunnels.result.find((candidate) => candidate.name === name);
  if (!tunnel) {
    throw new Error(`Cloudflare tunnel not found: ${name}`);
  }
  return tunnel.id;
}

async function uploadWorker(scriptName, serviceId, tunnelId) {
  const code = await readFile(workerPath, "utf8");
  const metadata = {
    main_module: workerModuleName,
    compatibility_date: compatibilityDate,
    bindings: [
      {
        name: "GATEWAY",
        type: "vpc_service",
        service_id: serviceId,
      },
      {
        name: "TUNNEL_ORIGIN",
        type: "plain_text",
        text: `https://${tunnelId}.cfargotunnel.com`,
      },
    ],
  };

  const boundary = `----techpulse-${Date.now()}-${Math.random().toString(16).slice(2)}`;
  const body = [
    `--${boundary}`,
    'Content-Disposition: form-data; name="metadata"',
    "Content-Type: application/json",
    "",
    JSON.stringify(metadata),
    `--${boundary}`,
    `Content-Disposition: form-data; name="${workerModuleName}"; filename="${workerModuleName}"`,
    "Content-Type: application/javascript+module",
    "",
    code,
    `--${boundary}--`,
    "",
  ].join("\r\n");

  await request(`/accounts/${accountId}/workers/scripts/${scriptName}`, {
    method: "PUT",
    headers: { "Content-Type": `multipart/form-data; boundary=${boundary}` },
    body,
  });
}

async function request(path, init = {}) {
  const response = await fetch(`${API_BASE}${path}`, {
    ...init,
    headers: {
      Authorization: `Bearer ${apiToken}`,
      "Content-Type": "application/json",
      ...(init.headers || {}),
    },
  });
  const payload = await response.json().catch(() => ({}));
  if (!response.ok || payload.success === false) {
    const details = payload.errors?.map((error) => error.message).join("; ");
    throw new Error(`Cloudflare API ${response.status} ${path}: ${details || response.statusText}`);
  }
  return payload;
}

function requiredEnv(name) {
  const value = process.env[name];
  if (!value) {
    throw new Error(`Missing required environment variable: ${name}`);
  }
  return value;
}
