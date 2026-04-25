#!/usr/bin/env bash
# End-to-end tracing smoke against TechPulse alpha.
#
# Closes the "[ ] Post-deploy smoke … confirm traces land in Grafana
# Tempo" item from PR #102 (observability foundation).
#
# Pipeline under test:
#   gateway (Java + OTel javaagent)  → otel-collector:4318 (HTTP/protobuf)
#                                     → tempo:4317 (OTLP gRPC)
#                                     → Tempo storage
#                                     → Grafana Tempo datasource
#
# What this script does:
#   1. Sanity-checks gateway + grafana reachability on alpha's NodePorts.
#   2. Verifies the Tempo datasource is registered in Grafana (common
#      drift: provisioning file ships, Grafana pod starts before the
#      ConfigMap mount is current, the datasource silently never loads).
#      Offers a reload hint if missing.
#   3. Mints a W3C trace-context (traceparent) and hits
#      `/api/browser/annotate-page` with a minimal well-formed snapshot.
#      The gateway's manual spans fire: annotate, infer_entities,
#      fetch_related, fetch_recommendations, assemble_response.
#   4. Waits for the OTel batch exporter to flush so the spans reach
#      Tempo via the collector.
#   5. Searches Tempo for the minted traceID AND any recent
#      service.name=gateway span. Reports which side is broken when
#      nothing lands.
#
# Prereqs: curl, jq, openssl. No kubectl / no SSH.
#
# Environment:
#   ALPHA_HOST       k3s node host/IP (required)
#   GATEWAY_PORT     default 30080 (NodePort for gateway)
#   GRAFANA_PORT     default 30091 (NodePort for grafana)
#   GRAFANA_USER     default admin
#   GRAFANA_PASS     default admin
#   WAIT_SECONDS     default 15 (flush window; bump if CI is slow)
#   VERBOSE          default unset; set to 1 to dump raw JSON
#
# Exit codes:
#   0 — all expected spans found and named correctly
#   1 — prereq missing / endpoint unreachable
#   2 — trace request failed or returned non-2xx
#   3 — Tempo datasource missing; run the reload hint and retry
#   4 — trace not found AND search returned zero gateway spans in the
#       last 10 minutes → agent→collector→tempo pipeline is broken
#   5 — trace found but expected span names are missing → real gateway
#       regression (spans emitted under unexpected names)
#
# Usage:
#   scripts/tracing-smoke.sh
#   VERBOSE=1 scripts/tracing-smoke.sh
#   WAIT_SECONDS=30 scripts/tracing-smoke.sh    # slow alpha

set -euo pipefail

if [[ -z "${ALPHA_HOST:-}" ]]; then
    echo "error: ALPHA_HOST is required (for example, ALPHA_HOST=<ALPHA_NODE_IP>)" >&2
    exit 1
fi
GATEWAY_PORT="${GATEWAY_PORT:-30080}"
GRAFANA_PORT="${GRAFANA_PORT:-30091}"
GRAFANA_USER="${GRAFANA_USER:-admin}"
GRAFANA_PASS="${GRAFANA_PASS:-admin}"
WAIT_SECONDS="${WAIT_SECONDS:-15}"

GATEWAY_URL="http://${ALPHA_HOST}:${GATEWAY_PORT}"
GRAFANA_URL="http://${ALPHA_HOST}:${GRAFANA_PORT}"
GRAFANA_AUTH=(-u "${GRAFANA_USER}:${GRAFANA_PASS}")
TEMPO_PROXY="${GRAFANA_URL}/api/datasources/proxy/uid/tempo"

for cmd in curl jq openssl; do
    if ! command -v "$cmd" >/dev/null 2>&1; then
        echo "error: missing prereq: $cmd" >&2
        exit 1
    fi
done

echo "[smoke] gateway   = ${GATEWAY_URL}"
echo "[smoke] grafana   = ${GRAFANA_URL}"

# --- Step 1: reachability --------------------------------------------------

if ! curl -fsS --max-time 5 "${GATEWAY_URL}/actuator/health" \
        | jq -e '.status == "UP"' >/dev/null; then
    echo "error: gateway unreachable or not UP at ${GATEWAY_URL}" >&2
    exit 1
fi
echo "[smoke] gateway healthy"

if ! curl -fsS --max-time 5 "${GRAFANA_URL}/api/health" \
        | jq -e '.database == "ok"' >/dev/null; then
    echo "error: grafana unreachable at ${GRAFANA_URL}" >&2
    exit 1
fi
echo "[smoke] grafana healthy"

# --- Step 2: verify Tempo datasource is registered -------------------------

