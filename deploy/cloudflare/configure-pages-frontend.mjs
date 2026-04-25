#!/usr/bin/env node

const API_BASE = "https://api.cloudflare.com/client/v4";

const accountId = requiredEnv("CLOUDFLARE_ACCOUNT_ID");
const apiToken = requiredEnv("CLOUDFLARE_API_TOKEN");
const projectName = process.env.PAGES_PROJECT_NAME || "techpulse-alpha";
const projectDomain = process.env.PAGES_DOMAIN || `${projectName}.pages.dev`;
const workerServiceName = process.env.ALPHA_WORKER_SCRIPT_NAME || "techpulse-alpha-proxy";
const alphaProxyOrigin = process.env.ALPHA_PROXY_ORIGIN || "https://alpha.techpulse.example";
const accessAppName = process.env.PAGES_ACCESS_APP_NAME || "TechPulse alpha frontend";
const productionBranch = process.env.PAGES_PRODUCTION_BRANCH || "main";
const allowedEmails = requiredEnv("ALPHA_ALLOWED_EMAILS")
  .split(",")
  .map((email) => email.trim())
  .filter(Boolean);

if (allowedEmails.length === 0) {
  throw new Error("ALPHA_ALLOWED_EMAILS must contain at least one email address");
}

await ensurePagesProject();
const accessApp = await ensureAccessApplication();

console.log(`Pages project ready: https://${projectDomain}`);
console.log(`Pages Function service binding: ALPHA_PROXY -> ${workerServiceName}`);
console.log(`Access application ready: ${accessApp.name} (${accessApp.id})`);
console.log("Add the Pages app aud to the alpha cloudflare-access audiences secret:");
console.log(`  ${accessApp.aud}`);

async function ensurePagesProject() {
  const existing = await request(`/accounts/${accountId}/pages/projects/${projectName}`, {
    tolerate404: true,
  });

  if (existing.status === 404) {
    await request(`/accounts/${accountId}/pages/projects`, {
      method: "POST",
      body: JSON.stringify({
        name: projectName,
        production_branch: productionBranch,
        build_config: {
          root_dir: "frontend",
          build_command: "npm ci && npm run build",
          destination_dir: "dist",
          build_caching: true,
        },
        deployment_configs: deploymentConfigs(),
      }),
    });
    return;
  }

  await request(`/accounts/${accountId}/pages/projects/${projectName}`, {
    method: "PATCH",
    body: JSON.stringify({
      production_branch: productionBranch,
      build_config: {
        root_dir: "frontend",
        build_command: "npm ci && npm run build",
        destination_dir: "dist",
        build_caching: true,
      },
      deployment_configs: deploymentConfigs(),
    }),
  });
}

async function ensureAccessApplication() {
  const apps = await request(`/accounts/${accountId}/access/apps?per_page=100`);
  const existing = apps.result.find((app) => app.domain === projectDomain || app.name === accessAppName);
  if (existing) {
    return existing;
  }

  const created = await request(`/accounts/${accountId}/access/apps`, {
    method: "POST",
    body: JSON.stringify({
      name: accessAppName,
      domain: projectDomain,
      type: "self_hosted",
      session_duration: "8h",
      auto_redirect_to_identity: false,
      app_launcher_visible: true,
      policies: [
        {
          name: "Alpha testers",
          decision: "allow",
          include: allowedEmails.map((email) => ({ email: { email } })),
        },
      ],
    }),
  });

  return created.result;
}

function deploymentConfigs() {
  const config = {
    compatibility_date: "2026-04-01",
    env_vars: {
      VITE_GRAPHQL_ENDPOINT: {
        type: "plain_text",
        value: "/graphql",
      },
      VITE_ENABLE_MOCK_FALLBACK: {
        type: "plain_text",
        value: "false",
      },
      ALPHA_PROXY_ORIGIN: {
        type: "plain_text",
        value: alphaProxyOrigin,
      },
    },
    services: {
      ALPHA_PROXY: {
        service: workerServiceName,
      },
    },
  };

  return {
    preview: config,
    production: config,
  };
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
  if (init.tolerate404 && response.status === 404) {
    return { status: 404, result: null };
  }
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
