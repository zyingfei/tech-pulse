#!/usr/bin/env bash

set -u

script_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
root_dir=$(CDPATH= cd -- "$script_dir/../.." && pwd)
fixture_root="$root_dir/quality/fixtures"
output_dir=${QUALITY_REPORT_DIR:-"$root_dir/quality/reports/fixture-validation"}
output="$output_dir/fixture-validation.json"

mkdir -p "$output_dir"

if ! command -v ruby >/dev/null 2>&1; then
  echo "ruby is required for fixture validation" >&2
  exit 2
fi

ruby -rjson -rtime -e '
  fixture_root, output = ARGV
  paths = Dir.exist?(fixture_root) ? Dir.glob(File.join(fixture_root, "**", "*.json")).sort : []
  errors = []
  validated = []

  paths.each do |path|
    begin
      doc = JSON.parse(File.read(path))
    rescue StandardError => e
      errors << {"path" => path, "message" => "invalid JSON: #{e.message}"}
      next
    end

    kind = doc["kind"]
    unless %w[browser_capture gateway_linking ui_e2e].include?(kind)
      errors << {"path" => path, "message" => "unsupported fixture kind #{kind.inspect}"}
      next
    end

    %w[id kind url labels input expect].each do |key|
      errors << {"path" => path, "message" => "missing #{key}"} unless doc.key?(key)
    end
    errors << {"path" => path, "message" => "labels must be an array"} unless doc["labels"].is_a?(Array)
    errors << {"path" => path, "message" => "input must be an object"} unless doc["input"].is_a?(Hash)
    errors << {"path" => path, "message" => "expect must be an object"} unless doc["expect"].is_a?(Hash)
    if doc["input"].is_a?(Hash) && doc["input"]["snapshotPath"].to_s.empty?
      errors << {"path" => path, "message" => "input.snapshotPath is required"}
    end
    if doc["expect"].is_a?(Hash)
      outcome = doc["expect"]["outcome"]
      errors << {"path" => path, "message" => "expect.outcome must be render, block, or partial"} unless %w[render block partial].include?(outcome)
      if kind == "gateway_linking"
        recall = doc["expect"]["minExpectedAnchorRecall"]
        if !recall.nil? && (!recall.is_a?(Numeric) || recall.negative? || recall > 1)
          errors << {"path" => path, "message" => "expect.minExpectedAnchorRecall must be between 0 and 1"}
        end
        max_forbidden = doc["expect"]["maxForbiddenAnchors"]
        if !max_forbidden.nil? && (!max_forbidden.is_a?(Integer) || max_forbidden.negative?)
          errors << {"path" => path, "message" => "expect.maxForbiddenAnchors must be a non-negative integer"}
        end
      end
    end
    validated << {"path" => path, "kind" => kind}
  end

  report = {
    "schemaVersion" => "fixture-validation/v1",
    "generatedAt" => Time.now.utc.iso8601,
    "validated" => validated,
    "errors" => errors
  }
  File.write(output, JSON.pretty_generate(report))
  if errors.empty?
    puts "Validated #{validated.length} quality fixture(s)"
  else
    warn "Fixture validation failed for #{errors.length} issue(s); see #{output}"
    exit 1
  end
' "$fixture_root" "$output"
