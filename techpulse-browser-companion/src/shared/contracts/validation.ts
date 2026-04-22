import { readFileSync } from 'node:fs';
import path from 'node:path';
import Ajv from 'ajv';
import addFormats from 'ajv-formats';

export type SchemaJson = Record<string, unknown>;

const ajv = new Ajv({ allErrors: true, strict: false });
addFormats(ajv);

const schemaPathCache = new Map<string, object>();

const loadSchema = (schemaPath: string) => {
  if (!schemaPathCache.has(schemaPath)) {
    const raw = readFileSync(schemaPath, 'utf-8');
    const parsed = JSON.parse(raw) as object;
    schemaPathCache.set(schemaPath, parsed);
  }
  return schemaPathCache.get(schemaPath) as object;
};

export const loadFixtureSchema = (schemaPath: string) => {
  const schema = loadSchema(schemaPath);
  return ajv.compile(schema);
};

export const validateFixture = <T>(
  fixturePath: string,
  schemaPath: string,
): { valid: true; value: T } | { valid: false; errors: string[] } => {
  const fixture = JSON.parse(readFileSync(path.resolve(fixturePath), 'utf-8')) as T;
  const validator = loadFixtureSchema(path.resolve(schemaPath));
  const valid = validator(fixture);
  if (!valid) {
    const errors = ajv.errorsText(validator.errors ?? [], { separator: '; ' });
    return { valid: false, errors: [errors] };
  }
  return { valid: true, value: fixture };
};
