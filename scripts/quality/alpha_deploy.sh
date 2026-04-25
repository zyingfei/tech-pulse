#!/usr/bin/env bash

set -euo pipefail

script_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
root_dir=$(CDPATH= cd -- "$script_dir/../.." && pwd)
run_id=
auto=false
dry_run=${QUALITY_ALPHA_DEPLOY_DRY_RUN:-0}
pipeline_stages=${QUALITY_ALPHA_PIPELINE_STAGES:-ingest,resolve,load,index}
report_root=${QUALITY_REPORT_ROOT:-"$root_dir/quality/reports"}

usage() {
  cat <<'EOF'
Usage: scripts/quality/alpha_deploy.sh --auto --run-id ID [--dry-run]

Detect changed files with git diff --name-only origin/main...HEAD, choose the
narrowest alpha promotion route, dispatch non-local-integration.yml when a
backend/data deploy is needed, and write alpha-deploy.json.
EOF
}

while test "$#" -gt 0; do
  case "$1" in
    --auto)
      auto=true
      shift
      ;;
    --run-id)
      test "$#" -ge 2 || { usage >&2; exit 2; }
      run_id=$2
      shift 2
      ;;
    --pipeline-stages)
      test "$#" -ge 2 || { usage >&2; exit 2; }
      pipeline_stages=$2
      shift 2
      ;;
    --dry-run)
      dry_run=1
      shift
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

if test "$auto" != true || test -z "$run_id"; then
  usage >&2
  exit 2
fi

if ! git -C "$root_dir" rev-parse --verify origin/main >/dev/null 2>&1; then
  echo "origin/main is required for alpha change routing" >&2
  exit 2
fi

if test -n "${QUALITY_REPORT_DIR:-}"; then
  run_dir=$QUALITY_REPORT_DIR
else
  run_dir="$report_root/$run_id"
fi
mkdir -p "$run_dir"
changed_file="$run_dir/alpha-changed-files.txt"
git -C "$root_dir" diff --name-only origin/main...HEAD >"$changed_file"

route=$(
  ruby -e '
    files = File.read(ARGV.fetch(0)).lines.map(&:strip).reject(&:empty?)
    extension = files.any? { |f| f.start_with?("techpulse-browser-companion/") }
    gateway = files.any? { |f| f.start_with?("services/gateway/") }
    catalog = files.any? { |f| f.start_with?("data/seeds/") || f == "pipeline/src/load_postgres.py" }
    pipeline = files.any? { |f| f.start_with?("pipeline/src/") }
    pipeline_other = files.any? { |f| f.start_with?("pipeline/src/") && f != "pipeline/src/load_postgres.py" }
    if files.empty?
      puts "no_alpha_impact"
    elsif files.all? { |f| f.start_with?("techpulse-browser-companion/") }
      puts "extension_only"
    elsif files.all? { |f| f.start_with?("services/gateway/") }
      puts "gateway_only"
    elsif catalog && !extension && !gateway && !pipeline_other
      puts "catalog_data"
    elsif pipeline && !extension && !gateway && !catalog
      puts "pipeline_scoped"
    elsif !extension && !gateway && !catalog && !pipeline
      puts "no_alpha_impact"
    else
      puts "mixed_alpha"
    end
  ' "$changed_file"
)

declare -a commands=()
declare -a workflow_fields=()
dispatch_needed=false

case "$route" in
  extension_only)
    commands+=("scripts/quality/run.sh --run-id '$run_id' --suite companion_alpha_package --suite alpha_browser_e2e")
    workflow_fields=(deploy=false run_pipeline=false run_smoke=false run_e2e=true frontend_only=true)
    ;;
  gateway_only)
    dispatch_needed=true
    workflow_fields=(deploy=true run_pipeline=false run_smoke=true run_e2e=true frontend_only=false)
    commands+=("scripts/quality/alpha_api_replay.sh --run-id '$run_id'")
    ;;
  catalog_data)
    dispatch_needed=true
    workflow_fields=(deploy=true run_pipeline=true corpus_profile=homelab_full run_smoke=true run_e2e=true pipeline_force=false pipeline_stages=load,index run_training=false frontend_only=false)
    commands+=("scripts/quality/run.sh --run-id '$run_id' --suite catalog_gates --suite index_gates")
    commands+=("scripts/quality/alpha_api_replay.sh --run-id '$run_id'")
    ;;
  pipeline_scoped)
    dispatch_needed=true
    workflow_fields=(deploy=true run_pipeline=true corpus_profile=homelab_full run_smoke=true run_e2e=true pipeline_force=false "pipeline_stages=$pipeline_stages" run_training=false frontend_only=false)
    commands+=("scripts/quality/alpha_api_replay.sh --run-id '$run_id'")
    ;;
  mixed_alpha)
    dispatch_needed=true
    workflow_fields=(deploy=true run_pipeline=true corpus_profile=homelab_full run_smoke=true run_e2e=true pipeline_force=false pipeline_stages=ingest,resolve,load,index run_training=false frontend_only=false)
    commands+=("scripts/quality/alpha_api_replay.sh --run-id '$run_id'")
    ;;
  no_alpha_impact)
    workflow_fields=(deploy=false run_pipeline=false run_smoke=false run_e2e=false frontend_only=false)
    ;;
