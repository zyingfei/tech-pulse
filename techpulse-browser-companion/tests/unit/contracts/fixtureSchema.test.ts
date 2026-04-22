import { describe, expect, it } from 'vitest';
import path from 'node:path';
import { validateFixture } from '../../../src/shared/contracts/validation';

describe('fixture contracts', () => {
  it('validates sample annotation fixture', () => {
    const result = validateFixture<object>(
      path.join(process.cwd(), 'fixtures', 'sampleAnnotationResponse.json'),
      path.join(process.cwd(), 'src', 'shared', 'contracts', 'schemas', 'browserAnnotation.schema.json'),
    );
    expect(result.valid).toBe(true);
  });
});
