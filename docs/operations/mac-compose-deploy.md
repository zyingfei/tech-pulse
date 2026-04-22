# TechPulse — Local Deploy on macOS (Docker Compose)

> **Status:** Draft
> **Last Updated:** 2026-04-21
> **Related:** [Environments](environments.md) · [Bootstrap Plan](bootstrap-plan.md)

This guide walks you through bringing up the full TechPulse stack (6 infra containers + 7 Spring Boot services) on a macOS workstation using Docker Compose — including the case where the machine cannot reach the public internet directly and must route through an HTTP proxy.

If your Mac has direct internet access, Phases 0, 1, and 3 can be collapsed into a single `make dev`. The rest of the guide details the proxy wiring.

---

## 1. Prerequisites

| What | Why | How |
|---|---|---|
| macOS 13+ on Apple Silicon | Native `aarch64` runs all images without emulation; avoids the qemu-TCG / AVX2 issue described below | — |
| ~20 GB free disk | Colima VM + images + Gradle cache | — |
| Homebrew (`/opt/homebrew/bin/brew`) | Package manager for colima/docker/lima | https://brew.sh |
| (Optional) An outbound HTTP proxy on the LAN that terminates TLS CONNECT to `:443` | Only needed if the Mac itself cannot reach the public internet | Your network / organization |
| (Optional) A SOCKS5 proxy | Only needed for GitHub SSH (port 22) when HTTP CONNECT can't do 22 | Your network / organization |

Throughout this guide we use these placeholders; set them in your shell before copy-pasting commands:

```bash
# Skip these exports entirely if your Mac has direct internet access.
export HTTP_PROXY_URL=http://<your-http-proxy-host>:<port>     # e.g. http://proxy.lan:8888
export SOCKS5_PROXY=<your-socks5-host>:<port>                  # e.g. proxy.lan:1080 (only for git SSH)
```

---

## 2. Install the container toolchain

Four Homebrew formulae are load-bearing. `docker-buildx` is a separate package from `docker-compose` — without it, `docker compose build` falls back to the classic builder, which does not understand the `--mount=type=cache` syntax that our Dockerfile uses for the Gradle cache.

```bash
# If behind a proxy, export HTTPS_PROXY/HTTP_PROXY first
export HOMEBREW_NO_AUTO_UPDATE=1 HOMEBREW_NO_INSTALL_CLEANUP=1
brew install colima docker docker-compose docker-buildx lima jq
```

If Homebrew's `bin` isn't in the PATH for non-interactive shells, add it to `~/.zshenv` (not `~/.zshrc` — the latter is only read by interactive shells):

```bash
grep -q 'opt/homebrew/bin' ~/.zshenv 2>/dev/null || echo 'export PATH="/opt/homebrew/bin:/opt/homebrew/sbin:$PATH"' >> ~/.zshenv
```

**Verify:** `which docker colima lima docker-compose` all resolve under `/opt/homebrew/bin`.

---

## 3. Docker client config

Write `~/.docker/config.json`. **Do not include `"credsStore": "osxkeychain"`** — that helper only ships with Docker Desktop; without Docker Desktop every `docker pull` fails with `docker-credential-osxkeychain: executable file not found`. Since we only pull from public registries, no credsStore is needed.

### 3a. Direct-internet Mac

```bash
mkdir -p ~/.docker
cat > ~/.docker/config.json <<'JSON'
{
  "auths": {},
  "cliPluginsExtraDirs": ["/opt/homebrew/lib/docker/cli-plugins"]
}
JSON
```

### 3b. Behind an HTTP proxy

```bash
mkdir -p ~/.docker
jq -n --arg p "$HTTP_PROXY_URL" '{
  "auths": {},
  "proxies": {
    "default": {
      "httpProxy": $p,
      "httpsProxy": $p,
      "noProxy": "localhost,127.0.0.1,host.docker.internal,192.168.0.0/16,10.0.0.0/8"
    }
  },
  "cliPluginsExtraDirs": ["/opt/homebrew/lib/docker/cli-plugins"]
}' > ~/.docker/config.json
```