esac

workflow_run_url=
workflow_database_id=
workflow_status=skipped
deploy_failed=0
if test "$dispatch_needed" = true; then
  if test "$dry_run" = "1"; then
    workflow_status=dry_run
  else
    if ! command -v gh >/dev/null 2>&1; then
      echo "gh is required to dispatch non-local-integration.yml" >&2
      exit 2
    fi
    gh_args=(workflow run non-local-integration.yml --ref "$(git -C "$root_dir" branch --show-current)")
    for field in "${workflow_fields[@]}"; do
      gh_args+=(-f "$field")
    done
    gh "${gh_args[@]}"
    workflow_status=dispatched
    workflow_run_url=$(gh run list --workflow non-local-integration.yml --branch "$(git -C "$root_dir" branch --show-current)" --limit 1 --json url --jq '.[0].url' 2>/dev/null || true)
    workflow_database_id=$(gh run list --workflow non-local-integration.yml --branch "$(git -C "$root_dir" branch --show-current)" --limit 1 --json databaseId --jq '.[0].databaseId' 2>/dev/null || true)
    if test "${QUALITY_ALPHA_DEPLOY_WAIT:-1}" != "0" && test -n "$workflow_database_id"; then
      if gh run watch "$workflow_database_id" --exit-status; then
        workflow_status=completed
      else
        workflow_status=failed
        deploy_failed=1
      fi
    fi
  fi
fi

if test "$dry_run" != "1" && test "$deploy_failed" -eq 0; then
  for command in "${commands[@]}"; do
    (cd "$root_dir" && bash -lc "$command")
  done
fi

output="$run_dir/alpha-deploy.json"
workflow_fields_env=$(printf '%s\n' "${workflow_fields[@]}")
commands_env=$(printf '%s\n' "${commands[@]}")
WORKFLOW_FIELDS="$workflow_fields_env" ALPHA_COMMANDS="$commands_env" ruby -rjson -rdigest -rtime -rshellwords -e '
  root, run_id, route, changed_file, workflow_status, workflow_url, output, dry_run = ARGV
  fields = ENV.fetch("WORKFLOW_FIELDS", "").split("\n").reject(&:empty?)
  commands = ENV.fetch("ALPHA_COMMANDS", "").split("\n").reject(&:empty?)
  changed = File.read(changed_file).lines.map(&:strip).reject(&:empty?)

  def sha(path)
    full = File.expand_path(path)
    File.file?(full) ? Digest::SHA256.file(full).hexdigest : nil
  end

  def capture(cmd)
    out = IO.popen(cmd, err: File::NULL, &:read).to_s.strip
    out.empty? ? nil : out
  rescue StandardError
    nil
  end

  artifact_versions = {
    "gitHead" => capture(["git", "-C", root, "rev-parse", "HEAD"]),
    "gitBranch" => capture(["git", "-C", root, "branch", "--show-current"]),
    "gatewayImage" => capture(["docker", "image", "inspect", "techpulse/gateway:test-env", "--format", "{{index .RepoDigests 0}}"]),
    "gatewaySourceHash" => capture(["bash", "-lc", "cd #{root.shellescape} && git ls-files -- services/gateway deploy/java-service.Dockerfile gradle/libs.versions.toml build.gradle.kts settings.gradle.kts | sort | xargs shasum -a 256 | shasum -a 256 | cut -c1-12"]),
    "extensionBuild" => sha(File.join(root, "techpulse-browser-companion/package-lock.json")),
    "alphaEnv" => sha(File.join(root, "techpulse-browser-companion/.env.alpha")),
    "registry" => sha(File.join(root, "quality/registry.yaml"))
  }.compact

  warnings = []
  warnings << "candidate-only gateway overlay is not represented by non-local-integration.yml yet; dispatched the existing single-deployment path" if route == "gateway_only"
  warnings << "dry run: no workflow or local suite commands were executed" if dry_run == "1"

  report = {
    "schemaVersion" => "alpha-deploy/v1",
    "runId" => run_id,
    "route" => route,
    "changedFiles" => changed,
    "workflow" => {
      "name" => "non-local-integration.yml",
      "status" => workflow_status,
      "url" => workflow_url.empty? ? nil : workflow_url,
      "inputs" => fields.map { |field| key, value = field.split("=", 2); [key, value] }.to_h
    },
    "localCommands" => commands,
    "artifactVersions" => artifact_versions,
    "warnings" => warnings,
    "generatedAt" => Time.now.utc.iso8601
  }
  File.write(output, JSON.pretty_generate(report))
  puts "Wrote #{output}"
' "$root_dir" "$run_id" "$route" "$changed_file" "$workflow_status" "$workflow_run_url" "$output" "$dry_run"

if test "$deploy_failed" -ne 0; then
  exit 1
fi
