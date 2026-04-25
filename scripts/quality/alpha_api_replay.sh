#!/usr/bin/env bash

set -euo pipefail

script_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
root_dir=$(CDPATH= cd -- "$script_dir/../.." && pwd)
run_id=${QUALITY_RUN_ID:-}
base_url=${QUALITY_ALPHA_URL:-}
report_root=${QUALITY_REPORT_ROOT:-"$root_dir/quality/reports"}
fixture_glob=

usage() {
  cat <<'EOF'
Usage: scripts/quality/alpha_api_replay.sh [--run-id ID] [--url URL] [--fixture-glob GLOB]

POST browser capture fixtures to the alpha Workers proxy and emit
quality/reports/<runId>/alpha-api-replay.json in quality-run/v1 shape.
EOF
}

while test "$#" -gt 0; do
  case "$1" in
    --run-id)
      test "$#" -ge 2 || { usage >&2; exit 2; }
      run_id=$2
      shift 2
      ;;
    --url)
      test "$#" -ge 2 || { usage >&2; exit 2; }
      base_url=$2
      shift 2
      ;;
    --fixture-glob)
      test "$#" -ge 2 || { usage >&2; exit 2; }
      fixture_glob=$2
      shift 2
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "Unknown argument: $1" >&2
      usage >&2
      exit 2
      ;;
  esac
done

if test -z "$run_id"; then
  git_short=$(git -C "$root_dir" rev-parse --short HEAD 2>/dev/null || printf 'local')
  run_id="alpha-api_$(date -u '+%Y-%m-%dT%H-%M-%SZ')_${git_short}"
fi

if test -z "$base_url" && test -f "$root_dir/techpulse-browser-companion/.env.alpha"; then
  base_url=$(
    sed -n 's/^WXT_PUBLIC_TECHPULSE_ALPHA_HOST_BASE=//p; s/^WXT_PUBLIC_TECHPULSE_BACKEND_BASE=//p' \
      "$root_dir/techpulse-browser-companion/.env.alpha" | sed -n '1p'
  )
fi
test -n "$base_url" || base_url="https://techpulse-alpha-proxy.zyingfei.workers.dev"

if test -n "${QUALITY_REPORT_DIR:-}"; then
  run_dir=$QUALITY_REPORT_DIR
else
  run_dir="$report_root/$run_id"
fi
mkdir -p "$run_dir"
output="$run_dir/alpha-api-replay.json"

