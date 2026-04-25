#!/usr/bin/env bash

set -u

script_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
root_dir=$(CDPATH= cd -- "$script_dir/../.." && pwd)
repo_dir=$root_dir
registry_path=
report_root=
run_id=
baseline_ref=${QUALITY_BASELINE_REF:-}
candidate_ref=${QUALITY_CANDIDATE_REF:-HEAD}
tiers_file=
suites_file=

usage() {
  cat <<'EOF'
Usage: scripts/quality/run.sh (--tier N | --suite NAME) [options]

Options:
  --tier N          Run suites registered at tier N. Can be repeated.
  --suite NAME      Run one registered suite. Can be repeated.
  --run-id ID       Override the generated run id.
  --baseline REF    Baseline ref recorded in the report.
  --candidate REF   Candidate ref recorded in the report.
  --repo DIR        Run suite commands from DIR.
  --registry FILE   Registry YAML path.
  --report-root DIR Directory that receives <runId>/report.json.
EOF
}

cleanup() {
  test -n "${tiers_file:-}" && rm -f "$tiers_file"
  test -n "${suites_file:-}" && rm -f "$suites_file"
}
trap cleanup EXIT

tiers_file=$(mktemp "${TMPDIR:-/tmp}/quality-tiers.XXXXXX")
suites_file=$(mktemp "${TMPDIR:-/tmp}/quality-suites.XXXXXX")

while test "$#" -gt 0; do
  case "$1" in
    --tier)
      test "$#" -ge 2 || { usage >&2; exit 2; }
      printf '%s\n' "$2" >>"$tiers_file"
      shift 2
      ;;
    --suite)
      test "$#" -ge 2 || { usage >&2; exit 2; }
      printf '%s\n' "$2" >>"$suites_file"
      shift 2
      ;;
    --run-id)
      test "$#" -ge 2 || { usage >&2; exit 2; }
      run_id=$2
      shift 2
      ;;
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
    --repo)
      test "$#" -ge 2 || { usage >&2; exit 2; }
      repo_dir=$2
      shift 2
      ;;
    --registry)
      test "$#" -ge 2 || { usage >&2; exit 2; }
      registry_path=$2
      shift 2
      ;;
    --report-root)
      test "$#" -ge 2 || { usage >&2; exit 2; }
      report_root=$2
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

if ! command -v ruby >/dev/null 2>&1; then
  echo "ruby is required for registry parsing and report aggregation" >&2
  exit 2
fi

if test ! -d "$repo_dir"; then
  echo "Repo directory not found: $repo_dir" >&2
  exit 2
fi

if test -z "$registry_path"; then
  registry_path="$repo_dir/quality/registry.yaml"
  test -f "$registry_path" || registry_path="$root_dir/quality/registry.yaml"
fi
if test ! -f "$registry_path"; then
  echo "Registry not found: $registry_path" >&2
  exit 2
fi

if test ! -s "$tiers_file" && test ! -s "$suites_file"; then
  echo "At least one --tier or --suite filter is required" >&2
  usage >&2
  exit 2
fi

if test -z "$run_id"; then
  git_short=$(git -C "$repo_dir" rev-parse --short HEAD 2>/dev/null || printf 'local')
  run_id="$(date -u '+%Y-%m-%dT%H-%M-%SZ')_${git_short}"
fi

test -n "$report_root" || report_root="$root_dir/quality/reports"
run_dir="$report_root/$run_id"
suite_root="$run_dir/suites"
mkdir -p "$suite_root"