TEMPO_TYPE="$(curl -sS "${GRAFANA_AUTH[@]}" \
    "${GRAFANA_URL}/api/datasources/name/Tempo" 2>/dev/null \
    | jq -r '.type // empty')"

if [[ "${TEMPO_TYPE}" != "tempo" ]]; then
    cat >&2 <<EOM
error: Tempo datasource not registered in Grafana.
hint:  The provisioning ConfigMap ships with Tempo defined, but the
       Grafana pod may have started before the mount was current. Force
       a provisioning reload without touching infra:
         curl -u ${GRAFANA_USER}:${GRAFANA_PASS} -X POST \\
           ${GRAFANA_URL}/api/admin/provisioning/datasources/reload
       Re-run this script after.
EOM
    exit 3
fi
echo "[smoke] Tempo datasource registered"

# --- Step 3: mint traceparent + hit annotate-page --------------------------

TRACE_ID="$(openssl rand -hex 16)"
PARENT_SPAN="$(openssl rand -hex 8)"
TRACEPARENT="00-${TRACE_ID}-${PARENT_SPAN}-01"

echo "[smoke] minted traceparent: ${TRACEPARENT}"

REQUEST_BODY=$(cat <<'JSON'
{
  "snapshot": {
    "url": "https://github.com/kubernetes/kubernetes",
    "canonicalUrl": "https://github.com/kubernetes/kubernetes",
    "domain": "github.com",
    "title": "kubernetes/kubernetes — Production-Grade Container Orchestration",
    "visibleText": "Kubernetes is an open source system for automating deployment, scaling, and management of containerized applications. Written in Go, it is commonly paired with Docker, Prometheus, and Grafana in cloud-native stacks like AWS EKS and Google Cloud.",
    "headings": [{"level": 1, "text": "Kubernetes"}],
    "links": [{"href": "https://kubernetes.io", "text": "kubernetes.io"}],
    "selectedText": "",
    "contentHash": "smoke-tracing-probe",
    "extractionMeta": {
      "visibleTextLength": 260,
      "selectedTextLength": 0,
      "headingsCollected": 1,
      "linksCollected": 1,
      "visibleTextTruncated": false,
      "selectedTextTruncated": false,
      "headingsTruncated": false,
      "linksTruncated": false
    }
  },
  "visitorId": "tracing-smoke-visitor",
  "sessionId": "tracing-smoke-session",
  "tabSessionId": "tracing-smoke-tab"
}
JSON
)

HTTP_CODE=$(curl -o /tmp/tracing-smoke-response.json -w '%{http_code}' \
    -sS --max-time 15 \
    -H 'Content-Type: application/json' \
    -H "traceparent: ${TRACEPARENT}" \
    -X POST \
    --data "${REQUEST_BODY}" \
    "${GATEWAY_URL}/api/browser/annotate-page")

if [[ "${HTTP_CODE}" != "200" ]]; then
    echo "error: annotate-page returned HTTP ${HTTP_CODE}" >&2
    echo "--- response body ---" >&2
    cat /tmp/tracing-smoke-response.json >&2 2>/dev/null || true
    echo >&2
    exit 2
fi
echo "[smoke] annotate-page 200 — spans should be batched to collector"

# --- Step 4: wait for flush ------------------------------------------------

echo "[smoke] waiting ${WAIT_SECONDS}s for OTel batch flush → Tempo"
sleep "${WAIT_SECONDS}"

# --- Step 5a: fetch trace by ID via Tempo /api/traces ---------------------

TRACE_JSON="$(curl -sS --max-time 10 "${GRAFANA_AUTH[@]}" \
    -H 'Accept: application/json' \
    "${TEMPO_PROXY}/api/traces/${TRACE_ID}" 2>/dev/null || echo '{}')"

SPAN_NAMES=$(echo "${TRACE_JSON}" \
    | jq -r '[.batches[]?.scopeSpans[]?.spans[]?.name] | unique | .[]' \
        2>/dev/null || true)

# --- Step 5b: fallback — search the last 10 min for ANY gateway spans ----

NOW_S=$(date +%s)
START_S=$((NOW_S - 600))

SEARCH_JSON="$(curl -sS --max-time 10 "${GRAFANA_AUTH[@]}" \
    -G "${TEMPO_PROXY}/api/search" \
    --data-urlencode "tags=service.name=gateway" \
    --data-urlencode "limit=5" \
    --data-urlencode "start=${START_S}" \
    --data-urlencode "end=${NOW_S}" 2>/dev/null || echo '{}')"

SEARCH_TRACE_COUNT=$(jq -r '(.traces // []) | length' <<<"${SEARCH_JSON}" 2>/dev/null || echo 0)

