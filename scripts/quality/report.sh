#!/usr/bin/env bash

set -u

script_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
root_dir=$(CDPATH= cd -- "$script_dir/../.." && pwd)
run_id=
report_path=

usage() {
  cat <<'EOF'
Usage: scripts/quality/report.sh [--run-id ID | --report PATH]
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
  if test -n "$run_id"; then
    report_path="$root_dir/quality/reports/$run_id/report.json"
  else
    report_path=$(find "$root_dir/quality/reports" -mindepth 2 -maxdepth 2 -name report.json -print 2>/dev/null | xargs ls -t 2>/dev/null | sed -n '1p')
  fi
fi

if test -z "$report_path" || test ! -f "$report_path"; then
  echo "Quality report not found" >&2
  exit 2
fi

ruby -rjson -e '
  path = ARGV.fetch(0)
  report = JSON.parse(File.read(path))
  lines = []
  lines << "## QualityOps Report"
  lines << ""
  lines << "- Run: `#{report["runId"]}`"
  lines << "- Verdict: `#{report.dig("decision", "verdict")}`"
  refs = [report["baselineRef"], report["candidateRef"]].compact
  lines << "- Refs: `#{refs.join(" -> ")}`" unless refs.empty?
  lines << "- Reasons: #{Array(report.dig("decision", "reasons")).join("; ")}"
  lines << ""
  lines << "| Suite | Tier | Status | Key metrics |"
  lines << "|---|---:|---|---|"
  Array(report["suites"]).each do |suite|
    metrics = suite.fetch("metrics", {})
    keys = %w[tests failures errors skipped baselineAccuracyPct exitCode durationSeconds]
    summary = keys.select { |key| metrics.key?(key) }.map { |key| "#{key}=#{metrics[key]}" }.join(", ")
    lines << "| `#{suite["name"]}` | #{suite["tier"] || ""} | `#{suite["status"]}` | #{summary.empty? ? "-" : summary} |"
  end
  regressions = Array(report["regressions"])
  unless regressions.empty?
    lines << ""
    lines << "### Regressions"
    regressions.first(20).each do |regression|
      if regression.is_a?(Hash)
        lines << "- `#{regression["suite"]}` `#{regression["id"]}`: #{regression["message"]}"
      else
        lines << "- #{regression}"
      end
    end
    lines << "- ... #{regressions.length - 20} more" if regressions.length > 20
  end
  markdown = lines.join("\n") + "\n"
  summary_path = File.join(File.dirname(path), "summary.md")
  File.write(summary_path, markdown)
  print markdown
' "$report_path"