This injects `HTTP_PROXY` / `HTTPS_PROXY` build args into every `docker build` (the Dockerfile must declare the matching `ARG`s — tech-pulse's does, see §6).

---

## 4. Create the Colima VM

**Use a named profile and `aarch64 + vz`.** Don't reuse a pre-existing `x86_64` colima profile: qemu TCG emulates x86 without AVX2, and modern Redpanda/Meilisearch exit 132 (SIGILL) at startup. `vz` is macOS Virtualization.Framework — native, fast, stable.

### 4a. Direct-internet Mac

```bash
colima start --profile tech-pulse \
  --arch aarch64 --vm-type vz \
  --cpu 6 --memory 12 --disk 60 \
  --mount-type virtiofs
```

### 4b. Behind an HTTP proxy

The outer shell must have `HTTPS_PROXY` exported — `colima start` spawns `curl` to fetch the Ubuntu cloud-image qcow2 from GitHub, and that curl inherits the caller's environment, not the `--env` flags (which are forwarded into the VM for dockerd).

```bash
export HTTPS_PROXY=$HTTP_PROXY_URL HTTP_PROXY=$HTTP_PROXY_URL
colima start --profile tech-pulse \
  --arch aarch64 --vm-type vz \
  --cpu 6 --memory 12 --disk 60 \
  --mount-type virtiofs \
  --env HTTPS_PROXY=$HTTP_PROXY_URL \
  --env HTTP_PROXY=$HTTP_PROXY_URL \
  --env NO_PROXY=localhost,127.0.0.1,host.docker.internal,192.168.0.0/16,10.0.0.0/8
```

**Verify:** `docker info | grep -E "Architecture|Name|HTTPS Proxy"` shows `aarch64`, `colima-tech-pulse`, and (if applicable) the proxy URL.

---

## 5. (Proxy only) BuildKit proxy drop-in

`colima start --env` configures dockerd's image-pull pipeline (via `/etc/docker/daemon.json` `proxies`) but does **not** put `HTTPS_PROXY` in dockerd's process environment. BuildKit, which runs inside dockerd, reads proxy config from the process env — not from `daemon.json` — so its metadata fetches (e.g. `auth.docker.io`) bypass your proxy and time out.

Add a systemd drop-in inside the VM:

```bash
colima ssh --profile tech-pulse -- sudo tee /etc/systemd/system/docker.service.d/http-proxy.conf <<EOF
[Service]
Environment="HTTP_PROXY=$HTTP_PROXY_URL"
Environment="HTTPS_PROXY=$HTTP_PROXY_URL"
Environment="NO_PROXY=localhost,127.0.0.1,host.docker.internal,192.168.0.0/16,10.0.0.0/8"
EOF

colima ssh --profile tech-pulse -- sudo systemctl daemon-reload
colima ssh --profile tech-pulse -- sudo systemctl restart docker
```

**Verify:** `docker pull hello-world && docker run --rm hello-world` prints the banner. You can also confirm dockerd now carries the env with `colima ssh --profile tech-pulse -- bash -c 'sudo cat /proc/$(pgrep -x dockerd)/environ | tr \\0 \\n | grep PROXY'`.

---

## 6. Dockerfile proxy support (already in the repo)

`deploy/java-service.Dockerfile` declares `ARG HTTP_PROXY / HTTPS_PROXY / NO_PROXY` and `ENV`s them in both stages. On top of that, the `RUN ./gradlew ...` step derives `-Dhttps.proxyHost=...` and `-Dhttps.proxyPort=...` from `$HTTPS_PROXY` and passes them via `GRADLE_OPTS` — because **Java's `java.net.HttpURLConnection` (used by the Gradle wrapper and Maven-central resolver) ignores `HTTPS_PROXY` env vars** and requires JVM system properties.

All of that is a no-op when `HTTPS_PROXY` is empty, so direct-internet builds are unaffected.

If you maintain a fork and want to verify the wiring, these are the lines that matter:

```dockerfile
ARG HTTP_PROXY
ARG HTTPS_PROXY
ARG NO_PROXY
ENV HTTP_PROXY=$HTTP_PROXY HTTPS_PROXY=$HTTPS_PROXY NO_PROXY=$NO_PROXY
ENV http_proxy=$HTTP_PROXY https_proxy=$HTTPS_PROXY no_proxy=$NO_PROXY
```

```dockerfile
RUN --mount=type=cache,target=/root/.gradle,sharing=locked \
    set -eu; \
    if [ -n "${HTTPS_PROXY:-}" ]; then \
      PH=$(printf "%s" "$HTTPS_PROXY" | sed -E "s|^https?://||; s|:.*||; s|/.*||"); \
      PP=$(printf "%s" "$HTTPS_PROXY" | sed -E "s|^https?://||; s|^[^:]*:||; s|/.*||"); \
      export GRADLE_OPTS="${GRADLE_OPTS:-} -Dhttp.proxyHost=$PH -Dhttp.proxyPort=$PP -Dhttps.proxyHost=$PH -Dhttps.proxyPort=$PP -Dhttp.nonProxyHosts=localhost|127.0.0.1"; \
    fi; \
    ./gradlew --no-daemon ${GRADLE_TASK} -x test
```

---

## 7. (Private fork only) Clone via SOCKS5 when SSH port 22 is blocked

An HTTP proxy that only tunnels `:443` via `CONNECT` cannot carry SSH traffic to GitHub (port 22). If that's your situation, route `git@github.com` through a SOCKS5 proxy with `nc`:

```bash
ssh-keygen -t ed25519 -f ~/.ssh/tech_pulse_deploy -N '' -C "tech-pulse-deploy-$(hostname -s)"

# PREPEND to ~/.ssh/config — OCI / corporate overlays Include'd at the top can set
# StrictHostKeyChecking=ask first and SSH is first-match-wins, silently breaking auth.
python3 - <<'PY'
from pathlib import Path
p = Path.home() / '.ssh' / 'config'
stanza = '''Host github-tech-pulse
    HostName github.com
    User git
    IdentityFile ~/.ssh/tech_pulse_deploy
    IdentitiesOnly yes
    ProxyCommand /usr/bin/nc -X 5 -x SOCKS5_HOST:SOCKS5_PORT %h %p
    StrictHostKeyChecking accept-new

'''
import os
stanza = stanza.replace('SOCKS5_HOST:SOCKS5_PORT', os.environ['SOCKS5_PROXY'])
existing = p.read_text() if p.exists() else ''
if 'Host github-tech-pulse' not in existing:
    p.write_text(stanza + existing); p.chmod(0o600)
PY

cat ~/.ssh/tech_pulse_deploy.pub   # Add to the repo's Deploy Keys page
ssh -T git@github-tech-pulse       # Expect: "Hi <user>/tech-pulse! You've successfully authenticated..."
```

Clone as `git clone git@github-tech-pulse:<owner>/tech-pulse.git`.

Public-repo clones can use HTTPS through the HTTP proxy — skip this section entirely.

---

## 8. Bring up the stack

```bash
cp .env.example .env    # No secrets required; port bindings only
make dev                # = docker compose -f deploy/docker-compose.infra.yml up -d  \
                        # + docker compose -f deploy/docker-compose.infra.yml -f deploy/docker-compose.yml up -d --build
```

First run compiles all seven Java services through Gradle; allow ~15–25 minutes behind a proxy, ~5–10 minutes on direct internet. Subsequent builds reuse the BuildKit cache mount for `~/.gradle` and are much faster.

---

## 9. Verify

```bash
# From the Mac, or any host on the LAN
HOST=<mac-ip-or-localhost>
for ep in 8080/actuator/health 8081/actuator/health 8082/actuator/health 8083/actuator/health \
          8084/actuator/health 8085/actuator/health 8086/actuator/health \
          3000/api/health 9090/-/ready 7700/health; do
  port=${ep%%/*}; path=${ep#*/}
  printf ":%s  %s\n" "$port" "$(curl -s -o /dev/null -w '%{http_code}' --max-time 4 http://$HOST:$port/$path)"
done
```

All ten should return `200`.

GraphQL smoke:

```bash
curl -s -H 'Content-Type: application/json' \
  -d '{"query":"{__schema{queryType{name}}}"}' \
  http://$HOST:8080/graphql
# {"data":{"__schema":{"queryType":{"name":"Query"}}}}
```

`make smoke` runs the `scripts/smoke_compose.sh` check against the running stack.

---

## 10. Restart, teardown, and cleanup

```bash
# After a reboot — VM state (daemon, dropins, images, gradle cache) persists
colima start --profile tech-pulse
cd .../tech-pulse && make dev

# Stop containers, keep data
make clean                             # equivalent to compose down -v

# Stop the VM (keeps images); next `colima start` is fast
colima stop --profile tech-pulse

# Nuke everything
colima delete -f --profile tech-pulse
```

---

## 11. Known quirks

- **`grafana`, `meilisearch`, `prometheus` may show `unhealthy` behind a proxy.** Their healthchecks use `wget --spider http://localhost:…`; `wget` honors `HTTP_PROXY` and tries to route localhost through the proxy, which then refuses to `CONNECT` to a private address. Services respond correctly over the exposed port. If the status bothers you, override the healthcheck in a compose override file to unset `HTTP_PROXY` for the command.
- **`docker compose ps` with multiple `-f` files only lists services present in the merged model.** If you `up -d` only one service from the app compose file, pre-existing infra containers keep running but won't appear in `compose ps` for that invocation — use plain `docker ps` for the full picture.
- **A docker daemon restart stops every container** in this stack (none declare `restart: always`). After any `systemctl restart docker` inside the VM, re-run `make dev` to bring everything back.
- **The Gradle cache is a BuildKit cache mount** (`--mount=type=cache,target=/root/.gradle`). It persists across builds on the same VM. Deleting the VM (`colima delete`) wipes it.

---

## 12. Troubleshooting matrix

| Symptom | Likely cause | Fix |
|---|---|---|
| `colima start` fails with `curl … exit status 6` | Outer shell missing `HTTPS_PROXY` | Export before `colima start` (§4b) |
| `docker pull` works, `docker build` fails with `auth.docker.io: i/o timeout` | dockerd proxy drop-in missing | Add the drop-in (§5) and restart docker |
| `./gradlew ...` inside the build fails with `Connection refused` / `UnknownHostException` | Java `HttpURLConnection` needs JVM system props, not env vars | Ensure `GRADLE_OPTS` in the `RUN` step carries `-Dhttps.proxyHost=...`; see §6 |
| `apt-get update` inside the build fails | Build container missing proxy env | Dockerfile missing `ARG HTTP_PROXY / ENV http_proxy=...` — see §6 |
| Redpanda / Meilisearch exit 132 on first start | Running in x86_64 colima VM; qemu TCG has no AVX2 | Recreate colima profile with `--arch aarch64 --vm-type vz` |
| `docker pull` fails with `docker-credential-osxkeychain: executable file not found` | Stale `credsStore` in `~/.docker/config.json` | Remove `credsStore` line (§3) |
| `make dev` fails with `the --mount option requires BuildKit` | `docker-buildx` not installed | `brew install docker-buildx` |
| `ssh -T git@github-tech-pulse` fails with `Host key verification failed` + no prompt | Include'd SSH config sets `StrictHostKeyChecking=ask` first; SSH is first-match-wins | Prepend the `Host github-tech-pulse` stanza to `~/.ssh/config`, don't append (§7) |
