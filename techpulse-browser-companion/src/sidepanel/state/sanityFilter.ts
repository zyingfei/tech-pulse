import type { BrowserAnnotationResponse } from '../../shared/contracts/annotate';
import type { SanityFilterConfig } from '../../shared/contracts/config';
import type { PageShape } from '../../content/pageShape';

export interface SanityFilterDecision {
  suppressed: boolean;
  topEntityScore: number;
  resultDiversity: number;
  appliedMinTopEntityScore: number;
}

const getTopEntityScore = (response: BrowserAnnotationResponse): number =>
  response.pageEntities.reduce((maxScore, entity) => Math.max(maxScore, entity.score), 0);

const getResultDiversity = (response: BrowserAnnotationResponse): number =>
  [
    response.pageEntities,
    response.alternatives,
    response.graphRelations,
    response.bridgeSuggestions,
    response.memoryRecall,
    response.searchLinks,
  ].filter((items) => items.length > 0).length;

export const applySanityFilter = (
  response: BrowserAnnotationResponse,
  config: SanityFilterConfig,
  options: {
    enabled: boolean;
    shape: PageShape | null;
  },
): SanityFilterDecision => {
  const topEntityScore = getTopEntityScore(response);
  const resultDiversity = getResultDiversity(response);
  const appliedMinTopEntityScore =
    config.minTopEntityScore + (options.shape === 'list_like_coherent' ? 0.1 : 0);

  if (!config.enabled || !options.enabled) {
    return {
      suppressed: false,
      topEntityScore,
      resultDiversity,
      appliedMinTopEntityScore,
    };
  }

  return {
    suppressed:
      topEntityScore < appliedMinTopEntityScore &&
      resultDiversity < config.minResultDiversity,
    topEntityScore,
    resultDiversity,
    appliedMinTopEntityScore,
  };
};
