import { readdirSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { validateFixture } from '../src/shared/contracts/validation';
import type { QualityEvalFixture } from '../src/shared/contracts/qualityEval';

const fixturesDir = path.join(process.cwd(), 'fixtures', 'quality');
const schemaPath = path.join(
  process.cwd(),
  'src',
  'shared',
  'contracts',
  'schemas',
  'qualityEvalFixture.schema.json',
);

const fixturePaths = readdirSync(fixturesDir)
  .filter((name) => name.endsWith('.json'))
  .sort()
  .map((name) => path.join(fixturesDir, name));

const fixtures = fixturePaths.map((fixturePath) => {
  const result = validateFixture<QualityEvalFixture>(fixturePath, schemaPath);
  if (!result.valid) {
    throw new Error(`Fixture validation failed for ${path.basename(fixturePath)}: ${result.errors.join('; ')}`);
  }
  return result.value;
});

const corpus = {
  generatedAt: new Date().toISOString(),
  count: fixtures.length,
  categories: fixtures.reduce<Record<string, number>>((counts, fixture) => {
    counts[fixture.category] = (counts[fixture.category] ?? 0) + 1;
    return counts;
  }, {}),
  fixtures: fixtures.map((fixture) => ({
    id: fixture.id,
    title: fixture.title,
    category: fixture.category,
    url: fixture.page.url,
    expectedOutcome: fixture.judge.expectedOutcome,
  })),
};

const writeIndex = process.argv.includes('--write');
if (writeIndex) {
  const outputPath = path.join(fixturesDir, 'qualityCorpus.json');
  writeFileSync(outputPath, `${JSON.stringify(corpus, null, 2)}\n`, 'utf-8');
  console.log(`wrote ${outputPath}`);
}

console.log(JSON.stringify(corpus, null, 2));
