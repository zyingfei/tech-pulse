#!/usr/bin/env bash

set -euo pipefail

script_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
root_dir=$(CDPATH= cd -- "$script_dir/../.." && pwd)
run_id=${QUALITY_RUN_ID:-}
baseline_url=
candidate_url=
report_root=${QUALITY_REPORT_ROOT:-"$root_dir/quality/reports"}
fixture_glob=

usage() {
  cat <<'EOF'
Usage: scripts/quality/alpha_compare.sh --baseline URL --candidate URL [--run-id ID] [--fixture-glob GLOB]

POST browser capture fixtures to baseline and candidate URLs, diff normalized
responses, and emit quality/reports/<runId>/alpha-compare.json.
EOF
}

while test "$#" -gt 0; do
  case "$1" in
    --baseline)
      test "$#" -ge 2 || { usage >&2; exit 2; }
      baseline_url=$2
      shift 2
      ;;
    --candidate)
      test "$#" -ge 2 || { usage >&2; exit 2; }
      candidate_url=$2
      shift 2
      ;;
    --run-id)
      test "$#" -ge 2 || { usage >&2; exit 2; }
      run_id=$2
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

if test -z "$baseline_url" || test -z "$candidate_url"; then
  usage >&2
  exit 2
fi

if test -z "$run_id"; then
  git_short=$(git -C "$root_dir" rev-parse --short HEAD 2>/dev/null || printf 'local')
  run_id="alpha-compare_$(date -u '+%Y-%m-%dT%H-%M-%SZ')_${git_short}"
fi

if test -n "${QUALITY_REPORT_DIR:-}"; then
  run_dir=$QUALITY_REPORT_DIR
else
  run_dir="$report_root/$run_id"
fi
mkdir -p "$run_dir"
output="$run_dir/alpha-compare.json"

