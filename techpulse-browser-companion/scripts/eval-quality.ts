import { readdirSync, watch } from 'node:fs';
import path from 'node:path';
import type {
  AnchorCheckResult,
  CandidateSourceCheckResult,
  QualityEvalFixture,
  QualityJudgePacket,
} from '../src/shared/contracts/qualityEval';
import { validateFixture } from '../src/shared/contracts/validation';
import { buildQualityJudgePacket, checkAnchors, checkCandidateSources } from '../src/quality/replay';

interface OpenAIJudgeVerdict {
  winner: 'candidate' | 'baseline' | 'tie';
  reasoning: string;
  candidateScore: number;
  baselineScore: number;
  regression: boolean;
  anchorCheck?: AnchorCheckResult;
  candidateSourceCheck?: CandidateSourceCheckResult;
}

const parseCliArgs = (): { filter: string | null; watch: boolean } => {
  const filter = (() => {
    const arg = process.argv.find((value) => value.startsWith('--filter='));
    if (arg) return arg.slice('--filter='.length);
    const idx = process.argv.indexOf('--filter');
    if (idx >= 0) return process.argv[idx + 1] ?? null;
    return null;
  })();
  const watch = process.argv.includes('--watch');
  return { filter, watch };
};

const fixturesDir = path.join(process.cwd(), 'fixtures', 'quality');
const schemaPath = path.join(
  process.cwd(),
  'src',
  'shared',
  'contracts',
  'schemas',
  'qualityEvalFixture.schema.json',
);

const readFixtures = (filter: string | null = null): QualityEvalFixture[] =>
  readdirSync(fixturesDir)
    .filter((name) => name.endsWith('.json') && name !== 'qualityCorpus.json')
    .filter((name) => !filter || name.toLowerCase().includes(filter.toLowerCase()))
    .sort()
    .map((name) => path.join(fixturesDir, name))
    .map((fixturePath) => {
      const result = validateFixture<QualityEvalFixture>(fixturePath, schemaPath);
      if (!result.valid) {
        throw new Error(`Fixture validation failed for ${path.basename(fixturePath)}: ${result.errors.join('; ')}`);
      }
      return result.value;
    });

const heuristicWinner = (packet: QualityJudgePacket): OpenAIJudgeVerdict => {
  const expectedSuppress = packet.fixture.expectedOutcome === 'suppress';
  const candidateBlocks = packet.candidate.state === 'blocked';
  const baselineBlocks = packet.baseline.state === 'blocked';
  const candidateRendersMap =
    packet.candidate.state !== 'blocked' && packet.candidate.activeTab === 'grouped' && packet.candidate.anchorTitles.length > 0;
  const baselineRendersMap =
    packet.baseline.state !== 'blocked' && packet.baseline.activeTab === 'grouped' && packet.baseline.anchorTitles.length > 0;

  let candidateScore = 0;
  let baselineScore = 0;

  if (expectedSuppress) {
    candidateScore += candidateBlocks ? 2 : -1;
    baselineScore += baselineBlocks ? 2 : -1;
  } else {
    candidateScore += packet.candidate.state !== 'blocked' ? 2 : -2;
    baselineScore += packet.baseline.state !== 'blocked' ? 2 : -2;
    candidateScore += candidateRendersMap ? 1 : 0;
    baselineScore += baselineRendersMap ? 1 : 0;
  }

  if (
    packet.candidate.sanityFilter?.suppressed &&
    packet.candidate.sanityFilter.reason !== 'none'
  ) {
    candidateScore += 1;
  }

  if (
    packet.baseline.visibleCards.length > 0 &&
    packet.fixture.expectedOutcome === 'suppress'
  ) {
    baselineScore -= 1;
  }

  if (
    packet.candidate.visibleCards.length > 0 &&
    packet.fixture.expectedOutcome === 'render'
  ) {
    candidateScore += 1;
  }

  const winner =
    candidateScore === baselineScore
      ? 'tie'
      : candidateScore > baselineScore
        ? 'candidate'
        : 'baseline';

  return {
    winner,
    reasoning:
      winner === 'candidate'
        ? 'Candidate aligns better with the expected outcome and presents stronger clustered output.'
        : winner === 'baseline'
          ? 'Baseline aligned better with the expected outcome for this case.'
          : 'Baseline and candidate performed similarly on the heuristic rubric.',
    candidateScore,
    baselineScore,
    regression:
      packet.fixture.expectedOutcome === 'render' &&
      packet.baseline.state !== 'blocked' &&
      packet.candidate.state === 'blocked',
  };
};