selection_json="$run_dir/selected-suites.json"
ruby -ryaml -rjson -e '
  registry_path, tiers_path, suites_path, output_path = ARGV
  registry = YAML.load_file(registry_path)
  unless registry.is_a?(Hash) && registry["schemaVersion"] == "qualityops-registry/v1"
    warn "Invalid registry schemaVersion in #{registry_path}"
    exit 2
  end
  suites = registry["suites"]
  unless suites.is_a?(Hash)
    warn "Registry has no suites map"
    exit 2
  end
  tiers = File.exist?(tiers_path) ? File.read(tiers_path).lines.map(&:strip).reject(&:empty?) : []
  names = File.exist?(suites_path) ? File.read(suites_path).lines.map(&:strip).reject(&:empty?) : []
  requested = names.reject { |name| suites.key?(name) }
  unless requested.empty?
    warn "Missing registry entries: #{requested.join(", ")}"
    exit 2
  end
  selected = []
  suites.each do |name, suite|
    next unless names.include?(name) || tiers.include?(suite["tier"].to_s)
    selected << {
      "name" => name,
      "owner" => suite["owner"],
      "tier" => suite["tier"],
      "command" => suite["command"],
      "artifacts" => Array(suite["artifacts"]),
      "tags" => Array(suite["tags"])
    }
  end
  if selected.empty?
    warn "No suites matched the requested filters"
    exit 2
  end
  File.write(output_path, JSON.pretty_generate(selected))
' "$registry_path" "$tiers_file" "$suites_file" "$selection_json" || exit $?

echo "Quality run: $run_id"
echo "Registry: $registry_path"
echo "Report: $run_dir/report.json"

has_browser_quality_replay() {
  local test_dir="$repo_dir/services/gateway/src/test/java"
  if command -v rg >/dev/null 2>&1; then
    rg -q "class BrowserQualityReplay" "$test_dir" 2>/dev/null
    return $?
  fi

  grep -R -q "class BrowserQualityReplay" "$test_dir" 2>/dev/null
}

selected_tsv="$run_dir/selected-suites.tsv"
ruby -rjson -e '
  JSON.parse(File.read(ARGV[0])).each do |suite|
    puts [suite["name"], suite["tier"], suite["command"], JSON.generate(suite["artifacts"]), suite["owner"]].join("\t")
  end
' "$selection_json" >"$selected_tsv"

