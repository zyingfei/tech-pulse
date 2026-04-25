#!/usr/bin/env bash

set -euo pipefail

script_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
root_dir=$(CDPATH= cd -- "$script_dir/../.." && pwd)
run_id=${QUALITY_RUN_ID:-}
report_path=
report_root=${QUALITY_REPORT_ROOT:-"$root_dir/quality/reports"}

usage() {
  cat <<'EOF'
Usage: scripts/quality/alpha_report.sh [--run-id ID | --report PATH]

Render a PR-ready Alpha Promotion markdown summary from alpha-compare or
alpha-api-replay quality-run/v1 output.
EOF
}

while test "$#" -gt 0; do
  case "$1" in
    --run-id)
      test "$#" -ge 2 || { usage >&2; exit 2; }
      run_id=$2
      shift 2
      ;;
    --report)
      test "$#" -ge 2 || { usage >&2; exit 2; }
      report_path=$2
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

if test -z "$report_path"; then
  if test -n "${QUALITY_REPORT_DIR:-}"; then
    for candidate in "$QUALITY_REPORT_DIR/alpha-compare.json" "$QUALITY_REPORT_DIR/alpha-api-replay.json" "$QUALITY_REPORT_DIR/report.json"; do
      if test -f "$candidate"; then
        report_path=$candidate
        break
      fi
    done
  fi
fi

if test -z "$report_path"; then
  if test -n "$run_id"; then
    for candidate in "$report_root/$run_id/alpha-compare.json" "$report_root/$run_id/alpha-api-replay.json" "$report_root/$run_id/report.json"; do
      if test -f "$candidate"; then
        report_path=$candidate
        break
      fi
    done
  else
    report_path=$(find "$report_root" -mindepth 2 -maxdepth 2 \( -name alpha-compare.json -o -name alpha-api-replay.json \) -print 2>/dev/null | xargs ls -t 2>/dev/null | sed -n '1p')
  fi
fi

if test -z "$report_path" || test ! -f "$report_path"; then
  echo "Alpha quality report not found" >&2
  exit 2
fi

ruby -rjson -e '
  path = ARGV.fetch(0)
  GRAFANA_BASE_URL = ENV.fetch("QUALITY_GRAFANA_BASE_URL", "https://grafana.example")
  report = JSON.parse(File.read(path))

  def fmt_ms(value)
    value.nil? ? "-" : "#{value} ms"
  end

  def trace_link(trace_id)
    return "-" if trace_id.to_s.empty?
    "[`#{trace_id}`](#{GRAFANA_BASE_URL}/explore?left={\"datasource\":\"tempo\",\"queries\":[{\"query\":\"#{trace_id}\",\"queryType\":\"traceql\"}]})"
  end

  suites = Array(report["suites"])
  rows = suites.flat_map { |suite| Array(suite.dig("metrics", "results")).map { |result| [suite, result] } }
  regressions = Array(report["regressions"])
  verdict = report.dig("decision", "verdict") == "promote" ? "promote" : "reject"
  baseline_p95 = suites.map { |suite| suite.dig("metrics", "baselineLatencyP95Ms") }.compact.first
  candidate_p95 = suites.map { |suite| suite.dig("metrics", "candidateLatencyP95Ms") }.compact.first
  delta = suites.map { |suite| suite.dig("metrics", "latencyP95DeltaMs") }.compact.first
  alpha_p95 = suites.map { |suite| suite.dig("metrics", "latencyP95Ms") }.compact.first

  lines = []
  lines << "## Alpha Promotion Report"
  lines << ""
  lines << "- Run: `#{report["runId"]}`"
  lines << "- Verdict: `#{verdict}`"
  lines << "- Reasons: #{Array(report.dig("decision", "reasons")).join("; ")}"
  if baseline_p95 || candidate_p95 || delta
    lines << "- Latency p95: baseline #{fmt_ms(baseline_p95)}, candidate #{fmt_ms(candidate_p95)}, delta #{fmt_ms(delta)}"
  elsif alpha_p95
    lines << "- Latency p95: candidate #{fmt_ms(alpha_p95)}"
  end
  lines << ""
  lines << "| Fixture | Baseline | Candidate | p95/latency | Trace IDs | Result |"
  lines << "|---|---:|---:|---:|---|---|"
  rows.each do |_suite, result|
    baseline = result["baseline"] || {}
    candidate = result["candidate"] || {}
    baseline_status = baseline["httpStatus"] || "-"
    candidate_status = candidate["httpStatus"] || result["httpStatus"] || "-"
    latency = if baseline["latencyMs"] || candidate["latencyMs"]
      "B #{fmt_ms(baseline["latencyMs"])} / C #{fmt_ms(candidate["latencyMs"])}"
    else
      fmt_ms(result["latencyMs"])
    end
    traces = [baseline["traceId"], candidate["traceId"], result["traceId"]].compact.uniq.map { |trace| trace_link(trace) }.join("<br>")
    details = Array(result["failures"]).join("; ")
    details = Array(result["diffPaths"]).first(5).join(", ") if details.empty? && result["diffPaths"]
    status = result["status"] || (result["responseEqual"] ? "pass" : "fail")
    lines << "| `#{result["fixture"]}` | #{baseline_status} | #{candidate_status} | #{latency} | #{traces.empty? ? "-" : traces} | `#{status}`#{details.empty? ? "" : " #{details}"} |"
  end
  unless regressions.empty?
    lines << ""
    lines << "### Regression Callouts"
    regressions.first(20).each do |regression|
      trace = regression["traceId"] || regression["candidateTraceId"]
      suffix = trace.to_s.empty? ? "" : " trace #{trace_link(trace)}"
      lines << "- `#{regression["id"]}`: #{regression["message"]}#{suffix}"
    end
    lines << "- ... #{regressions.length - 20} more" if regressions.length > 20
  end
  markdown = lines.join("\n") + "\n"
  output = File.join(File.dirname(path), "alpha-summary.md")
  File.write(output, markdown)
  print markdown
' "$report_path"