ruby -rjson -ruri -rdigest -rsecurerandom -rtime -rtempfile -ropen3 -e '
  root, run_id, base_url, fixture_glob, output = ARGV

  def deep_fetch_trace(value)
    case value
    when Hash
      value.each do |key, child|
        return child.to_s if key.to_s.match?(/\A(traceId|trace_id|trace)\z/i) && child.to_s.match?(/\A[0-9a-f]{32}\z/i)
        found = deep_fetch_trace(child)
        return found if found
      end
    when Array
      value.each do |child|
        found = deep_fetch_trace(child)
        return found if found
      end
    end
    nil
  end

  def domain_for(url)
    URI(url).host || "unknown.local"
  rescue URI::InvalidURIError
    "unknown.local"
  end

  def snapshot_from_fixture(path, fixture)
    if File.basename(path) == "snapshot.json"
      body = fixture.key?("snapshot") ? fixture["snapshot"] : fixture
      return body if body.is_a?(Hash) && body["title"]
    end

    input = fixture.fetch("input", {})
    snap = input["snapshot"] || fixture["snapshot"] || {}
    url = snap["url"] || fixture["url"] || "https://quality.local/#{fixture["id"] || File.basename(path, ".json")}"
    headings = Array(snap["headings"])
    if headings.empty?
      headings = Array(snap["headingTexts"]).map { |text| {"level" => 2, "text" => text.to_s} }
    end
    links = Array(snap["links"])
    if links.empty?
      links = Array(snap["linkTexts"]).map { |text| {"href" => "#{url}##{text.to_s.downcase.gsub(/[^a-z0-9]+/, "-")}", "text" => text.to_s} }
    end
    visible = snap["visibleText"] || snap["visibleTextSample"] || Array(snap["headingTexts"]).join("\n")
    {
      "url" => url,
      "canonicalUrl" => snap["canonicalUrl"] || url,
      "domain" => snap["domain"] || domain_for(url),
      "title" => snap["title"] || fixture["id"].to_s,
      "visibleText" => visible.to_s,
      "headings" => headings,
      "links" => links,
      "selectedText" => snap["selectedText"] || "",
      "contentHash" => snap["contentHash"] || Digest::SHA256.hexdigest([url, visible].join("\n"))[0, 16],
      "extractionMeta" => snap["extractionMeta"] || {
        "visibleTextLength" => visible.to_s.length,
        "selectedTextLength" => 0,
        "headingsCollected" => headings.length,
        "linksCollected" => links.length,
        "visibleTextTruncated" => false,
        "selectedTextTruncated" => false,
        "headingsTruncated" => false,
        "linksTruncated" => false
      }
    }
  end

  def response_labels(response)
    labels = []
    Array(response["pageEntities"]).each { |item| labels << item["label"] << item["canonicalName"] << item["id"] }
    Array(response["recommendations"]).each { |item| labels << item["canonicalName"] << item["entityId"] }
    Array(response["alternatives"]).each { |item| labels << item["title"] << item["id"] }
    Array(response["bridgeSuggestions"]).each { |item| labels << item["title"] << item["id"] }
    Array(response["searchLinks"]).each { |item| labels << item["title"] << item["id"] }
    labels.compact.map(&:to_s)
  end

  def percentile(values, pct)
    values = values.compact.sort
    return nil if values.empty?
    values[[((values.length - 1) * pct).ceil, values.length - 1].min]
  end

  fixture_paths =
    if fixture_glob.to_s.empty?
      Dir.glob(File.join(root, "quality/fixtures/browser-capture/**/snapshot.json")) +
        Dir.glob(File.join(root, "quality/fixtures/browser-capture/**/*.json")).reject { |path| File.basename(path) == "snapshot.json" }
    else
      Dir.glob(File.join(root, fixture_glob))
    end
  fixture_paths = fixture_paths.uniq.sort
  abort "No browser capture fixtures found" if fixture_paths.empty?

  endpoint = URI.join(base_url.end_with?("/") ? base_url : "#{base_url}/", "api/browser/annotate-page")
  results = []
  regressions = []

  fixture_paths.each do |path|
    fixture = JSON.parse(File.read(path))
    fixture_id = fixture["id"] || File.basename(File.dirname(path))
    trace_id = SecureRandom.hex(16)
    span_id = SecureRandom.hex(8)
    traceparent = "00-#{trace_id}-#{span_id}-01"
    request_body = {
      "snapshot" => snapshot_from_fixture(path, fixture),
      "visitorId" => "quality-alpha",
      "sessionId" => "quality-alpha-#{run_id}",
      "tabSessionId" => fixture_id
    }

    # Use curl instead of Ruby Net::HTTP. The latter hangs with
    # "execution expired" on HTTPS POSTs to the Workers proxy in some
    # environments (TLS handshake / keep-alive quirk), even though
    # curl returns 200 in ~1s against the same endpoint. curl is
    # battle-tested for Cloudflare edge + cheap to shell out.
    started = Process.clock_gettime(Process::CLOCK_MONOTONIC)
    open_timeout = Integer(ENV.fetch("QUALITY_ALPHA_OPEN_TIMEOUT", "10"))
    read_timeout = Integer(ENV.fetch("QUALITY_ALPHA_READ_TIMEOUT", "30"))
    body_json = JSON.generate(request_body)
    header_tmp = Tempfile.new("alpha-replay-hdr")
    body_tmp = Tempfile.new("alpha-replay-body")
    begin
      curl_args = [
        "curl", "-sS",
        "--connect-timeout", open_timeout.to_s,
        "--max-time", (open_timeout + read_timeout).to_s,
        "-X", "POST",
        "-H", "Content-Type: application/json",
        "-H", "Accept: application/json",
        "-H", "traceparent: #{traceparent}",
        "-D", header_tmp.path,
        "-o", body_tmp.path,
        "-w", "%{http_code}",
        "--data-binary", "@-",
        endpoint.to_s
      ]
      status_code_str, _stderr, curl_status = Open3.capture3(*curl_args, stdin_data: body_json)
      latency_ms = ((Process.clock_gettime(Process::CLOCK_MONOTONIC) - started) * 1000.0).round(1)
      unless curl_status.success?
        raise "curl exit #{curl_status.exitstatus}: #{_stderr.strip}"
      end
      http_code = status_code_str.strip.to_i
      response_body_raw = File.read(body_tmp.path)
      response_headers_raw = File.read(header_tmp.path)
    ensure
      header_tmp.close!
      body_tmp.close!
    end

    body = JSON.parse(response_body_raw) rescue {"_raw" => response_body_raw.to_s[0, 500]}
    header_traceparent = response_headers_raw[/(?i)^traceparent:\s*(\S+)/, 1]
    header_x_trace = response_headers_raw[/(?i)^x-trace-id:\s*(\S+)/, 1]
    echoed_trace = (header_traceparent && header_traceparent[/[0-9a-f]{32}/]) || header_x_trace || deep_fetch_trace(body) || trace_id
    labels = response_labels(body)
    expect = fixture["expect"] || {}
    expected = Array(expect["expectedAnchors"])
    forbidden = Array(expect["forbiddenAnchors"])
    expected_hits = expected.select { |anchor| labels.any? { |label| label.downcase.include?(anchor.to_s.downcase) } }
    forbidden_hits = forbidden.select { |anchor| labels.any? { |label| label.downcase.include?(anchor.to_s.downcase) } }
    min_recall = expect.fetch("minExpectedAnchorRecall", 0).to_f
    recall = expected.empty? ? 1.0 : expected_hits.length.to_f / expected.length
    max_forbidden = expect.fetch("maxForbiddenAnchors", 0).to_i

    failures = []
    failures << "HTTP #{http_code}" unless http_code.between?(200, 299)
    failures << "expected anchor recall #{recall.round(2)} < #{min_recall}" if recall < min_recall
    failures << "forbidden anchors present: #{forbidden_hits.join(", ")}" if forbidden_hits.length > max_forbidden
    failures << "headStatus=#{body["headStatus"]}" if body["headStatus"].to_s == "error"

    result = {
      "fixture" => fixture_id,
      "path" => path.sub("#{root}/", ""),
      "status" => failures.empty? ? "pass" : "fail",
      "httpStatus" => http_code,
      "latencyMs" => latency_ms,
      "traceId" => echoed_trace,
      "traceparent" => traceparent,
      "headStatus" => body["headStatus"],
      "expectedAnchorRecall" => recall.round(3),
      "forbiddenAnchorCount" => forbidden_hits.length,
      "responseHash" => Digest::SHA256.hexdigest(JSON.generate(body)),
      "failures" => failures
    }
    results << result
    failures.each do |message|
      regressions << {
        "suite" => "alpha_api_replay",
        "id" => fixture_id,
        "severity" => "high",
        "message" => message,
        "traceId" => echoed_trace,
        "grafanaExplore" => "https://grafana.zyingfei.com/explore?left={\"datasource\":\"tempo\",\"queries\":[{\"query\":\"#{echoed_trace}\",\"queryType\":\"traceql\"}]}"
      }
    end
  rescue StandardError => e
    # Preserve whatever diagnostics were captured before the raise.
    # (http_code, latency_ms, header_traceparent may be nil if we
    # blew up before the curl call completed.)
    recorded_http = defined?(http_code) ? http_code : nil
    recorded_latency = defined?(latency_ms) ? latency_ms : nil
    recorded_trace = (defined?(echoed_trace) && echoed_trace) || trace_id
    regressions << {
      "suite" => "alpha_api_replay",
      "id" => fixture_id || path,
      "severity" => "high",
      "message" => e.message,
      "httpStatus" => recorded_http,
      "latencyMs" => recorded_latency,
      "traceId" => recorded_trace
    }
    results << {
      "fixture" => fixture_id || File.basename(path),
      "path" => path.sub("#{root}/", ""),
      "status" => "fail",
      "httpStatus" => recorded_http,
      "latencyMs" => recorded_latency,
      "traceId" => recorded_trace,
      "failures" => [e.message]
    }
  end

  latencies = results.map { |result| result["latencyMs"] }
  failed = results.count { |result| result["status"] == "fail" }
  suite = {
    "name" => "alpha_api_replay",
    "owner" => "gateway",
    "tier" => 3,
    "command" => "scripts/quality/alpha_api_replay.sh",
    "status" => failed.zero? ? "pass" : "fail",
    "metrics" => {
      "fixtures" => results.length,
      "failedFixtures" => failed,
      "latencyP95Ms" => percentile(latencies, 0.95),
      "results" => results
    },
    "regressions" => regressions,
    "artifacts" => [{"path" => output, "kind" => "quality-run"}]
  }
  report = {
    "schemaVersion" => "quality-run/v1",
    "runId" => run_id,
    "baselineRef" => ENV.fetch("QUALITY_BASELINE_REF", "alpha"),
    "candidateRef" => ENV.fetch("QUALITY_CANDIDATE_REF", "HEAD"),
    "artifactVersions" => {},
    "suites" => [suite],
    "regressions" => regressions,
    "decision" => {
      "verdict" => failed.zero? ? "promote" : "reject",
      "reasons" => failed.zero? ? ["alpha API replay passed"] : ["#{failed} alpha fixture(s) failed"]
    },
    "generatedAt" => Time.now.utc.iso8601
  }
  File.write(output, JSON.pretty_generate(report))
  puts "Wrote #{output}"
  exit(failed.zero? ? 0 : 1)
' "$root_dir" "$run_id" "$base_url" "$fixture_glob" "$output"
