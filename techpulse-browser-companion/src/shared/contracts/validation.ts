import { readFileSync } from 'node:fs';
import path from 'node:path';
import Ajv from 'ajv';
import addFormats from 'ajv-formats';

export type SchemaJson = Record<string, unknown>;

const schemaPathCache = new Map<string, object>();

const createAjv = () => {
  const ajv = new Ajv({ allErrors: true, strict: false });
  addFormats(ajv);
  return ajv;
};

const loadSchema = (schemaPath: string) => {
  if (!schemaPathCache.has(schemaPath)) {
    const raw = readFileSync(schemaPath, 'utf-8');
    const parsed = JSON.parse(raw) as object;
    schemaPathCache.set(schemaPath, parsed);
  }
  return schemaPathCache.get(schemaPath) as object;
};

const resolveLocalRefs = (schema: unknown, schemaPath: string): unknown => {
  if (Array.isArray(schema)) {
    return schema.map((item) => resolveLocalRefs(item, schemaPath));
  }
  if (!schema || typeof schema !== 'object') {
    return schema;
  }

  const record = schema as Record<string, unknown>;
  if (typeof record.$ref === 'string' && record.$ref.startsWith('./')) {
    const targetPath = path.resolve(path.dirname(schemaPath), record.$ref);
    return resolveLocalRefs(loadSchema(targetPath), targetPath);
  }

  return Object.fromEntries(
    Object.entries(record).map(([key, value]) => [key, resolveLocalRefs(value, schemaPath)]),
  );
};

export const loadFixtureSchema = (schemaPath: string) => {
  const ajv = createAjv();
  const schema = resolveLocalRefs(loadSchema(schemaPath), schemaPath) as object;
  return ajv.compile(schema);
};

export const validateFixture = <T>(
  fixturePath: string,
  schemaPath: string,
): { valid: true; value: T } | { valid: false; errors: string[] } => {
  const fixture = JSON.parse(readFileSync(path.resolve(fixturePath), 'utf-8')) as T;
  const ajv = createAjv();
  const validator = ajv.compile(resolveLocalRefs(loadSchema(path.resolve(schemaPath)), path.resolve(schemaPath)) as object);
  const valid = validator(fixture);
  if (!valid) {
    const errors = ajv.errorsText(validator.errors ?? [], { separator: '; ' });
    return { valid: false, errors: [errors] };
  }
  return { valid: true, value: fixture };
};
