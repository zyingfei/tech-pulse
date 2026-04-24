import { describe, expect, it } from 'vitest';
import { readdirSync } from 'node:fs';
import path from 'node:path';
import { loadFixtureSchema, validateFixture } from '../../../src/shared/contracts/validation';

describe('fixture contracts', () => {
  it('validates sample annotation fixture', () => {
    const result = validateFixture<object>(
      path.join(process.cwd(), 'fixtures', 'sampleAnnotationResponse.json'),
      path.join(process.cwd(), 'src', 'shared', 'contracts', 'schemas', 'browserAnnotation.schema.json'),
    );
    expect(result.valid).toBe(true);
  });

  it('accepts annotation metadata and recommendations', () => {
    const validate = loadFixtureSchema(
      path.join(process.cwd(), 'src', 'shared', 'contracts', 'schemas', 'browserAnnotation.schema.json'),
    );

    const valid = validate({
      headStatus: 'partial',
      pageEntities: [],
      alternatives: [],
      graphRelations: [],
      bridgeSuggestions: [],
      memoryRecall: [],
      searchLinks: [],
      recommendations: [
        {
          entityId: 'entity-1',
          canonicalName: 'Entity One',
          score: 0.88,
          reasonCodes: ['high_confidence'],
        },
      ],
      metadata: {
        requestId: 'req-123',
        generatedAt: '2026-04-22T12:00:00Z',
        surfaceScope: 'browser_sidepanel',
        modelFamily: 'browser_ranker',
        modelVersion: null,
        scorerFallback: false,
      },
    });

    expect(valid).toBe(true);
    expect(validate.errors).toBeNull();
  });

  it('accepts optional debug candidate source metadata', () => {
    const validate = loadFixtureSchema(
      path.join(process.cwd(), 'src', 'shared', 'contracts', 'schemas', 'browserAnnotation.schema.json'),
    );

    const valid = validate({
      headStatus: 'partial',
      pageEntities: [],
      alternatives: [],
      graphRelations: [],
      bridgeSuggestions: [],
      memoryRecall: [],
      searchLinks: [],
      recommendations: [],
      metadata: {
        requestId: 'req-123',
        generatedAt: '2026-04-22T12:00:00Z',
        surfaceScope: 'browser_sidepanel',
        modelFamily: 'browser_ranker',
        modelVersion: null,
        scorerFallback: false,
      },
      debug: {
        candidateProvenance: {
          'entity-1': [
            {
              kind: 'meili_title',
              score: 1,
              mentionCount: 1,
              distinctSentenceCount: 1,
            },
          ],
        },
        candidateSources: {
          'entity-1': ['meili_title'],
        },
      },
    });

    expect(valid).toBe(true);
    expect(validate.errors).toBeNull();
  });

  it('validates the offline quality fixture corpus', () => {
    const schemaPath = path.join(
      process.cwd(),
      'src',
      'shared',
      'contracts',
      'schemas',
      'qualityEvalFixture.schema.json',
    );
    const fixtureDir = path.join(process.cwd(), 'fixtures', 'quality');

    const files = readdirSync(fixtureDir)
      .filter((name) => name.endsWith('.json') && name !== 'qualityCorpus.json')
      .sort();

    for (const file of files) {
      const result = validateFixture<object>(path.join(fixtureDir, file), schemaPath);
      expect(result.valid, file).toBe(true);
    }
  });
});