failed=0
while IFS="$(printf '\t')" read -r suite_name suite_tier suite_command suite_artifacts suite_owner; do
  suite_dir="$suite_root/$suite_name"
  mkdir -p "$suite_dir"
  stdout_log="$suite_dir/stdout.log"
  stderr_log="$suite_dir/stderr.log"
  result_json="$suite_dir/result.json"

  skip_reason=
  case "$suite_command" in
    *"npm run quality:replay"*)
      skip_reason="suite command delegates to npm run quality:replay, which is the replay orchestrator in this workstream"
      ;;
    *"BrowserQualityReplay"*)
      if ! has_browser_quality_replay; then
        skip_reason="BrowserQualityReplay is registered as a placeholder but is not implemented in this workstream"
      fi
      ;;
  esac

  if test -n "$skip_reason"; then
    echo "WARN $suite_name: $skip_reason"
    : >"$stdout_log"
    printf '%s\n' "$skip_reason" >"$stderr_log"
    ruby -rjson -e '
      output, name, owner, tier, command, reason, stdout_log, stderr_log = ARGV
      suite = {
        "name" => name,
        "owner" => owner,
        "tier" => Integer(tier),
        "command" => command,
        "status" => "warn",
        "metrics" => {"skipped" => true, "exitCode" => 0},
        "regressions" => [{"suite" => name, "id" => "suite-skipped", "severity" => "info", "message" => reason}],
        "artifacts" => [
          {"path" => stdout_log, "kind" => "stdout"},
          {"path" => stderr_log, "kind" => "stderr"}
        ]
      }
      File.write(output, JSON.pretty_generate(suite))
    ' "$result_json" "$suite_name" "$suite_owner" "$suite_tier" "$suite_command" "$skip_reason" "$stdout_log" "$stderr_log"
    continue
  fi

  echo "RUN  $suite_name"
  start_epoch=$(date +%s)
  (
    cd "$repo_dir" || exit 2
    QUALITY_RUN_ID="$run_id" \
      QUALITY_REPORT_DIR="$run_dir" \
      QUALITY_SUITE_NAME="$suite_name" \
      bash -lc "$suite_command"
  ) >"$stdout_log" 2>"$stderr_log"
  exit_code=$?
  end_epoch=$(date +%s)
  duration=$((end_epoch - start_epoch))

  ruby -rjson -rrexml/document -rfileutils -e '
    output, name, owner, tier, command, artifacts_json, exit_code_s, duration_s, stdout_log, stderr_log, repo_dir, suite_dir, start_epoch_s = ARGV
    exit_code = Integer(exit_code_s)
    duration = Integer(duration_s)
    start_epoch = Float(start_epoch_s)
    declared = JSON.parse(artifacts_json)
    filter = command[/--tests\s+["'\'']?\*?([^*"'\'']+)/, 1]
    paths = Dir.glob(File.join(repo_dir, "**", "build", "test-results", "**", "*.xml"))
    paths.select! do |path|
      recent = (File.mtime(path).to_f >= start_epoch - 2) rescue false
      body = File.read(path, mode: "r:BOM|UTF-8") rescue ""
      if filter
        recent && body.include?(filter)
      elsif name.start_with?("gateway")
        recent && path.include?("/services/gateway/")
      else
        recent
      end
    end

    metrics = {"exitCode" => exit_code, "durationSeconds" => duration}
    regressions = []
    artifacts = [
      {"path" => stdout_log, "kind" => "stdout"},
      {"path" => stderr_log, "kind" => "stderr"}
    ]

    if File.exist?(stdout_log)
      stdout = File.read(stdout_log, mode: "r:BOM|UTF-8") rescue ""
      if stdout =~ /Baseline \(config .+?\):\s+(\d+)\/(\d+)\s+=\s+([0-9.]+)%/
        metrics["baselineCorrect"] = Integer($1)
        metrics["baselineTotal"] = Integer($2)
        metrics["baselineAccuracyPct"] = Float($3)
      end
    end

    total_tests = failures = errors = skipped = 0
    total_time = 0.0
    copied_xml = []
    paths.each_with_index do |path, index|
      begin
        doc = REXML::Document.new(File.read(path, mode: "r:BOM|UTF-8"))
      rescue StandardError => e
        regressions << {"suite" => name, "id" => File.basename(path), "severity" => "medium", "message" => "Could not parse JUnit XML: #{e.message}"}
        next
      end
      suites = []
      REXML::XPath.each(doc, "//testsuite") { |node| suites << node }
      suites << doc.root if suites.empty? && doc.root&.name == "testsuite"
      suites.each do |node|
        total_tests += node.attributes["tests"].to_i
        failures += node.attributes["failures"].to_i
        errors += node.attributes["errors"].to_i
        skipped += node.attributes["skipped"].to_i
        total_time += node.attributes["time"].to_f
      end
      REXML::XPath.each(doc, "//testcase[failure or error]") do |tc|
        id = [tc.attributes["classname"], tc.attributes["name"]].compact.join("#")
        detail = REXML::XPath.first(tc, "failure") || REXML::XPath.first(tc, "error")
        message = detail&.attributes&.[]("message") || detail&.text || "JUnit test failed"
        regressions << {"suite" => name, "id" => id.empty? ? File.basename(path) : id, "severity" => "high", "message" => message.to_s.strip[0, 500]}
      end
      copy_name = "#{index + 1}-#{File.basename(path)}"
      copy_path = File.join(suite_dir, copy_name)
      FileUtils.cp(path, copy_path)
      copied_xml << copy_path
      artifacts << {"path" => copy_path, "kind" => "junit"}
    end

    if total_tests.positive?
      metrics["tests"] = total_tests
      metrics["failures"] = failures
      metrics["errors"] = errors
      metrics["skipped"] = skipped
      metrics["testDurationSeconds"] = total_time.round(3)
    end

    declared.each do |artifact|
      next if artifact.to_s.empty?
      target = File.join(File.dirname(File.dirname(suite_dir)), artifact)
      begin
        if File.exist?(target)
          artifacts << {"path" => target, "kind" => "declared"}
        elsif artifact.end_with?(".txt")
          FileUtils.cp(stdout_log, target)
          artifacts << {"path" => target, "kind" => "declared"}
        elsif artifact.end_with?(".xml") && copied_xml.first
          FileUtils.cp(copied_xml.first, target)
          artifacts << {"path" => target, "kind" => "declared"}
        elsif artifact.end_with?(".json")
          # The suite result is the quality-run/v1 adapter artifact for legacy suites.
          File.write(target, JSON.pretty_generate({"suite" => name, "metrics" => metrics, "regressions" => regressions}))
          artifacts << {"path" => target, "kind" => "declared"}
        end
      rescue StandardError => e
        regressions << {"suite" => name, "id" => "artifact:#{artifact}", "severity" => "low", "message" => "Could not write declared artifact: #{e.message}"}
      end
    end

    status = (exit_code != 0 || failures.positive? || errors.positive?) ? "fail" : "pass"
    suite = {
      "name" => name,
      "owner" => owner,
      "tier" => Integer(tier),
      "command" => command,
      "status" => status,
      "metrics" => metrics,
      "regressions" => regressions,
      "artifacts" => artifacts
    }
    File.write(output, JSON.pretty_generate(suite))
  ' "$result_json" "$suite_name" "$suite_owner" "$suite_tier" "$suite_command" "$suite_artifacts" "$exit_code" "$duration" "$stdout_log" "$stderr_log" "$repo_dir" "$suite_dir" "$start_epoch"

  if test "$exit_code" -ne 0; then
    failed=1
    echo "FAIL $suite_name (exit $exit_code)"
  else
    echo "PASS $suite_name"
  fi
