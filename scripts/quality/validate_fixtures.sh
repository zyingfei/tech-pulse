#!/usr/bin/env bash

set -u

script_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
root_dir=$(CDPATH= cd -- "$script_dir/../.." && pwd)
fixture_root="$root_dir/quality/fixtures"
schema_dir="$root_dir/quality/schemas"
companion_dir="$root_dir/techpulse-browser-companion"
output_dir=${QUALITY_REPORT_DIR:-"$root_dir/quality/reports/fixture-validation"}
output="$output_dir/fixture-validation.json"

mkdir -p "$output_dir"

if ! command -v ruby >/dev/null 2>&1; then
  echo "ruby is required for fixture validation" >&2
  exit 2
fi

if ! command -v node >/dev/null 2>&1; then
  echo "node is required for AJV fixture validation" >&2
  exit 2
fi

ruby -rjson -rtime -e '
  fixture_root, output = ARGV
  paths = Dir.exist?(fixture_root) ? Dir.glob(File.join(fixture_root, "**", "*.json")).sort : []
  errors = []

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
  end

  unless errors.empty?
    report = {
      "schemaVersion" => "fixture-validation/v1",
      "generatedAt" => Time.now.utc.iso8601,
      "validated" => [],
      "errors" => errors
    }
    File.write(output, JSON.pretty_generate(report))
    warn "Fixture validation failed for #{errors.length} issue(s); see #{output}"
    exit 1
  end
' "$fixture_root" "$output"

ajv_bin=
if test -x "$companion_dir/node_modules/.bin/ajv"; then
  ajv_bin="$companion_dir/node_modules/.bin/ajv"
elif (cd "$companion_dir" && npm_config_offline=true npx --no-install ajv --help >/dev/null 2>&1); then
  ajv_bin=npx
fi

AJV_BIN="$ajv_bin" node --input-type=module - "$fixture_root" "$schema_dir" "$output" "$companion_dir" <<'NODE'
import { spawnSync } from 'node:child_process';
import { createRequire } from 'node:module';
import { readdirSync, readFileSync, writeFileSync } from 'node:fs';
import path from 'node:path';

const [fixtureRoot, schemaDir, output, companionDir] = process.argv.slice(2);
const ajvBin = process.env.AJV_BIN ?? '';

const createNodeApiValidator = () => {
  const requireFromCompanion = createRequire(path.join(companionDir, 'package.json'));

  const loadCompanionModule = (name) => {
    try {
      return requireFromCompanion(name);
    } catch (error) {
      console.error(`${name} is required for fixture validation. Run npm install in ${companionDir}.`);
      process.exit(2);
    }
  };

  const ajv2020Module = loadCompanionModule('ajv/dist/2020');
  const addFormatsModule = loadCompanionModule('ajv-formats');
  const Ajv2020 = ajv2020Module.default ?? ajv2020Module;
  const addFormats = addFormatsModule.default ?? addFormatsModule;
  const ajv = new Ajv2020({ allErrors: true, strict: false });
  addFormats(ajv);

  return (schemaPath) => ajv.compile(loadJson(schemaPath));
};

const schemaByKind = {
  browser_capture: path.join(schemaDir, 'capture-fixture.schema.json'),
  gateway_linking: path.join(schemaDir, 'linking-fixture.schema.json'),
  ui_e2e: path.join(schemaDir, 'ui-e2e-fixture.schema.json'),
};

const collectJsonFiles = (dir) => {
  return readdirSync(dir, { withFileTypes: true })
    .flatMap((entry) => {
      const entryPath = path.join(dir, entry.name);
      if (entry.isDirectory()) {
        return collectJsonFiles(entryPath);
      }
      return entry.isFile() && entry.name.endsWith('.json') ? [entryPath] : [];
    })
    .sort();
};

const loadJson = (filePath) => JSON.parse(readFileSync(filePath, 'utf8'));

const validateWithCli = (fixturePath, schemaPath) => {
  const command = ajvBin === 'npx' ? 'npx' : ajvBin;
  const args = ajvBin === 'npx' ? ['--no-install', 'ajv'] : [];
  args.push(
    'validate',
    '--spec=draft2020',
    '--strict=false',
    '-c',
    'ajv-formats',
    '-s',
    schemaPath,
    '-d',
    fixturePath,
    '--errors=json',
  );

  const result = spawnSync(command, args, {
    cwd: companionDir,
    env: { ...process.env, npm_config_offline: 'true' },
    encoding: 'utf8',
  });

  if (result.status === 0) {
    return [];
  }

  const output = [result.stdout.trim(), result.stderr.trim()].filter(Boolean).join('\n');
  return [
    {
      path: fixturePath,
      schema: schemaPath,
      message: output || `AJV exited with status ${result.status ?? 'unknown'}`,
    },
  ];
};

const compileNodeValidator = ajvBin ? undefined : createNodeApiValidator();
const validators = new Map();

for (const [kind, schemaPath] of Object.entries(schemaByKind)) {
  validators.set(kind, {
    schemaPath,
    validate: ajvBin ? undefined : compileNodeValidator(schemaPath),
  });
}

const errors = [];
const validated = [];

for (const fixturePath of collectJsonFiles(fixtureRoot)) {
  const fixture = loadJson(fixturePath);
  const validator = validators.get(fixture.kind);

  if (!validator) {
    errors.push({
      path: fixturePath,
      message: `unsupported fixture kind ${JSON.stringify(fixture.kind)}`,
    });
    continue;
  }

  if (ajvBin) {
    const cliErrors = validateWithCli(fixturePath, validator.schemaPath);
    if (cliErrors.length === 0) {
      validated.push({
        path: fixturePath,
        kind: fixture.kind,
        schema: validator.schemaPath,
      });
    } else {
      errors.push(...cliErrors);
    }
    continue;
  }

  if (validator.validate(fixture)) {
    validated.push({
      path: fixturePath,
      kind: fixture.kind,
      schema: validator.schemaPath,
    });
    continue;
  }

  for (const error of validator.validate.errors ?? []) {
    errors.push({
      path: fixturePath,
      schema: validator.schemaPath,
      message: `${error.instancePath || '/'} ${error.message}`,
      keyword: error.keyword,
      params: error.params,
    });
  }
}

const report = {
  schemaVersion: 'fixture-validation/v1',
  generatedAt: new Date().toISOString(),
  validated,
  errors,
};

writeFileSync(output, `${JSON.stringify(report, null, 2)}\n`);

if (errors.length === 0) {
  console.log(`Validated ${validated.length} quality fixture(s) with AJV`);
} else {
  console.error(`Fixture validation failed for ${errors.length} AJV issue(s); see ${output}`);
  process.exit(1);
}
NODE