ruby -rjson -rnet/http -ruri -rdigest -rsecurerandom -rtime -e '
  root, run_id, baseline_url, candidate_url, fixture_glob, output = ARGV
  grafana_base_url = ENV.fetch("QUALITY_GRAFANA_BASE_URL", "https://grafana.example")

  VOLATILE_KEYS = %w[requestId generatedAt trace traceId trace_id traceparent spanId].freeze

  def clean(value)
    case value
    when Hash
      value.each_with_object({}) do |(key, child), memo|
        next if VOLATILE_KEYS.include?(key.to_s)
        memo[key] = clean(child)
      end
    when Array
      value.map { |child| clean(child) }
    else
      value
    end
  end

  def diff_paths(left, right, prefix = "")
    return [] if left == right
    if left.is_a?(Hash) && right.is_a?(Hash)
      (left.keys | right.keys).flat_map { |key| diff_paths(left[key], right[key], "#{prefix}/#{key}") }
    elsif left.is_a?(Array) && right.is_a?(Array)
      max = [left.length, right.length].max
      (0...max).flat_map { |idx| diff_paths(left[idx], right[idx], "#{prefix}/#{idx}") }
    else
      [prefix.empty? ? "/" : prefix]
    end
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
    headings = Array(snap["headingTexts"]).map { |text| {"level" => 2, "text" => text.to_s} } if headings.empty?
    links = Array(snap["links"])
    links = Array(snap["linkTexts"]).map { |text| {"href" => "#{url}##{text.to_s.downcase.gsub(/[^a-z0-9]+/, "-")}", "text" => text.to_s} } if links.empty?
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

  def post_fixture(base_url, request_body, fixture_id, run_id)
    endpoint = URI.join(base_url.end_with?("/") ? base_url : "#{base_url}/", "api/browser/annotate-page")
    trace_id = SecureRandom.hex(16)
    span_id = SecureRandom.hex(8)
    traceparent = "00-#{trace_id}-#{span_id}-01"
    started = Process.clock_gettime(Process::CLOCK_MONOTONIC)
    http = Net::HTTP.new(endpoint.host, endpoint.port)
    http.use_ssl = endpoint.scheme == "https"
    http.open_timeout = Integer(ENV.fetch("QUALITY_ALPHA_OPEN_TIMEOUT", "10"))
    http.read_timeout = Integer(ENV.fetch("QUALITY_ALPHA_READ_TIMEOUT", "30"))
    request = Net::HTTP::Post.new(endpoint)
    request["Content-Type"] = "application/json"
    request["Accept"] = "application/json"
    request["traceparent"] = traceparent
    response = http.request(request, JSON.generate(request_body.merge("sessionId" => "quality-alpha-#{run_id}", "tabSessionId" => fixture_id)))
    body = JSON.parse(response.body) rescue {"_raw" => response.body.to_s[0, 500]}
    latency_ms = ((Process.clock_gettime(Process::CLOCK_MONOTONIC) - started) * 1000.0).round(1)
    {
      "httpStatus" => response.code.to_i,
      "latencyMs" => latency_ms,
      "traceId" => response["traceparent"].to_s[/[0-9a-f]{32}/] || response["x-trace-id"] || deep_fetch_trace(body) || trace_id,
      "traceparent" => traceparent,
      "body" => body,
      "normalized" => clean(body)
    }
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

  rows = []
  regressions = []
  fixture_paths.each do |path|
    fixture = JSON.parse(File.read(path))
    fixture_id = fixture["id"] || File.basename(File.dirname(path))
    request_body = {
      "snapshot" => snapshot_from_fixture(path, fixture),
      "visitorId" => "quality-alpha"
    }
    baseline = post_fixture(baseline_url, request_body, fixture_id, run_id)
    candidate = post_fixture(candidate_url, request_body, fixture_id, run_id)
    paths = diff_paths(baseline["normalized"], candidate["normalized"])
    healthy = baseline["httpStatus"].between?(200, 299) && candidate["httpStatus"].between?(200, 299)
    equal = healthy && baseline["httpStatus"] == candidate["httpStatus"] && paths.empty?
    baseline_public = baseline.reject { |key, _value| ["body", "normalized"].include?(key) }
    candidate_public = candidate.reject { |key, _value| ["body", "normalized"].include?(key) }
    row = {
      "fixture" => fixture_id,
      "path" => path.sub("#{root}/", ""),
      "status" => equal ? "pass" : "fail",
      "baseline" => baseline_public,
      "candidate" => candidate_public,
      "responseEqual" => equal,
      "diffPaths" => paths.first(50),
      "baselineHash" => Digest::SHA256.hexdigest(JSON.generate(baseline["normalized"])),
      "candidateHash" => Digest::SHA256.hexdigest(JSON.generate(candidate["normalized"]))
    }
    rows << row
    unless equal
      message = if !healthy
        "baseline HTTP #{baseline["httpStatus"]}, candidate HTTP #{candidate["httpStatus"]}"
      elsif paths.empty?
        "candidate differs from baseline status"
      else
        "candidate differs from baseline at #{paths.first(5).join(", ")}"
      end
      regressions << {
        "suite" => "alpha_baseline_vs_candidate",
        "id" => fixture_id,
        "severity" => candidate["httpStatus"] >= 500 ? "high" : "medium",
        "message" => message,
        "baselineTraceId" => baseline["traceId"],
        "candidateTraceId" => candidate["traceId"],
        "traceId" => candidate["traceId"],
        "grafanaExplore" => "#{grafana_base_url}/explore?left={\"datasource\":\"tempo\",\"queries\":[{\"query\":\"#{candidate["traceId"]}\",\"queryType\":\"traceql\"}]}"
      }
    end
  rescue StandardError => e
    regressions << {
      "suite" => "alpha_baseline_vs_candidate",
      "id" => fixture_id || path,
      "severity" => "high",
      "message" => e.message
    }
    rows << {"fixture" => fixture_id || File.basename(path), "path" => path.sub("#{root}/", ""), "status" => "fail", "diffPaths" => ["/"], "error" => e.message}
  end

  baseline_p95 = percentile(rows.map { |row| row.dig("baseline", "latencyMs") }, 0.95)
  candidate_p95 = percentile(rows.map { |row| row.dig("candidate", "latencyMs") }, 0.95)
  latency_delta = baseline_p95 && candidate_p95 ? (candidate_p95 - baseline_p95).round(1) : nil
  failed = rows.count { |row| row["status"] == "fail" }
  suite = {
    "name" => "alpha_baseline_vs_candidate",
    "owner" => "qualityops",
    "tier" => 5,
    "command" => "scripts/quality/alpha_compare.sh --baseline #{baseline_url} --candidate #{candidate_url}",
    "status" => failed.zero? ? "pass" : "fail",
    "metrics" => {
      "fixtures" => rows.length,
      "failedFixtures" => failed,
      "baselineLatencyP95Ms" => baseline_p95,
      "candidateLatencyP95Ms" => candidate_p95,
      "latencyP95DeltaMs" => latency_delta,
      "results" => rows
    },
    "regressions" => regressions,
    "artifacts" => [{"path" => output, "kind" => "quality-run"}]
  }
  report = {
    "schemaVersion" => "quality-run/v1",
    "runId" => run_id,
    "baselineRef" => baseline_url,
    "candidateRef" => candidate_url,
    "artifactVersions" => {},
    "suites" => [suite],
    "regressions" => regressions,
    "decision" => {
      "verdict" => failed.zero? ? "promote" : "reject",
      "reasons" => failed.zero? ? ["candidate matched baseline"] : ["#{failed} fixture(s) differed from baseline"]
    },
    "generatedAt" => Time.now.utc.iso8601
  }
  File.write(output, JSON.pretty_generate(report))
  puts "Wrote #{output}"
  exit(failed.zero? ? 0 : 1)
' "$root_dir" "$run_id" "$baseline_url" "$candidate_url" "$fixture_glob" "$output"