done <"$selected_tsv"

report_json="$run_dir/report.json"
ruby -rjson -rtime -e '
  run_dir, run_id, baseline_ref, candidate_ref, output = ARGV
  suites = Dir.glob(File.join(run_dir, "suites", "*", "result.json")).sort.map { |path| JSON.parse(File.read(path)) }
  regressions = suites.flat_map { |suite| Array(suite["regressions"]) }
  failed = suites.select { |suite| suite["status"] == "fail" }
  warned = suites.select { |suite| suite["status"] == "warn" }
  reasons = []
  reasons << "#{failed.length} suite(s) failed" unless failed.empty?
  reasons << "#{warned.length} suite(s) need manual review" unless warned.empty?
  reasons << "all suites passed" if reasons.empty?
  verdict = failed.empty? ? (warned.empty? ? "promote" : "manual_review") : "reject"
  report = {
    "schemaVersion" => "quality-run/v1",
    "runId" => run_id,
    "artifactVersions" => {},
    "suites" => suites,
    "regressions" => regressions,
    "decision" => {"verdict" => verdict, "reasons" => reasons},
    "generatedAt" => Time.now.utc.iso8601
  }
  report["baselineRef"] = baseline_ref unless baseline_ref.empty?
  report["candidateRef"] = candidate_ref unless candidate_ref.empty?
  File.write(output, JSON.pretty_generate(report))

  errors = []
  errors << "schemaVersion must be quality-run/v1" unless report["schemaVersion"] == "quality-run/v1"
  errors << "runId is required" if report["runId"].to_s.empty?
  errors << "suites must be an array" unless report["suites"].is_a?(Array)
  report["suites"].each do |suite|
    errors << "#{suite["name"] || "<unnamed>"} has invalid status" unless %w[pass fail warn].include?(suite["status"])
    %w[name metrics regressions artifacts].each { |key| errors << "#{suite["name"] || "<unnamed>"} missing #{key}" unless suite.key?(key) }
  end
  errors << "decision verdict invalid" unless %w[promote reject manual_review].include?(report.dig("decision", "verdict"))
  unless errors.empty?
    warn "Generated report violates quality-run/v1:"
    errors.each { |error| warn "  - #{error}" }
    exit 3
  end
' "$run_dir" "$run_id" "$baseline_ref" "$candidate_ref" "$report_json" || exit $?

echo "Wrote $report_json"

if test "$failed" -ne 0; then
  exit 1
fi