const judgeWithOpenAI = async (packet: QualityJudgePacket): Promise<OpenAIJudgeVerdict> => {
  const apiKey = process.env.OPENAI_API_KEY;
  if (!apiKey) {
    return heuristicWinner(packet);
  }

  const model = process.env.QUALITY_EVAL_JUDGE_MODEL ?? 'gpt-5.4-mini';
  const prompt = [
    'You are judging whether a browser-extension candidate output is better than a baseline for one saved page-analysis case.',
    'Return strict JSON only with keys: winner, reasoning, candidateScore, baselineScore, regression.',
    'Scoring: 1-10. Winner must be candidate, baseline, or tie.',
    'Prefer suppressing obvious junk on weak pages, but do not reward suppressing coherent technical articles.',
    'Evaluate grouping quality, relevance, and restraint.',
    JSON.stringify(packet, null, 2),
  ].join('\n\n');

  const response = await fetch('https://api.openai.com/v1/responses', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Authorization: `Bearer ${apiKey}`,
    },
    body: JSON.stringify({
      model,
      input: prompt,
      text: {
        format: {
          type: 'json_schema',
          name: 'quality_judge_verdict',
          schema: {
            type: 'object',
            additionalProperties: false,
            required: ['winner', 'reasoning', 'candidateScore', 'baselineScore', 'regression'],
            properties: {
              winner: { type: 'string', enum: ['candidate', 'baseline', 'tie'] },
              reasoning: { type: 'string' },
              candidateScore: { type: 'number' },
              baselineScore: { type: 'number' },
              regression: { type: 'boolean' },
            },
          },
        },
      },
    }),
  });

  if (!response.ok) {
    throw new Error(`OpenAI judge failed: ${response.status} ${await response.text()}`);
  }

  const payload = (await response.json()) as {
    output_text?: string;
  };
  if (!payload.output_text) {
    throw new Error('OpenAI judge did not return output_text');
  }
  return JSON.parse(payload.output_text) as OpenAIJudgeVerdict;
};

const runOnce = async (filter: string | null): Promise<number> => {
  const fixtures = readFixtures(filter);
  if (fixtures.length === 0) {
    console.error(filter ? `No fixtures matched --filter=${filter}` : 'No fixtures found');
    return 1;
  }
  const packets = fixtures.map((fixture) => buildQualityJudgePacket(fixture));

  const verdicts: Array<{
    fixtureId: string;
    title: string;
    category: string;
    expectedOutcome: string;
    verdict: OpenAIJudgeVerdict;
  }> = [];
  for (const [index, packet] of packets.entries()) {
    const fixture = fixtures[index];
    const baseVerdict = await judgeWithOpenAI(packet);
    const anchorCheck = checkAnchors(packet.candidate, fixture);
    const candidateSourceCheck = checkCandidateSources(packet.candidate, fixture);
    const anchorRegression = !anchorCheck.passed;
    const candidateSourceRegression = !candidateSourceCheck.passed;
    const candidateSourceDetails =
      Object.entries(candidateSourceCheck.missingExpected)
        .map(([entityTitle, missingKinds]) => `${entityTitle}=>${missingKinds.join(',') || 'none'}`)
        .join('; ') || 'none';
    verdicts.push({
      fixtureId: packet.fixture.id,
      title: packet.fixture.title,
      category: packet.fixture.category,
      expectedOutcome: packet.fixture.expectedOutcome,
      verdict: {
        ...baseVerdict,
        regression: baseVerdict.regression || anchorRegression || candidateSourceRegression,
        reasoning:
          anchorRegression || candidateSourceRegression
            ? `${baseVerdict.reasoning}${anchorRegression ? ` [anchor check failed — missingExpected=${anchorCheck.missingExpected.join(',') || 'none'} unexpectedForbidden=${anchorCheck.unexpectedForbidden.join(',') || 'none'}]` : ''}${candidateSourceRegression ? ` [candidate source check failed — missingExpected=${candidateSourceDetails}]` : ''}`
            : baseVerdict.reasoning,
        anchorCheck,
        candidateSourceCheck,
      },
    });
  }

  const regressions = verdicts.filter((item) => item.verdict.regression);
  const candidateWins = verdicts.filter((item) => item.verdict.winner === 'candidate').length;
  const baselineWins = verdicts.filter((item) => item.verdict.winner === 'baseline').length;

  const report = {
    generatedAt: new Date().toISOString(),
    judge: process.env.OPENAI_API_KEY ? 'openai' : 'heuristic_fallback',
    summary: {
      totalCases: verdicts.length,
      candidateWins,
      baselineWins,
      ties: verdicts.length - candidateWins - baselineWins,
      regressions: regressions.length,
      accepted:
        candidateWins >= baselineWins &&
        regressions.length === 0 &&
        verdicts
          .filter((item) => item.category === 'failure')
          .every((item) => item.verdict.winner !== 'baseline'),
    },
    verdicts,
    packets,
  };

  console.log(JSON.stringify(report, null, 2));
  return report.summary.accepted ? 0 : 1;
};

const { filter, watch: watchMode } = parseCliArgs();
const exitCode = await runOnce(filter);

if (watchMode) {
  console.error(`[watch] watching ${fixturesDir} — Ctrl-C to exit`);
  let rerunning = false;
  watch(fixturesDir, { recursive: false }, async (_, name) => {
    if (!name || !name.endsWith('.json') || name === 'qualityCorpus.json') return;
    if (rerunning) return;
    rerunning = true;
    console.error(`[watch] change detected (${name}) — re-running…`);
    try {
      await runOnce(filter);
    } finally {
      rerunning = false;
    }
  });
} else {
  process.exit(exitCode);
}
