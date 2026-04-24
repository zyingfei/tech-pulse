import { describe, expect, it } from 'vitest';
import path from 'node:path';
import { validateFixture } from '../../../src/shared/contracts/validation';
import type { QualityEvalFixture } from '../../../src/shared/contracts/qualityEval';
import { buildQualityJudgePacket, checkCandidateSources, evaluateQualityFixture } from '../../../src/quality/replay';

const loadQualityFixture = (name: string): QualityEvalFixture => {
  const fixturePath = path.join(process.cwd(), 'fixtures', 'quality', name);
  const schemaPath = path.join(
    process.cwd(),
    'src',
    'shared',
    'contracts',
    'schemas',
    'qualityEvalFixture.schema.json',
  );
  const result = validateFixture<QualityEvalFixture>(fixturePath, schemaPath);
  if (!result.valid) {
    throw new Error(result.errors.join('; '));
  }
  return result.value;
};

describe('quality replay', () => {
  it('suppresses broad docs junk in the candidate pipeline while baseline still renders it', () => {
    const fixture = loadQualityFixture('github-docs-home.json');

    const baseline = evaluateQualityFixture(fixture, 'baseline');
    const candidate = evaluateQualityFixture(fixture, 'candidate');

    expect(baseline.state).toBe('ready');
    expect(baseline.visibleCards.map((item) => item.title)).toContain('With');
    expect(candidate.state).toBe('blocked');
    expect(candidate.blockedReason).toBe('weak_results');
    expect(candidate.sanityFilter?.reason).toBe('broad_hub_uncorroborated');
  });

  it('blocks the live HN homepage case in the candidate pipeline while baseline still soft-allows it', () => {
    const fixture = loadQualityFixture('hn-home-live.json');

    const baseline = evaluateQualityFixture(fixture, 'baseline');
    const candidate = evaluateQualityFixture(fixture, 'candidate');

    expect(baseline.state).toBe('ready');
    expect(baseline.pageShape).toBe('list_like_coherent');
    expect(candidate.state).toBe('blocked');
    expect(candidate.blockedReason).toBe('page_shape_index');
    expect(candidate.pageShape).toBe('multi_topic_index');
  });

  it('keeps coherent technical articles renderable and grouped in the candidate pipeline', () => {
    const fixture = loadQualityFixture('react-guide-article.json');

    const packet = buildQualityJudgePacket(fixture);

    expect(packet.baseline.state).toBe('ready');
    expect(packet.candidate.state).toBe('ready');
    expect(packet.candidate.activeTab).toBe('grouped');
    expect(packet.candidate.anchorTitles).toContain('React');
    expect(packet.candidate.visibleCards.map((item) => item.title)).toContain('React → Vite');
  });

  it('flags missing expected candidate sources and exposes backend debug data in the judge packet', () => {
    const fixture = loadQualityFixture('react-guide-article.json');
    const reactEntity = fixture.backendResponse.pageEntities.find((entity) => entity.label === 'React');
    if (!reactEntity) {
      throw new Error('Expected React entity in fixture');
    }

    fixture.backendResponse.debug = {
      candidateSources: {
        [reactEntity.id]: ['meili_title'],
      },
    };
    fixture.judge.expectedCandidateSources = {
      React: ['meili_title', 'ac_heading'],
    };

    const summary = evaluateQualityFixture(fixture, 'candidate');
    const candidateSourceCheck = checkCandidateSources(summary, fixture);
    const packet = buildQualityJudgePacket(fixture);

    expect(candidateSourceCheck.passed).toBe(false);
    expect(candidateSourceCheck.missingExpected).toEqual({
      React: ['ac_heading'],
    });
    expect(packet.fixture.expectedCandidateSources).toEqual({
      React: ['meili_title', 'ac_heading'],
    });
    expect(packet.fixture.backendDebug?.candidateSources?.[reactEntity.id]).toEqual(['meili_title']);
  });
});