# --- Step 6: report --------------------------------------------------------

MINTED_SPAN_COUNT=0
if [[ -n "${SPAN_NAMES}" ]]; then
    MINTED_SPAN_COUNT=$(grep -c '^' <<<"${SPAN_NAMES}")
fi

echo
echo "=== smoke results ==="
echo "traceId                   : ${TRACE_ID}"
echo "spans in minted trace     : ${MINTED_SPAN_COUNT}"
echo "gateway traces (10 min)   : ${SEARCH_TRACE_COUNT}"

if [[ "${VERBOSE:-0}" == "1" ]]; then
    echo "--- raw trace JSON ---"
    echo "${TRACE_JSON}" | jq .
    echo "--- raw search JSON ---"
    echo "${SEARCH_JSON}" | jq .
fi

if [[ -z "${SPAN_NAMES}" && "${SEARCH_TRACE_COUNT}" == "0" ]]; then
    cat <<EOM

status                    : FAIL — no spans reached Tempo.

Pipeline state:
  ✓ Gateway responds (annotate-page returned 200)
  ✓ Grafana healthy
  ✓ Tempo datasource queryable (API returned, just empty)
  ✗ NO gateway-tagged spans in Tempo for the last 10 minutes

Likely failure points (in order of probability):
  1. OTel Java agent did not attach to the gateway pod.
     Verify with:
       ssh root@${ALPHA_HOST} kubectl -n techpulse logs deploy/gateway \\
         | grep -iE 'javaagent|opentelemetry' | head -5
     Expect startup line like "OpenTelemetry Javaagent X.Y.Z".
     If absent: /app/opentelemetry-javaagent.jar may be missing from
     the image (Dockerfile download), or JAVA_TOOL_OPTIONS isn't being
     applied (envFrom wiring).
  2. otel-collector can't reach tempo:4317.
     Verify with:
       ssh root@${ALPHA_HOST} kubectl -n techpulse logs deploy/otel-collector \\
         --tail=50 | grep -iE 'tempo|error'
  3. Sampler suppressing spans. Config has sampler=parentbased(1.0) so
     this is unlikely, but worth checking OTEL_TRACES_SAMPLER_ARG.

Explore in Grafana:
  ${GRAFANA_URL}/explore?left={"datasource":"tempo","queries":[{"query":"${TRACE_ID}","queryType":"traceql"}]}
EOM
    exit 4
fi

# --- Step 7: we have spans — assert span names ----------------------------

if [[ -z "${SPAN_NAMES}" ]]; then
    cat <<EOM

status                    : FAIL — trace ID not found, but ${SEARCH_TRACE_COUNT} other
                            gateway traces exist.

This usually means trace-context propagation is broken: the agent is
emitting spans but ignoring the incoming traceparent header, so our
minted traceID can't be matched. Check the propagator config:
  OTEL_PROPAGATORS="tracecontext,baggage"  (should be set; verify in pod env)

Explore any recent gateway trace in Grafana:
  ${GRAFANA_URL}/explore?left={"datasource":"tempo","queries":[{"query":"{resource.service.name=\"gateway\"}","queryType":"traceql"}]}
EOM
    exit 4
fi

EXPECTED_SPANS=(
    "techpulse.browser.annotate"
    "techpulse.browser.annotate.infer_entities"
    "techpulse.browser.annotate.fetch_related"
    "techpulse.browser.annotate.fetch_recommendations"
    "techpulse.browser.annotate.assemble_response"
)

echo
echo "observed span names:"
echo "${SPAN_NAMES}" | sed 's/^/  - /'

MISSING=()
for span in "${EXPECTED_SPANS[@]}"; do
    if ! grep -Fqx "${span}" <<<"${SPAN_NAMES}"; then
        MISSING+=("${span}")
    fi
done

if (( ${#MISSING[@]} > 0 )); then
    echo
    echo "status                    : FAIL — missing expected manual spans:"
    for span in "${MISSING[@]}"; do
        echo "  ✗ ${span}"
    done
    echo
    echo "explore: ${GRAFANA_URL}/explore?left={\"datasource\":\"tempo\",\"queries\":[{\"query\":\"${TRACE_ID}\",\"queryType\":\"traceql\"}]}"
    exit 5
fi

echo
echo "status                    : PASS — all expected gateway spans present"
echo
echo "explore: ${GRAFANA_URL}/explore?left={\"datasource\":\"tempo\",\"queries\":[{\"query\":\"${TRACE_ID}\",\"queryType\":\"traceql\"}]}"
echo "graph  : ${GRAFANA_URL}/d/service-graph"
