#!/usr/bin/env bash

set -u

script_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
root_dir=$(CDPATH= cd -- "$script_dir/../.." && pwd)
baseline_ref=
candidate_ref=

usage() {
  cat <<'EOF'
Usage: scripts/quality/replay.sh --baseline REF --candidate REF
EOF
}

while test "$#" -gt 0; do
  case "$1" in
    --baseline)
      test "$#" -ge 2 || { usage >&2; exit 2; }
      baseline_ref=$2
      shift 2
      ;;
    --candidate)
      test "$#" -ge 2 || { usage >&2; exit 2; }
      candidate_ref=$2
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

if test -z "$baseline_ref" || test -z "$candidate_ref"; then
  usage >&2
  exit 2
fi

if ! command -v git >/dev/null 2>&1 || ! command -v ruby >/dev/null 2>&1; then
  echo "git and ruby are required for replay" >&2
  exit 2
fi

run_id="replay_$(date -u '+%Y-%m-%dT%H-%M-%SZ')"
report_dir="$root_dir/quality/reports/$run_id"
run_root="$report_dir/runs"
tmp_dir=$(mktemp -d "${TMPDIR:-/tmp}/quality-replay.XXXXXX")
baseline_tree="$tmp_dir/baseline"
candidate_tree="$tmp_dir/candidate"
baseline_status=0
candidate_status=0

cleanup() {
  git -C "$root_dir" worktree remove -f "$baseline_tree" >/dev/null 2>&1 || true
  git -C "$root_dir" worktree remove -f "$candidate_tree" >/dev/null 2>&1 || true
  rm -rf "$tmp_dir"
}
trap cleanup EXIT

mkdir -p "$run_root"
git -C "$root_dir" worktree add --detach "$baseline_tree" "$baseline_ref" >/dev/null || exit $?
git -C "$root_dir" worktree add --detach "$candidate_tree" "$candidate_ref" >/dev/null || exit $?

echo "Replay baseline: $baseline_ref"
bash "$script_dir/run.sh" \
  --repo "$baseline_tree" \
  --registry "$root_dir/quality/registry.yaml" \
  --report-root "$run_root" \
  --run-id baseline \
  --baseline "$baseline_ref" \
  --candidate "$candidate_ref" \
  --tier 0 \
  --tier 1
baseline_status=$?

echo "Replay candidate: $candidate_ref"
bash "$script_dir/run.sh" \
  --repo "$candidate_tree" \
  --registry "$root_dir/quality/registry.yaml" \
  --report-root "$run_root" \
  --run-id candidate \
  --baseline "$baseline_ref" \
  --candidate "$candidate_ref" \
  --tier 0 \
  --tier 1
candidate_status=$?

diff_status=0
ruby -rjson -rtime -e '
  report_dir, run_id, baseline_ref, candidate_ref, baseline_status, candidate_status = ARGV
  baseline_path = File.join(report_dir, "runs", "baseline", "report.json")
  candidate_path = File.join(report_dir, "runs", "candidate", "report.json")
  baseline = File.exist?(baseline_path) ? JSON.parse(File.read(baseline_path)) : {"suites" => []}
  candidate = File.exist?(candidate_path) ? JSON.parse(File.read(candidate_path)) : {"suites" => []}
  order = {"pass" => 0, "warn" => 1, "fail" => 2}
  baseline_by_name = Array(baseline["suites"]).to_h { |suite| [suite["name"], suite] }
  regressions = []
  Array(candidate["suites"]).each do |suite|
    base = baseline_by_name[suite["name"]]
    if base && order.fetch(suite["status"], 2) > order.fetch(base["status"], 2)
      regressions << {
        "suite" => suite["name"],
        "id" => "status-regression",
        "severity" => "high",
        "message" => "status changed from #{base["status"]} to #{suite["status"]}"
      }
    elsif !base && suite["status"] == "fail"
      regressions << {
        "suite" => suite["name"],
        "id" => "candidate-only-failure",
        "severity" => "high",
        "message" => "candidate suite failed and no baseline result was available"
      }
    end
    Array(suite["regressions"]).each { |regression| regressions << regression if suite["status"] == "fail" }
  end
  exit_reasons = []
  exit_reasons << "baseline runner exited #{baseline_status}" unless baseline_status == "0"
  exit_reasons << "candidate runner exited #{candidate_status}" unless candidate_status == "0"
  verdict = regressions.empty? && exit_reasons.empty? ? "promote" : (regressions.empty? ? "manual_review" : "reject")
  reasons = exit_reasons.dup
  reasons << "#{regressions.length} regression(s) detected" unless regressions.empty?
  reasons << "baseline and candidate matched" if reasons.empty?
  report = {
    "schemaVersion" => "quality-run/v1",
    "runId" => run_id,
    "baselineRef" => baseline_ref,
    "candidateRef" => candidate_ref,
    "artifactVersions" => {},
    "suites" => Array(candidate["suites"]),
    "regressions" => regressions,
    "decision" => {"verdict" => verdict, "reasons" => reasons},
    "generatedAt" => Time.now.utc.iso8601
  }
  File.write(File.join(report_dir, "report.json"), JSON.pretty_generate(report))
  File.write(File.join(report_dir, "diff-report.json"), JSON.pretty_generate({
    "schemaVersion" => "quality-replay-diff/v1",
    "runId" => run_id,
    "baselineReport" => baseline_path,
    "candidateReport" => candidate_path,
    "regressions" => regressions,
    "decision" => report["decision"]
  }))
  exit(verdict == "reject" ? 1 : 0)
' "$report_dir" "$run_id" "$baseline_ref" "$candidate_ref" "$baseline_status" "$candidate_status" || diff_status=$?

echo "Wrote $report_dir/report.json"
if test "$candidate_status" -ne 0 || test "$baseline_status" -ne 0 || test "$diff_status" -ne 0; then
  exit 1
fi
